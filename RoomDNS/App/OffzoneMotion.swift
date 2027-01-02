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
    var body: some View {
        ZStack {
            Color.roomFocusSanctuary
            LinearGradient(
                colors: [Color.white.opacity(0.06), Color.clear],
                startPoint: .top,
                endPoint: .bottom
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

    private let palette: [Color] = [.roomAccent, .roomWarning, .roomAccentInk, .roomOutline]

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
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var entered = false
    @State private var celebrating = false
    @State private var pulse = 0

    var body: some View {
        Button {
            pulse += 1
            guard !reduceMotion else { return }
            withAnimation(OffzoneMotion.focalBeat) {
                celebrating = true
            }
            Task { @MainActor in
                try? await Task.sleep(for: .milliseconds(900))
                withAnimation(OffzoneMotion.stateMorph) {
                    celebrating = false
                }
            }
        } label: {
            GeometryReader { geo in
                let w = geo.size.width
                let h = geo.size.height
                let visible = reduceMotion || entered
                ZStack {
                    Image(colorScheme == .dark ? "NookPixel-room-night" : "NookPixel-room-day")
                        .resizable()
                        .interpolation(.none)
                        .scaledToFill()
                        .frame(width: w, height: h)
                        .clipped()

                    let rugSize = w * 0.36
                    let towerSize = w * 0.25
                    let lampSize = w * 0.25
                    let plantSize = w * 0.20
                    let cushionSize = w * 0.20
                    let catSize = w * 0.24
                    let yarnSize = w * 0.12

                    Image("NookPixel-item-rug")
                        .resizable()
                        .interpolation(.none)
                        .scaledToFit()
                        .frame(width: rugSize, height: rugSize)
                        .position(x: w * 0.50, y: h * 0.89 - rugSize * 0.42)
                        .opacity(visible ? 1 : 0)

                    Image("NookPixel-item-tower")
                        .resizable()
                        .interpolation(.none)
                        .scaledToFit()
                        .frame(width: towerSize, height: towerSize)
                        .position(x: w * 0.16, y: h * 0.77 - towerSize * 0.42)
                        .opacity(visible ? 1 : 0)

                    Image("NookPixel-item-lamp")
                        .resizable()
                        .interpolation(.none)
                        .scaledToFit()
                        .frame(width: lampSize, height: lampSize)
                        .position(x: w * 0.73, y: h * 0.78 - lampSize * 0.42)
                        .opacity(visible ? 1 : 0)

                    Image("NookPixel-item-plant")
                        .resizable()
                        .interpolation(.none)
                        .scaledToFit()
                        .frame(width: plantSize, height: plantSize)
                        .position(x: w * 0.88, y: h * 0.74 - plantSize * 0.42)
                        .opacity(visible ? 1 : 0)

                    Image("NookPixel-item-cushion")
                        .resizable()
                        .interpolation(.none)
                        .scaledToFit()
                        .frame(width: cushionSize, height: cushionSize)
                        .position(x: w * 0.42, y: h * 0.86 - cushionSize * 0.42)
                        .opacity(visible ? 1 : 0)

                    Image(celebrating ? "NookPixel-cat-celebrate" : "NookPixel-cat-guard")
                        .resizable()
                        .interpolation(.none)
                        .scaledToFit()
                        .frame(width: catSize, height: catSize)
                        .scaleEffect(visible ? (celebrating ? 1.06 : 1.0) : 0.90, anchor: .bottom)
                        .position(x: w * 0.50, y: h * 0.88 - catSize * 0.44)

                    Image("NookPixel-item-yarn")
                        .resizable()
                        .interpolation(.none)
                        .scaledToFit()
                        .frame(width: yarnSize, height: yarnSize)
                        .position(x: w * 0.63, y: h * 0.89 - yarnSize * 0.42)
                        .opacity(visible ? 1 : 0)
                }
            }
            .aspectRatio(16.0 / 9.0, contentMode: .fit)
            .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 20, style: .continuous)
                    .strokeBorder(Color.roomOutline, lineWidth: 1.5)
            }
        }
        .buttonStyle(TactileButtonStyle(scale: 0.985))
        .sensoryFeedback(.selection, trigger: pulse)
        .frame(maxWidth: .infinity)
        .accessibilityLabel(roomString("Say hello to Nook Cat"))
        .accessibilityHint(roomString("welcome_preview_hint"))
        .task(id: reduceMotion) {
            if reduceMotion {
                entered = true
                return
            }
            entered = false
            do { try await Task.sleep(for: .milliseconds(80)) }
            catch { return }
            withAnimation(OffzoneMotion.focalBeat) {
                entered = true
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
