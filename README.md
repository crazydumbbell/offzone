# Offzone

Offzone 3.0 (`Offzone: App Blocker & Focus`, `3.0.0 (15)`) is a privacy-first app blocker and focus timer with native iOS 18+ (SwiftUI, FamilyControls, ManagedSettings, DeviceActivity) and Android 8.0+ (Kotlin, Jetpack Compose, AccessibilityService, optional UsageStatsManager) clients plus Firebase backend functions.

## What Offzone 3.0 Includes

- Three-tab UI (`Focus`, `Rules`, `Insights`) with weekly planning and daily reflections embedded inside `Insights`
- Concurrent multi-rule engine (up to 10 active slots) merging blocked targets across schedules, daily limits, and optional 150 m place zones; the strictest active lock mode (`Deep Lock`, `45s delay`, or `Flexible`) wins
- Daily app time limits (5–720 min) without a local VPN using `DeviceActivityEvent` on iOS and optional `UsageStatsManager` (with local `AccessibilityService` fallback) on Android
- Pomodoro Focus and Break cycles (`25/5`, `50/10`, `90/15`) alongside `15/25/50/90` min single focus blocks
- Four 1-tap smart templates (*Deep Work*, *Sleep Shield*, *Social 30m Limit*, *Study Zone*)
- On-device 7-day focus insights, completion rate, streak tracking, and always-free emergency `Restore access`
- 14 days of free starter access from first launch with no sign-in or payment card, followed by optional Offzone Pro (Monthly, Annual, or one-time Lifetime)

## Official Links

- Website: https://offzone.app/
- How it works: https://offzone.app/how-it-works/
- Pricing (14 days free, then optional Offzone Pro): https://offzone.app/pricing/
- App Blocker Comparisons: https://offzone.app/alternatives/
- Guides & Blog: https://offzone.app/blog/
- Support & FAQ: https://offzone.app/support/
- Privacy Policy: https://offzone.app/privacy/
- AI Reference Index: https://offzone.app/llms.txt ([full](https://offzone.app/llms-full.txt))
- Apple App Store (`id6809377856`, bundle `com.exchip.roomdns`): https://apps.apple.com/us/app/offzone-app-blocker-focus/id6809377856
- Google Play (`com.exchip.roomdns`): https://play.google.com/store/apps/details?id=com.exchip.roomdns

## Local Build & Verification

- iOS: open `RoomDNS.xcodeproj` in Xcode (marketing version `3.0.0`, build `15`).
- Android: run `cd android && ./gradlew :app:assembleDebug` (`versionName "3.0.0"`, `versionCode 15`).
- Backend: run `cd functions && npm ci && npm test`.
- Repo checks: run `python3 tools/check_localization.py`, `python3 tools/check_aso.py`, `python3 tools/check_product_alignment.py --self-test`, `python3 tools/check_nook_assets.py`, and `swiftc RoomDNS/App/ProJournal.swift tools/check_pro_journal.swift -o /tmp/check_pro_journal && /tmp/check_pro_journal && rm -f /tmp/check_pro_journal`.

The repository includes public client configuration, 10-locale App Store and Google Play metadata (`store/aso/`), the `offzone.app` static site (`docs/`), and current Nook Cat artwork sources (plus historical Rue studies). Signing credentials, local build output, research exports, and internal handoffs stay outside Git. Store submission and device validation are separate release steps.
