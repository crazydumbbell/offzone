# Offzone 영구 버그 방지 규칙 (`BUG_PREVENTION_RULES.md`)

기준 버전: Offzone `3.0.1` (build 16) · 최종 갱신: 2026-12-18  
출처: BG-1(인증·체험·결제), BG-2(런타임·OS 경계), BG-3(경쟁사·가치 제안), BG-4(UI·모션·120fps·슬롭), BG-5(페르소나 시뮬레이션), BG-6(독립 베이스라인 감사)에서 확인한 확정 결함과 재발 방지 계약.  
자동 검증 도구: `python3 tools/check_bug_prevention.py` (CI 차단 모드 `--strict`, JSON 출력 `--json-out <path>`).

---

## 1. 자동화 불변식 매트릭스 (`tools/check_bug_prevention.py`)

아래 18개 규칙은 `tools/check_bug_prevention.py`가 정적 코드·리소스·웹 문서를 직접 검사한다. P2-A(iOS)·P2-B(Android)·P2-C(Web/ASO/문서) 병합 후 `--strict` 기준 18/18 통과를 출시 필수 게이트로 삼는다.

| 규칙 ID | 대상 | 불변 규칙 | 위반 시 영향 |
|---|---|---|---|
| `BPR-01` | iOS · Android | 유료·평생 계정은 오프라인 재실행 시 첫 프레임 전 또는 로그인 실패 폴백에서 캐시 권한(`cachedCustomerInfo` / `CacheFetchPolicy.CACHE_ONLY`)을 복원한다. 단 캐시 `requestDate`로 `serverClockOffset`을 덮어쓰지 않는다. | 오프라인 유료 사용자가 만료 페이월에 갇히거나 만료 체험이 부활함 |
| `BPR-02` | iOS · Android | 앱 내 피드백 제출(`submitFeedback`)은 양 플랫폼 모두 유한 타임아웃(12초)을 둔다. | 오프라인 상태에서 피드백 전송 스피너가 무기한 멈춤 |
| `BPR-03` | iOS · Android | 동시 다중 규칙 중첩 시 엔진과 UI 모두 최강 잠금 우선순위(`Deep Lock > 45s delay > Flexible`)를 쓴다. Android `isHeroLocked()`는 `.all` 대신 `.any`를 쓰고, `restoreByUser()`는 Deep Lock 잔존 시 `access_restored`·`engine_ended`를 오발송하지 않는다. | Deep Lock 실행 중 홈이 해제 가능 상태로 표시되거나 허위 해제 알림 발생 |
| `BPR-04` | iOS · Android | 오퍼링 조회 실패·빈 응답 폴백 화면의 재시도 버튼은 재시도 라벨(`Try again` / `journal_again`)을 쓰며 결제 문구(`account_subscribe`)를 재사용하지 않는다. 오퍼링 로딩 스피너가 로그인·복원 버튼을 막지 않는다. | 15일 차 오프라인·지연 상태에서 로그인·복원 불가, 재시도 버튼 오인 |
| `BPR-05` | iOS · Android | 이메일 로그인·가입 폼은 요청 실패 시 입력한 비밀번호를 지우지 않는다. 성공 응답 뒤에만 입력값을 비운다. | 오타나 일시 네트워크 오류마다 비밀번호 재입력 강요 |
| `BPR-06` | iOS · Android | 첫 실행 Welcome 화면은 추상 웰니스 문구 대신 구체적 가치(완전 잠금·VPN 없음·14일 무카드 무료·Day 15+ 영구 무료)를 3초 안에 전달하고, 새 규칙의 GPS 장소 기본값은 OFF로 둔다. | OS 기본 스크린 타임과 차별을 못 느껴 3초 이탈, 첫 설정 위치 권한 마찰 |
| `BPR-07` | iOS · Android | 평생 이용권(`Lifetime Pro`) 구매자는 양 플랫폼 계정 개요에서 일반 구독 문구와 `Manage subscription` 버튼을 숨기고 평생 보유 상태를 보여 준다. | 평생 구매자가 불필요한 구독 해지 화면으로 안내됨 |
| `BPR-08` | iOS · Android | 14일 만료·페이월·무료 바닥선 어디에서도 활성 세션이 남아 있으면 0초 대기의 무료 비상 복구(`Restore access`)에 즉시 닿아야 한다. | 만료 시점에 사용자가 기기 차단에 갇힘 |
| `BPR-09` | iOS · Android | 양 플랫폼 모두 자동 E2E UI 테스트 타깃(iOS XCUITest + Android `androidTest`)을 유지한다. | 화면 회귀·만료 후 재로그인·클리핑 결함 누락 |
| `BPR-10` | Web (`docs/`) | `docs/` 아래 `SoftwareApplication` JSON-LD를 가진 모든 HTML(22개)은 `softwareVersion`을 현재 앱 버전(`3.0.1`)과 일치시키고, `docs/` 내부 로컬 깨진 링크는 0건을 유지한다. | 검색·AI 인덱싱 버전 불일치, 문서 신뢰 저하 |
| `BPR-11` | iOS · Android | 14일 만료 상태의 계정 개요와 페이월은 우회 경로 없이 바로 로그인·플랜 보기·구매 복원을 노출하고, 로그인 완료 시 3갈래 결과(Pro 복원됨 / 로그인됨·Pro 없음 / 오류) 중 하나를 화면에 남긴다. | 로그인 성공 뒤 아무 말 없이 같은 결제 화면으로 돌아가는 먹통 체감 |
| `BPR-12` | iOS · Android | 14일 무료 시작 시각은 단순 `UserDefaults` 초기화 취약점을 보강(Keychain·서버 앵커 또는 명시적 정책)하고, Day 15+ 영구 무료 바닥선(자유 해제 규칙 1개·25분 타이머·무료 복구)으로 이어진다. | Day 15 100% 하드 락아웃으로 인한 대량 삭제 및 심사 4.10 리스크 |
| `BPR-13` | iOS · Android | 페이월 혜택 문구는 10개 로케일(iOS 10 + Android 10 = 20파일) 전부 v3.0.1 실제 기능(Deep Lock·45초 대기·10슬롯·뽀모도로·90분 타이머)과 일치해야 하며 구버전 `"15, 25, or 50 min"` 잔재가 없어야 한다. | 결제 직전 구버전 스펙 노출로 전환율 하락 |
| `BPR-ENT` | iOS Extensions | `UserDefaults(suiteName: "group.com.exchip.roomdns")`나 App Group 공유 상태를 읽고 쓰는 모든 iOS 확장 타깃의 `.entitlements`는 `com.apple.security.application-groups`에 `group.com.exchip.roomdns`를 포함해야 한다. | 실기기 샌드박스에서 쉴드 메타데이터가 항상 `nil`이 되어 Deep Lock 문구 누락 및 iOS 26.5+ 우회 발생 |
| `BPR-FPS` | iOS (`RoomDNS/`) | `RoomDNS/` 소스 내 `TimelineView(.animation(minimumInterval: 1 / 30` (또는 `1.0 / 30.0`) 30fps 하드캡을 금지한다. 디스플레이 네이티브 주사율(60/120Hz)을 따른다. | 120Hz ProMotion 기기에서 뚜렷한 프레임 끊김 발생 |
| `BPR-SLOP` | iOS · Android | `ProShimmer` / `proShimmer` / Android `.shimmer(` 무한 대각선 CTA 광택과 `pro_eyebrow` 대문자 아이브로우 남용을 금지한다. | 저가 구독 앱 인상, 단일 모션 초점 원칙 위반 |
| `BPR-DEEP-ANDROID` | Android | `FocusAccessibilityService.onInterrupt()`에서 `FocusController.stop()`을 호출하지 않는다. | 시스템 일시 중단 한 번으로 유료 Deep Lock 세션이 즉시 종료됨 |
| `BPR-EXT-LOCK` | iOS Extensions · Shared | `DeviceActivityMonitorExtension`과 `RestrictionState`에서 파일락 일시 실패 등 일반 `catch` 블록에서 무조건 `clearRestrictions()`를 호출하지 않는다. `fail-open`은 데이터 손상(`corrupt`)이나 OS 권한 철회에만 제한한다. | 스케줄 경계 충돌 시 하루 제한과 Deep Lock이 통째로 풀림 |

---

## 2. 영역별 상세 영구 규칙 (BG-1 ~ BG-6 집대성)

### 2.1 인증·14일 체험·결제·복구 (BG-1, BG-5, BG-6)

1. **로딩 스피너와 계정 액션 분리**: offerings·프로필 조회 스피너는 가격 표시 영역에만 쓴다. 로그인, 구매 복원, 계정 이동 버튼은 실제 인증·결제 진행 중(`account.isBusy`)일 때만 비활성화한다.
2. **검증 계정 기준 복원·구매**: SDK 세션 플래그(`purchasesConfigured`, `purchaseUID`)가 일시 오류로 비어 있어도 Apple·Google·인증 완료 이메일 계정이면 복원·구매 버튼을 열어 두고, 탭 시점에 `preparePurchaseIdentity()` / `ensurePurchaseIdentityLocked()`로 자가 복구한다. `account_verify_required`는 미인증 이메일 계정에만 띄운다.
3. **로그인 3갈래 결과 계약**: 인증 동작 완료 후에는 반드시 **"Pro 복원됨"**, **"로그인됨 · 이 계정에 활성 Pro 없음"**, **"오류 안내"** 셋 중 하나를 화면에 남긴다. 이유 설명 없이 시트만 닫히고 같은 결제 화면으로 되돌아가는 흐름을 금지한다.
4. **오프라인 캐시 시계 보호**: 캐시된 `CustomerInfo`의 `requestDate`로 `serverClockOffset`을 계산하지 않는다. 오프라인 캐시 적용 시 기기 현재 시각과 `expirationDate`를 그대로 비교한다.
5. **단일 직렬화 경계와 락 최소화**: `Purchases.configure`와 `logIn`은 단일 직렬화 경계(iOS `identityTask`, Android `purchaseLock`) 안에서만 실행한다. `awaitOfferings()`, Firestore 프로필 조회, post-login `loadOfferings()`는 락과 `isBusy`·`errorMessage` 표면 밖에서 best-effort로 돌린다. 동일 검증 UID의 `identityChanged`는 `pro`·`packages`·`purchaseUID`를 유지하고 `onResume`·화면 진입·RC 리스너의 `refresh()`는 `silent = true`로 호출한다.
6. **인증 폼·OAuth 복구**: 실패한 인증 폼은 비밀번호를 비우지 않는다. Android `MainActivity.onResume()`은 `auth.pendingAuthResult`를 회수하고, iOS는 `AuthErrorCode.webContextCancelled`를 조용히 무시하며 `GoogleSignIn` presenter는 `.foregroundInactive`와 비숨김 윈도우까지 fallback한다.
7. **포그라운드 경계 타이머**: 앱을 켜 둔 채 14일 체험이 끝나도 즉시 상태가 바뀌도록 iOS `StarterAccessPolicy.nextTransitionDelay`와 Android `StarterAccess.nextTransitionDelayMs`의 단위 테스트를 짝으로 유지한다.
8. **중복 무료 체험 금지**: 14일 무카드 스타터가 끝난 사용자에게 스토어 소개 혜택으로 "14일 무료 체험"을 이중 약속하지 않는다.

### 2.2 런타임 차단·OS 경계·영속화 (BG-2, BG-6)

1. **확장 엔타이틀먼트 패리티 (`BPR-ENT`)**: `UserDefaults(suiteName: "group.com.exchip.roomdns")` 또는 App Group 컨테이너를 쓰는 모든 iOS 타깃은 `.entitlements`에 동일 그룹을 선언하고, 실기기 아카이브 전 프로비저닝 프로파일에도 반영한다.
2. **쉴드 메타데이터 단일 소유권**: `shield.activeLockMode`와 `shield.activeKind`는 항상 `RuntimeState` 활성 규칙과 `QuickFocus`·`IntervalState`를 모두 병합한 최강 우선순위(동률 시 더 늦은 `endsAt`) 결과만 기록한다. 한쪽만 보고 덮어쓰지 않는다.
3. **잠금 우회 전면 차단**: `Deep Lock`과 `45s delay` 해제는 실제 복구 불가 상태(`needsRecovery`: 저장소 오류·권한 철회·해당 규칙 GPS 상실)에서만 단축한다. 일반 일시 오류(`errorMessage != nil`)로 잠금을 풀지 않으며, 토글 OFF·편집 적용·삭제·오버레이 복구·알림 액션·`activateRule` 모두 실행 중 런타임 `lockMode`를 검증한다.
4. **스코프 한정 복구**: 단일 규칙, 퀵포커스, 인터벌, 장소 알림, Flexible 오버레이의 복구는 전역 `stop()`/`restoreByUser()` 대신 해당 세션 ID나 종류만 종료한다.
5. **일시 잠금 실패 시 유지 (`BPR-EXT-LOCK`)**: `DeviceActivityMonitorExtension`과 `RestrictionState`는 파일락 일시 실패나 일시 I/O 오류로 활성 제한을 지우지 않는다. 재시도하거나 직전 상태를 유지하고, `clearRestrictions()`는 데이터 손상과 권한 철회에만 쓴다.
6. **Android Deep Lock 생존성 (`BPR-DEEP-ANDROID`)**: `FocusAccessibilityService.onInterrupt()`에서 `FocusController.stop()`을 부르지 않는다. 활성 집중 세션은 프로세스 종료·재부팅 뒤에도 복원할 수 있게 디스크 상태를 유지한다.
7. **자정·조기 콜백·DST 경계 (±60초)**: 일일 한도 초기화는 실제 날짜 키 변경(`prevDayKey != todayKey`)에서만 허용하고 시간 기반 스로틀 캐시는 날짜가 바뀌면 즉시 무효화한다. `intervalDidEnd` 조기 발화(-60s) 시 `autoStart` 쉴드는 종료 시각까지 유예로 닫고, 다음 예약 시각은 `wallClockDate`로 계산한다. Android `FallbackAccumulator`는 소프트 키보드(IME) 패키지를 제외하고 소수점 초를 보존한다.
8. **Android FGS 계약**: `startForegroundService()`로 시작한 서비스의 `onStartCommand()`는 어떤 조기 종료 분기보다 먼저 `startForeground()`를 호출하고 종료 시 `stopForeground(STOP_FOREGROUND_REMOVE)` + `stopSelf()`로 정리한다.
9. **파일락·원자성·롤백**: `runtime.lock` 생성 예외 경로에서 FD를 닫고, `emergencyClearedAt` 툼스톤은 디스크 영속화 성공 뒤에만 지운다. `lockRetryCount`에 상한(5회)을 둔다. 규칙 삭제·비활성화는 저장소 기록과 런타임 해제의 순서를 고정하고 실패 시 롤백하며, `FocusStatsStore`는 동기화된 단일 `edit().apply()`로 쓴다.

### 2.3 가치 제안·가격 경계·ASO·웹 정합성 (BG-3, BG-5, BG-6)

1. **Day 15+ 영구 무료 바닥선 유지**: Days 1–14 무카드 전체 체험 이후에도 100% 락아웃 대신 영구 무료 바닥선(활성 규칙 1개·Flexible·25분 단일 타이머·7일 요약·기존 저널 열람/내보내기/삭제·무료 `Restore access`)을 유지한다.
2. **기본값 안전 원칙**: 새 규칙의 GPS 장소 조건은 기본 OFF(`anywhere = true`), 첫 기본 잠금은 약한 단계로 두고 Deep Lock·앱 삭제 방지·150m 장소는 사용자가 직접 고른다.
3. **단일 출처 카피 및 소비자 언어**: 앱 페이월·웹 `docs/`·`store/aso/listings.json`·`APP_STORE_ASO.md`·`GOOGLE_PLAY_ASO.md`·`APP_METADATA.json`은 버전(`3.0.1`), 3단 이용 경계, 상품 ID(`com.exchip.roomdns.pro.{monthly,annual,lifetime}`)를 일치시킨다. 소비자 마케팅 첫 문장에 `DeviceActivityEvent`, `UsageStatsManager` 같은 내부 API 명칭을 쓰지 않고 Apple 부제에 `"Screen Time"` 상표를 넣지 않는다.
4. **로컬라이제이션 무결성**: iOS 10개 `.strings`와 Android 10개 `values*/` XML은 중복 키 0건, 자리표시자 일치, 버튼 행동 동사화(`"Paused"` 대신 `"action_pause"`), 도메인별 검증 오류 키 분리를 `tools/check_localization.py`로 강제한다.

### 2.4 UI·모션·120fps·접근성·AI 슬롭 금지 (BG-4, BG-6)

1. **다중 웨이트 타이포 + `tnum`**: 단일 웨이트 장식 폰트를 본문·타이머·고지에 쓰지 않는다. 타이머와 카운트다운은 고정폭 숫자(`monospacedDigit` / `tnum`)를 강제한다.
2. **다크 모드·대비·터치 영역**: `preferredColorScheme(.light)` 고정을 금지하고 라이트/다크(Night Sanctuary) 모두 본문·경고색 대비 4.5:1 이상(`warning #735324` / `#E2B56D`), 터치 영역 iOS 44pt / Android 48dp 이상, Dynamic Type / `font_scale 1.6` 무잘림을 유지한다.
3. **120fps 및 GPU 드로우 격리 (`BPR-FPS`)**: 30fps `TimelineView` 하드캡을 금지한다. 입자(`ProConfetti`)는 `Canvas`로, Android 연속 애니메이션(`CooldownReleaseDialog`·`StepDots`·차트 막대)은 `graphicsLayer {}` / `drawBehind {}` 내부에서만 값을 읽어 인접 UI Recomposition 0회를 지킨다. 백그라운드(`scenePhase != .active` / `ON_STOP`)에서는 반복 모션과 셰이더를 즉시 정지한다.
4. **실시간 Reduce Motion**: Android `LocalMotion`은 1회성 `remember` 캐시 대신 `ContentObserver`로 `ANIMATOR_DURATION_SCALE` 변경을 실시간 구독한다.
5. **AI 슬롭 금지 (`BPR-SLOP`)**: `OFFZONE` / `OFFZONE PRO` 아이브로우(`pro_eyebrow`), CTA 무한 시머(`ProShimmer`/`proShimmer`/`.shimmer(`), 한 화면 복수 Primary CTA, 홈 하단 `Send feedback` 배치를 금지한다.
6. **화면 파일 비대화 방지**: 단일 UI 화면 파일이 800줄을 넘지 않도록 Welcome/Focus/Rules/Insights/Spirit 모듈 분리를 유지한다.

---

## 3. 출시 전 자동·수동 검증 게이트

```bash
# 1. 저장소 정적·정합성·영구 버그 방지 자동 검증
python3 tools/check_aso.py
python3 tools/check_localization.py
python3 tools/check_product_alignment.py --self-test
python3 tools/check_bug_prevention.py --strict --json-out /tmp/bpr_report.json
python3 tools/check_nook_assets.py

# 2. 단위·서버 테스트
# iOS: 기본 시뮬레이터 서명 사용 (entitlements 앱에 CODE_SIGNING_ALLOWED=NO 금지)
xcodebuild test -project RoomDNS.xcodeproj -scheme RoomDNS -destination 'platform=iOS Simulator,name=iPhone 17'
# Android:
cd android && ./gradlew :app:testDebugUnitTest :app:lintDebug
# Functions (node_modules 설치 환경):
cd functions && npm ci && npm test
```

**실기기 출시 게이트**: 버전을 올리거나 스토어 메타데이터를 동기화하는 커밋 전에는 서명된 실기기에서 6종 로그인(iOS·Android × Apple·Google·이메일), 실제 결제·복원, 14일 만료 후 재진입(3갈래 결과 표시), Deep Lock 프로세스·재부팅 생존성, Screen Time / Accessibility 차단·무료 복구를 확인하고 기록을 남긴다. 기록이 없으면 `APP_METADATA.json`에 검증 완료로 표기하지 않는다.
