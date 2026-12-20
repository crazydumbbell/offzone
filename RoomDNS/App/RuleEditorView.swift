import CoreLocation
import FamilyControls
import ManagedSettings
import MapKit
import SwiftUI
import UIKit

enum RuleEditorStep: Int, CaseIterable, Identifiable {
    case basics
    case lockAndPlace

    var id: Int { rawValue }
}

extension RuleKind: Identifiable {
    public var id: String { rawValue }
}

struct RuleEditorView: View {
    @ObservedObject var model: AppModel
    @Binding var step: RuleEditorStep
    @Binding var placeMode: PlaceMode
    @Binding var placeQuery: String
    @Binding var placeResults: [MKMapItem]
    @Binding var placeSearch: MKLocalSearch?
    @Binding var placeSearchID: UUID
    @Binding var placeSearchMessage: String?
    @Binding var mapCenter: CLLocationCoordinate2D?
    @Binding var mapSpan: MKCoordinateSpan?
    @Binding var mapPosition: MapCameraPosition
    @Binding var preserveSpanOnNextCenter: Bool
    let hasFullAccess: Bool
    let progress: (current: Int, total: Int)?
    let canReturnHome: Bool
    let onBack: () -> Void
    let onCancel: () -> Void
    let onRequestUpgrade: () -> Void
    let onSave: () -> Void

    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private static let mondayFirstWeekdays = [2, 3, 4, 5, 6, 7, 1]

    private var scheduleIsValid: Bool {
        RestrictionPolicy.intervalMinutes(
            start: AppModel.minutes(from: model.startTime),
            end: AppModel.minutes(from: model.endTime)
        ) >= 15 && model.days != 0
    }

    private var basicsAreValid: Bool {
        guard model.days != 0 else { return false }
        switch model.ruleKind {
        case .dailyLimit:
            return (5...720).contains(model.dailyLimitMinutes)
        case .openLimit:
            return (1...50).contains(model.dailyOpenLimit) && (1...60).contains(model.openPassMinutes)
        case .schedule:
            return scheduleIsValid
        }
    }

    private var canSave: Bool {
        guard basicsAreValid else { return false }
        if model.ruleKind != .schedule { return true }
        return placeMode == .anywhere || model.placeConfigured
    }

    private var draftPlaceCoordinateSignature: String? {
        model.draftPlaceCoordinate.map { "\($0.latitude),\($0.longitude)" }
    }

    var body: some View {
        ScrollViewReader { scrollProxy in
            VStack(spacing: 0) {
                header

                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        Text(roomString(step == .basics ? "Choose your schedule" : "rule_editor_step_lock_place"))
                            .font(.suit(dynamicTypeSize.isAccessibilitySize ? .title2 : .title, weight: .bold))
                            .foregroundStyle(Color.roomInk)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityAddTraits(.isHeader)
                            .accessibilityIdentifier("ruleEditor.title")

                        SlidingSegmentPicker(
                            options: RuleEditorStep.allCases,
                            selection: $step,
                            label: { roomString($0 == .basics ? "rule_editor_step_basics" : "rule_editor_step_lock_place") }
                        )
                        .accessibilityIdentifier("ruleEditor.stepPicker")

                        if step == .basics {
                            basicsSection
                        } else {
                            lockAndPlaceSection(scrollProxy: scrollProxy)
                        }

                        if let error = model.errorMessage {
                            Text(error)
                                .font(.suit(.subheadline, weight: .semibold))
                                .foregroundStyle(Color.roomInk)
                                .fixedSize(horizontal: false, vertical: true)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(16)
                                .editorialPanel(Color.roomButter, outlined: false)
                        }
                    }
                    .frame(maxWidth: 560, alignment: .leading)
                    .padding(.horizontal, 20)
                    .padding(.top, 10)
                    .padding(.bottom, 24)
                    .frame(maxWidth: .infinity)
                }
                .scrollBounceBehavior(.basedOnSize)
                .scrollDismissesKeyboard(.interactively)
            }
            .background(Color.roomCanvas)
            .safeAreaInset(edge: .bottom, spacing: 0) {
                VStack(spacing: 0) {
                    Divider().overlay(Color.roomLine)
                    if step == .basics {
                        RoomPrimaryButton(
                            title: roomString("rule_editor_next_step"),
                            enabled: basicsAreValid,
                            showsChevron: true
                        ) {
                            withAnimation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.selectionSnap) {
                                step = .lockAndPlace
                            }
                        }
                        .accessibilityIdentifier("ruleEditor.nextStep")
                        .bottomBarStyle()
                    } else {
                        RoomPrimaryButton(
                            title: roomString("Save rule"),
                            enabled: canSave,
                            action: onSave
                        )
                        .accessibilityIdentifier("ruleEditor.saveRule")
                        .bottomBarStyle()
                    }
                }
                .background(Color.roomCanvas)
            }
        }
    }

    private var header: some View {
        VStack(spacing: 12) {
            HStack {
                Button {
                    if step == .lockAndPlace {
                        withAnimation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.selectionSnap) {
                            step = .basics
                        }
                    } else {
                        onBack()
                    }
                } label: {
                    Label("Back", systemImage: "chevron.left")
                        .font(.suit(.subheadline, weight: .semibold))
                        .frame(minWidth: 44, minHeight: 44)
                }
                .foregroundStyle(Color.roomAccent)
                .accessibilityLabel("Back")

                Spacer()

                if dynamicTypeSize.isAccessibilitySize, let progress {
                    Text("\(progress.current) / \(progress.total)")
                        .font(.suit(.subheadline, weight: .bold))
                        .monospacedDigit()
                        .foregroundStyle(Color.roomInkSecondary)
                    Spacer()
                }

                if canReturnHome {
                    Button("Cancel", action: onCancel)
                        .font(.suit(.subheadline, weight: .semibold))
                        .foregroundStyle(Color.roomAccent)
                        .frame(minWidth: 44, minHeight: 44)
                } else {
                    Color.clear.frame(width: 44, height: 44)
                }
            }
            .overlay {
                if !dynamicTypeSize.isAccessibilitySize, let progress {
                    Text("\(progress.current) / \(progress.total)")
                        .font(.suit(.subheadline, weight: .bold))
                        .monospacedDigit()
                        .foregroundStyle(Color.roomInkSecondary)
                }
            }

            if let progress {
                ProgressView(value: Double(progress.current), total: Double(progress.total))
                    .progressViewStyle(RoomProgressStyle())
            }
        }
        .padding(.horizontal, 20)
        .padding(.top, 4)
    }

    @ViewBuilder
    private var basicsSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Rule name")
                .font(.suit(.subheadline, weight: .semibold))
                .foregroundStyle(Color.roomInkSecondary)
            TextField("e.g. Work time or Wind-down", text: $model.ruleName)
                .textInputAutocapitalization(.words)
                .font(.suit(.body))
                .foregroundStyle(Color.roomInk)
                .padding(16)
                .roomField()
        }

        SlidingSegmentPicker(
            options: RuleKind.allCases,
            selection: $model.ruleKind,
            label: {
                switch $0 {
                case .schedule: roomString("rule_kind_schedule")
                case .dailyLimit: roomString("rule_kind_daily_limit")
                case .openLimit: roomString("rule_kind_open_limit")
                }
            },
            onSelect: { newKind in
                if newKind != .schedule {
                    placeMode = .anywhere
                    model.autoStart = false
                }
            }
        )
        .accessibilityIdentifier("ruleEditor.kindPicker")

        dayPicker

        if model.days == 0 {
            Label("Choose at least one day.", systemImage: "exclamationmark.circle.fill")
                .font(.suit(.subheadline))
                .foregroundStyle(Color.roomWarning)
        }

        if model.ruleKind == .schedule {
            VStack(spacing: 0) {
                DatePicker("Start", selection: $model.startTime, displayedComponents: .hourAndMinute)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
                Divider().overlay(Color.roomLine)
                DatePicker("End", selection: $model.endTime, displayedComponents: .hourAndMinute)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 12)
            }
            .font(.suit(.body, weight: .semibold))
            .foregroundStyle(Color.roomInk)
            .editorialPanel()

            if !scheduleIsValid && model.days != 0 {
                Label("Choose a focus window of at least 15 minutes.", systemImage: "exclamationmark.circle.fill")
                    .font(.suit(.subheadline))
                    .foregroundStyle(Color.roomWarning)
            }
            if AppModel.minutes(from: model.endTime) < AppModel.minutes(from: model.startTime) {
                Text("Ends the next day.")
                    .font(.suit(.subheadline))
                    .foregroundStyle(Color.roomInkSecondary)
            }
        } else if model.ruleKind == .openLimit {
            openLimitSection
        } else {
            dailyLimitBudgetSection
        }
    }

    @ViewBuilder
    private func lockAndPlaceSection(scrollProxy: ScrollViewProxy) -> some View {
        LockModePicker(
            selection: $model.lockMode,
            includeAppDeletionNote: true,
            hasFullAccess: hasFullAccess,
            onRequestUpgrade: onRequestUpgrade
        )
        .onChange(of: model.lockMode) { oldMode, newMode in
            if oldMode == .deepLock && newMode != .deepLock {
                model.preventAppRemoval = false
            }
        }

        if model.lockMode != .deepLock {
            VStack(alignment: .leading, spacing: 8) {
                Toggle("Prevent app deletion during blocking", isOn: $model.preventAppRemoval)
                    .font(.suit(.subheadline, weight: .semibold))
                    .tint(Color.roomAccent)
                if model.preventAppRemoval {
                    Text("Restricts deleting any app while this rule is blocking. This does not lock your iPhone. You can revoke Screen Time access in Settings. Emergency recovery is free.")
                        .font(.suit(.footnote))
                        .foregroundStyle(Color.roomInkSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .editorialPanel(Color.roomButter, cornerRadius: 16, outlined: false)
        }

        if model.ruleKind == .schedule {
            VStack(alignment: .leading, spacing: 10) {
                Toggle("Trigger at a place (optional)", isOn: Binding(
                    get: { placeMode == .gps },
                    set: { enabled in
                        RoomHaptics.selection()
                        if enabled && !ProAccessGate.canUsePlaceMode(hasFullAccess: hasFullAccess) {
                            onRequestUpgrade()
                            return
                        }
                        withAnimation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.selectionSnap) {
                            placeMode = enabled ? .gps : .anywhere
                            if enabled { model.autoStart = false }
                        }
                        if enabled {
                            Task { @MainActor in
                                try? await Task.sleep(for: .milliseconds(120))
                                withAnimation(reduceMotion ? OffzoneMotion.reduced : OffzoneMotion.routePush) {
                                    scrollProxy.scrollTo("schedule.placeSection", anchor: .top)
                                }
                            }
                        }
                    }
                ))
                .font(.suit(.subheadline, weight: .semibold))
                .tint(Color.roomAccent)
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .editorialPanel(placeMode == .gps ? .roomMint : .roomCard, cornerRadius: 16)
                .id("schedule.placeSection")

                if placeMode == .gps {
                    if !model.placeConfigured {
                        Label(roomString("Choose a place before saving this rule."), systemImage: "mappin.and.ellipse")
                            .font(.suit(.subheadline, weight: .medium))
                            .foregroundStyle(Color.roomWarning)
                    }
                    placeMapPicker
                        .transition(reduceMotion ? .identity : .opacity.combined(with: .move(edge: .top)))
                    if !model.hasRequiredLocationPermission {
                        Text("Requires Always and Precise Location. Detection timing varies.")
                            .font(.suit(.subheadline))
                            .foregroundStyle(Color.roomInkSecondary)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if model.placeConfigured && !model.gpsPlaceReady {
                        Button(model.gpsNeedsSettings ? roomString("Open Location Settings") : roomString("Allow location")) {
                            if model.gpsNeedsSettings {
                                if let url = URL(string: UIApplication.openSettingsURLString) {
                                    UIApplication.shared.open(url)
                                }
                            } else {
                                model.requestPlaceAuthorization()
                            }
                        }
                        .roomSecondaryAction()
                    }
                } else {
                    Toggle(roomString("rule_auto_start_toggle"), isOn: $model.autoStart)
                        .font(.suit(.body, weight: .semibold))
                        .tint(Color.roomAccent)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 12)
                        .editorialPanel(model.autoStart ? .roomMint : .roomCard, cornerRadius: 16)
                        .onChange(of: model.autoStart) { _, _ in
                            RoomHaptics.selection()
                        }
                }
            }
        }
    }

    private var dailyLimitBudgetSection: some View {
        let presets = [15, 30, 45, 60, 90, 120]
        let columns = [GridItem(.adaptive(minimum: dynamicTypeSize.isAccessibilitySize ? 104 : 74), spacing: 8)]
        return VStack(alignment: .leading, spacing: 14) {
            Text(roomString("rule_daily_limit_minutes", model.dailyLimitMinutes))
                .font(.suit(.headline, weight: .bold))
                .monospacedDigit()
                .foregroundStyle(Color.roomInk)

            LazyVGrid(columns: columns, spacing: 8) {
                ForEach(presets, id: \.self) { option in
                    let selected = model.dailyLimitMinutes == option
                    Button {
                        RoomHaptics.selection()
                        model.dailyLimitMinutes = option
                    } label: {
                        Text(roomString("%d min", option))
                            .font(.suit(.subheadline, weight: .semibold))
                            .monospacedDigit()
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .background(selected ? Color.roomAccent : Color.roomCanvas, in: Capsule())
                            .overlay {
                                if !selected { Capsule().strokeBorder(Color.roomOutline, lineWidth: 1) }
                            }
                            .foregroundStyle(selected ? Color.roomOnAccent : Color.roomInk)
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }

            Stepper(value: $model.dailyLimitMinutes, in: 5...720, step: 5) {
                Text(roomString("%d min", model.dailyLimitMinutes))
                    .font(.suit(.body, weight: .semibold))
                    .monospacedDigit()
            }
            .frame(minHeight: 44)
            .onChange(of: model.dailyLimitMinutes) { _, _ in
                RoomHaptics.selection()
            }
        }
        .padding(18)
        .editorialPanel(.roomCard, cornerRadius: 20)
    }

    private var openLimitSection: some View {
        let countPresets = [1, 3, 5, 10]
        let passPresets = [3, 5, 10, 15]
        let appEntries: [(key: String, token: ApplicationToken)] = model.selection.applicationTokens
            .compactMap { token in
                let key = OpenCountLedger.canonicalTokenKey(for: token)
                return key.isEmpty ? nil : (key: key, token: token)
            }
            .sorted { $0.key < $1.key }

        let sessionChips = HStack(spacing: 6) {
            ForEach(passPresets, id: \.self) { minutes in
                let selected = model.openPassMinutes == minutes
                Button {
                    RoomHaptics.selection()
                    model.openPassMinutes = minutes
                } label: {
                    Text(roomString("rule_open_limit_minutes_short", minutes))
                        .font(.suit(.caption, weight: .semibold))
                        .monospacedDigit()
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                        .frame(minWidth: 44, minHeight: 36)
                        .padding(.horizontal, 8)
                        .background(selected ? Color.roomAccent : Color.roomCanvas, in: Capsule())
                        .overlay {
                            if !selected { Capsule().strokeBorder(Color.roomOutline, lineWidth: 1) }
                        }
                        .foregroundStyle(selected ? Color.roomOnAccent : Color.roomInk)
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("ruleEditor.openPass.\(minutes)")
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }

        return VStack(alignment: .leading, spacing: 14) {
            Text(roomString("rule_open_limit_per_day", model.dailyOpenLimit))
                .font(.suit(.headline, weight: .bold))
                .monospacedDigit()
                .foregroundStyle(Color.roomInk)
                .accessibilityIdentifier("ruleEditor.openLimit.summary")

            HStack(spacing: 8) {
                ForEach(countPresets, id: \.self) { option in
                    let selected = model.dailyOpenLimit == option
                    Button {
                        RoomHaptics.selection()
                        model.dailyOpenLimit = option
                    } label: {
                        Text("\(option)")
                            .font(.suit(.subheadline, weight: .semibold))
                            .monospacedDigit()
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .background(selected ? Color.roomAccent : Color.roomCanvas, in: Capsule())
                            .overlay {
                                if !selected { Capsule().strokeBorder(Color.roomOutline, lineWidth: 1) }
                            }
                            .foregroundStyle(selected ? Color.roomOnAccent : Color.roomInk)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("ruleEditor.openLimit.preset.\(option)")
                    .accessibilityAddTraits(selected ? .isSelected : [])
                }
            }

            Stepper(value: $model.dailyOpenLimit, in: 1...50, step: 1) {
                Text(roomString("rule_open_limit_per_day", model.dailyOpenLimit))
                    .font(.suit(.body, weight: .semibold))
                    .monospacedDigit()
            }
            .frame(minHeight: 44)
            .accessibilityIdentifier("ruleEditor.openLimit.stepper")
            .onChange(of: model.dailyOpenLimit) { _, _ in
                RoomHaptics.selection()
            }

            if !appEntries.isEmpty {
                Divider().overlay(Color.roomLine)
                VStack(alignment: .leading, spacing: 10) {
                    Text(roomString("rule_open_limit_apps_label"))
                        .font(.suit(.subheadline, weight: .semibold))
                        .foregroundStyle(Color.roomInkSecondary)

                    ForEach(appEntries, id: \.key) { item in
                        let current = model.draftOpenLimit(for: item.key)
                        HStack(spacing: 10) {
                            Label(item.token)
                                .font(.suit(.subheadline, weight: .medium))
                                .foregroundStyle(Color.roomInk)
                                .lineLimit(1)
                                .frame(maxWidth: .infinity, alignment: .leading)

                            HStack(spacing: 6) {
                                Button {
                                    RoomHaptics.selection()
                                    model.setDraftOpenLimit(current - 1, for: item.key)
                                } label: {
                                    Image(systemName: "minus")
                                        .font(.suit(.caption, weight: .bold))
                                        .frame(width: 34, height: 34)
                                        .background(Color.roomCanvas, in: Circle())
                                        .overlay { Circle().strokeBorder(Color.roomOutline, lineWidth: 1) }
                                        .foregroundStyle(current > 1 ? Color.roomInk : Color.roomInkSecondary.opacity(0.45))
                                }
                                .buttonStyle(.plain)
                                .disabled(current <= 1)
                                .accessibilityLabel(roomString("rule_open_limit_decrease"))

                                Text("\(current)")
                                    .font(.suit(.subheadline, weight: .bold))
                                    .monospacedDigit()
                                    .foregroundStyle(Color.roomInk)
                                    .frame(minWidth: 24)

                                Button {
                                    RoomHaptics.selection()
                                    model.setDraftOpenLimit(current + 1, for: item.key)
                                } label: {
                                    Image(systemName: "plus")
                                        .font(.suit(.caption, weight: .bold))
                                        .frame(width: 34, height: 34)
                                        .background(Color.roomCanvas, in: Circle())
                                        .overlay { Circle().strokeBorder(Color.roomOutline, lineWidth: 1) }
                                        .foregroundStyle(current < 50 ? Color.roomInk : Color.roomInkSecondary.opacity(0.45))
                                }
                                .buttonStyle(.plain)
                                .disabled(current >= 50)
                                .accessibilityLabel(roomString("rule_open_limit_increase"))
                            }
                        }
                        .frame(minHeight: 40)
                    }
                }
            }

            Divider().overlay(Color.roomLine)

            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) {
                    Text(roomString("rule_open_limit_session_label"))
                        .font(.suit(.subheadline, weight: .semibold))
                        .foregroundStyle(Color.roomInkSecondary)
                        .lineLimit(1)
                    Spacer(minLength: 4)
                    sessionChips
                }
                VStack(alignment: .leading, spacing: 8) {
                    Text(roomString("rule_open_limit_session_label"))
                        .font(.suit(.subheadline, weight: .semibold))
                        .foregroundStyle(Color.roomInkSecondary)
                    sessionChips
                }
            }
        }
        .padding(18)
        .editorialPanel(.roomCard, cornerRadius: 20)
    }

    private var dayPicker: some View {
        let symbols = Calendar.current.shortWeekdaySymbols
        let columns = [GridItem(.adaptive(minimum: dynamicTypeSize.isAccessibilitySize ? 96 : 40), spacing: 8)]
        return VStack(alignment: .leading, spacing: 10) {
            Text("Days").font(.suit(.subheadline, weight: .semibold)).foregroundStyle(Color.roomInkSecondary)
            LazyVGrid(columns: columns, spacing: 8) {
                ForEach(Self.mondayFirstWeekdays, id: \.self) { weekday in
                    let bit = RestrictionPolicy.dayBit(weekday: weekday)
                    let on = model.days & bit != 0
                    Button {
                        RoomHaptics.selection()
                        model.days ^= bit
                    } label: {
                        Text(symbols[weekday - 1])
                            .font(.suit(.subheadline, weight: .semibold))
                            .lineLimit(1)
                            .minimumScaleFactor(0.8)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .background(on ? Color.roomAccent : Color.roomCard, in: Capsule())
                            .overlay { if !on { Capsule().strokeBorder(Color.roomOutline, lineWidth: 1) } }
                            .foregroundStyle(on ? Color.roomOnAccent : Color.roomInk)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(Calendar.current.weekdaySymbols[weekday - 1])
                    .accessibilityAddTraits(on ? .isSelected : [])
                }
            }
        }
    }

    private var placeMapPicker: some View {
        let mapButtons = Group {
            Button {
                guard let coordinate = mapCenter else { return }
                model.selectPlace(coordinate)
            } label: {
                Label("Use map center", systemImage: "scope")
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
                    .frame(maxWidth: .infinity, minHeight: 44)
            }.disabled(mapCenter == nil)
            Button {
                mapPosition = .userLocation(followsHeading: false, fallback: mapPosition)
                model.requestCurrentPlace()
            } label: {
                Label(roomString("Current location"), systemImage: "location")
                    .lineLimit(1)
                    .minimumScaleFactor(0.85)
                    .frame(maxWidth: .infinity, minHeight: 44)
            }
        }
        return VStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    TextField("Search places or addresses", text: $placeQuery)
                        .foregroundStyle(Color.roomInk)
                        .submitLabel(.search)
                        .onSubmit { searchPlaces() }
                    Button { searchPlaces() } label: {
                        Image(systemName: "magnifyingglass").frame(minWidth: 44, minHeight: 44)
                    }
                    .accessibilityLabel("Search places")
                    .disabled(placeQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
                .font(.suit(.body))
                .padding(.leading, 14)
                .roomField()
                .onChange(of: placeQuery) {
                    placeSearch?.cancel()
                    placeSearchID = UUID()
                    placeResults = []
                    placeSearchMessage = nil
                }
                if let placeSearchMessage {
                    Text(placeSearchMessage).font(.suit(.subheadline)).foregroundStyle(Color.roomInkSecondary)
                }
                ForEach(placeResults.indices, id: \.self) { index in
                    let item = placeResults[index]
                    Button {
                        model.selectPlace(item.placemark.coordinate)
                        centerMap(on: item.placemark.coordinate)
                        placeResults = []
                        placeSearchMessage = nil
                    } label: {
                        VStack(alignment: .leading, spacing: 3) {
                            Text(item.name ?? roomString("Focus place")).font(.suit(.headline))
                            if let address = item.placemark.title {
                                Text(address).font(.suit(.subheadline)).foregroundStyle(Color.roomInkSecondary)
                            }
                        }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    }.buttonStyle(.plain)
                }
            }.padding(16)
            MapReader { proxy in
                Map(position: $mapPosition) {
                    UserAnnotation()
                    if let coordinate = model.draftPlaceCoordinate {
                        MapCircle(center: coordinate, radius: 150)
                            .foregroundStyle(Color.roomAccent.opacity(0.18))
                            .stroke(Color.roomAccent, lineWidth: 2)
                        Marker(roomString("Focus place"), coordinate: coordinate)
                            .tint(Color.roomAccent)
                    }
                }
                .mapStyle(.standard(elevation: .flat))
                .onMapCameraChange(frequency: .onEnd) { context in
                    mapCenter = context.region.center
                    mapSpan = context.region.span
                }
                .overlay {
                    Image(systemName: "plus").foregroundStyle(Color.roomInk)
                        .padding(6).background(.regularMaterial, in: Circle())
                        .allowsHitTesting(false).accessibilityHidden(true)
                }
                .mapControls {
                    MapCompass()
                    MapScaleView()
                }
                .simultaneousGesture(
                    SpatialTapGesture().onEnded { value in
                        guard let coordinate = proxy.convert(value.location, from: .local) else { return }
                        preserveSpanOnNextCenter = true
                        model.selectPlace(coordinate)
                        centerMap(on: coordinate, preserveSpan: true)
                    }
                )
                .accessibilityLabel(roomString("Focus place map"))
                .accessibilityHint(roomString("Tap the map or use your current location."))
            }
            .frame(height: 196)

            VStack(alignment: .leading, spacing: 14) {
                Label(model.placeConfigured ? roomString("150 m place selected") : roomString("Tap the map to choose"),
                      systemImage: model.placeConfigured ? "checkmark.circle" : "hand.tap")
                    .font(.suit(.subheadline)).foregroundStyle(Color.roomInkSecondary)
                Group {
                    if dynamicTypeSize.isAccessibilitySize {
                        VStack(alignment: .leading, spacing: 12) { mapButtons }
                    } else {
                        ViewThatFits(in: .horizontal) {
                            HStack(spacing: 12) { mapButtons }
                            VStack(alignment: .leading, spacing: 12) { mapButtons }
                        }
                    }
                }.font(.suit(.body, weight: .medium)).buttonStyle(RoomSecondaryActionStyle(horizontalPadding: 8))
            }.padding(16).background(Color.roomCard)
        }
        .editorialPanel()
        .onDisappear { placeSearch?.cancel(); placeSearchID = UUID() }
        .onAppear {
            if let coordinate = model.draftPlaceCoordinate {
                centerMap(on: coordinate)
            }
        }
        .onChange(of: draftPlaceCoordinateSignature) {
            if let coordinate = model.draftPlaceCoordinate {
                centerMap(on: coordinate, preserveSpan: preserveSpanOnNextCenter)
                preserveSpanOnNextCenter = false
            }
        }
    }

    private func searchPlaces() {
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
        let query = placeQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else { return }
        placeSearch?.cancel()
        let requestID = UUID()
        placeSearchID = requestID
        let request = MKLocalSearch.Request()
        request.naturalLanguageQuery = query
        if let center = mapCenter {
            request.region = MKCoordinateRegion(center: center, latitudinalMeters: 10_000, longitudinalMeters: 10_000)
        }
        let search = MKLocalSearch(request: request)
        placeSearch = search
        placeResults = []
        placeSearchMessage = roomString("Searching…")
        Task { @MainActor in
            do {
                let response = try await search.start()
                guard placeSearchID == requestID else { return }
                placeResults = Array(response.mapItems.prefix(6))
                placeSearchMessage = placeResults.isEmpty ? roomString("No places found. Try another name or address.") : nil
            } catch {
                guard placeSearchID == requestID else { return }
                placeSearchMessage = roomString("Search unavailable. Try again or choose on the map.")
            }
        }
    }

    private func centerMap(on coordinate: CLLocationCoordinate2D, preserveSpan: Bool = false) {
        if preserveSpan, let mapSpan {
            mapPosition = .region(MKCoordinateRegion(center: coordinate, span: mapSpan))
            return
        }
        mapPosition = .region(MKCoordinateRegion(
            center: coordinate,
            latitudinalMeters: 700,
            longitudinalMeters: 700
        ))
    }
}
