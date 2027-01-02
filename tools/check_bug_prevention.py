#!/usr/bin/env python3
"""
Offzone Permanent Bug Prevention & Persona State-Machine CI Checker.

Enforces 27 static code, resource, entitlement, and docs invariants:
  - BPR-01 .. BPR-13   (auth, offline cache, timeouts, strictest lock, paywall UX,
                        Free Forever floor, expiry guidance, 3-branch sign-in result,
                        docs version/links/pricing, 10-locale paywall copy)
  - BPR-ENT            (iOS extension App Group entitlements parity)
  - BPR-FPS            (no 30fps TimelineView hard cap in RoomDNS/)
  - BPR-SLOP           (no ProShimmer/proShimmer/.shimmer CTA slop or pro_eyebrow abuse)
  - BPR-DEEP-ANDROID   (FocusAccessibilityService.onInterrupt must not call FocusController.stop)
  - BPR-EXT-LOCK       (DeviceActivityMonitorExtension / RestrictionState must not blindly clearRestrictions on transient lock failure)
  - BPR-DEEP-ESCAPE    (Android restoreByUser Deep Lock guard must not depend on connected; stopPlaceMonitoring must not call stopInternal)
  - BPR-CLAIM-PARITY   (Android string resources must not claim uninstall protection without implementation)
  - BPR-DOWNGRADE      (Both iOS & Android pause rules beyond Free Forever floor on access expiry)
  - BPR-OUTCOME-FAIL   (RC failure paths on iOS & Android must not misclassify as SIGNED_IN_NO_PRO / .signedInNoPro)
  - BPR-EXT-EVENT      (iOS RestrictionState extension write failure must queue daily threshold events for next reconcile)
  - BPR-120FPS         (If docs claim 120fps, RoomDNS/Info.plist must enable CADisableMinimumFrameDurationOnPhone)
  - BPR-OPEN-COUNT     (Per-App 24h Open-Count Limit: openLimit/OPEN_LIMIT, rolling 24h window, perAppOpenLimits, monotonic maxObserved clock guard, iOS strictlyBlocked/warningTime/Shield wiring, Android 3s debounce/IME ignore/.commit() persistence)
  - BPR-OPEN-COUNT-SYNC (Per-App 24h Open-Count real-time sync, immediate relock, foreground/screen-off exits, native token matching, and auto-enable on rule save across iOS & Android)
  - BPR-NO-QUICK-FOCUS-SETUP (Removed Quick Focus / Pomodoro 15-90m setup UI must have zero remnants in iOS ContentView.swift and Android MainActivity.kt)

Persona scores are calculated strictly from linked static BPR pass ratios (85%)
plus automated test-suite presence (15%) — zero hardcoded score constants.
Real-device UX, visual QA, and WTP scores must come from external audits, XCUITest,
and Android instrumented tests.

Usage:
  python3 tools/check_bug_prevention.py
  python3 tools/check_bug_prevention.py --strict --json-out /tmp/bpr_report.json
  python3 tools/check_bug_prevention.py --docs-only
"""
from __future__ import annotations

import argparse
import json
import plistlib
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path
from typing import Dict, List, Optional, Tuple
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parent.parent

SCORE_DISCLAIMER = (
    "코드 정적 불변식 통과 비율(85%) + 자동 테스트 존재 비율(15%) 기반 점수입니다. "
    "실기기 UX·시각 QA·WTP 점수는 외부 감사/XCUITest/계측 테스트 결과를 참조하세요."
)


def read(rel: str) -> str:
    p = ROOT / rel
    if not p.is_file():
        return ""
    return p.read_text(encoding="utf-8", errors="replace")


def has_regex(rel: str, pattern: str, flags: int = 0) -> bool:
    return re.search(pattern, read(rel), flags) is not None


def line_of(rel: str, pattern: str, flags: int = 0) -> Optional[int]:
    text = read(rel)
    m = re.search(pattern, text, flags)
    if not m:
        return None
    return text.count("\n", 0, m.start()) + 1


def extract_brace_block(text: str, start_pattern: str, flags: int = 0) -> Optional[str]:
    """Extract the full `{ ... }` body following the first match of start_pattern."""
    m = re.search(start_pattern, text, flags)
    if not m:
        return None
    open_idx = text.find("{", m.end() - 1)
    if open_idx == -1:
        return None
    depth = 0
    in_str: Optional[str] = None
    escaped = False
    i = open_idx
    n = len(text)
    while i < n:
        ch = text[i]
        if in_str:
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == in_str:
                in_str = None
        else:
            if ch == "/" and i + 1 < n and text[i + 1] == "/":
                nl = text.find("\n", i)
                i = n if nl == -1 else nl
                continue
            if ch == "/" and i + 1 < n and text[i + 1] == "*":
                end_c = text.find("*/", i + 2)
                i = n if end_c == -1 else end_c + 2
                continue
            if ch in ('"', "'"):
                in_str = ch
            elif ch == "{":
                depth += 1
            elif ch == "}":
                depth -= 1
                if depth == 0:
                    return text[m.start():i + 1]
        i += 1
    return None


def extract_kotlin_func(text: str, name: str) -> Optional[str]:
    """Extract a Kotlin function body whether block (`{ ... }`) or expression (`= ...`)."""
    head_re = re.compile(rf"\bfun\s+{re.escape(name)}\s*\(")
    m = head_re.search(text)
    if not m:
        return None
    # Walk balanced parentheses so default values like `emptySet()` do not truncate the signature.
    paren_depth = 0
    i = m.end() - 1
    while i < len(text):
        ch = text[i]
        if ch == "(":
            paren_depth += 1
        elif ch == ")":
            paren_depth -= 1
            if paren_depth == 0:
                i += 1
                break
        i += 1
    if paren_depth != 0:
        return None
    ret_m = re.match(r"(?:\s*:\s*[^={\n]+)?\s*([={])", text[i:])
    if not ret_m:
        return None
    body_start = i + ret_m.start(1)
    if ret_m.group(1) == "{":
        return extract_brace_block(text[m.start():], rf"\bfun\s+{re.escape(name)}\s*\(")
    rest = text[body_start:]
    end_m = re.search(
        r"\n\s*\n|\n\s*(?:@\w+|(?:private|internal|public|override|suspend|inline)\s+)?fun\s+|\n\s*\}",
        rest,
    )
    end_idx = body_start + (end_m.start() if end_m else len(rest))
    return text[m.start():end_idx]


@dataclass
class InvariantResult:
    rule_id: str
    title: str
    platform: str
    passed: bool
    evidence: str
    persona_impact: List[str]


@dataclass
class Transition:
    step: str
    state_from: str
    action: str
    state_to: str
    platform: str
    outcome: str  # PASS | FRICTION | FAIL
    taps: int = 1
    note: str = ""


@dataclass
class PersonaReport:
    persona_id: str
    name: str
    summary: str
    transitions: List[Transition] = field(default_factory=list)
    scores: Dict[str, int] = field(default_factory=dict)
    dimension_breakdown: Dict[str, Dict[str, object]] = field(default_factory=dict)
    blockers: List[str] = field(default_factory=list)
    improvements: List[str] = field(default_factory=list)

    @property
    def avg_score(self) -> float:
        return round(sum(self.scores.values()) / len(self.scores), 1) if self.scores else 0.0

    @property
    def passed(self) -> bool:
        return all(v >= 85 for v in self.scores.values()) and not self.blockers


def check_docs_local_links() -> List[str]:
    """Verify all relative local links and assets inside docs/**/*.html resolve on disk."""
    docs_root = ROOT / "docs"
    broken: List[str] = []
    attr_re = re.compile(r"""(?:href|src)\s*=\s*["']([^"']+)["']""", re.I)

    for html_path in sorted(docs_root.rglob("*.html")):
        txt = html_path.read_text(encoding="utf-8", errors="replace")
        for m in attr_re.finditer(txt):
            raw = m.group(1).strip()
            if not raw or raw.startswith(("#", "http://", "https://", "mailto:", "tel:", "javascript:", "data:")):
                continue
            path_part = urlsplit(raw).path
            if not path_part:
                continue
            if path_part.startswith("/"):
                target = docs_root / path_part.lstrip("/")
            else:
                target = (html_path.parent / path_part).resolve()
            exists = target.is_file() or (target.is_dir() and (target / "index.html").is_file())
            if not exists:
                broken.append(f"{html_path.relative_to(ROOT)} -> {raw}")
    return broken


def detect_test_presence() -> Dict[str, bool]:
    """Inspect real automated test suites present in the repository."""
    pbxproj = read("RoomDNS.xcodeproj/project.pbxproj")
    ios_unit_files = list((ROOT / "RoomDNSTests").glob("*Tests.swift"))
    ios_ui_files = list((ROOT / "RoomDNSUITests").glob("*Tests.swift"))
    and_unit_files = list((ROOT / "android/app/src/test").rglob("*Test.kt"))
    and_ui_files = list((ROOT / "android/app/src/androidTest").rglob("*Test.kt"))
    fn_test_files = list((ROOT / "functions").glob("*.test.js")) + list((ROOT / "functions/test").glob("*.test.js"))
    return {
        "ios_unit": len(ios_unit_files) >= 3,
        "ios_ui": ("ui-testing" in pbxproj) and len(ios_ui_files) >= 1,
        "android_unit": len(and_unit_files) >= 3,
        "android_ui": len(and_ui_files) >= 5,
        "functions_unit": len(fn_test_files) >= 3,
    }


def check_invariants() -> List[InvariantResult]:
    ios_account = "RoomDNS/App/AccountStore.swift"
    ios_account_views = "RoomDNS/App/AccountViews.swift"
    ios_paywall = "RoomDNS/App/ProPaywallView.swift"
    ios_content = "RoomDNS/App/ContentView.swift"
    ios_model = "RoomDNS/App/AppModel.swift"
    ios_onboarding = "RoomDNS/App/OnboardingProfile.swift"
    ios_restriction = "RoomDNS/Shared/RestrictionState.swift"
    ios_open_count = "RoomDNS/Shared/OpenCountShared.swift"
    ios_monitor = "Extensions/DeviceActivityMonitor/DeviceActivityMonitorExtension.swift"
    ios_shield_action = "Extensions/ShieldAction/ShieldActionExtension.swift"
    ios_shield_config = "Extensions/ShieldConfiguration/ShieldConfigurationExtension.swift"
    ios_info_plist = "RoomDNS/Info.plist"
    and_account = "android/app/src/main/java/com/exchip/offzone/AccountStore.kt"
    and_account_screen = "android/app/src/main/java/com/exchip/offzone/AccountScreen.kt"
    and_paywall = "android/app/src/main/java/com/exchip/offzone/ProPaywallScreen.kt"
    and_main = "android/app/src/main/java/com/exchip/offzone/MainActivity.kt"
    and_fc = "android/app/src/main/java/com/exchip/offzone/FocusController.kt"
    and_fas = "android/app/src/main/java/com/exchip/offzone/FocusAccessibilityService.kt"
    and_rule_policy = "android/app/src/main/java/com/exchip/offzone/RulePolicy.kt"
    and_open_count = "android/app/src/main/java/com/exchip/offzone/OpenCountTracker.kt"
    and_gate = "android/app/src/main/java/com/exchip/offzone/ProAccessGate.kt"
    ios_strings_en = "RoomDNS/en.lproj/Localizable.strings"
    and_strings_en = "android/app/src/main/res/values/journal_strings.xml"

    results: List[InvariantResult] = []

    # BPR-01: Cached entitlement hydration / offline fallback without stale clock skew
    ios_hydrate = (
        has_regex(ios_account, r"func hydrateInitialIdentity")
        and has_regex(ios_account, r"cachedCustomerInfo")
        and has_regex(ios_account, r"isCached\s*:")
    )
    and_hydrate = has_regex(and_account, r"CACHE_ONLY|hydrateInitial|cachedCustomerInfo|getCachedCustomerInfo")
    results.append(InvariantResult(
        "BPR-01",
        "Returning paid/Lifetime users must preserve cached entitlement offline without clock-offset skew",
        "iOS/Android",
        ios_hydrate and and_hydrate,
        f"iOS hydrate+cached+isCachedGuard={ios_hydrate} ({ios_account}:{line_of(ios_account, r'func hydrateInitialIdentity')}); "
        f"Android cache fallback={and_hydrate} ({and_account}:{line_of(and_account, r'CACHE_ONLY|hydrateInitial|cachedCustomerInfo')})",
        ["P1", "P5"],
    ))

    # BPR-02: Feedback submission must enforce a bounded timeout offline (scoped to submitFeedback)
    ios_fb_timeout = has_regex(ios_account, r"func submitFeedback[\s\S]{0,2600}Task\.sleep\(for: \.seconds\(12\)\)")
    and_fb_block = re.search(r"suspend fun submitFeedback[\s\S]{0,2600}", read(and_account))
    and_fb_timeout = bool(
        and_fb_block and re.search(r"withTimeout|withTimeoutOrNull|TimeoutException", and_fb_block.group(0))
    )
    results.append(InvariantResult(
        "BPR-02",
        "In-app feedback submission must enforce a bounded timeout offline",
        "iOS/Android",
        ios_fb_timeout and and_fb_timeout,
        f"iOS submitFeedback 12s timeout={ios_fb_timeout} ({ios_account}:{line_of(ios_account, r'func submitFeedback')}); "
        f"Android submitFeedback timeout={and_fb_timeout} ({and_account}:{line_of(and_account, r'suspend fun submitFeedback')})",
        ["P4", "P5"],
    ))

    # BPR-03: Strictest lock precedence (Deep Lock > 45s delay > Flexible) in both engine and UI
    ios_ui_strict = has_regex(ios_model, r"modes\.max \{ \$0\.precedenceRank < \$1\.precedenceRank \}")
    and_ui_all_bug = has_regex(and_main, r"activeRuleSessions\.values\.all \{ it\.lockMode == FocusLockMode\.DEEP_LOCK \}")
    and_restore_body = extract_brace_block(read(and_fc), r"fun restoreByUser\s*\(") or ""
    and_restore_msg_bug = bool(
        and_restore_body
        and re.search(r"if \(!changed\) return false[\s\S]{0,1200}message = R\.string\.access_restored", and_restore_body)
        and not re.search(r"hasDeepLock|deepLockRemaining|partial", and_restore_body, re.I)
    )
    results.append(InvariantResult(
        "BPR-03",
        "UI Deep Lock indicator and restore message must use strictest-wins precedence across concurrent rules",
        "iOS/Android",
        ios_ui_strict and (not and_ui_all_bug) and (not and_restore_msg_bug),
        f"iOS strictest-wins={ios_ui_strict} ({ios_model}:{line_of(ios_model, r'modes\.max')}); "
        f"Android isHeroLocked uses .all={and_ui_all_bug} ({and_main}:{line_of(and_main, r'fun isHeroLocked')}); "
        f"Android restoreByUser unconditional access_restored={and_restore_msg_bug} ({and_fc}:{line_of(and_fc, r'fun restoreByUser')})",
        ["P3", "P4"],
    ))

    # BPR-04: Unavailable paywall fallback CTA must be Retry (never Subscribe) & loading must not lock sign-in/restore
    ios_retry_label = has_regex(ios_paywall, r'Button\("Try again"\)')
    ios_busy_bug = has_regex(ios_paywall, r"PaywallSecondaryActions\([\s\S]{0,200}busy:\s*true")
    and_subscribe_on_unavail = has_regex(
        and_paywall,
        r"private fun PaywallUnavailable[\s\S]{0,2000}store\.loadOfferings\(\)[\s\S]{0,300}R\.string\.account_subscribe",
    )
    results.append(InvariantResult(
        "BPR-04",
        "Unavailable paywall fallback must label reload CTA as retry (not Subscribe) and keep sign-in/restore interactive",
        "iOS/Android",
        ios_retry_label and (not ios_busy_bug) and (not and_subscribe_on_unavail),
        f"iOS Try again={ios_retry_label}, busy:true bug={ios_busy_bug}; "
        f"Android PaywallUnavailable uses account_subscribe={and_subscribe_on_unavail} "
        f"({and_paywall}:{line_of(and_paywall, r'private fun PaywallUnavailable')})",
        ["P1", "P5"],
    ))

    # BPR-05: Password field must NOT be wiped before auth result succeeds
    ios_pw_wipe = has_regex(ios_account_views, r'password = ""; confirmation = ""\s*\n\s*if succeeded')
    and_pw_wipe = has_regex(and_account_screen, r'store\.signIn\(email, password\)\s*\n\s*onPassword\(""\)')
    results.append(InvariantResult(
        "BPR-05",
        "Auth forms must preserve password input when sign-in/sign-up fails",
        "iOS/Android",
        (not ios_pw_wipe) and (not and_pw_wipe),
        f"iOS unconditional wipe={ios_pw_wipe} ({ios_account_views}:{line_of(ios_account_views, r'if succeeded')}); "
        f"Android unconditional wipe={and_pw_wipe} ({and_account_screen}:{line_of(and_account_screen, r'store\.signIn')})",
        ["P1"],
    ))

    # BPR-06: Welcome screen communicates concrete value (Deep Lock / 14-day free / no VPN)
    ios_welcome_block = read(ios_content)
    m_ios = re.search(r"private var welcomeScreen: some View \{([\s\S]{0,2200})", ios_welcome_block)
    ios_welcome_txt = m_ios.group(1) if m_ios else ""
    ios_en = read(ios_strings_en)
    and_en = read(and_strings_en)
    ios_welcome_key_vals = " ".join(
        m.group(1)
        for m in re.finditer(
            r'"(?:Make room for what matters\.|Choose when and where to block distractions\.|welcome_[^"]*)"\s*=\s*"((?:\\.|[^"\\])*)"\s*;',
            ios_en,
        )
    )
    ios_concrete_welcome = (
        any(tok in ios_welcome_txt.lower() for tok in ["14", "starter", "deep_lock", "ignore", "vpn", "welcome_hook", "welcome_chip", "welcome_headline"])
        or any(tok in ios_welcome_key_vals.lower() for tok in ["ignore limit", "deep lock", "14 days", "no vpn", "no card"])
    )
    and_onboard_detail = re.search(r'name="onboarding_detail"[^>]*>(.*?)</string>', and_en)
    and_concrete_welcome = bool(
        and_onboard_detail
        and any(tok in and_onboard_detail.group(1).lower() for tok in ["14", "free", "vpn", "deep lock", "ignore"])
    )
    results.append(InvariantResult(
        "BPR-06",
        "First-run Welcome screen must communicate concrete value (Deep Lock / no VPN / 14-day free no-card)",
        "iOS/Android",
        ios_concrete_welcome and and_concrete_welcome,
        f"iOS welcome concrete value={ios_concrete_welcome} ({ios_content}:{line_of(ios_content, r'private var welcomeScreen')}); "
        f"Android onboarding_detail='{and_onboard_detail.group(1) if and_onboard_detail else None}'",
        ["P2"],
    ))

    # BPR-07: Lifetime Pro parity on Account overview (must hide Manage subscription on both platforms)
    ios_life_check = has_regex(ios_account_views, r"showsManageSubscriptionOnOverview\(hasProAccess: Bool, isLifetimePro: Bool")
    and_life_check = has_regex(and_account_screen, r"isLifetimePro|pro_lifetime_sub|managementURL")
    results.append(InvariantResult(
        "BPR-07",
        "Lifetime Pro users must see Lifetime status rather than subscription management CTA on both platforms",
        "iOS/Android",
        ios_life_check and and_life_check,
        f"iOS Lifetime guard={ios_life_check} ({ios_account_views}:{line_of(ios_account_views, r'showsManageSubscriptionOnOverview')}); "
        f"Android AccountScreen Lifetime distinction={and_life_check} ({and_account_screen}:{line_of(and_account_screen, r'account_pro_active')})",
        ["P5"],
    ))

    # BPR-08: Always-free emergency Restore access stays reachable during active sessions
    ios_paywall_restore = has_regex(ios_content, r"showsPaywallRestoreAccess|safetyRelease")
    and_paywall_restore = has_regex(and_gate, r"fun showRestoreOverPaywall\(hasProAccess: Boolean, hasActiveSession: Boolean\)")
    results.append(InvariantResult(
        "BPR-08",
        "Emergency Restore access must stay reachable at $0 during active sessions even when trial expires",
        "iOS/Android",
        ios_paywall_restore and and_paywall_restore,
        f"iOS paywall restore={ios_paywall_restore} ({ios_content}:{line_of(ios_content, r'showsPaywallRestoreAccess|safetyRelease')}); "
        f"Android paywall restore={and_paywall_restore} ({and_gate}:{line_of(and_gate, r'fun showRestoreOverPaywall')})",
        ["P4", "P5"],
    ))

    # BPR-09: Automated UI test coverage exists on both platforms (XCUITest / androidTest)
    has_xcuitest = (ROOT / "RoomDNS.xcodeproj/project.pbxproj").read_text(encoding="utf-8", errors="replace").find("ui-testing") >= 0
    and_ui_tests = list((ROOT / "android/app/src/androidTest/java/com/exchip/offzone").glob("*Test.kt"))
    results.append(InvariantResult(
        "BPR-09",
        "Both platforms must maintain automated end-to-end UI tests (XCUITest and Android instrumented tests)",
        "iOS/Android",
        has_xcuitest and len(and_ui_tests) >= 5,
        f"iOS XCUITest target present={has_xcuitest}; Android instrumented test files={len(and_ui_tests)}",
        ["P1", "P2", "P3", "P4", "P5"],
    ))

    # BPR-10: All docs/ SoftwareApplication HTML pages report 3.1.3, 0 broken local links, and 0 stale Offzone $39.99 pricing
    docs_versions: Dict[str, str] = {}
    for p in sorted((ROOT / "docs").rglob("index.html")):
        txt = p.read_text(encoding="utf-8", errors="replace")
        m = re.search(r'"softwareVersion"\s*:\s*"([^"]+)"', txt)
        if m:
            docs_versions[str(p.relative_to(ROOT))] = m.group(1)
    stale_versions = {k: v for k, v in docs_versions.items() if v != "3.1.3"}
    broken_links = check_docs_local_links()
    stale_offzone_price_hits: List[str] = []
    for rel in ("docs/index.html", "docs/pricing/index.html", "docs/about/index.html", "docs/support/index.html", "docs/llms.txt", "docs/llms-full.txt", "APP_GRAPH.json"):
        if "39.99" in read(rel):
            stale_offzone_price_hits.append(rel)
    results.append(InvariantResult(
        "BPR-10",
        "All docs/ SoftwareApplication schemas must report 3.1.3 with zero broken local links and synced $89.99 Lifetime pricing",
        "Web",
        len(docs_versions) == 22 and not stale_versions and not broken_links and not stale_offzone_price_hits,
        f"checked={len(docs_versions)} schema pages, stale={stale_versions}, broken_local_links={len(broken_links)}, stale_39_99={stale_offzone_price_hits}",
        ["P2", "P5"],
    ))

    # BPR-11: Day 15+ expired Account overview CTA + 3-branch sign-in outcome feedback (Pro restored / Signed in without Pro / Error)
    ios_upgrade_hides_expired = has_regex(
        ios_account_views,
        r"static func showsUpgradeOnOverview[\s\S]{0,120}!hasProAccess && starterRemainingDays > 0",
    )
    ios_three_branch = has_regex(ios_account, r"signInOutcome|noActivePro|signedInWithoutPro|proRestored") or has_regex(
        ios_account_views, r"signedInWithoutPro|noActivePro|sign_in_no_pro|account_signed_in_no_pro"
    )
    and_three_branch = has_regex(and_account, r"signInOutcome|noActivePro|signedInWithoutPro|proRestored|lastAuthOutcome") or has_regex(
        and_account_screen, r"signedInWithoutPro|noActivePro|sign_in_no_pro|account_signed_in_no_pro"
    )
    results.append(InvariantResult(
        "BPR-11",
        "Day 15+ Account overview must offer direct Sign in / Plans CTA and explicit 3-branch sign-in feedback",
        "iOS/Android",
        (not ios_upgrade_hides_expired) and ios_three_branch and and_three_branch,
        f"iOS hidesExpiredCTA={ios_upgrade_hides_expired}, iOS 3-branch feedback={ios_three_branch}, "
        f"Android 3-branch feedback={and_three_branch}",
        ["P1"],
    ))

    # BPR-12: 14-day starter clock resilience + Day 15+ Free Forever Floor
    ios_starter_keychain = has_regex(ios_onboarding, r"Keychain|SecItem")
    ios_plans = "RoomDNS/App/ProPlans.swift"
    ios_free_floor = (
        has_regex(ios_plans, r"freeMaxActiveRules|freeQuickDurationMinutes|freeForever|FreeFloor")
        or has_regex(ios_content, r"freeMaxActiveRules|freeBasics|freeForever|FreeFloor|canUseProFeature")
    )
    and_free_floor = has_regex(and_gate, r"FREE_MAX_ACTIVE_RULES|FREE_SINGLE_DURATION_MINUTES|freeBasicsAccepted|freeForever|FreeFloor")
    results.append(InvariantResult(
        "BPR-12",
        "14-day starter anchor should survive reinstall (Keychain/server) and transition into Day 15+ Free Forever Floor",
        "iOS/Android",
        ios_starter_keychain and ios_free_floor and and_free_floor,
        f"iOS Keychain anchor={ios_starter_keychain}, iOS Free Forever Floor={ios_free_floor}, "
        f"Android Free Forever Floor={and_free_floor}",
        ["P1", "P5"],
    ))

    # BPR-13: Paywall benefit copy must reflect v3.1.1 (10 concurrent rules + 24h open-count limit present; no removed standalone 50/90 Quick Focus timer numbers)
    stale_paywall_locales: List[str] = []
    for p in sorted((ROOT / "RoomDNS").glob("*.lproj/Localizable.strings")):
        txt = p.read_text(encoding="utf-8", errors="replace")
        benefits = " ".join(
            m.group(1)
            for m in re.finditer(r'"pro_benefit_(?:plan|journal|review)"\s*=\s*"((?:\\.|[^"\\])*)"\s*;', txt)
        )
        has_10 = bool(re.search(r"(?<!\d)10(?!\d)", benefits))
        has_24 = bool(re.search(r"(?<!\d)24(?!\d)", benefits))
        has_removed_qf = bool(re.search(r"(?<!\d)(?:50|90)(?!\d)", benefits))
        if (not has_10) or (not has_24) or has_removed_qf:
            stale_paywall_locales.append(f"ios:{p.parent.name}")
    for p in sorted((ROOT / "android/app/src/main/res").glob("values*/pro_paywall.xml")):
        txt = p.read_text(encoding="utf-8", errors="replace")
        benefits = " ".join(
            m.group(1)
            for m in re.finditer(r'name="pro_benefit_(?:plan|journal|review)"[^>]*>([^<]*)<', txt)
        )
        has_10 = bool(re.search(r"(?<!\d)10(?!\d)", benefits))
        has_24 = bool(re.search(r"(?<!\d)24(?!\d)", benefits))
        has_removed_qf = bool(re.search(r"(?<!\d)(?:50|90)(?!\d)", benefits))
        if (not has_10) or (not has_24) or has_removed_qf:
            stale_paywall_locales.append(f"android:{p.parent.name}")
    results.append(InvariantResult(
        "BPR-13",
        "Paywall benefit copy must reflect v3.1.1 features (10 concurrent rules & 24h open-count present, no removed standalone 50/90 min Quick Focus across 20 locale files)",
        "iOS/Android",
        len(stale_paywall_locales) == 0,
        f"stale_count={len(stale_paywall_locales)}/20 locales ({stale_paywall_locales[:4]})",
        ["P1", "P2", "P5"],
    ))

    # BPR-ENT: Every iOS extension using UserDefaults(suiteName: "group.com.exchip.roomdns") must declare that App Group in its .entitlements
    missing_entitlements: List[str] = []
    checked_extensions = 0
    for ext_dir in sorted((ROOT / "Extensions").iterdir()):
        if not ext_dir.is_dir():
            continue
        swift_files = list(ext_dir.rglob("*.swift"))
        uses_group = any(
            ('group.com.exchip.roomdns' in f.read_text(encoding="utf-8", errors="replace")
             or 'UserDefaults(suiteName:' in f.read_text(encoding="utf-8", errors="replace")
             or 'SharedState' in f.read_text(encoding="utf-8", errors="replace"))
            for f in swift_files
        )
        if not uses_group:
            continue
        checked_extensions += 1
        ent_files = list(ext_dir.glob("*.entitlements"))
        if not ent_files:
            missing_entitlements.append(f"{ext_dir.name}:no-entitlements-file")
            continue
        for ent in ent_files:
            try:
                pl = plistlib.loads(ent.read_bytes())
                groups = pl.get("com.apple.security.application-groups", [])
                if "group.com.exchip.roomdns" not in groups:
                    missing_entitlements.append(str(ent.relative_to(ROOT)))
            except Exception as exc:
                missing_entitlements.append(f"{ent.relative_to(ROOT)}:parse-error:{exc}")
    results.append(InvariantResult(
        "BPR-ENT",
        "All iOS extension targets using group.com.exchip.roomdns must declare it in .entitlements",
        "iOS",
        checked_extensions > 0 and not missing_entitlements,
        f"checked_extensions={checked_extensions}, missing={missing_entitlements}",
        ["P3", "P4"],
    ))

    # BPR-FPS: Zero 30fps hard caps TimelineView(.animation(minimumInterval: 1 / 30 ...)) in RoomDNS/
    fps_hits: List[str] = []
    fps_re = re.compile(r"TimelineView\(\s*\.animation\(\s*minimumInterval\s*:\s*1(?:\.0)?\s*/\s*30(?:\.0)?")
    for p in sorted((ROOT / "RoomDNS").rglob("*.swift")):
        txt = p.read_text(encoding="utf-8", errors="replace")
        for m in fps_re.finditer(txt):
            ln = txt.count("\n", 0, m.start()) + 1
            fps_hits.append(f"{p.relative_to(ROOT)}:{ln}")
    results.append(InvariantResult(
        "BPR-FPS",
        "No 30fps TimelineView(.animation(minimumInterval: 1 / 30)) hard cap in RoomDNS/",
        "iOS",
        len(fps_hits) == 0,
        f"30fps_caps={len(fps_hits)} ({fps_hits[:6]})",
        ["P2", "P3"],
    ))

    # BPR-SLOP: Zero ProShimmer / proShimmer / Android .shimmer( CTA sweep and zero pro_eyebrow abuse
    slop_hits: List[str] = []
    ios_slop_re = re.compile(r"\b(ProShimmer|proShimmer|pro_eyebrow)\b")
    and_slop_re = re.compile(r"Modifier\.shimmer\b|\.shimmer\(|\bpro_eyebrow\b")
    for p in sorted((ROOT / "RoomDNS").rglob("*.swift")):
        txt = p.read_text(encoding="utf-8", errors="replace")
        for m in ios_slop_re.finditer(txt):
            ln = txt.count("\n", 0, m.start()) + 1
            slop_hits.append(f"{p.relative_to(ROOT)}:{ln}:{m.group(0)}")
    for p in sorted((ROOT / "android/app/src/main/java").rglob("*.kt")):
        txt = p.read_text(encoding="utf-8", errors="replace")
        for m in and_slop_re.finditer(txt):
            ln = txt.count("\n", 0, m.start()) + 1
            slop_hits.append(f"{p.relative_to(ROOT)}:{ln}:{m.group(0)}")
    results.append(InvariantResult(
        "BPR-SLOP",
        "No ProShimmer/proShimmer/.shimmer CTA slop or pro_eyebrow eyebrow abuse",
        "iOS/Android",
        len(slop_hits) == 0,
        f"slop_hits={len(slop_hits)} ({slop_hits[:6]})",
        ["P2", "P5"],
    ))

    # BPR-DEEP-ANDROID: FocusAccessibilityService.onInterrupt() must NOT call FocusController.stop()
    fas_txt = read(and_fas)
    on_interrupt = extract_brace_block(fas_txt, r"override fun onInterrupt\s*\(\s*\)") or ""
    interrupt_calls_stop = "FocusController.stop(" in on_interrupt
    results.append(InvariantResult(
        "BPR-DEEP-ANDROID",
        "FocusAccessibilityService.onInterrupt() must not call FocusController.stop()",
        "Android",
        bool(on_interrupt) and not interrupt_calls_stop,
        f"onInterrupt calls FocusController.stop={interrupt_calls_stop} ({and_fas}:{line_of(and_fas, r'override fun onInterrupt')})",
        ["P3", "P4"],
    ))

    # BPR-EXT-LOCK: DeviceActivityMonitorExtension & RestrictionState must not blindly clearRestrictions() in catch-all
    ext_lock_hits: List[str] = []
    bare_clear_re = re.compile(r"catch\s*\{\s*clearRestrictions\s*\(\s*\)\s*\}")
    for rel in (ios_monitor, ios_restriction):
        txt = read(rel)
        for m in bare_clear_re.finditer(txt):
            ln = txt.count("\n", 0, m.start()) + 1
            ext_lock_hits.append(f"{rel}:{ln}")
    results.append(InvariantResult(
        "BPR-EXT-LOCK",
        "DeviceActivityMonitorExtension and RestrictionState must not unconditionally clearRestrictions() on transient lock failure",
        "iOS",
        len(ext_lock_hits) == 0,
        f"unconditional_catch_clear={len(ext_lock_hits)} ({ext_lock_hits})",
        ["P3", "P4"],
    ))

    # --- Opus 5.5 Final Audit 6 New Invariants (Total: 24) ---

    # BPR-DEEP-ESCAPE (P0-4 residual, N7):
    # Android restoreByUser() Deep Lock guard must NOT depend on `connected`, and
    # stopPlaceMonitoring() must NOT call stopInternal().
    fc_txt = read(and_fc)
    restore_depends_on_connected = bool(
        and_restore_body
        and re.search(r"strictEnforcement\s*=\s*[^\n;]*\.connected\b", and_restore_body)
    )
    stop_place_body = extract_brace_block(fc_txt, r"fun stopPlaceMonitoring\s*\(") or ""
    stop_place_calls_stop_internal = "stopInternal(" in stop_place_body
    pause_rule_body = extract_brace_block(fc_txt, r"fun pauseRule\s*\(") or ""
    pause_rule_guards_deep = (not pause_rule_body) or ("isActiveDeepLock()" in pause_rule_body)
    stale_fix_guards_deep = "shouldStopPlaceOnLocationLoss" in fc_txt and "shouldDropPersistedPlaceSession" in fc_txt
    results.append(InvariantResult(
        "BPR-DEEP-ESCAPE",
        "Android restoreByUser() Deep Lock guard must not depend on connected, stopPlaceMonitoring() must not call stopInternal(), and pauseRule/staleFix must protect Deep Lock",
        "Android",
        bool(and_restore_body) and bool(stop_place_body) and (not restore_depends_on_connected) and (not stop_place_calls_stop_internal) and pause_rule_guards_deep and stale_fix_guards_deep,
        f"restoreByUser.connected_guard={restore_depends_on_connected} ({and_fc}:{line_of(and_fc, r'fun restoreByUser\s*\(')}); "
        f"stopPlaceMonitoring calls stopInternal={stop_place_calls_stop_internal}; pauseRule_deep_guard={pause_rule_guards_deep}; staleFix_deep_guard={stale_fix_guards_deep}",
        ["P3", "P4"],
    ))

    # BPR-CLAIM-PARITY (N10):
    # Android XML resources must have 0 uninstall-protection claims unless Android code implements DevicePolicyManager uninstall blocking.
    and_uninstall_impl = any(
        re.search(r"setUninstallBlocked|DevicePolicyManager", p.read_text(encoding="utf-8", errors="replace"))
        for p in (ROOT / "android/app/src/main/java").rglob("*.kt")
    )
    uninstall_claim_re = re.compile(
        r"uninstall\s+protection"
        r"|삭제\s*방지"
        r"|削除防止"
        r"|防卸载"
        r"|防移除"
        r"|防刪除"
        r"|Deinstallationsschutz"
        r"|Löschschutz"
        r"|protección\s+(?:ante|contra)\s+(?:la\s+)?desinstalación"
        r"|protection\s+contre\s+la\s+désinstallation"
        r"|protezione\s+(?:dalla|contro\s+la)\s+disinstallazione"
        r"|proteção\s+contra\s+desinstalação",
        re.I,
    )
    claim_hits: List[str] = []
    for p in sorted((ROOT / "android/app/src/main/res").glob("values*/*.xml")):
        txt = p.read_text(encoding="utf-8", errors="replace")
        for m in uninstall_claim_re.finditer(txt):
            ln = txt.count("\n", 0, m.start()) + 1
            claim_hits.append(f"{p.parent.name}/{p.name}:{ln}")
    results.append(InvariantResult(
        "BPR-CLAIM-PARITY",
        "Android string resources must not advertise uninstall protection when Android has no uninstall-blocking implementation",
        "Android",
        and_uninstall_impl or len(claim_hits) == 0,
        f"android_uninstall_impl={and_uninstall_impl}, claim_hits={len(claim_hits)} ({claim_hits[:6]})",
        ["P2", "P3", "P5"],
    ))

    # BPR-DOWNGRADE (N9, N17):
    # Both iOS (AppModel.swift) and Android (MainActivity.kt / FocusController.kt / RuleStore.kt) must pause rules exceeding
    # the Day 15+ Free Forever floor on access expiry (preserving pause state for Pro resume rather than skipping or ignoring).
    ios_model_txt = read(ios_model)
    ios_rest_txt = read(ios_restriction)
    ios_pause_fn = extract_brace_block(ios_model_txt, r"func pauseAutomationWhenAccessExpired\s*\(") or ""
    ios_tracks_expiry_pause = bool(
        re.search(
            r"pausedForExpiry|pausedByExpiry|expiryPaused|pausedRuleIDs|pausedRuleIds|pausedProRuleIDs|"
            r"pausedRulesForPro|pauseForExpiry|suspendForExpiry|resumePausedForExpiry|pausedDueToExpiry|"
            r"pausedWhenExpired|pausedByDowngrade|isPausedForExpiry|pauseRule\(",
            ios_model_txt + "\n" + ios_rest_txt,
            re.I,
        )
    )
    ios_downgrade_ok = bool(ios_pause_fn) and ios_tracks_expiry_pause
    and_main_txt = read(and_main)
    and_rulestore_txt = read("android/app/src/main/java/com/exchip/offzone/RuleStore.kt")
    and_downgrade_ok = bool(
        re.search(
            r"enforcePlanAccess\s*\(|pauseAutomationWhenAccessExpired|pauseRulesForFree|pauseExcessRules|enforceFreeFloor|"
            r"downgradeToFreeFloor|applyFreeFloor",
            and_main_txt + "\n" + fc_txt + "\n" + and_rulestore_txt,
        )
        and re.search(
            r"pausedByPlanLimitIds|pausedForExpiry|pausedByExpiry|pausedDueToExpiry|pausedByDowngrade",
            fc_txt + "\n" + and_rulestore_txt,
        )
    )
    results.append(InvariantResult(
        "BPR-DOWNGRADE",
        "Both iOS and Android must pause rules beyond the Day 15+ Free Forever floor when starter/Pro access expires",
        "iOS/Android",
        ios_downgrade_ok and and_downgrade_ok,
        f"iOS pauseAutomationWhenAccessExpired+pauseTracking={ios_downgrade_ok} ({ios_model}:{line_of(ios_model, r'func pauseAutomationWhenAccessExpired')}); "
        f"Android enforcePlanAccess+pausedByPlanLimitIds={and_downgrade_ok} ({and_fc}:{line_of(and_fc, r'fun enforcePlanAccess')})",
        ["P1", "P4", "P5"],
    ))

    # BPR-OUTCOME-FAIL (N1, N2):
    # RevenueCat failure paths on both Android AccountStore.kt and iOS AccountStore.swift must NOT return
    # SIGNED_IN_NO_PRO / .signedInNoPro; they must surface a distinct failure/retry state.
    and_acc_txt = read(and_account)
    ios_acc_txt = read(ios_account)
    and_tracks_rc_fail = bool(
        re.search(r"purchaseCheckFailed\s*=\s*checkFailed", and_acc_txt)
        and re.search(r"purchaseCheckFailed\s*->\s*AuthOutcome\s*\(\s*AuthOutcomeKind\.CHECK_FAILED", and_acc_txt)
    )
    and_distinguishes_rc_fail = and_tracks_rc_fail or bool(
        re.search(
            r"PRO_CHECK_FAILED|SIGNED_IN_PRO_CHECK_FAILED|ENTITLEMENT_CHECK_FAILED|VERIFICATION_FAILED",
            and_acc_txt,
        )
    )
    and_swallows_rc_error = (not and_distinguishes_rc_fail) and bool(
        re.search(r"val\s+errorMsg\s*=\s*if\s*\(\s*!succeeded\s*\)\s*state\.value\.error\s*else\s*null", and_acc_txt)
    )
    ios_distinguishes_rc_fail = bool(
        re.search(
            r"proCheckFailed|signedInProCheckFailed|entitlementCheckFailed|proVerificationFailed|proLookupFailed|"
            r"rcSyncFailed|rcLookupFailed|rcFailed|proCheckError|entitlementError|entitlementVerified|proStatusVerified|"
            r"pro_check_failed|signed_in_pro_check_failed",
            ios_acc_txt,
            re.I,
        )
    )
    results.append(InvariantResult(
        "BPR-OUTCOME-FAIL",
        "RC lookup failure on iOS and Android must surface a distinct error/retry outcome rather than SIGNED_IN_NO_PRO / .signedInNoPro",
        "iOS/Android",
        (not and_swallows_rc_error) and and_distinguishes_rc_fail and ios_distinguishes_rc_fail,
        f"Android swallows_rc_err={and_swallows_rc_error}, Android CHECK_FAILED_guard={and_distinguishes_rc_fail}; "
        f"iOS distinct_rc_fail={ios_distinguishes_rc_fail}",
        ["P1", "P5"],
    ))

    # BPR-EXT-EVENT (P0-3 residual):
    # iOS RestrictionState.swift must queue daily threshold events on extension write failure and drain them on next reconcile.
    ios_daily_fn = extract_brace_block(ios_rest_txt, r"static func handleDailyThresholdEvent\s*\(") or ""
    has_pending_threshold_queue = bool(
        re.search(
            r"pending(?:Daily)?Threshold|queued(?:Daily)?Threshold|deferred(?:Daily)?Threshold|enqueue(?:Pending)?(?:Daily)?Threshold|drainPending(?:Daily)?Threshold",
            ios_rest_txt,
            re.I,
        )
    )
    daily_fn_handles_failure = bool(
        re.search(
            r"onFailure|enqueue|pending(?:Daily)?Threshold|queued(?:Daily)?Threshold|deferred(?:Daily)?Threshold|catch",
            ios_daily_fn,
            re.I,
        )
    )
    results.append(InvariantResult(
        "BPR-EXT-EVENT",
        "iOS RestrictionState extension write failure must queue daily threshold events for replay on next reconcile",
        "iOS",
        has_pending_threshold_queue and daily_fn_handles_failure,
        f"pending_threshold_queue={has_pending_threshold_queue}, handleDailyThresholdEvent_fallback={daily_fn_handles_failure} "
        f"({ios_restriction}:{line_of(ios_restriction, r'static func handleDailyThresholdEvent')})",
        ["P3", "P4"],
    ))

    # BPR-120FPS (N16):
    # If docs (README.md, MOTION.md, APP_METADATA.json) claim 120fps, RoomDNS/Info.plist must declare
    # CADisableMinimumFrameDurationOnPhone = true.
    docs_claiming_120fps = [
        rel for rel in ("README.md", "MOTION.md", "APP_METADATA.json")
        if re.search(r"\b120\s*fps\b", read(rel), re.I)
    ]
    plist_120fps = False
    plist_path = ROOT / ios_info_plist
    if plist_path.is_file():
        try:
            pl = plistlib.loads(plist_path.read_bytes())
            plist_120fps = pl.get("CADisableMinimumFrameDurationOnPhone") is True
        except Exception:
            plist_120fps = False
    bpr_120fps_ok = (not docs_claiming_120fps) or plist_120fps
    results.append(InvariantResult(
        "BPR-120FPS",
        "If documentation claims 120fps, RoomDNS/Info.plist must set CADisableMinimumFrameDurationOnPhone to true",
        "iOS",
        bpr_120fps_ok,
        f"docs_claiming_120fps={docs_claiming_120fps}, Info.plist CADisableMinimumFrameDurationOnPhone={plist_120fps}",
        ["P2", "P3"],
    ))

    # --- Per-App 24h Open-Count Limit Invariant (Total: 25) ---

    # BPR-OPEN-COUNT:
    # Enforce Per-App 24h Open-Count Limit (openLimit / OPEN_LIMIT) invariants across iOS and Android:
    # - Both platforms define openLimit / OPEN_LIMIT rule kind, 24h rolling window (86_400 / 86400 / 86_400_000),
    #   and perAppOpenLimits per-app cap map.
    # - Both platforms implement monotonic clock rollback defense (maxObserved) and durable persistence.
    # - iOS OpenCountShared.swift checks strictlyBlocked (active Schedule / Deep Lock non-bypass) and handles
    #   Apple's 15-minute minimum DeviceActivitySchedule via warningTime, wired into ShieldAction & ShieldConfiguration.
    # - Android OpenCountTracker.kt implements 3-second bounce debounce, IME ignore, and synchronous .commit()
    #   persistence, wired into FocusAccessibilityService.kt.
    ios_oc_txt = read(ios_open_count)
    ios_sa_txt = read(ios_shield_action)
    ios_sc_txt = read(ios_shield_config)
    and_policy_txt = read(and_rule_policy)
    and_oc_txt = read(and_open_count)

    ios_oc_rule_kind = bool(re.search(r"\bcase\s+openLimit\b", ios_rest_txt))
    ios_oc_per_app = bool(re.search(r"\bperAppOpenLimits\b", ios_rest_txt + "\n" + ios_oc_txt))
    ios_oc_window_24h = bool(
        re.search(
            r"\b(?:86_?400(?:\.0)?|24\s*\*\s*60\s*\*\s*60|24\s*\*\s*3_?600)\b",
            ios_rest_txt + "\n" + ios_oc_txt,
        )
    )
    ios_oc_monotonic = bool(ios_oc_txt) and bool(re.search(r"maxObserved", ios_oc_txt, re.I))
    ios_oc_persist = bool(ios_oc_txt) and bool(
        re.search(r"UserDefaults|FileManager|JSONEncoder|group\.com\.exchip\.roomdns|appGroup", ios_oc_txt)
    )
    ios_oc_strict_block = bool(ios_oc_txt) and bool(re.search(r"\bstrictlyBlocked\b", ios_oc_txt))
    ios_oc_warning_time = bool(ios_oc_txt) and bool(re.search(r"\bwarningTime\b", ios_oc_txt))
    ios_oc_shield_action = bool(re.search(r"openLimit|OpenCount|openCount|openPass", ios_sa_txt, re.I))
    ios_oc_shield_config = bool(re.search(r"openLimit|OpenCount|openCount|openPass", ios_sc_txt, re.I))

    and_oc_rule_kind = bool(re.search(r"\bOPEN_LIMIT\b", and_policy_txt))
    and_oc_per_app = bool(re.search(r"\bperAppOpenLimits\b", and_policy_txt + "\n" + and_oc_txt))
    and_oc_window_24h = bool(
        re.search(
            r"\b(?:86_?400_?000L?|86_?400L?|24L?\s*\*\s*60L?\s*\*\s*60L?\s*\*\s*1_?000L?|TimeUnit\.HOURS\.toMillis\(\s*24\s*\))\b",
            and_policy_txt + "\n" + and_oc_txt,
        )
    )
    and_oc_monotonic = bool(and_oc_txt) and bool(re.search(r"maxObserved", and_oc_txt, re.I))
    and_oc_debounce_3s = (
        bool(and_oc_txt)
        and bool(re.search(r"\b(?:3_?000L?|3\.seconds)\b", and_oc_txt))
        and bool(re.search(r"bounce|debounce|reentry|grace|minInterval|window", and_oc_txt, re.I))
    )
    and_oc_ime_ignore = bool(and_oc_txt) and (
        bool(re.search(r"(?:\bime\b|isIme|imePackage|inputMethod|keyboard)", and_oc_txt, re.I))
        or bool(re.search(r"!\s*isIme[\s\S]{0,400}OpenCountTracker", fas_txt))
    )
    and_oc_commit = bool(and_oc_txt) and bool(re.search(r"\.commit\s*\(", and_oc_txt))
    and_oc_fas_wired = bool(re.search(r"OpenCountTracker|OPEN_LIMIT|openLimit", fas_txt))

    ios_oc_ok = (
        ios_oc_rule_kind
        and ios_oc_per_app
        and ios_oc_window_24h
        and ios_oc_monotonic
        and ios_oc_persist
        and ios_oc_strict_block
        and ios_oc_warning_time
        and ios_oc_shield_action
        and ios_oc_shield_config
    )
    and_oc_ok = (
        and_oc_rule_kind
        and and_oc_per_app
        and and_oc_window_24h
        and and_oc_monotonic
        and and_oc_debounce_3s
        and and_oc_ime_ignore
        and and_oc_commit
        and and_oc_fas_wired
    )
    results.append(InvariantResult(
        "BPR-OPEN-COUNT",
        "Per-App 24h Open-Count Limit (openLimit/OPEN_LIMIT) must enforce rolling 24h per-app caps, monotonic maxObserved rollback defense, strict-block non-bypass, iOS warningTime re-lock, and Android 3s debounce/IME ignore/.commit() persistence",
        "iOS/Android",
        ios_oc_ok and and_oc_ok,
        f"iOS(kind={ios_oc_rule_kind}, perApp={ios_oc_per_app}, 24h={ios_oc_window_24h}, "
        f"maxObserved={ios_oc_monotonic}, persist={ios_oc_persist}, strictlyBlocked={ios_oc_strict_block}, "
        f"warningTime={ios_oc_warning_time}, shieldAction={ios_oc_shield_action}, shieldConfig={ios_oc_shield_config}); "
        f"Android(kind={and_oc_rule_kind}, perApp={and_oc_per_app}, 24h={and_oc_window_24h}, "
        f"maxObserved={and_oc_monotonic}, debounce3s={and_oc_debounce_3s}, imeIgnore={and_oc_ime_ignore}, "
        f"commit={and_oc_commit}, fasWired={and_oc_fas_wired})",
        ["P3", "P4"],
    ))

    # --- v3.1.1 Open-Count Sync & Quick Focus Removal Invariants (Total: 27) ---

    # BPR-OPEN-COUNT-SYNC (#26):
    # Enforce real-time open-count sync, immediate relock, native token matching, and auto-enable on rule save.
    and_transient_body = extract_kotlin_func(and_oc_txt, "isTransientOverlay") or ""
    and_sync_no_own_overlay = bool(and_transient_body) and ("ownPackageName" not in and_transient_body)
    and_sync_own_fg_fn = bool(re.search(r"\bfun\s+onOwnAppForegrounded\b", and_oc_txt))
    and_sync_screen_off_fn = bool(re.search(r"\bfun\s+onScreenOff\b", and_oc_txt))
    and_acc_xml = read("android/app/src/main/res/xml/focus_accessibility.xml")
    and_sync_xml_win = "typeWindowsChanged" in and_acc_xml
    and_sync_fas_win = "TYPE_WINDOWS_CHANGED" in fas_txt
    and_sync_fas_screen_off = (
        "ACTION_SCREEN_OFF" in fas_txt
        and bool(re.search(r"(?:OpenCountTracker|FocusController)\.[A-Za-z0-9_.]*onScreenOff\b", fas_txt))
    )
    and_sync_main_fg = "onOwnAppForegrounded" in and_main_txt
    and_on_saved_body = extract_brace_block(and_main_txt, r"onSaved\s*=\s*\{") or ""
    and_on_rule_saved_body = extract_brace_block(fc_txt, r"fun onRuleSaved\s*\(") or ""
    and_sync_main_auto_enable = bool(and_on_saved_body) and (
        bool(re.search(r"\benableRule\b", and_on_saved_body))
        or (
            bool(re.search(r"\bonRuleSaved\b", and_on_saved_body))
            and bool(re.search(r"\benableRule\b", and_on_rule_saved_body))
        )
    )
    and_blocking_match_body = extract_brace_block(fc_txt, r"fun blockingMatchFor\s*\(") or ""
    and_sync_fc_fallback = bool(and_blocking_match_body) and bool(
        re.search(
            r"\bopenCountLockMatchFor\b|OpenCountTracker\.(?:snapshotsForRule|engine|isLocked|evaluate)|\bopenCountSnapshots\b",
            and_blocking_match_body,
        )
    )
    and_sync_cooldown_open_guard = bool(
        re.search(r"isCooldownTargetActive[\s\S]{0,400}isOpenLimitRuleLocked", and_main_txt)
        or re.search(r"LaunchedEffect\([\s\S]{0,600}cooldownTargetRuleId[\s\S]{0,500}isOpenLimitRuleLocked", and_main_txt)
    )
    and_sync_ok = (
        and_sync_no_own_overlay
        and and_sync_own_fg_fn
        and and_sync_screen_off_fn
        and and_sync_xml_win
        and and_sync_fas_win
        and and_sync_fas_screen_off
        and and_sync_main_fg
        and and_sync_main_auto_enable
        and and_sync_fc_fallback
        and and_sync_cooldown_open_guard
    )

    ios_monitor_txt = read(ios_monitor)
    ios_content_txt = read(ios_content)
    ios_ui_combo = ios_content_txt + "\n" + ios_model_txt
    ios_sync_native_tokens = (
        bool(re.search(r"\bApplicationToken\b", ios_oc_txt))
        and bool(re.search(r"\bActivityCategoryToken\b", ios_oc_txt))
        and bool(re.search(r"\b(?:coveredTokens|coveredCategories)\b", ios_oc_txt))
    )
    ios_sync_da_event = bool(re.search(r"\bDeviceActivityEvent\b", ios_oc_txt))
    ios_sync_reapply_fg_fn = bool(re.search(r"\bfunc\s+reapplyActivePassesOnAppForeground\b", ios_oc_txt))
    ios_evt_threshold_body = extract_brace_block(ios_monitor_txt, r"override func eventDidReachThreshold\s*\(") or ""
    ios_sync_monitor_threshold = bool(ios_evt_threshold_body) and bool(
        re.search(r"openCount|OpenCount|openPass|openLimit|reapply", ios_evt_threshold_body, re.I)
    )
    ios_sync_ui_reapply = "reapplyActivePassesOnAppForeground" in ios_ui_combo
    ios_sync_ui_revision = "openCountRevision" in ios_ui_combo
    ios_save_finish_body = extract_brace_block(ios_content_txt, r"func saveAndFinish\s*\(") or ""
    ios_sync_auto_enable = bool(ios_save_finish_body) and bool(re.search(r"\benableRule\b", ios_save_finish_body))
    ios_cat_action_body = extract_brace_block(ios_sa_txt, r"override func handle\s*\([\s\S]{0,120}for category\s*:\s*ActivityCategoryToken") or ""
    ios_sync_cat_shield_action = bool(ios_cat_action_body) and bool(
        re.search(r"OpenCountLedger\.(?:consumeOpenPass|status)|handleOpenCount", ios_cat_action_body)
    )
    ios_sync_save_cooldown_guard = bool(ios_save_finish_body) and bool(
        re.search(r"requiresCooldownForActiveShielding|pendingReleaseAction\s*=\s*\.applyChanges|effectiveLockMode\s*==\s*\.cooldown", ios_save_finish_body)
    )
    ios_sync_ok = (
        ios_sync_native_tokens
        and ios_sync_da_event
        and ios_sync_reapply_fg_fn
        and ios_sync_monitor_threshold
        and ios_sync_ui_reapply
        and ios_sync_ui_revision
        and ios_sync_auto_enable
        and ios_sync_cat_shield_action
        and ios_sync_save_cooldown_guard
    )
    results.append(InvariantResult(
        "BPR-OPEN-COUNT-SYNC",
        "Per-App 24h Open-Count sync & immediate relock must exclude ownPackageName from Android transient overlays, handle windows/screen-off/foreground exits & ledger fallback, wire iOS native token sets/category ShieldAction/DeviceActivityEvent threshold/reapplyActivePassesOnAppForeground/openCountRevision, guard Cooldown on save/dialog, and auto-enable newly saved rules",
        "iOS/Android",
        and_sync_ok and ios_sync_ok,
        f"Android(noOwnOverlay={and_sync_no_own_overlay}, ownFgFn={and_sync_own_fg_fn}, screenOffFn={and_sync_screen_off_fn}, "
        f"xmlWin={and_sync_xml_win}, fasWin={and_sync_fas_win}, fasScreenOff={and_sync_fas_screen_off}, "
        f"mainFg={and_sync_main_fg}, mainAutoEnable={and_sync_main_auto_enable}, fcFallback={and_sync_fc_fallback}, "
        f"cooldownGuard={and_sync_cooldown_open_guard}); "
        f"iOS(nativeTokens={ios_sync_native_tokens}, daEvent={ios_sync_da_event}, reapplyFgFn={ios_sync_reapply_fg_fn}, "
        f"monitorThreshold={ios_sync_monitor_threshold}, uiReapply={ios_sync_ui_reapply}, revision={ios_sync_ui_revision}, "
        f"saveAutoEnable={ios_sync_auto_enable}, catShieldAction={ios_sync_cat_shield_action}, saveCooldownGuard={ios_sync_save_cooldown_guard})",
        ["P3", "P4"],
    ))

    # BPR-NO-QUICK-FOCUS-SETUP (#27):
    # Ensure removed Quick Focus / Pomodoro 15-90m setup UI has zero remnants on iOS and Android.
    ios_qf_tokens = [
        "compactFocusControls",
        "QuickFocusView",
        "quickFocusPresented",
        "startQuick25FromOnboarding",
        "onboarding_start_25_now",
    ]
    and_qf_tokens = [
        "enum class LauncherMode",
        "var quickSelected",
        "LockModeCompactPill",
        "onStart25MinNow",
    ]
    ios_qf_hits = [tok for tok in ios_qf_tokens if tok in ios_content_txt]
    and_qf_hits = [tok for tok in and_qf_tokens if tok in and_main_txt]
    results.append(InvariantResult(
        "BPR-NO-QUICK-FOCUS-SETUP",
        "Removed Quick Focus / Pomodoro setup UI must have zero remnants in iOS ContentView.swift and Android MainActivity.kt",
        "iOS/Android",
        len(ios_qf_hits) == 0 and len(and_qf_hits) == 0,
        f"iOS_remnants={len(ios_qf_hits)} ({ios_qf_hits}); Android_remnants={len(and_qf_hits)} ({and_qf_hits})",
        ["P2", "P5"],
    ))

    # BPR-APPLE-METADATA (#28):
    # Enforce Apple Guidelines 2.3.10 (zero 'Android' mentions in Apple App Store metadata) and
    # 2.3.7 (zero price/free/discount mentions in Apple name/subtitle/promotional_text/keywords).
    apple_meta_hits: List[str] = []
    apple_price_re = re.compile(
        r"[\$€£¥₩%]"
        r"|\b(?:free|trial|discount|save|off|gratis|gratuit|gratuite|grátis|ahorra|sparen)\b"
        r"|무료|체험|절약|할인|無料|お得|免费|免費|省\d",
        re.I,
    )
    listings_file = ROOT / "store/aso/listings.json"
    if listings_file.is_file():
        apple_listings = json.loads(listings_file.read_text(encoding="utf-8")).get("apple_app_store", {})
        for loc, item in apple_listings.items():
            for fld, val in item.items():
                if isinstance(val, str) and "android" in val.lower():
                    apple_meta_hits.append(f"{loc}.{fld}:android")
                if fld in ("name", "subtitle", "promotional_text", "keywords") and isinstance(val, str):
                    if apple_price_re.search(val):
                        apple_meta_hits.append(f"{loc}.{fld}:price_or_free")
    results.append(InvariantResult(
        "BPR-APPLE-METADATA",
        "Apple App Store metadata across all 10 locales must contain zero 'Android' references (Guideline 2.3.10) and zero price/free/discount references in name/subtitle/promotional_text/keywords (Guideline 2.3.7)",
        "iOS",
        len(apple_meta_hits) == 0,
        f"apple_policy_violations={len(apple_meta_hits)} ({apple_meta_hits[:8]})",
        ["P2", "P5"],
    ))

    # BPR-PLAY-METADATA (#29):
    # Enforce Google Play Store promotion guidelines on short_description across all 10 locales:
    # zero price/free/discount/trial words and zero special symbols.
    play_meta_hits: List[str] = []
    play_price_re = re.compile(
        r"[\$€£¥₩%]"
        r"|\b(?:free|trial|discount|save|off|gratis|gratuit|gratuits|gratuite|grátis|ahorra|sparen)\b"
        r"|무료|체험|절약|할인|無料|お得|免费|免費|省\d",
        re.I,
    )
    play_symbol_re = re.compile(r"[&＆·・/()\[\]{}\-–—:;!?|+*=<>~^@#]")
    if listings_file.is_file():
        play_listings = json.loads(listings_file.read_text(encoding="utf-8")).get("google_play", {})
        for loc, item in play_listings.items():
            sd = item.get("short_description", "")
            if isinstance(sd, str):
                if play_price_re.search(sd):
                    play_meta_hits.append(f"{loc}.short_description:price_or_promo")
                if play_symbol_re.search(sd):
                    play_meta_hits.append(f"{loc}.short_description:special_symbol")
    results.append(InvariantResult(
        "BPR-PLAY-METADATA",
        "Google Play short_description across all 10 locales must contain zero price/free/promo terms and zero special symbols",
        "Android",
        len(play_meta_hits) == 0,
        f"play_policy_violations={len(play_meta_hits)} ({play_meta_hits[:8]})",
        ["P2", "P5"],
    ))

    # BPR-OPEN-COUNT-ROBUST (#30):
    # Prevent real-device Open-Count failure modes:
    # - iOS: lock-free reads (no flock/O_RDWR in ShieldConfiguration), UserDefaults + PropertyListEncoder dual store,
    #   ShieldAction returns .none on grant (not .defer), DeviceActivityMonitor grace >= 90s, category pass fallback,
    #   stopMonitoring before startMonitoring.
    # - Android: UsageStatsManager open-count reconciliation + armedAt anchor, gesture-nav fallback candidate selector,
    #   ticker foreground poll for active OPEN_LIMIT rules, and FocusController.refreshAllNow.
    ios_robust_lockfree = (
        "readSnapshotLockFree" in ios_oc_txt
        and "readLedgerLockFree" in ios_oc_txt
        and "allowWrite: false" in ios_sc_txt
    )
    ios_robust_dual_store = (
        "PropertyListEncoder" in ios_oc_txt
        and "defaultsSnapshotKey" in ios_oc_txt
        and "defaultsLedgerKey" in ios_oc_txt
        and "mutateStorage" in ios_oc_txt
    )
    ios_robust_action_none = bool(
        re.search(r"completionHandler\s*\(\s*result\.granted\s*\?\s*\.none\s*:\s*\.close\s*\)", ios_sa_txt)
    )
    ios_robust_grace_90 = bool(
        re.search(r"coalescingGraceSeconds\s*:\s*(?:9[0-9]|[1-9]\d{2,})", ios_monitor_txt)
    )
    ios_robust_cat_fallback = "categoryPassKey" in ios_oc_txt and "activePassCategories" in ios_oc_txt
    ios_robust_stop_before_start = (
        "center.stopMonitoring([.openLimitPass])" in ios_oc_txt
        and "center.stopMonitoring([.openLimitReapply])" in ios_oc_txt
    )
    ios_robust_ok = (
        ios_robust_lockfree
        and ios_robust_dual_store
        and ios_robust_action_none
        and ios_robust_grace_90
        and ios_robust_cat_fallback
        and ios_robust_stop_before_start
    )

    and_robust_usage_reconcile = (
        "fun reconcileUsageEvents" in and_oc_txt
        and "fun reconcileWithUsageStats" in and_oc_txt
        and "armedAtByRuleId" in and_oc_txt
        and "reconcileWithUsageStats" in fc_txt
    )
    and_robust_gesture_fallback = (
        "fun selectForegroundCandidate" in fas_txt
        and "selectForegroundCandidate(" in fas_txt
    )
    and_robust_ticker_poll = bool(
        re.search(r"OPEN_LIMIT[\s\S]{0,300}resolveActiveForegroundPackage", fas_txt)
    )
    and_robust_refresh_all = "suspend fun refreshAllNow" in fc_txt
    and_robust_no_self_disable = "disableSelf(" not in fas_txt
    and_robust_a11y_health = (
        "AccessibilityHealth" in fc_txt
        and "AccessibilityStatus.INTERRUPTED_BY_OS" in and_main_txt
    )
    and_robust_ok = (
        and_robust_usage_reconcile
        and and_robust_gesture_fallback
        and and_robust_ticker_poll
        and and_robust_refresh_all
        and and_robust_no_self_disable
        and and_robust_a11y_health
    )
    results.append(InvariantResult(
        "BPR-OPEN-COUNT-ROBUST",
        "Real-device Open-Count enforcement must use lock-free read-only ShieldConfiguration + dual UserDefaults(PropertyListEncoder) + ShieldAction .none + >=90s coalescing grace + category fallback on iOS, and UsageStatsManager reconciliation (with armedAt anchor) + gesture-nav window fallback + ticker foreground poll + no disableSelf() suicide + AccessibilityHealth detection on Android",
        "iOS/Android",
        ios_robust_ok and and_robust_ok,
        f"iOS(lockFree={ios_robust_lockfree}, dualStore={ios_robust_dual_store}, actionNone={ios_robust_action_none}, "
        f"grace90={ios_robust_grace_90}, catFallback={ios_robust_cat_fallback}, stopBeforeStart={ios_robust_stop_before_start}); "
        f"Android(usageReconcile={and_robust_usage_reconcile}, gestureFallback={and_robust_gesture_fallback}, "
        f"tickerPoll={and_robust_ticker_poll}, refreshAll={and_robust_refresh_all}, "
        f"noSelfDisable={and_robust_no_self_disable}, a11yHealth={and_robust_a11y_health})",
        ["P3", "P4"],
    ))

    # BPR-PULL-TO-REFRESH (#31):
    # Native Instagram-style pull-to-refresh across all 3 main tabs (Focus, Rules, Insights) on both iOS and Android.
    ios_ptr_refreshables = len(re.findall(r"\.refreshable\s*\{", ios_content_txt))
    ios_ptr_always_bounce = len(re.findall(r"\.scrollBounceBehavior\(\.always\)", ios_content_txt))
    ios_ptr_fn = "func performPullToRefresh" in ios_content_txt and "func performPullToRefresh" in ios_model_txt
    ios_ptr_ok = ios_ptr_refreshables >= 3 and ios_ptr_always_bounce >= 2 and ios_ptr_fn

    and_ptr_boxes = len(re.findall(r"\bPullToRefreshBox\s*\(", and_main_txt))
    and_ptr_import = "androidx.compose.material3.pulltorefresh.PullToRefreshBox" in and_main_txt
    and_ptr_wired = "FocusController.refreshAllNow" in and_main_txt
    and_ptr_ok = and_ptr_boxes >= 3 and and_ptr_import and and_ptr_wired
    results.append(InvariantResult(
        "BPR-PULL-TO-REFRESH",
        "All 3 main tabs (Focus, Rules, Insights) must support native pull-to-refresh syncing open-count limits, rules, and account state on both iOS (.refreshable + .scrollBounceBehavior(.always)) and Android (Material 3 PullToRefreshBox + FocusController.refreshAllNow)",
        "iOS/Android",
        ios_ptr_ok and and_ptr_ok,
        f"iOS(refreshable={ios_ptr_refreshables}, alwaysBounce={ios_ptr_always_bounce}, performFn={ios_ptr_fn}); "
        f"Android(pullToRefreshBox={and_ptr_boxes}, import={and_ptr_import}, wired={and_ptr_wired})",
        ["P2", "P3", "P5"],
    ))

    # BPR-PIXEL-ROOM (#32):
    # Offzone 4.0 Swiss Studio Minimal UI + 16-bit Pixel Nook Room + idempotent RoomHabitatStore +
    # nearest-neighbor pixel rendering + Android One UI launch-settle double-count guard.
    ios_habitat_txt = (ROOT / "RoomDNS/App/RoomHabitatStore.swift").read_text(encoding="utf-8", errors="ignore")
    ios_room_txt = (ROOT / "RoomDNS/App/NookPixelRoomView.swift").read_text(encoding="utf-8", errors="ignore")
    and_habitat_txt = (ROOT / "android/app/src/main/java/com/exchip/offzone/RoomHabitatStore.kt").read_text(encoding="utf-8", errors="ignore")
    and_room_txt = (ROOT / "android/app/src/main/java/com/exchip/offzone/NookPixelRoomView.kt").read_text(encoding="utf-8", errors="ignore")
    and_theme_txt = (ROOT / "android/app/src/main/java/com/exchip/offzone/OffzoneTheme.kt").read_text(encoding="utf-8", errors="ignore")
    and_open_txt = (ROOT / "android/app/src/main/java/com/exchip/offzone/OpenCountTracker.kt").read_text(encoding="utf-8", errors="ignore")

    ios_pixel_ok = (
        "class RoomHabitatStore" in ios_habitat_txt
        and "awardCooldownResist" in ios_habitat_txt
        and ".interpolation(.none)" in ios_room_txt
        and "NookPixelRoomView(" in ios_content_txt
        and "0xF6F7F8" in ios_content_txt
        and "0xF7F0C7" not in ios_content_txt
    )
    and_pixel_ok = (
        "object RoomHabitatStore" in and_habitat_txt
        and "awardCooldownResist" in and_habitat_txt
        and "FilterQuality.None" in and_room_txt
        and "NookPixelRoomView(" in and_main_txt
        and "0xFFF6F7F8" in and_theme_txt
        and "0xFFF7F0C7" not in and_theme_txt
        and "LAUNCH_SETTLE_MS" in and_open_txt
    )
    results.append(InvariantResult(
        "BPR-PIXEL-ROOM",
        "Offzone 4.0 must enforce Swiss Studio Minimal palette (no Butter #F7F0C7), nearest-neighbor 16-bit Pixel Nook Room on Focus tab, idempotent RoomHabitatStore rewards, and Android LAUNCH_SETTLE_MS double-count guard",
        "iOS/Android",
        ios_pixel_ok and and_pixel_ok,
        f"iOS(habitat={'class RoomHabitatStore' in ios_habitat_txt}, nearest={'.interpolation(.none)' in ios_room_txt}, wired={'NookPixelRoomView(' in ios_content_txt}, swiss={'0xF6F7F8' in ios_content_txt and '0xF7F0C7' not in ios_content_txt}); "
        f"Android(habitat={'object RoomHabitatStore' in and_habitat_txt}, nearest={'FilterQuality.None' in and_room_txt}, wired={'NookPixelRoomView(' in and_main_txt}, swiss={'0xFFF6F7F8' in and_theme_txt and '0xFFF7F0C7' not in and_theme_txt}, launchGuard={'LAUNCH_SETTLE_MS' in and_open_txt})",
        ["P2", "P3"],
    ))

    return results


def compute_dimension_score(
    rule_ids: List[str],
    inv: Dict[str, bool],
    test_keys: List[str],
    tests: Dict[str, bool],
) -> Tuple[int, Dict[str, object]]:
    """Transparent static score = 85% linked BPR pass ratio + 15% automated test presence."""
    passed_rules = [r for r in rule_ids if inv.get(r, False)]
    failed_rules = [r for r in rule_ids if not inv.get(r, False)]
    rule_ratio = len(passed_rules) / len(rule_ids) if rule_ids else 0.0
    passed_tests = [t for t in test_keys if tests.get(t, False)]
    test_ratio = len(passed_tests) / len(test_keys) if test_keys else 0.0
    score = round(100.0 * (0.85 * rule_ratio + 0.15 * test_ratio))
    detail = {
        "score": score,
        "invariants_passed": f"{len(passed_rules)}/{len(rule_ids)}",
        "failed_invariants": failed_rules,
        "tests_present": f"{len(passed_tests)}/{len(test_keys)}",
    }
    return score, detail


def build_personas(invariants: List[InvariantResult], tests: Dict[str, bool]) -> List[PersonaReport]:
    inv = {i.rule_id: i.passed for i in invariants}
    inv_title = {i.rule_id: i.title for i in invariants}

    def outcome(ok: bool, friction_if_false: bool = False) -> str:
        if ok:
            return "PASS"
        return "FRICTION" if friction_if_false else "FAIL"

    def score_dims(
        dim_rules: Dict[str, List[str]],
        test_keys: List[str],
    ) -> Tuple[Dict[str, int], Dict[str, Dict[str, object]]]:
        scores: Dict[str, int] = {}
        breakdown: Dict[str, Dict[str, object]] = {}
        for dim, rids in dim_rules.items():
            sc, det = compute_dimension_score(rids, inv, test_keys, tests)
            scores[dim] = sc
            breakdown[dim] = det
        return scores, breakdown

    def blockers_for(rids: List[str]) -> List[str]:
        return [f"{r}: {inv_title[r]}" for r in rids if not inv.get(r, False)]

    # P1: Day-15 Returning User (Re-login + Free Forever Floor / Pro Restore)
    p1_rules = ["BPR-01", "BPR-04", "BPR-05", "BPR-09", "BPR-11", "BPR-12", "BPR-13", "BPR-DOWNGRADE", "BPR-OUTCOME-FAIL"]
    p1_scores, p1_breakdown = score_dims(
        {
            "직관성": ["BPR-04", "BPR-11", "BPR-12"],
            "작동성": ["BPR-01", "BPR-05", "BPR-DOWNGRADE", "BPR-OUTCOME-FAIL"],
            "신뢰": ["BPR-01", "BPR-11", "BPR-OUTCOME-FAIL", "BPR-09"],
            "유료가치": ["BPR-12", "BPR-13", "BPR-DOWNGRADE"],
        },
        ["ios_unit", "ios_ui", "android_unit", "android_ui"],
    )
    p1 = PersonaReport(
        persona_id="P1",
        name="Day-15 Returning User (Re-login & Free Floor)",
        summary="14일 무료 체험 만료 후 재방문해 기존/신규 계정 로그인·구매 복구 또는 Day 15+ 영구 무료 바닥선으로 이어 쓰는 사용자",
        transitions=[
            Transition("P1-1", "cold_launch_day15_expired", "open app", "expiry_or_free_floor", "iOS/Android",
                       outcome(inv["BPR-12"] and inv["BPR-DOWNGRADE"]), 0,
                       "Day 15+ presents Free Forever Floor and pauses rules beyond free floor on both platforms."),
            Transition("P1-2", "expired_paywall_signed_out", "tap Sign in / Restore while loading", "account_or_restore", "iOS/Android",
                       outcome(inv["BPR-04"]), 1,
                       "Offerings spinner never blocks Sign in or Restore purchases; unavailable fallback uses Retry label."),
            Transition("P1-3", "account_manage", "submit wrong email/password", "account_manage_error", "iOS/Android",
                       outcome(inv["BPR-05"]), 1,
                       "Password input stays preserved on auth failure and clears only on success."),
            Transition("P1-4", "account_manage", "sign in with RC failure or non-Pro account", "explicit_outcome", "iOS/Android",
                       outcome(inv["BPR-11"] and inv["BPR-OUTCOME-FAIL"]), 1,
                       "RC lookup failure surfaces retry error rather than misclassifying as SIGNED_IN_NO_PRO."),
            Transition("P1-5", "cold_launch_day15_offline_paid", "open app offline (Pro/Lifetime)", "unlocked_home", "iOS/Android",
                       outcome(inv["BPR-01"]), 0,
                       "Cached entitlement preserves offline Pro/Lifetime without skewing serverClockOffset."),
        ],
        scores=p1_scores,
        dimension_breakdown=p1_breakdown,
        blockers=blockers_for(p1_rules),
        improvements=[
            "양 플랫폼 RC 실패 경로를 SIGNED_IN_NO_PRO와 분리해 재시도 오류로 표시(BPR-OUTCOME-FAIL).",
            "Day 15 만료 시 양 플랫폼 바닥선 초과 규칙 일시정지 및 Pro 복구 시 재개(BPR-DOWNGRADE).",
            "서명 실기기 6종 로그인·복원·만료 재진입 기록은 별도 출시 게이트로 검증.",
        ],
    )

    # P2: Skeptical First-Run User
    p2_rules = ["BPR-06", "BPR-09", "BPR-10", "BPR-13", "BPR-FPS", "BPR-SLOP", "BPR-CLAIM-PARITY", "BPR-120FPS", "BPR-NO-QUICK-FOCUS-SETUP", "BPR-APPLE-METADATA", "BPR-PLAY-METADATA"]
    p2_scores, p2_breakdown = score_dims(
        {
            "직관성": ["BPR-06", "BPR-SLOP", "BPR-10", "BPR-NO-QUICK-FOCUS-SETUP"],
            "작동성": ["BPR-FPS", "BPR-120FPS", "BPR-09"],
            "신뢰": ["BPR-10", "BPR-13", "BPR-CLAIM-PARITY", "BPR-120FPS", "BPR-APPLE-METADATA", "BPR-PLAY-METADATA"],
            "유료가치": ["BPR-06", "BPR-13", "BPR-CLAIM-PARITY"],
        },
        ["ios_unit", "ios_ui", "android_unit", "android_ui"],
    )
    p2 = PersonaReport(
        persona_id="P2",
        name="Skeptical First-Run User",
        summary="첫 실행 3초 안에 존재 이유를 검증하고 과장 없는 안내로 60초 안에 첫 차단을 체험하는 신규 사용자",
        transitions=[
            Transition("P2-1", "web_landing", "check offzone.app & pricing", "web_docs", "Web",
                       outcome(inv["BPR-10"]), 0,
                       "All 22 SoftwareApplication schemas report 3.1.3 with 0 broken links and $89.99 Lifetime pricing."),
            Transition("P2-2", "first_launch", "read welcome screen", "welcome", "iOS/Android",
                       outcome(inv["BPR-06"] and inv["BPR-CLAIM-PARITY"] and inv["BPR-NO-QUICK-FOCUS-SETUP"]), 0,
                       "Concrete 3-second value with rule-centered onboarding (no Quick Focus timer clutter or unimplemented Android uninstall claim)."),
            Transition("P2-3", "welcome_motion", "observe animations & UI polish", "smooth_120fps", "iOS/Android",
                       outcome(inv["BPR-FPS"] and inv["BPR-SLOP"] and inv["BPR-120FPS"]), 0,
                       "Native ProMotion 120Hz plist enabled when docs claim 120fps; no 30fps cap or CTA shimmer."),
            Transition("P2-4", "paywall_preview", "inspect Pro benefits copy", "accurate_v3_copy", "iOS/Android",
                       outcome(inv["BPR-13"] and inv["BPR-CLAIM-PARITY"]), 1,
                       "Paywall benefit list matches actual v3.1.1 rule & 24h open-count features across all 10 locales."),
        ],
        scores=p2_scores,
        dimension_breakdown=p2_breakdown,
        blockers=blockers_for(p2_rules),
        improvements=[
            "Android 10개 로케일 문자열에서 미구현 삭제 방지 표현 제거(BPR-CLAIM-PARITY).",
            "RoomDNS/Info.plist에 CADisableMinimumFrameDurationOnPhone=true 설정(BPR-120FPS).",
            "Focus 탭·온보딩에서 빠른 집중 셋팅 UI를 제거해 규칙 중심 화면으로 정리(BPR-NO-QUICK-FOCUS-SETUP).",
        ],
    )

    # P3: Multi-Rule Power User
    p3_rules = ["BPR-03", "BPR-09", "BPR-ENT", "BPR-FPS", "BPR-DEEP-ANDROID", "BPR-EXT-LOCK", "BPR-DEEP-ESCAPE", "BPR-CLAIM-PARITY", "BPR-EXT-EVENT", "BPR-120FPS", "BPR-OPEN-COUNT", "BPR-OPEN-COUNT-SYNC", "BPR-OPEN-COUNT-ROBUST", "BPR-PULL-TO-REFRESH"]
    p3_scores, p3_breakdown = score_dims(
        {
            "직관성": ["BPR-03", "BPR-CLAIM-PARITY", "BPR-PULL-TO-REFRESH"],
            "작동성": ["BPR-ENT", "BPR-DEEP-ANDROID", "BPR-DEEP-ESCAPE", "BPR-EXT-LOCK", "BPR-EXT-EVENT", "BPR-OPEN-COUNT", "BPR-OPEN-COUNT-SYNC", "BPR-OPEN-COUNT-ROBUST", "BPR-PULL-TO-REFRESH"],
            "신뢰": ["BPR-03", "BPR-DEEP-ESCAPE", "BPR-EXT-LOCK", "BPR-EXT-EVENT", "BPR-09", "BPR-OPEN-COUNT", "BPR-OPEN-COUNT-SYNC", "BPR-OPEN-COUNT-ROBUST"],
            "유료가치": ["BPR-ENT", "BPR-DEEP-ANDROID", "BPR-DEEP-ESCAPE", "BPR-FPS", "BPR-120FPS", "BPR-OPEN-COUNT", "BPR-OPEN-COUNT-ROBUST"],
        },
        ["ios_unit", "android_unit", "android_ui"],
    )
    p3 = PersonaReport(
        persona_id="P3",
        name="Multi-Rule Power User",
        summary="최대 10개 동시 규칙 + VPN 없는 하루 제한 + 앱별 24시간 실행 횟수 제한 + 선택형 150m 장소를 함께 쓰는 파워유저",
        transitions=[
            Transition("P3-1", "rules_tab", "stack Deep Lock + Flexible + Social 30m", "concurrent_active", "iOS/Android",
                       outcome(inv["BPR-03"]), 3,
                       "Overlapping rules merge targets and apply Deep Lock > 45s delay > Flexible in engine and UI."),
            Transition("P3-2", "shield_display", "open blocked app under Deep Lock", "shield_with_metadata", "iOS",
                       outcome(inv["BPR-ENT"]), 1,
                       "ShieldConfiguration/ShieldAction read group.com.exchip.roomdns to enforce Deep Lock UI & action."),
            Transition("P3-3", "boundary_tick", "daily threshold lock contention", "queued_then_reconciled", "iOS",
                       outcome(inv["BPR-EXT-LOCK"] and inv["BPR-EXT-EVENT"]), 0,
                       "Transient lock failure holds restrictions and queues daily threshold events for next reconcile."),
            Transition("P3-4", "android_deep_lock", "accessibility off or monitor toggle during Deep Lock", "deep_lock_persists", "Android",
                       outcome(inv["BPR-DEEP-ANDROID"] and inv["BPR-DEEP-ESCAPE"]), 0,
                       "Deep Lock survives onInterrupt, accessibility disconnect restore attempts, and stopPlaceMonitoring."),
            Transition("P3-5", "open_count_limit", "open capped app repeatedly across 24h rolling window", "per_app_cap_enforced", "iOS/Android",
                       outcome(inv["BPR-OPEN-COUNT"] and inv["BPR-OPEN-COUNT-SYNC"]), 1,
                       "Per-app 24h rolling open limits enforce live UI sync, immediate foreground/threshold re-lock, and auto-enable on rule save."),
        ],
        scores=p3_scores,
        dimension_breakdown=p3_breakdown,
        blockers=blockers_for(p3_rules),
        improvements=[
            "Android restoreByUser Deep Lock 보호를 connected 비의존으로 고정하고 stopPlaceMonitoring 분리(BPR-DEEP-ESCAPE).",
            "iOS 확장 쓰기 실패 시 일일 한도 임계 이벤트 대기열 기록 및 다음 reconcile 반영(BPR-EXT-EVENT).",
            "양 플랫폼 앱별 24시간 실행 횟수 제한(openLimit/OPEN_LIMIT) 실시간 싱크·즉시 재잠금·규칙 저장 자동 활성화(BPR-OPEN-COUNT, BPR-OPEN-COUNT-SYNC).",
        ],
    )

    # P4: Deep Lock / Error / Offline Recovery User
    p4_rules = ["BPR-02", "BPR-03", "BPR-08", "BPR-09", "BPR-ENT", "BPR-DEEP-ANDROID", "BPR-EXT-LOCK", "BPR-DEEP-ESCAPE", "BPR-DOWNGRADE", "BPR-EXT-EVENT", "BPR-OPEN-COUNT", "BPR-OPEN-COUNT-SYNC", "BPR-OPEN-COUNT-ROBUST"]
    p4_scores, p4_breakdown = score_dims(
        {
            "직관성": ["BPR-03", "BPR-08"],
            "작동성": ["BPR-02", "BPR-08", "BPR-DEEP-ESCAPE", "BPR-EXT-EVENT", "BPR-OPEN-COUNT", "BPR-OPEN-COUNT-SYNC", "BPR-OPEN-COUNT-ROBUST"],
            "신뢰": ["BPR-02", "BPR-03", "BPR-DEEP-ANDROID", "BPR-EXT-LOCK", "BPR-DOWNGRADE", "BPR-OPEN-COUNT", "BPR-OPEN-COUNT-SYNC", "BPR-OPEN-COUNT-ROBUST"],
            "유료가치": ["BPR-08", "BPR-ENT", "BPR-DEEP-ESCAPE", "BPR-OPEN-COUNT", "BPR-OPEN-COUNT-ROBUST"],
        },
        ["ios_unit", "android_unit", "android_ui"],
    )
    p4 = PersonaReport(
        persona_id="P4",
        name="Deep Lock / Error / Offline Recovery User",
        summary="Deep Lock 집중 중 권한 회수·만료·오프라인 오류 상태에서 안전하게 복구하고 문제를 신고하려는 사용자",
        transitions=[
            Transition("P4-1", "active_deep_lock_trial_expired", "trial expires mid-session", "free_emergency_restore", "iOS/Android",
                       outcome(inv["BPR-08"] and inv["BPR-DOWNGRADE"]), 1,
                       "Always-free Restore access stays reachable while expired excess rules pause cleanly."),
            Transition("P4-2", "active_deep_lock_mixed", "tap Restore access (Deep Lock + Flexible)", "accurate_partial_restore", "Android",
                       outcome(inv["BPR-03"] and inv["BPR-DEEP-ESCAPE"]), 1,
                       "Releases Flexible rule while keeping Deep Lock intact even if accessibility was toggled."),
            Transition("P4-3", "offline_error_state", "submit in-app bug report offline", "bounded_12s_timeout", "iOS/Android",
                       outcome(inv["BPR-02"]), 1,
                       "Both platforms time out cleanly after 12s instead of spinning forever offline."),
            Transition("P4-4", "open_count_with_deep_lock", "clock rollback, screen off, Offzone return, or open-count pass during Deep Lock", "no_bypass_and_persisted", "iOS/Android",
                       outcome(inv["BPR-OPEN-COUNT"] and inv["BPR-OPEN-COUNT-SYNC"]), 1,
                       "Open-count pass cannot bypass active Schedule/Deep Lock (strictlyBlocked), relocks cleanly on return/threshold, and survives clock rollback and restarts."),
        ],
        scores=p4_scores,
        dimension_breakdown=p4_breakdown,
        blockers=blockers_for(p4_rules),
        improvements=[
            "접근성 해제·모니터 끄기 경로의 Deep Lock 우회 차단(BPR-DEEP-ESCAPE).",
            "확장 쓰기 실패 이벤트 대기열(BPR-EXT-EVENT) 및 만료 다운그레이드 일시정지(BPR-DOWNGRADE).",
            "앱별 24시간 실행 횟수 제한의 시계 역행 방어(maxObserved), 즉시 이탈·재잠금 및 원장 폴백 보장(BPR-OPEN-COUNT, BPR-OPEN-COUNT-SYNC).",
        ],
    )

    # P5: Cross-Platform iOS/Android Billing & Feedback User
    p5_rules = ["BPR-01", "BPR-02", "BPR-04", "BPR-07", "BPR-08", "BPR-09", "BPR-10", "BPR-12", "BPR-13", "BPR-SLOP", "BPR-CLAIM-PARITY", "BPR-DOWNGRADE", "BPR-OUTCOME-FAIL", "BPR-NO-QUICK-FOCUS-SETUP"]
    p5_scores, p5_breakdown = score_dims(
        {
            "직관성": ["BPR-04", "BPR-07", "BPR-10", "BPR-SLOP", "BPR-NO-QUICK-FOCUS-SETUP"],
            "작동성": ["BPR-01", "BPR-02", "BPR-08", "BPR-OUTCOME-FAIL"],
            "신뢰": ["BPR-01", "BPR-07", "BPR-10", "BPR-CLAIM-PARITY", "BPR-OUTCOME-FAIL", "BPR-NO-QUICK-FOCUS-SETUP"],
            "유료가치": ["BPR-07", "BPR-12", "BPR-13", "BPR-DOWNGRADE"],
        },
        ["ios_unit", "android_unit", "functions_unit"],
    )
    p5 = PersonaReport(
        persona_id="P5",
        name="Cross-Platform Billing & Feedback User",
        summary="iOS와 Android를 오가며 구독·평생 이용권 구매, 복원, 웹 리딤, 피드백 제출을 사용하는 크로스플랫폼 사용자",
        transitions=[
            Transition("P5-1", "android_account_lifetime", "check Lifetime Pro status", "lifetime_badge_no_manage", "Android",
                       outcome(inv["BPR-07"]), 1,
                       "Android hides Manage subscription and shows Lifetime status, matching iOS."),
            Transition("P5-2", "cross_platform_offline", "cold launch offline with Lifetime Pro", "unlocked_home", "iOS/Android",
                       outcome(inv["BPR-01"] and inv["BPR-OUTCOME-FAIL"]), 0,
                       "Cached entitlement survives offline restarts and RC failures do not claim no Pro."),
            Transition("P5-3", "web_docs_and_redeem", "check pricing, docs schema & redeem page", "aligned_3_1_1", "Web",
                       outcome(inv["BPR-10"] and inv["BPR-NO-QUICK-FOCUS-SETUP"]), 0,
                       "All 22 HTML schemas report 3.1.3 with 0 broken links, $89.99 Lifetime pricing, and zero removed Quick Focus setup UI."),
            Transition("P5-4", "feedback_offline", "report billing issue offline", "bounded_timeout", "iOS/Android",
                       outcome(inv["BPR-02"]), 1,
                       "Offline feedback returns clear timeout error within 12s on both platforms."),
        ],
        scores=p5_scores,
        dimension_breakdown=p5_breakdown,
        blockers=blockers_for(p5_rules),
        improvements=[
            "RC 실패 시 Pro 없음 오분류 제거(BPR-OUTCOME-FAIL) 및 Android 미구현 문구 제거(BPR-CLAIM-PARITY).",
            "프로모션 코드 리딤 실패 시 pending→available 롤백은 functions/test/redeem-rollback.test.js로 검증.",
            "양 플랫폼 Focus 홈에서 제거된 빠른 집중 셋팅 UI가 재유입되지 않도록 차단(BPR-NO-QUICK-FOCUS-SETUP).",
        ],
    )

    return [p1, p2, p3, p4, p5]


def main() -> int:
    parser = argparse.ArgumentParser(description="Offzone permanent bug prevention & persona verification CI checker")
    parser.add_argument("--json-out", type=Path, default=None, help="Write structured JSON report to path")
    parser.add_argument("--strict", action="store_true", help="Exit 1 if any BPR invariant fails")
    parser.add_argument("--docs-only", action="store_true", help="Exit 1 if Web/docs invariants fail (BPR-10)")
    args = parser.parse_args()

    invariants = check_invariants()
    tests = detect_test_presence()
    personas = build_personas(invariants, tests)

    passed_count = sum(1 for i in invariants if i.passed)
    failed_count = len(invariants) - passed_count

    payload = {
        "target_version": "3.1.3 (20)",
        "passing_threshold": 85,
        "score_basis": "static_invariants_85pct_plus_test_presence_15pct",
        "score_disclaimer": SCORE_DISCLAIMER,
        "test_suites_detected": tests,
        "invariants": [i.__dict__ for i in invariants],
        "invariant_summary": {
            "total": len(invariants),
            "passed": passed_count,
            "failed": failed_count,
        },
        "personas": [
            {
                "id": p.persona_id,
                "name": p.name,
                "summary": p.summary,
                "scores": p.scores,
                "dimension_breakdown": p.dimension_breakdown,
                "average_score": p.avg_score,
                "passed": p.passed,
                "blockers": p.blockers,
                "improvements": p.improvements,
                "transitions": [t.__dict__ for t in p.transitions],
                "transition_summary": {
                    "total": len(p.transitions),
                    "pass": sum(1 for t in p.transitions if t.outcome == "PASS"),
                    "friction": sum(1 for t in p.transitions if t.outcome == "FRICTION"),
                    "fail": sum(1 for t in p.transitions if t.outcome == "FAIL"),
                    "total_taps": sum(t.taps for t in p.transitions),
                },
            }
            for p in personas
        ],
    }

    if args.json_out:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(json.dumps(payload, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")

    print("=== OFFZONE BUG PREVENTION & PERSONA CI CHECKER (v3.1.3 b20) ===")
    print(f"Invariants: {passed_count}/{len(invariants)} PASS ({failed_count} FAIL)")
    for inv in invariants:
        mark = "PASS" if inv.passed else "FAIL"
        print(f"  [{mark}] {inv.rule_id:<17} ({inv.platform}) {inv.title}")
        print(f"         {inv.evidence}")

    print("\nPersonas — 코드 정적 불변식 기반 점수 (실기기 UX 점수는 외부 감사/XCUITest/계측 테스트 참조):")
    print(f"  [Test suites detected] {tests}")
    for p in personas:
        verdict = "PASS" if p.passed else "FAIL"
        dims = ", ".join(
            f"{k}={v}({p.dimension_breakdown[k]['invariants_passed']})"
            for k, v in p.scores.items()
        )
        print(f"  [{verdict}] {p.persona_id} {p.name}: static_avg={p.avg_score} ({dims}) blockers={len(p.blockers)}")

    if args.docs_only:
        docs_ok = all(i.passed for i in invariants if i.platform == "Web")
        return 0 if docs_ok else 1
    if args.strict:
        return 0 if failed_count == 0 else 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
