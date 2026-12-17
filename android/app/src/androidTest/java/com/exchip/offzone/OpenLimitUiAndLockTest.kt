package com.exchip.offzone

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class OpenLimitUiAndLockTest {
    @Test fun openLimitDeepLockBlocksBypassesAndPreservesSchedulePrecedence() {
        assumeTrue("Isolated emulator only", Build.MODEL.contains("sdk") || Build.FINGERPRINT.contains("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val ig = "com.instagram.android"
        val yt = "com.google.android.youtube"
        val launcher = "com.google.android.apps.nexuslauncher"
        val ime = "com.google.android.inputmethod.latin"
        val rulesPrefs = context.getSharedPreferences("rules", Context.MODE_PRIVATE)
        val openPrefs = context.getSharedPreferences(OpenCountTracker.PREFS_NAME, Context.MODE_PRIVATE)
        val originalRules = rulesPrefs.all.toMap()
        val originalOpen = openPrefs.all.toMap()
        val originalProvider = FocusController.fullAccessProvider
        val baseWall = ZonedDateTime.now().withHour(10).withMinute(0).withSecond(0).withNano(0)
        try {
            val rule = FocusRule(
                id = "open-deep-test",
                name = "Social Open Limit",
                packages = setOf(ig, yt),
                startMinutes = 0,
                endMinutes = 1439,
                latitude = 0.0,
                longitude = 0.0,
                days = RulePolicy.EVERY_DAY,
                anywhere = true,
                lockMode = FocusLockMode.DEEP_LOCK,
                kind = RuleKind.OPEN_LIMIT,
                dailyOpenLimit = 3,
                perAppOpenLimits = mapOf(ig to 3, yt to 5),
            )
            instrumentation.runOnMainSync {
                FocusController.initialize(context)
                FocusController.fullAccessProvider = { true }
                OpenCountTracker.resetForTest(context)
                FocusController.stop()
                FocusController.pauseRule()
                FocusController.connect()
                assertTrue(FocusController.ruleStore.save(rule))
                assertTrue(FocusController.enableRule(rule.id))

                // Opens 1, 2, 3 allowed; transient IME/SystemUI overlay doesn't double-count.
                repeat(3) { i ->
                    val wall = baseWall.plusMinutes(i.toLong())
                    assertNull(FocusController.onForegroundPackage(ig, setOf(ime), 1_000L + i * 60_000L, wall))
                    if (i == 0) {
                        assertNull(FocusController.onForegroundPackage(ime, setOf(ime), 2_000L, wall.plusSeconds(1)))
                        assertNull(FocusController.onForegroundPackage("com.android.systemui", setOf(ime), 3_000L, wall.plusSeconds(2)))
                        assertNull(FocusController.onForegroundPackage(ig, setOf(ime), 4_000L, wall.plusSeconds(3)))
                    }
                    assertNull(FocusController.onForegroundPackage(launcher, setOf(ime), 10_000L + i * 60_000L, wall.plusSeconds(15)))
                }

                // After 3rd open, rule & controller report active Deep Lock immediately.
                assertTrue(FocusController.isRuleLocked(rule.id))
                assertTrue(FocusController.isActiveDeepLock())
                assertTrue(FocusController.state.value.deepLockActive)
                assertTrue(FocusController.activeDeepLockRemainingMillis() > 0L)

                // All bypass paths must fail closed during locked OPEN_LIMIT + DEEP_LOCK.
                assertFalse(FocusController.ruleStore.save(rule.copy(dailyOpenLimit = 99, perAppOpenLimits = mapOf(ig to 99))))
                assertFalse(FocusController.ruleStore.delete(rule.id))
                assertFalse(FocusController.applyRuleChanges(rule.id))
                assertFalse(FocusController.disableRule(rule.id))
                assertFalse(FocusController.restoreByUser())
                assertFalse(FocusController.restoreRuleByUser(rule.id, ig))
                FocusController.pauseRule()
                assertTrue(FocusController.state.value.enabledRules.any { it.id == rule.id })

                // SettingsTamperDetector shields Accessibility / App Info settings under locked OPEN_LIMIT Deep Lock.
                assertTrue(
                    SettingsTamperDetector.shouldShield(
                        packageName = "com.android.settings",
                        className = "com.android.settings.accessibility.ToggleAccessibilityServicePreferenceFragment",
                        visibleTexts = listOf("Offzone", "Accessibility"),
                        deepLockActive = FocusController.isActiveDeepLock(),
                    ),
                )

                // 4th attempt on Instagram returns OPEN_LIMIT shield match with DEEP_LOCK.
                val blocked = FocusController.onForegroundPackage(ig, setOf(ime), 250_000L, baseWall.plusMinutes(5))
                assertNotNull(blocked)
                assertEquals(BlockReason.OPEN_LIMIT, blocked!!.reason)
                assertEquals(FocusLockMode.DEEP_LOCK, blocked.lockMode)
                assertEquals(3, blocked.openUsed)
                assertEquals(3, blocked.openLimit)
                assertTrue(blocked.remainingMillis > 0L)

                // Re-checking blockingMatchFor is idempotent and keeps the shield up.
                val rechecked = FocusController.blockingMatchFor(ig, 255_000L)
                assertEquals(BlockReason.OPEN_LIMIT, rechecked?.reason)
                assertEquals(3, rechecked?.openUsed)

                // YouTube (5 opens) remains allowed independently!
                assertNull(FocusController.onForegroundPackage(yt, setOf(ime), 260_000L, baseWall.plusMinutes(6)))
                assertNull(FocusController.onForegroundPackage(launcher, setOf(ime), 270_000L, baseWall.plusMinutes(7)))

                // Reloading OpenCountTracker from SharedPreferences preserves counts intact.
                OpenCountTracker.reload(context)
                val igSnap = OpenCountTracker.snapshot(context, ig, 3, baseWall.plusMinutes(8).toInstant().toEpochMilli())
                assertEquals(3, igSnap.used)
                assertTrue(igSnap.locked)

                // JSON payload encode/decode round-trip on real Android org.json.
                val rawMap = mapOf(ig to listOf(100L, 200L), yt to listOf(300L))
                val encoded = OpenCountEngine.encodeTimestamps(rawMap)
                assertEquals(rawMap, OpenCountEngine.decodeTimestamps(encoded))

                // RuleStore JSON encode/decode backward compatibility for legacy rules without open-limit fields.
                val legacyJson = RuleStore.encode(rule.copy(kind = RuleKind.SCHEDULE, startMinutes = 540, endMinutes = 600))
                    .apply { remove("dailyOpenLimit"); remove("perAppOpenLimits") }
                val decodedLegacy = RuleStore.decode(org.json.JSONObject(legacyJson.toString()))
                assertEquals(3, decodedLegacy.dailyOpenLimit)
                assertTrue(decodedLegacy.perAppOpenLimits.isEmpty())
                assertEquals(rule, RuleStore.decode(org.json.JSONObject(RuleStore.encode(rule).toString())))
            }
        } finally {
            instrumentation.runOnMainSync {
                FocusController.fullAccessProvider = originalProvider
                OpenCountTracker.resetForTest(context)
                FocusController.stop()
                FocusController.pauseRule()
                restorePrefs(rulesPrefs, originalRules)
                restorePrefs(openPrefs, originalOpen)
                OpenCountTracker.reload(context)
            }
        }
    }

    @Test fun openLimitEditorDisplaysPerAppCountersSavesAndCapturesScreenshot() {
        assumeTrue("Isolated emulator only", Build.MODEL.contains("sdk") || Build.FINGERPRINT.contains("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        fun await(selector: BySelector, timeoutMs: Long = 6_000L) {
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            while (SystemClock.elapsedRealtime() < deadline) {
                if (Build.VERSION.SDK_INT >= 33) {
                    instrumentation.getUiAutomation(Configurator.getInstance().uiAutomationFlags).clearCache()
                }
                if (device.hasObject(selector)) return
                SystemClock.sleep(150)
            }
            assertTrue("Missing selector: $selector", device.hasObject(selector))
        }

        instrumentation.runOnMainSync { FocusController.initialize(context) }
        val rulesPrefs = context.getSharedPreferences("rules", Context.MODE_PRIVATE)
        val originalRules = rulesPrefs.all.toMap()

        // Prefer Chrome + YouTube (real icons installed on Offzone_Dev) for realistic screenshot verification.
        val installed = AppSelection.load(context)
        val chrome = installed.firstOrNull { it.packageName == "com.android.chrome" }
        val youtube = installed.firstOrNull { it.packageName == "com.google.android.youtube" }
        val picked = when {
            chrome != null && youtube != null -> listOf(chrome, youtube)
            installed.size >= 2 -> installed.take(2)
            else -> listOf(
                SelectableApp("com.instagram.android", "Instagram", null),
                SelectableApp("com.google.android.youtube", "YouTube", null),
            )
        }
        val pkgA = picked[0]
        val pkgB = picked[1]
        val rule = FocusRule(
            id = "open-editor-shot",
            name = "Social open limit",
            packages = setOf(pkgA.packageName, pkgB.packageName),
            startMinutes = 0,
            endMinutes = 1439,
            latitude = 0.0,
            longitude = 0.0,
            days = RulePolicy.EVERY_DAY,
            anywhere = true,
            lockMode = FocusLockMode.FLEXIBLE,
            kind = RuleKind.OPEN_LIMIT,
            dailyOpenLimit = 3,
            perAppOpenLimits = mapOf(pkgA.packageName to 3, pkgB.packageName to 5),
        )
        val saved = AtomicReference<FocusRule?>()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        OffzoneTheme {
                            RuleEditorScreen(
                                rule = rule,
                                defaultStart = 9 * 60,
                                onBack = {},
                                onSaved = { saved.set(it) },
                            )
                        }
                    }
                }
                await(By.text(context.getString(R.string.onboarding_continue)))
                device.findObject(By.text(context.getString(R.string.onboarding_continue))).click()
                await(By.text(context.getString(R.string.editor_open_limit_title)))
                await(By.text(context.getString(R.string.rule_kind_schedule)))
                await(By.text(context.getString(R.string.rule_kind_daily_limit)))
                await(By.text(context.getString(R.string.rule_kind_open_limit)))
                await(By.text(context.getString(R.string.editor_open_limit_per_app_title)))
                await(By.text("1"))
                await(By.text("3"))
                await(By.text("5"))
                await(By.text("10"))
                SystemClock.sleep(400)
                val topFile = File(context.getExternalFilesDir(null), "oc_and_open_limit_editor_top.png")
                assertTrue(device.takeScreenshot(topFile))

                // Scroll slightly so both Chrome and YouTube per-app rows are clearly visible.
                if (!device.hasObject(By.text(pkgB.label))) {
                    device.swipe(
                        device.displayWidth / 2,
                        device.displayHeight * 3 / 4,
                        device.displayWidth / 2,
                        device.displayHeight * 2 / 5,
                        25,
                    )
                    SystemClock.sleep(400)
                }
                await(By.text(pkgA.label))
                await(By.text(pkgB.label))

                SystemClock.sleep(400)
                val outFile = File(context.getExternalFilesDir(null), "oc_and_open_limit_editor.png")
                assertTrue(device.takeScreenshot(outFile))

                device.findObject(By.text(context.getString(R.string.m_save_rule))).click()
                val deadline = SystemClock.elapsedRealtime() + 5_000L
                while (saved.get() == null && SystemClock.elapsedRealtime() < deadline) {
                    SystemClock.sleep(100)
                }
            }
            val result = saved.get()
            assertNotNull(result)
            assertEquals(RuleKind.OPEN_LIMIT, result!!.kind)
            assertEquals(3, result.openLimitFor(pkgA.packageName))
            assertEquals(5, result.openLimitFor(pkgB.packageName))
        } finally {
            instrumentation.runOnMainSync {
                restorePrefs(rulesPrefs, originalRules)
            }
        }
    }

    private fun restorePrefs(prefs: android.content.SharedPreferences, values: Map<String, *>) {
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
