package com.exchip.offzone

import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FocusFlowTest {
    @Test fun blockRestoreExpireAndRevokeOnIsolatedEmulator() {
        assumeTrue("This test changes accessibility settings only on an emulator", Build.MODEL.contains("sdk") || Build.FINGERPRINT.contains("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        Configurator.getInstance().setUiAutomationFlags(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val device = UiDevice.getInstance(instrumentation)
        val service = ComponentName(context, FocusAccessibilityService::class.java).flattenToString()
        val previous = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val wasEnabled = Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
        val preferences = AppSelection.preferences(context)
        val onboarding = context.getSharedPreferences("onboarding", android.content.Context.MODE_PRIVATE)
        val rulesPrefs = context.getSharedPreferences("rules", android.content.Context.MODE_PRIVATE)
        val originalRules = rulesPrefs.all.toMap()
        val onboardingCompleted = onboarding.all["completed"] as? Boolean
        val previousGoal = onboarding.all["goal"] as? String
        val previousWindow = onboarding.all["window"] as? String
        val previousCustomStart = onboarding.all["custom_start_minutes"] as? Int
        val previousSelection = AppSelection.selected(context)
        val previousDisclosure = preferences.getBoolean("disclosure", false)
        val target = instrumentation.context.packageName
        fun waitFor(timeout: Long = 10_000, test: () -> Boolean) {
            val end = SystemClock.elapsedRealtime() + timeout
            while (!test() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(100)
            assertTrue(test())
        }
        fun scrollTo(label: String) {
            repeat(5) {
                if (device.wait(Until.hasObject(By.text(label)), 1_000)) return
                device.swipe(device.displayWidth / 2, device.displayHeight * 4 / 5,
                    device.displayWidth / 2, device.displayHeight / 3, 30)
            }
            assertTrue("Missing UI action: $label", device.hasObject(By.text(label)))
        }
        fun launchTarget() {
            context.startActivity(Intent().setComponent(ComponentName(target, FocusTestActivity::class.java.name))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        fun start(stage: String, durationMillis: Long? = null) {
            instrumentation.runOnMainSync {
                val before = FocusController.state.value
                val started = if (durationMillis != null) {
                    FocusController.startTimedForTest(setOf(target), durationMillis, FocusLockMode.FLEXIBLE)
                } else {
                    FocusController.start(setOf(target), 15, lockMode = FocusLockMode.FLEXIBLE)
                }
                assertTrue("$stage rejected: connected=${before.connected}, remaining=${before.session?.remaining(SystemClock.elapsedRealtime())}, " +
                    "generation=${FocusController.generation}, protected=${target in AppSelection.protectedPackages(context)}",
                    started)
            }
            launchTarget()
            assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.blocked_title))), 5_000))
        }
        try {
            preferences.edit().putBoolean("disclosure", true).commit()
            val nowZdt = java.time.ZonedDateTime.now()
            val startMin = (nowZdt.hour * 60 + nowZdt.minute + 1435) % 1440
            OnboardingProfile.save(context, "work", "custom", startMin)
            rulesPrefs.edit().clear().commit()
            device.executeShellCommand("settings put secure enabled_accessibility_services ${(previous.split(':').filter { it.isNotBlank() } + service).distinct().joinToString(":")}")
            device.executeShellCommand("settings put secure accessibility_enabled 1")
            waitFor { FocusController.state.value.connected }
            assertTrue(AppSelection.load(context).any { it.packageName == target })
            assertFalse(AppSelection.load(context).any { it.packageName == context.packageName || it.packageName == "com.android.settings" })
            instrumentation.runOnMainSync {
                FocusController.pauseRule()
                val oldGeneration = FocusController.generation
                FocusController.stop()
                assertFalse(FocusController.start(setOf(target), 15, oldGeneration))
            }
            // Exercise creating a schedule rule via UI (auto-armed on save) and starting focus, then inspect the native shield.
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .putExtra(ProAccessGate.EXTRA_DEBUG_PRO, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            scrollTo(context.getString(R.string.home_create_rule))
            device.findObject(By.text(context.getString(R.string.home_create_rule))).click()
            scrollTo(context.getString(R.string.editor_apps_choose))
            device.findObject(By.text(context.getString(R.string.editor_apps_choose))).click()
            assertTrue(device.wait(Until.hasObject(By.text("Focus test app")), 5_000))
            device.findObject(By.text("Focus test app")).click()
            device.findObject(By.text(context.getString(R.string.done))).click()
            assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.onboarding_continue))), 5_000))
            device.findObject(By.text(context.getString(R.string.onboarding_continue))).click()
            assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.m_save_rule))), 5_000))
            device.findObject(By.text(context.getString(R.string.m_save_rule))).click()
            waitFor { FocusController.state.value.enabledRules.isNotEmpty() }
            scrollTo(context.getString(R.string.start_focus))
            device.findObject(By.text(context.getString(R.string.start_focus))).click()
            waitFor { FocusController.state.value.session != null }
            launchTarget()
            assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.blocked_title))), 5_000))
            device.takeScreenshot(java.io.File(context.getExternalFilesDir(null), "shield.png"))
            device.findObject(By.text(context.getString(R.string.restore))).click()
            waitFor { FocusController.state.value.session == null }
            assertTrue(device.wait(Until.gone(By.text(context.getString(R.string.blocked_title))), 5_000))
            instrumentation.runOnMainSync { FocusController.pauseRule() }
            start("expiry check", durationMillis = 8_000L)
            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            assertTrue(device.wait(Until.gone(By.text(context.getString(R.string.blocked_title))), 5_000))
            launchTarget()
            assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.blocked_title))), 5_000))
            // Real monotonic expiry while the test app remains foreground.
            val expiresAt = FocusController.state.value.session!!.endsAt
            // Accessibility can briefly return a null overlay root before expiry; it is not a timer signal.
            waitFor(15_000) { FocusController.state.value.session == null }
            assertTrue(SystemClock.elapsedRealtime() >= expiresAt)
            assertEquals(R.string.session_finished, FocusController.state.value.message)
            if (Build.VERSION.SDK_INT >= 33) instrumentation.getUiAutomation(
                UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).clearCache()
            assertTrue(device.wait(Until.gone(By.text(context.getString(R.string.blocked_title))), 5_000))
            start("permission revocation check")
            device.executeShellCommand(if (previous.isEmpty()) "settings delete secure enabled_accessibility_services" else "settings put secure enabled_accessibility_services $previous")
            waitFor { !FocusController.state.value.connected }
            assertNull(FocusController.blockingMatchFor(target))
            assertTrue(device.wait(Until.gone(By.text(context.getString(R.string.blocked_title))), 5_000))
        } finally {
            ProAccessGate.debugProOverride = null
            instrumentation.runOnMainSync {
                FocusController.stop()
                FocusController.pauseRule()
            }
            preferences.edit().putBoolean("disclosure", previousDisclosure).putStringSet("selected", previousSelection).commit()
            onboarding.edit().apply {
                if (onboardingCompleted == null) remove("completed") else putBoolean("completed", onboardingCompleted)
                if (previousGoal == null) remove("goal") else putString("goal", previousGoal)
                if (previousWindow == null) remove("window") else putString("window", previousWindow)
                if (previousCustomStart == null) remove("custom_start_minutes") else putInt("custom_start_minutes", previousCustomStart)
            }.commit()
            rulesPrefs.edit().clear().apply {
                originalRules.forEach { (k, v) ->
                    when (v) {
                        is String -> putString(k, v)
                        is Boolean -> putBoolean(k, v)
                        is Int -> putInt(k, v)
                        is Long -> putLong(k, v)
                        is Float -> putFloat(k, v)
                        is Set<*> -> putStringSet(k, v.filterIsInstance<String>().toSet())
                    }
                }
            }.commit()
            device.executeShellCommand(if (previous.isEmpty()) "settings delete secure enabled_accessibility_services" else "settings put secure enabled_accessibility_services $previous")
            device.executeShellCommand("settings put secure accessibility_enabled $wasEnabled")
        }
    }
}
