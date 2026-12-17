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

        let headline = app.staticTexts["Stop tapping \"Ignore Limit\"."]
        XCTAssertTrue(headline.waitForExistence(timeout: 10), "Welcome headline should appear in EN")
        XCTAssertTrue(app.staticTexts["Deep Lock"].exists, "Deep Lock proof chip should exist")
        XCTAssertTrue(app.staticTexts["No VPN · Pomodoro"].exists, "No VPN · Pomodoro proof chip should exist")
        XCTAssertTrue(app.staticTexts["14 days free · No card"].exists, "14 days free proof chip should exist")

        let startButton = app.buttons["Get started"]
        XCTAssertTrue(startButton.exists && startButton.isHittable, "Get started CTA should be visible and tappable")
        XCTAssertTrue(app.buttons["Already subscribed? Sign in"].exists, "Sign-in shortcut should exist on Welcome")
    }

    func testDay15ExpiredPaywallShowsBannerContinueFreeAndV3Benefits() {
        launchApp(extraArguments: [
            "-offzoneStarterExpired",
            "-offzonePreviewPaywall",
            "-offzonePaywallVariant", "plain"
        ])

        let expiredBanner = app.staticTexts["Your 14-day free access has ended."]
        XCTAssertTrue(expiredBanner.waitForExistence(timeout: 10), "Day 15+ expired banner should be visible")

        let continueFree = app.buttons["pro.continueFree"]
        XCTAssertTrue(continueFree.waitForExistence(timeout: 5), "Continue with free basics button should exist")
        XCTAssertTrue(continueFree.label.localizedCaseInsensitiveContains("Continue with free basics"),
                      "Unexpected continue-free label: \(continueFree.label)")

        let ninetyMinBenefit = app.staticTexts.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "90 min")
        ).firstMatch
        let pomodoroBenefit = app.staticTexts.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "Pomodoro")
        ).firstMatch
        let deepLockBenefit = app.staticTexts.matching(
            NSPredicate(format: "label CONTAINS[c] %@", "Deep Lock")
        ).firstMatch

        XCTAssertTrue(ninetyMinBenefit.waitForExistence(timeout: 5), "Paywall should list 90 min benefit")
        XCTAssertTrue(pomodoroBenefit.exists, "Paywall should list Pomodoro benefit")
        XCTAssertTrue(deepLockBenefit.exists, "Paywall should list Deep Lock benefit")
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

        let gpsToggle = app.switches["Trigger at a place (optional)"]
        if !gpsToggle.waitForExistence(timeout: 8) {
            app.swipeUp()
        }
        XCTAssertTrue(gpsToggle.waitForExistence(timeout: 5), "Optional place trigger toggle should exist")
        XCTAssertEqual(gpsToggle.value as? String, "0", "Place GPS trigger should default to OFF")
    }
}
