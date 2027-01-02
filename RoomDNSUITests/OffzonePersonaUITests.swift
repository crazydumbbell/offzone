import XCTest

final class OffzonePersonaUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
        app = XCUIApplication()
    }

    private func launchApp(extraArguments: [String], resetState: Bool = true) {
        let baseArgs = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        let resetArg = resetState ? ["-offzoneResetDebugState"] : []
        app.launchArguments = baseArgs + resetArg + extraArguments
        app.launch()
    }

    func testWelcomeShowsValueHookAndStartButton() {
        launchApp(extraArguments: [])

        let headline = app.staticTexts["Stop tapping “Ignore Limit”."]
        XCTAssertTrue(headline.waitForExistence(timeout: 10), "Welcome headline should appear in EN with curly quotes")
        XCTAssertTrue(app.buttons["welcome.goal.work"].exists, "Work goal chip should exist")
        XCTAssertTrue(app.buttons["welcome.goal.rest"].exists, "Rest goal chip should exist")
        XCTAssertTrue(app.buttons["welcome.goal.presence"].exists, "Presence goal chip should exist")
        XCTAssertTrue(app.buttons["welcome.goal.personal"].exists, "Personal goal chip should exist")
        XCTAssertFalse(app.staticTexts["No VPN · Pomodoro"].exists, "Duplicate proof chips should be removed")

        app.buttons["welcome.goal.rest"].tap()

        let startButton = app.buttons["Get started"]
        XCTAssertTrue(startButton.exists && startButton.isHittable, "Get started CTA should be visible and tappable")
        XCTAssertTrue(app.buttons["Already subscribed? Sign in"].exists, "Sign-in shortcut should exist on Welcome")
    }

    func testDay15ExpiredPaywallShowsBannerContinueFreeAndV3Benefits() {
        launchApp(extraArguments: [
            "-offzoneStarterExpired",
            "-offzonePreviewPaywall",
            "-offzonePaywallVariant", "plain",
            "-offzoneHidePreviewNote"
        ])

        let expiredBanner = app.staticTexts["Your 14-day free access has ended."]
        XCTAssertTrue(expiredBanner.waitForExistence(timeout: 10), "Day 15+ expired banner should be visible")

        // First page shows all 3 plans and prices immediately without hiding behind "See plans".
        XCTAssertTrue(app.buttons["pro.annual"].waitForExistence(timeout: 5), "Annual plan card should appear on page 1")
        XCTAssertTrue(app.buttons["pro.lifetime"].exists, "Lifetime plan card should appear on page 1")
        XCTAssertTrue(app.buttons["pro.monthly"].exists, "Monthly plan card should appear on page 1")
        XCTAssertTrue(app.buttons["pro.annual"].isSelected, "Annual should be selected by default")
        XCTAssertTrue(app.buttons["pro.annual"].label.contains("$29.99"), "Annual price should be visible")
        XCTAssertTrue(app.buttons["pro.annual"].label.contains("50%"), "Annual savings badge should round to 50%")
        XCTAssertTrue(app.buttons["pro.monthly"].label.contains("$4.99"), "Monthly price should be visible")
        XCTAssertTrue(app.buttons["pro.lifetime"].label.contains("$89.99"), "Lifetime price should be $89.99")
        XCTAssertTrue(app.buttons["pro.lifetime"].label.contains("3× annual"), "Lifetime comparison copy should be visible")

        XCTAssertTrue(app.staticTexts["pro.freeBasicsRow"].exists, "Free basics comparison row should exist")
        let freeBasicsLabel = app.staticTexts["pro.freeBasicsRow"].label
        XCTAssertTrue(freeBasicsLabel.contains("7-day summary"), "Free basics row should reflect 7-day summary")
        XCTAssertFalse(freeBasicsLabel.contains("25 min timer"), "Free basics row must not reference removed 25 min timer")

        let deepLockBenefit = app.staticTexts.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "Deep Lock")
        ).firstMatch
        let rulesBenefit = app.staticTexts.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "10 concurrent rules")
        ).firstMatch
        let openLimitBenefit = app.staticTexts.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "24h open limits")
        ).firstMatch
        let stalePomodoro = app.staticTexts.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "Pomodoro")
        ).firstMatch
        let staleDuration = app.staticTexts.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "15–90")
        ).firstMatch

        XCTAssertTrue(deepLockBenefit.exists, "Paywall should list Deep Lock benefit")
        XCTAssertTrue(rulesBenefit.exists, "Paywall should list 10 concurrent rules benefit")
        XCTAssertTrue(openLimitBenefit.exists, "Paywall should list 24h open limits benefit")
        XCTAssertFalse(stalePomodoro.exists, "Paywall must not mention removed Pomodoro")
        XCTAssertFalse(staleDuration.exists, "Paywall must not mention removed 15–90 min quick focus")

        let continueFree = app.buttons["pro.continueFree"]
        XCTAssertTrue(continueFree.waitForExistence(timeout: 5), "Continue with free basics button should exist")
    }

    func testDay15ExpiredPaywallShowsAllThreeSignInOutcomes() {
        let cases: [(arg: String, expectedID: String)] = [
            ("proRestored", "account.outcome.proRestored"),
            ("signedInNoPro", "account.outcome.noPro"),
            ("signedInProCheckFailed", "account.outcome.proCheckFailed")
        ]
        for testCase in cases {
            app.terminate()
            launchApp(extraArguments: [
                "-offzoneStarterExpired",
                "-offzoneResetExpiredNotice",
                "-onboarding.completed", "YES",
                "-offzoneDebugSignInOutcome", testCase.arg
            ])
            let banner = app.descendants(matching: .any)[testCase.expectedID]
            XCTAssertTrue(banner.waitForExistence(timeout: 10), "Expected outcome banner \(testCase.expectedID) on expired paywall")
            if testCase.arg == "signedInProCheckFailed" {
                XCTAssertTrue(app.buttons["account.outcome.retry"].waitForExistence(timeout: 5), "Retry button should appear when Pro check fails")
            }
        }
        // Verify Continue with free basics exits the real Day 15+ expired paywall into the free basics flow.
        let continueFree = app.buttons["pro.continueFree"]
        XCTAssertTrue(continueFree.waitForExistence(timeout: 5), "Continue with free basics button should exist")
        continueFree.tap()
        XCTAssertTrue(app.navigationBars["Focus"].waitForExistence(timeout: 5),
            "Continue with free basics should exit real expired paywall into Focus home")
        XCTAssertFalse(app.buttons["Start 25 min focus now"].exists,
            "Quick 25 min focus CTA must not exist after removing Quick Focus UI")
    }

    func testAccountManageShowsAppleGoogleAndEmailSignIn() {
        launchApp(extraArguments: [
            "-offzoneStarterExpired",
            "-offzonePreviewAccount",
            "-offzonePreviewAccountManage"
        ])

        let title = app.navigationBars["Manage account"]
        XCTAssertTrue(title.waitForExistence(timeout: 10), "Manage account sheet should open")

        let appleButton = app.buttons.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "Apple")
        ).firstMatch
        let googleButton = app.buttons["Sign in with Google"]
        let emailButton = app.buttons["Continue with email"]

        XCTAssertTrue(appleButton.waitForExistence(timeout: 5), "Apple sign-in button should exist")
        XCTAssertTrue(googleButton.waitForExistence(timeout: 5), "Google sign-in button should exist")
        XCTAssertTrue(emailButton.waitForExistence(timeout: 5), "Email sign-in button should exist")
        XCTAssertTrue(appleButton.isEnabled, "Apple sign-in button should be enabled")
        XCTAssertTrue(googleButton.isEnabled, "Google sign-in button should be enabled")
        XCTAssertTrue(emailButton.isEnabled, "Email sign-in button should be enabled")
    }

    func testFocusStageThreeTabSwitching() {
        launchApp(extraArguments: [
            "-offzoneDebugPro",
            "-onboarding.completed", "YES"
        ])

        let tabBar = app.tabBars.firstMatch
        XCTAssertTrue(tabBar.waitForExistence(timeout: 10), "3-tab bar should appear on Focus Stage home")

        let focusTab = tabBar.buttons["Focus"]
        let rulesTab = tabBar.buttons["Rules"]
        let insightsTab = tabBar.buttons["Insights"]
        XCTAssertTrue(focusTab.exists && rulesTab.exists && insightsTab.exists,
                      "All three tabs (Focus, Rules, Insights) should exist")
        XCTAssertTrue(app.navigationBars["Focus"].waitForExistence(timeout: 5))

        rulesTab.tap()
        XCTAssertTrue(app.navigationBars["Rules"].waitForExistence(timeout: 5), "Rules tab should display Rules screen")

        insightsTab.tap()
        XCTAssertTrue(app.navigationBars["Insights"].waitForExistence(timeout: 5), "Insights tab should display Insights screen")

        focusTab.tap()
        XCTAssertTrue(app.navigationBars["Focus"].waitForExistence(timeout: 5), "Focus tab should return to Focus Stage")
    }

    func testRuleEditorDefaultsGPSOff() {
        launchApp(extraArguments: [
            "-offzoneDebugPro",
            "-onboarding.completed", "YES",
            "-offzonePreviewSchedule"
        ])

        let step1Title = app.staticTexts["ruleEditor.title"]
        XCTAssertTrue(step1Title.waitForExistence(timeout: 8), "Rule editor step 1 title should exist")
        XCTAssertEqual(step1Title.label, "Choose your schedule", "Step 1 should show Choose your schedule")

        let nextButton = app.buttons["ruleEditor.nextStep"]
        XCTAssertTrue(nextButton.waitForExistence(timeout: 8), "Rule editor step 1 should show Next: Lock & place")
        nextButton.tap()

        XCTAssertEqual(step1Title.label, "Lock & place", "Step 2 should update header title to Lock & place")

        let gpsToggle = app.switches["Trigger at a place (optional)"]
        if !gpsToggle.waitForExistence(timeout: 5) {
            app.swipeUp()
        }
        XCTAssertTrue(gpsToggle.waitForExistence(timeout: 5), "Optional place trigger toggle should exist on step 2")
        XCTAssertEqual(gpsToggle.value as? String, "0", "Place GPS trigger should default to OFF")
        XCTAssertTrue(app.buttons["ruleEditor.saveRule"].exists, "Save rule button should exist on step 2")
    }

    func testRuleEditorOpenCountModeSwitchesPresetsAndStepper() {
        launchApp(extraArguments: [
            "-offzoneDebugPro",
            "-onboarding.completed", "YES",
            "-offzonePreviewSchedule"
        ])

        let openCountTab = app.buttons["Open count"]
        XCTAssertTrue(openCountTab.waitForExistence(timeout: 8), "Open count segment should exist in rule editor")
        openCountTab.tap()

        let summary = app.staticTexts["ruleEditor.openLimit.summary"]
        XCTAssertTrue(summary.waitForExistence(timeout: 5), "Open count summary label should appear")
        XCTAssertEqual(summary.label, "3 opens / 24h", "Default open limit should be 3 opens / 24h")
        XCTAssertEqual(
            app.staticTexts.matching(NSPredicate(format: "label == %@", "3 opens / 24h")).count,
            1,
            "3 opens / 24h must appear once in the card header without duplicating in the stepper"
        )

        let preset5 = app.buttons["ruleEditor.openLimit.preset.5"]
        XCTAssertTrue(preset5.exists, "Preset 5 chip should exist")
        preset5.tap()
        XCTAssertEqual(summary.label, "5 opens / 24h", "Tapping preset 5 should update limit")

        let preset10 = app.buttons["ruleEditor.openLimit.preset.10"]
        XCTAssertTrue(preset10.exists, "Preset 10 chip should exist")
        preset10.tap()
        XCTAssertEqual(summary.label, "10 opens / 24h", "Tapping preset 10 should update limit")

        let stepper = app.steppers["ruleEditor.openLimit.stepper"]
        XCTAssertTrue(stepper.waitForExistence(timeout: 5), "Open limit stepper should exist")
        XCTAssertTrue(
            stepper.label.contains("Open count") || stepper.staticTexts["Open count"].exists,
            "Open limit stepper should label itself 'Open count' instead of repeating the limit summary"
        )
        stepper.buttons.element(boundBy: 1).tap()
        XCTAssertEqual(summary.label, "11 opens / 24h", "Stepper increment should update limit to 11")

        let pass10 = app.buttons["ruleEditor.openPass.10"]
        XCTAssertTrue(pass10.exists, "10m pass chip should exist")
        pass10.tap()
        XCTAssertTrue(pass10.isSelected, "10m pass chip should become selected")

        app.buttons["ruleEditor.nextStep"].tap()
        XCTAssertEqual(app.staticTexts["ruleEditor.title"].label, "Lock & place")
        XCTAssertFalse(app.switches["Trigger at a place (optional)"].exists, "Place trigger should be hidden for Open count rules")
    }

    func testQuickFocusSettingsCompletelyRemovedFromFocusAndOnboarding() {
        launchApp(extraArguments: [
            "-offzoneDebugPro",
            "-offzonePreviewAuthorized",
            "-onboarding.completed", "YES"
        ])

        XCTAssertTrue(app.navigationBars["Focus"].waitForExistence(timeout: 10), "Focus screen should load cleanly")
        let forbiddenLabels = [
            "Single",
            "Intervals",
            "15 min",
            "25 min",
            "50 min",
            "90 min",
            "Start 25 min focus now"
        ]
        for label in forbiddenLabels {
            XCTAssertFalse(app.buttons[label].exists, "Quick Focus button '\(label)' must not exist on Focus tab")
            XCTAssertFalse(app.staticTexts[label].exists, "Quick Focus text '\(label)' must not exist on Focus tab")
        }

        // Verify onboarding permission screen no longer shows "Start 25 min focus now" and auto-activates saved rule.
        app.terminate()
        launchApp(extraArguments: [
            "-offzoneDebugPro"
        ])

        XCTAssertTrue(app.staticTexts["Connect Screen Time"].waitForExistence(timeout: 8), "Permission screen should appear")
        XCTAssertFalse(app.buttons["Start 25 min focus now"].exists, "Onboarding permission screen must not show Start 25 min focus now")
        XCTAssertFalse(app.staticTexts["Start 25 min focus now"].exists)

        // Walk through rule creation and verify saving automatically enables the new Open count rule on Focus tab.
        app.buttons["Choose apps"].tap()
        XCTAssertTrue(app.staticTexts["Choose apps to put aside"].waitForExistence(timeout: 8))
        let chooseTargetsCard = app.buttons["targets.chooseApps"]
        XCTAssertTrue(chooseTargetsCard.waitForExistence(timeout: 5))
        chooseTargetsCard.tap()
        let continueButton = app.buttons["Continue"]
        XCTAssertTrue(continueButton.waitForExistence(timeout: 5))
        continueButton.tap()

        let openCountTab = app.buttons["Open count"]
        XCTAssertTrue(openCountTab.waitForExistence(timeout: 8))
        openCountTab.tap()
        app.buttons["ruleEditor.nextStep"].tap()
        app.buttons["ruleEditor.saveRule"].tap()

        XCTAssertTrue(app.navigationBars["Focus"].waitForExistence(timeout: 8), "Saving rule should land on Focus tab")
        let armedSummary = app.staticTexts.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "0/3 used")
        ).firstMatch
        XCTAssertTrue(armedSummary.waitForExistence(timeout: 8), "Newly saved Open count rule should auto-activate and display 0/3 used on Focus tab")
    }

    func testOpenLimitRulesDisplayLiveCountsOnFocusAndRulesTabs() {
        launchApp(extraArguments: [
            "-offzoneDebugPro",
            "-onboarding.completed", "YES",
            "-offzonePreviewOpenLimitActive"
        ])

        XCTAssertTrue(app.navigationBars["Focus"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["Single"].exists)
        XCTAssertFalse(app.buttons["25 min"].exists)

        let instagramLabel = app.staticTexts["Instagram"]
        XCTAssertTrue(instagramLabel.waitForExistence(timeout: 8), "Active Open Count rule should appear on Focus tab without scrolling")
        let usedOneOfThree = app.staticTexts.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "1/3 used")
        ).firstMatch
        XCTAssertTrue(usedOneOfThree.exists, "Focus tab should display live 1/3 open count")

        app.tabBars.firstMatch.buttons["Rules"].tap()
        XCTAssertTrue(app.navigationBars["Rules"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] %@", "1/3 used")).firstMatch.exists)
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] %@", "2/5 used")).firstMatch.exists)

        // Locked state (3/3) displays Locked countdown on Focus tab.
        app.terminate()
        launchApp(extraArguments: [
            "-offzoneDebugPro",
            "-onboarding.completed", "YES",
            "-offzonePreviewOpenLimitLocked"
        ])
        XCTAssertTrue(app.navigationBars["Focus"].waitForExistence(timeout: 10))
        let lockedText = app.staticTexts.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "Locked · 3/3")
        ).firstMatch
        XCTAssertTrue(lockedText.waitForExistence(timeout: 8), "Locked 3/3 open count rule should appear on Focus tab")
    }

    func testEditingShieldingCooldownRuleRequires45sReleaseBeforeApplyingChanges() {
        launchApp(extraArguments: [
            "-offzoneDebugPro",
            "-onboarding.completed", "YES",
            "-offzonePreviewCooldownShielding"
        ])

        XCTAssertTrue(app.navigationBars["Focus"].waitForExistence(timeout: 10), "Focus screen should load")
        app.tabBars.firstMatch.buttons["Rules"].tap()
        XCTAssertTrue(app.navigationBars["Rules"].waitForExistence(timeout: 5))

        let ruleRowButton = app.buttons.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "Cooldown Focus")
        ).firstMatch
        XCTAssertTrue(ruleRowButton.waitForExistence(timeout: 8), "Cooldown Focus row should appear on Rules tab")
        ruleRowButton.tap()

        XCTAssertTrue(app.staticTexts["Choose apps to put aside"].waitForExistence(timeout: 8), "Editing a rule opens targets step first")
        let continueButton = app.buttons["Continue"]
        XCTAssertTrue(continueButton.waitForExistence(timeout: 5))
        continueButton.tap()

        XCTAssertTrue(app.staticTexts["ruleEditor.title"].waitForExistence(timeout: 8))
        app.buttons["ruleEditor.nextStep"].tap()
        XCTAssertEqual(app.staticTexts["ruleEditor.title"].label, "Lock & place")

        // Even trying to switch the draft lock mode to Flexible must not bypass the active 45s cooldown.
        let flexibleCard = app.buttons.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "Flexible")
        ).firstMatch
        XCTAssertTrue(flexibleCard.waitForExistence(timeout: 5))
        flexibleCard.tap()

        app.buttons["ruleEditor.saveRule"].tap()

        let cooldownTitle = app.staticTexts["Take a breath"]
        XCTAssertTrue(cooldownTitle.waitForExistence(timeout: 8), "Saving an actively shielding cooldown rule must present the 45s release sheet")
        let keepFocusing = app.buttons["Keep focusing"]
        XCTAssertTrue(keepFocusing.exists, "Keep focusing button should be present on cooldown sheet")
        let waitButton = app.buttons.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "Wait")
        ).firstMatch
        XCTAssertTrue(waitButton.exists, "45s countdown wait button should exist")
        XCTAssertFalse(waitButton.isEnabled, "Restore button must stay disabled during 45s cooldown")

        keepFocusing.tap()
        XCTAssertTrue(app.navigationBars["Focus"].waitForExistence(timeout: 5))

        // Dismissing cooldown keeps the saved changes unapplied instead of bypassing the active cooldown.
        app.tabBars.firstMatch.buttons["Rules"].tap()
        XCTAssertTrue(app.staticTexts["Unapplied changes"].waitForExistence(timeout: 5), "Changes must remain unapplied after cancelling cooldown")
        let applyButton = app.buttons["Apply changes"]
        XCTAssertTrue(applyButton.exists, "Apply changes action should remain available on the rule row")
    }

    func testPullToRefreshWorksAcrossFocusRulesAndInsightsTabs() {
        launchApp(extraArguments: [
            "-offzoneDebugPro",
            "-onboarding.completed", "YES",
            "-offzonePreviewOpenLimitActive"
        ])

        XCTAssertTrue(app.navigationBars["Focus"].waitForExistence(timeout: 10))
        let instagramLabel = app.staticTexts["Instagram"]
        XCTAssertTrue(instagramLabel.waitForExistence(timeout: 8))

        // Pull down on Focus tab to trigger native refreshable sync.
        let topAnchor = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.30))
        let bottomAnchor = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.80))
        topAnchor.press(forDuration: 0.05, thenDragTo: bottomAnchor)
        XCTAssertTrue(instagramLabel.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] %@", "1/3 used")).firstMatch.exists)

        // Pull down on Rules tab.
        app.tabBars.firstMatch.buttons["Rules"].tap()
        XCTAssertTrue(app.navigationBars["Rules"].waitForExistence(timeout: 5))
        topAnchor.press(forDuration: 0.05, thenDragTo: bottomAnchor)
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] %@", "1/3 used")).firstMatch.waitForExistence(timeout: 5))

        // Pull down on Insights tab.
        app.tabBars.firstMatch.buttons["Insights"].tap()
        XCTAssertTrue(app.navigationBars["Insights"].waitForExistence(timeout: 5))
        topAnchor.press(forDuration: 0.05, thenDragTo: bottomAnchor)
        XCTAssertTrue(app.navigationBars["Insights"].waitForExistence(timeout: 5))
    }

    func testMiniPixelRoomAndDecorateShopSheetOpenOnHome() {
        launchApp(extraArguments: [
            "-offzoneDebugPro",
            "-onboarding.completed", "YES",
            "-offzonePreviewOpenLimitActive"
        ])

        XCTAssertTrue(app.navigationBars["Focus"].waitForExistence(timeout: 10), "Focus screen should load")
        XCTAssertTrue(app.descendants(matching: .any)["nookRoom.diorama"].waitForExistence(timeout: 5), "Mini Pixel Room diorama should be visible on Home")
        XCTAssertTrue(app.descendants(matching: .any)["nookRoom.creditsBadge"].exists, "Credits badge should be visible on Mini Pixel Room")

        let placedCount = app.staticTexts["nookRoom.placedCount"]
        XCTAssertTrue(placedCount.waitForExistence(timeout: 5), "Placed item counter should appear below the room")
        XCTAssertEqual(placedCount.label, "2/8", "Starter room should start with 2/8 items placed")

        let decorateButton = app.buttons["nookRoom.decorateButton"]
        XCTAssertTrue(decorateButton.waitForExistence(timeout: 5), "Decorate button should exist on Mini Pixel Room")
        decorateButton.tap()

        XCTAssertTrue(app.navigationBars["Nook Room"].waitForExistence(timeout: 5), "Room Shop sheet should open")
        let lampCard = app.buttons["nookShop.item.lamp"]
        XCTAssertTrue(lampCard.waitForExistence(timeout: 5), "Lamp item should appear in the room shop grid")
        lampCard.tap()

        let doneButton = app.buttons["nookShop.done"]
        XCTAssertTrue(doneButton.waitForExistence(timeout: 5), "Done button should close room shop sheet")
        doneButton.tap()

        XCTAssertTrue(app.navigationBars["Focus"].waitForExistence(timeout: 5), "Should return to Focus screen")
        XCTAssertEqual(placedCount.label, "3/8", "Buying and placing the lamp should increment placed count to 3/8")
    }
}
