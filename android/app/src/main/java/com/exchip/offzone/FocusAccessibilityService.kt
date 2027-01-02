package com.exchip.offzone

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Precision detector that shields Offzone's Accessibility toggle and App Info screens during Deep Lock only. */
internal object SettingsTamperDetector {
    val SETTINGS_PACKAGES = setOf(
        "com.android.settings",
        "com.samsung.android.settings",
        "com.miui.securitycenter",
        "com.oplus.securitycenter",
        "com.coloros.safecenter",
        "com.iqoo.secure",
        "com.huawei.systemmanager",
    )

    private val DANGER_KEYWORDS = listOf(
        "accessibility", "force stop", "uninstall", "disable", "app info",
        "접근성", "강제 중지", "제거", "사용 중지", "앱 정보",
        "ユーザー補助", "強制停止", "アンインストール", "無効", "アプリ情報",
        "無障礙", "无障碍", "強行停止", "强行停止", "解除安裝", "卸载", "卸載", "停用", "應用程式資訊", "应用信息",
        "bedienungshilfen", "stopp erzwingen", "deinstallieren", "deaktivieren", "app-info",
        "accesibilidad", "forzar detención", "desinstalar", "desactivar", "información de la aplicación",
        "accessibilité", "forcer l'arrêt", "désinstaller", "désactiver", "informations sur l'application",
        "accessibilità", "termina", "disinstalla", "disattiva", "informazioni app",
        "acessibilidade", "forçar parada", "desinstalar", "desativar", "informações do app",
    )

    private val TARGET_CLASS_HINTS = listOf(
        "installedappdetails",
        "accessibilitysettings",
        "accessibilitydetails",
        "toggleaccessibility",
    )

    fun isSettingsPackage(packageName: String): Boolean = packageName in SETTINGS_PACKAGES

    fun shouldShield(
        packageName: String,
        className: String?,
        visibleTexts: List<String>,
        deepLockActive: Boolean,
    ): Boolean {
        if (!deepLockActive || packageName !in SETTINGS_PACKAGES) return false
        val normalizedTexts = visibleTexts.map { it.lowercase() }
        val mentionsOffzone = normalizedTexts.any { "offzone" in it }
        if (!mentionsOffzone) return false
        val normalizedClass = className.orEmpty().lowercase()
        val isTargetClass = TARGET_CLASS_HINTS.any { it in normalizedClass }
        val hasDangerKeyword = normalizedTexts.any { text -> DANGER_KEYWORDS.any { it in text } }
        return hasDangerKeyword || isTargetClass
    }
}

internal data class AppWindowCandidate(
    val packageName: String,
    val isActive: Boolean,
    val isFocused: Boolean,
    val layer: Int,
)

/** Pure policy determining when screen/unlock broadcasts and resolved foreground packages should be evaluated. */
internal object ForegroundUnlockPolicy {
    fun shouldEvaluateImmediately(action: String?, unlockedAndInteractive: Boolean): Boolean =
        unlockedAndInteractive && (action == Intent.ACTION_USER_PRESENT || action == Intent.ACTION_SCREEN_ON)

    fun shouldScheduleDelayedUnlockCheck(action: String?, unlockedAndInteractive: Boolean): Boolean =
        action == Intent.ACTION_USER_PRESENT ||
            (action == Intent.ACTION_SCREEN_ON && unlockedAndInteractive)

    fun shouldDispatchResolvedForeground(
        unlockedAndInteractive: Boolean,
        resolvedPackage: String?,
        currentForeground: String?,
    ): Boolean = unlockedAndInteractive && !resolvedPackage.isNullOrBlank() && resolvedPackage != currentForeground

    /**
     * Picks the visible foreground application package from Accessibility `TYPE_APPLICATION` windows.
     * Prefers active/focused windows, then falls back to the highest-layer non-transient application window
     * so OEM gesture-navigation transitions (e.g., swiping Home on One UI / Pixel) never leave stale foreground state.
     */
    fun selectForegroundCandidate(
        candidates: List<AppWindowCandidate>,
        imePackages: Set<String> = emptySet(),
    ): String? {
        val valid = candidates.filter { c ->
            c.packageName.isNotBlank() &&
                c.packageName !in imePackages &&
                c.packageName !in OpenCountTracker.TRANSIENT_OVERLAY_PACKAGES
        }
        val activeOrFocused = valid
            .filter { it.isActive || it.isFocused }
            .sortedWith(
                compareByDescending<AppWindowCandidate> { it.isActive }
                    .thenByDescending { it.isFocused }
                    .thenByDescending { it.layer },
            )
            .firstOrNull()
        if (activeOrFocused != null) return activeOrFocused.packageName
        return valid.maxByOrNull { it.layer }?.packageName
    }
}

class FocusAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var overlay: View? = null
    private var overlayLockMode: FocusLockMode? = null
    private var overlayReason: BlockReason? = null
    private var overlayOpenKey: String? = null
    private var timeLabel: TextView? = null
    private var foreground: String? = null
    private var foregroundClass: String? = null
    private var receiverRegistered = false
    private var overlayRetryCount = 0
    private var overlayRetryScheduled = false
    private var lastTamperScanMs = 0L
    private var lastWindowResolveMs = 0L
    private var lastImeRefreshMs = Long.MIN_VALUE
    private var cachedImePackages: Set<String> = emptySet()
    private var cachedGuardSprite: android.graphics.Bitmap? = null
    private var settingsTamperDetected = false
    private val windows by lazy { getSystemService(WindowManager::class.java) }

    private val userPresentCheckRunnable = Runnable {
        evaluateCurrentForegroundOnUnlock()
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val nowElapsed = SystemClock.elapsedRealtime()
            val action = intent?.action
            if (action == Intent.ACTION_SCREEN_OFF) {
                UsageLimitTracker.FallbackAccumulator.onScreenOff(this@FocusAccessibilityService, nowElapsed)
                FocusController.onScreenOff()
            }
            handler.removeCallbacks(userPresentCheckRunnable)
            // Never leave an overlay over the lock screen; evaluate foreground immediately on unlock.
            settingsTamperDetected = false
            foreground = null
            foregroundClass = null
            hideOverlay()
            FocusController.tick()
            val unlocked = isUnlockedAndInteractive()
            if (ForegroundUnlockPolicy.shouldEvaluateImmediately(action, unlocked)) {
                evaluateCurrentForegroundOnUnlock()
            }
            if (ForegroundUnlockPolicy.shouldScheduleDelayedUnlockCheck(action, unlocked)) {
                handler.postDelayed(userPresentCheckRunnable, USER_PRESENT_RECHECK_DELAY_MS)
            }
            if (action != Intent.ACTION_SCREEN_OFF && FocusController.needsBackgroundTicker()) {
                handler.removeCallbacks(ticker)
                handler.post(ticker)
            }
        }
    }

    private fun evaluateCurrentForegroundOnUnlock() {
        val unlocked = isUnlockedAndInteractive()
        if (!unlocked) return
        val nowElapsed = SystemClock.elapsedRealtime()
        val imePackages = currentImePackages(nowElapsed)
        val resolved = resolveActiveForegroundPackage(imePackages)
        if (ForegroundUnlockPolicy.shouldDispatchResolvedForeground(unlocked, resolved, foreground)) {
            dispatchForegroundPackage(resolved!!, null, nowElapsed, imePackages)
            return
        }
        if (resolved != null &&
            SettingsTamperDetector.isSettingsPackage(resolved) &&
            FocusController.isActiveDeepLock() &&
            !settingsTamperDetected
        ) {
            settingsTamperDetected = inspectSettingsTamper(resolved, foregroundClass)
            reconcile()
        }
    }

    private fun syncOwnAppForeground() {
        val sync = Runnable {
            if (!receiverRegistered) return@Runnable
            val nowElapsed = SystemClock.elapsedRealtime()
            if (isUnlockedAndInteractive()) {
                UsageLimitTracker.FallbackAccumulator.onForegroundPackage(this, packageName, nowElapsed)
            }
            settingsTamperDetected = false
            foreground = packageName
            foregroundClass = MainActivity::class.java.name
            reconcile()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) sync.run() else handler.post(sync)
    }

    private val ticker = object : Runnable {
        override fun run() {
            val nowElapsed = SystemClock.elapsedRealtime()
            val interactive = isUnlockedAndInteractive()
            if (interactive) {
                UsageLimitTracker.FallbackAccumulator.flushIfDue(this@FocusAccessibilityService, nowElapsed)
                val stateBefore = FocusController.state.value
                if (stateBefore.enabledRules.any { it.kind == RuleKind.OPEN_LIMIT }) {
                    val imePackages = currentImePackages(nowElapsed)
                    val resolved = resolveActiveForegroundPackage(imePackages)
                    if (ForegroundUnlockPolicy.shouldDispatchResolvedForeground(true, resolved, foreground)) {
                        dispatchForegroundPackage(resolved!!, null, nowElapsed, imePackages)
                    }
                }
            }
            FocusController.tick()
            reconcile()
            if (FocusController.needsBackgroundTicker()) {
                val state = FocusController.state.value
                val intervalMs = when {
                    state.session != null || state.intervalState != null -> 500L
                    state.enabledRules.any { it.kind == RuleKind.OPEN_LIMIT } -> 1_500L
                    else -> 5_000L
                }
                handler.postDelayed(this, intervalMs)
            }
        }
    }

    override fun onServiceConnected() {
        val prefs = AppSelection.preferences(this)
        if (!prefs.getBoolean("disclosure", false)) {
            // The user explicitly enabled Offzone in Android's system Accessibility confirmation dialog.
            // Never self-disable on connect; record consent so binding succeeds cleanly across reinstalls/direct Settings toggles.
            prefs.edit().putBoolean("disclosure", true).apply()
        }
        FocusController.initialize(this)
        FocusController.onChange = {
            handler.removeCallbacks(ticker)
            reconcile()
            if (FocusController.needsBackgroundTicker()) handler.post(ticker)
        }
        FocusController.onOwnAppForeground = {
            syncOwnAppForeground()
        }
        FocusController.connect()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(screenReceiver, filter)
        receiverRegistered = true
        if (isUnlockedAndInteractive()) {
            handler.post { evaluateCurrentForegroundOnUnlock() }
        }
        if (FocusController.needsBackgroundTicker()) handler.post(ticker)
    }

    private val overlayRetryRunnable = Runnable {
        overlayRetryScheduled = false
        reconcile()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) return
        val nowElapsed = SystemClock.elapsedRealtime()
        val eventPackage = event.packageName?.toString()
        val imePackages = currentImePackages(nowElapsed)

        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val packageName = eventPackage ?: return
            // Overlay events use our package too. Only the actual activity means the user opened Offzone.
            if (packageName == this.packageName && event.className?.toString() != MainActivity::class.java.name) return
            // On Samsung One UI, launching an app from Home or a Home folder can emit a trailing launcher
            // window event while the target app is already the active top window; ignore that flicker.
            val currentFg = foreground
            if (currentFg != null &&
                packageName != currentFg &&
                packageName in OpenCountTracker.homeLauncherPackages(this)
            ) {
                val resolved = resolveActiveForegroundPackage(imePackages)
                if (resolved == currentFg) {
                    return
                }
            }
            dispatchForegroundPackage(packageName, event.className?.toString(), nowElapsed, imePackages)
            return
        }

        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            val shouldThrottle = eventPackage == null ||
                eventPackage == foreground ||
                eventPackage == this.packageName ||
                eventPackage in imePackages ||
                eventPackage in OpenCountTracker.TRANSIENT_OVERLAY_PACKAGES
            if (shouldThrottle && nowElapsed - lastWindowResolveMs < WINDOW_RESOLVE_THROTTLE_MS) {
                if (eventPackage != null &&
                    SettingsTamperDetector.isSettingsPackage(eventPackage) &&
                    FocusController.isActiveDeepLock() &&
                    nowElapsed - lastTamperScanMs >= TAMPER_SCAN_THROTTLE_MS
                ) {
                    lastTamperScanMs = nowElapsed
                    foreground = eventPackage
                    foregroundClass = event.className?.toString() ?: foregroundClass
                    settingsTamperDetected = inspectSettingsTamper(eventPackage, foregroundClass)
                    reconcile()
                }
                return
            }
            lastWindowResolveMs = nowElapsed
        }

        val resolved = resolveActiveForegroundPackage(imePackages) ?: return
        if (resolved != foreground) {
            val className = if (resolved == eventPackage) event.className?.toString() else null
            dispatchForegroundPackage(resolved, className, nowElapsed, imePackages)
            return
        }
        if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            SettingsTamperDetector.isSettingsPackage(resolved) &&
            FocusController.isActiveDeepLock() &&
            nowElapsed - lastTamperScanMs >= TAMPER_SCAN_THROTTLE_MS
        ) {
            lastTamperScanMs = nowElapsed
            foregroundClass = (if (resolved == eventPackage) event.className?.toString() else null) ?: foregroundClass
            settingsTamperDetected = inspectSettingsTamper(resolved, foregroundClass)
            reconcile()
        }
    }

    private fun currentImePackages(nowElapsed: Long): Set<String> {
        if (nowElapsed - lastImeRefreshMs in 0..IME_CACHE_TTL_MS && cachedImePackages.isNotEmpty()) {
            return cachedImePackages
        }
        val imm = runCatching { getSystemService(InputMethodManager::class.java) }.getOrNull()
        val resolved = runCatching {
            buildSet {
                imm?.enabledInputMethodList?.forEach { add(it.packageName) }
                imm?.inputMethodList?.forEach { add(it.packageName) }
            }
        }.getOrDefault(emptySet())
        cachedImePackages = resolved
        lastImeRefreshMs = nowElapsed
        return resolved
    }

    @Suppress("DEPRECATION")
    private fun resolveActiveForegroundPackage(
        imePackages: Set<String> = currentImePackages(SystemClock.elapsedRealtime()),
    ): String? {
        val candidates = mutableListOf<AppWindowCandidate>()
        val appWindows = runCatching { getWindows() }.getOrNull().orEmpty()
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        for (window in appWindows) {
            val root = runCatching { window.root }.getOrNull() ?: continue
            val pkg = try {
                root.packageName?.toString()
            } finally {
                if (Build.VERSION.SDK_INT < 33) runCatching { root.recycle() }
            }
            if (!pkg.isNullOrBlank()) {
                candidates.add(
                    AppWindowCandidate(
                        packageName = pkg,
                        isActive = window.isActive,
                        isFocused = window.isFocused,
                        layer = window.layer,
                    ),
                )
            }
        }
        ForegroundUnlockPolicy.selectForegroundCandidate(candidates, imePackages)?.let { return it }
        val activeRoot = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        return try {
            val windowType = runCatching { activeRoot.window?.type }.getOrNull()
            if (windowType != null && windowType != AccessibilityWindowInfo.TYPE_APPLICATION) {
                return null
            }
            val pkg = activeRoot.packageName?.toString() ?: return null
            when {
                pkg in imePackages || pkg in OpenCountTracker.TRANSIENT_OVERLAY_PACKAGES -> null
                pkg == this.packageName && overlay != null && windowType == null -> null
                else -> pkg
            }
        } finally {
            if (Build.VERSION.SDK_INT < 33) runCatching { activeRoot.recycle() }
        }
    }

    private fun dispatchForegroundPackage(
        packageName: String,
        className: String?,
        nowElapsed: Long,
        imePackages: Set<String>,
    ) {
        val isTransient = packageName in imePackages || packageName in OpenCountTracker.TRANSIENT_OVERLAY_PACKAGES
        val unlocked = isUnlockedAndInteractive()
        if (unlocked && !isTransient) {
            UsageLimitTracker.FallbackAccumulator.onForegroundPackage(this, packageName, nowElapsed)
        }
        FocusController.tick()
        if (unlocked) {
            FocusController.onForegroundPackage(packageName, imePackages, nowElapsed)
        }
        if (!isTransient) {
            foreground = packageName
            foregroundClass = className
            settingsTamperDetected = if (SettingsTamperDetector.isSettingsPackage(packageName) && FocusController.isActiveDeepLock()) {
                inspectSettingsTamper(packageName, foregroundClass)
            } else {
                false
            }
        }
        reconcile()
    }

    private fun inspectSettingsTamper(packageName: String, className: String?): Boolean {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return false
        val texts = ArrayList<String>(64)
        collectNodeTexts(root, texts, depth = 0, maxNodes = 120, maxDepth = 10)
        return SettingsTamperDetector.shouldShield(
            packageName = packageName,
            className = className,
            visibleTexts = texts,
            deepLockActive = FocusController.isActiveDeepLock(),
        )
    }

    @Suppress("DEPRECATION")
    private fun collectNodeTexts(
        node: AccessibilityNodeInfo?,
        out: MutableList<String>,
        depth: Int,
        maxNodes: Int,
        maxDepth: Int,
    ) {
        if (node == null || depth > maxDepth || out.size >= maxNodes) return
        node.text?.toString()?.takeIf { it.isNotBlank() }?.let(out::add)
        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(out::add)
        for (i in 0 until node.childCount) {
            if (out.size >= maxNodes) break
            val child = node.getChild(i) ?: continue
            try {
                collectNodeTexts(child, out, depth + 1, maxNodes, maxDepth)
            } finally {
                if (Build.VERSION.SDK_INT < 33) runCatching { child.recycle() }
            }
        }
    }

    private fun isUnlockedAndInteractive(): Boolean =
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
            getSystemService(PowerManager::class.java).isInteractive

    private fun reconcile() {
        val packageName = foreground
        val nowElapsed = SystemClock.elapsedRealtime()
        val unlocked = isUnlockedAndInteractive()
        val tamperMatch = if (unlocked && packageName != null &&
            SettingsTamperDetector.isSettingsPackage(packageName) &&
            settingsTamperDetected && FocusController.isActiveDeepLock()
        ) {
            val remaining = FocusController.activeDeepLockRemainingMillis(nowElapsed).coerceAtLeast(1_000L)
            BlockingMatch(
                packageName = packageName,
                lockMode = FocusLockMode.DEEP_LOCK,
                remainingMillis = remaining,
                reason = BlockReason.SETTINGS_TAMPER,
            )
        } else {
            null
        }
        val match = tamperMatch ?: if (unlocked && packageName != null) {
            FocusController.blockingMatchFor(packageName, nowElapsed)
        } else {
            null
        }
        if (match == null) {
            hideOverlay()
            return
        }
        val nextOpenKey = if (match.reason == BlockReason.OPEN_LIMIT) {
            "${match.packageName}|${match.openUsed}|${match.openLimit}"
        } else {
            null
        }
        if (overlay != null && (overlayLockMode != match.lockMode || overlayReason != match.reason || overlayOpenKey != nextOpenKey)) {
            hideOverlay()
        }
        if (overlay == null && !overlayRetryScheduled) showOverlay(match)
        if (match.reason == BlockReason.OPEN_LIMIT) {
            timeLabel?.text = getString(R.string.shield_open_limit_next_in, formatOpenLimitDuration(this, match.remainingMillis))
        } else {
            val seconds = (match.remainingMillis + 999L) / 1000L
            val formatted = if (seconds >= 3600L) {
                "%d:%02d:%02d".format(seconds / 3600L, (seconds % 3600L) / 60L, seconds % 60L)
            } else {
                "%d:%02d".format(seconds / 60L, seconds % 60L)
            }
            timeLabel?.text = getString(R.string.remaining, formatted)
        }
    }

    private fun showOverlay(match: BlockingMatch) {
        val lockMode = match.lockMode
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val bgColor = if (isDark) DARK_BG else LIGHT_BG
        val surfaceColor = if (isDark) DARK_SURFACE else LIGHT_SURFACE
        val primaryColor = if (isDark) DARK_PRIMARY else LIGHT_PRIMARY
        val onPrimaryColor = if (isDark) DARK_ON_PRIMARY else LIGHT_ON_PRIMARY
        val dangerColor = if (isDark) DARK_DANGER else LIGHT_DANGER
        val lineColor = if (isDark) DARK_LINE else LIGHT_LINE
        val inkColor = if (isDark) DARK_INK else LIGHT_INK
        val inkMutedColor = if (isDark) DARK_INK_MUTED else LIGHT_INK_MUTED
        val density = resources.displayMetrics.density
        val pad = (24 * density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(bgColor)
        }
        val overlayFont = Typeface.SANS_SERIF
        fun label(text: String, size: Float, bold: Boolean = false, color: Int = inkColor) = TextView(this).apply {
            this.text = text
            textSize = size
            gravity = Gravity.CENTER
            setTextColor(color)
            setTypeface(overlayFont, if (bold) Typeface.BOLD else Typeface.NORMAL)
            if (bold) fontFeatureSettings = "tnum"
            setPadding(0, pad / 3, 0, pad / 3)
            layout.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        label(getString(R.string.app_name), 15f, bold = true, color = inkMutedColor)

        // Crisp nearest-neighbor 16-bit Pixel Guardian Nook sprite (cached once; zero main-thread decode churn)
        val guardBmp = cachedGuardSprite ?: run {
            val spriteOpts = BitmapFactory.Options().apply { inScaled = false }
            BitmapFactory.decodeResource(resources, R.drawable.nook_px_cat_guard, spriteOpts)
                ?.also { cachedGuardSprite = it }
        }
        guardBmp?.let { bmp ->
            val spriteDrawable = BitmapDrawable(resources, bmp).apply {
                isFilterBitmap = false
                setAntiAlias(false)
            }
            val spriteSize = (112 * density).toInt()
            val spriteView = ImageView(this).apply {
                setImageDrawable(spriteDrawable)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = getString(R.string.nook_description)
            }
            layout.addView(
                spriteView,
                LinearLayout.LayoutParams(spriteSize, spriteSize).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = (8 * density).toInt()
                    bottomMargin = (8 * density).toInt()
                },
            )
        }

        val titleText = when {
            match.reason == BlockReason.OPEN_LIMIT -> getString(
                R.string.shield_open_limit_title,
                match.openUsed ?: 0,
                match.openLimit ?: 0,
            )
            match.reason == BlockReason.DAILY_LIMIT -> getString(R.string.shield_daily_limit_title)
            lockMode == FocusLockMode.DEEP_LOCK -> getString(R.string.shield_deep_lock_title)
            else -> getString(R.string.blocked_title)
        }
        val bodyRes = when {
            match.reason == BlockReason.OPEN_LIMIT && lockMode == FocusLockMode.COOLDOWN -> R.string.shield_cooldown_subtitle
            match.reason == BlockReason.OPEN_LIMIT -> R.string.shield_open_limit_subtitle
            match.reason == BlockReason.DAILY_LIMIT -> R.string.shield_daily_limit_subtitle
            lockMode == FocusLockMode.DEEP_LOCK -> R.string.shield_deep_lock_subtitle
            lockMode == FocusLockMode.COOLDOWN -> R.string.shield_cooldown_subtitle
            else -> R.string.blocked_body
        }
        val isStrictAlert = match.reason == BlockReason.OPEN_LIMIT || lockMode == FocusLockMode.DEEP_LOCK
        label(titleText, 26f, bold = true, color = inkColor)
        label(getString(bodyRes), 15.5f, bold = false, color = inkMutedColor)
        timeLabel = label("", 22f, bold = true, color = if (isStrictAlert) dangerColor else inkColor)
        fun button(text: Int, primary: Boolean, action: () -> Unit) {
            val shape = GradientDrawable().apply {
                cornerRadius = 16 * density
                setColor(if (primary) primaryColor else surfaceColor)
                if (!primary) setStroke((1.5f * density).toInt().coerceAtLeast(1), lineColor)
            }
            layout.addView(Button(this).apply {
                setText(text)
                isAllCaps = false
                textSize = 16f
                setTypeface(overlayFont, Typeface.BOLD)
                setTextColor(if (primary) onPrimaryColor else inkColor)
                stateListAnimator = null
                background = RippleDrawable(
                    ColorStateList.valueOf(if (primary) Color.argb(48, 16, 185, 129) else Color.argb(32, 17, 19, 21)),
                    shape,
                    null,
                )
                minHeight = (54 * density).toInt()
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (14 * density).toInt() })
        }
        button(R.string.go_home, primary = true) {
            // Keep the shield if Android rejects navigation.
            if (performGlobalAction(GLOBAL_ACTION_HOME)) {
                settingsTamperDetected = false
                foreground = null
                foregroundClass = null
                hideOverlay()
            }
        }
        if (lockMode == FocusLockMode.FLEXIBLE) {
            button(R.string.restore, primary = false) {
                val restored = if (match.reason == BlockReason.OPEN_LIMIT && match.ruleId != null) {
                    FocusController.restoreRuleByUser(match.ruleId, match.packageName)
                } else {
                    match.ruleId?.let { FocusController.restoreRuleByUser(it) }
                        ?: FocusController.restoreQuickFocusByUser()
                }
                if (!restored && FocusController.state.value.intervalState?.isBlocking == true &&
                    FocusController.state.value.intervalState?.lockMode == FocusLockMode.FLEXIBLE
                ) {
                    FocusController.endIntervalCycle()
                }
            }
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(bgColor)
            addView(layout, android.widget.FrameLayout.LayoutParams(-1, -2))
            setOnApplyWindowInsetsListener { _, insets ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    layout.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
                } else {
                    @Suppress("DEPRECATION")
                    layout.setPadding(
                        pad + insets.systemWindowInsetLeft,
                        pad + insets.systemWindowInsetTop,
                        pad + insets.systemWindowInsetRight,
                        pad + insets.systemWindowInsetBottom,
                    )
                }
                insets
            }
        }
        try {
            windows.addView(
                scroll,
                WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.OPAQUE,
                ),
            )
            scroll.post { scroll.requestApplyInsets() }
            overlay = scroll
            overlayLockMode = lockMode
            overlayReason = match.reason
            overlayOpenKey = if (match.reason == BlockReason.OPEN_LIMIT) {
                "${match.packageName}|${match.openUsed}|${match.openLimit}"
            } else {
                null
            }
            overlayRetryCount = 0
        } catch (err: RuntimeException) {
            // Never stop an active or Deep Lock session because one overlay attach failed transiently.
            Log.w(TAG, "Overlay addView failed (attempt ${overlayRetryCount + 1}/$MAX_OVERLAY_RETRIES)", err)
            overlay = null
            timeLabel = null
            overlayLockMode = null
            overlayReason = null
            overlayOpenKey = null
            if (overlayRetryCount < MAX_OVERLAY_RETRIES && !overlayRetryScheduled) {
                val delayMs = OVERLAY_RETRY_BASE_MS shl overlayRetryCount
                overlayRetryCount++
                overlayRetryScheduled = true
                handler.postDelayed(overlayRetryRunnable, delayMs)
            }
        }
    }

    private fun hideOverlay() {
        handler.removeCallbacks(overlayRetryRunnable)
        overlayRetryScheduled = false
        overlayRetryCount = 0
        overlay?.let { view -> runCatching { windows.removeViewImmediate(view) } }
        overlay = null
        overlayLockMode = null
        overlayReason = null
        overlayOpenKey = null
        timeLabel = null
    }

    private companion object {
        const val TAG = "FocusA11yService"
        const val MAX_OVERLAY_RETRIES = 3
        const val OVERLAY_RETRY_BASE_MS = 250L
        const val USER_PRESENT_RECHECK_DELAY_MS = 200L
        const val TAMPER_SCAN_THROTTLE_MS = 120L
        const val WINDOW_RESOLVE_THROTTLE_MS = 150L
        const val IME_CACHE_TTL_MS = 30_000L
        // Swiss Studio Minimal palette matching OffzoneTheme.kt; this overlay is plain Views, outside Compose.
        val LIGHT_BG = Color.rgb(0xF6, 0xF7, 0xF8)
        val LIGHT_SURFACE = Color.rgb(0xFF, 0xFF, 0xFF)
        val LIGHT_PRIMARY = Color.rgb(0x11, 0x13, 0x15)
        val LIGHT_ON_PRIMARY = Color.rgb(0xFF, 0xFF, 0xFF)
        val LIGHT_DANGER = Color.rgb(0xE1, 0x1D, 0x48)
        val LIGHT_LINE = Color.rgb(0xCD, 0xD3, 0xDC)
        val LIGHT_INK = Color.rgb(0x11, 0x13, 0x15)
        val LIGHT_INK_MUTED = Color.rgb(0x66, 0x70, 0x85)
        val DARK_BG = Color.rgb(0x10, 0x12, 0x14)
        val DARK_SURFACE = Color.rgb(0x18, 0x1B, 0x20)
        val DARK_PRIMARY = Color.rgb(0xF4, 0xF5, 0xF7)
        val DARK_ON_PRIMARY = Color.rgb(0x10, 0x12, 0x14)
        val DARK_DANGER = Color.rgb(0xF4, 0x3F, 0x5E)
        val DARK_LINE = Color.rgb(0x39, 0x40, 0x4C)
        val DARK_INK = Color.rgb(0xF4, 0xF5, 0xF7)
        val DARK_INK_MUTED = Color.rgb(0x98, 0xA0, 0xAC)
    }

    override fun onInterrupt() {
        // Accessibility interruptions are transient; never stop active focus or Deep Lock sessions.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanUp()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanUp()
        super.onDestroy()
    }

    private fun cleanUp() {
        UsageLimitTracker.FallbackAccumulator.onScreenOff(this, SystemClock.elapsedRealtime())
        FocusController.onScreenOff()
        handler.removeCallbacksAndMessages(null)
        hideOverlay()
        cachedGuardSprite = null
        settingsTamperDetected = false
        foreground = null
        foregroundClass = null
        if (receiverRegistered) {
            unregisterReceiver(screenReceiver)
            receiverRegistered = false
        }
        FocusController.disconnect()
    }
}
