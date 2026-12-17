package com.exchip.offzone

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class FocusAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var overlay: View? = null
    private var overlayLockMode: FocusLockMode? = null
    private var overlayReason: BlockReason? = null
    private var timeLabel: TextView? = null
    private var foreground: String? = null
    private var receiverRegistered = false
    private val windows by lazy { getSystemService(WindowManager::class.java) }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val nowElapsed = SystemClock.elapsedRealtime()
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                UsageLimitTracker.FallbackAccumulator.onScreenOff(this@FocusAccessibilityService, nowElapsed)
            }
            // Never leave an overlay over the lock screen; wait for the next app event on unlock.
            foreground = null
            hideOverlay()
            FocusController.tick()
            if (intent?.action != Intent.ACTION_SCREEN_OFF && FocusController.needsBackgroundTicker()) {
                handler.removeCallbacks(ticker)
                handler.post(ticker)
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            val nowElapsed = SystemClock.elapsedRealtime()
            val interactive = isUnlockedAndInteractive()
            if (interactive) {
                UsageLimitTracker.FallbackAccumulator.flushIfDue(this@FocusAccessibilityService, nowElapsed)
            }
            FocusController.tick()
            reconcile()
            if (FocusController.needsBackgroundTicker()) {
                val state = FocusController.state.value
                val intervalMs = if (state.session != null || state.intervalState != null) 500L else 5_000L
                handler.postDelayed(this, intervalMs)
            }
        }
    }

    override fun onServiceConnected() {
        if (!AppSelection.preferences(this).getBoolean("disclosure", false)) {
            disableSelf()
            return
        }
        FocusController.initialize(this)
        FocusController.connect()
        FocusController.onChange = {
            handler.removeCallbacks(ticker)
            reconcile()
            if (FocusController.needsBackgroundTicker()) handler.post(ticker)
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(screenReceiver, filter)
        receiverRegistered = true
        if (FocusController.needsBackgroundTicker()) handler.post(ticker)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val packageName = event.packageName?.toString() ?: return
        // Overlay events use our package too. Only the actual activity means the user opened Offzone.
        if (packageName == this.packageName && event.className?.toString() != MainActivity::class.java.name) return
        val nowElapsed = SystemClock.elapsedRealtime()
        val isIme = runCatching {
            getSystemService(InputMethodManager::class.java)?.enabledInputMethodList?.any { it.packageName == packageName } == true
        }.getOrDefault(false)
        if (isUnlockedAndInteractive() && !isIme) {
            UsageLimitTracker.FallbackAccumulator.onForegroundPackage(this, packageName, nowElapsed)
        }
        FocusController.tick()
        foreground = packageName
        reconcile()
    }

    private fun isUnlockedAndInteractive(): Boolean =
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
            getSystemService(PowerManager::class.java).isInteractive

    private fun reconcile() {
        val packageName = foreground
        val nowElapsed = SystemClock.elapsedRealtime()
        val unlocked = isUnlockedAndInteractive()
        val match = if (unlocked && packageName != null) {
            FocusController.blockingMatchFor(packageName, nowElapsed)
        } else {
            null
        }
        if (match == null) {
            hideOverlay()
            return
        }
        if (overlay != null && (overlayLockMode != match.lockMode || overlayReason != match.reason)) {
            hideOverlay()
        }
        if (overlay == null) showOverlay(match)
        val seconds = (match.remainingMillis + 999L) / 1000L
        val formatted = if (seconds >= 3600L) {
            "%d:%02d:%02d".format(seconds / 3600L, (seconds % 3600L) / 60L, seconds % 60L)
        } else {
            "%d:%02d".format(seconds / 60L, seconds % 60L)
        }
        timeLabel?.text = getString(R.string.remaining, formatted)
    }

    private fun showOverlay(match: BlockingMatch) {
        val lockMode = match.lockMode
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val bgColor = if (isDark) DARK_BG else BUTTER
        val surfaceColor = if (isDark) DARK_SURFACE else IVORY
        val primaryColor = if (isDark) DARK_SAGE else PINE
        val onPrimaryColor = if (isDark) DARK_ON_SAGE else BUTTER
        val lineColor = if (isDark) DARK_LINE else PINE_LINE
        val inkColor = if (isDark) DARK_INK else INK
        val pad = (24 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(bgColor)
        }
        val overlayFont = Typeface.SANS_SERIF
        fun label(text: String, size: Float, bold: Boolean = false) = TextView(this).apply {
            this.text = text
            textSize = size
            gravity = Gravity.CENTER
            setTextColor(inkColor)
            setTypeface(overlayFont, if (bold) Typeface.BOLD else Typeface.NORMAL)
            if (bold) fontFeatureSettings = "tnum"
            setPadding(0, pad / 2, 0, pad / 2)
            layout.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        label(getString(R.string.app_name), 16f, bold = false)
        val titleRes = when {
            match.reason == BlockReason.DAILY_LIMIT -> R.string.shield_daily_limit_title
            lockMode == FocusLockMode.DEEP_LOCK -> R.string.shield_deep_lock_title
            else -> R.string.blocked_title
        }
        val bodyRes = when {
            match.reason == BlockReason.DAILY_LIMIT -> R.string.shield_daily_limit_subtitle
            lockMode == FocusLockMode.DEEP_LOCK -> R.string.shield_deep_lock_subtitle
            lockMode == FocusLockMode.COOLDOWN -> R.string.shield_cooldown_subtitle
            else -> R.string.blocked_body
        }
        label(getString(titleRes), 28f, bold = true)
        label(getString(bodyRes), 16f)
        timeLabel = label("", 22f, bold = true)
        fun button(text: Int, primary: Boolean, action: () -> Unit) {
            val density = resources.displayMetrics.density
            val shape = GradientDrawable().apply {
                cornerRadius = 28 * density
                setColor(if (primary) primaryColor else surfaceColor)
                if (!primary) setStroke((1 * density).toInt(), lineColor)
            }
            layout.addView(Button(this).apply {
                setText(text)
                isAllCaps = false
                textSize = 16f
                setTypeface(overlayFont, Typeface.BOLD)
                setTextColor(if (primary) onPrimaryColor else inkColor)
                stateListAnimator = null
                background = RippleDrawable(
                    ColorStateList.valueOf(if (primary) Color.argb(60, 247, 240, 199) else Color.argb(40, 61, 91, 63)),
                    shape,
                    null,
                )
                minHeight = (56 * density).toInt()
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (12 * density).toInt() })
        }
        button(R.string.go_home, primary = true) {
            // Keep the shield if Android rejects navigation.
            if (performGlobalAction(GLOBAL_ACTION_HOME)) {
                foreground = null
                hideOverlay()
            }
        }
        if (lockMode == FocusLockMode.FLEXIBLE) {
            button(R.string.restore, primary = false) {
                val restored = match.ruleId?.let { FocusController.restoreRuleByUser(it) }
                    ?: FocusController.restoreQuickFocusByUser()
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
        } catch (_: RuntimeException) {
            timeLabel = null
            overlayLockMode = null
            overlayReason = null
            FocusController.stop(R.string.blocking_error)
        }
    }

    private fun hideOverlay() {
        overlay?.let { view -> runCatching { windows.removeViewImmediate(view) } }
        overlay = null
        overlayLockMode = null
        overlayReason = null
        timeLabel = null
    }

    private companion object {
        // Same Light/Night Sanctuary palette as OffzoneTheme.kt; this overlay is plain Views, outside Compose.
        val BUTTER = Color.rgb(247, 240, 199)
        val IVORY = Color.rgb(250, 247, 232)
        val PINE = Color.rgb(61, 91, 63)
        val PINE_LINE = Color.argb(71, 61, 91, 63)
        val INK = Color.rgb(31, 42, 34)
        val DARK_BG = Color.rgb(17, 23, 19)
        val DARK_SURFACE = Color.rgb(26, 35, 29)
        val DARK_SAGE = Color.rgb(155, 194, 158)
        val DARK_ON_SAGE = Color.rgb(16, 26, 18)
        val DARK_LINE = Color.argb(90, 155, 194, 158)
        val DARK_INK = Color.rgb(242, 239, 228)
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
        handler.removeCallbacksAndMessages(null)
        hideOverlay()
        foreground = null
        if (receiverRegistered) {
            unregisterReceiver(screenReceiver)
            receiverRegistered = false
        }
        FocusController.disconnect()
    }
}
