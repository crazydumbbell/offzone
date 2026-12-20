package com.exchip.offzone

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProPaywallGateUiTest {
    @Test fun hardPaywallCoversAppWhileActiveSessionRestoreRemainsFree() {
        assumeTrue("Isolated emulator only", Build.MODEL.contains("sdk") || Build.FINGERPRINT.contains("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        instrumentation.runOnMainSync { FocusController.initialize(context) }
        assumeTrue("Do not interrupt active focus", FocusController.state.value.session == null)
        assumeTrue("Preserve unreadable user data", !FocusController.ruleStore.error.value)
        val originalConnected = FocusController.state.value.connected
        val onboarding = context.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
        val rules = context.getSharedPreferences("rules", Context.MODE_PRIVATE)
        val starter = context.getSharedPreferences("starter_access", Context.MODE_PRIVATE)
        val originalOnboarding = onboarding.all.toMap()
        val originalRules = rules.all.toMap()
        val originalStarter = starter.all.toMap()
        val originalStarterOverride = StarterAccess.debugExpiredOverride
        fun visible(selector: BySelector): Boolean {
            if (Build.VERSION.SDK_INT >= 33) {
                instrumentation.getUiAutomation(androidx.test.uiautomator.Configurator.getInstance().uiAutomationFlags).clearCache()
            }
            return device.hasObject(selector)
        }
        fun awaitSelector(selector: BySelector, label: String, timeout: Long = 8_000) {
            val deadline = SystemClock.elapsedRealtime() + timeout
            while (SystemClock.elapsedRealtime() < deadline) {
                if (visible(selector)) return
                SystemClock.sleep(150)
            }
            assertTrue("Missing $label", visible(selector))
        }
        fun click(selector: BySelector, label: String) {
            repeat(5) {
                if (!visible(selector)) {
                    device.swipe(device.displayWidth / 2, device.displayHeight * 4 / 5,
                        device.displayWidth / 2, device.displayHeight / 3, 40)
                    device.waitForIdle(1_000)
                    SystemClock.sleep(300)
                }
            }
            awaitSelector(selector, label)
            val target = device.findObject(selector) ?: device.wait(androidx.test.uiautomator.Until.findObject(selector), 5_000)
            assertNotNull("Missing $label", target)
            target!!.click()
            device.waitForIdle(1_000)
        }
        try {
            val sampleRule = FocusRule(
                name = "Locked test rule",
                packages = setOf(instrumentation.context.packageName),
                startMinutes = 9 * 60,
                endMinutes = 17 * 60,
                latitude = 0.0,
                longitude = 0.0,
                anywhere = true,
            )
            instrumentation.runOnMainSync {
                StarterAccess.debugExpiredOverride = true
                FocusController.pauseRule()
                assertTrue(rules.edit().clear().commit())
                assertTrue(starter.edit().putBoolean("free_basics_accepted", false).commit())
                assertTrue(OnboardingProfile.complete(context))
                assertTrue(FocusController.ruleStore.save(sampleRule))
            }
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .putExtra(ProAccessGate.EXTRA_DEBUG_PRO, false)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            awaitSelector(By.text(context.getString(R.string.onboarding_sign_in)), "paywall sign in")
            awaitSelector(By.text(context.getString(R.string.account_restore)), "paywall restore")
            assertFalse("Non-Pro must never reach Home", visible(By.text(context.getString(R.string.home_your_space))))
            assertFalse("Idle paywall must never show Restore access", visible(By.text(context.getString(R.string.restore))))

            // Safety Invariant: an active focus session ALWAYS shows Restore access over the paywall even without Pro.
            instrumentation.runOnMainSync {
                FocusController.connect()
                assertTrue(FocusController.start(setOf(instrumentation.context.packageName), ProAccessGate.FREE_SINGLE_DURATION_MINUTES, lockMode = FocusLockMode.FLEXIBLE))
            }
            awaitSelector(By.text(context.getString(R.string.home_in_focus)), "in focus")
            awaitSelector(By.text(context.getString(R.string.restore)), "restore access")
            click(By.text(context.getString(R.string.restore)), "restore access")
            awaitSelector(By.text(context.getString(R.string.onboarding_sign_in)), "paywall after restore")
            assertNull(FocusController.state.value.session)
            assertFalse("Idle paywall must hide Restore access after stopping", visible(By.text(context.getString(R.string.restore))))
            assertFalse("Stopping session without Pro must remain on paywall", visible(By.text(context.getString(R.string.home_your_space))))
        } finally {
            ProAccessGate.debugProOverride = null
            StarterAccess.debugExpiredOverride = originalStarterOverride
            instrumentation.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .toList().forEach { it.finish() }
                FocusController.stop()
                FocusController.pauseRule()
                if (!originalConnected) FocusController.disconnect()
                restore(onboarding, originalOnboarding)
                restore(rules, originalRules)
                restore(starter, originalStarter)
            }
        }
    }

    @Test fun expiredStarterFreeForeverFloorAllowsHomeWhileGatingPro() {
        assumeTrue("Isolated emulator only", Build.MODEL.contains("sdk") || Build.FINGERPRINT.contains("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        instrumentation.runOnMainSync { FocusController.initialize(context) }
        assumeTrue("Do not interrupt active focus", FocusController.state.value.session == null)
        val onboarding = context.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
        val rules = context.getSharedPreferences("rules", Context.MODE_PRIVATE)
        val starter = context.getSharedPreferences("starter_access", Context.MODE_PRIVATE)
        val originalOnboarding = onboarding.all.toMap()
        val originalRules = rules.all.toMap()
        val originalStarter = starter.all.toMap()
        val originalStarterOverride = StarterAccess.debugExpiredOverride
        fun visible(selector: BySelector): Boolean {
            if (Build.VERSION.SDK_INT >= 33) {
                instrumentation.getUiAutomation(androidx.test.uiautomator.Configurator.getInstance().uiAutomationFlags).clearCache()
            }
            return device.hasObject(selector)
        }
        fun awaitSelector(selector: BySelector, label: String, timeout: Long = 10_000) {
            val deadline = SystemClock.elapsedRealtime() + timeout
            while (SystemClock.elapsedRealtime() < deadline) {
                if (visible(selector)) return
                SystemClock.sleep(150)
            }
            assertTrue("Missing $label", visible(selector))
        }
        fun click(selector: BySelector, label: String) {
            repeat(5) {
                if (!visible(selector)) {
                    device.swipe(
                        device.displayWidth / 2,
                        device.displayHeight * 4 / 5,
                        device.displayWidth / 2,
                        device.displayHeight / 3,
                        40,
                    )
                    device.waitForIdle(1_000)
                    SystemClock.sleep(300)
                }
            }
            awaitSelector(selector, label)
            val target = device.findObject(selector) ?: device.wait(androidx.test.uiautomator.Until.findObject(selector), 5_000)
            assertNotNull("Missing $label", target)
            target!!.click()
            device.waitForIdle(1_000)
        }
        try {
            instrumentation.runOnMainSync {
                StarterAccess.debugExpiredOverride = true
                FocusController.pauseRule()
                assertTrue(rules.edit().clear().commit())
                assertTrue(starter.edit().putBoolean("free_basics_accepted", false).commit())
                assertTrue(OnboardingProfile.complete(context))
            }
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .putExtra(ProAccessGate.EXTRA_DEBUG_PRO, false)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            awaitSelector(By.text(context.getString(R.string.starter_expired_title)), "expired starter title", 12_000)
            awaitSelector(By.text(context.getString(R.string.pro_benefit_plan)), "3.0.1 benefit row")
            awaitSelector(By.text(context.getString(R.string.free_basics_continue)), "continue with free basics")
            assertFalse("Expired paywall must hide Start free trial", visible(By.text(context.getString(R.string.pro_start_trial))))
            assertFalse("Expired paywall must hide Due today", visible(By.textContains("Due today")))
            device.findObject(By.text(context.getString(R.string.free_basics_continue)))!!.click()
            device.waitForIdle(1_000)
            awaitSelector(By.text(context.getString(R.string.home_your_space)), "home after free basics")
            awaitSelector(By.text(context.getString(R.string.free_basics_badge)), "free basics badge")
            assertFalse("Quick focus mode UI must be removed", visible(By.text(context.getString(R.string.focus_mode_single))))
            assertFalse("Intervals mode UI must be removed", visible(By.text(context.getString(R.string.focus_mode_intervals))))
            assertTrue(StarterAccess.freeBasicsAccepted(context))
            // Gating Pro from Free Basics via Rule Editor (Deep Lock requires Pro).
            click(By.text(context.getString(R.string.tab_rules)), "rules tab")
            click(By.text(context.getString(R.string.home_new_rule)), "new rule")
            click(By.text(context.getString(R.string.editor_apps_choose)), "choose apps")
            click(By.text("Focus test app"), "pick focus test app")
            click(By.text(context.getString(R.string.done)), "done apps")
            click(By.text(context.getString(R.string.onboarding_continue)), "continue editor")
            click(By.text(context.getString(R.string.lock_mode_flexible_title)), "lock mode pill")
            click(By.text(context.getString(R.string.lock_mode_deep_title)), "pro deep lock option")
            awaitSelector(By.text(context.getString(R.string.pro_benefit_plan)), "paywall opened from gated lock mode")
            awaitSelector(By.text(context.getString(R.string.pro_benefit_review)), "updated 3.1.1 benefit review")
        } finally {
            ProAccessGate.debugProOverride = null
            StarterAccess.debugExpiredOverride = originalStarterOverride
            instrumentation.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .toList().forEach { it.finish() }
                FocusController.pauseRule()
                restore(onboarding, originalOnboarding)
                restore(rules, originalRules)
                restore(starter, originalStarter)
            }
        }
    }

    @Test fun expiredPreviewPaywallShowsRealPricesAndFreeBasicsWithoutTrialCopy() {
        assumeTrue("Isolated emulator only", Build.MODEL.contains("sdk") || Build.FINGERPRINT.contains("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        fun visible(selector: BySelector): Boolean {
            if (Build.VERSION.SDK_INT >= 33) {
                instrumentation.getUiAutomation(androidx.test.uiautomator.Configurator.getInstance().uiAutomationFlags).clearCache()
            }
            return device.hasObject(selector)
        }
        fun awaitSelector(selector: BySelector, label: String, timeout: Long = 8_000) {
            val deadline = SystemClock.elapsedRealtime() + timeout
            while (SystemClock.elapsedRealtime() < deadline) {
                if (visible(selector)) return
                SystemClock.sleep(150)
            }
            assertTrue("Missing $label", visible(selector))
        }
        try {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .putExtra("offzone_preview_paywall", "expired")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            awaitSelector(By.text(context.getString(R.string.starter_expired_title)), "expired starter title")
            awaitSelector(By.textContains("$29.99"), "yearly price")
            awaitSelector(By.textContains("$89.99"), "lifetime price")
            awaitSelector(By.textContains("$4.99"), "monthly price")
            awaitSelector(By.text(context.getString(R.string.pro_lifetime_ratio)), "lifetime comparison")
            awaitSelector(By.text(context.getString(R.string.pro_free_basics_row)), "free basics row")
            assertFalse("Clean expired preview hides debug preview banner", visible(By.text(context.getString(R.string.pro_preview_note))))
            assertFalse("Expired preview hides Start free trial", visible(By.text(context.getString(R.string.pro_start_trial))))
            assertFalse("Expired preview hides Due today", visible(By.textContains("Due today")))
        } finally {
            instrumentation.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .toList().forEach { it.finish() }
            }
        }
    }

    private fun restore(prefs: SharedPreferences, values: Map<String, *>) {
        val editor = prefs.edit().clear()
        values.forEach { (key, value) -> when (value) {
            is String -> editor.putString(key, value)
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
        } }
        assertTrue(editor.commit())
    }
}
