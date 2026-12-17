import XCTest

final class OffzonePersonaUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        continueAfterFailure = false
        app = XCUIApplication()
    }

    private func launchApp(extraArguments: [String]) {
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"] + extraArguments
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

        let deepLockBenefit = app.staticTexts.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "Deep Lock")
        ).firstMatch
        let rulesBenefit = app.staticTexts.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "10 concurrent rules")
        ).firstMatch
        let pomodoroBenefit = app.staticTexts.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "Pomodoro")
        ).firstMatch

        XCTAssertTrue(deepLockBenefit.exists, "Paywall should list Deep Lock benefit")
        XCTAssertTrue(rulesBenefit.exists, "Paywall should list 10 concurrent rules benefit")
        XCTAssertTrue(pomodoroBenefit.exists, "Paywall should list Pomodoro benefit")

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
        XCTAssertTrue(app.buttons["Start 25 min focus now"].waitForExistence(timeout: 5)
            || app.navigationBars["Focus"].waitForExistence(timeout: 5),
            "Continue with free basics should exit real expired paywall into free basics flow")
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
}
