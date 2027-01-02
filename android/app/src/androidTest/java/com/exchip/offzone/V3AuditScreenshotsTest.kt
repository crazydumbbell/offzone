package com.exchip.offzone

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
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
import java.time.ZonedDateTime

/** Runs only with -e v3Screenshots true to capture visual audit screenshots. */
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
        val openPrefs = context.getSharedPreferences(OpenCountTracker.PREFS_NAME, Context.MODE_PRIVATE)
        val starter = context.getSharedPreferences("starter_access", Context.MODE_PRIVATE)
        val originalOnboarding = onboarding.all.toMap()
        val originalRules = rules.all.toMap()
        val originalFocus = focus.all.toMap()
        val originalOpen = openPrefs.all.toMap()
        val originalStarter = starter.all.toMap()
        val originalProvider = FocusController.fullAccessProvider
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
        fun seedV4OpenLimitRule(chromeOpens: Int = 1, youtubeOpens: Int = 0) {
            val installed = AppSelection.load(context)
            val chrome = installed.firstOrNull { it.packageName == "com.android.chrome" }?.packageName ?: "com.android.chrome"
            val youtube = installed.firstOrNull { it.packageName == "com.google.android.youtube" }?.packageName ?: "com.google.android.youtube"
            val openRule = FocusRule(
                id = "v4-open-limit",
                name = "Social Open Limit",
                packages = setOf(chrome, youtube),
                startMinutes = 0,
                endMinutes = 1439,
                latitude = 0.0,
                longitude = 0.0,
                days = RulePolicy.EVERY_DAY,
                anywhere = true,
                lockMode = FocusLockMode.DEEP_LOCK,
                kind = RuleKind.OPEN_LIMIT,
                dailyOpenLimit = 3,
                perAppOpenLimits = mapOf(chrome to 3, youtube to 5),
            )
            val schedRule = FocusRule(
                id = "v4-deep-work",
                name = "Deep Work",
                packages = setOf(chrome),
                startMinutes = 9 * 60,
                endMinutes = 12 * 60,
                latitude = 0.0,
                longitude = 0.0,
                days = RulePolicy.WEEKDAYS,
                anywhere = true,
                lockMode = FocusLockMode.DEEP_LOCK,
                kind = RuleKind.SCHEDULE,
            )
            instrumentation.runOnMainSync {
                FocusController.initialize(context)
                FocusController.fullAccessProvider = { true }
                OpenCountTracker.resetForTest(context)
                FocusController.stop()
                FocusController.pauseRule()
                rules.edit().clear().commit()
                OnboardingProfile.complete(context)
                FocusController.connect()
                assertTrue(FocusController.ruleStore.save(openRule))
                assertTrue(FocusController.ruleStore.save(schedRule))
                assertTrue(FocusController.enableRule(openRule.id))
                val now = ZonedDateTime.now()
                var step = 0L
                repeat(chromeOpens) {
                    val t = now.plusSeconds(step * 2L)
                    FocusController.onForegroundPackage(chrome, emptySet(), SystemClock.elapsedRealtime() + step * 100L, t)
                    FocusController.onOwnAppForegrounded(SystemClock.elapsedRealtime() + step * 100L + 50L, t.plusSeconds(1))
                    step++
                }
                repeat(youtubeOpens) {
                    val t = now.plusSeconds(step * 2L)
                    FocusController.onForegroundPackage(youtube, emptySet(), SystemClock.elapsedRealtime() + step * 100L, t)
                    FocusController.onOwnAppForegrounded(SystemClock.elapsedRealtime() + step * 100L + 50L, t.plusSeconds(1))
                    step++
                }
            }
        }
        try {
            if (targetMode == "v4_pixel") {
                // 1. Home Light with Living 16-bit Pixel Room + Open-Count segmented bar card
                device.executeShellCommand("cmd uimode night no")
                instrumentation.runOnMainSync {
                    RoomHabitatStore.resetForTest(context)
                }
                seedV4OpenLimitRule(chromeOpens = 1, youtubeOpens = 2)
                launch(Intent(context, MainActivity::class.java).putExtra(ProAccessGate.EXTRA_DEBUG_PRO, true))
                awaitText(context.getString(R.string.room_decorate))
                awaitText(context.getString(R.string.focus_armed_rules_title))
                saveShot("and_01_home_light_pixel_room.png")

                // 2. Room Shop Sheet (Decorate tap -> 2-column grid of 8 pixel furniture items)
                device.findObject(By.text(context.getString(R.string.room_decorate)))!!.click()
                awaitText(context.getString(R.string.room_shop_title))
                awaitText(context.getString(R.string.room_item_fishbowl))
                saveShot("and_02_room_shop_sheet.png")
                device.pressBack()
                device.waitForIdle(1_000)

                // 3. Home Dark / Locked with Night Room + Warm Lamp glow + Guard Nook + 3/3 Locked crimson bar
                device.executeShellCommand("cmd uimode night yes")
                instrumentation.runOnMainSync {
                    RoomHabitatStore.resetForTest(context)
                    RoomHabitatStore.unlockOrTogglePlace(context, RoomItemId.LAMP)
                }
                seedV4OpenLimitRule(chromeOpens = 3, youtubeOpens = 1)
                launch(Intent(context, MainActivity::class.java).putExtra(ProAccessGate.EXTRA_DEBUG_PRO, true))
                awaitText(context.getString(R.string.home_in_focus))
                awaitText(context.getString(R.string.focus_armed_rules_title))
                saveShot("and_03_home_dark_locked.png")
                device.executeShellCommand("cmd uimode night no")

                // 4. Rules tab in Swiss Studio Minimal
                seedV4OpenLimitRule(chromeOpens = 1, youtubeOpens = 0)
                launch(Intent(context, MainActivity::class.java).putExtra(ProAccessGate.EXTRA_DEBUG_PRO, true))
                awaitText(context.getString(R.string.tab_rules))
                device.findObject(By.text(context.getString(R.string.tab_rules)))!!.click()
                awaitText(context.getString(R.string.template_section_title))
                saveShot("and_04_rules_tab.png")

                // 5. Paywall in Swiss Studio Minimal + Pixel Nook
                launch(
                    Intent(context, MainActivity::class.java)
                        .putExtra("offzone_preview_paywall", "expired")
                        .putExtra(ProAccessGate.EXTRA_DEBUG_PRO, false),
                )
                awaitText(context.getString(R.string.pro_benefit_review))
                saveShot("and_05_paywall.png")
            }
            if (targetMode == "v4") {
                // 1. Focus tab light mode with active Open Count rule card (1/3 Ready) and zero Quick Focus UI
                device.executeShellCommand("cmd uimode night no")
                seedV4OpenLimitRule(chromeOpens = 1, youtubeOpens = 0)
                launch(Intent(context, MainActivity::class.java).putExtra(ProAccessGate.EXTRA_DEBUG_PRO, true))
                awaitText(context.getString(R.string.home_ready))
                awaitText(context.getString(R.string.focus_armed_rules_title))
                saveShot("and_01_focus_clean_light.png")

                // 2. Focus tab dark mode (Night Sanctuary) with locked 3/3 OPEN_LIMIT Hero card
                device.executeShellCommand("cmd uimode night yes")
                seedV4OpenLimitRule(chromeOpens = 3, youtubeOpens = 1)
                launch(Intent(context, MainActivity::class.java).putExtra(ProAccessGate.EXTRA_DEBUG_PRO, true))
                awaitText(context.getString(R.string.home_in_focus))
                awaitText(context.getString(R.string.focus_armed_rules_title))
                saveShot("and_02_focus_clean_dark.png")
                device.executeShellCommand("cmd uimode night no")

                // 3. Rules tab showing real-time open counts
                seedV4OpenLimitRule(chromeOpens = 1, youtubeOpens = 0)
                launch(Intent(context, MainActivity::class.java).putExtra(ProAccessGate.EXTRA_DEBUG_PRO, true))
                awaitText(context.getString(R.string.tab_rules))
                device.findObject(By.text(context.getString(R.string.tab_rules)))!!.click()
                awaitText(context.getString(R.string.template_section_title))
                saveShot("and_03_rules_open_count.png")

                // 4. Open Count rule editor
                val installed = AppSelection.load(context)
                val chrome = installed.firstOrNull { it.packageName == "com.android.chrome" }?.packageName ?: "com.android.chrome"
                val youtube = installed.firstOrNull { it.packageName == "com.google.android.youtube" }?.packageName ?: "com.google.android.youtube"
                val editorRule = FocusRule(
                    id = "v4-editor-shot",
                    name = "Social Open Limit",
                    packages = setOf(chrome, youtube),
                    startMinutes = 0,
                    endMinutes = 1439,
                    latitude = 0.0,
                    longitude = 0.0,
                    days = RulePolicy.EVERY_DAY,
                    anywhere = true,
                    lockMode = FocusLockMode.DEEP_LOCK,
                    kind = RuleKind.OPEN_LIMIT,
                    dailyOpenLimit = 3,
                    perAppOpenLimits = mapOf(chrome to 3, youtube to 5),
                )
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        activity.setContent {
                            OffzoneTheme {
                                RuleEditorScreen(
                                    rule = editorRule,
                                    defaultStart = 9 * 60,
                                    onBack = {},
                                    onSaved = {},
                                )
                            }
                        }
                    }
                    awaitText(context.getString(R.string.onboarding_continue))
                    device.findObject(By.text(context.getString(R.string.onboarding_continue)))!!.click()
                    awaitText(context.getString(R.string.editor_open_limit_title))
                    saveShot("and_04_editor_open_count.png")
                }

                // 5. Paywall v3.1.1 (updated pro_benefit_review + pro_free_basics_row)
                launch(
                    Intent(context, MainActivity::class.java)
                        .putExtra("offzone_preview_paywall", "expired")
                        .putExtra(ProAccessGate.EXTRA_DEBUG_PRO, false),
                )
                awaitText(context.getString(R.string.pro_benefit_review))
                saveShot("and_05_paywall_v311.png")
            }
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
                FocusController.fullAccessProvider = originalProvider
                OpenCountTracker.resetForTest(context)
                FocusController.stop()
                FocusController.pauseRule()
                restorePrefs(onboarding, originalOnboarding)
                restorePrefs(rules, originalRules)
                restorePrefs(focus, originalFocus)
                restorePrefs(openPrefs, originalOpen)
                restorePrefs(starter, originalStarter)
                OpenCountTracker.reload(context)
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
