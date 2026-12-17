package com.exchip.offzone

import android.content.Context
import kotlin.math.ceil

/**
 * Grants 14 days of full free starter access from first launch before transitioning to Offzone Pro.
 */
object StarterAccess {
    const val DURATION_DAYS = 14
    const val DAY_MS = 86_400_000L
    const val DURATION_MS = DURATION_DAYS * DAY_MS
    const val REMINDER_BANNER_THRESHOLD_DAYS = 3
    private const val PREFS_NAME = "starter_access"
    private const val KEY_FIRST_LAUNCH_MS = "first_launch_ms"
    private const val KEY_MAX_OBSERVED_MS = "starter_max_observed_ms"
    private const val KEY_FREE_BASICS_ACCEPTED = "free_basics_accepted"

    /** Debug-only override for tests. Ignored in release builds. */
    @Volatile
    internal var debugExpiredOverride: Boolean? = null

    fun freeBasicsAccepted(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_FREE_BASICS_ACCEPTED, false)

    fun setFreeBasicsAccepted(context: Context, accepted: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_FREE_BASICS_ACCEPTED, accepted).apply()
    }

    /** Prevents rolling the device clock backwards from extending the 14-day starter window. */
    internal fun effectiveNow(rawNowMs: Long, maxObservedMs: Long): Long = maxOf(rawNowMs, maxObservedMs)

    internal fun effectiveNowMs(context: Context, rawNowMs: Long = System.currentTimeMillis()): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val observed = prefs.getLong(KEY_MAX_OBSERVED_MS, 0L)
        val effective = effectiveNow(rawNowMs, observed)
        if (rawNowMs > observed) {
            prefs.edit().putLong(KEY_MAX_OBSERVED_MS, rawNowMs).apply()
        }
        return effective
    }

    /** Adopts the earliest known starter start timestamp between local storage and the signed-in account. */
    internal fun mergeRemoteStart(
        context: Context,
        remoteStartMs: Long?,
        nowMs: Long = System.currentTimeMillis(),
    ): Long {
        val local = ensureStarted(context, nowMs)
        val validRemote = remoteStartMs?.takeIf { it > 0L } ?: return local
        val earliest = minOf(local, validRemote)
        if (earliest < local) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_FIRST_LAUNCH_MS, earliest)
                .apply()
        }
        return earliest
    }

    fun ensureStarted(context: Context, nowMs: Long = System.currentTimeMillis()): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val observed = effectiveNowMs(context, nowMs)
        val existing = prefs.getLong(KEY_FIRST_LAUNCH_MS, 0L)
        if (existing > 0L) return existing
        prefs.edit().putLong(KEY_FIRST_LAUNCH_MS, observed).apply()
        return observed
    }

    fun remainingDays(firstLaunchMs: Long, nowMs: Long, maxObservedMs: Long = nowMs): Int {
        val effective = effectiveNow(nowMs, maxObservedMs)
        val elapsed = (effective - firstLaunchMs).coerceAtLeast(0L)
        if (elapsed >= DURATION_MS) return 0
        return ceil((DURATION_MS - elapsed).toDouble() / DAY_MS.toDouble()).toInt().coerceIn(0, DURATION_DAYS)
    }

    fun isActive(firstLaunchMs: Long, nowMs: Long, maxObservedMs: Long = nowMs): Boolean =
        remainingDays(firstLaunchMs, nowMs, maxObservedMs) > 0

    fun nextTransitionDelayMs(firstLaunchMs: Long, nowMs: Long, maxObservedMs: Long = nowMs): Long? {
        val effective = effectiveNow(nowMs, maxObservedMs)
        val remaining = remainingDays(firstLaunchMs, effective, effective)
        if (remaining <= 0) return null
        val elapsed = (effective - firstLaunchMs).coerceAtLeast(0L)
        val totalRemaining = DURATION_MS - elapsed
        if (totalRemaining <= 0L) return 1_000L
        val lowerBoundForCurrentDay = (remaining - 1).toLong() * DAY_MS
        return (totalRemaining - lowerBoundForCurrentDay + 1_000L).coerceAtLeast(1_000L)
    }

    fun nextTransitionDelayMs(context: Context, nowMs: Long = System.currentTimeMillis()): Long? {
        if (BuildConfig.DEBUG && debugExpiredOverride == true) return null
        val effective = effectiveNowMs(context, nowMs)
        val started = ensureStarted(context, effective)
        return nextTransitionDelayMs(started, effective, effective)
    }

    fun remainingDays(context: Context, nowMs: Long = System.currentTimeMillis()): Int {
        if (BuildConfig.DEBUG && debugExpiredOverride == true) return 0
        val effective = effectiveNowMs(context, nowMs)
        val started = ensureStarted(context, effective)
        return remainingDays(started, effective, effective)
    }

    fun isActive(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean =
        remainingDays(context, nowMs) > 0

    fun showsExpiryReminderBanner(hasProAccess: Boolean, remainingDays: Int): Boolean =
        !hasProAccess && remainingDays in 1..REMINDER_BANNER_THRESHOLD_DAYS
}

data class CleanFeedback(val category: String, val message: String, val contact: String?)

object FeedbackValidation {
    const val MIN_MESSAGE_LENGTH = 3
    const val MAX_MESSAGE_LENGTH = 2000
    const val MAX_CONTACT_LENGTH = 254
    val CATEGORIES = setOf("bug", "feature", "general")

    fun sanitize(category: String, message: String, contact: String): CleanFeedback? {
        if (category !in CATEGORIES) return null
        val cleanMessage = message.trim()
        if (cleanMessage.length !in MIN_MESSAGE_LENGTH..MAX_MESSAGE_LENGTH) return null
        val cleanContact = contact.trim()
        if (cleanContact.length > MAX_CONTACT_LENGTH) return null
        return CleanFeedback(category, cleanMessage, cleanContact.ifEmpty { null })
    }
}

/**
 * Access policy for Pro-gated focus features and the always-free active-session restore invariant.
 */
object ProAccessGate {
    internal const val EXTRA_DEBUG_PRO = "offzone_debug_pro"
    const val FREE_MAX_ACTIVE_RULES = 1
    const val FREE_SINGLE_DURATION_MINUTES = 25

    /** Debug-only Pro access override for instrumentation tests. Ignored in release builds. */
    @Volatile
    internal var debugProOverride: Boolean? = null

    /** Returns whether rule activation is permitted for the given full Pro/starter status. */
    fun canActivateRule(hasProAccess: Boolean): Boolean = hasProAccess

    /** Returns whether a specific rule can be enabled under the Day 15+ Free Forever floor. */
    fun canActivateRule(hasFullAccess: Boolean, rule: FocusRule, currentEnabledCount: Int, alreadyEnabled: Boolean = false): Boolean {
        if (hasFullAccess) return true
        if (rule.lockMode != FocusLockMode.FLEXIBLE) return false
        if (!rule.anywhere) return false
        return alreadyEnabled || currentEnabledCount < FREE_MAX_ACTIVE_RULES
    }

    /** Returns whether starting a scheduled or place-based focus session is permitted. */
    fun canStartFocus(hasProAccess: Boolean): Boolean = hasProAccess

    /** Returns whether a specific rule session can start under the Day 15+ Free Forever floor. */
    fun canStartRule(hasFullAccess: Boolean, rule: FocusRule): Boolean =
        hasFullAccess || (rule.lockMode == FocusLockMode.FLEXIBLE && rule.anywhere)

    /** Returns whether Quick Focus can be opened and started. */
    fun canQuickFocus(hasProAccess: Boolean): Boolean = hasProAccess

    /** Returns whether a Quick Focus configuration is allowed under the Day 15+ Free Forever floor. */
    fun canQuickFocus(
        hasFullAccess: Boolean,
        minutes: Int,
        lockMode: FocusLockMode,
        isInterval: Boolean = false,
    ): Boolean {
        if (hasFullAccess) return true
        return !isInterval && minutes == FREE_SINGLE_DURATION_MINUTES && lockMode == FocusLockMode.FLEXIBLE
    }

    fun canUseLockMode(mode: FocusLockMode, hasFullAccess: Boolean): Boolean =
        hasFullAccess || mode == FocusLockMode.FLEXIBLE

    fun canUseDuration(minutes: Int, hasFullAccess: Boolean): Boolean =
        hasFullAccess || minutes == FREE_SINGLE_DURATION_MINUTES

    fun canUseIntervals(hasFullAccess: Boolean): Boolean = hasFullAccess

    fun canUsePlaceCondition(hasFullAccess: Boolean): Boolean = hasFullAccess

    fun canWriteJournal(hasFullAccess: Boolean): Boolean = hasFullAccess

    /**
     * Returns whether an active focus session can be ended early for free.
     * Always matches [hasActiveSession] and is never gated by Pro access.
     */
    fun canRestoreActiveSession(hasActiveSession: Boolean): Boolean = hasActiveSession

    /** Resolves effective Pro access, honoring [overrideValue] only when [isDebug] is true. */
    fun effectiveProAccess(
        actualProAccess: Boolean,
        isDebug: Boolean = BuildConfig.DEBUG,
        overrideValue: Boolean? = debugProOverride,
    ): Boolean = if (isDebug && overrideValue != null) overrideValue else actualProAccess
}

/**
 * Routing rules for the starter-access + Day 15+ Free Forever floor + contextual paywall flow:
 * - Days 1-14: full free starter access (Welcome -> first rule & setup -> Home).
 * - Day 15+: opens Paywall once with expiry summary & "Keep free basics"; once accepted,
 *   the Free Forever floor allows Home, Rule Editor, Settings, Insights (7d), and read-only Journal.
 * - An active focus session always exposes free Restore access over the paywall (BPR-08).
 */
internal object HardPaywallFlow {
    const val ROUTE_WELCOME = "welcome"
    const val ROUTE_PAYWALL = "paywall"
    const val ROUTE_ACCOUNT = "account"
    const val ROUTE_FEEDBACK = "feedback"
    const val ROUTE_EDIT = "edit"
    const val ROUTE_SETUP = "setup"
    const val ROUTE_HOME = "home"
    const val ROUTE_SETTINGS = "settings"
    const val ROUTE_QUICK = "quick"
    const val ROUTE_JOURNAL = "journal"

    /** True when the device has no completed onboarding, no saved rules, and healthy rule storage. */
    fun needsFirstRule(onboardingCompleted: Boolean, hasRules: Boolean, storageError: Boolean): Boolean =
        !onboardingCompleted && !hasRules && !storageError

    /** Initial route on activity launch. */
    fun initialRoute(
        hasProAccess: Boolean,
        hasActiveSession: Boolean,
        onboardingCompleted: Boolean,
        hasRules: Boolean,
        storageError: Boolean,
        hasPreviewPaywall: Boolean,
        starterAccessActive: Boolean = false,
        freeBasicsAccepted: Boolean = false,
    ): String {
        val hasAppAccess = hasProAccess || starterAccessActive
        return when {
            hasPreviewPaywall -> ROUTE_PAYWALL
            !hasAppAccess && hasActiveSession && !freeBasicsAccepted -> ROUTE_PAYWALL
            !hasProAccess && needsFirstRule(onboardingCompleted, hasRules, storageError) -> ROUTE_WELCOME
            !hasAppAccess && !freeBasicsAccepted -> ROUTE_PAYWALL
            needsFirstRule(onboardingCompleted, hasRules, storageError) -> ROUTE_EDIT
            else -> ROUTE_HOME
        }
    }

    /** Resolves requested route while honoring the Day 15+ Free Forever floor and active-session restore invariant. */
    fun resolveRoute(
        requestedRoute: String,
        hasProAccess: Boolean,
        hasActiveSession: Boolean,
        onboardingCompleted: Boolean,
        hasRules: Boolean,
        storageError: Boolean,
        hasPreviewPaywall: Boolean,
        starterAccessActive: Boolean = false,
        freeBasicsAccepted: Boolean = false,
    ): String {
        if (hasPreviewPaywall && requestedRoute in setOf(ROUTE_PAYWALL, ROUTE_ACCOUNT, ROUTE_FEEDBACK)) {
            return requestedRoute
        }
        val hasAppAccess = hasProAccess || starterAccessActive
        val floorOpen = hasAppAccess || freeBasicsAccepted
        if (!floorOpen) {
            if (hasActiveSession) {
                return if (requestedRoute in setOf(ROUTE_ACCOUNT, ROUTE_FEEDBACK)) requestedRoute else ROUTE_PAYWALL
            }
            return when (requestedRoute) {
                ROUTE_WELCOME -> if (needsFirstRule(onboardingCompleted, hasRules, storageError)) ROUTE_WELCOME else ROUTE_PAYWALL
                ROUTE_PAYWALL, ROUTE_ACCOUNT, ROUTE_FEEDBACK -> requestedRoute
                else -> ROUTE_PAYWALL
            }
        }
        if (requestedRoute == ROUTE_QUICK) return ROUTE_HOME
        return requestedRoute
    }

    /** Destination immediately after Pro/starter access unlocks setup. */
    fun postProRoute(
        onboardingCompleted: Boolean,
        hasRules: Boolean,
        storageError: Boolean,
        accessibilityConnected: Boolean,
    ): String = when {
        needsFirstRule(onboardingCompleted, hasRules, storageError) -> ROUTE_EDIT
        !onboardingCompleted && !accessibilityConnected -> ROUTE_SETUP
        else -> ROUTE_HOME
    }

    /** Destination after saving a rule in RuleEditorScreen. */
    fun afterRuleSavedRoute(firstTime: Boolean, accessibilityConnected: Boolean): String =
        if (firstTime && !accessibilityConnected) ROUTE_SETUP else ROUTE_HOME

    /** Safe destination when closing AccountScreen. */
    fun accountBackRoute(
        returnRoute: String,
        hasProAccess: Boolean,
        hasActiveSession: Boolean,
        onboardingCompleted: Boolean,
        hasRules: Boolean,
        storageError: Boolean,
        starterAccessActive: Boolean = false,
        freeBasicsAccepted: Boolean = false,
    ): String {
        if (hasProAccess || starterAccessActive || freeBasicsAccepted) {
            return if (returnRoute == ROUTE_QUICK) ROUTE_HOME else returnRoute
        }
        if (hasActiveSession) return ROUTE_PAYWALL
        return if (returnRoute == ROUTE_WELCOME && needsFirstRule(onboardingCompleted, hasRules, storageError)) {
            ROUTE_WELCOME
        } else {
            ROUTE_PAYWALL
        }
    }

    /** Whether the free active-session Restore access card must appear on top of the hard paywall. */
    fun showRestoreOverPaywall(hasProAccess: Boolean, hasActiveSession: Boolean): Boolean =
        !hasProAccess && ProAccessGate.canRestoreActiveSession(hasActiveSession)
}
