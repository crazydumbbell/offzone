import SwiftUI

enum ProMotion {
    static let enter = OffzoneMotion.routePush
    static func entrance(_ seconds: Double) -> Animation { .spring(duration: max(0.24, seconds), bounce: 0.08) }
    static func state(duration: Double) -> Animation { .snappy(duration: max(0.18, duration), extraBounce: 0.04) }
    static let spring = OffzoneMotion.selectionSnap
}

private struct ProReveal: ViewModifier {
    let delay: Int
    let duration: Int
    let rise: CGFloat
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var visible = false
    func body(content: Content) -> some View {
        content.opacity(visible ? 1 : 0).offset(y: reduceMotion || visible ? 0 : rise)
            .task(id: reduceMotion) {
                visible = false
                if reduceMotion { withAnimation(OffzoneMotion.reduced) { visible = true }; return }
                do {
                    if delay > 0 { try await Task.sleep(for: .milliseconds(delay)) }
                    withAnimation(ProMotion.entrance(Double(duration) / 1000)) { visible = true }
                } catch { }
            }
    }
}

extension View {
    func proReveal(delay: Int = 0, duration: Int = 320, rise: CGFloat = 16) -> some View {
        modifier(ProReveal(delay: delay, duration: duration, rise: rise))
    }
}

struct ProInviteHero: View {
    var compact = false
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @State private var entered = false

    var body: some View {
        let animating = !reduceMotion && scenePhase == .active
        ZStack {
            Image(colorScheme == .dark ? "NookPixel-room-night" : "NookPixel-room-day")
                .resizable()
                .interpolation(.none)
                .scaledToFill()

            HStack(spacing: compact ? 10 : 18) {
                Image("NookPixel-item-tower")
                    .resizable()
                    .interpolation(.none)
                    .scaledToFit()
                    .frame(width: compact ? 52 : 76, height: compact ? 52 : 76)
                    .opacity(entered ? 1 : 0)

                Group {
                    if animating {
                        PhaseAnimator([false, true]) { lifted in
                            Image("NookPixel-cat-celebrate")
                                .resizable()
                                .interpolation(.none)
                                .scaledToFit()
                                .frame(width: compact ? 84 : 124, height: compact ? 84 : 124)
                                .offset(y: lifted ? -3 : 3)
                        } animation: { _ in
                            .easeInOut(duration: 1.5)
                        }
                    } else {
                        Image("NookPixel-cat-celebrate")
                            .resizable()
                            .interpolation(.none)
                            .scaledToFit()
                            .frame(width: compact ? 84 : 124, height: compact ? 84 : 124)
                    }
                }
                .scaleEffect(reduceMotion || entered ? 1 : 0.9)
                .opacity(entered ? 1 : 0)

                Image("NookPixel-item-lamp")
                    .resizable()
                    .interpolation(.none)
                    .scaledToFit()
                    .frame(width: compact ? 52 : 76, height: compact ? 52 : 76)
                    .opacity(entered ? 1 : 0)
            }
            .padding(.top, compact ? 18 : 34)
        }
        .frame(maxWidth: .infinity)
        .frame(height: compact ? 136 : 210)
        .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
        .overlay {
            RoundedRectangle(cornerRadius: 20, style: .continuous)
                .strokeBorder(Color.roomOutline, lineWidth: 1.5)
        }
        .accessibilityHidden(true)
        .task(id: reduceMotion) {
            entered = false
            withAnimation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.focalBeat) { entered = true }
        }
    }
}

struct ProRemindHero: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var drop = false
    @State private var badgeScale: CGFloat = 0
    @State private var ringTrigger = 0
    var body: some View {
        VStack(spacing: 12) {
            HStack(alignment: .center, spacing: 12) {
                Image(systemName: "bell.fill")
                    .font(.suit(.title3, weight: .semibold))
                    .foregroundStyle(Color.roomAccent)
                    .symbolEffect(.bounce, value: ringTrigger)
                    .frame(width: 40, height: 40)
                    .background(Color.roomMint, in: RoundedRectangle(cornerRadius: 10))
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 4) {
                    Text(roomString("pro_banner_title")).font(.suit(.subheadline, weight: .semibold))
                    Text(roomString("pro_banner_body")).font(.suit(.subheadline)).foregroundStyle(Color.roomInkSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }.frame(maxWidth: .infinity, alignment: .leading)
            }.padding(12).editorialPanel()
                .offset(y: reduceMotion || drop ? 0 : -56).opacity(drop ? 1 : 0)

            KeyframeAnimator(initialValue: 0.0, trigger: ringTrigger) { angle in
                HStack(spacing: 12) {
                    Image("NookPixel-cat-alert")
                        .resizable()
                        .interpolation(.none)
                        .scaledToFit()
                        .frame(width: 112, height: 112)
                    Image("NookPixel-item-clock")
                        .resizable()
                        .interpolation(.none)
                        .scaledToFit()
                        .frame(width: 76, height: 76)
                        .rotationEffect(.degrees(reduceMotion ? 0 : angle), anchor: .bottom)
                        .overlay(alignment: .topTrailing) {
                            Text("1").font(.suit(.caption, weight: .bold))
                                .foregroundStyle(Color.roomOnAccent)
                                .frame(width: 28, height: 28)
                                .background(Color.roomAccent, in: Circle())
                                .scaleEffect(reduceMotion ? 1 : badgeScale)
                                .offset(x: 4, y: -4)
                                .accessibilityHidden(true)
                        }
                }
                .padding(.horizontal, 24)
                .padding(.vertical, 20)
                .background(Color.roomAccentSoft, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                .overlay {
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .strokeBorder(Color.roomLine, lineWidth: 1.5)
                }
            } keyframes: { _ in
                KeyframeTrack {
                    CubicKeyframe(4.5, duration: 0.14)
                    CubicKeyframe(-4.0, duration: 0.16)
                    CubicKeyframe(2.5, duration: 0.16)
                    CubicKeyframe(-1.0, duration: 0.16)
                    SpringKeyframe(0.0, duration: 0.24, spring: .smooth)
                }
            }
            .frame(maxWidth: .infinity)
        }
        .task(id: reduceMotion) {
            drop = false
            badgeScale = reduceMotion ? 1 : 0
            if reduceMotion { withAnimation(OffzoneMotion.reduced) { drop = true }; return }
            do {
                try await Task.sleep(for: .milliseconds(160))
                withAnimation(OffzoneMotion.focalBeat) { drop = true }
                try await Task.sleep(for: .milliseconds(420))
                withAnimation(OffzoneMotion.selectionSnap) { badgeScale = 1 }
                ringTrigger += 1
            } catch { }
        }
    }
}

private struct ProRowHeights: PreferenceKey {
    static var defaultValue: [Int: CGFloat] = [:]
    static func reduce(value: inout [Int: CGFloat], nextValue: () -> [Int: CGFloat]) { value.merge(nextValue(), uniquingKeysWith: { _, new in new }) }
}

struct ProTrialTimeline: View {
    let days: [Int]
    let remind: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var fill: CGFloat = 0
    @State private var litCount = 0
    @State private var heights: [Int: CGFloat] = [:]
    var body: some View {
        VStack(alignment: .leading, spacing: 22) {
            ForEach(Array(days.enumerated()), id: \.offset) { i, day in
                let lit = i < litCount
                HStack(alignment: .top, spacing: 16) {
                    ProTimelineNode(icon: i == 0 ? "star.fill" : i == days.count - 1 ? "calendar" : "bell.fill", lit: lit)
                    VStack(alignment: .leading, spacing: 5) {
                        Text(i == 0 ? roomString("pro_how_today") : ProPlanMath.futureDayLabel(day))
                            .font(.suit(.headline, weight: lit ? .semibold : .medium))
                        Text(roomString(i == 0 ? "pro_how_today_body" : i == days.count - 1 ? "pro_how_end_body" : remind ? "pro_how_remind_body" : "pro_how_free_body"))
                            .font(.suit(.subheadline, weight: lit ? .semibold : .medium)).foregroundStyle(Color.roomInkSecondary)
                    }.opacity(lit ? 1 : 0.55).frame(maxWidth: .infinity, minHeight: 52, alignment: .leading)
                        .fixedSize(horizontal: false, vertical: true)
                        .animation(reduceMotion ? .linear(duration: 0.1) : ProMotion.state(duration: 0.18), value: lit)
                }
                .background(GeometryReader { geo in Color.clear.preference(key: ProRowHeights.self, value: [i: geo.size.height]) })
                .proReveal(delay: 200 + i * 90)
            }
        }
        .background(alignment: .topLeading) {
            let height = days.indices.dropLast().reduce(CGFloat(0)) { $0 + (heights[$1] ?? 52) + 22 }
            ZStack(alignment: .top) {
                Capsule().fill(Color.roomLine)
                Capsule().fill(Color.roomAccent).scaleEffect(x: 1, y: fill, anchor: .top)
            }.frame(width: 4, height: height).offset(x: 16, y: 18).accessibilityHidden(true)
        }
        .onPreferenceChange(ProRowHeights.self) { if heights != $0 { heights = $0 } }
        .padding(20).editorialPanel().proReveal(rise: 24)
        .task(id: reduceMotion) {
            fill = reduceMotion ? 1 : 0; litCount = reduceMotion ? days.count : 0
            guard !reduceMotion && !days.isEmpty else { return }
            do {
                try await Task.sleep(for: .milliseconds(240))
                withAnimation(OffzoneMotion.stateMorph) { fill = 1 }
                litCount = 1
                // Explicit thresholds include 1.0: the last node must finish fully lit.
                for i in 1..<days.count {
                    try await Task.sleep(for: .milliseconds(520))
                    withAnimation(OffzoneMotion.selectionSnap) {
                        litCount = i + 1
                    }
                }
            } catch { }
        }
        .accessibilityIdentifier("pro.timeline")
    }
}

private struct ProTimelineNode: View {
    let icon: String
    let lit: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var scale: CGFloat = 1
    var body: some View {
        Image(systemName: icon).font(.suit(.body, weight: .semibold)).foregroundStyle(Color.roomOnAccent)
            .opacity(lit ? 1 : 0).frame(width: 36, height: 36)
            .background(lit ? Color.roomAccent : Color.roomLine, in: Circle()).scaleEffect(reduceMotion ? 1 : scale)
            .animation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.selectionSnap, value: lit)
            .sensoryFeedback(.selection, trigger: lit) { _, isLit in isLit }
            .accessibilityHidden(true)
            .task(id: lit) {
                guard lit && !reduceMotion else { scale = 1; return }
                withAnimation(OffzoneMotion.selectionSnap) { scale = 1.14 }
                do { try await Task.sleep(for: .milliseconds(120)); withAnimation(OffzoneMotion.selectionSnap) { scale = 1 } } catch { }
            }
    }
}

struct ProPlanCard: View {
    let plan: ProPlanDisplay
    let selected: Bool
    let savings: Int?
    let perMonth: String?
    var lifetimeSubtitleKey: String = "pro_lifetime_plan_sub"
    let burst: Int
    var starterExpired: Bool = false
    let action: () -> Void
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var scale: CGFloat = 1
    var body: some View {
        Button(action: action) {
            HStack(alignment: .center, spacing: 10) {
                VStack(alignment: .leading, spacing: 4) {
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text(roomString(plan.lifetime ? "pro_lifetime" : (plan.annual ? "pro_yearly" : "pro_monthly")))
                            .font(.suit(.headline, weight: .semibold))
                            .fixedSize(horizontal: true, vertical: false)
                        Spacer(minLength: 4)
                        Text(plan.cadence)
                            .font(.suit(.subheadline, weight: .bold))
                            .monospacedDigit()
                            .foregroundStyle(Color.roomInk)
                            .lineLimit(1)
                            .minimumScaleFactor(0.85)
                    }
                    if plan.lifetime {
                        ViewThatFits(in: .horizontal) {
                            HStack(spacing: 6) {
                                oneTimeBadge
                                Text(roomString(lifetimeSubtitleKey))
                                    .font(.suit(.caption))
                                    .foregroundStyle(Color.roomInkSecondary)
                                    .lineLimit(1)
                            }
                            VStack(alignment: .leading, spacing: 4) {
                                oneTimeBadge
                                Text(roomString(lifetimeSubtitleKey))
                                    .font(.suit(.caption))
                                    .foregroundStyle(Color.roomInkSecondary)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                    } else if let savings {
                        ViewThatFits(in: .horizontal) {
                            HStack(spacing: 6) {
                                badges(savings)
                                if let perMonth {
                                    Text(roomString("pro_per_month", perMonth))
                                        .font(.suit(.caption))
                                        .monospacedDigit()
                                        .foregroundStyle(Color.roomInkSecondary)
                                        .lineLimit(1)
                                }
                            }
                            VStack(alignment: .leading, spacing: 4) {
                                badges(savings)
                                if let perMonth {
                                    Text(roomString("pro_per_month", perMonth))
                                        .font(.suit(.caption))
                                        .monospacedDigit()
                                        .foregroundStyle(Color.roomInkSecondary)
                                        .fixedSize(horizontal: false, vertical: true)
                                }
                            }
                        }
                    } else if let trial = plan.trialDays {
                        Text(roomString(starterExpired ? "pro_store_offer_then" : "pro_free_then", ProPlanMath.dayLabel(trial), plan.cadence))
                            .font(.suit(.caption))
                            .monospacedDigit()
                            .foregroundStyle(Color.roomInkSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
                ZStack {
                    Circle().strokeBorder(selected ? Color.roomAccent : Color.roomInkSecondary, lineWidth: 1.5)
                    Circle().fill(Color.roomAccent).frame(width: 12, height: 12).scaleEffect(selected ? 1 : 0)
                        .animation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.selectionSnap, value: selected)
                }.frame(width: 22, height: 22).accessibilityHidden(true)
            }.padding(.horizontal, 14).padding(.vertical, 10).frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
                .foregroundStyle(Color.roomInk).multilineTextAlignment(.leading)
                .background(selected ? Color.roomAccentSoft : Color.roomCard, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                .overlay { RoundedRectangle(cornerRadius: 18, style: .continuous).strokeBorder(selected ? Color.roomAccent : Color.roomLine, lineWidth: selected ? 2 : 1.5) }
                .animation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.selectionSnap, value: selected)
        }.buttonStyle(TactileButtonStyle(scale: 0.985, emitsHaptic: false)).scaleEffect(reduceMotion ? 1 : scale)
            .sensoryFeedback(.selection, trigger: selected) { _, isSelected in isSelected }
            .overlay { ProConfetti(trigger: burst) }
            .accessibilityAddTraits(selected ? .isSelected : []).accessibilityIdentifier(plan.lifetime ? "pro.lifetime" : (plan.annual ? "pro.annual" : "pro.monthly"))
            .task(id: selected) {
                guard selected && !reduceMotion else { scale = 1; return }
                withAnimation(OffzoneMotion.selectionSnap) { scale = 1.02 }
                do { try await Task.sleep(for: .milliseconds(110)); withAnimation(OffzoneMotion.selectionSnap) { scale = 1 } } catch { }
            }
    }
    private var oneTimeBadge: some View {
        Text(roomString("pro_one_time_badge"))
            .padding(.horizontal, 7).padding(.vertical, 2)
            .foregroundStyle(Color.roomWarning)
            .background(Color.roomButter, in: Capsule())
            .font(.suit(.caption2, weight: .bold))
            .lineLimit(1)
            .fixedSize(horizontal: true, vertical: false)
    }
    @ViewBuilder private func badges(_ savings: Int) -> some View {
        let content = Group {
            Text(roomString("pro_best_value"))
                .padding(.horizontal, 7).padding(.vertical, 2)
                .foregroundStyle(Color.roomOnAccent)
                .background(Color.roomAccent, in: Capsule())
                .fixedSize(horizontal: true, vertical: false)
            Text(roomString("pro_save", savings))
                .padding(.horizontal, 7).padding(.vertical, 2)
                .foregroundStyle(Color.roomWarning)
                .background(Color.roomButter, in: Capsule())
                .fixedSize(horizontal: true, vertical: false)
        }
        .font(.suit(.caption2, weight: .bold))
        .lineLimit(1)
        if dynamicTypeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 4) { content }
        } else {
            HStack(spacing: 6) { content }
        }
    }
}

struct ProConfetti: View {
    let trigger: Int
    var body: some View {
        CanvasConfettiView(trigger: trigger)
    }
}

struct ProDoneHero: View {
    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 24, style: .continuous)
                .fill(Color.roomAccentSoft)
                .frame(width: 196, height: 196)
                .overlay {
                    RoundedRectangle(cornerRadius: 24, style: .continuous)
                        .strokeBorder(Color.roomLine, lineWidth: 1.5)
                }
            Image("NookPixel-cat-celebrate")
                .resizable()
                .interpolation(.none)
                .scaledToFit()
                .frame(width: 148, height: 148)
        }.frame(maxWidth: .infinity).frame(height: 224).proReveal(duration: 420)
            .overlay { ProConfetti(trigger: 1) }.accessibilityHidden(true)
    }
}
