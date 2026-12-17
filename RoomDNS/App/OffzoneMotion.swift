import SwiftUI

enum OffzoneMotion {
    static let tactilePress = Animation.spring(duration: 0.22, bounce: 0.12)
    static let selectionSnap = Animation.snappy(duration: 0.26, extraBounce: 0.04)
    static let stateMorph = Animation.spring(duration: 0.44, bounce: 0.08)
    static let routePush = Animation.smooth(duration: 0.32)
    static let focalBeat = Animation.spring(duration: 0.56, bounce: 0.18)
    static let reduced = Animation.easeOut(duration: 0.12)
}

struct TactileButtonStyle: ButtonStyle {
    var scale: CGFloat = 0.97
    var emitsHaptic: Bool = true
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(!reduceMotion && isEnabled && configuration.isPressed ? scale : 1)
            .opacity(configuration.isPressed ? 0.9 : 1)
            .animation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.tactilePress, value: configuration.isPressed)
            .sensoryFeedback(
                .impact(flexibility: .rigid, intensity: 0.45),
                trigger: configuration.isPressed
            ) { _, pressed in
                emitsHaptic && isEnabled && pressed
            }
    }
}

struct ThresholdGlowView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        TimelineView(.animation(paused: reduceMotion || scenePhase != .active)) { timeline in
            let t = reduceMotion ? 0.0 : timeline.date.timeIntervalSinceReferenceDate
            let driftX = Float(sin(t * 0.42) * 0.08)
            let driftY = Float(cos(t * 0.35) * 0.06)

            MeshGradient(
                width: 3,
                height: 3,
                points: [
                    [0.0, 0.0], [0.5, 0.0], [1.0, 0.0],
                    [0.0, 0.5], [0.5 + driftX, 0.48 + driftY], [1.0, 0.5],
                    [0.0, 1.0], [0.5, 1.0], [1.0, 1.0]
                ],
                colors: [
                    Color.roomFocusSanctuary, Color.roomFocusSanctuary.opacity(0.92), Color(red: 0.16, green: 0.27, blue: 0.18),
                    Color(red: 0.18, green: 0.30, blue: 0.20), Color(red: 0.26, green: 0.40, blue: 0.28), Color.roomFocusSanctuary,
                    Color.roomFocusSanctuary, Color(red: 0.14, green: 0.24, blue: 0.16), Color.roomFocusSanctuary
                ]
            )
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

struct CanvasConfettiView: View {
    let trigger: Int
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @State private var startDate = Date()
    @State private var active = false

    private let palette: [Color] = [.roomAccent, .roomButter, .roomMint, .roomCard]

    var body: some View {
        if !reduceMotion {
            TimelineView(.animation(paused: !active || scenePhase != .active)) { context in
                Canvas { graphics, size in
                    let elapsed = context.date.timeIntervalSince(startDate)
                    let t = min(1.0, max(0.0, elapsed / 0.72))
                    guard active && t < 1.0 else { return }
                    let origin = CGPoint(x: size.width * 0.78, y: size.height * 0.45)
                    let fade = 1.0 - max(0.0, (t - 0.68) / 0.32)

                    for i in 0..<24 {
                        let angle = (-160.0 + Double((i * 47) % 140)) * .pi / 180.0
                        let reach = Double(90 + (i * 13) % 60) * t
                        let x = origin.x + cos(angle) * reach
                        let y = origin.y + sin(angle) * reach + 145.0 * t * t
                        let w: CGFloat = i % 2 == 0 ? 8 : 5
                        let h: CGFloat = i % 2 == 0 ? 4 : 5
                        let rect = CGRect(x: -w / 2, y: -h / 2, width: w, height: h)

                        graphics.drawLayer { layer in
                            layer.opacity = fade
                            layer.translateBy(x: x, y: y)
                            layer.rotate(by: .degrees(Double(i * 37) * t))
                            layer.fill(
                                Path(roundedRect: rect, cornerRadius: 1.5),
                                with: .color(palette[i % palette.count])
                            )
                        }
                    }
                }
            }
            .allowsHitTesting(false)
            .accessibilityHidden(true)
            .task(id: trigger) {
                guard trigger > 0 else { return }
                startDate = .now
                active = true
                do { try await Task.sleep(for: .milliseconds(740)) }
                catch { active = false; return }
                active = false
            }
        }
    }
}

struct WelcomeHeroPreview: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var spread = false
    @State private var pulse = 0

    private struct TileSpec {
        let index: Int
        let x: CGFloat
        let y: CGFloat
        let rotation: Double
        let size: CGFloat
    }

    private let specs: [TileSpec] = [
        .init(index: 1, x: -102, y: -58, rotation: -12, size: 60),
        .init(index: 2, x: 102, y: -62, rotation: 10, size: 56),
        .init(index: 3, x: -92, y: 66, rotation: 7, size: 58),
        .init(index: 4, x: 96, y: 68, rotation: -8, size: 62)
    ]

    var body: some View {
        Button {
            guard !reduceMotion else { return }
            pulse += 1
            spread = false
            withAnimation(OffzoneMotion.focalBeat) {
                spread = true
            }
        } label: {
            GeometryReader { geo in
                let scale = min(1.16, max(0.84, geo.size.width / 320))
                let expanded = reduceMotion || spread
                ZStack {
                    Circle()
                        .fill(Color.roomMint)
                        .frame(width: 214 * scale, height: 214 * scale)
                        .scaleEffect(expanded ? 1 : 0.86)

                    ForEach(specs, id: \.index) { spec in
                        Image("OffzonePro-tile-\(spec.index)")
                            .resizable()
                            .scaledToFit()
                            .frame(width: spec.size * scale, height: spec.size * scale)
                            .opacity(expanded ? 1 : 0.45)
                            .scaleEffect(expanded ? 1 : 0.65)
                            .rotationEffect(.degrees(expanded ? spec.rotation : 0))
                            .offset(
                                x: expanded ? spec.x * scale : 0,
                                y: expanded ? spec.y * scale : 0
                            )
                            .animation(
                                reduceMotion ? nil : OffzoneMotion.focalBeat.delay(Double(spec.index - 1) * 0.04),
                                value: spread
                            )
                    }

                    Image(OffzoneNookFullBody.welcome.assetName)
                        .resizable()
                        .scaledToFit()
                        .frame(height: 196 * scale)
                        .scaleEffect(expanded ? 1 : 0.94)
                        .animation(reduceMotion ? nil : OffzoneMotion.stateMorph, value: spread)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .buttonStyle(TactileButtonStyle(scale: 0.985))
        .sensoryFeedback(.selection, trigger: pulse)
        .frame(maxWidth: .infinity)
        .frame(height: 332)
        .background(Color.roomButter, in: RoundedRectangle(cornerRadius: 24))
        .accessibilityLabel(roomString("Say hello to Nook Cat"))
        .accessibilityHint(roomString("welcome_preview_hint"))
        .task(id: reduceMotion) {
            if reduceMotion {
                spread = true
                return
            }
            spread = false
            do { try await Task.sleep(for: .milliseconds(90)) }
            catch { return }
            withAnimation(OffzoneMotion.focalBeat) {
                spread = true
            }
        }
    }
}

struct SlidingSegmentPicker<Option: Identifiable & Hashable>: View {
    let options: [Option]
    @Binding var selection: Option
    let label: (Option) -> String
    var locked: (Option) -> Bool = { _ in false }
    var onSelect: (Option) -> Void = { _ in }
    @Namespace private var thumbNamespace
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        HStack(spacing: 4) {
            ForEach(options) { option in
                let isSelected = selection == option
                let isLocked = locked(option)
                Button {
                    RoomHaptics.selection()
                    if isLocked {
                        onSelect(option)
                    } else {
                        withAnimation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.selectionSnap) {
                            selection = option
                        }
                        onSelect(option)
                    }
                } label: {
                    HStack(spacing: 4) {
                        Text(label(option))
                            .lineLimit(1)
                            .minimumScaleFactor(0.72)
                        if isLocked {
                            Image(systemName: "lock.fill")
                                .font(.system(size: 11, weight: .semibold))
                                .accessibilityHidden(true)
                        }
                    }
                    .font(.suit(.subheadline, weight: isSelected ? .bold : .medium))
                    .foregroundStyle(isSelected ? Color.roomOnAccent : Color.roomInk)
                    .frame(maxWidth: .infinity, minHeight: 40)
                    .background {
                        if isSelected {
                            Capsule()
                                .fill(Color.roomAccent)
                                .matchedGeometryEffect(id: "segmentThumb", in: thumbNamespace)
                        }
                    }
                    .contentShape(Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(isSelected ? .isSelected : [])
            }
        }
        .padding(4)
        .background(Color.roomCanvas, in: Capsule())
        .overlay {
            Capsule().strokeBorder(Color.roomOutline, lineWidth: 1)
        }
    }
}
