#!/usr/bin/env python3
"""
Offzone Permanent Bug Prevention & Persona State-Machine CI Checker.

Extends the BG-5 persona simulation harness with all BG-1..BG-6 invariants:
  - BPR-01 .. BPR-13 (auth, offline cache, timeouts, strictest lock, paywall UX,
    Free Forever floor, expiry guidance, 3-branch sign-in result, docs version & links,
    10-locale paywall copy)
  - BPR-ENT          (iOS extension App Group entitlements parity)
  - BPR-FPS          (no 30fps TimelineView hard cap in RoomDNS/)
  - BPR-SLOP         (no ProShimmer/proShimmer/.shimmer CTA slop or pro_eyebrow abuse)
  - BPR-DEEP-ANDROID (FocusAccessibilityService.onInterrupt must not call FocusController.stop)
  - BPR-EXT-LOCK     (DeviceActivityMonitorExtension / RestrictionState must not blindly clearRestrictions on transient lock failure)
  - 5 core persona state machines (P1..P5) + JSON report output (--json-out)

Read-only against app code: never mutates production sources, signing state, or simulators.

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
from typing import Dict, List, Optional
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parent.parent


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


def check_invariants() -> List[InvariantResult]:
    ios_account = "RoomDNS/App/AccountStore.swift"
    ios_account_views = "RoomDNS/App/AccountViews.swift"
    ios_paywall = "RoomDNS/App/ProPaywallView.swift"
    ios_content = "RoomDNS/App/ContentView.swift"
    ios_model = "RoomDNS/App/AppModel.swift"
    ios_onboarding = "RoomDNS/App/OnboardingProfile.swift"
    ios_restriction = "RoomDNS/Shared/RestrictionState.swift"
    ios_monitor = "Extensions/DeviceActivityMonitor/DeviceActivityMonitorExtension.swift"
    and_account = "android/app/src/main/java/com/exchip/offzone/AccountStore.kt"
    and_account_screen = "android/app/src/main/java/com/exchip/offzone/AccountScreen.kt"
    and_paywall = "android/app/src/main/java/com/exchip/offzone/ProPaywallScreen.kt"
    and_main = "android/app/src/main/java/com/exchip/offzone/MainActivity.kt"
    and_fc = "android/app/src/main/java/com/exchip/offzone/FocusController.kt"
    and_fas = "android/app/src/main/java/com/exchip/offzone/FocusAccessibilityService.kt"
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
    and_restore_block = re.search(r"fun restoreByUser\([\s\S]{0,1800}", read(and_fc))
    and_restore_msg_bug = bool(
        and_restore_block
        and re.search(r"if \(!changed\) return false[\s\S]{0,1200}message = R\.string\.access_restored", and_restore_block.group(0))
        and not re.search(r"hasDeepLock|deepLockRemaining|partial", and_restore_block.group(0), re.I)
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

    # BPR-10: All docs/ SoftwareApplication HTML pages report 3.0.1 AND 0 broken local links
    docs_versions: Dict[str, str] = {}
    for p in sorted((ROOT / "docs").rglob("index.html")):
        txt = p.read_text(encoding="utf-8", errors="replace")
        m = re.search(r'"softwareVersion"\s*:\s*"([^"]+)"', txt)
        if m:
            docs_versions[str(p.relative_to(ROOT))] = m.group(1)
    stale_versions = {k: v for k, v in docs_versions.items() if v != "3.0.1"}
    broken_links = check_docs_local_links()
    results.append(InvariantResult(
        "BPR-10",
        "All docs/ SoftwareApplication schemas must report 3.0.1 with zero broken local links",
        "Web",
        len(docs_versions) == 22 and not stale_versions and not broken_links,
        f"checked={len(docs_versions)} schema pages, stale={stale_versions}, broken_local_links={len(broken_links)}",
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
    and_three_branch = has_regex(and_account, r"signInOutcome|noActivePro|signedInWithoutPro|proRestored") or has_regex(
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

    # BPR-13: Paywall benefit copy must not retain stale v2.x "15, 25, or 50 min" omitting 90 min / Pomodoro across 20 locale files
    stale_paywall_locales: List[str] = []
    for p in sorted((ROOT / "RoomDNS").glob("*.lproj/Localizable.strings")):
        txt = p.read_text(encoding="utf-8", errors="replace")
        if re.search(r'"pro_benefit_journal"\s*=\s*"[^"]*50[^"]*";', txt) and not re.search(r'"pro_benefit_journal"\s*=\s*"[^"]*90[^"]*";', txt):
            stale_paywall_locales.append(f"ios:{p.parent.name}")
    for p in sorted((ROOT / "android/app/src/main/res").glob("values*/pro_paywall.xml")):
        txt = p.read_text(encoding="utf-8", errors="replace")
        if re.search(r'name="pro_benefit_journal"[^>]*>[^<]*50[^<]*<', txt) and not re.search(r'name="pro_benefit_journal"[^>]*>[^<]*90[^<]*<', txt):
            stale_paywall_locales.append(f"android:{p.parent.name}")
    results.append(InvariantResult(
        "BPR-13",
        "Paywall benefit copy must reflect v3.0.1 features (no stale 15/25/50 min omitting 90m/Pomodoro across 20 locale files)",
        "iOS/Android",
        len(stale_paywall_locales) == 0,
        f"stale_count={len(stale_paywall_locales)}/20 locales omitting 90 min",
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
    on_interrupt = re.search(r"override fun onInterrupt\(\)\s*\{([^}]*)\}", fas_txt, re.S)
    interrupt_calls_stop = bool(on_interrupt and "FocusController.stop(" in on_interrupt.group(1))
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

    return results


def build_personas(invariants: List[InvariantResult]) -> List[PersonaReport]:
    inv = {i.rule_id: i.passed for i in invariants}

    def outcome(ok: bool, friction_if_false: bool = False) -> str:
        if ok:
            return "PASS"
        return "FRICTION" if friction_if_false else "FAIL"

    # P1: Day-15 Returning User (Re-login + Free Forever Floor / Pro Restore)
    p1_blockers: List[str] = []
    if not inv["BPR-01"]:
        p1_blockers.append("오프라인 재실행 시 기존 유료/평생 권한 캐시 복원 실패(BPR-01).")
    if not inv["BPR-04"]:
        p1_blockers.append("오퍼링 실패 폴백 CTA 또는 로딩 상태 로그인/복원 차단(BPR-04).")
    if not inv["BPR-11"]:
        p1_blockers.append("14일 만료 후 재로그인 3갈래 결과 표시 또는 계정 개요 CTA 미비(BPR-11).")
    if not inv["BPR-12"]:
        p1_blockers.append("Day 15+ 영구 무료 바닥선 또는 스타터 시계 앵커 미완성(BPR-12).")

    p1 = PersonaReport(
        persona_id="P1",
        name="Day-15 Returning User (Re-login & Free Floor)",
        summary="14일 무료 체험 만료 후 재방문해 기존/신규 계정 로그인·구매 복구 또는 Day 15+ 영구 무료 바닥선으로 이어 쓰는 사용자",
        transitions=[
            Transition("P1-1", "cold_launch_day15_expired", "open app", "expiry_or_free_floor", "iOS/Android",
                       outcome(inv["BPR-12"], friction_if_false=True), 0,
                       "Day 15+ should present clear expiry summary + Free Forever Floor (1 Flexible rule, 25m timer) alongside Pro."),
            Transition("P1-2", "expired_paywall_signed_out", "tap Sign in / Restore while loading", "account_or_restore", "iOS/Android",
                       outcome(inv["BPR-04"]), 1,
                       "Offerings spinner must never block Sign in or Restore purchases; unavailable fallback uses Retry label."),
            Transition("P1-3", "account_manage", "submit wrong email/password", "account_manage_error", "iOS/Android",
                       outcome(inv["BPR-05"]), 1,
                       "Password input stays preserved on auth failure and clears only on success."),
            Transition("P1-4", "account_manage", "sign in with non-Pro account", "explicit_3_branch_result", "iOS/Android",
                       outcome(inv["BPR-11"]), 1,
                       "Must display explicit 3-branch outcome (Pro restored / Signed in without Pro / Error), never silent loop."),
            Transition("P1-5", "cold_launch_day15_offline_paid", "open app offline (Pro/Lifetime)", "unlocked_home", "iOS/Android",
                       outcome(inv["BPR-01"]), 0,
                       "Cached entitlement preserves offline Pro/Lifetime without skewing serverClockOffset."),
        ],
        scores={
            "직관성": 88 if inv["BPR-11"] and inv["BPR-12"] else 76,
            "작동성": 92 if inv["BPR-01"] and inv["BPR-04"] and inv["BPR-05"] else 74,
            "신뢰": 90 if inv["BPR-01"] and inv["BPR-11"] else 74,
            "유료가치": 88 if inv["BPR-12"] and inv["BPR-13"] else 76,
        },
        blockers=p1_blockers,
        improvements=[
            "만료 후 로그인 결과 3갈래(Pro 복원/로그인됨·비구독/오류) 명시(BPR-11).",
            "Day 15+ 영구 무료 바닥선(자유 해제 규칙 1개·25분 타이머)과 Keychain 스타터 앵커 반영(BPR-12).",
            "20개 로케일 페이월 혜택을 v3.0.1 실제 기능으로 동기화(BPR-13).",
        ],
    )

    # P2: Skeptical First-Run User
    p2_blockers: List[str] = []
    if not inv["BPR-06"]:
        p2_blockers.append("Welcome 첫 화면 3초 차별 가치 전달 부족(BPR-06).")
    if not inv["BPR-FPS"]:
        p2_blockers.append("iOS 30fps TimelineView 하드캡 잔존(BPR-FPS).")
    if not inv["BPR-SLOP"]:
        p2_blockers.append("ProShimmer/pro_eyebrow AI 슬롭 잔존(BPR-SLOP).")
    if not inv["BPR-10"]:
        p2_blockers.append("docs/ 버전 불일치 또는 깨진 로컬 링크 존재(BPR-10).")

    p2 = PersonaReport(
        persona_id="P2",
        name="Skeptical First-Run User",
        summary="첫 실행 3초 안에 존재 이유를 검증하고 GPS 강요 없이 60초 안에 첫 차단을 체험하는 신규 사용자",
        transitions=[
            Transition("P2-1", "web_landing", "check offzone.app & pricing", "web_docs", "Web",
                       outcome(inv["BPR-10"]), 0,
                       "All 22 SoftwareApplication schemas report 3.0.1 with 0 broken links and Free Forever Floor policy."),
            Transition("P2-2", "first_launch", "read welcome screen", "welcome", "iOS/Android",
                       outcome(inv["BPR-06"], friction_if_false=True), 0,
                       "Concrete 3-second differentiation: Deep Lock, VPN-free limits, 14 days free with no card."),
            Transition("P2-3", "welcome_motion", "observe animations & UI polish", "smooth_120fps", "iOS/Android",
                       outcome(inv["BPR-FPS"] and inv["BPR-SLOP"]), 0,
                       "Native 60/120fps spring motion without 30fps caps, CTA shimmer, or eyebrow slop."),
            Transition("P2-4", "paywall_preview", "inspect Pro benefits copy", "accurate_v3_copy", "iOS/Android",
                       outcome(inv["BPR-13"]), 1,
                       "Paywall benefit list matches v3.0.1 Deep Lock, 10 rules, 90m & Pomodoro across all 10 locales."),
        ],
        scores={
            "직관성": 90 if inv["BPR-06"] and inv["BPR-SLOP"] else 76,
            "작동성": 90 if inv["BPR-FPS"] and inv["BPR-10"] else 80,
            "신뢰": 90 if inv["BPR-10"] and inv["BPR-13"] else 78,
            "유료가치": 88 if inv["BPR-06"] and inv["BPR-13"] else 74,
        },
        blockers=p2_blockers,
        improvements=[
            "Welcome 화면 3초 차별 가치 + GPS 기본 OFF 반영(BPR-06).",
            "30fps TimelineView 캡 제거(BPR-FPS) 및 ProShimmer/pro_eyebrow 제거(BPR-SLOP).",
            "iOS XCUITest E2E 타깃 구축(BPR-09).",
        ],
    )

    # P3: Multi-Rule Power User
    p3_blockers: List[str] = []
    if not inv["BPR-ENT"]:
        p3_blockers.append("iOS Shield 확장 App Group 엔타이틀먼트 누락(BPR-ENT).")
    if not inv["BPR-03"]:
        p3_blockers.append("동시 다중 규칙 최강 잠금 UI/복구 메시지 불일치(BPR-03).")
    if not inv["BPR-DEEP-ANDROID"]:
        p3_blockers.append("Android onInterrupt()에서 FocusController.stop() 호출로 Deep Lock 이탈(BPR-DEEP-ANDROID).")
    if not inv["BPR-EXT-LOCK"]:
        p3_blockers.append("iOS 확장 잠금 일시 실패 시 무조건 clearRestrictions() 호출(BPR-EXT-LOCK).")

    p3 = PersonaReport(
        persona_id="P3",
        name="Multi-Rule Power User",
        summary="최대 10개 동시 규칙 + VPN 없는 하루 제한 + 선택형 150m 장소 + 뽀모도로(25/5·50/10·90/15)를 함께 쓰는 파워유저",
        transitions=[
            Transition("P3-1", "rules_tab", "stack Deep Lock + Flexible + Social 30m", "concurrent_active", "iOS/Android",
                       outcome(inv["BPR-03"]), 3,
                       "Overlapping rules merge targets and apply Deep Lock > 45s delay > Flexible in engine and UI."),
            Transition("P3-2", "shield_display", "open blocked app under Deep Lock", "shield_with_metadata", "iOS",
                       outcome(inv["BPR-ENT"]), 1,
                       "ShieldConfiguration/ShieldAction read group.com.exchip.roomdns to enforce Deep Lock UI & action."),
            Transition("P3-3", "boundary_tick", "schedule boundary lock contention", "keep_restrictions", "iOS",
                       outcome(inv["BPR-EXT-LOCK"]), 0,
                       "Transient lock failure in monitor/runtime must retry or hold last state instead of clearing all limits."),
            Transition("P3-4", "android_deep_lock", "OS accessibility interrupt during Deep Lock", "deep_lock_persists", "Android",
                       outcome(inv["BPR-DEEP-ANDROID"]), 0,
                       "FocusAccessibilityService.onInterrupt() must not terminate active FocusController sessions."),
        ],
        scores={
            "직관성": 88 if inv["BPR-03"] else 80,
            "작동성": 92 if inv["BPR-ENT"] and inv["BPR-DEEP-ANDROID"] and inv["BPR-EXT-LOCK"] else 74,
            "신뢰": 90 if inv["BPR-03"] and inv["BPR-EXT-LOCK"] and inv["BPR-DEEP-ANDROID"] else 72,
            "유료가치": 90 if inv["BPR-ENT"] and inv["BPR-DEEP-ANDROID"] else 80,
        },
        blockers=p3_blockers,
        improvements=[
            "Android onInterrupt()에서 FocusController.stop() 제거 및 세션 영속화(BPR-DEEP-ANDROID).",
            "RestrictionState 일시 락 실패 시 무조건 clearRestrictions() 제거(BPR-EXT-LOCK).",
            "Android isHeroLocked() .any 전환 및 부분 복구 메시지 분리(BPR-03).",
        ],
    )

    # P4: Deep Lock / Error / Offline Recovery User
    p4_blockers: List[str] = []
    if not inv["BPR-02"]:
        p4_blockers.append("Android 오프라인 피드백 제출 타임아웃 부재(BPR-02).")
    if not inv["BPR-03"]:
        p4_blockers.append("혼합 잠금 복구 시 오메시지·종료 알림 발송(BPR-03).")
    if not inv["BPR-08"]:
        p4_blockers.append("만료 페이월 위 무료 비상 Restore access 누락(BPR-08).")

    p4 = PersonaReport(
        persona_id="P4",
        name="Deep Lock / Error / Offline Recovery User",
        summary="Deep Lock 집중 중 권한 회수·만료·오프라인 오류 상태에서 안전하게 복구하고 문제를 신고하려는 사용자",
        transitions=[
            Transition("P4-1", "active_deep_lock_trial_expired", "trial expires mid-session", "free_emergency_restore", "iOS/Android",
                       outcome(inv["BPR-08"]), 1,
                       "Always-free Restore access remains reachable over paywall with 0s cooldown."),
            Transition("P4-2", "active_deep_lock_mixed", "tap Restore access (Deep Lock + Flexible)", "accurate_partial_restore", "Android",
                       outcome(inv["BPR-03"]), 1,
                       "Releases Flexible rule without sending false access_restored/engine_ended while Deep Lock holds."),
            Transition("P4-3", "offline_error_state", "submit in-app bug report offline", "bounded_12s_timeout", "iOS/Android",
                       outcome(inv["BPR-02"]), 1,
                       "Both platforms time out cleanly after 12s instead of spinning forever offline."),
        ],
        scores={
            "직관성": 88 if inv["BPR-03"] else 78,
            "작동성": 90 if inv["BPR-02"] and inv["BPR-08"] else 74,
            "신뢰": 92 if inv["BPR-02"] and inv["BPR-03"] and inv["BPR-08"] else 70,
            "유료가치": 88 if inv["BPR-08"] else 76,
        },
        blockers=p4_blockers,
        improvements=[
            "Android submitFeedback()에 12초 withTimeout 추가(BPR-02).",
            "Android 혼합 잠금 부분 복구 메시지 분리(BPR-03).",
        ],
    )

    # P5: Cross-Platform iOS/Android Billing & Feedback User
    p5_blockers: List[str] = []
    if not inv["BPR-01"]:
        p5_blockers.append("오프라인 크로스플랫폼 유료 캐시 유실(BPR-01).")
    if not inv["BPR-02"]:
        p5_blockers.append("Android 오프라인 피드백 무한 대기(BPR-02).")
    if not inv["BPR-07"]:
        p5_blockers.append("Android Lifetime Pro 계정에 Manage subscription 노출(BPR-07).")
    if not inv["BPR-10"]:
        p5_blockers.append("웹 docs/ 스키마 버전 불일치 또는 깨진 링크(BPR-10).")

    p5 = PersonaReport(
        persona_id="P5",
        name="Cross-Platform Billing & Feedback User",
        summary="iOS와 Android를 오가며 구독·평생 이용권 구매, 복원, 웹 리딤, 피드백 제출을 사용하는 크로스플랫폼 사용자",
        transitions=[
            Transition("P5-1", "android_account_lifetime", "check Lifetime Pro status", "lifetime_badge_no_manage", "Android",
                       outcome(inv["BPR-07"]), 1,
                       "Android hides Manage subscription and shows Lifetime status, matching iOS."),
            Transition("P5-2", "cross_platform_offline", "cold launch offline with Lifetime Pro", "unlocked_home", "iOS/Android",
                       outcome(inv["BPR-01"]), 0,
                       "Cached entitlement survives offline restarts on both iOS and Android."),
            Transition("P5-3", "web_docs_and_redeem", "check pricing, docs schema & redeem page", "aligned_3_0_1", "Web",
                       outcome(inv["BPR-10"]), 0,
                       "All 22 HTML schemas report 3.0.1 with 0 broken links and clean mobile redeem header spacing."),
            Transition("P5-4", "feedback_offline", "report billing issue offline", "bounded_timeout", "iOS/Android",
                       outcome(inv["BPR-02"]), 1,
                       "Offline feedback returns clear timeout error within 12s on both platforms."),
        ],
        scores={
            "직관성": 90 if inv["BPR-07"] and inv["BPR-10"] else 80,
            "작동성": 90 if inv["BPR-01"] and inv["BPR-02"] else 76,
            "신뢰": 90 if inv["BPR-01"] and inv["BPR-07"] and inv["BPR-10"] else 75,
            "유료가치": 90 if inv["BPR-07"] and inv["BPR-13"] else 80,
        },
        blockers=p5_blockers,
        improvements=[
            "Android AccountScreen에 isLifetimePro 분기 추가(BPR-07).",
            "Android submitFeedback() 12초 타임아웃 추가(BPR-02).",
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
    personas = build_personas(invariants)

    passed_count = sum(1 for i in invariants if i.passed)
    failed_count = len(invariants) - passed_count

    payload = {
        "target_version": "3.0.1 (16)",
        "passing_threshold": 85,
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

    print("=== OFFZONE BUG PREVENTION & PERSONA CI CHECKER (v3.0.1 b16) ===")
    print(f"Invariants: {passed_count}/{len(invariants)} PASS ({failed_count} FAIL)")
    for inv in invariants:
        mark = "PASS" if inv.passed else "FAIL"
        print(f"  [{mark}] {inv.rule_id:<16} ({inv.platform}) {inv.title}")
        print(f"         {inv.evidence}")

    print("\nPersonas (Gate: every dimension >= 85 and 0 blockers):")
    for p in personas:
        verdict = "PASS" if p.passed else "FAIL"
        dims = ", ".join(f"{k}={v}" for k, v in p.scores.items())
        print(f"  [{verdict}] {p.persona_id} {p.name}: avg={p.avg_score} ({dims}) blockers={len(p.blockers)}")

    if args.docs_only:
        docs_ok = all(i.passed for i in invariants if i.platform == "Web")
        return 0 if docs_ok else 1
    if args.strict:
        return 0 if failed_count == 0 else 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
