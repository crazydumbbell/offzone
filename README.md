# Offzone

Offzone 3.1.1 (`Offzone: App Blocker & Focus`, `3.1.1 (18)`) is a rule-based Deep Lock app blocker for iOS 18+ (SwiftUI, Apple Screen Time) and Android 8.0+ (Kotlin, Jetpack Compose, AccessibilityService, optional Usage Access), backed by Firebase Functions and RevenueCat — with no local VPN and no $99/yr subscription trap.

## What Offzone 3.1.1 Includes

- Three-tab rule-centered UI (`Focus`, `Rules`, `Insights`) with Nook Cat, multi-weight typography, Night Sanctuary dark mode, and 120fps spring motion (Quick Focus timer setup removed in v3.1.1; new rules activate automatically on save)
- 14 days of full free starter access from first launch with no sign-in or card, followed by a permanent Day 15+ Free Forever floor (1 active Flexible rule, 7-day summary, journal read/export/delete, always-free emergency `Restore access`)
- Offzone Pro (`$4.99/mo`, `$29.99/yr` — save 50%, or `$89.99` one-time Lifetime — 3× Annual across iOS & Android): Deep Lock (with iOS app-removal protection), 45s breathing delay, up to 10 concurrent rules (strictest lock wins), optional 150 m place zones (off by default, manual `Start focus`; 1 active place zone on Android), and local journal writing
- Daily app time limits (5–720 min) without a local VPN so corporate VPNs and private DNS stay untouched
- Per-app 24h open-count limits (*Open count*, 1–50 opens per app in a rolling 24-hour window): native `ApplicationToken`/`ActivityCategoryToken` matching, `DeviceActivityEvent` threshold + foreground re-lock, and live `openCountRevision` updates on iOS; real-time AccessibilityService foreground & window-change tracking, 0ms exit on Offzone/home/screen-off, ledger lock fallback, IME filtering, 3-second bounce debounce, and monotonic clock-rollback defense on Android (no bypass of active schedules or Deep Lock)
- Four 1-tap smart templates (*Deep Work*, *Sleep Shield*, *Social 30m Limit*, *Study Zone*)
- On-device 7-day focus insights, completion rate, streak tracking, and always-free emergency `Restore access`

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

- iOS: open `RoomDNS.xcodeproj` in Xcode (marketing version `3.1.1`, build `18`).
- Android: run `cd android && ./gradlew :app:assembleDebug` (`versionName "3.1.1"`, `versionCode 18`).
- Backend: run `cd functions && npm ci && npm test`.
- Repo checks: run `python3 tools/check_localization.py`, `python3 tools/check_aso.py`, `python3 tools/check_product_alignment.py --self-test`, `python3 tools/check_bug_prevention.py`, `python3 tools/check_nook_assets.py`, and `swiftc RoomDNS/App/ProJournal.swift tools/check_pro_journal.swift -o /tmp/check_pro_journal && /tmp/check_pro_journal && rm -f /tmp/check_pro_journal`.
- Permanent quality and regression rules: [BUG_PREVENTION_RULES.md](BUG_PREVENTION_RULES.md).

The repository includes public client configuration, 10-locale App Store and Google Play metadata (`store/aso/`), the `offzone.app` static site (`docs/`), and current Nook Cat artwork sources (plus historical Rue studies). Signing credentials, local build output, research exports, and internal handoffs stay outside Git. Store submission and device validation are separate release steps.
