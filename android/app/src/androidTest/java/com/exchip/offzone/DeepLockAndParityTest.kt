package com.exchip.offzone

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeepLockAndParityTest {
    @Test fun deepLockSurvivesDisconnectAndRefusesFreeRestoreAndMonitorStop() {
        assumeTrue("Isolated emulator only", Build.MODEL.contains("sdk") || Build.FINGERPRINT.contains("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val targetPkg = instrumentation.context.packageName
        val rulesPrefs = context.getSharedPreferences("rules", Context.MODE_PRIVATE)
        val originalRules = rulesPrefs.all.toMap()
        val onboardingPrefs = context.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
        val originalOnboarding = onboardingPrefs.all.toMap()
        val originalProvider = FocusController.fullAccessProvider
        try {
            instrumentation.runOnMainSync {
                FocusController.initialize(context)
                FocusController.fullAccessProvider = { true }
                FocusController.stop()
                FocusController.connect()
                assertTrue(FocusController.start(setOf(targetPkg), 15, lockMode = FocusLockMode.DEEP_LOCK))
                assertTrue(FocusController.isActiveDeepLock())
                assertTrue(FocusPersistence.load(context).hasDeepLock())

                // P0-4: Disconnecting Accessibility must NOT unlock Deep Lock or allow free restore.
                FocusController.disconnect()
                assertFalse(FocusController.state.value.connected)
                assertTrue(FocusController.isActiveDeepLock())
                assertTrue(FocusController.state.value.hasDeepLockWithoutAccessibility)
                assertTrue(FocusController.isHeroLocked(FocusController.state.value, storageError = false))
                assertFalse(FocusController.restoreByUser())
                assertFalse(FocusController.restoreQuickFocusByUser())
                assertNotNull(FocusController.state.value.session)
                assertTrue(FocusPersistence.load(context).hasDeepLock())

                // N7: stopPlaceMonitoring must NEVER wipe active Quick Focus / Deep Lock or persisted data.
                FocusController.stopPlaceMonitoring()
                assertNotNull(FocusController.state.value.session)
                assertEquals(FocusLockMode.DEEP_LOCK, FocusController.state.value.session?.lockMode)
                assertTrue(FocusPersistence.load(context).hasDeepLock())

                // R7-c: pauseRule must also refuse to terminate an active Deep Lock session.
                FocusController.pauseRule()
                assertTrue(FocusController.isActiveDeepLock())
                assertNotNull(FocusController.state.value.session)
                assertEquals(FocusLockMode.DEEP_LOCK, FocusController.state.value.session?.lockMode)
                assertTrue(FocusPersistence.load(context).hasDeepLock())

                // BootReceiver handles BOOT_COMPLETED safely without crashing or clearing persisted Deep Lock.
                BootCompletedReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
                assertTrue(FocusPersistence.load(context).hasDeepLock())

                // N13: Real bootCount + monotonic persistence blocks wall-clock-forward expiration.
                val boot = FocusPersistence.currentBootCount(context)
                val nowElapsed = SystemClock.elapsedRealtime()
                val nowWall = System.currentTimeMillis()
                val jumpedSnapshot = PersistedFocusSnapshot(
                    quick = PersistedFocusSession(
                        packages = setOf(targetPkg),
                        wallStartMs = nowWall - 120_000L,
                        wallEndMs = nowWall - 10_000L,
                        lockMode = FocusLockMode.DEEP_LOCK,
                        remainingMs = 15 * 60_000L,
                        elapsedSinceStartMs = 60_000L,
                    ),
                    savedBootCount = boot,
                    savedElapsedMs = nowElapsed - 5_000L,
                )
                val restored = FocusPersistence.restoreQuickSession(
                    persisted = jumpedSnapshot.quick,
                    nowElapsedMs = nowElapsed,
                    nowWallMs = nowWall,
                    savedBootCount = jumpedSnapshot.savedBootCount,
                    currentBootCount = boot,
                    savedElapsedMs = jumpedSnapshot.savedElapsedMs,
                )
                assertNotNull(restored)
                assertTrue(restored!!.remaining(nowElapsed) > 14 * 60_000L)

                assertTrue(OnboardingProfile.complete(context))
            }

            // UI check: Accessibility-off banner appears on FocusTab during Deep Lock with NO Restore button.
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .putExtra(ProAccessGate.EXTRA_DEBUG_PRO, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            val deadline = SystemClock.elapsedRealtime() + 8_000L
            val bannerText = context.getString(R.string.a11y_off_deep_lock_title)
            while (SystemClock.elapsedRealtime() < deadline && !device.hasObject(By.text(bannerText))) {
                SystemClock.sleep(150)
            }
            assertTrue("Expected Accessibility-off Deep Lock banner", device.hasObject(By.text(bannerText)))
            assertTrue(device.hasObject(By.text(context.getString(R.string.a11y_off_open_settings))))
            assertFalse("Deep Lock must not expose Restore access while Accessibility is off", device.hasObject(By.text(context.getString(R.string.restore))))
        } finally {
            ProAccessGate.debugProOverride = null
            instrumentation.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .toList().forEach { it.finish() }
                FocusController.fullAccessProvider = originalProvider
                FocusController.stop()
                FocusController.pauseRule()
                restorePrefs(rulesPrefs, originalRules)
                restorePrefs(onboardingPrefs, originalOnboarding)
            }
        }
    }

    @Test fun day15DowngradePausesExcessRulesAndRestoresOnPro() {
        assumeTrue("Isolated emulator only", Build.MODEL.contains("sdk") || Build.FINGERPRINT.contains("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val targetPkg = instrumentation.context.packageName
        val rulesPrefs = context.getSharedPreferences("rules", Context.MODE_PRIVATE)
        val originalRules = rulesPrefs.all.toMap()
        val originalProvider = FocusController.fullAccessProvider
        try {
            val flexRule = FocusRule(
                id = "n9-flex", name = "Flex 1", packages = setOf(targetPkg),
                startMinutes = 540, endMinutes = 1020, latitude = 0.0, longitude = 0.0,
                anywhere = true, lockMode = FocusLockMode.FLEXIBLE,
            )
            val deepRule = flexRule.copy(id = "n9-deep", name = "Deep 1", lockMode = FocusLockMode.DEEP_LOCK)
            val placeRule = flexRule.copy(id = "n9-place", name = "Place 1", anywhere = false, latitude = 37.5665, longitude = 126.9780)
            instrumentation.runOnMainSync {
                FocusController.initialize(context)
                FocusController.stop()
                FocusController.pauseRule()
                FocusController.fullAccessProvider = { true }
                assertTrue(FocusController.ruleStore.save(flexRule))
                assertTrue(FocusController.ruleStore.save(deepRule))
                assertTrue(FocusController.ruleStore.save(placeRule))
                assertTrue(FocusController.enableRule(flexRule.id))
                assertTrue(FocusController.enableRule(deepRule.id))
                assertTrue(FocusController.enableRule(placeRule.id))
                assertEquals(3, FocusController.state.value.enabledRules.size)

                // Day 15 transition: keeps 1 Flexible anywhere rule and pauses Deep Lock + Place.
                FocusController.fullAccessProvider = { false }
                FocusController.enforcePlanAccess(false)
                assertEquals(listOf(flexRule.id), FocusController.state.value.enabledRules.map { it.id })
                assertEquals(setOf(deepRule.id, placeRule.id), FocusController.state.value.pausedByPlanLimitIds)
                assertFalse("Free tier must reject enabling Deep Lock rule", FocusController.enableRule(deepRule.id))

                // Pro upgrade/restore automatically re-enables paused rules.
                FocusController.fullAccessProvider = { true }
                FocusController.enforcePlanAccess(true)
                assertEquals(setOf(flexRule.id, deepRule.id, placeRule.id), FocusController.state.value.enabledRules.map { it.id }.toSet())
                assertTrue(FocusController.state.value.pausedByPlanLimitIds.isEmpty())
            }
        } finally {
            instrumentation.runOnMainSync {
                FocusController.fullAccessProvider = originalProvider
                FocusController.stop()
                FocusController.pauseRule()
                restorePrefs(rulesPrefs, originalRules)
            }
        }
    }

    @Test fun placeSessionPersistenceRestoresMetadataAndPermissionCheck() {
        assumeTrue("Isolated emulator only", Build.MODEL.contains("sdk") || Build.FINGERPRINT.contains("generic"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val targetPkg = instrumentation.context.packageName
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val boot = FocusPersistence.currentBootCount(context)
        val snap = PersistedFocusSnapshot(
            ruleSessions = listOf(
                PersistedRuleSession(
                    ruleId = "place-recover-1",
                    packages = setOf(targetPkg),
                    wallStartMs = nowWall - 60_000L,
                    wallEndMs = nowWall + 30 * 60_000L,
                    lockMode = FocusLockMode.DEEP_LOCK,
                    dayKey = FocusStatsStore.dayKey(java.time.LocalDate.now()),
                    isPlace = true,
                    remainingMs = 30 * 60_000L,
                    elapsedSinceStartMs = 60_000L,
                    placeLatitude = 37.5665,
                    placeLongitude = 126.9780,
                    placeLabel = "Office",
                ),
            ),
            savedBootCount = boot,
            savedElapsedMs = nowElapsed,
            activePlaceRuleId = "place-recover-1",
        )
        assertTrue(FocusPersistence.save(context, snap))
        val loaded = FocusPersistence.load(context)
        assertEquals("place-recover-1", loaded.activePlaceRuleId)
        assertTrue(loaded.ruleSessions.single().isPlace)
        assertEquals(37.5665, loaded.ruleSessions.single().placeLatitude, 0.0001)
        assertEquals(126.9780, loaded.ruleSessions.single().placeLongitude, 0.0001)
        assertEquals("Office", loaded.ruleSessions.single().placeLabel)
        assertTrue(FocusPersistence.clear(context))
    }

    @Test fun starterClockRollbackUsesMaxObservedTimestamp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "starter_access_test_${System.nanoTime()}"
        val wrapped = object : android.content.ContextWrapper(context) {
            override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences(prefsName, mode)
        }
        try {
            val day0 = 1_750_000_000_000L
            StarterAccess.ensureStarted(wrapped, day0)
            assertEquals(14, StarterAccess.remainingDays(wrapped, day0))
            val day10 = day0 + 10 * StarterAccess.DAY_MS
            assertEquals(4, StarterAccess.remainingDays(wrapped, day10))
            // Rolling clock back to day 1 must NOT extend remaining days.
            assertEquals(4, StarterAccess.remainingDays(wrapped, day0 + StarterAccess.DAY_MS))
            // Account remote start earlier than local wins via min().
            val earlier = day0 - 3 * StarterAccess.DAY_MS
            assertEquals(earlier, StarterAccess.mergeRemoteStart(wrapped, earlier, day10))
            assertEquals(1, StarterAccess.remainingDays(wrapped, day10))
        } finally {
            context.deleteSharedPreferences(prefsName)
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
