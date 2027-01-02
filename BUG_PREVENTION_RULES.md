# Offzone 영구 버그 방지 규칙 (`BUG_PREVENTION_RULES.md`)

기준 버전: Offzone `4.0.0` (build 21) · 최종 갱신: 2026-12-31  
출처: BG-1(인증·체험·결제), BG-2(런타임·OS 경계), BG-3(경쟁사·가치 제안), BG-4(UI·모션·120fps·슬롭), BG-5(페르소나 시뮬레이션), BG-6(1차 베이스라인 감사), P4 외부 독립 최종 재감사(Opus 5.5, `N1`–`N19`)에서 확인한 결함과 재발 방지 계약.  
자동 검증 도구: `python3 tools/check_bug_prevention.py` (CI 차단 모드 `--strict`, 웹 전용 `--docs-only`, JSON 출력 `--json-out <path>`).

---

## 1. 자동화 불변식 매트릭스 (`tools/check_bug_prevention.py`)

아래 31개 규칙은 `tools/check_bug_prevention.py`가 정적 코드·리소스·엔타이틀먼트·웹 문서를 직접 검사한다. 통합 병합 후 `--strict` 기준 31/31 통과를 필수 게이트로 삼는다. 페르소나 점수는 상수 대신 연결된 불변식 통과 비율(85%)과 자동 테스트 존재 비율(15%)로만 산출하며, 실기기 UX·시각 QA·WTP 점수는 외부 감사·XCUITest·Android 계측 테스트로 따로 측정한다.

| 규칙 ID | 대상 | 불변 규칙 | 위반 시 영향 |
|---|---|---|---|
| `BPR-01` | iOS · Android | 유료·평생 계정은 오프라인 재실행 시 캐시 권한(`cachedCustomerInfo` / `CacheFetchPolicy.CACHE_ONLY`)을 복원하되 캐시 `requestDate`로 `serverClockOffset`을 덮어쓰지 않는다. | 오프라인 유료 사용자가 만료 페이월에 갇히거나 만료 체험이 부활함 |
| `BPR-02` | iOS · Android | 앱 내 피드백 제출(`submitFeedback`)은 양 플랫폼 모두 유한 타임아웃(12초)을 둔다. | 오프라인 상태에서 피드백 전송 스피너가 무기한 멈춤 |
| `BPR-03` | iOS · Android | 동시 다중 규칙 중첩 시 엔진과 UI 모두 최강 잠금 우선순위(`Deep Lock > 45s delay > Flexible`)를 쓴다. Android `isHeroLocked()`는 `.any`를 쓰고, `restoreByUser()`는 Deep Lock 잔존 시 `access_restored`·`engine_ended`를 오발송하지 않는다. | Deep Lock 실행 중 홈이 해제 가능 상태로 보이거나 허위 해제 알림 발생 |
| `BPR-04` | iOS · Android | 오퍼링 조회 실패 폴백 CTA는 재시도 라벨(`Try again` / `journal_again`)을 쓰며 결제 문구(`account_subscribe`)를 재사용하지 않는다. 오퍼링 로딩 스피너가 로그인·복원 버튼을 막지 않는다. | 15일 차 오프라인·지연 상태에서 로그인·복원 불가, 재시도 버튼 오인 |
| `BPR-05` | iOS · Android | 이메일 로그인·가입 폼은 요청 실패 시 입력한 비밀번호를 지우지 않는다. 성공 응답 뒤에만 비운다. | 오타나 일시 네트워크 오류마다 비밀번호 재입력 강요 |
| `BPR-06` | iOS · Android | 첫 실행 Welcome 화면은 구체적 가치(완전 잠금·VPN 없음·14일 무카드 무료·Day 15+ 영구 무료)를 3초 안에 전달하고, 새 규칙의 GPS 장소 기본값은 OFF로 둔다. | OS 기본 기능과 차별을 못 느껴 3초 이탈, 첫 설정 위치 권한 마찰 |
| `BPR-07` | iOS · Android | 평생 이용권(`Lifetime Pro`) 구매자는 양 플랫폼 계정 개요에서 일반 구독 문구와 `Manage subscription` 버튼을 숨기고 평생 보유 상태를 보여 준다. | 평생 구매자가 불필요한 구독 해지 화면으로 안내됨 |
| `BPR-08` | iOS · Android | 14일 만료·페이월·무료 바닥선 어디에서도 활성 세션이 남아 있으면 0초 대기의 무료 비상 복구(`Restore access`)에 즉시 닿아야 한다. | 만료 시점에 사용자가 기기 차단에 갇힘 |
| `BPR-09` | iOS · Android | 양 플랫폼 모두 자동 E2E UI 테스트 타깃(iOS XCUITest + Android `androidTest`)을 유지한다. | 화면 회귀·만료 후 재로그인·클리핑 결함 누락 |
| `BPR-10` | Web (`docs/`) | `docs/` 아래 `SoftwareApplication` JSON-LD를 가진 HTML 22개 전부 `softwareVersion`을 `3.1.1`로 유지하고, 로컬 깨진 링크 0건, 옛 Offzone `$39.99` 평생가 잔재 0건을 지킨다. | 검색·AI 인덱싱 버전·가격 불일치, 문서 신뢰 저하 |
| `BPR-11` | iOS · Android | 14일 만료 상태의 계정 개요와 페이월은 로그인·플랜 보기·구매 복원을 바로 노출하고, 로그인 완료 시 결과(Pro 복원됨 / 로그인됨·Pro 없음 / 확인 실패·오류)를 화면에 남긴다. | 로그인 성공 뒤 아무 말 없이 같은 결제 화면으로 돌아가는 먹통 체감 |
| `BPR-12` | iOS · Android | 14일 무료 시작 시각은 Keychain/서버 앵커로 재설치 초기화를 막고, Day 15+ 영구 무료 바닥선(자유 해제 규칙 1개·7일 요약·무료 복구)으로 이어진다. | Day 15 하드 락아웃으로 인한 이탈 및 심사 4.10 리스크 |
| `BPR-13` | iOS · Android | 페이월 혜택 문구(`pro_benefit_plan` + `pro_benefit_journal` + `pro_benefit_review`)는 20개 로케일 파일(iOS 10 + Android 10) 전부 v3.1.1 기준 숫자 `10`(동시 규칙)과 `24`(24시간 실행 횟수 제한)를 포함하고 제거된 빠른 집중 타이머 숫자 단독 `50`·`90`을 포함하지 않는다. | 결제 직전 제거된 구버전 기능 노출로 인한 신뢰·전환 저하 |
| `BPR-ENT` | iOS Extensions | `group.com.exchip.roomdns`를 쓰는 모든 iOS 확장 타깃 `.entitlements`에 해당 App Group을 선언한다. | 실기기 샌드박스에서 쉴드 메타데이터가 `nil`이 되어 Deep Lock 우회 발생 |
| `BPR-FPS` | iOS (`RoomDNS/`) | `RoomDNS/` 소스 내 `TimelineView(.animation(minimumInterval: 1 / 30` 하드캡을 금지한다. | 120Hz ProMotion 기기에서 프레임 끊김 발생 |
| `BPR-SLOP` | iOS · Android | `ProShimmer` / `proShimmer` / Android `.shimmer(` 무한 CTA 광택과 `pro_eyebrow` 남용을 금지한다. | 저가 구독 앱 인상, 단일 모션 초점 원칙 위반 |
| `BPR-DEEP-ANDROID` | Android | `FocusAccessibilityService.onInterrupt()`에서 `FocusController.stop()`을 호출하지 않는다. | 시스템 일시 중단 한 번으로 유료 Deep Lock 세션 종료 |
| `BPR-EXT-LOCK` | iOS Extensions · Shared | `DeviceActivityMonitorExtension`과 `RestrictionState`의 일반 `catch` 블록에서 무조건 `clearRestrictions()`를 호출하지 않는다. | 스케줄 경계 충돌 시 하루 제한과 Deep Lock이 통째로 풀림 |
| `BPR-DEEP-ESCAPE` | Android | `FocusController.restoreByUser()`의 Deep Lock 보호 조건은 `connected`에 의존하지 않고, `stopPlaceMonitoring()`은 `stopInternal()`을 호출하지 않는다(`P0-4` 잔여, `N7`). | 설정에서 접근성 끄기 → 복원 또는 장소 모니터 끄기로 Deep Lock 즉시 탈출 |
| `BPR-CLAIM-PARITY` | Android | Android 구현(DevicePolicyManager 등)이 없는 상태에서 Android 리소스(`values*/*.xml`)에 삭제 방지(`uninstall protection`, `삭제 방지`, `削除防止`, `防卸载` 등) 문구를 넣지 않는다(`N10`). | 없는 기능 판매로 인한 환불 및 Google Play 기만 정책 위반 |
| `BPR-DOWNGRADE` | iOS · Android | 접근 권한 만료 시 양 플랫폼 모두 무료 바닥선 초과 규칙을 비활성 삭제 대신 일시정지 상태로 기록해 두고 Pro 복구 시 되살릴 수 있게 처리한다(`N9`, `N17`). | Android에서 Day 15 이후 유료 규칙 무제한 유지, iOS에서 집중 중 만료 누락·결제 후 미복원 |
| `BPR-OUTCOME-FAIL` | iOS · Android | RevenueCat 조회 실패 경로에서 `SIGNED_IN_NO_PRO` / `.signedInNoPro`를 반환하지 않고 구분된 실패·재시도 상태를 반환한다(`N1`, `N2`). | 유료 결제자가 네트워크 오류 시 "Pro 없음" 안내를 받음 |
| `BPR-EXT-EVENT` | iOS | `RestrictionState.swift` 확장 쓰기 실패 시 일일 한도 임계 이벤트를 버리지 않고 대기열에 기록해 다음 `reconcile`에서 반영한다(`P0-3` 잔여). | 경합 한 번으로 하루 앱 사용 제한 이벤트가 영구 유실됨 |
| `BPR-120FPS` | iOS · Docs | 문서(`README.md`, `MOTION.md`, `APP_METADATA.json`)에 `"120fps"` 표기가 있으면 `RoomDNS/Info.plist`에 `CADisableMinimumFrameDurationOnPhone = true`를 선언한다(`N16`). | 근거 없는 120fps 주장, ProMotion 기기에서 커스텀 애니메이션 60Hz 고정 |
| `BPR-OPEN-COUNT` | iOS · Android | 양 플랫폼에 `openLimit` / `OPEN_LIMIT` 규칙 종류, 24시간 롤링 윈도우(`86_400`초 / `86_400_000`ms), 앱별 개별 한도(`perAppOpenLimits`), 단조 시계 역행 방어(`maxObserved`) 및 영속 저장을 둔다. iOS `OpenCountShared.swift`는 활성 Schedule·Deep Lock 비우회(`strictlyBlocked`)와 Apple 15분 최소 제한 `warningTime` 재잠금을 처리하고 Shield 확장과 연결한다. Android `OpenCountTracker.kt`는 3초 바운스 디바운스·IME 무시·`.commit()` 영속화를 구현하고 `FocusAccessibilityService`와 연결한다. | 시계 역행·재시작으로 카운트 초기화, Deep Lock 중 열기 패스 우회, 15분 재잠금 누락, IME·화면 전환 이중 카운트 |
| `BPR-OPEN-COUNT-SYNC` | iOS · Android | Android는 `OpenCountTracker.isTransientOverlay`에서 `ownPackageName`을 제외하고 `onOwnAppForegrounded`·`onScreenOff`를 제공하며, `focus_accessibility.xml`에 `typeWindowsChanged`, `FocusAccessibilityService`에 `TYPE_WINDOWS_CHANGED`·`ACTION_SCREEN_OFF`→`onScreenOff` 연동, `MainActivity`에 `onOwnAppForegrounded` 및 저장 `onSaved`의 `enableRule` 자동 활성화, `FocusController.blockingMatchFor`에 원장 잠금 스냅샷 폴백을 둔다. iOS는 `OpenCountShared.swift`에 네이티브 `ApplicationToken`/`ActivityCategoryToken` 집합(`coveredTokens`/`coveredCategories`)·`DeviceActivityEvent` 임계치·`reapplyActivePassesOnAppForeground`를 두고, `DeviceActivityMonitorExtension.eventDidReachThreshold` 재적용 및 `ContentView`/`AppModel`의 `reapplyActivePassesOnAppForeground`·`openCountRevision`·`saveAndFinish` `enableRule` 자동 활성화를 연결한다. | 앱 전환·화면 꺼짐·Offzone 복귀 시 카운트 미갱신 또는 재잠금 누락, 저장 후 미활성화 혼선 |
| `BPR-NO-QUICK-FOCUS-SETUP` | iOS · Android | 제거된 빠른 집중·뽀모도로 셋팅 UI의 잔재(`ContentView.swift`의 `compactFocusControls`, `QuickFocusView`, `quickFocusPresented`, `startQuick25FromOnboarding`, `onboarding_start_25_now`와 `MainActivity.kt`의 `enum class LauncherMode`, `var quickSelected`, `LockModeCompactPill`, `onStart25MinNow`)가 0건이어야 한다. | 제거된 빠른 집중 셋팅 UI가 머지 충돌 등으로 홈·온보딩에 재유입됨 |
| `BPR-APPLE-METADATA` | iOS | `store/aso/listings.json` `apple_app_store` 10개 로케일 전 필드에 `Android` 언급 0건(Guideline 2.3.10), `name`/`subtitle`/`promotional_text`/`keywords`에 가격·무료·할인 문구 0건(Guideline 2.3.7)을 유지한다. | App Store 심사 거절(2.3.10 · 2.3.7) 재발 |
| `BPR-PLAY-METADATA` | Android | `store/aso/listings.json` `google_play` 10개 로케일 `short_description`에 특수문자(`&`, `·`, `・`, `/`, `()`, `-`, `$`, `%` 등)와 가격·무료·할인·체험 키워드 0건을 유지한다. | Google Play 스토어 프로모션 가이드라인 경고 및 추천 노출 제한 |
| `BPR-OPEN-COUNT-ROBUST` | iOS · Android | iOS `OpenCountShared.swift`는 읽기 경로에서 `flock`/`O_RDWR` 없이 락프리 조회(`readSnapshotLockFree`/`readLedgerLockFree`)와 App Group `UserDefaults`(`PropertyListEncoder`) 이중 저장을 유지하고, `ShieldConfigurationExtension`은 `allowWrite: false`, `ShieldActionExtension`은 열기 승인 시 `.none` 반환, `DeviceActivityMonitorExtension`은 90초 이상 coalescing 유예와 재예약 전 `stopMonitoring`, 카테고리 폴백 패스를 구현한다. Android `OpenCountTracker.kt`는 규칙 활성화 시점(`armedAtByRuleId`) 기반 `UsageStatsManager` 실행 횟수 백필(`reconcileUsageEvents`/`reconcileWithUsageStats`)을, `FocusAccessibilityService.kt`는 제스처 내비게이션 창 폴백(`selectForegroundCandidate`)과 `OPEN_LIMIT` 활성 시 ticker 포그라운드 폴링을 구현한다. | 실기기에서 읽기 전용 샌드박스 `EPERM`·`.defer` 루프·제스처 홈 복귀 누락으로 실행 횟수가 차감되지 않고 무제한 열리는 치명 장애 |
| `BPR-PULL-TO-REFRESH` | iOS · Android | iOS `ContentView.swift`(3개 탭 `.refreshable` + `Focus`/`Insights` `.scrollBounceBehavior(.always)`)와 Android `MainActivity.kt`(3개 탭 Material 3 `PullToRefreshBox` + `FocusController.refreshAllNow`)가 Focus·Rules·Insights 전 탭에서 당겨서 새로고침으로 실행 횟수·일일 제한·활성 규칙·계정 권한을 즉시 재동기화한다. | 앱 전환 후 사용자가 수동으로 실행 횟수와 제한 상태를 즉시 갱신할 수 없음 |

---

## 2. 영역별 영구 규칙 및 `N1`–`N19` 재발 방지

### 2.1 인증·14일 체험·결제·복구 (`N1`–`N6`, `N14`, `N15`, `N18`, `N19`)

1. **RC 실패와 비구독 분리 (`BPR-OUTCOME-FAIL`, `N1`, `N2`)**: 로그인 직후 RevenueCat `logIn`/조회 실패는 예외를 삼키거나 `SIGNED_IN_NO_PRO` / `.signedInNoPro`로 내리지 않는다. "로그인됨 · Pro 확인 실패" 상태와 재시도 액션으로 분리한다.
2. **로그아웃·계정 전환 시 스타터 일수 동기 재계산 (`N3`)**: Pro일 때 `starterRemainingDays`를 0으로 덮어두지 않고, 로그아웃 직후 `await` 전에 남은 스타터 일수를 동기로 재계산해 1–14일 차 사용자의 규칙이 꺼지지 않게 막는다.
3. **결과 배너 수명·가시성 (`N4`, `N5`, `N18`)**: 로그아웃 상태 로그인 오류를 `if isSignedIn` 안으로 숨기지 않는다. 시트·결제 화면 닫힘과 새 로그인 시작 시 `clearSignInOutcome()`으로 이전 배너를 지우고, 비밀번호 재설정·인증 메일 재발송은 로그인 결과 배너를 덮지 않는다. Android Pro 복원 알림은 화면 전환 전에 사용자가 읽을 수 있게 유지한다.
4. **익명 복원 후 동기화 (`N6`)**: 로그인 없이 StoreKit 복원을 마친 뒤 계정 로그인하면 `syncPurchases()`로 구독을 연결한다.
5. **시계 되돌리기·서버 앵커 (`N14`)**: 단말 최고 관측 시각(`lastSeenAt`)을 저장해 시계 되돌리기로 14일이 늘어나지 않게 막는다. Firestore `users/{uid}`는 선택 필드 `starterStartedAt`(정수 epoch ms, `>= 1700000000000` 및 `<= request.time + 86400000`)을 허용하되, 기존 문서에 `starterStartedAt`이 있으면 업데이트 시 `request.resource.data.starterStartedAt <= resource.data.starterStartedAt`를 강제하고 필드 삭제를 거부한다.
6. **만료 뒤 체험 문구 금지 (`N15`)**: 만료 상태 페이월에서는 "오늘 결제 $0", "무료 체험 시작", "N일 무료 후" 문구를 양 플랫폼 모두 숨긴다.
7. **서버 피드백 및 리딤 롤백 (`N19`)**:
   - `userFeedback/{feedbackId}`는 14일 무계정 체험·Day 15+ 영구 무료 사용자와 로그인 오류 신고자가 계정 없이도 버그를 보낼 수 있도록 쓰기 전용(`read/update/delete: false`) 비로그인 생성을 유지하되, 허용 필드 화이트리스트·공백 제거 후 본문 길이(`3..2000`)·버전/로케일 범위·`uid == request.auth.uid` 일치·서버 타임스탬프를 강제한다.
   - `functions/index.js`의 `redeemPromoCode` (`functions/redeem.js` `executePromoRedemption`)는 `grantLifetimePro` 호출 실패 시 `catch`에서 트랜잭션으로 `status: 'available'`로 롤백하고 `redeemedBy`·`claimedBy`·`claimedAt`을 제거해 코드가 `pending` 상태로 영구 고착되지 않게 한다(`functions/test/redeem-rollback.test.js` 단위 테스트 필수).

### 2.2 런타임 차단·OS 경계·영속화 (`P0-3`/`P0-4` 잔여, `N7`, `N8`, `N11`, `N12`, `N13`)

1. **Android Deep Lock 탈출 차단 (`BPR-DEEP-ANDROID`, `BPR-DEEP-ESCAPE`, `P0-4` 잔여, `N7`)**: `onInterrupt()`에서 `stop()`을 호출하지 않는다. `restoreByUser()`의 Deep Lock 보호 조건은 `connected`에 묶지 않고 저장된 Deep Lock 상태를 기준으로 판정한다. `stopPlaceMonitoring()`은 장소 확인·장소 세션만 정리하며 `stopInternal()`을 호출하지 않는다.
2. **장소 세션 복구 정합성 (`N8`)**: 프로세스 종료·재부팅 후 장소 세션을 복구할 때 `placeSession = true`, `activePlaceRuleId`, `PlaceMonitor`를 함께 되살리거나 위치 확인이 불가능하면 세션을 폐기해 시간 차단으로 변질되지 않게 한다.
3. **iOS 일일 한도 대기열·조기 시작 보정 (`BPR-EXT-LOCK`, `BPR-EXT-EVENT`, `P0-3` 잔여, `N11`)**: 확장 쓰기 잠금이 재시도 후에도 실패하면 임계 이벤트를 App Group 대기열에 기록하고 다음 `accessRuntime`/`reconcile`에서 반영한다. 자동 시작 일정의 `intervalDidStart`가 최대 60초 일찍 들어와도 `isScheduleActive(now + 60)`으로 판정해 당일 차단을 놓치지 않는다.
4. **오버레이 실패·벽시계 조작 방어 (`N12`, `N13`)**: Android 오버레이 `addView` 1회 실패로 `FocusController.stop()`을 불러 Deep Lock을 지우지 않는다. 세션 영속화는 벽시계와 함께 `elapsedRealtime`·`BOOT_COUNT`를 기록하고 저장 결과를 확인한다.
5. **확장 엔타이틀먼트 패리티 (`BPR-ENT`)**: `group.com.exchip.roomdns`를 쓰는 모든 iOS 확장 타깃 `.entitlements`에 동일 그룹을 선언한다.

### 2.3 가격 구조·정직한 플랫폼 표기·ASO·웹 (`Part 4`, `N10`, `부록 B`)

1. **가격 구조 원칙 (연간 우선 + 평생가 3배 정합)**:
   - Offzone Pro 기준가는 **월간 `$4.99/mo`**, **연간 `$29.99/yr`**(약 `$2.50/mo`, 50% 절약 — 기본 추천 플랜), **평생 `$89.99`**(연간의 3.0배, 1회 결제)로 전 채널(`docs/`, `store/aso/`, `APP_METADATA.json`, `PRODUCT.md`, `README.md`, `ORCHESTRATOR.md`)을 일치시킨다.
   - 스토어 프로모션 문구와 짧은 설명은 평생가 대신 **연간 `$29.99/yr` (50% 절약) + 14일 무카드 무료 + 영구 무료 바닥선**을 앞세운다.
2. **정직한 플랫폼 차이 표기 (`BPR-CLAIM-PARITY`, `N10`)**:
   - 앱 삭제 방지(`denyAppRemoval`)는 **iOS 전용** 기능으로만 명시한다. Android 리소스·Google Play ASO 10개 로케일에서는 삭제 방지 표현 0건을 유지한다.
   - 150 m 장소 규칙은 iOS 다중 슬롯, **Android 동시 1개 활성 장소 구역(`1 active 150 m place zone`)**으로 정직하게 적는다.
   - `APP_METADATA.json`의 `subscription_offer` 상태는 실제 `RoomDNS/Info.plist`(`RoomProOfferReady = true`)와 일치시킨다.
3. **Day 15+ 다운그레이드 일관성 (`BPR-DOWNGRADE`, `N9`, `N17`)**: 만료 전환 시 양 플랫폼 모두 무료 바닥선(Flexible 규칙 1개·7일 요약·무료 복구)을 넘는 규칙을 일시정지 상태로 전환하고 결제 복구 시 복원한다.
4. **웹 반응형·카피 위생**: 좁은 뷰포트(`<= 640px`, 500px 포함)에서 헤더 로고 여백과 내비게이션 줄바꿈을 유지해 링크 잘림을 방지한다. 가격 페이지 H1에 버전·SEO 키워드를 나열하지 않고 3개 플랜 카드(연간 추천 강조, 평생 3× 연간 비교)와 무료 바닥선 행을 함께 제시한다.

### 2.4 UI·모션·120fps·AI 슬롭 금지 (`BPR-FPS`, `BPR-SLOP`, `BPR-120FPS`, `N16`)

1. **120fps 문서·plist 일치 (`BPR-FPS`, `BPR-120FPS`, `N16`)**: 30fps `TimelineView` 하드캡을 금지하고, 문서가 `120fps`를 표기하는 한 `RoomDNS/Info.plist`에 `CADisableMinimumFrameDurationOnPhone = <true/>`를 유지한다.
2. **GPU 드로우 격리 & Reduce Motion**: 연속 애니메이션은 `Canvas` / `graphicsLayer {}` / `drawBehind {}`에 격리하고, 백그라운드에서 반복 모션을 즉시 정지하며, Android `LocalMotion`은 `ContentObserver`로 실시간 반영한다.
3. **AI 슬롭 금지 (`BPR-SLOP`)**: `ProShimmer`/`proShimmer`/`.shimmer(` 무한 CTA 광택, `pro_eyebrow`, 버전 아이브로우, 홈 하단 `Send feedback` 배치를 금지한다.

### 2.5 앱별 24시간 카운트 제한 (`BPR-OPEN-COUNT`)

1. **24시간 롤링 윈도우·앱별 개별 한도**: 자정 일괄 초기화 대신 최근 24시간(`86,400`초 / `86,400,000`ms) 롤링 타임스탬프를 유지해 앱별 한도(`perAppOpenLimits`, 1–50회/24h)를 판정한다. 만료된 타임스탬프만 창 밖으로 제거한다.
2. **시계 역행 차단 (`maxObserved`)**: 벽시계를 과거로 돌려 24시간 창이나 누적 횟수를 초기화하지 못하도록 최고 관측 시각(`maxObserved`)을 영속 기록한다. 현재 시각이 `maxObserved`보다 이전이면 `maxObserved`를 기준 시각으로 사용한다.
3. **강제종료·재부팅 보존**: iOS는 App Group(`group.com.exchip.roomdns`) 저장소에, Android는 `OpenCountTracker.kt`의 동기 `.commit()`으로 카운트 이력과 `maxObserved`를 즉시 기록해 강제종료나 재부팅 뒤에도 누적 횟수가 사라지지 않게 한다.
4. **활성 Schedule·Deep Lock 비우회 (`strictlyBlocked`)**: 카운트 제한 대상 앱이 동시에 활성 시간표·일일 시간 제한·Deep Lock에 걸려 있으면 `strictlyBlocked`로 판정해 열기 패스를 허용하지 않는다. 카운트 패스로 최강 잠금 우선순위(`Deep Lock > 45s delay > Flexible`)를 낮추지 않는다.
5. **iOS `warningTime` 자동 재잠금**: Apple `DeviceActivitySchedule`의 최소 15분 제약 때문에 1회 열기 패스를 허용할 때 `OpenCountShared.swift`에서 `warningTime`을 써서 짧은 허용 구간 뒤 자동으로 쉴드를 다시 걸고 `ShieldActionExtension`·`ShieldConfigurationExtension`과 연동한다.
6. **Android IME 무시·3초 바운스 디바운스**: `FocusAccessibilityService`가 `OpenCountTracker.kt`로 포그라운드 진입을 실시간 집계하되 키보드(IME) 패키지를 제외하고 3초 바운스 디바운스를 적용해 알림 창·키보드 팝업·짧은 앱 전환으로 인한 이중 카운트를 막는다.

### 2.6 앱별 24시간 실행 횟수 제한 실시간 싱크·즉시 재잠금 (`BPR-OPEN-COUNT-SYNC`)

1. **Android 자사 앱 복귀·화면 꺼짐·창 전환 즉시 확정**: `OpenCountTracker.isTransientOverlay`가 `ownPackageName`을 임시 오버레이로 무시하면 제한 앱에서 Offzone으로 돌아와도 이탈이 기록되지 않아 재진입 집계와 홈 상태 표시가 어긋난다. `isTransientOverlay`에서 `ownPackageName`을 빼고, `onOwnAppForegrounded`와 `onScreenOff`로 Offzone 복귀·홈 런처·화면 꺼짐 시 0ms 즉시 이탈을 확정한다.
2. **Android 창 전환 감지 및 원장 폴백**: `focus_accessibility.xml`에 `typeWindowsChanged`를 선언하고 `FocusAccessibilityService`가 `TYPE_WINDOWS_CHANGED`와 `ACTION_SCREEN_OFF`→`onScreenOff`를 처리한다. 메모리 캐시(`activeOpenLimitBlocks`)가 비어도 `FocusController.blockingMatchFor`가 `OpenCountTracker` 잠금 스냅샷(`openCountLockMatchFor` 등)을 폴백 조회해 서비스 재시작 직후 잠금 누락을 막는다.
3. **iOS 네이티브 토큰 매칭·임계치 재잠금·실시간 UI 갱신**: `OpenCountShared.swift`가 문자열 키에만 의존하지 않고 네이티브 `ApplicationToken`/`ActivityCategoryToken` 집합(`coveredTokens`, `coveredCategories`)과 `DeviceActivityEvent` 패스 임계치 모니터링을 함께 관리한다. `DeviceActivityMonitorExtension.eventDidReachThreshold`가 임계치 도달 시 오픈 카운트 패스를 재잠금하고, 앱이 포그라운드로 돌아올 때 `reapplyActivePassesOnAppForeground`를 즉시 호출하며 `@Published openCountRevision`으로 UI를 바로 갱신한다.
4. **신규 규칙 저장 시 자동 활성화 및 Cooldown 비우회**: Android `MainActivity.kt`의 `onSaved`와 iOS `ContentView.swift`의 `saveAndFinish`에서 새 규칙을 자동 활성화(`enableRule` / `onRuleSaved`)하되, 활성 실딩 중인 45초 대기(`.cooldown`) 규칙을 편집·저장할 때는 즉시 적용하지 않고 45초 해제 확인 시트를 거친다. Android `CooldownReleaseDialog`의 `LaunchedEffect`는 `activeRuleSessions`뿐 아니라 `FocusController.isOpenLimitRuleLocked`를 함께 확인해 잠긴 `OPEN_LIMIT + COOLDOWN` 규칙에서 다이얼로그가 1프레임 만에 닫히지 않게 한다.
5. **iOS 카테고리 실드 액션 패스 처리**: `ShieldActionExtension.swift`의 `handle(action:for category: ActivityCategoryToken)`도 개별 앱 핸들러와 동일하게 `OpenCountLedger`로 패스를 차감하고 `applicationCategories = .specific(categories, except:)` 예외를 반영한다.

### 2.7 빠른 집중(Quick Focus) 셋팅 UI 제거 고정 (`BPR-NO-QUICK-FOCUS-SETUP`)

1. **규칙 중심 Focus 홈 유지**: v3.1.1에서 Focus 탭과 온보딩의 15·25·50·90분 빠른 집중 타이머·뽀모도로 셋팅 UI를 제거하고 규칙 중심(일정·일일 시간·앱별 24시간 실행 횟수 제한)으로 화면을 단순화했다.
2. **코드 잔재 0건 검증**: iOS `RoomDNS/App/ContentView.swift`에서 `compactFocusControls`, `QuickFocusView`, `quickFocusPresented`, `startQuick25FromOnboarding`, `onboarding_start_25_now`를, Android `MainActivity.kt`에서 `enum class LauncherMode`, `var quickSelected`, `LockModeCompactPill`, `onStart25MinNow`를 모두 0건으로 고정해 병합이나 리팩터링 중 구 UI가 되살아나지 않게 막는다.

### 2.8 Apple App Store 심사 메타데이터·스크린샷 정책 고정 (`BPR-APPLE-METADATA`)

1. **타 플랫폼 언급 금지 (Guideline 2.3.10)**: `store/aso/listings.json`의 `apple_app_store` 10개 로케일 전 필드(`name`, `subtitle`, `keywords`, `promotional_text`, `description`, `whats_new`)와 `APP_STORE_ASO.md`에 `Android` 등 타 OS 언급을 0건으로 유지한다.
2. **가격·무료·할인 메타데이터/스크린샷 금지 (Guideline 2.3.7)**: Apple `name`, `subtitle`, `promotional_text`, `keywords` 및 업로드되는 모든 App Store 스크린샷에 가격(`$`·통화 기호), `%` 할인, `free`/`무료`/`trial`/`체험` 문구와 페이월 화면을 넣지 않는다(구독 요금·갱신 안내는 Guideline 3.1.2에 따라 `description` 하단에만 표기한다).

### 2.9 Google Play 스토어 메타데이터·스크린샷 정책 고정 (`BPR-PLAY-METADATA`)

1. **간단한 설명 특수문자·가격/프로모션 키워드 금지**: `store/aso/listings.json` `google_play` 10개 로케일 `short_description`과 `GOOGLE_PLAY_ASO.md`에는 특수문자(`&`, `·`, `・`, `/`, `()`, `-`, `$`, `%` 등)와 가격·무료·할인·체험 키워드를 0건으로 유지해 Google Play 프로모션 가이드라인 경고를 막는다.
2. **현지화 스크린샷 동기화**: Google Play 기본 언어(`en-US`) 스크린샷을 갱신할 때 7개 비기본 로케일(`ko-KR`, `ja-JP`, `zh-CN`, `zh-TW`, `fr-FR`, `pt-BR`, `it-IT`)에 구버전 스크린샷이 남지 않도록 함께 정리해 10개 언어 전체가 최신 3.1.1 스크린샷(가격·무료·제거된 빠른 집중 UI 0건)을 노출하게 유지한다.

### 2.10 실기기 실행 횟수 차감·재잠금 무결성 (`BPR-OPEN-COUNT-ROBUST`)

1. **iOS 읽기 전용 확장 락프리 + `UserDefaults` 이중 저장**: `ShieldConfigurationExtension`은 쓰기가 막힌 샌드박스에서 동작하므로 `OpenCountLedger.status(..., allowWrite: false)`가 `open(..., O_CREAT | O_RDWR)`나 `flock`을 호출하지 않고 `UserDefaults(suiteName:)`(`PropertyListEncoder`)와 컨테이너 파일을 락프리로 읽어 최신 `revision`을 선택한다. 쓰기 경로(`consumeOpenPass`, `syncSnapshot`, `reapply*`)도 `flock`이 실패하면 `UserDefaults`로 폴백해 실행 차감이 유실되지 않게 막는다.
2. **iOS `.none` 응답·95초 유예·카테고리 폴백**: `ShieldActionExtension`은 패스 승인·언실드 뒤 `.defer` 대신 `.none`을 반환해 실드를 해제하고, `DeviceActivityMonitorExtension`은 95초 coalescing 유예를 적용하며, 개별 앱 토큰 관측이 없는 카테고리 규칙도 `categoryPassKey`로 횟수를 차감·재잠금한다.
3. **Android `UsageStatsManager` 백필·제스처 내비게이션 폴백·접근성 자가 종료 금지**: `OpenCountTracker`가 규칙 활성화 시각(`armedAtByRuleId`) 이후의 `UsageEvents.Event.ACTIVITY_RESUMED`만 3초 바운스 디바운스·±4초 중복 제거로 백필하고, `FocusAccessibilityService`는 제스처 홈 전환 시 `isActive`/`isFocused`가 빈 `TYPE_APPLICATION` 창에서도 최상위 레이어 폴백(`selectForegroundCandidate`)과 1.5초 ticker 폴링으로 이탈·재진입을 놓치지 않는다. `onServiceConnected()`는 `disclosure` 미설정만으로 `disableSelf()`를 호출해 서비스를 스스로 끄지 않으며, `AccessibilityHealth`가 미설정(`NOT_ENABLED`)과 OS·OEM 중단(`INTERRUPTED_BY_OS`)을 구분해 Focus·Rules·Settings에 복구 경로를 안내한다.

### 2.11 3개 메인 탭 당겨서 새로고침 (`BPR-PULL-TO-REFRESH`)

1. **iOS 전 탭 `.refreshable` + 강제 바운스**: `ContentView.swift`의 Focus·Rules·Insights 3개 탭에 `.refreshable { await performPullToRefresh() }`를 연결하고, 짧은 화면에서도 아래로 당길 수 있도록 Focus·Insights `ScrollView`에 `.scrollBounceBehavior(.always)`를 적용한다.
2. **Android 전 탭 Material 3 `PullToRefreshBox`**: `MainActivity.kt`의 Focus·Rules·Insights 3개 탭 `LazyColumn`을 `PullToRefreshBox`로 감싸 `FocusController.refreshAllNow(context)`(`UsageStatsManager` 실행 횟수 백필 + 일일 사용량 강제 재측정 + 규칙 재조정 + 인사이트/계정 갱신)를 햅틱과 함께 실행한다.

### 2.12 스위스 미니멀 · 16비트 픽셀 고양이 집 · 런치 중복 방지 (`BPR-PIXEL-ROOM`)

1. **스위스 스튜디오 미니멀 팔레트 고정**: iOS `ContentView.swift`와 Android `OffzoneTheme.kt`는 `#F6F7F8`/`#101214` 캔버스와 `#FFFFFF`/`#181B20` 서피스, `#10B981` 포인트·`#E11D48` 잠금 체계를 유지하며 구 버터(`#F7F0C7`) 색이 되돌아오지 않게 막는다.
2. **16비트 픽셀 룸 정수 렌더링 및 멱등 크레딧 원장**: 양 플랫폼 Focus 탭 상단에 `NookPixelRoomView`를 배치하고 모든 픽셀 스프라이트를 최근접 이웃(`.interpolation(.none)` / `FilterQuality.None`)으로 그린다. `RoomHabitatStore`는 256키 멱등 적립과 하루 3회 쿨다운 저항 보상을 적용하며 해금한 가구를 절대 회수하지 않는다.
3. **Android One UI 런치 중복 카운트 차단**: `OpenCountTracker.kt`에 `LAUNCH_SETTLE_MS`(2.5초) 런치 안정화 가드와 연속 방문 구간 단위 `UsageStatsManager` 중복 제거를 유지해 삼성 One UI 홈/폴더 런처 전환 플리커로 1회 실행이 2회로 집계되지 않게 막는다.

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
xcodebuild test -project RoomDNS.xcodeproj -scheme RoomDNS -destination 'platform=iOS Simulator,name=iPhone 17'
cd android && ./gradlew :app:testDebugUnitTest :app:lintDebug
npm test --prefix functions
```

**실기기 출시 게이트**: 서명된 실기기에서 6종 로그인(iOS·Android × Apple·Google·이메일), 실제 결제·복원, 14일 만료 후 재진입(3갈래 결과 표시), Deep Lock 프로세스·재부팅·접근성 토글 생존성, Screen Time / Accessibility 차단·무료 복구를 확인하고 기록을 남긴다. 기록이 없으면 `APP_METADATA.json`에 검증 완료로 표기하지 않는다.
