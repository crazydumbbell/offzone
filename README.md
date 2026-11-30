# Offzone

Offzone (`Offzone: App Blocker & Focus`) is a privacy-first app blocker and focus timer with native iOS 18+ (SwiftUI / Apple Screen Time) and Android 8.0+ (Kotlin / Compose / AccessibilityService) clients and Firebase backend functions.

## Official Links

- Website: https://offzone.app/
- How it works: https://offzone.app/how-it-works/
- Pricing (14 days free, then optional Offzone Pro): https://offzone.app/pricing/
- Support & FAQ: https://offzone.app/support/
- Privacy Policy: https://offzone.app/privacy/
- AI Reference Index: https://offzone.app/llms.txt ([full](https://offzone.app/llms-full.txt))
- Apple App Store (`id6809377856`, iOS v2.2): https://apps.apple.com/us/app/offzone-app-blocker-focus/id6809377856
- Google Play (`com.exchip.roomdns`, Android v2.2.0): https://play.google.com/store/apps/details?id=com.exchip.roomdns

## Local Build

- iOS: open `RoomDNS.xcodeproj` in Xcode.
- Android: run `cd android && ./gradlew :app:assembleDebug`.
- Backend: run `cd functions && npm ci && npm test`.

The repository includes public client configuration, the GitHub Pages site (`docs/`), and the current Nook Cat artwork sources (plus historical Rue studies). Signing credentials, local build output, research exports, and internal handoffs stay outside Git. Store submission and device validation are separate release steps.
