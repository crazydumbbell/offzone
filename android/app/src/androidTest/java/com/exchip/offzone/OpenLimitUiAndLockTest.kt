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
        val baseWall = ZonedDateTime.now().plusSeconds(5)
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
                FocusController.disconnect()
                restorePrefs(rulesPrefs, originalRules)
                restorePrefs(openPrefs, originalOpen)
                OpenCountTracker.reload(context)
            }
        }
    }

    @Test fun openCountSyncsAcrossOffzoneLauncherAndScreenOffAndUpdatesTabs() {
        assumeTrue("Isolated emulator only", Build.MODEL.contains("sdk") || Build.FINGERPRINT.contains("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val ig = "com.instagram.android"
        val rulesPrefs = context.getSharedPreferences("rules", Context.MODE_PRIVATE)
        val openPrefs = context.getSharedPreferences(OpenCountTracker.PREFS_NAME, Context.MODE_PRIVATE)
        val onboardingPrefs = context.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
        val originalRules = rulesPrefs.all.toMap()
        val originalOpen = openPrefs.all.toMap()
        val originalOnboarding = onboardingPrefs.all.toMap()
        val originalProvider = FocusController.fullAccessProvider
        val baseWall = ZonedDateTime.now().plusSeconds(5)
        fun visible(selector: BySelector): Boolean {
            if (Build.VERSION.SDK_INT >= 33) {
                instrumentation.getUiAutomation(Configurator.getInstance().uiAutomationFlags).clearCache()
            }
            return device.hasObject(selector)
        }
        fun awaitSelector(selector: BySelector, label: String, timeoutMs: Long = 12_000L) {
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            while (SystemClock.elapsedRealtime() < deadline) {
                if (visible(selector)) return
                SystemClock.sleep(150)
            }
            assertTrue("Missing $label", visible(selector))
        }
        try {
            val rule = FocusRule(
                id = "open-sync-regression",
                name = "Instagram Limit",
                packages = setOf(ig),
                startMinutes = 0,
                endMinutes = 1439,
                latitude = 0.0,
                longitude = 0.0,
                days = RulePolicy.EVERY_DAY,
                anywhere = true,
                lockMode = FocusLockMode.DEEP_LOCK,
                kind = RuleKind.OPEN_LIMIT,
                dailyOpenLimit = 3,
                perAppOpenLimits = mapOf(ig to 3),
            )
            instrumentation.runOnMainSync {
                FocusController.initialize(context)
                FocusController.fullAccessProvider = { true }
                OpenCountTracker.resetForTest(context)
                FocusController.stop()
                FocusController.pauseRule()
                FocusController.disconnect()
                assertTrue(rulesPrefs.edit().clear().commit())
                assertTrue(OnboardingProfile.complete(context))

                // Bug #5: saving while disconnected marks pending auto-enable; connect() auto-arms it!
                assertTrue(FocusController.ruleStore.save(rule))
                assertFalse(FocusController.onRuleSaved(rule, isNew = true))
                assertTrue(FocusController.state.value.enabledRules.isEmpty())
                FocusController.connect()
                assertEquals(listOf(rule.id), FocusController.state.value.enabledRules.map { it.id })

                // Bug #1 & #2: IG -> Offzone -> IG -> Home Launcher -> IG -> onScreenOff -> IG within <500ms increments 1 -> 2 -> 3 -> BLOCKED
                val launchers = OpenCountTracker.homeLauncherPackages(context)
                assertTrue("Expected resolved home launcher packages", launchers.isNotEmpty())
                val launcher = launchers.first()

                assertNull(FocusController.onForegroundPackage(ig, emptySet(), 1_000L, baseWall))
                assertEquals(1, OpenCountTracker.snapshot(context, ig, 3, baseWall.toInstant().toEpochMilli()).used)

                // Switch to Offzone (own package) and back in 300ms -> 2/3
                assertNull(FocusController.onForegroundPackage(context.packageName, emptySet(), 1_150L, baseWall.plusNanos(150_000_000)))
                assertNull(FocusController.onForegroundPackage(ig, emptySet(), 1_300L, baseWall.plusNanos(300_000_000)))
                assertEquals(2, OpenCountTracker.snapshot(context, ig, 3, baseWall.plusSeconds(1).toInstant().toEpochMilli()).used)

                // Trailing OEM launcher flicker right after launch (150ms) stays merged as open #2 (never double-counts!)
                assertNull(FocusController.onForegroundPackage(launcher, emptySet(), 1_450L, baseWall.plusNanos(450_000_000)))
                assertNull(FocusController.onForegroundPackage(ig, emptySet(), 1_600L, baseWall.plusNanos(600_000_000)))
                assertEquals(2, OpenCountTracker.snapshot(context, ig, 3, baseWall.plusSeconds(1).toInstant().toEpochMilli()).used)

                // Real Home Launcher exit after LAUNCH_SETTLE_MS (>2.5s) and immediate return -> 3/3
                assertNull(FocusController.onForegroundPackage(launcher, emptySet(), 5_000L, baseWall.plusSeconds(4)))
                assertNull(FocusController.onForegroundPackage(ig, emptySet(), 5_300L, baseWall.plusSeconds(4).plusNanos(300_000_000)))
                assertEquals(3, OpenCountTracker.snapshot(context, ig, 3, baseWall.plusSeconds(5).toInstant().toEpochMilli()).used)

                // onScreenOff() ends the 3rd visit AND clears activeOpenLimitBlocks cache;
                // Bug #4: blockingMatchFor() STILL blocks via openCountLockMatchFor fallback!
                FocusController.onScreenOff(6_000L, baseWall.plusSeconds(6))
                val fallbackMatch = FocusController.blockingMatchFor(ig, 6_100L)
                assertNotNull("Expected fallback OPEN_LIMIT block after screen-off cache clear", fallbackMatch)
                assertEquals(BlockReason.OPEN_LIMIT, fallbackMatch!!.reason)
                assertEquals(3, fallbackMatch.openUsed)
                assertEquals(3, fallbackMatch.openLimit)

                // Bug #1 via MainActivity onOwnAppForegrounded + 4th foreground attempt -> BLOCKED
                FocusController.onOwnAppForegrounded(6_200L, baseWall.plusSeconds(7))
                val fourth = FocusController.onForegroundPackage(ig, emptySet(), 6_400L, baseWall.plusSeconds(8))
                assertNotNull(fourth)
                assertEquals(BlockReason.OPEN_LIMIT, fourth!!.reason)

                // Also verify saving a new rule while connected auto-enables immediately.
                OpenCountTracker.resetForTest(context)
                val secondRule = rule.copy(id = "open-sync-2", name = "Second Rule", packages = setOf("com.google.android.youtube"))
                assertTrue(FocusController.ruleStore.save(secondRule))
                assertTrue(FocusController.onRuleSaved(secondRule, isNew = true))
                assertTrue(FocusController.state.value.enabledRules.any { it.id == secondRule.id })
                // Editing an already enabled rule applies immediately without leaving unapplied warning.
                val edited = secondRule.copy(dailyOpenLimit = 5)
                assertTrue(FocusController.ruleStore.save(edited))
                assertTrue(FocusController.onRuleSaved(edited, isNew = false))
                assertFalse(FocusController.ruleStore.hasUnappliedChanges(edited.id))
                assertTrue(FocusController.disableRule(edited.id))
                assertTrue(FocusController.ruleStore.delete(edited.id))
            }

            // UI Verification on MainActivity: Quick Focus UI absent, live 0/3 -> 1/3 -> Locked 3/3 sync on FocusTab & RulesTab.
            instrumentation.runOnMainSync {
                OpenCountTracker.resetForTest(context)
                FocusController.onOwnAppForegrounded()
            }
            context.startActivity(
                android.content.Intent(context, MainActivity::class.java)
                    .putExtra(ProAccessGate.EXTRA_DEBUG_PRO, true)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            device.waitForIdle(2_000)
            awaitSelector(By.text(context.getString(R.string.focus_armed_rules_title)), "armed rules header")
            assertFalse("Quick focus mode toggle must be removed", visible(By.text(context.getString(R.string.focus_mode_single))))
            assertFalse("Intervals mode toggle must be removed", visible(By.text(context.getString(R.string.focus_mode_intervals))))
            awaitSelector(By.textContains(context.getString(R.string.rule_open_limit_used, 0, 3)), "0/3 on FocusTab")

            // Record 1 open on Instagram, then return via onOwnAppForegrounded / onResume -> 1/3 visible immediately.
            val liveNow = ZonedDateTime.now()
            instrumentation.runOnMainSync {
                FocusController.onForegroundPackage(ig, emptySet(), SystemClock.elapsedRealtime(), liveNow)
                FocusController.onOwnAppForegrounded(SystemClock.elapsedRealtime(), liveNow.plusSeconds(1))
            }
            awaitSelector(By.textContains(context.getString(R.string.rule_open_limit_used, 1, 3)), "1/3 on FocusTab")
            awaitSelector(By.textContains(context.getString(R.string.rule_open_limit_summary, 3)), "Hero 3 opens / 24h on FocusTab")

            // Switch to Rules tab and verify live 1/3 there too.
            device.findObject(By.text(context.getString(R.string.tab_rules)))!!.click()
            awaitSelector(By.textContains(context.getString(R.string.rule_open_limit_used, 1, 3)), "1/3 on RulesTab")

            // Reach 3/3 and verify Locked state appears on RulesTab and FocusTab Hero card.
            instrumentation.runOnMainSync {
                FocusController.onForegroundPackage(ig, emptySet(), SystemClock.elapsedRealtime(), liveNow.plusSeconds(2))
                FocusController.onOwnAppForegrounded(SystemClock.elapsedRealtime(), liveNow.plusSeconds(3))
                FocusController.onForegroundPackage(ig, emptySet(), SystemClock.elapsedRealtime(), liveNow.plusSeconds(4))
                FocusController.onOwnAppForegrounded(SystemClock.elapsedRealtime(), liveNow.plusSeconds(5))
            }
            awaitSelector(By.textContains("3/3"), "Locked 3/3 on RulesTab")
            device.findObject(By.text(context.getString(R.string.tab_focus)))!!.click()
            awaitSelector(By.textContains("3/3"), "Locked 3/3 on FocusTab")
            awaitSelector(By.text(context.getString(R.string.home_in_focus)), "Hero In focus on locked OPEN_LIMIT")
            awaitSelector(By.text(context.getString(R.string.shield_deep_lock_title)), "Hero Deep Lock badge/footer on locked OPEN_LIMIT")
            awaitSelector(By.textContains(context.getString(R.string.focus_targets_paused, 1)), "Hero 1 blocked count")
        } finally {
            ProAccessGate.debugProOverride = null
            instrumentation.runOnMainSync {
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                    .toList().forEach { it.finish() }
                FocusController.fullAccessProvider = originalProvider
                OpenCountTracker.resetForTest(context)
                FocusController.stop()
                FocusController.pauseRule()
                FocusController.disconnect()
                restorePrefs(rulesPrefs, originalRules)
                restorePrefs(openPrefs, originalOpen)
                restorePrefs(onboardingPrefs, originalOnboarding)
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

    @Test fun openLimitCooldownDialogStaysOpenAndCompletesRestoreDisableDeleteAndApply() {
        assumeTrue("Isolated emulator only", Build.MODEL.contains("sdk") || Build.FINGERPRINT.contains("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val installed = AppSelection.load(context)
        val targetPkg = installed.firstOrNull { it.packageName == "com.android.chrome" }?.packageName
            ?: installed.firstOrNull()?.packageName
            ?: "com.instagram.android"
        val rulesPrefs = context.getSharedPreferences("rules", Context.MODE_PRIVATE)
        val openPrefs = context.getSharedPreferences(OpenCountTracker.PREFS_NAME, Context.MODE_PRIVATE)
        val onboardingPrefs = context.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
        val originalRules = rulesPrefs.all.toMap()
        val originalOpen = openPrefs.all.toMap()
        val originalOnboarding = onboardingPrefs.all.toMap()
        val originalProvider = FocusController.fullAccessProvider
        fun visible(selector: BySelector): Boolean {
            if (Build.VERSION.SDK_INT >= 33) {
                instrumentation.getUiAutomation(Configurator.getInstance().uiAutomationFlags).clearCache()
            }
            return device.hasObject(selector)
        }
        fun awaitSelector(selector: BySelector, label: String, timeoutMs: Long = 10_000L) {
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            while (SystemClock.elapsedRealtime() < deadline) {
                if (visible(selector)) return
                SystemClock.sleep(150)
            }
            assertTrue("Missing $label", visible(selector))
        }
        fun scrollToSelector(selector: BySelector, label: String) {
            repeat(5) {
                if (visible(selector)) return
                device.swipe(
                    device.displayWidth / 2,
                    device.displayHeight * 3 / 4,
                    device.displayWidth / 2,
                    device.displayHeight / 3,
                    25,
                )
                SystemClock.sleep(250)
            }
            awaitSelector(selector, label)
        }
        fun clickSelector(selector: BySelector, label: String, last: Boolean = false) {
            scrollToSelector(selector, label)
            val deadline = SystemClock.elapsedRealtime() + 5_000L
            while (SystemClock.elapsedRealtime() < deadline) {
                val matches = device.findObjects(selector)
                val target = if (last) matches.lastOrNull() else matches.firstOrNull()
                if (target != null) {
                    target.click()
                    return
                }
                SystemClock.sleep(150)
            }
            fail("Missing clickable $label")
        }
        fun assertCooldownDialogPersists() {
            val title = By.text(context.getString(R.string.cooldown_title))
            awaitSelector(title, "CooldownReleaseDialog title")
            awaitSelector(By.text(context.getString(R.string.cooldown_keep_focusing)), "Keep focusing button")
            // Stay open across multiple frames / 1s tick ticks (regression check against 1-frame self-dismissal).
            SystemClock.sleep(1_600)
            assertTrue("CooldownReleaseDialog must stay open for locked OPEN_LIMIT + COOLDOWN", visible(title))
        }
        fun lockRuleToThreeOpens(rule: FocusRule) {
            val liveNow = ZonedDateTime.now()
            instrumentation.runOnMainSync {
                OpenCountTracker.resetForTest(context)
                FocusController.stop()
                FocusController.pauseRule()
                rulesPrefs.edit().clear().commit()
                OnboardingProfile.complete(context)
                FocusController.connect()
                assertTrue(FocusController.ruleStore.save(rule))
                assertTrue(FocusController.enableRule(rule.id))
                repeat(3) { idx ->
                    val t = liveNow.plusSeconds((idx * 2).toLong())
                    FocusController.onForegroundPackage(targetPkg, emptySet(), SystemClock.elapsedRealtime() + idx * 100L, t)
                    FocusController.onOwnAppForegrounded(SystemClock.elapsedRealtime() + idx * 100L + 50L, t.plusSeconds(1))
                }
                assertTrue(FocusController.isOpenLimitRuleLocked(rule.id))
                assertFalse(FocusController.isRuleLocked(rule.id))
                assertFalse(FocusController.isHeroLocked(FocusController.state.value, storageError = false))
            }
        }
        try {
            val rule = FocusRule(
                id = "open-cooldown-ui",
                name = "Cooldown Open Limit",
                packages = setOf(targetPkg),
                startMinutes = 0,
                endMinutes = 1439,
                latitude = 0.0,
                longitude = 0.0,
                days = RulePolicy.EVERY_DAY,
                anywhere = true,
                lockMode = FocusLockMode.COOLDOWN,
                kind = RuleKind.OPEN_LIMIT,
                dailyOpenLimit = 3,
                perAppOpenLimits = emptyMap(),
            )
            instrumentation.runOnMainSync {
                FocusController.initialize(context)
                FocusController.fullAccessProvider = { true }
            }
            lockRuleToThreeOpens(rule)

            context.startActivity(
                android.content.Intent(context, MainActivity::class.java)
                    .putExtra(ProAccessGate.EXTRA_DEBUG_PRO, true)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )

            // FocusTab Hero shows locked COOLDOWN state (In focus + 45s delay + 1 blocked + Locked · 3/3 + Restore CTA).
            awaitSelector(By.text(context.getString(R.string.home_in_focus)), "Hero In focus")
            awaitSelector(By.text(context.getString(R.string.lock_mode_cooldown_title)), "Cooldown badge")
            awaitSelector(By.textContains(context.getString(R.string.focus_targets_paused, 1)), "1 blocked")
            awaitSelector(By.textContains("3/3"), "3/3 locked subtitle")
            val restoreLabel = context.getString(R.string.restore)
            awaitSelector(By.text(restoreLabel), "Restore access CTA")

            // 1) Hero Restore (ruleId = null) -> CooldownReleaseDialog must remain open!
            clickSelector(By.text(restoreLabel), "Hero Restore CTA")
            assertCooldownDialogPersists()
            clickSelector(By.text(context.getString(R.string.cooldown_keep_focusing)), "Keep focusing")
            device.waitForIdle(1_000)
            assertTrue(FocusController.isOpenLimitRuleLocked(rule.id))

            // 2) Armed rule Restore (ruleId != null, action = 0) -> CooldownReleaseDialog must remain open!
            clickSelector(By.text(restoreLabel), "Armed rule Restore CTA", last = true)
            assertCooldownDialogPersists()
            clickSelector(By.text(context.getString(R.string.cooldown_keep_focusing)), "Keep focusing")
            device.waitForIdle(1_000)

            // 3) RulesTab OFF toggle (action = 1) -> CooldownReleaseDialog must remain open!
            clickSelector(By.text(context.getString(R.string.tab_rules)), "Rules tab")
            awaitSelector(By.text(rule.name), "Rule card on RulesTab")
            val enabledSwitch = By.checkable(true).checked(true)
            clickSelector(enabledSwitch, "Enabled rule Switch")
            assertCooldownDialogPersists()
            clickSelector(By.text(context.getString(R.string.cooldown_keep_focusing)), "Keep focusing")
            device.waitForIdle(1_000)
            assertEquals(1, FocusController.state.value.enabledRules.size)

            // 4) RulesTab Delete (action = 2) -> CooldownReleaseDialog must remain open!
            clickSelector(By.text(context.getString(R.string.m_delete)), "Delete button")
            awaitSelector(By.text(context.getString(R.string.m_delete_note, rule.name)), "Delete confirm dialog")
            clickSelector(By.text(context.getString(R.string.m_delete)), "Delete confirm CTA", last = true)
            assertCooldownDialogPersists()
            clickSelector(By.text(context.getString(R.string.cooldown_keep_focusing)), "Keep focusing")
            device.waitForIdle(1_000)
            assertEquals(1, FocusController.state.value.enabledRules.size)

            // 5) RuleEditor Save (action = 3) -> raise limit 3 -> 5, Save -> CooldownReleaseDialog must remain open!
            clickSelector(By.text(context.getString(R.string.m_edit)), "Edit button")
            clickSelector(By.text(context.getString(R.string.onboarding_continue)), "Editor next")
            awaitSelector(By.text(context.getString(R.string.editor_open_limit_title)), "Open limit editor step")
            clickSelector(By.text("5"), "Open limit preset 5")
            clickSelector(By.text(context.getString(R.string.m_save_rule)), "Save rule button")
            assertCooldownDialogPersists()
            clickSelector(By.text(context.getString(R.string.cooldown_keep_focusing)), "Keep focusing")
            device.waitForIdle(1_000)

            // 6) RulesTab Apply (action = 3) -> complete full 45s wait -> Restore access now applies changes cleanly!
            clickSelector(By.text(context.getString(R.string.tab_rules)), "Rules tab")
            clickSelector(By.text(context.getString(R.string.m_apply)), "Apply button")
            assertCooldownDialogPersists()
            val restoreNowBtn = By.text(context.getString(R.string.cooldown_restore_now))
            awaitSelector(restoreNowBtn, "Enabled Restore access now after 45s", timeoutMs = 52_000L)
            device.waitForIdle(500)
            clickSelector(restoreNowBtn, "Restore access now button")
            val applyDeadline = SystemClock.elapsedRealtime() + 5_000L
            while (FocusController.ruleStore.hasUnappliedChanges(rule.id) && SystemClock.elapsedRealtime() < applyDeadline) {
                SystemClock.sleep(100)
            }
            assertFalse("Apply changes must complete after cooldown", FocusController.ruleStore.hasUnappliedChanges(rule.id))
            val appliedAfter = FocusController.state.value.enabledRules.firstOrNull { it.id == rule.id }
            val snapsAfter = FocusController.state.value.openCountSnapshots[rule.id]
            assertFalse(
                "Rule limit raised to 5 must unlock 3/5 (applied=$appliedAfter, snaps=$snapsAfter)",
                FocusController.isOpenLimitRuleLocked(rule.id),
            )

            // Verify all remaining completion paths (restoreRuleByUser, restoreByUser, disableRule, delete) on locked COOLDOWN.
            lockRuleToThreeOpens(rule)
            instrumentation.runOnMainSync {
                assertTrue(FocusController.restoreRuleByUser(rule.id))
                assertFalse(FocusController.isOpenLimitRuleLocked(rule.id))
            }
            lockRuleToThreeOpens(rule)
            instrumentation.runOnMainSync {
                assertTrue(FocusController.restoreByUser())
                assertFalse(FocusController.isOpenLimitRuleLocked(rule.id))
                assertTrue(FocusController.disableRule(rule.id))
                assertTrue(FocusController.state.value.enabledRules.isEmpty())
            }
            lockRuleToThreeOpens(rule)
            instrumentation.runOnMainSync {
                assertTrue(FocusController.ruleStore.delete(rule.id))
                assertTrue(FocusController.state.value.enabledRules.isEmpty())
            }

            // Verify onOwnAppForeground callback fires on onOwnAppForegrounded and clears on disconnect().
            var syncedCount = 0
            instrumentation.runOnMainSync {
                val prev = FocusController.onOwnAppForeground
                FocusController.onOwnAppForeground = { syncedCount++ }
                FocusController.onOwnAppForegrounded()
                assertEquals(1, syncedCount)
                FocusController.disconnect()
                assertNull(FocusController.onOwnAppForeground)
                FocusController.onOwnAppForeground = prev
            }
        } finally {
            ProAccessGate.debugProOverride = null
            instrumentation.runOnMainSync {
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                    .toList().forEach { it.finish() }
                FocusController.fullAccessProvider = originalProvider
                OpenCountTracker.resetForTest(context)
                FocusController.stop()
                FocusController.pauseRule()
                FocusController.disconnect()
                restorePrefs(rulesPrefs, originalRules)
                restorePrefs(openPrefs, originalOpen)
                restorePrefs(onboardingPrefs, originalOnboarding)
                OpenCountTracker.reload(context)
            }
        }
    }

    @Test fun pullToRefreshSyncsOpenCountSnapshotsAcrossFocusRulesAndInsightsTabs() {
        assumeTrue("Isolated emulator only", Build.MODEL.contains("sdk") || Build.FINGERPRINT.contains("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val installed = AppSelection.load(context)
        val targetApp = installed.firstOrNull { it.packageName == "com.android.chrome" }
            ?: installed.firstOrNull { it.packageName == "com.google.android.youtube" }
            ?: installed.firstOrNull()
        val ig = targetApp?.packageName ?: "com.instagram.android"
        val ruleLabel = targetApp?.label ?: "Instagram"
        val rulesPrefs = context.getSharedPreferences("rules", Context.MODE_PRIVATE)
        val openPrefs = context.getSharedPreferences(OpenCountTracker.PREFS_NAME, Context.MODE_PRIVATE)
        val onboardingPrefs = context.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
        val originalRules = rulesPrefs.all.toMap()
        val originalOpen = openPrefs.all.toMap()
        val originalOnboarding = onboardingPrefs.all.toMap()
        val originalProvider = FocusController.fullAccessProvider
        fun visible(selector: BySelector): Boolean {
            if (Build.VERSION.SDK_INT >= 33) {
                instrumentation.getUiAutomation(Configurator.getInstance().uiAutomationFlags).clearCache()
            }
            return device.hasObject(selector)
        }
        fun awaitSelector(selector: BySelector, label: String, timeoutMs: Long = 10_000L) {
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            while (SystemClock.elapsedRealtime() < deadline) {
                if (visible(selector)) return
                SystemClock.sleep(150)
            }
            assertTrue("Missing $label", visible(selector))
        }
        fun pullDownToRefresh() {
            device.swipe(
                device.displayWidth / 2,
                device.displayHeight / 4,
                device.displayWidth / 2,
                device.displayHeight * 4 / 5,
                25,
            )
            SystemClock.sleep(900)
        }
        try {
            val rule = FocusRule(
                id = "open-ptr-test",
                name = "$ruleLabel 10x",
                packages = setOf(ig),
                startMinutes = 0,
                endMinutes = 1439,
                latitude = 0.0,
                longitude = 0.0,
                days = RulePolicy.EVERY_DAY,
                anywhere = true,
                lockMode = FocusLockMode.FLEXIBLE,
                kind = RuleKind.OPEN_LIMIT,
                dailyOpenLimit = 10,
                perAppOpenLimits = emptyMap(),
            )
            val liveNow = ZonedDateTime.now()
            instrumentation.runOnMainSync {
                FocusController.initialize(context)
                FocusController.fullAccessProvider = { true }
                OpenCountTracker.resetForTest(context)
                FocusController.stop()
                FocusController.pauseRule()
                assertTrue(rulesPrefs.edit().clear().commit())
                assertTrue(OnboardingProfile.complete(context))
                FocusController.connect()
                assertTrue(FocusController.ruleStore.save(rule))
                assertTrue(FocusController.enableRule(rule.id))
            }

            context.startActivity(
                android.content.Intent(context, MainActivity::class.java)
                    .putExtra(ProAccessGate.EXTRA_DEBUG_PRO, true)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            device.waitForIdle(2_000)
            awaitSelector(By.textContains("0/10"), "Initial 0/10 on FocusTab")

            // Mutate underlying OpenCountTracker directly (simulating out-of-band UsageStats/service update),
            // then pull down to refresh on FocusTab and verify 3/10 syncs immediately to UI.
            val versionBefore = FocusController.state.value.openCountVersion
            instrumentation.runOnMainSync {
                repeat(3) { i ->
                    val ts = liveNow.plusSeconds((i * 10).toLong()).toInstant().toEpochMilli()
                    OpenCountTracker.evaluateForeground(
                        context = context,
                        packageName = ig,
                        activeOpenLimitRules = listOf(rule),
                        nowWallMs = ts,
                        dayOfWeek = liveNow.dayOfWeek,
                    )
                    OpenCountTracker.onOwnAppForegrounded(context, ts + 2_000L)
                }
            }
            pullDownToRefresh()
            awaitSelector(By.textContains("3/10"), "Synced 3/10 after pull-to-refresh on FocusTab")
            assertTrue(
                "Pull-to-refresh should increment openCountVersion",
                FocusController.state.value.openCountVersion > versionBefore,
            )
            val focusShot = File(context.getExternalFilesDir(null), "and_focus_open_limit_ptr.png")
            assertTrue(device.takeScreenshot(focusShot))

            // Pull down on Rules tab.
            device.findObject(By.text(context.getString(R.string.tab_rules)))!!.click()
            awaitSelector(By.textContains("3/10"), "3/10 on RulesTab")
            pullDownToRefresh()
            awaitSelector(By.textContains("3/10"), "3/10 retained after pull-to-refresh on RulesTab")
            val rulesShot = File(context.getExternalFilesDir(null), "and_rules_open_limit_ptr.png")
            assertTrue(device.takeScreenshot(rulesShot))

            // Pull down on Insights tab.
            device.findObject(By.text(context.getString(R.string.tab_insights)))!!.click()
            awaitSelector(By.text(context.getString(R.string.tab_insights)), "InsightsTab")
            pullDownToRefresh()
            awaitSelector(By.text(context.getString(R.string.tab_insights)), "InsightsTab healthy after pull-to-refresh")
        } finally {
            ProAccessGate.debugProOverride = null
            instrumentation.runOnMainSync {
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                    .toList().forEach { it.finish() }
                FocusController.fullAccessProvider = originalProvider
                OpenCountTracker.resetForTest(context)
                FocusController.stop()
                FocusController.pauseRule()
                FocusController.disconnect()
                restorePrefs(rulesPrefs, originalRules)
                restorePrefs(openPrefs, originalOpen)
                restorePrefs(onboardingPrefs, originalOnboarding)
                OpenCountTracker.reload(context)
            }
        }
    }

    @Test fun realAccessibilityServiceConnectsWithoutPriorDisclosureAndBlocksOpenLimit() {
        assumeTrue("Isolated emulator only", Build.MODEL.contains("sdk") || Build.FINGERPRINT.contains("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        Configurator.getInstance().setUiAutomationFlags(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val device = UiDevice.getInstance(instrumentation)
        val service = android.content.ComponentName(context, FocusAccessibilityService::class.java).flattenToString()
        val previousServices = android.provider.Settings.Secure.getString(
            context.contentResolver,
            android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ).orEmpty()
        val wasEnabled = android.provider.Settings.Secure.getInt(
            context.contentResolver,
            android.provider.Settings.Secure.ACCESSIBILITY_ENABLED,
            0,
        )
        val focusPrefs = AppSelection.preferences(context)
        val previousDisclosure = focusPrefs.getBoolean("disclosure", false)
        val rulesPrefs = context.getSharedPreferences("rules", Context.MODE_PRIVATE)
        val openPrefs = context.getSharedPreferences(OpenCountTracker.PREFS_NAME, Context.MODE_PRIVATE)
        val originalRules = rulesPrefs.all.toMap()
        val originalOpen = openPrefs.all.toMap()
        val originalProvider = FocusController.fullAccessProvider
        val targetPkg = instrumentation.context.packageName

        fun waitFor(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            while (!predicate() && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(100)
            }
            assertTrue("Timed out waiting for condition", predicate())
        }

        fun launchTarget() {
            context.startActivity(
                android.content.Intent()
                    .setComponent(android.content.ComponentName(targetPkg, FocusTestActivity::class.java.name))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP),
            )
        }

        try {
            // Simulate enabling Accessibility directly in Android Settings before disclosure pref is set.
            focusPrefs.edit().putBoolean("disclosure", false).commit()
            instrumentation.runOnMainSync {
                FocusController.initialize(context)
                FocusController.fullAccessProvider = { true }
                OpenCountTracker.resetForTest(context)
                FocusController.stop()
                FocusController.pauseRule()
                FocusController.disconnect()
            }
            val merged = (previousServices.split(':').filter { it.isNotBlank() } + service).distinct().joinToString(":")
            device.executeShellCommand("settings put secure enabled_accessibility_services $merged")
            device.executeShellCommand("settings put secure accessibility_enabled 1")

            // Must connect cleanly (no disableSelf suicide) and auto-record disclosure consent.
            waitFor { FocusController.state.value.connected }
            assertEquals(AccessibilityStatus.CONNECTED, FocusController.state.value.accessibilityStatus)
            assertTrue(focusPrefs.getBoolean("disclosure", false))

            val rule = FocusRule(
                id = "real-a11y-open-limit",
                name = "Real Service Open Limit",
                packages = setOf(targetPkg),
                startMinutes = 0,
                endMinutes = 1439,
                latitude = 0.0,
                longitude = 0.0,
                days = RulePolicy.EVERY_DAY,
                anywhere = true,
                lockMode = FocusLockMode.FLEXIBLE,
                kind = RuleKind.OPEN_LIMIT,
                dailyOpenLimit = 2,
                perAppOpenLimits = mapOf(targetPkg to 2),
            )
            instrumentation.runOnMainSync {
                assertTrue(FocusController.ruleStore.save(rule))
                assertTrue(FocusController.enableRule(rule.id))
            }

            // Open #1 via real OS Activity launch -> real FocusAccessibilityService event increments 0 -> 1.
            device.pressHome()
            SystemClock.sleep(800)
            launchTarget()
            waitFor { OpenCountTracker.snapshot(context, targetPkg, 2).used == 1 }
            // Stay in app past One UI LAUNCH_SETTLE_MS before leaving to Home so Open #2 counts as a distinct visit.
            SystemClock.sleep(OpenCountTracker.LAUNCH_SETTLE_MS + 300L)

            // Open #2 via Home -> real launch -> increments 1 -> 2.
            device.pressHome()
            SystemClock.sleep(800)
            launchTarget()
            waitFor { OpenCountTracker.snapshot(context, targetPkg, 2).used == 2 }
            SystemClock.sleep(OpenCountTracker.LAUNCH_SETTLE_MS + 300L)

            // Open #3 via Home -> real launch -> native TYPE_ACCESSIBILITY_OVERLAY shield must appear!
            device.pressHome()
            SystemClock.sleep(800)
            launchTarget()
            val expectedShieldTitle = context.getString(R.string.shield_open_limit_title, 2, 2)
            assertTrue(
                "Expected real OPEN_LIMIT shield '$expectedShieldTitle' on 3rd open",
                device.wait(androidx.test.uiautomator.Until.hasObject(By.text(expectedShieldTitle)), 6_000L),
            )
            // Restore access from shield releases flexibly.
            device.findObject(By.text(context.getString(R.string.restore)))!!.click()
            assertTrue(
                "Shield should dismiss after tapping Restore access",
                device.wait(androidx.test.uiautomator.Until.gone(By.text(expectedShieldTitle)), 5_000L),
            )
        } finally {
            instrumentation.runOnMainSync {
                FocusController.fullAccessProvider = originalProvider
                OpenCountTracker.resetForTest(context)
                FocusController.stop()
                FocusController.pauseRule()
                FocusController.disconnect()
                restorePrefs(rulesPrefs, originalRules)
                restorePrefs(openPrefs, originalOpen)
                OpenCountTracker.reload(context)
            }
            focusPrefs.edit().putBoolean("disclosure", previousDisclosure).commit()
            device.executeShellCommand(
                if (previousServices.isEmpty()) "settings delete secure enabled_accessibility_services"
                else "settings put secure enabled_accessibility_services $previousServices",
            )
            device.executeShellCommand("settings put secure accessibility_enabled $wasEnabled")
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
