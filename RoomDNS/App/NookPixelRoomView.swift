import SwiftUI

struct NookPixelRoomView: View {
    @ObservedObject var habitat: RoomHabitatStore
    let needsSetup: Bool
    let isGuarding: Bool
    let isAlert: Bool

    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var shopPresented = false
    @State private var calmBehavior: CalmBehavior = .napCushion
    @State private var catPosition: CGPoint = CGPoint(x: 0.44, y: 0.78)
    @State private var facingLeft = false
    @State private var isWalking = false
    @State private var celebrating = false
    @State private var tapReacting = false
    @State private var squishActive = false
    @State private var heartPopID = 0
    @State private var showHeart = false
    @State private var showRewardToast = false
    @State private var rewardToastAmount = 0
    @State private var loopStep = 0

    private enum CalmBehavior: Equatable {
        case napCushion
        case playYarn
        case perchTower
        case watchFishbowl
        case stroll
        case idle
    }

    private var isNightScene: Bool {
        colorScheme == .dark || isGuarding
    }

    private var activeCatAsset: String {
        if needsSetup { return "NookPixel-cat-sleepy" }
        if isGuarding { return "NookPixel-cat-guard" }
        if isAlert { return "NookPixel-cat-alert" }
        if celebrating { return "NookPixel-cat-celebrate" }
        if tapReacting { return "NookPixel-cat-play" }
        if isWalking { return "NookPixel-cat-walk" }
        switch calmBehavior {
        case .napCushion: return "NookPixel-cat-nap"
        case .playYarn: return "NookPixel-cat-play"
        case .perchTower, .watchFishbowl, .stroll, .idle: return "NookPixel-cat-idle"
        }
    }

    private var activeCatPosition: CGPoint {
        if needsSetup { return CGPoint(x: 0.48, y: 0.86) }
        if isGuarding { return CGPoint(x: 0.50, y: 0.88) }
        if isAlert { return CGPoint(x: 0.50, y: 0.88) }
        if celebrating { return CGPoint(x: 0.50, y: 0.86) }
        return catPosition
    }

    private var statusText: String {
        if needsSetup { return roomString("room_status_sleepy") }
        if isGuarding { return roomString("room_status_guarding") }
        if isAlert { return roomString("room_status_alert") }
        if celebrating { return roomString("room_status_celebrate") }
        if tapReacting { return roomString("room_status_play_yarn") }
        if isWalking { return roomString("room_status_strolling") }
        switch calmBehavior {
        case .napCushion: return roomString("room_status_nap_cushion")
        case .playYarn: return roomString("room_status_play_yarn")
        case .perchTower: return roomString("room_status_perch_tower")
        case .watchFishbowl: return roomString("room_status_watch_fishbowl")
        case .stroll: return roomString("room_status_strolling")
        case .idle: return roomString("room_status_calm")
        }
    }

    private var statusDotColor: Color {
        if needsSetup { return .roomWarning }
        if isGuarding { return .roomDanger }
        if isAlert { return .roomWarning }
        return .roomAccent
    }

    private var autonomousLoopKey: String {
        let placedKey = habitat.placedIDs.map(\.rawValue).sorted().joined(separator: ",")
        return "\(scenePhase == .active)-\(reduceMotion)-\(needsSetup)-\(isGuarding)-\(isAlert)-\(placedKey)"
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ZStack {
                GeometryReader { geo in
                    let w = geo.size.width
                    let h = geo.size.height
                    let placedSpecs = habitat.placedSpecsSorted
                    let catSize = w * 0.24
                    let pos = activeCatPosition
                    let catCenterY = h * pos.y - catSize * 0.44

                    ZStack {
                        Image(isNightScene ? "NookPixel-room-night" : "NookPixel-room-day")
                            .resizable()
                            .interpolation(.none)
                            .scaledToFill()
                            .frame(width: w, height: h)
                            .clipped()

                        if isNightScene && habitat.placedIDs.contains(.lamp) {
                            let lampSpec = RoomItemSpec.spec(for: .lamp)
                            let lampSlot = lampSpec.resolvedSlot(placedIDs: habitat.placedIDs)
                            let lampSize = w * lampSpec.sizeFraction
                            RadialGradient(
                                colors: [
                                    Color(red: 1.0, green: 0.85, blue: 0.50).opacity(0.32),
                                    Color(red: 1.0, green: 0.82, blue: 0.45).opacity(0.12),
                                    Color.clear
                                ],
                                center: .center,
                                startRadius: w * 0.02,
                                endRadius: w * 0.24
                            )
                            .frame(width: w * 0.46, height: h * 0.65)
                            .position(x: w * lampSlot.x, y: h * lampSlot.y - lampSize * 0.48)
                            .allowsHitTesting(false)
                        }

                        ForEach(placedSpecs.filter { $0.zOrder <= 2 }) { spec in
                            furnitureView(spec, width: w, height: h)
                        }

                        Image(activeCatAsset)
                            .resizable()
                            .interpolation(.none)
                            .scaledToFit()
                            .frame(width: catSize, height: catSize)
                            .scaleEffect(x: facingLeft && !needsSetup && !isGuarding && !isAlert && !celebrating ? -1 : 1, y: 1)
                            .scaleEffect(
                                x: squishActive ? 1.09 : 1.0,
                                y: squishActive ? 0.90 : 1.0,
                                anchor: .bottom
                            )
                            .position(x: w * pos.x, y: catCenterY)
                            .animation(
                                reduceMotion ? nil : .spring(duration: 0.85, bounce: 0.14),
                                value: pos
                            )
                            .animation(
                                reduceMotion ? nil : .spring(duration: 0.22, bounce: 0.42),
                                value: squishActive
                            )

                        ForEach(placedSpecs.filter { $0.zOrder >= 3 }) { spec in
                            furnitureView(spec, width: w, height: h)
                        }

                        if (showHeart || celebrating) && !needsSetup && !isGuarding && !isAlert {
                            PixelHeartView()
                                .frame(width: 22, height: 20)
                                .position(x: w * pos.x, y: max(24, catCenterY - catSize * 0.56))
                                .transition(reduceMotion ? .opacity : .scale(scale: 0.4).combined(with: .opacity))
                                .allowsHitTesting(false)
                        }
                    }
                    .contentShape(Rectangle())
                    .onTapGesture {
                        handleRoomTap()
                    }
                }

                VStack {
                    HStack(alignment: .center, spacing: 8) {
                        HStack(spacing: 5) {
                            Image(systemName: "star.fill")
                                .font(.system(size: 11, weight: .bold))
                                .foregroundStyle(Color(red: 0.98, green: 0.78, blue: 0.24))
                                .accessibilityHidden(true)
                            Text("\(habitat.credits)")
                                .font(.suit(.caption, weight: .bold))
                                .monospacedDigit()
                                .foregroundStyle(Color.white)
                                .contentTransition(.numericText())
                            if showRewardToast && rewardToastAmount > 0 {
                                Text("+\(rewardToastAmount)")
                                    .font(.suit(.caption2, weight: .bold))
                                    .monospacedDigit()
                                    .foregroundStyle(Color(red: 0.20, green: 0.83, blue: 0.60))
                                    .transition(.opacity.combined(with: .move(edge: .trailing)))
                            }
                        }
                        .padding(.horizontal, 11)
                        .padding(.vertical, 6)
                        .background(Color.black.opacity(0.68), in: Capsule())
                        .overlay {
                            Capsule().strokeBorder(Color.white.opacity(0.16), lineWidth: 1)
                        }
                        .accessibilityElement(children: .combine)
                        .accessibilityLabel(roomString("room_credits_a11y", habitat.credits))
                        .accessibilityIdentifier("nookRoom.creditsBadge")

                        Spacer(minLength: 8)

                        Button {
                            RoomHaptics.selection()
                            shopPresented = true
                        } label: {
                            HStack(spacing: 5) {
                                Image(systemName: "paintbrush.pointed.fill")
                                    .font(.system(size: 11, weight: .bold))
                                    .accessibilityHidden(true)
                                Text(roomString("room_decorate_cta"))
                                    .font(.suit(.caption, weight: .bold))
                                    .lineLimit(1)
                                    .minimumScaleFactor(0.8)
                            }
                            .foregroundStyle(Color.roomOnAccent)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background {
                                ZStack {
                                    Capsule()
                                        .fill(Color.roomAccentLip)
                                        .offset(y: 2)
                                    Capsule()
                                        .fill(Color.roomAccent)
                                }
                            }
                            .padding(.bottom, 2)
                        }
                        .buttonStyle(TactileButtonStyle(scale: 0.96, emitsHaptic: false))
                        .accessibilityIdentifier("nookRoom.decorateButton")
                    }
                    .padding(.horizontal, 12)
                    .padding(.top, 10)

                    Spacer(minLength: 0)
                }
            }
            .aspectRatio(16.0 / 9.0, contentMode: .fit)
            .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 20, style: .continuous)
                    .strokeBorder(Color.roomOutline, lineWidth: 1.5)
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("nookRoom.diorama")

            HStack(spacing: 8) {
                Circle()
                    .fill(statusDotColor)
                    .frame(width: 8, height: 8)
                    .accessibilityHidden(true)
                Text(statusText)
                    .font(.suit(.footnote, weight: .semibold))
                    .foregroundStyle(Color.roomInkSecondary)
                    .lineLimit(1)
                Spacer(minLength: 8)
                Text("\(habitat.placedIDs.count)/\(RoomItemID.allCases.count)")
                    .font(.suit(.footnote, weight: .bold))
                    .monospacedDigit()
                    .foregroundStyle(Color.roomInkSecondary)
                    .accessibilityIdentifier("nookRoom.placedCount")
            }
            .padding(.horizontal, 4)
        }
        .sheet(isPresented: $shopPresented) {
            NookRoomShopSheet(habitat: habitat)
                .presentationDetents([.large])
                .presentationCornerRadius(24)
        }
        .onAppear {
            seedInitialCalmState()
#if DEBUG
            if ProcessInfo.processInfo.arguments.contains("-offzonePreviewRoomShop") {
                shopPresented = true
            }
#endif
        }
        .onChange(of: habitat.recentRewardTick) { _, _ in
            guard habitat.recentRewardDelta > 0 else { return }
            rewardToastAmount = habitat.recentRewardDelta
            withAnimation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.selectionSnap) {
                celebrating = true
                showRewardToast = true
            }
        }
        .task(id: habitat.recentRewardTick) {
            guard habitat.recentRewardTick > 0, celebrating else { return }
            do { try await Task.sleep(for: .milliseconds(3500)) }
            catch { return }
            withAnimation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.stateMorph) {
                celebrating = false
                showRewardToast = false
            }
        }
        .task(id: heartPopID) {
            guard heartPopID > 0 else { return }
            do { try await Task.sleep(for: .milliseconds(1500)) }
            catch { return }
            withAnimation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.stateMorph) {
                showHeart = false
                tapReacting = false
            }
        }
        .task(id: autonomousLoopKey) {
            seedInitialCalmState()
            guard scenePhase == .active, !reduceMotion, !needsSetup, !isGuarding, !isAlert else {
                isWalking = false
                return
            }
            while !Task.isCancelled {
                let waitSeconds = 5 + (loopStep % 4)
                do { try await Task.sleep(for: .seconds(waitSeconds)) }
                catch { return }
                guard !Task.isCancelled, scenePhase == .active, !needsSetup, !isGuarding, !isAlert else { return }
                loopStep &+= 1
                await advanceCalmBehavior()
            }
        }
    }

    private func furnitureView(_ spec: RoomItemSpec, width: CGFloat, height: CGFloat) -> some View {
        let slot = spec.resolvedSlot(placedIDs: habitat.placedIDs)
        let size = width * spec.sizeFraction
        let centerY = spec.id == .clock ? height * slot.y : height * slot.y - size * 0.42
        return Image(spec.assetName)
            .resizable()
            .interpolation(.none)
            .scaledToFit()
            .frame(width: size, height: size)
            .position(x: width * slot.x, y: centerY)
            .allowsHitTesting(false)
    }

    private func seedInitialCalmState() {
        if habitat.placedIDs.contains(.cushion) {
            calmBehavior = .napCushion
            catPosition = CGPoint(x: 0.44, y: 0.83)
            facingLeft = false
        } else if habitat.placedIDs.contains(.yarn) {
            calmBehavior = .playYarn
            catPosition = CGPoint(x: 0.56, y: 0.87)
            facingLeft = false
        } else {
            calmBehavior = .idle
            catPosition = CGPoint(x: 0.50, y: 0.87)
            facingLeft = false
        }
        isWalking = false
    }

    private func advanceCalmBehavior() async {
        var candidates: [CalmBehavior] = [.stroll]
        if habitat.placedIDs.contains(.cushion) { candidates.append(.napCushion) }
        if habitat.placedIDs.contains(.yarn) { candidates.append(.playYarn) }
        if habitat.placedIDs.contains(.tower) { candidates.append(.perchTower) }
        if habitat.placedIDs.contains(.fishbowl) { candidates.append(.watchFishbowl) }

        let filtered = candidates.filter { $0 != calmBehavior }
        let pool = filtered.isEmpty ? candidates : filtered
        let next = pool[loopStep % pool.count]

        let target: CGPoint
        switch next {
        case .napCushion:
            target = CGPoint(x: 0.44, y: 0.83)
        case .playYarn:
            target = CGPoint(x: 0.56, y: 0.87)
        case .perchTower:
            target = CGPoint(x: 0.15, y: 0.59)
        case .watchFishbowl:
            let bowlSlot = RoomItemSpec.spec(for: .fishbowl).resolvedSlot(placedIDs: habitat.placedIDs)
            target = CGPoint(x: max(0.64, bowlSlot.x - 0.10), y: 0.85)
        case .stroll:
            let floorStops: [CGFloat] = [0.28, 0.42, 0.58, 0.70]
            let x = floorStops[loopStep % floorStops.count]
            target = CGPoint(x: x, y: 0.87)
        case .idle:
            target = CGPoint(x: 0.50, y: 0.87)
        }

        let goingLeft = target.x < catPosition.x - 0.01
        let moved = abs(target.x - catPosition.x) > 0.02 || abs(target.y - catPosition.y) > 0.02

        if moved {
            facingLeft = goingLeft
            isWalking = true
            withAnimation(.spring(duration: 0.9, bounce: 0.14)) {
                catPosition = target
            }
            do { try await Task.sleep(for: .milliseconds(860)) }
            catch { return }
            isWalking = false
        }

        if next == .watchFishbowl {
            facingLeft = false
        } else if next == .napCushion {
            facingLeft = false
        }
        calmBehavior = next
    }

    private func handleRoomTap() {
        RoomHaptics.lightImpact()
        if !reduceMotion {
            squishActive = true
            Task { @MainActor in
                try? await Task.sleep(for: .milliseconds(160))
                squishActive = false
            }
        }
        withAnimation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.selectionSnap) {
            showHeart = true
            if !needsSetup && !isGuarding && !isAlert {
                tapReacting = true
            }
        }
        heartPopID &+= 1
    }
}

private struct PixelHeartView: View {
    private let rows: [[Int]] = [
        [0, 1, 1, 0, 0, 1, 1, 0],
        [1, 2, 1, 1, 1, 1, 1, 1],
        [1, 1, 1, 1, 1, 1, 1, 1],
        [1, 1, 1, 1, 1, 1, 1, 1],
        [0, 1, 1, 1, 1, 1, 1, 0],
        [0, 0, 1, 1, 1, 1, 0, 0],
        [0, 0, 0, 1, 1, 0, 0, 0]
    ]

    var body: some View {
        Canvas { context, size in
            let cols = 8
            let rowCount = rows.count
            let cell = min(size.width / CGFloat(cols), size.height / CGFloat(rowCount))
            let offsetX = (size.width - cell * CGFloat(cols)) / 2
            let offsetY = (size.height - cell * CGFloat(rowCount)) / 2

            for (r, row) in rows.enumerated() {
                for (c, val) in row.enumerated() where val > 0 {
                    let rect = CGRect(
                        x: offsetX + CGFloat(c) * cell,
                        y: offsetY + CGFloat(r) * cell,
                        width: ceil(cell),
                        height: ceil(cell)
                    )
                    let color: Color = val == 2
                        ? Color.white.opacity(0.92)
                        : Color(red: 0.94, green: 0.25, blue: 0.37)
                    context.fill(Path(rect), with: .color(color))
                }
            }
        }
        .accessibilityHidden(true)
    }
}

struct NookRoomShopSheet: View {
    @ObservedObject var habitat: RoomHabitatStore
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var notice: String?

    private var columns: [GridItem] {
        if dynamicTypeSize.isAccessibilitySize {
            return [GridItem(.flexible())]
        }
        return [
            GridItem(.flexible(), spacing: 12),
            GridItem(.flexible(), spacing: 12)
        ]
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    VStack(alignment: .leading, spacing: 8) {
                        ViewThatFits(in: .horizontal) {
                            HStack(spacing: 12) {
                                HStack(spacing: 6) {
                                    Image(systemName: "star.fill")
                                        .font(.suit(.subheadline, weight: .bold))
                                        .foregroundStyle(Color.roomWarning)
                                        .accessibilityHidden(true)
                                    Text("\(habitat.credits)")
                                        .font(.suit(.title2, weight: .bold))
                                        .monospacedDigit()
                                        .foregroundStyle(Color.roomInk)
                                        .contentTransition(.numericText())
                                    Text(roomString("room_shop_credits_label"))
                                        .font(.suit(.subheadline, weight: .medium))
                                        .foregroundStyle(Color.roomInkSecondary)
                                        .lineLimit(1)
                                }
                                Spacer(minLength: 8)
                                Text(roomString("room_shop_placed_progress", habitat.placedIDs.count, RoomItemID.allCases.count))
                                    .font(.suit(.subheadline, weight: .semibold))
                                    .monospacedDigit()
                                    .foregroundStyle(Color.roomAccentInk)
                                    .lineLimit(1)
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 5)
                                    .background(Color.roomAccentSoft, in: Capsule())
                            }
                            VStack(alignment: .leading, spacing: 6) {
                                HStack(spacing: 6) {
                                    Image(systemName: "star.fill")
                                        .font(.suit(.subheadline, weight: .bold))
                                        .foregroundStyle(Color.roomWarning)
                                        .accessibilityHidden(true)
                                    Text("\(habitat.credits)")
                                        .font(.suit(.title2, weight: .bold))
                                        .monospacedDigit()
                                        .foregroundStyle(Color.roomInk)
                                        .contentTransition(.numericText())
                                    Text(roomString("room_shop_credits_label"))
                                        .font(.suit(.subheadline, weight: .medium))
                                        .foregroundStyle(Color.roomInkSecondary)
                                }
                                Text(roomString("room_shop_placed_progress", habitat.placedIDs.count, RoomItemID.allCases.count))
                                    .font(.suit(.subheadline, weight: .semibold))
                                    .monospacedDigit()
                                    .foregroundStyle(Color.roomAccentInk)
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 5)
                                    .background(Color.roomAccentSoft, in: Capsule())
                            }
                        }

                        Text(roomString("room_shop_earn_hint"))
                            .font(.suit(.footnote))
                            .foregroundStyle(Color.roomInkSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(16)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .editorialPanel(.roomCard, cornerRadius: 18)

                    if let notice {
                        Text(notice)
                            .font(.suit(.subheadline, weight: .semibold))
                            .foregroundStyle(Color.roomWarning)
                            .fixedSize(horizontal: false, vertical: true)
                            .padding(14)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .editorialPanel(.roomButter, cornerRadius: 14, outlined: false)
                    }

                    LazyVGrid(columns: columns, spacing: 12) {
                        ForEach(RoomItemSpec.catalog) { spec in
                            itemCard(spec)
                        }
                    }
                }
                .frame(maxWidth: 560, alignment: .leading)
                .padding(.horizontal, 20)
                .padding(.top, 12)
                .padding(.bottom, 28)
                .frame(maxWidth: .infinity)
            }
            .background(Color.roomCanvas)
            .navigationTitle(roomString("room_shop_title"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button(roomString("Done")) { dismiss() }
                        .accessibilityIdentifier("nookShop.done")
                }
            }
        }
        .tint(Color.roomAccent)
        .accessibilityIdentifier("nookShop.sheet")
    }

    private func itemCard(_ spec: RoomItemSpec) -> some View {
        let isUnlocked = habitat.unlockedIDs.contains(spec.id)
        let isPlaced = habitat.placedIDs.contains(spec.id)
        let canAfford = habitat.credits >= spec.cost

        return Button {
            handleItemTap(spec)
        } label: {
            VStack(spacing: 10) {
                ZStack {
                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                        .fill(isPlaced ? Color.roomAccentSoft : Color.roomCanvas)
                    let previewSize: CGFloat = spec.id == .rug ? 86 : 72
                    Image(spec.assetName)
                        .resizable()
                        .interpolation(.none)
                        .scaledToFit()
                        .frame(width: previewSize, height: previewSize)
                        .opacity(isUnlocked || canAfford ? 1.0 : 0.65)
                }
                .frame(height: 92)

                Text(roomString(spec.id.titleKey))
                    .font(.suit(.subheadline, weight: .bold))
                    .foregroundStyle(Color.roomInk)
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)

                itemStatusPill(spec: spec, isUnlocked: isUnlocked, isPlaced: isPlaced, canAfford: canAfford)
            }
            .padding(12)
            .frame(maxWidth: .infinity)
            .background(Color.roomCard, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .strokeBorder(isPlaced ? Color.roomAccent : Color.roomLine, lineWidth: 1.5)
            }
        }
        .buttonStyle(TactileButtonStyle(scale: 0.97, emitsHaptic: false))
        .accessibilityIdentifier("nookShop.item.\(spec.id.rawValue)")
    }

    @ViewBuilder
    private func itemStatusPill(spec: RoomItemSpec, isUnlocked: Bool, isPlaced: Bool, canAfford: Bool) -> some View {
        if isPlaced {
            HStack(spacing: 4) {
                Image(systemName: "checkmark")
                    .font(.system(size: 10, weight: .bold))
                    .accessibilityHidden(true)
                Text(roomString("room_shop_placed"))
                    .lineLimit(1)
                    .minimumScaleFactor(0.78)
            }
            .font(.suit(.caption, weight: .bold))
            .foregroundStyle(Color.roomAccentInk)
            .padding(.horizontal, 8)
            .frame(maxWidth: .infinity, minHeight: 32)
            .background(Color.roomAccentSoft, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        } else if isUnlocked {
            Text(roomString("room_shop_place"))
                .lineLimit(1)
                .minimumScaleFactor(0.78)
                .font(.suit(.caption, weight: .bold))
                .foregroundStyle(Color.roomInk)
                .padding(.horizontal, 8)
                .frame(maxWidth: .infinity, minHeight: 32)
                .background(Color.roomMint, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        } else {
            HStack(spacing: 4) {
                Image(systemName: "star.fill")
                    .font(.system(size: 10, weight: .bold))
                    .foregroundStyle(canAfford ? Color.roomOnAccent : Color.roomInkSecondary)
                    .accessibilityHidden(true)
                Text("\(spec.cost)")
                    .monospacedDigit()
            }
            .font(.suit(.caption, weight: .bold))
            .foregroundStyle(canAfford ? Color.roomOnAccent : Color.roomInkSecondary)
            .padding(.horizontal, 8)
            .frame(maxWidth: .infinity, minHeight: 32)
            .background(
                canAfford ? Color.roomAccent : Color.roomMint,
                in: RoundedRectangle(cornerRadius: 10, style: .continuous)
            )
        }
    }

    private func handleItemTap(_ spec: RoomItemSpec) {
        let outcome = habitat.unlockOrTogglePlace(spec.id)
        switch outcome {
        case .unlockedAndPlaced:
            notice = nil
            RoomHaptics.success()
        case .placed, .removed:
            notice = nil
            RoomHaptics.selection()
        case .insufficientCredits(let needed):
            RoomHaptics.warning()
            notice = roomString("room_shop_need_more_credits", needed)
        }
    }
}
