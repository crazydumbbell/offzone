# Offzone Design System

## 2026-12-18 현재 디자인 기준 (v3.0.1 · 다중 웨이트 타이포 · Night Sanctuary 다크모드 · Nook Cat)

아래 과거 D-44~D-59 기록보다 이 절이 우선한다.

### 1. 타이포그래피 (다중 웨이트 복원 + `tnum`)
단일 웨이트 장식 폰트(`Jua-Regular.ttf`, `Fredoka-SemiBold.ttf`)를 본문·타이머·고지에 강제하던 방식을 폐기하고, 4단계 웨이트(Regular / Medium / SemiBold / Bold)와 고정폭 숫자(`monospacedDigit` / `tnum`)를 복원한다.

| 역할 토큰 | iOS (SwiftUI) | Android (Compose) | 굵기·규칙 |
|---|---|---|---|
| `heroTimer` | `.system(.largeTitle, design: .rounded).weight(.bold)` (44pt 기준 `ScaledMetric`) | `FontFamily.SansSerif` / 가변 디스플레이 Bold `44.sp`, `fontFeatureSettings = "tnum"` | Bold(700), `-0.02em`, `tnum` 필수 |
| `screenTitle` | `.system(.largeTitle, design: .rounded).weight(.bold)` | `headlineLarge` Bold `30.sp / 36.sp`, `LineBreak.Heading` | Bold(700), `-0.02em` |
| `cardTitle` | `.system(.title2, design: .rounded).weight(.bold)` | `titleLarge` SemiBold `20.sp / 26.sp`, `LineBreak.Heading` | SemiBold(600)–Bold(700) |
| `control` | `.system(.headline, design: .default).weight(.semibold)` | `labelLarge` SemiBold `16.sp / 20.sp` | SemiBold(600), 버튼·칩·탭 |
| `body` | `.system(.body, design: .default).weight(.regular)` | `bodyLarge` Regular `16.sp / 23.sp`, `LineBreak.Paragraph` | Regular(400), 10개 로케일 자동 대응 |
| `caption` | `.system(.footnote, design: .default).weight(.medium)` | `bodySmall` Medium `13.sp / 18.sp` | Medium(500), 법적 고지·보조 |

Dynamic Type(`.dynamicTypeSize(.large)` 강제 고정 금지)과 Android `font_scale 1.6`에서 잘림 없이 동작하며 모든 조작 요소는 iOS 44pt / Android 48dp 이상 터치 영역을 지킨다.

### 2. 시맨틱 컬러 (Light + Night Sanctuary 다크모드)
시스템 다크 모드를 1급 테마로 지원한다(`preferredColorScheme(.light)` 고정 금지). 라이트 모드 경고색은 WCAG AA(4.5:1 이상)를 충족하도록 `#735324`(5.7:1+)로 보강했다.

| 시맨틱 토큰 | 라이트 (`Light`) | 다크 (`Night Sanctuary`) | 용도 |
|---|---|---|---|
| `canvas` | `#F7F0C7` (Butter) | `#111713` (Deep Moss) | 화면 배경 |
| `surface` | `#FAF7E8` (Warm Ivory) | `#1A231D` (Pine Charcoal) | 기본 카드·시트 |
| `surfaceElevated` | `#E8EEDD` (Mint) | `#233227` (Muted Pine) | 긍정·선택·복구 면 |
| `surfaceAttention` | `#EFE5AB` (Soft Butter) | `#2E2718` (Warm Amber Dark) | 주의·권한 안내 |
| `accent` | `#3D5B3F` (Pine) | `#9BC29E` (Soft Sage) | Primary CTA·활성 표시 |
| `onAccent` | `#FAF7E8` | `#101A12` | accent 위 텍스트 |
| `focusSanctuary` | `#2F4A32` (Deep Pine) | `#1F3322` (Sanctuary Pine) | 집중 중 히어로 카드 |
| `ink` | `#1F2A22` | `#F2EFE4` | 주 텍스트 (12:1+) |
| `inkSecondary` | `#525B54` | `#A3AFA5` | 보조 텍스트 (5.6:1+) |
| `warning` | `#735324` | `#E2B56D` | 경고·주의 (5.7:1+ WCAG AA) |

### 3. 마스코트·화면 위계·AI 슬롭 가드레일
- **Nook Cat**: 크림색 털·짙은 녹색 눈·니트 조끼 고양이(표정 8종·전신 4종). iOS `RoomSpirit`와 Android `NookCatView` 모두 상태별 표정과 전신을 공유한다.
- **단일 행동 Focus Stage**: 대기 상태 Focus 탭은 하나의 통합 Focus Stage 카드와 단일 Primary CTA로 정리한다. 잠금 강도 3종 상세 설명은 선택 필 탭 시 열리는 하프 시트/바텀 시트로 분리하고, `Send feedback`은 Account/Settings로 이동한다. 새 규칙 생성 시 GPS 장소는 기본 OFF다.
- **Day 15+ 영구 무료 & 페이월**: 14일 무카드 체험 후 Day 15+ 영구 무료 바닥선(자유 해제 규칙 1개·25분 타이머·무료 복구)을 유지하며, Pro 페이월은 v3.0.1 실제 가치(Deep Lock·45초 대기·10슬롯·뽀모도로·150m 장소·iOS/Android 통합)를 보여 준다.
- **AI 슬롭 금지**: `OFFZONE` / `OFFZONE PRO` 대문자 아이브로우(`pro_eyebrow`) 금지, CTA 무한 광택(`ProShimmer`/`proShimmer`) 금지, 버튼은 상태 형용사(`Paused`) 대신 행동 동사(`Pause`)만 쓴다.

## v2 리디자인·유료 전환·10개 언어·스토어 ASO — 2026-11-23 (D-57, 과거 기록)

v2는 첫 설정을 마친 사용자가 무료 차단으로 우회하지 않고 바로 구독 페이월로 들어가도록 구조를 바꾸고, 화면 단계와 다국어·스토어 메타데이터를 함께 손봤다.

- Figma: 기존 `리디자인` 페이지를 그대로 둔 채 `7drCIIM7NPfjPlEkiHkWpH`에 `리디자인 v2` 페이지를 새로 만들었다. `Outfit`·`Noto Sans KR`과 기존 색상 변수(`VariableID:14:6..14:41`), Nook·타일 자산을 써서 iOS(`390×844`)와 Android(`360×800`) 7쌍의 화면을 나란히 배치하고 `output/figma-v2/`로 내보냈다.
- 유료 전환 및 안전 장치: 무료 규칙 차단을 없앴다. 첫 규칙(앱·시간·선택 장소)을 저장하면 곧바로 페이월이 열리고 `Continue with free` 선택지는 제공하지 않는다. 규칙 활성화·집중 시작·빠른 집중 시작은 `ProAccessGate`(Android `hasProAccess`, iOS `hasProAccessEffective`)로 제한하며, 구독 완료(`Step.DONE`) 시 저장된 규칙을 자동으로 켠다. `AccountIdentity.entitlementActive`의 `Store.PLAY_STORE` 샌드박스 허용과 구매 시 로그인(D-50) 흐름은 유지한다. 집중 중인 세션에서 `Restore access`는 구독 상태와 무관하게 항상 무료로 보이고 동작하며, 대기·잠금·온보딩 상태에서는 숨긴다.
- 흐름 단순화 및 UI 개선: Goal/Rhythm·`ReadyScreen` 중복 단계를 합쳐 온보딩과 편집기를 2단계로 줄였다. 빠른 집중에서 `1`분 선택지를 빼고 `15/25/50`분만 남겼다. `PlacePickerScreen`과 `assets/map/index.html`의 150m 반경 원 표시, `AppPicker`의 앱 아이콘·선택 수 즉시 갱신, 저널·편집기의 날짜·요일·지표 현지화, `Your space` 상단과 WarmIvory 설정 카드 통일, `OffzoneTheme` 줄바꿈·Warning 색, 접근성 서비스 시스템 인셋 처리를 반영했다.
- 10개 언어 앱·스토어 현지화: 영어를 기본으로 두고 `ko, ja, zh-Hans/rCN, zh-Hant/rTW, es, fr, de, pt-BR/rBR, it` 10개 언어를 iOS `.lproj`(공유 키 `425`개+`InfoPlist`)와 Android `locales_config.xml`(번역 문자열 `309`개+복수형 `2`개)에 넣었다. 미사용 키(Android `13`개, iOS `443`개)를 정리하고 브랜드 표기를 `Offzone`으로 통일했으며 한국어는 해요체와 `Ready`=`준비됨` 기준으로 맞췄다. `store/aso/` 아래에 Apple App Store(10개 로캘)와 Google Play(10개 로캘, `AccessibilityService API` 고지 포함) ASO 문안을 작성했다.
- 검증 범위와 미확인 항목: `xcodebuild` 시뮬레이터 테스트 `44`건 통과(`StoreKitLocalTests` 1건 스킵)와 10개 `.lproj` 번들 포함을 확인했다. Android는 단위 테스트 `11`건·lint `0` 오류·에뮬레이터 계측 테스트 `18`건 중 `17`건 통과(`AccountStoreAuthIntegrationTest` 1건 스킵)·릴리스 AAB `bundletool validate`를 통과했고, 두 플랫폼의 `en/ko/ja/de` 캡처와 크래시 `0`건을 확인했다. 실기기, 실제 스토어 결제·영수증 검증, 원격 `main` 푸시, 스토어 제출은 수행하지 않았다.

## v2 페이월 문구·레이아웃·Figma·스토어 아트워크 정렬 — 2026-11-23 (D-58)

사용자 여정 점검에서 드러난 네 가지 불일치를 코드, Figma `리디자인 v2`, 스토어 홍보 이미지, 메타데이터 전반에 걸쳐 정리했다.

- iOS 플랜 화면 여백 조정: `RoomDNS/App/ProPaywallView.swift`의 `ProPlansPage`에서 `ProPage(spacing: 12)`와 마스코트 높이(`68pt`)를 줄여 기기 로컬 저장·백업 제외 안내와 자동 갱신 안내가 첫 화면 하단 위로 모두 들어오게 고쳤다.
- 10개 로캘 페이월 문구 정렬: `RoomDNS/Info.plist`의 `RoomProBenefits`를 시맨틱 키(`pro_benefit_plan`, `pro_benefit_journal`, `pro_benefit_review`)로 바꾸고 미사용 영어 리터럴 키 3개를 제거해 공유 iOS 키를 `422`개(`+InfoPlist`)로 줄였다. iOS `*.lproj/Localizable.strings` 10종과 Android `values*/pro_paywall.xml` 10종 모두에서 `pro_plans_sub`와 혜택 3줄을 실제 v2 기능(일정·선택형 150m 장소 집중 규칙, 15·25·50분 바로 집중, 기기 저장 주간 계획·일간 회고)과 일치시켰다.
- Figma `04` 퍼널 및 계정 표기 정정: Figma `7drCIIM7NPfjPlEkiHkWpH`(`리디자인 v2`의 `04 · Hard Paywall Funnel`)를 D-50 순서(월간 14일 체험 카드 우선, 연간 `Best value · 49% off`, `1 day before end`, `Due today: $0.00`)로 맞추고 `output/figma-v2/04-paywall-funnel.png`를 갱신했다. `AccountStore.swift`·`AccountViews.swift`에 이미 구현된 Apple·Google·이메일 로그인 상태에 맞춰 `APP_METADATA.json`의 `account_provider` 오기도 정정했다.
- v2 스토어 홍보 이미지 제작: `output/store-art-v2/`에 App Store 3쌍(6장, `1320×2868`)·Google Play 3쌍(6장, `1080×1920`)·`contact-v2.png`를 새로 생성해 v1 7단계 캡처와 유휴 `Restore access` 이미지를 대체했다.
- 검증 범위: 수정 후 `check_localization.py`·`check_aso.py`·`check_product_alignment.py --self-test` 통과, iOS 시뮬레이터 `xcodebuild test` `44`건 실행(`StoreKitLocalTests` 1건 스킵)·`0` 실패, Android `:app:testDebugUnitTest` `11/11`·`:app:lintDebug` `0` 오류(`48` 경고)·`assembleRelease`/`bundleRelease`/`bundletool validate` 및 `StoreScreenshotTest`·`ProPaywallGateUiTest` `2/2` 통과(`Offzone_Dev`, 크래시 `0`건)를 확인했다. 18건 전체 계측 실행(`17/18`)은 `pro_paywall.xml` 4개 문구 수정 전에 수행했고, 실기기·실결제·원격 푸시·스토어 업로드는 미실행이다.

## v2.0 릴리스 버전 반영·최종 검증·main 병합 — 2026-11-23 (D-59)

v2 출시 버전을 올리고 양 플랫폼 릴리스 산출물과 전체 회귀 검증을 마친 뒤 `main`에 병합·푸시했다.

- 버전 반영: `RoomDNS.xcodeproj/project.pbxproj`를 `2.0 (7)`(메인 앱·3개 확장 대상 전체 10쌍)로, `android/app/build.gradle.kts`를 `versionCode = 9`, `versionName = "2.0.0"`으로 올렸다.
- iOS 검증: `iPhone 17 Pro (OS 26.5)` 시뮬레이터에서 `xcodebuild test` `44`건 실행(`StoreKitLocalTests.testLocalPurchaseLifecycle` 1건 스킵, `0` 실패)을 확인했다. Apple Developer Program License Agreement(PLA) 동의 뒤 로컬 `Apple Distribution: jeahyun kim (GS2FF7X539)` 인증서와 App Store Connect 프로파일 4종(`Offzone App Store`·`Offzone Monitor App Store`·`Offzone ShieldAction App Store`·`Offzone ShieldConfig App Store`)을 발급·설치해 정식 서명 `output/ios-release-2.0-b7/Offzone-2.0-b7.xcarchive`(`109 MB`) 및 `output/ios-release-2.0-b7/export/RoomDNS.ipa`(`39 MB`)를 생성했다. 추출 검증에서 `codesign --verify --deep --strict`, 메인 앱·3개 확장(`RoomDNSMonitor`·`RoomDNSShieldAction`·`RoomDNSShieldConfiguration`)의 `2.0 (7)`·`RoomProOfferReady = true`·10개 `.lproj` 포함 및 필수 권한(`com.apple.developer.family-controls`, `group.com.exchip.roomdns`, `com.apple.developer.applesignin`) 탑재를 모두 확인했다.
- Android 검증: `:app:testDebugUnitTest` `11/11` 통과, `:app:lintDebug` `0` 오류(`48` 경고), 분리 ADB 포트(`5039`) `Offzone_Dev` 에뮬레이터 전체 계측 `18`건 중 `17`건 통과(`AccountStoreAuthIntegrationTest.signupVerifyGoalResetSignoutSigninDelete` 1건 스킵, `0` 실패)를 확인했다. `output/android-release-vc9/`에 스테이징한 서명·난독화 릴리스 산출물(`offzone-2.0.0-vc9-release.aab` `36.14 MB`, `offzone-2.0.0-vc9-release.apk` `31.87 MB`, `mapping-vc9.txt` `65.94 MB`)은 `bundletool validate`, 매니페스트(`versionCode="9"`, `versionName="2.0.0"`, `package="com.exchip.roomdns"`), AAB 내장 `proguard.map`, `jarsigner`/`apksigner` 서명 검증과 에뮬레이터 냉기동 스모크 테스트(`RELEASE_PID=8621`, 치명적 크래시 `0`건)를 통과했다.
- 미실행 항목 및 병합: `origin/main`을 `update-offzone-design`으로 병합하고 원격 `update-offzone-design`과 `main`에 푸시했다(기존 체크아웃 `/Users/exchip/Desktop/exchip/App/offzone`는 미변경). TestFlight·App Store Connect 업로드, Google Play Console 업로드, 실기기 QA, 실제 스토어 결제는 미실행이다.

## Pro 결제 유도 퍼널·모션 — 2026-10-02 (D-49, D-50)

사용자가 참고 영상 2개를 주며 첫 설정이 끝날 때 영상처럼 결제를 유도하는 페이월을 모션그래픽과 함께 보여 달라고 지시했고 Figma Motion 사용도 허용했다. 영상 하나는 무료 체험을 4단계로 풀어 가는 퍼널(초대 → 알림 → 체험 진행 → 플랜 선택 → 스토어 결제 시트)이고, 다른 하나는 마스코트가 움직이는 한 장짜리 체험 화면(진행 타임라인 채움, 플랜 선택 반응, 버튼 문구 전환)이다. 이 절이 D-45·D-46의 "닫을 수 있는 Pro 화면 한 장"보다 우선한다. 영상의 카피·색·그림은 가져오지 않고 순서와 모션 종류만 따른다. 색·모양은 위 D-47을 쓴다.

- 시작: 첫 규칙의 `Activate my rule`이 성공한 직후(D-45, Android 접근성 설정을 다녀온 경우 포함 D-48). `Go to home`과 활성화 실패에는 띄우지 않는다. 모든 단계에 닫기(X)와 `Continue with free` 경로를 두고 무료 `Restore access`는 어느 단계에서도 막지 않는다.
- 체험 있음(기본 플랜에 스토어가 내려 주는 무료 체험이 있을 때) 4단계: 1 초대, 2 알림, 3 체험 진행 설명, 4 플랜 선택. 체험 없음 2단계: 1 소개(목표별 기존 헤드라인, `See plans`), 4 플랜 선택.
- 판매 준비가 꺼져 있으면 기존 "Plans aren't available right now" 안내만 보여 준다(가격·체험·구매 버튼 없음). 켜져 있으면 로그인 여부와 관계없이 같은 퍼널을 보여 준다(D-50). 가격과 체험 기간은 스토어 값이라 로그아웃 상태에서도 읽는다(Android는 계정 없이 RevenueCat을 구성해 가격만 조회하고, 로그인하면 같은 구성에 `logIn`으로 계정을 붙인다). 로그인은 플랜 단계의 구매 버튼을 누를 때 요구한다. 로그아웃 상태에서 누르면 계정 화면으로 가고, 검증된 계정이 되면 같은 플랜 단계로 돌아와 고른 플랜과 알림 선택이 그대로 남는다. 돌아온 뒤 구매 버튼을 한 번 더 눌러야 스토어 시트가 뜬다(자동 결제 없음). 이메일 가입만 하고 인증하지 않은 계정은 인증을 마쳐야 구매할 수 있다. 플랜 단계의 카드 아래에 로그아웃 안내 한 줄을 둔다.
- 체험 상품(D-50): Google Play 월간 기본 요금제 `monthly`에 14일 무료 체험 혜택 `free-trial-14d`(신규 고객 대상)를 두고, 체험이 끝나면 같은 월간 구독으로 바로 이어진다. 연간에는 체험이 없다. 플랜 단계는 체험이 있는 월간을 첫 카드로 두고 기본 선택하며(체험이 없으면 연간이 기본), 연간은 둘째 카드에서 BEST VALUE·절약률·월 환산을 보여 준다. 연간을 고르면 버튼은 `Subscribe`, 부제는 가격·주기·언제든 해지로 바뀌고 `Due today` 줄은 숨는다. RevenueCat Offzone Android 앱의 서비스 계정 자격은 유효로 확인했고 `offzone_pro` 권한에 Android 월간·연간 상품(`com.exchip.roomdns.pro.monthly:monthly`, `...annual:annual`)이 연결돼 있다. iOS는 App Store Connect에 월간 14일 무료 소개 혜택을 만들어야 같은 흐름이 되고, 만들기 전에는 체험 없는 2단계가 보인다.
- 데이터: 가격·결제 주기·무료 체험 기간은 스토어 응답에서만 읽고 코드에 숫자를 넣지 않는다. 연간의 월 환산과 절약률은 두 플랜의 통화가 같을 때 스토어 금액으로 계산하고, 연간이 더 싸지 않으면 BEST VALUE를 숨긴다. 체험은 사용자가 자격이 있을 때만 말한다(iOS 자격 조회, Android 기본 옵션). 구매 확인 시트는 OS 것을 그대로 쓰고 따라 그리지 않는다.
- 알림: `Remind me`는 알림 권한을 요청하고, 체험 구매가 성공했을 때만 종료 24시간 전 로컬 알림 1개를 예약한다(체험이 24시간 이하면 예약하지 않음). 권한을 거절해도 퍼널은 계속된다.
- 결제 전 안내(D-23): 플랜 단계의 카드 아래에 "기록은 이 기기에만 저장되고 백업에서 제외된다"는 문구를 두고, Android는 "스토어가 자격·최종 가격·결제일을 확인한다"는 문구도 함께 둔다. 이 문구들은 카드와 함께 스크롤되고 약관·개인정보·복원 링크는 그 아래에 둔다. 알림 시각은 스토어가 확인한 체험 종료 시각의 24시간 전이고, 확인 전에는 광고된 체험 일수로 대신한다(미리보기).

문구(영어 원문 / 한국어, 기간 N은 스토어 값):

| 자리 | English | 한국어 |
|---|---|---|
| 1 제목 | Try Offzone Pro free for N days. | N일 동안 Offzone Pro를 무료로 써 보세요. |
| 1 보조 | No payment due now. | 지금 결제할 금액은 없어요. |
| 1 CTA | Start free trial | 무료 체험 시작 |
| 2 제목 | We'll remind you before your trial ends. | 체험이 끝나기 전에 알려 드릴게요. |
| 2 본문 | One notification the day before. Cancel anytime in Google Play. (iOS: in your App Store subscriptions) | 끝나기 하루 전에 알림을 한 번 보내요. Google Play에서 언제든 해지할 수 있어요. (iOS: App Store 구독에서) |
| 2 CTA / 보조 | Remind me / Skip | 알림 받기 / 건너뛰기 |
| 알림 문구 | Your free trial ends tomorrow. Manage or cancel in Google Play. | 무료 체험이 내일 끝나요. Google Play에서 관리하거나 해지할 수 있어요. |
| 3 제목 | How your free trial works. | 무료 체험은 이렇게 진행돼요. |
| 3 행 | Today: Pro opens right away. Your free rules stay free. / In N-1 days: We remind you. (알림을 껐으면 Still free.) / In N days: Your plan starts unless you cancel first. | 오늘: Pro가 바로 열려요. 무료 규칙은 계속 무료예요. / N-1일 뒤: 알림으로 알려 드려요. (끄면 계속 무료예요.) / N일 뒤: 그 전에 해지하지 않으면 플랜이 시작돼요. |
| 3 CTA | Continue | 계속 |
| 4 제목 | Choose your plan. | 플랜을 골라 주세요. |
| 4 플랜 | Yearly / Monthly, Best value, Save X% | 연간 / 월간, 가장 알뜰해요, X% 절약 |
| 4 결제 줄 | Due today: (zero price) · N days free, then (price) | 오늘 결제: (0원) · N일 무료 후 (가격) |
| 4 CTA | Start free trial (체험 없으면 Subscribe) | 무료 체험 시작 (없으면 구독하기) |
| 4 CTA 부제 | No charge today · then (price) | 오늘은 결제되지 않아요 · 이후 (가격) |
| 4 CTA 부제(체험 없음) | (price) / year · cancel anytime | 연 (가격) · 언제든 해지 |
| 4 로그아웃 안내 | You'll sign in next, so your plan stays with your account. | 다음 화면에서 로그인하면 구독이 내 계정에 연결돼요. |
| 4 고지 | Cancel anytime in Google Play. Renews automatically until cancelled. | Google Play에서 언제든 해지할 수 있어요. 해지하기 전까지 자동으로 갱신돼요. |

모션(Android Compose·iOS SwiftUI 공통 값, Figma "리디자인" 페이지 `18 Pro funnel`의 Motion 키프레임이 기준):

- 이징: 등장 `cubic-bezier(0.2, 0, 0, 1)`, 상태 변화 `cubic-bezier(0.4, 0, 0.2, 1)`, 튀는 반응은 스프링(감쇠 0.55~0.7).
- 단계 전환: 나가는 내용은 160ms에 투명해지며 16 이동, 들어오는 내용은 320ms에 24 거리에서 제자리로. 뒤로 가기는 방향을 뒤집는다.
- 1 초대: Nook이 500ms에 확대·투명도로 등장한 뒤 ±4 위아래로 3.2초 주기로 떠다닌다. 앱 타일 4개는 Nook 뒤에서 시작해 120ms부터 80ms 간격으로 700ms 동안 네 모서리로 밀려나며 자리를 비우고(Offzone의 약속), 이후 ±3 흔들림. 제목·보조·버튼은 300ms부터 70ms 간격으로 16 아래에서 떠오른다.
- 2 알림: 알림 카드가 위에서 -72 → 0으로 내려오는 스프링(200ms 지연). Nook-시계는 3.4초마다 0.7초 동안 좌우 3~4도 흔들리고 800ms에 배지 "1"이 0 → 1.15 → 1로 튄다.
- 3 체험 진행: 카드가 24 아래에서 떠오르고 행 3개가 200ms부터 90ms 간격으로 등장. 세로 진행선이 300ms부터 2.4초 동안 0 → 1로 차오르며 노드가 0·0.5·1에서 하나씩 켜지고(Pine 원, 켜질 때 1 → 1.15 → 1) 해당 행 글자가 흐림(투명도 0.55·Medium)에서 선명(1·SemiBold)으로 바뀐다. 한 번만 재생하고 끝 상태로 남는다.
- 4 플랜: Nook이 24 아래에서 올라오며 엿보고, 플랜 카드는 200ms부터 90ms 간격으로 24 아래에서 떠오른다. 선택이 바뀌면 220ms 동안 테두리 1 → 2·바탕 아이보리 → 민트·1 → 1.03 → 1 스프링, 체크가 0 → 1로 커지고 CTA 부제는 8 이동과 함께 180ms 교차 전환. 연간을 고르면 카드 위쪽에서 24개 입자(Pine·버터·민트·아이보리)가 700ms 동안 터진다. CTA는 입장 2초 뒤부터 5초마다 대각선 빛이 한 번 지나간다.
- 모션 줄이기: Android 애니메이션 배율 0, iOS Reduce Motion이면 반복·순차 지연·입자를 끄고 100ms 이하 페이드만 쓴다. 시스템 접근성 글자 크기에서 내용이 잘리지 않고 스크롤된다.
- 미리보기(디버그 전용, 릴리스 빌드에 없음): Android `adb shell am start -n com.exchip.offzone.debug/com.exchip.offzone.MainActivity --es offzone_preview_paywall trial|plain|signedout`, iOS 시작 인자 `-offzonePreviewPaywall`(체험 변형), 선택 인자 `-offzonePaywallVariant plain`. 샘플은 월 USD 4.99(14일 체험)와 연 USD 29.99(체험 없음)이고 화면에 "Preview" 표시가 붙는다. Android `signedout` 변형은 로그아웃 상태로 보고 구매 버튼이 계정 화면으로 간다.
- 구현·검증 상태(2026-10-02):
  - Android: `ProPaywallScreen.kt`(퍼널·모션·Reduce Motion·로그아웃 안내·로그인 뒤 복귀), `ProPlans.kt`(스토어 값 계산, 체험 있는 월간 우선), `TrialReminder.kt`(체험 종료 24시간 전 알림 1개, 재부팅 뒤 복구), `AccountStore.kt`(계정 없이 RevenueCat을 구성해 가격만 조회, 로그인하면 `logIn`), 디버그 전용 `ProPreview.kt`(릴리스에는 빈 대체본). 에뮬레이터(Pixel 7 프로필, API 36)에서 미리보기로 체험 4단계와 완료, 체험 없는 2단계, 한국어, 글자 1.6배, 애니메이션 끔, 알림 예약과 수신(D-49)을 확인했고, D-50 변경은 로그아웃 미리보기에서 월간 14일 카드가 첫째로 선택돼 있고 연간(체험 없음)을 고르면 버튼이 `Subscribe`로 바뀌는 것, 구매 버튼이 계정 화면을 열고 뒤로 가면 같은 플랜 단계와 고른 플랜이 남는 것, 한국어 화면을 확인했다. 판매 플래그가 켜진 실제 경로는 Play 결제가 없는 에뮬레이터에서 가격을 읽지 못해 "Plans are not available right now" 안내로 내려가고 비정상 종료가 없는 것까지 확인했다. 단위 테스트 6개(ProPlansTest 3개 포함), 디버그 빌드, 릴리스 번들이 통과했고 릴리스 번들에는 미리보기 문자열이 없다.
  - Play: versionCode 4(`0.1.0 (4) - Sign-in at purchase`)를 비공개 테스트 Alpha에 올리고 2026-10-02 검토를 위해 제출했다. 검토 결과는 아직 모른다. Play 경고 2개(가독화 매핑 파일 없음, 네이티브 디버그 기호 없음)는 오류가 아닌 권고다.
  - iOS(Codex 구현): `ProPaywallView.swift`·`ProPaywallMotion.swift`·`ProPlans.swift`와 `AccountStore.swift`. 로그아웃 상태에서도 가격·체험을 보여 주고 구매·복원 버튼에서 로그인 시트를 연다(닫으면 같은 단계와 선택 유지, 자동 구매 없음). 시뮬레이터(iPhone 17 Pro, iOS 26.1)에서 테스트 34개가 통과했고(Codex와 별도로 다시 돌려 확인), 영어·한국어 화면 22장과 Reduce Motion 비교(변경 0픽셀)를 검수했다. 릴리스 바이너리에 미리보기 코드와 샘플 가격이 없음을 확인했다. 릴리스 컴파일은 `-Onone`으로 했으므로 최적화 빌드는 검증하지 않았다. iOS에는 Android의 로그아웃 안내 한 줄이 없다. 기록은 `output/pro-funnel-2026-10-02/ios-v2/VERIFICATION.md`(git 제외).
  - Figma: 리디자인 페이지 `18 Pro funnel`을 D-50에 맞췄다(월간 14일 첫째·선택, 연간 둘째, 로그아웃 안내, 연간 선택 때 `Subscribe`와 `Due today` 숨김 모션, 14일 타임라인).
  - 확인하지 못한 것: 실제 기기의 Play 가격 조회·구매·체험 자격·영수증과 RevenueCat 권한 부여, Play 서명 앱의 Google 로그인(Firebase에 Play 앱 서명 SHA-1 등록 필요), 알림이 24시간 뒤에 실제로 발송되는지, TalkBack·VoiceOver 실사용, 최적화된 iOS 릴리스 빌드, iOS 실제 익명 오퍼링 조회와 로그인 뒤 계정 병합. `TERMS_URL`은 Google Play 이용약관 임시 값이라 Offzone 약관 페이지로 바꿔야 한다. iOS는 App Store Connect 월간 14일 소개 혜택을 만든 뒤에 판매 플래그를 켠다.
  - 결정 현황: D-49 때 대기하던 3가지(로그인 전 가격 노출, 체험 상품, 판매 시점)는 D-50으로 닫혔다. 남은 일은 Offzone 약관 페이지, iOS 소개 혜택 생성, iOS 판매 시점이다.

## 색 사용 정리·전면 리디자인 — 2026-09-30 (D-47, Android·iOS 코드 반영)

사용자가 검정 사용이 많고 화면 일관성이 떨어져 보인다고 지적하며 전면 수정을 지시했다. 이 절이 아래 Android 우선 동기화 절의 "집중 중 차콜"과 홈 상태 카드 색 규칙보다 우선한다. Figma "리디자인" 페이지(파일 `7drCIIM7NPfjPlEkiHkWpH`)에 색 변수 36개·텍스트 스타일 11개·컴포넌트 10종으로 새 기준을 그렸고, 사용자가 Pine 방향을 승인하자 Android와 iOS 코드에 옮겼다.

- 검정은 글자에만 쓴다. 버튼·카드·진행 막대·선택 표시에는 쓰지 않는다. 글자색은 초록 기운을 더한 `#1F2A22`, 보조 글자는 `#5E6660`이다.
- 행동과 활성 상태는 니트 초록 Pine `#3D5B3F`로 통일한다. iOS `roomAccent`와 같은 값이고 버터 글자와의 대비는 계산상 약 6.6:1이다. 집중 중 카드는 차콜 `#191B19` 대신 Pine이고 카드 위 버튼은 버터 바탕에 잉크 글자다.
- 카드는 아이보리 `#FAF7E8`(기본), 민트 `#E8EEDD`(긍정·선택·복구), 소프트 버터 `#EFE5AB`(주의·설정 필요)만 쓴다. 배경은 버터 `#F7F0C7` 그대로다.
- 모양은 알약형 버튼 높이 56, 카드·대화상자·시트 반경 24, 행·칩 반경 16이다. 테두리는 컨트롤 Pine 28%, 카드 Pine 14%. 대화상자·스위치·체크박스·차단 화면도 같은 팔레트로 그리고 Material 기본 보라·회색을 남기지 않는다. OS가 그리는 화면(시스템 시간 선택기 등)은 강조색만 Pine으로 맞춘다.
- 글자 크기는 대표 화면 제목 32, 단계 화면 제목과 홈 상태 카드 제목 28이다.
- Android 코드: `OffzoneTheme.kt`에 팔레트(`Pine`·`Ink`·`InkMuted`·`PineLine`·`PineHairline`)와 Material 색 스킴(`OffzoneColors`)·모양(`OffzoneShapes`)을 두고, 공통 `PrimaryButton`·`SecondaryButton`·`OffzoneChip`·`StepProgress`를 각 화면이 쓴다. 차단 화면 오버레이(`FocusAccessibilityService`), `styles.xml`의 `colorAccent`·`backgroundDimAmount`, 앱 선택기 전체 화면 대화상자(위아래 어두운 띠 제거)도 같은 기준이다.
- iOS 코드: `ContentView.swift`의 `roomAction`이 `roomInk` 대신 `roomAccent`(Pine)를 가리키고, 옛 채움(`roomPaper`·`roomBlue`·`roomBlush` 등)은 `roomCard`(아이보리)·`roomOutline`·`roomLine`으로 합쳤다. `AccountViews.swift`·`ProJournalView.swift`의 버튼과 칩, `AccentColor` 자산, Screen Time 차단 화면 확장(`ShieldConfigurationExtension.swift`)도 Pine 기준이다. Apple 로그인 버튼은 검정 대신 흰 바탕 윤곽선 스타일이다.
- Figma와 다른 점: 입력창·체크박스·라디오 테두리는 비텍스트 대비 3:1을 지키려고 Pine 28% 대신 Muted `#5E6660`을 쓴다. Android 차단 화면은 "Back to home screen"이 주 버튼이고 "Restore access"가 보조 버튼이며 Figma 프레임도 이에 맞췄다. iOS 시트 반경은 24로 통일했고 Figma 프레임의 32도 24로 고쳤다. iOS 화면 안 표제 크기와 행 앞 아이콘은 기존 앱 구성을 유지해 Figma와 조금 다르다.
- 검증(Android): 디버그·릴리스 컴파일과 단위 테스트 3개가 통과했다. 이 테스트는 UI를 다루지 않는다. 에뮬레이터(Pixel 7 프로필, API 36, 360×800dp)에서 온보딩 3단계, 규칙 편집 4단계, 준비, Pro, 홈 5개 상태, 빠른 집중, 앱 선택, 계정, 저널, 삭제·권한 대화상자, 차단 화면을 캡처해 Figma 프레임과 나란히 비교했다. 영어·한국어와 글자 크기 1.6배에서 홈 화면이 깨지지 않았다. 캡처는 `output/android-pine-2026-09-30/`(git 제외)에 있다.
- 검증(iOS): 시뮬레이터 빌드가 성공했고 단위 테스트 26개 실행·1개 건너뜀·실패 0이다. 하위 에이전트와 같은 명령을 다시 돌려 확인했다. iPhone 17 Pro(iOS 26.1) 시뮬레이터에서 온보딩 전 단계, 홈, 시트, 접근성 글자 크기 화면을 캡처해 Figma와 비교했다. 캡처는 `output/ios-pine-2026-09-30/`에 있고 집중 중·복구 카드는 강제로 그린 화면이라 파일명에 FORCED를 붙였다.
- 확인하지 못한 것: 실기기, 서명한 릴리스 빌드, TalkBack·VoiceOver 낭독, 태블릿·가로 화면, iOS 실제 집중 세션과 Screen Time 차단 화면(컴파일만 확인), 결제 플랜 행, 로그인 상태 화면, 스토어 스크린샷·앱 아이콘 갱신. iOS 캡처는 임시 디버그 훅으로 화면을 띄웠고 훅은 제거했다. 훅 없는 최종 바이너리는 첫 실행 화면과 저장된 규칙이 있는 홈 두 장만 확인했다.
- 알려진 위험: 경고색 `#896839`는 버터 배경에서 대비가 약 4.4:1이라 작은 글자 기준 4.5:1에 조금 못 미친다. 앱 시작 화면(런치 스크린) 배경은 빌드 설정에 있어 이번에 바꾸지 않았다.
- 마스코트: Pine 카드(`17-home-in-focus.png`)와 민트 카드(`13-ready.png`) 위에서 확대해 알파 가장자리 잔상과 행동 가림이 없음을 확인했다. 니트 조끼가 Pine과 비슷한 초록이라 집중 중 카드에서 몸통 대비가 낮지만 윤곽선으로 구분된다.
- Figma에는 SUIT가 없어 Outfit으로 그렸고 앱 서체는 SUIT 그대로다. 로컬에 SUIT를 설치했고, Figma 데스크톱을 다시 켠 뒤 `~/Documents/offzone-figma-suit-plugin`을 한 번 실행하면 텍스트 스타일이 SUIT로 바뀐다.

## Android 우선 동기화 — 2026-09-25 (D-46)

Android가 새 작업의 디자인 기준 플랫폼이다. Nook을 온보딩·규칙 단계·준비·Pro·계정·홈에 배치하고 iOS와 같은 버터 #F7F0C7, 따뜻한 아이보리 #FAF7E8, 집중 중 차콜 #191B19을 사용한다. 실제 집중 중에만 어두운 카드를 쓰고 실행할 수 없는 Start focus는 숨긴다. Android는 실제 목표·시간·앱·장소·일정·검토 6단계를 표시하고 시스템 접근성 권한은 별도 안내한다. 운영체제 고유의 앱 선택기·지도·권한 화면은 각 플랫폼의 네이티브 흐름을 따른다.

계정의 Nook 카드에는 홈의 설정 필요 카드와 같은 #EFE5AB을 써서 거의 흰색으로 보이던 배경을 맞춘다.

## 홈 상태 카드 색상 — 2026-09-25

iOS 홈의 예약·일시중지 상태는 버터색 배경에 맞는 따뜻한 아이보리 카드를 사용한다. 차콜 카드는 실제 집중 중에만 사용하며, 안전 복구 상태의 민트는 유지한다. 일정 시작 전에는 실행할 수 없는 `Start focus` 버튼을 표시하지 않고 시작 시각·위치 안내를 보여준다.

## 첫 설정 시간·Pro 진입 — 2026-09-25 (D-45)

시간 카드의 기본 아침/오후/저녁 외에 **Another time**을 두고 네이티브 시간 선택기를 펼친다. **Not sure yet**은 선택 목표의 추천 1시간을 명시해 선택 부담을 줄인다. 선택 카드와 시간 텍스트는 영어 원문·한국어 보조 현지화를 따른다. 첫 규칙 저장 뒤 준비 화면에서 `Activate my rule` 성공 시 Nook Cat이 있는 기존 `RoomPaywallView`를 바로 표시하고, `Continue with free`/닫기와 무료 `Restore access`를 유지한다. 판매 준비가 꺼져 있으면 실제 가격·7일 체험 주장이나 구매 버튼 없이 무료 사용 안내를 보여준다. 첨부 영상은 시각 참고다. iOS 시뮬레이터에서 영어·한국어 시간 선택과 Pro 화면 렌더링을 확인했으며 전체 활성화 흐름·실기기·Android 동등 흐름은 별도 확인한다.

## Nook Cat 네이티브 배치 — 2026-09-25 (현재 로컬 구현)

사용자가 [보드 F](.growth-design/mascots/2026-09-25-cute-10x10/index.html#candidate-F)를 선택했다. 원본의 버터색 장면 배경을 앱에 넣지 않고 새 RGBA 표정8·전신4를 [Nook 앱 팩](.growth-design/mascots/2026-09-25-nook-native/MASCOTS.md)으로 제작했다. iOS의 13개 `RoomSpiritState`는 작은 슬롯에서 얼굴 표정, 넓은 슬롯에서 니트 조끼가 보이는 전신을 선택한다. Android 온보딩은 첫 화면 전신과 다음 두 단계의 표정을, 홈은 준비/집중 전신을 사용한다. SUIT, 버터/차콜 화면, 공식 `off` 아이콘과 무료 복구·명시적 집중 시작을 유지한다. 알파 채널이 있다고 윤곽이 완전히 깨끗하다는 뜻은 아니므로 실제 합성 화면과 실기기·접근성 검수를 별도로 기록한다. 아래 Rue·Kiwi 절은 당시 기록이다.

## Rue v6 네이티브 적용 + 의상 컨셉 — 2026-09-24 (과거 구현)

사용자가 무릎 위 A라인 치마의 **성인 Rue v6**를 앱 마스코트로 고정하고 Kiwi 전체 교체를 승인. [새 표정8/전신4](.growth-design/mascots/2026-09-24-rue-statebook/index.html)를 `OffzoneRue-*` iOS catalog 및 Android `rue_*` 정적 PNG로 다운샘플하여 상태 매핑하고 기존 Kiwi 그림·영상 번들은 제거. [가공 소스/해시/제약](.growth-design/mascots/2026-09-24-rue-native/manifest.json) · [새 전신 옷 3종 비교](.growth-design/mascots/2026-09-24-rue-wardrobe/index.html). SUIT·버터/차콜 팔레트와 공식 `off` 아이콘, 무료 복구/명시적 집중 시작 유지. 새 의상은 아직 **전신 그림 시안일 뿐 앱 장착·획득·판매 기능이 아님**. 낮은 알파 배경 워시를 감쇠했으나 clean alpha 인증과 사용권/실기기 검증이 없어 출시는 별도 게이트. 아래 Kiwi 절은 **2026-09-21 당시 구현의 역사 기록**; 현재 앱 상태로 읽지 않는다.

## Rue v6 선택 방향 및 새 상태 레퍼런스 — 2026-09-24 (과거 설계 단계)

[표정8·전신4 신규 생성 레퍼런스](.growth-design/mascots/2026-09-24-rue-statebook/index.html) 및 [당시 적용 설계](.growth-design/mascots/2026-09-24-rue-statebook/IMPLEMENTATION_PLAN.md)는 D-43보다 앞선 방향 연구. 제품용 clean alpha/원본성·축소·접근성 게이트는 여전히 유효하다.

## 키위새로 변경 — 2026-09-21 과거 구현

사용자가 고양이 방향을 취소하고 첨부한 키위새로 재디자인 지시. 둥근 갈색 몸통 #CF944C, 긴 노란 부리/발 #E4B431, 차콜 선 #30322F을 살린 네이티브 SVG 8종을 적용했다. 당시 자산 `OffzoneKiwi-*.imageset`, 상태 enum `OffzoneKiwiExpression`. 고양이 원본은 `design/character/cat-archive/`에 보존하고 앱 리소스에서 제거했다. SUIT와 버터색/차콜 화면은 유지. 한영 접근성 인사도 키위새로 변경. 첫 화면/로딩/집중/확인·완료/복구/오류/대기 경로와 Reduce Motion 그대로.

비교 이미지 `output/kiwi-suit-2026-09-21/kiwi-states.svg.png`. 이전 고양이·깨비 기록보다 이 결정이 우선한다. 출시/스토어 업로드 없음.

## SUIT + 버터색 고양이 — 2026-09-21 과거 결정

사용자가 SUIT를 선택하고 버터색 배경·손그림 고양이 레퍼런스를 추가했다. 깨비/새싹 마스코트를 Offzone용 얇은 잉크 선 고양이 8종으로 교체했다. 이전 벡터는 `design/character/leaf-archive/`, 당시 자산은 `RoomDNS/Assets.xcassets/OffzoneCat-*.imageset`에 있다. 인사·로딩·확인/완료·복구·주의·오류·집중·대기 상태 매핑과 Reduce Motion을 유지한다.

앱 소유 SwiftUI 화면의 텍스트는 SUIT Regular/Medium/SemiBold/Bold 정적 TTF(총4개), 동적 글자 크기 지원. 본문/버튼16–17pt·보조 최소14pt 기준. 폰트/OFL은 `RoomDNS/Fonts/`, Info.plist UIAppFonts 및 앱 리소스 등록. 시스템 권한 대화상자·지도 라벨·Apple 로그인 버튼·확장 화면은 플랫폼 서체를 유지한다.

색은 버터색 #F7F0C7, 크림/흰 카드, 차콜 #191B19. 홈 상태 카드는 실제 상태를 유지하며 좌측 정보·작은 고양이·명시적 Start focus를 배치. 경고/복구는 구별되는 밝은 면 유지. 장소 MapKit 검색/핀/지도 중심/현재 위치 컨트롤 정돈. 기존 규칙 행은 편집·일시정지·삭제·미적용 변경 기능 때문에 유지했다. 정적 비교안의 예시 데이터나 상태를 런타임에 넣지 않았다.

검증: `_workspace/cat-suit-tests.log` 25실행/24통과/StoreKit1skip/0실패. 실제 SUIT4종 로딩·기본크기14pt이상·고양이8종 로딩/매핑 포함. 자산·한영 리소스·plist 검사 통과. 실기기 최대 글자 크기·VoiceOver·Screen Time 확인 및 스토어 업로드는 별도 미완료.

## Offzone 리디자인 — 2026-09-21 사용자 정정

이전의 원본 그대로 복사 지시는 해석 오류였다. 최신 사용자 지시에 따라 둥근 실루엣과 8종의 표정 변형을 바탕으로 **Offzone 전용 파생 디자인**을 구현했다. 원본 HTML/SOURCE-README는 참고 자료로 보존한다.

- 흰 블롭을 종이색 `#FAF9F3`로, 검정 굵은 선을 딥그린 `#294F40`의 2.5–4pt 선으로 조정.
- 주황 뿔·송곳니 대신 세이지 `#8EAA8D` 새싹, 옅은 잎색 볼터치. 곡선 실루엣 정돈.
- 완료는 웃는 눈과 작은 체크, 준비는 온화한 응원, 오류는 눈물 없는 걱정, 집중은 Z 장식 없는 감은 눈. 하트·방망이·별 눈 제거.
- 첫 화면 캐릭터 영역 230→186pt, 파란 아치를 세이지 28pt 둥근 면으로 변경. 다른 앱 화면의 기존 팔레트·서체·off 로고 유지.
- 로딩 둥실 ±3pt/2800ms, 완료 점프 6pt로 절제. Reduce Motion/VoiceOver/비활성 중단 유지.

이 절이 아래 원본 그대로 적용 기록보다 우선한다. 검증 결과는 MEMORY 최신 항목 참조.

## 깨비 적용 — 2026-09-21 과거 결정

사용자 지시로 기존 Roomie 그림을 Jumggabe 깨비 원본 SVG 8종으로 교체했다. 첫 화면·로딩·완료를 포함한 상태 매핑과 모션은 [캐릭터 적용 기록](design/character/README.md)을 따른다. 아래 Roomie 그림·구 모션 설명보다 이 기록이 우선하며, 앱 팔레트·서체·공식 off 로고는 유지한다. Xcode 약관 미동의로 변경 후 빌드·실제 화면 확인은 대기 중이다.

현재 구현 체크포인트: [R1 실행 기록](R1_IMPLEMENTATION_STATUS.md). 영어 원문·상시 무료 복구·저장과 적용 분리가 반영됐다. 아래 기존 한국어 문안·10초 대기·통행권 예시는 현재 동작이나 확정 상품의 근거가 아니다.

## Official logo palette — 2026-09-08 최신 구현

사용자가 제공한 `off` 워드마크를 공식 로고와 AppIcon으로 확정했다. 최신 지시에 따라 앱과 Roomie는 기존 Roomie v2 색상을 유지하고 로고를 앱 팔레트에 맞춘다. 공식 로고는 종이색 `#FAF9F3` 배경과 딥그린 `#223E38` 워드마크이며, 원본 라임 파일은 `assets/brand/offzone-logo-source-lime.png`에 보존한다. 앱용 1024px 자산은 `RoomDNS/Assets.xcassets/AppIcon.appiconset/AppIcon-1024.png`다.

## Native Roomie v2 — 2026-09-07

사용자가 선택한 웹 개선안을 실제 SwiftUI 화면에 반영했다. 이 절과 [ContentView.swift](RoomDNS/App/ContentView.swift)가 아래 이전 Editorial revision의 잉크 격자·전체 카드·색상 규칙보다 우선한다. 웹 시안의 축약 흐름이나 예시 데이터를 네이티브 기능으로 옮긴 것은 아니다.

- 배경 `#FAF9F3`, 본문 `#223E38`, 보조 글자 `#596C61`, 구분선 `#DDDFD5`, 파란 면 `#E2EDF0`, 주요 버튼 `#294F40`, Roomie 문턱 `#2E61BA`를 사용한다. 흰 몸과 기존 벡터 실루엣은 유지한다.
- Home은 `Your space` 아래 실제 규칙 이름·상태 제목·중앙 Roomie·필요한 시간을 세로로 배치한다. 파란 상태 면은 18pt 모서리와 오른쪽 아래 76pt 곡선을 사용한다. 오류는 버터색, 접근 복구는 민트색으로 보조한다. 규칙 목록의 큰 외곽 카드를 제거하고 얇은 구분선과 작은 아이콘 면을 사용한다.
- Welcome은 아치형 파란 Roomie 영역, 설정 화면은 오른쪽 위 104×94pt 캐릭터와 카드 밖 제목, 복구 sheet는 중립 자세와 실제 재개 조건을 사용한다. 입력·지도·선택 같은 기능 구획은 필요한 면을 유지한다.
- **사용자 추가 지시: “폰트는 기본디자인꺼 써.”** 기존 시스템 서체 역할을 유지한다. 제목은 system serif bold, 본문·행동은 system rounded, 시간·브랜드는 system monospaced를 사용하고 일부 일반 메타데이터는 기본 system font를 따른다. 웹의 Georgia나 새 폰트 패키지를 가져오지 않는다. 의미 기반 글자 크기와 접근성 크기에서의 줄바꿈을 유지한다.
- `Restore access`는 모든 앱 소유 화면 상단에 남는다. Save/Activate/Apply changes/Resume, 삭제 확인, GPS·NFC·권한 오류 흐름은 유지한다. 홈 상태와 시간은 AppModel의 실제 저장·적용 상태를 읽으며 웹 시안의 성공 예시를 표시하지 않는다.

이 기록은 소스 반영 범위다. 시뮬레이터·실기기 검증 결과는 실행 기록에서 별도로 관리하며, 시각 선호나 재방문율 개선이 검증됐다는 뜻은 아니다.

## Status

- Direction: Editorial Threshold + Roomie
- Name: Editorial Threshold
- Register: product
- Platform: iPhone, SwiftUI
- Source of truth: PRODUCT.md; strategy decisions in ORCHESTRATOR.md
- Strategy revision: G1
- Last reviewed: 2026-09-08 (기존 Roomie v2 유지·공식 로고 색상 동기화)

## Strategy Alignment

영어를 고객 문안 원본으로 하고 글로벌 디지털 자기관리 고객을 설계한다. 업무·휴식·함께하는 시간·개인 목표를 동등하게 다루며 학생용 시각 언어로 한정하지 않는다. 새 고객 여정·화면·영어 문안은 [UX_STRATEGY_REPORT.ko.md](UX_STRATEGY_REPORT.ko.md)를 따른다. 공통 우선순위는 [ORCHESTRATOR.md](ORCHESTRATOR.md)에서 조율한다.

아래 한국어 와이어프레임·유료 통행권 화면은 기존 설계 참고이며 새 출시 문안·확정 과금안이 아니다. Pro와 통행권 선택은 `OFFER-01` 미확정 사항이다. 현재 메인 앱 dark 고정과 향후 시스템 테마 대응 제안도 구분한다. 앱 아이콘은 2026-09-08 확정된 공식 `off` 워드마크를 사용하며 Roomie는 앱 내부 안내·상태 역할로 유지한다.

## Copy restraint — 2026-09-07

사용자 지시에 따라 홈의 반복 안내·성공 문단을 제거한다. 짧은 상태와 필요한 시간만 표시하고, 규칙은 이름·시간·한 줄 상태·행동으로 구성한다. 실패 안내는 문제가 있을 때 표시한다. NFC 준비 방법은 접힌 상세 안내에 둔다.

## Editorial visual revision — 2026-09-07

사용자 레퍼런스에서 얇은 잉크 그리드, 밝은 종이 배경, 절제된 파스텔 셀, 강한 타이포 대비를 가져온다. 기존 Roomie의 형태·상태·모션과 실제 화면 흐름은 유지한다. 아래 과거 다크 고정·단일 서체 설명과 충돌하면 이 절과 현재 SwiftUI 구현이 우선한다.

- `roomCanvas #F2F2ED`, `roomPaper #FDFDF9`, `roomInk #111111`을 기본으로 쓴다.
- 보조 면은 `roomBlue #E5F1F6`, `roomMint #EAF3DC`, `roomBlush #F8E9EE`, `roomButter #F8F2DA` 네 색만 사용한다.
- 1pt 잉크 선과 10–16pt radius로 화면 구획을 만든다. 그림자와 겹친 카드 장식은 쓰지 않는다.
- 브랜드·화면 제목은 system default black, 상태·에디토리얼 제목은 system serif bold, Roomie 문맥·행동은 system rounded, 시간·단계·개수는 system monospaced를 쓴다. 모두 의미 기반 Dynamic Type 크기를 사용한다.
- 밝은 화면에서도 Roomie는 흰 몸, 잉크 윤곽·얼굴, 코발트 문턱을 유지한다.
- 달력·체크·통계·하단 탭은 현재 기능이 아니므로 레퍼런스에서 가져오지 않는다.

## Design Intent

Offzone은 통제 앱처럼 보이지 않는다. 사용자가 어떤 공간의 문턱을 넘는 순간, 산만했던 주의가 한 방향으로 정렬되는 경험을 만든다.

물리적 장면은 창가 책상, 저녁의 거실, 함께 시간을 보내는 공간이다. 얇은 선들이 흩어져 있다가 문턱을 지나며 가지런해진다. 밤에는 같은 화면이 차분한 휴식 공간처럼 낮아진다. 화면은 현재 규칙의 상태를 읽기 쉽게 전달한다.

첫 실행은 밝은 종이색 화면과 얇은 잉크 구획으로 고정한다. 통통한 방 정령 `룸이`가 낯선 권한 설정 전에 앱의 역할을 친근하게 소개하며, 이후에는 한 화면에 질문과 행동을 하나씩만 둔다. 문턱은 룸이 발 아래의 짧은 코발트 선으로 남아 제품 상태를 설명한다.

캐릭터의 형태, 레퍼런스, 상태 계약, 화면별 모션은 [MOTION.md](MOTION.md)를 따른다.

## Reference Method

Pinterest는 완성 화면의 정답이 아니라 패턴 탐색용 무드보드로 사용한다. 핀의 색, 배치, 카피를 그대로 가져오지 않는다. 각 자료에서 한 가지 원리만 추출하고, Offzone의 고유 문법으로 다시 만든다.

### Pinterest board notes

| Reference | Extract | Reject |
|---|---|---|
| [Mindful Dashboard](https://in.pinterest.com/pin/882494489487960589/) | 큰 상태 오브젝트와 넓은 여백 | 지나치게 낮은 대비, 비어 있는 원형 대시보드 |
| [Add Location UI](https://in.pinterest.com/pin/382665299609759094/) | 검색, 지도 확인, 단일 확인 행동의 순서 | 택시 앱처럼 보이는 경로 UI |
| [Maps in UI Design](https://www.pinterest.com/pin/498844096216481529/) | 지도와 하단 정보 영역의 역할 분리 | 오래된 dark map 스타일, 홈 화면의 상시 지도 |
| [Screen Time Blocker](https://in.pinterest.com/pin/437693657557955391/) | 규칙과 통계에 같은 기하 언어 사용 | 보라색 생산성 대시보드, 다중 차트, 캐릭터화된 도형 |
| [Zeng Onboarding](https://in.pinterest.com/pin/579205202111183880/) | 한 화면에 질문 하나와 명확한 다음 행동 | 유아적인 캐릭터, 장식 곡선, 과도한 단계감 |
| [Focus Timer](https://in.pinterest.com/pin/618541330111264275/) | 핵심 시간의 강한 시각 위계 | 흔한 원형 타이머, 산호색 물결 장식 |
| [Clearful Paywall](https://in.pinterest.com/pin/613615518019259299/) | 구매 이후의 시간 흐름을 먼저 설명 | 구독 카드 경쟁, 인기 배지, 월 환산액 강조 |
| [Geometric Arches](https://www.pinterest.com/pin/1142295892983303245/) | 반복 선과 아치로 통과감을 만드는 방식 | 원본 아치 형태와 구성을 그대로 재현 |

Pinterest 자료는 제품에 포함하거나 재배포하지 않는다. 최종 그래픽은 아래의 Roomie 문법으로 새로 그린다.

## Chosen Direction: Editorial Threshold + Roomie

### Why this direction

- 장소 기반 동작을 지도 핀보다 더 감성적으로 전달한다.
- 차단을 감옥이 아니라 사용자가 선택한 경계로 표현한다.
- 통통한 캐릭터가 낯선 권한 설정의 긴장을 낮추고 상태를 짧게 연기한다.
- 홈, shield, NFC, 통행권을 하나의 시각 문법으로 연결할 수 있다.
- SwiftUI Canvas와 Shape만으로 가볍고 선명하게 구현할 수 있다.
- 텍스트 없이도 상태 변화의 방향을 보조할 수 있다.

### Visual style frame

![Quiet Threshold style frame](assets/quiet-threshold-style-frame.png)

이 이미지는 방향 확인용으로 생성한 원본 스타일 프레임이다. 앱에 그대로 삽입하지 않는다. 실제 제품에서는 종이 질감과 입체 음영을 줄이고, 선과 면을 SwiftUI로 다시 그려 크기, 모션, 색 대비를 통제한다.

최신 캐릭터와 화면 배치 기준은 [Roomie keyframes](assets/motion/room-spirit-keyframes-v1.png), [screen storyboard](assets/motion/room-spirit-screen-storyboard-v1.png)다.

### Original image prompt

```text
Create a refined vertical abstract composition expressing a threshold between distraction and focus. Use a warm mineral off-white matte surface, one centered architectural opening made from nested rounded rectangular lines, sparse graphite traces that become evenly aligned as they cross the opening, and one restrained cobalt slit. Keep strong negative space and a quiet architectural mood. Do not use text, logos, phones, people, locks, shields, timer circles, neon, glass, or direct imitation of existing artwork.
```

## Roomie + Threshold Grammar

문이나 자물쇠를 직접 그리지 않는다. 네 가지 원소만 사용한다.

1. `Body`: 넓고 비대칭인 흰 덩어리
2. `Face`: 가까이 모인 눈 두 획과 입 한 획
3. `Gesture`: 안내할 때만 나타나는 작은 손
4. `Threshold`: 발 아래의 짧은 코발트 선

### Meaning

- 몸이 편안히 호흡한다: 장소 밖 또는 선택 가능
- 몸을 조금 세우고 본다: 규칙이 준비됨
- 몸이 넓고 낮게 가라앉는다: 집중 규칙 작동 중
- 코발트 문턱이 줄어든다: 15분 통행권 남은 시간
- 몸이 기울고 문턱이 warning 색으로 바뀐다: 권한 또는 위치 확인 필요

표정과 문턱 길이는 사용자의 앱 종류나 개인 정보를 나타내지 않는다.

## Color Strategy

`Restrained` 전략을 사용한다. 따뜻한 중성색과 잉크색이 화면 대부분을 차지하고, 코발트는 주요 행동과 실제 상태 변화에만 쓴다.

OKLCH를 디자인 원본으로 관리하고 Xcode Asset Catalog에는 검증된 sRGB의 Light, Dark, Increased Contrast 변형을 등록한다. 런타임 색 변환 패키지는 만들지 않는다.

### Core tokens

| Token | Light OKLCH | Light sRGB | Dark OKLCH | Dark sRGB | Role |
|---|---|---|---|---|---|
| `canvas` | `0.965 0.010 85` | `#F6F3EC` | `0.180 0.015 255` | `#0D1218` | 전체 배경 |
| `surface` | `0.985 0.006 85` | `#FCFAF6` | `0.220 0.018 255` | `#151B23` | 입력과 목록 표면 |
| `surfaceRaised` | `0.945 0.012 85` | `#F0ECE4` | `0.270 0.020 255` | `#202730` | 구분이 필요한 단일 패널 |
| `ink` | `0.245 0.025 255` | `#18212C` | `0.930 0.008 85` | `#EAE7E2` | 기본 텍스트 |
| `inkSecondary` | `0.460 0.025 255` | `#4F5966` | `0.740 0.015 255` | `#A5ABB4` | 보조 텍스트 |
| `inkTertiary` | `0.540 0.020 255` | `#676F7A` | `0.630 0.018 255` | `#828A94` | 비핵심 메타데이터 |
| `separator` | `0.860 0.015 85` | `#D5D0C6` | `0.340 0.020 255` | `#313942` | 구분선 |
| `accent` | `0.520 0.165 260` | `#2964C6` | `0.720 0.120 255` | `#6FA7EE` | 주요 행동과 선택 |
| `accentPressed` | `0.440 0.145 260` | `#1B4EA1` | `0.640 0.130 255` | `#528ED9` | 눌림 |
| `accentSoft` | `0.910 0.035 260` | `#D4E2F9` | `0.310 0.065 255` | `#183150` | 열린 틈과 선택 배경 |
| `warning` | `0.540 0.110 70` | `#976213` | `0.780 0.120 75` | `#E4AC59` | 권한 확인과 안전 해제 |
| `danger` | `0.550 0.170 30` | `#C13E2E` | `0.720 0.140 30` | `#EF806F` | 실제 오류와 삭제 |
| `success` | `0.520 0.110 155` | `#267B4C` | `0.700 0.100 155` | `#69B183` | 테스트와 구매 완료 |

### Color rules

- 코발트는 전체 화면의 10% 이하를 목표로 한다.
- `warning`은 권한 문제와 무료 안전 해제에만 사용한다.
- `danger`는 구매 유도에 사용하지 않는다.
- 상태는 색, 텍스트, 형태를 함께 바꾼다.
- 의미 있는 작은 텍스트는 배경과 4.5:1 이상 대비를 유지한다.
- 순백과 순흑을 사용하지 않는다.
- Light, Dark, Increased Contrast를 각각 검증한다.

## Typography

폰트 파일을 포함하지 않는다. SwiftUI의 의미 기반 시스템 크기와 네 시스템 디자인을 역할별로 사용한다. 라틴 문자는 SF 계열과 New York 계열, 한국어는 iOS 시스템 대체 글꼴이 자연스럽게 렌더링되게 한다.

| Token | SwiftUI design | Style / weight | Role |
|---|---|---|---|
| `brand` | `.default` | `.largeTitle` / Black | 화면 이름과 브랜드 |
| `editorial` | `.serif` | `.largeTitle`–`.headline` / Bold | 가치 제안, 상태, 규칙 이름 |
| `companion` | `.rounded` | `.body`–`.headline` / Regular–Bold | Roomie 문맥, 설명, 행동 |
| `metadata` | `.monospaced` | `.caption`–`.body` / Medium–Bold | 단계, 시각, 일정, 개수 |
| `body` | `.default` | `.body` / Regular | 긴 안내와 오류 |

### Type rules

- 시간과 가격 숫자에만 `.monospacedDigit()`를 추가한다.
- Thin, Light weight를 사용하지 않는다.
- 본문, 가격, 상태에 `minimumScaleFactor`를 사용하지 않는다.
- 의미 있는 텍스트에 한 줄 제한을 두지 않는다.
- 한 화면 안에서 각 역할을 무작위로 바꾸지 않는다.
- 별도 폰트 파일이나 폰트 패키지를 추가하지 않는다.
- 구매 가격은 최소 `.title2`, 결제 조건은 최소 `.footnote`다.

## Spacing and Shape

### Spacing

| Token | Value | Role |
|---|---:|---|
| `space1` | 4pt | 아이콘 내부 보정 |
| `space2` | 8pt | 밀접한 레이블 |
| `space3` | 12pt | 아이콘과 텍스트 |
| `space4` | 16pt | 기본 내부 여백 |
| `space5` | 20pt | iPhone 화면 좌우 여백 |
| `space6` | 24pt | 주요 블록 내부 |
| `space8` | 32pt | 섹션 사이 |
| `space12` | 48pt | 상태와 행동 영역 사이 |

- iPhone의 기본 좌우 여백은 20pt다.
- 주요 컨트롤은 safe area 안에 둔다.
- 배경과 Roomie hero만 edge-to-edge로 확장할 수 있다.
- 버튼 시각 높이는 최소 50pt, hit region은 최소 44 x 44pt다.
- 설정 행은 최소 56pt이며 Dynamic Type에 따라 늘어난다.
- 넓은 화면의 읽기 영역은 최대 560pt다.

### Radius

- `radiusControl`: 12pt
- `radiusPanel`: 20pt
- `radiusGraphic`: 28pt
- Capsule은 짧은 상태 배지와 진행 트랙에만 쓴다.
- 시스템 sheet와 navigation bar의 radius를 덮어쓰지 않는다.
- 중첩 카드와 모든 요소의 pill 처리를 금지한다.

## Information Architecture

MVP는 탭 바 없이 홈을 앱의 기둥으로 삼는다. 이름 붙인 규칙은 여러 개 저장할 수 있지만 한 번에 하나만 활성화한다. 현재 상태와 규칙 목록을 한 화면에서 함께 보여주고, 기록과 설정이 실제 출시 범위가 되기 전에는 별도 탭을 만들지 않는다.

```text
Onboarding
  → Welcome
  → Permission explanation
  → App and site selection
  → Place or NFC setup
  → Schedule
  → Review and save
  → Home

Home
  → Current status
  → Saved rule list
      → Activate rule
      → Rule detail and edit
      → New rule
  → Last 7 days
  → Settings
  → Reflection
      → Continue focus
      → 15-minute pass
          → Apple purchase sheet
          → Pass active
      → Free safety release
```

기록과 설정이 독립적인 반복 방문 목적지가 될 만큼 커질 때만 탭 구조를 다시 검토한다.

## Native Component Policy

우선 사용하는 요소:

- `NavigationStack`
- `List`와 `Form`
- `Picker`, `DatePicker`, `Toggle`
- `Button`
- `Map`
- `sheet`와 `confirmationDialog`, 맥락상 필요한 경우만 사용
- 시스템 toolbar와 navigation title

앱 전용 컴포넌트는 네 개만 만든다.

1. `RoomSpirit`: 캐릭터와 문턱 상태 그래픽 (`ThresholdField`는 전환 전 구현 이름)
2. `StatusSummary`: 상태, 장소, 종료 시각
3. `RuleSummary`: 활성 상태와 전환 행동을 포함한 저장 규칙 행
4. `PassOutcome`: 15분 동안 바뀌는 결과 요약

한 구현체뿐인 protocol, 커스텀 디자인 프레임워크, 독자적인 form control을 만들지 않는다.

## Core Screen Specifications

### 1. Welcome

User question: 이 앱이 무엇을 해주는가?

```text
┌─────────────────────────────┐
│                             │
│           Roomie            │
│          outside            │
│                             │
│ 장소가 집중을               │
│ 기억해요                     │
│                             │
│ 정한 장소와 시간에 고른       │
│ 앱과 사이트를 조용히 가려요   │
│                             │
│ [ 시작하기                 ] │
│        어떻게 작동하나요      │
└─────────────────────────────┘
```

- 주 행동: `시작하기`
- 보조 행동: 간단한 동작 설명
- 로그인은 계정 기능이 생기기 전까지 노출하지 않는다.
- 본 설정은 `Screen Time → 대상 → 장소 → 시간 → 확인`의 5단계다.
- 금지: 세 장짜리 기능 carousel, 권한 한꺼번에 요청, paywall

### 2. Place setup

User question: 어디에서 이 규칙을 사용할 것인가?

```text
┌─────────────────────────────┐
│ 장소 추가                    │
│ [ 주소나 장소 검색          ] │
│                             │
│                             │
│          Apple Map          │
│        반경 원과 핀 1개      │
│                             │
│ ─────────────────────────── │
│ 서재가 있는 집               │
│ 반경 150m                    │
│ [ 이 장소 사용             ] │
└─────────────────────────────┘
```

- 지도는 설정에서만 전체 면적을 사용한다.
- 핀과 반경을 동시에 보여준다.
- GPS가 방을 구분한다는 카피를 쓰지 않는다.
- NFC를 선택하면 별도의 `책상 태그로 시작` 흐름으로 전환한다.

### 3. Home, focused

User question: 지금 무엇이 작동하고 언제 끝나는가?

```text
┌─────────────────────────────┐
│ Offzone                 ⚙︎ │
│                             │
│           Roomie            │
│          focused            │
│                             │
│ 집중 중                      │
│ 서재                         │
│ 14:32에 다시 열림            │
│                             │
│ Instagram 외 3개 가림        │
│ 평일 09:00부터 14:32         │
│ ─────────────────────────── │
│ 오늘 지킨 시간        47분    │
│                             │
│ [ 규칙 확인                ] │
└─────────────────────────────┘
```

- 그래픽보다 상태 문장이 먼저 의미를 완성해야 한다.
- 현재 위치를 지도나 좌표로 표시하지 않는다.
- 기록은 한 줄만 보여주고 차트 대시보드로 확장하지 않는다.

### 4. Reflection, six seconds

User question: 정말 지금 열고 싶은가?

```text
┌─────────────────────────────┐
│                             │
│      가라앉은 Roomie  6      │
│                             │
│ 47분 동안 집중을 지켰어요     │
│ 잠시 멈추고 선택해 주세요     │
│                             │
│ [ 계속 집중하기            ] │
│                             │
│ 6초 후 통행권 선택이 열립니다 │
└─────────────────────────────┘
```

- `계속 집중하기`는 즉시 동작한다.
- 통행권 선택은 사전 동의한 사용자에게만 6초 뒤 활성화한다.
- countdown은 실제 6초 숙고를 표시하며 구매 마감처럼 보이게 하지 않는다.
- VoiceOver는 매초 알리지 않고 시작과 활성화 시점만 알린다.

### 5. Fifteen-minute pass

User question: 무엇을 얼마에, 언제까지 여는가?

```text
┌─────────────────────────────┐
│ ‹ 집중으로 돌아가기          │
│                             │
│    Roomie + 코발트 문턱      │
│                             │
│ 15분만 문을 열까요?          │
│                             │
│ Instagram 외 1개             │
│ 14:32에 자동으로 다시 가림    │
│                             │
│ 1회 결제, 자동 갱신 없음      │
│ 실제 StoreKit 가격           │
│                             │
│ [ {price}로 15분 열기       ] │
│ [ 계속 집중하기            ] │
│                             │
│ 위치 오류 또는 긴급 상황인가요?│
│ 무료 안전 해제               │
└─────────────────────────────┘
```

#### Hierarchy

1. 결과: 15분, 열리는 대상, 재차단 시각
2. 실제 가격과 일회성 조건
3. 구매 행동
4. 비구매 행동
5. 무료 안전 해제

#### Rules

- 기능 bullet 목록과 social proof를 넣지 않는다.
- 구독 카드, 할인 배지, 가짜 정가를 넣지 않는다.
- 가격은 StoreKit에서 불러온다.
- 상품 로딩 실패 시 구매 영역을 제거하고 다른 두 행동을 유지한다.
- Apple 구매 sheet가 표시되기 전 버튼을 loading 상태로 바꿔 중복 탭을 막는다.
- 구매 취소는 원래 화면으로 조용히 돌아온다.

### 6. Pass active

User question: 언제 다시 닫히는가?

```text
┌─────────────────────────────┐
│ Offzone                 ⚙︎ │
│                             │
│           Roomie            │
│      cobalt aperture        │
│                             │
│ 잠시 열림                    │
│ 08:42 남음                   │
│ 14:32에 다시 가림            │
│                             │
│ [ 지금 다시 집중하기       ] │
└─────────────────────────────┘
```

- 남은 시간은 실제 종료 시각에서 계산한다.
- 사용자가 원하면 남은 통행권을 포기하고 즉시 다시 차단할 수 있다.
- 활성 통행권 중 추가 구매 UI를 표시하지 않는다.

### 7. Free safety release

User question: 결제 없이 현재 규칙을 끝내야 하는가?

```text
┌─────────────────────────────┐
│ 무료 안전 해제               │
│                             │
│ 위치가 잘못 감지됐거나        │
│ 급히 접근해야 할 때 사용하세요 │
│                             │
│ 해제하면 현재 집중 규칙이 끝나요│
│ 기록 손실이나 비용은 없어요    │
│                             │
│ [ 10초 뒤 무료로 해제       ] │
│ [ 취소                     ] │
└─────────────────────────────┘
```

- 커스텀 제스처가 유일한 실행 방법이면 안 된다.
- 모든 입력 방식에서 같은 10초 숙고 뒤 표준 activation 경로를 제공한다.
- 네트워크, RevenueCat, 상품 로딩과 무관하게 동작한다.

## Home State Character

Roomie는 가용 폭에서 좌우 40pt를 뺀 값과 280pt 중 작은 폭을 사용한다. 일반 상태 높이는 200pt에서 240pt다. 그래픽은 VoiceOver에서 숨기고 같은 의미를 `StatusSummary`가 전달한다.

| State | Geometry | Supporting copy |
|---|---|---|
| `outside` | 원래 높이, 드문 호흡과 blink | `장소 밖`, `서재에 들어가면 준비돼요` |
| `armed` | 몸을 2% 세우고 다음 상태를 봄 | `준비됨`, `서재 안, 오전 9시에 시작` |
| `focused` | 몸이 넓고 낮게 가라앉고 정지 | `집중 중`, `14:32에 다시 열림` |
| `passActive` | 중립 표정, 코발트 선이 시간에 따라 감소 | `잠시 열림`, `8분 42초 남음` |
| `safetyReleasePending` | 정적 자세, hold track이 우선 | `안전 해제 준비 중`, `7초 남음` |
| `needsAction` | 몸이 2–3° 기울고 문턱이 warning 색 | `확인이 필요해요`, 해결 행동 |

## Motion

상세 기준은 [MOTION.md](MOTION.md)를 따른다. 캐릭터에는 드문 idle을 허용하지만, 한 화면에서 스스로 움직이는 초점은 룸이 하나뿐이다. 앱을 열 때마다 긴 장식 애니메이션을 재생하지 않는다.

| Transition | Duration | Behavior |
|---|---:|---|
| button press | system | native press state |
| `outside → armed` | 220ms | 몸이 2% 세워지고 시선 이동 |
| `armed → focused` | 240ms | 몸이 넓고 낮게 가라앉음 |
| `focused → passActive` | 180ms | 몸이 조금 열리고 코발트 선 갱신 |
| `needsAction` | 160ms | opacity 교차 전환 |
| navigation and sheet | system | custom choreography 없음 |

- 곡선은 ease-out-quint 계열을 사용한다.
- UI에는 spring, bounce, elastic, parallax를 쓰지 않는다. 캐릭터의 완료 동작만 keyframe으로 4% 이하의 짧은 overshoot를 허용한다.
- 상시 떠다니는 입자는 쓰지 않는다. 캐릭터 idle은 foreground에서만 재생하고 집중 중에는 멈춘다.
- 애니메이션 중에도 입력을 막지 않는다.
- 상태 적용 성공 때 가벼운 haptic을 한 번만 제공한다.

### Reduce Motion

- 위치 이동, 크기 변화, 닫힘 변형을 제거한다.
- 100ms에서 120ms 교차 페이드 또는 즉시 교체를 사용한다.
- Roomie는 최종 정적 자세만 보여준다.
- 시간 숫자와 상태 텍스트는 계속 갱신한다.
- 모션 설정이 기능 실행 시간을 바꾸지 않는다.

## Accessibility

### Dynamic Type

- 모든 글자는 의미 기반 text style을 사용한다.
- 접근성 크기에서는 가로 행동을 세로 전체 폭으로 쌓는다.
- `accessibility3`부터 Roomie를 96pt에서 120pt로 줄이거나 숨긴다.
- 가격, 장소명, 종료 시각이 줄바꿈될 수 있게 한다.
- 고정 높이 본문과 한 줄 가격을 금지한다.
- Large, XXXL, AX1, AX3, AX5에서 검사한다.

### VoiceOver order

1. 화면 제목
2. 현재 상태
3. 적용 장소
4. 종료 또는 재차단 시각
5. 주요 행동
6. 보조 행동
7. 안전과 지원 행동

`StatusSummary`는 하나의 요소로 묶는다.

```text
Label: 집중 중
Value: 서재, 오후 2시 32분에 종료
```

- Roomie는 `accessibilityHidden(true)`로 처리한다.
- 남은 시간을 매초 announcement 하지 않는다.
- 구매 버튼의 보이는 레이블과 접근성 레이블에 실제 가격을 포함한다.
- 위치 상태 변화가 VoiceOver 포커스를 강제로 옮기지 않는다.
- 커스텀 제스처 외에 표준 버튼 경로를 항상 제공한다.

## Shield Design

Shield는 판매 화면이 아니다. 중립적으로 현재 약속만 설명한다.

```text
[정적인 닫힌 Threshold mark]

지금은 서재 집중 시간입니다
14:32에 끝나요

[ 지금은 닫기 ]
```

- 가격, IAP, 할인, 통행권 홍보를 넣지 않는다.
- 앱 아이콘과 대상 이름은 시스템이 허용하는 방식으로만 렌더링한다.
- 버튼 동작은 ShieldAction 공개 API 스파이크 결과에 맞춘다.
- Shield에서 Offzone 메인 앱이 직접 열린다고 약속하지 않는다.

## Error and Empty States

### Permission denied

- 제목: `Screen Time 권한이 필요해요`
- 설명: 막을 대상을 사용자가 직접 고르기 위해 필요하다고 설명한다.
- 주 행동: `설정에서 권한 확인`
- 보조 행동: `나중에`
- 남은 shield가 있다면 먼저 정리한다.

### Location unavailable

- 제목: `지금은 장소를 확인할 수 없어요`
- 설명: 현재 규칙은 자동으로 시작되지 않았음을 명시한다.
- 주 행동: `위치 설정 확인`
- 보조 행동: `NFC로 시작`
- 위치 오류를 통행권 구매로 해결하게 하지 않는다.

### Offering unavailable

- 제목: `통행권을 불러오지 못했어요`
- 설명: 결제되지 않았고 집중은 그대로 유지된다고 설명한다.
- 주 행동: `다시 시도`
- 보조 행동: `계속 집중`
- 무료 안전 해제는 그대로 표시한다.

### Purchase pending

- 제목: `구매 승인 대기 중`
- 설명: 승인 전에는 통행권이 시작되지 않는다고 설명한다.
- 중복 구매 버튼을 숨긴다.
- 현재 제한을 임의로 해제하지 않는다.

## Content Rules

- 보조 설명은 개인정보, 안전, 오류 복구에만 사용한다.
- 버튼은 다음 행동을 그대로 이름 붙인다.
- 한 문장은 한 가지 사실만 전달한다.
- 상태 카피는 현재형을 사용한다.
- 종료와 재차단은 절대 시각을 함께 보여준다.
- `잠금`, `실패`, `중독`, `벌금`, `탈출`을 기본 어휘로 쓰지 않는다.
- `가림`, `집중`, `잠시 열림`, `다시 닫힘`, `확인 필요`를 사용한다.
- 근거 없는 `과학적`, `검증된`, `최고`, `대부분의 사용자`를 쓰지 않는다.
- 버튼은 결과를 말한다. `확인`보다 `이 장소 사용`, `15분 열기`가 낫다.

## Validation Matrix

### Visual

- 375 x 667pt 소형 iPhone
- 430 x 932pt 대형 iPhone
- Light와 Dark
- Increased Contrast
- Differentiate Without Color
- Reduce Transparency
- Reduce Motion

### Accessibility

- VoiceOver와 Screen Curtain으로 온보딩 완료
- VoiceOver로 규칙 생성, 구매 취소, 무료 안전 해제 완료
- AX5에서 가격, 종료 시각, 구매와 안전 행동이 잘리지 않음
- 모든 주요 hit region 44 x 44pt 이상
- Accessibility Inspector 누락 label 0건

### Design review gates

- 홈을 3초 안에 보고 상태, 장소, 종료 시각을 말할 수 있다.
- 지도는 장소 설정 외 화면에 나타나지 않는다.
- paywall을 보고 상품 유형, 가격, 열리는 시간, 재차단 시각을 설명할 수 있다.
- 색을 제거해도 모든 상태가 구분된다.
- Pinterest 핀과 나란히 놓았을 때 동일 화면의 변형처럼 보이지 않는다.
- Shield와 paywall의 역할이 섞이지 않는다.

## Implementation Order

1. 색과 시스템 text style Asset Catalog 정의
2. 정적인 `RoomSpirit` 여섯 상태
3. `StatusSummary`와 focused home
4. Place setup과 60초 test
5. Reflection과 무료 안전 해제
6. PassOutcome과 RevenueCat paywall 상태
7. 상태 전환 motion
8. 영어 우선·한국어 보조, Dark, accessibility 검증

먼저 정적 상태와 접근성을 통과시킨 뒤 모션을 추가한다.

## Official References

- [Apple Accessibility](https://developer.apple.com/design/human-interface-guidelines/accessibility/)
- [Apple Color](https://developer.apple.com/design/human-interface-guidelines/color)
- [Apple Typography](https://developer.apple.com/design/human-interface-guidelines/typography)
- [Apple Layout](https://developer.apple.com/design/human-interface-guidelines/layout)
- [Apple Buttons](https://developer.apple.com/design/human-interface-guidelines/buttons)
- [Apple Motion](https://developer.apple.com/design/human-interface-guidelines/motion)
- [Apple VoiceOver](https://developer.apple.com/design/human-interface-guidelines/voiceover)
- [SwiftUI accessibilityReduceMotion](https://developer.apple.com/documentation/swiftui/environmentvalues/accessibilityreducemotion)
- [Apple SF Symbols](https://developer.apple.com/design/human-interface-guidelines/sf-symbols)
