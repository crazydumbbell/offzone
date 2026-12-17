import SwiftUI

struct WelcomeView: View {
    @Binding var goalRaw: String
    let onStart: () -> Void
    let onSignIn: () -> Void
    @EnvironmentObject private var account: AccountStore
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private var selectedGoal: FocusGoal {
        FocusGoal(rawValue: goalRaw) ?? .work
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                VStack(alignment: .leading, spacing: 10) {
                    Text(roomString("welcome_headline"))
                        .font(.suit(dynamicTypeSize.isAccessibilitySize ? .title : .largeTitle, weight: .bold))
                        .foregroundStyle(Color.roomInk)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader)
                        .accessibilityIdentifier("welcome.headline")
                    Text(roomString("welcome_subtitle"))
                        .font(.suit(.body))
                        .foregroundStyle(Color.roomInkSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }

                VStack(alignment: .leading, spacing: 8) {
                    Text(roomString("welcome_goal_label"))
                        .font(.suit(.footnote, weight: .semibold))
                        .foregroundStyle(Color.roomInkSecondary)
                    goalChipRow
                }

                WelcomeHeroPreview()
            }
            .frame(maxWidth: 560, alignment: .leading)
            .padding(.horizontal, 24)
            .padding(.top, 24)
            .padding(.bottom, 16)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: 4) {
                RoomPrimaryButton(title: roomString("Get started"), action: onStart)
                    .accessibilityIdentifier("welcome.getStarted")
                Button(roomString("Already subscribed? Sign in"), action: onSignIn)
                    .font(.suit(.subheadline, weight: .semibold))
                    .foregroundStyle(Color.roomAccent)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("welcome.signIn")
            }
            .bottomBarStyle()
        }
    }

    @ViewBuilder
    private var goalChipRow: some View {
        if dynamicTypeSize.isAccessibilitySize {
            FlowChipLayout(spacing: 8, lineSpacing: 8) {
                ForEach(FocusGoal.allCases) { goal in
                    goalChip(goal)
                }
            }
        } else {
            HStack(spacing: 8) {
                ForEach(FocusGoal.allCases) { goal in
                    goalChip(goal)
                }
            }
        }
    }

    private func goalChip(_ goal: FocusGoal) -> some View {
        let isSelected = selectedGoal == goal
        return Button {
            RoomHaptics.selection()
            withAnimation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.selectionSnap) {
                goalRaw = goal.rawValue
            }
            if account.hasVerifiedAccount {
                Task { await account.saveGoal(goal.rawValue) }
            }
        } label: {
            Text(roomString(goal.chipTitleKey))
                .font(.suit(.subheadline, weight: .semibold))
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                .padding(.horizontal, 12)
                .frame(maxWidth: dynamicTypeSize.isAccessibilitySize ? nil : .infinity, minHeight: 44)
                .background(isSelected ? Color.roomAccent : Color.roomCard, in: Capsule())
                .overlay {
                    if !isSelected {
                        Capsule().strokeBorder(Color.roomOutline, lineWidth: 1)
                    }
                }
                .foregroundStyle(isSelected ? Color.roomOnAccent : Color.roomInk)
        }
        .buttonStyle(TactileButtonStyle(emitsHaptic: false))
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .accessibilityIdentifier("welcome.goal.\(goal.rawValue)")
    }
}

private extension FocusGoal {
    var chipTitleKey: String {
        switch self {
        case .work: "goal_chip_work"
        case .rest: "goal_chip_rest"
        case .presence: "goal_chip_presence"
        case .personal: "goal_chip_personal"
        }
    }
}

struct FlowChipLayout: Layout {
    var spacing: CGFloat = 8
    var lineSpacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let maxWidth = proposal.width ?? .greatestFiniteMagnitude
        var currentX: CGFloat = 0
        var currentY: CGFloat = 0
        var rowHeight: CGFloat = 0
        var totalWidth: CGFloat = 0

        for subview in subviews {
            let size = subview.sizeThatFits(.unspecified)
            if currentX > 0 && currentX + size.width > maxWidth {
                currentY += rowHeight + lineSpacing
                currentX = 0
                rowHeight = 0
            }
            totalWidth = max(totalWidth, currentX + size.width)
            currentX += size.width + spacing
            rowHeight = max(rowHeight, size.height)
        }
        return CGSize(width: min(totalWidth, maxWidth), height: currentY + rowHeight)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var currentX = bounds.minX
        var currentY = bounds.minY
        var rowHeight: CGFloat = 0

        for subview in subviews {
            let size = subview.sizeThatFits(.unspecified)
            if currentX > bounds.minX && currentX + size.width > bounds.maxX {
                currentY += rowHeight + lineSpacing
                currentX = bounds.minX
                rowHeight = 0
            }
            subview.place(
                at: CGPoint(x: currentX, y: currentY),
                anchor: .topLeading,
                proposal: ProposedViewSize(size)
            )
            currentX += size.width + spacing
            rowHeight = max(rowHeight, size.height)
        }
    }
}
