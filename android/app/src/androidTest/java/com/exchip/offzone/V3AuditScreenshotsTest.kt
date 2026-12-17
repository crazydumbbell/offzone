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
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Runs only with -e v3Screenshots true to capture the 6 visual audit screenshots. */
@RunWith(AndroidJUnit4::class)
class V3AuditScreenshotsTest {
    @Test fun captureSixAuditScreens() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("v3Screenshots") == "true")
        assumeTrue("Isolated emulator only", Build.MODEL.contains("sdk") || Build.FINGERPRINT.contains("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val outDir = File(context.getExternalFilesDir(null), "v3-screenshots").apply { mkdirs() }
        val onboarding = context.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
        val rules = context.getSharedPreferences("rules", Context.MODE_PRIVATE)
        val focus = AppSelection.preferences(context)
        val starter = context.getSharedPreferences("starter_access", Context.MODE_PRIVATE)
        val originalOnboarding = onboarding.all.toMap()
        val originalRules = rules.all.toMap()
        val originalFocus = focus.all.toMap()
        val originalStarter = starter.all.toMap()
        val targetMode = InstrumentationRegistry.getArguments().getString("mode") ?: "all"

        fun awaitText(text: String, timeout: Long = 10_000L) {
            val end = SystemClock.elapsedRealtime() + timeout
            while (SystemClock.elapsedRealtime() < end && !device.hasObject(By.text(text))) {
                SystemClock.sleep(150)
            }
            assertTrue("Missing text: $text", device.hasObject(By.text(text)))
        }
        fun saveShot(fileName: String) {
            instrumentation.waitForIdleSync()
            device.waitForIdle(1_500)
            SystemClock.sleep(900)
            assertTrue("Failed to save $fileName", device.takeScreenshot(File(outDir, fileName)))
        }
        fun launch(intent: Intent) {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            device.waitForIdle(2_000)
            SystemClock.sleep(600)
        }
        try {
            if (targetMode == "welcome_en" || targetMode == "all") {
                device.executeShellCommand("cmd uimode night no")
                instrumentation.runOnMainSync {
                    FocusController.initialize(context)
                    FocusController.stop()
                    FocusController.pauseRule()
                    rules.edit().clear().commit()
                    onboarding.edit().clear().commit()
                    focus.edit().putString("quickLockMode", FocusLockMode.FLEXIBLE.wire).commit()
                }
                launch(Intent(context, MainActivity::class.java).putExtra(ProAccessGate.EXTRA_DEBUG_PRO, false))
                awaitText(context.getString(R.string.onboarding_start))
                saveShot("and_01_welcome_en.png")
            }
            if (targetMode == "welcome_ko") {
                device.executeShellCommand("cmd uimode night no")
                instrumentation.runOnMainSync {
                    FocusController.initialize(context)
                    FocusController.stop()
                    FocusController.pauseRule()
                    rules.edit().clear().commit()
                    onboarding.edit().clear().commit()
                }
                launch(Intent(context, MainActivity::class.java).putExtra(ProAccessGate.EXTRA_DEBUG_PRO, false))
                awaitText(context.getString(R.string.onboarding_start))
                saveShot("and_02_welcome_ko.png")
            }
            if (targetMode == "focus_light") {
                device.executeShellCommand("cmd uimode night no")
                instrumentation.runOnMainSync {
                    FocusController.initialize(context)
                    FocusController.stop()
                    FocusController.pauseRule()
                    rules.edit().clear().commit()
                    OnboardingProfile.complete(context)
                    focus.edit().putString("quickLockMode", FocusLockMode.FLEXIBLE.wire).commit()
                }
                launch(Intent(context, MainActivity::class.java).putExtra(ProAccessGate.EXTRA_DEBUG_PRO, true))
                awaitText(context.getString(R.string.home_your_space))
                saveShot("and_03_focus_light.png")
            }
            if (targetMode == "focus_dark") {
                device.executeShellCommand("cmd uimode night yes")
                instrumentation.runOnMainSync {
                    FocusController.initialize(context)
                    FocusController.stop()
                    FocusController.pauseRule()
                    rules.edit().clear().commit()
                    OnboardingProfile.complete(context)
                    focus.edit().putString("quickLockMode", FocusLockMode.FLEXIBLE.wire).commit()
                }
                launch(Intent(context, MainActivity::class.java).putExtra(ProAccessGate.EXTRA_DEBUG_PRO, true))
                awaitText(context.getString(R.string.home_your_space))
                saveShot("and_04_focus_dark.png")
                device.executeShellCommand("cmd uimode night no")
            }
            if (targetMode == "paywall_expired") {
                device.executeShellCommand("cmd uimode night no")
                instrumentation.runOnMainSync {
                    FocusController.initialize(context)
                    FocusController.stop()
                    FocusController.pauseRule()
                    OnboardingProfile.complete(context)
                }
                launch(
                    Intent(context, MainActivity::class.java)
                        .putExtra("offzone_preview_paywall", "expired")
                        .putExtra(ProAccessGate.EXTRA_DEBUG_PRO, false),
                )
                awaitText(context.getString(R.string.starter_expired_title))
                saveShot("and_05_paywall_expired.png")
            }
            if (targetMode == "account_signin") {
                device.executeShellCommand("cmd uimode night no")
                instrumentation.runOnMainSync {
                    FocusController.initialize(context)
                    FocusController.stop()
                    FocusController.pauseRule()
                    OnboardingProfile.complete(context)
                    focus.edit().putString("quickLockMode", FocusLockMode.FLEXIBLE.wire).commit()
                }
                launch(Intent(context, MainActivity::class.java).putExtra(ProAccessGate.EXTRA_DEBUG_PRO, true))
                awaitText(context.getString(R.string.home_your_space))
                device.findObject(By.desc(context.getString(R.string.m_account)))!!.click()
                awaitText(context.getString(R.string.account_title))
                device.findObject(By.text(context.getString(R.string.account_manage_account)))!!.click()
                device.waitForIdle(1_000)
                val signInOpt = context.getString(R.string.account_signin_options)
                val optEnd = SystemClock.elapsedRealtime() + 4_000L
                while (SystemClock.elapsedRealtime() < optEnd && !device.hasObject(By.text(signInOpt)) && !device.hasObject(By.text(context.getString(R.string.account_google)))) {
                    SystemClock.sleep(150)
                }
                device.findObject(By.text(signInOpt))?.click()
                awaitText(context.getString(R.string.account_google))
                saveShot("and_06_account_signin.png")
            }
        } finally {
            ProAccessGate.debugProOverride = null
            instrumentation.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .toList().forEach { it.finish() }
                restorePrefs(onboarding, originalOnboarding)
                restorePrefs(rules, originalRules)
                restorePrefs(focus, originalFocus)
                restorePrefs(starter, originalStarter)
            }
        }
    }

    private fun restorePrefs(prefs: SharedPreferences, values: Map<String, *>) {
        val editor = prefs.edit().clear()
        values.forEach { (key, value) ->
            when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        assertTrue(editor.commit())
    }
}
