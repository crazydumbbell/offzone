import StoreKit
import SwiftUI

enum JournalSummaryPolicy {
    static func shouldShowSummary(planned: Int, reflected: Int, kept: Int) -> Bool {
        planned > 0 || reflected > 0 || kept > 0
    }

    static func shouldShowCharacterCount(_ count: Int) -> Bool {
        count >= 1600
    }
}

struct JournalDraftBaseline {
    var plan: ProJournalData.Plan?
    var reflection: ProJournalData.Reflection?

    func hasChanges(plan currentPlan: ProJournalData.Plan, reflection currentReflection: ProJournalData.Reflection) -> Bool {
        (plan != nil && plan != currentPlan) || (reflection != nil && reflection != currentReflection)
    }
}

struct ProJournalContent: View {
    private enum Field { case intention, note }
    let goal: FocusGoal
    var isEmbedded = false
    var onRequestUpgrade: (() -> Void)? = nil
    var onUnsavedChangesChanged: ((Bool) -> Void)? = nil
    var onRequestDismiss: (() -> Void)? = nil

    @EnvironmentObject private var account: AccountStore
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.requestReview) private var requestReview
    @FocusState private var focusedField: Field?
    @State private var store = ProJournalStore()
    @State private var week = ProJournalStore.week(.now)
    @State private var intention = ""
    @State private var context = "personal"
    @State private var weekdays: Set<Int> = [2, 3, 4, 5, 6]
    @State private var reflectionDate = Date.now
    @State private var note = ""
    @State private var outcome = ProJournalStore.outcomes[0]
    @State private var error: String?
    @State private var saved = false
    @State private var didLoad = false
    @State private var confirmDelete = false
    @State private var exportText: String?
    @State private var baseline = JournalDraftBaseline()
    @State private var pendingNavigation: (() -> Void)?
    @State private var confirmDiscard = false
    @State private var planFeedback: String?
    @State private var planFeedbackIsError = false
    @State private var reflectionFeedback: String?
    @State private var reflectionFeedbackIsError = false

    private static let mondayFirstWeekdays = [2, 3, 4, 5, 6, 7, 1]
    private var planDraft: ProJournalData.Plan { .init(intention: intention, context: context, weekdays: weekdays) }
    private var reflectionDraft: ProJournalData.Reflection { .init(note: note, outcome: outcome) }
    private var hasUnsavedReflectionChanges: Bool {
        baseline.reflection != nil && baseline.reflection != reflectionDraft
    }
    var hasUnsavedChanges: Bool {
        baseline.hasChanges(plan: planDraft, reflection: reflectionDraft)
    }
    private var isFutureWeek: Bool {
        week > ProJournalStore.week(.now)
    }
    private var weekKey: String { ProJournalStore.key(week) }
    private var hasAccess: Bool { account.hasAppAccess }
    private var weeklyEntries: [(String, ProJournalData.Reflection)] {
        let end = ProJournalStore.key(ProJournalStore.calendar.date(byAdding: .day, value: 7, to: week)!)
        return store.data.reflections.filter { $0.key >= weekKey && $0.key < end }.sorted { $0.key > $1.key }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            if isEmbedded {
                Text("Plans & reflections")
                    .font(.suit(.title2, weight: .bold))
                    .foregroundStyle(Color.roomInk)
                    .accessibilityAddTraits(.isHeader)
            }

            if store.loadFailed {
                journalCard {
                    Text("Your journal could not be read. It has not been overwritten. Export a copy or delete the local journal to start again.")
                        .font(.suit(.subheadline))
                        .foregroundStyle(Color.roomWarning)
                        .fixedSize(horizontal: false, vertical: true)
                }
            } else {
                weeklyOverviewSection
                weeklyIntentionSection
                if hasAccess && !isFutureWeek {
                    dailyReflectionSection
                } else if !hasAccess, let onRequestUpgrade {
                    journalCard {
                        HStack(spacing: 12) {
                            Image(systemName: "lock.fill")
                                .font(.suit(.subheadline, weight: .semibold))
                                .foregroundStyle(Color.roomAccent)
                                .accessibilityHidden(true)
                            VStack(alignment: .leading, spacing: 4) {
                                Text(roomString("free_floor_journal_locked"))
                                    .font(.suit(.subheadline, weight: .medium))
                                    .foregroundStyle(Color.roomInk)
                                    .fixedSize(horizontal: false, vertical: true)
                                Button(roomString("pro_see_plans"), action: onRequestUpgrade)
                                    .font(.suit(.subheadline, weight: .bold))
                                    .foregroundStyle(Color.roomAccent)
                                    .frame(minHeight: 44, alignment: .leading)
                            }
                        }
                    }
                }
                weeklyReflectionsSection
            }

            if let error {
                journalCard {
                    Text(error)
                        .font(.suit(.subheadline))
                        .foregroundStyle(Color.roomWarning)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            if saved {
                journalCard {
                    Text("Saved on this iPhone.")
                        .font(.suit(.subheadline))
                        .foregroundStyle(Color.roomInkSecondary)
                }
            }

            yourDataSection
        }
        .font(.suit(.body))
        .foregroundStyle(Color.roomInk)
        .toolbar {
            if !isEmbedded {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") {
                        focusedField = nil
                        navigate { loadPlan(); loadReflection(); onRequestDismiss?() }
                    }
                }
            }
            ToolbarItemGroup(placement: .keyboard) {
                Spacer()
                Button("Done") { focusedField = nil }
            }
        }
        .onChange(of: hasUnsavedChanges) { _, dirty in
            onUnsavedChangesChanged?(dirty)
        }
        .onChange(of: planDraft) { _, _ in planFeedback = nil; planFeedbackIsError = false }
        .onChange(of: reflectionDraft) { _, _ in reflectionFeedback = nil; reflectionFeedbackIsError = false }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active && !hasUnsavedChanges {
                reloadFromDisk()
            }
        }
        .confirmationDialog("Discard unsaved journal changes?", isPresented: $confirmDiscard, titleVisibility: .visible) {
            Button("Discard changes", role: .destructive) {
                let action = pendingNavigation
                pendingNavigation = nil
                action?()
            }
            Button("Continue editing", role: .cancel) { pendingNavigation = nil }
        }
        .confirmationDialog("Delete all plans and reflections from this iPhone? This cannot be undone.", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("Delete all local journal data", role: .destructive) {
                focusedField = nil
                perform(isDelete: true) { try store.deleteAll(); exportText = nil; loadPlan(); loadReflection() }
            }
        }
        .onAppear {
            if !didLoad {
                reloadFromDisk()
                didLoad = true
            } else if !hasUnsavedChanges {
                reloadFromDisk()
            }
        }
    }

    private var weeklyOverviewSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            sectionHeader("Weekly overview")
            journalCard {
                HStack {
                    Button { moveWeek(-1) } label: { Image(systemName: "chevron.left").frame(width: 44, height: 44) }
                        .accessibilityLabel("Previous week")
                    Spacer()
                    Text(week, format: .dateTime.month(.abbreviated).day().year())
                        .font(.suit(.headline))
                        .monospacedDigit()
                    Spacer()
                    Button { moveWeek(1) } label: { Image(systemName: "chevron.right").frame(width: 44, height: 44) }
                        .accessibilityLabel("Next week")
                }
                .buttonStyle(.borderless)

                let summary = store.summary(week: week)
                if JournalSummaryPolicy.shouldShowSummary(planned: summary.planned, reflected: summary.reflected, kept: summary.kept) {
                    Divider().overlay(Color.roomLine)
                    LabeledContent("Planned days", value: String(summary.planned))
                        .monospacedDigit()
                    LabeledContent("Days with a reflection", value: String(summary.reflected))
                        .monospacedDigit()
                    LabeledContent("Intention kept (self-reported)", value: String(summary.kept))
                        .monospacedDigit()
                    Text("Your own reflections, not measured focus time. A weekly plan does not schedule app blocking.")
                        .font(.suit(.subheadline))
                        .foregroundStyle(Color.roomInkSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }

    @ViewBuilder
    private var weeklyIntentionSection: some View {
        if hasAccess {
            VStack(alignment: .leading, spacing: 8) {
                sectionHeader("Weekly intention")
                journalCard {
                    TextField("What do you want to make room for?", text: $intention, axis: .vertical)
                        .focused($focusedField, equals: .intention)
                        .lineLimit(2...4)
                        .padding(12)
                        .roomField()
                        .onChange(of: intention) { _, value in
                            if value.count > 160 { intention = String(value.prefix(160)) }
                            saved = false
                        }

                    Picker("Context", selection: $context) {
                        ForEach(FocusGoal.allCases) { item in Text(roomString(item.title)).tag(item.rawValue) }
                    }
                    .frame(minHeight: 44)

                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 6) {
                            ForEach(Self.mondayFirstWeekdays, id: \.self) { day in
                                Button {
                                    RoomHaptics.selection()
                                    if weekdays.contains(day) { weekdays.remove(day) } else { weekdays.insert(day) }
                                } label: {
                                    Text(ProJournalStore.calendar.shortWeekdaySymbols[day - 1])
                                        .font(.suit(.subheadline, weight: .medium))
                                        .foregroundStyle(Color.roomInk)
                                        .frame(minWidth: 44, minHeight: 44)
                                        .background(weekdays.contains(day) ? Color.roomMint : Color.roomCard)
                                        .clipShape(RoundedRectangle(cornerRadius: 14))
                                        .overlay {
                                            RoundedRectangle(cornerRadius: 14)
                                                .strokeBorder(
                                                    weekdays.contains(day) ? Color.roomAccent : Color.roomOutline,
                                                    lineWidth: weekdays.contains(day) ? 1.5 : 1
                                                )
                                        }
                                }
                                .buttonStyle(.plain)
                                .accessibilityLabel(ProJournalStore.calendar.weekdaySymbols[day - 1])
                                .accessibilityAddTraits(weekdays.contains(day) ? .isSelected : [])
                            }
                        }
                    }

                    Button("Save weekly intention") {
                        focusedField = nil
                        let trimmedIntention = intention.trimmingCharacters(in: .whitespacesAndNewlines)
                        perform(section: "plan") {
                            try store.setPlan(
                                .init(intention: trimmedIntention, context: context, weekdays: weekdays),
                                week: week,
                                hasAccess: account.hasAppAccess
                            )
                            intention = trimmedIntention
                            baseline.plan = .init(intention: trimmedIntention, context: context, weekdays: weekdays)
                            RoomHaptics.success()
                        }
                    }
                    .font(.suit(.subheadline, weight: .bold))
                    .foregroundStyle(intention.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || weekdays.isEmpty ? Color.roomDisabledText : Color.roomAccent)
                    .frame(minHeight: 44, alignment: .leading)
                    .disabled(intention.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || weekdays.isEmpty)

                    if let planFeedback {
                        Text(planFeedback)
                            .font(.suit(.subheadline))
                            .foregroundStyle(planFeedbackIsError ? Color.roomWarning : Color.roomInkSecondary)
                            .accessibilityAddTraits(.updatesFrequently)
                    }

                    if store.data.plans[weekKey] != nil {
                        Button("Delete this plan", role: .destructive) {
                            focusedField = nil
                            perform(isDelete: true) { try store.deletePlan(week: week); loadPlan() }
                        }
                        .frame(minHeight: 44, alignment: .leading)
                    }
                }
            }
        } else if let plan = store.data.plans[weekKey] {
            VStack(alignment: .leading, spacing: 8) {
                sectionHeader("Weekly intention")
                journalCard {
                    Text(plan.intention).textSelection(.enabled)
                    Text(roomString(FocusGoal(rawValue: plan.context)?.title ?? plan.context))
                        .font(.suit(.subheadline)).foregroundStyle(Color.roomInkSecondary)
                    Text(Self.mondayFirstWeekdays.filter { plan.weekdays.contains($0) }.map { ProJournalStore.calendar.shortWeekdaySymbols[$0 - 1] }.joined(separator: ", "))
                        .font(.suit(.subheadline)).foregroundStyle(Color.roomInkSecondary)
                    Button("Delete this plan", role: .destructive) {
                        perform(isDelete: true) { try store.deletePlan(week: week); loadPlan() }
                    }
                    .frame(minHeight: 44, alignment: .leading)
                }
            }
        }
    }

    private var dailyReflectionSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            sectionHeader("Daily reflection")
            journalCard {
                DatePicker("Reflection date", selection: Binding(get: { reflectionDate }, set: { date in
                    let targetWeek = ProJournalStore.week(date)
                    let needsDiscard = targetWeek != week ? hasUnsavedChanges : hasUnsavedReflectionChanges
                    if needsDiscard {
                        Task { @MainActor in
                            navigate(confirmWhen: true) {
                                reflectionDate = date
                                if targetWeek != week {
                                    week = targetWeek
                                    loadPlan()
                                }
                                loadReflection()
                            }
                        }
                    } else {
                        reflectionDate = date
                        if targetWeek != week {
                            week = targetWeek
                            loadPlan()
                        }
                        loadReflection()
                    }
                }), in: ...Date.now, displayedComponents: .date)
                .environment(\.calendar, ProJournalStore.calendar)
                .disabled(hasUnsavedReflectionChanges)
                .frame(minHeight: 44)

                Picker("How did it go?", selection: $outcome) {
                    ForEach(ProJournalStore.outcomes, id: \.self) { Text(roomString(ProJournalStore.outcomeKey($0))).tag($0) }
                }
                .frame(minHeight: 44)

                TextField("What helped? What would you change?", text: $note, axis: .vertical)
                    .focused($focusedField, equals: .note)
                    .lineLimit(3...8)
                    .padding(12)
                    .roomField()
                    .onChange(of: note) { _, value in
                        if value.count > 2000 { note = String(value.prefix(2000)) }
                        saved = false
                    }

                if JournalSummaryPolicy.shouldShowCharacterCount(note.count) {
                    Text(roomString("%d / 2000 characters", note.count))
                        .font(.suit(.subheadline))
                        .monospacedDigit()
                        .foregroundStyle(Color.roomInkSecondary)
                }

                Button("Save reflection") {
                    focusedField = nil
                    let dayKey = ProJournalStore.key(reflectionDate)
                    let isNewEntry = store.data.reflections[dayKey] == nil
                    let positiveOutcome = outcome != ProJournalStore.outcomes[2]
                    let trimmedNote = note.trimmingCharacters(in: .whitespacesAndNewlines)
                    perform(section: "reflection") {
                        try store.reflect(
                            .init(note: trimmedNote, outcome: outcome),
                            date: reflectionDate,
                            hasAccess: account.hasAppAccess
                        )
                        note = trimmedNote
                        baseline.reflection = .init(note: trimmedNote, outcome: outcome)
                        RoomHaptics.success()
                        if isNewEntry && positiveOutcome && ReviewPromptPolicy.recordPositiveMoment() {
                            requestReview()
                        }
                    }
                }
                .font(.suit(.subheadline, weight: .bold))
                .foregroundStyle(note.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? Color.roomDisabledText : Color.roomAccent)
                .frame(minHeight: 44, alignment: .leading)
                .disabled(note.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)

                if let reflectionFeedback {
                    Text(reflectionFeedback)
                        .font(.suit(.subheadline))
                        .foregroundStyle(reflectionFeedbackIsError ? Color.roomWarning : Color.roomInkSecondary)
                        .accessibilityAddTraits(.updatesFrequently)
                }
            }
        }
    }

    private var weeklyReflectionsSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            sectionHeader("This week’s reflections")
            journalCard {
                if weeklyEntries.isEmpty {
                    Text("No reflections this week yet.")
                        .font(.suit(.subheadline))
                        .foregroundStyle(Color.roomInkSecondary)
                } else {
                    ForEach(Array(weeklyEntries.enumerated()), id: \.element.0) { idx, pair in
                        let key = pair.0
                        let reflection = pair.1
                        if idx > 0 { Divider().overlay(Color.roomLine) }
                        VStack(alignment: .leading, spacing: 6) {
                            Text(formattedEntryDate(key))
                                .font(.suit(.subheadline))
                                .foregroundStyle(Color.roomInkSecondary)
                            Text(roomString(ProJournalStore.outcomeKey(reflection.outcome)))
                                .font(.suit(.headline))
                            Text(reflection.note)
                                .textSelection(.enabled)
                                .fixedSize(horizontal: false, vertical: true)
                            Button("Delete reflection", role: .destructive) {
                                perform(isDelete: true) {
                                    try store.deleteReflection(key)
                                    if ProJournalStore.key(reflectionDate) == key { loadReflection() }
                                }
                            }
                            .buttonStyle(.borderless)
                            .frame(minHeight: 44, alignment: .leading)
                        }
                        .padding(.vertical, 2)
                    }
                }
            }
        }
    }

    private var yourDataSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            sectionHeader("Your data")
            journalCard {
                Text("Stored only on this iPhone, excluded from backup. Export before changing phones or deleting Offzone.")
                    .font(.suit(.subheadline))
                    .foregroundStyle(Color.roomInkSecondary)
                    .fixedSize(horizontal: false, vertical: true)

                Divider().overlay(Color.roomLine)

                if store.loadFailed {
                    ShareLink(item: store.url) {
                        Label("Share original journal file", systemImage: "square.and.arrow.up")
                            .frame(minHeight: 44, alignment: .leading)
                    }
                } else {
                    Button("Prepare journal export") {
                        do { exportText = try store.export(); error = nil }
                        catch { self.error = roomString("The journal could not be exported. Your local data is unchanged.") }
                    }
                    .foregroundStyle(Color.roomAccent)
                    .frame(minHeight: 44, alignment: .leading)
                }

                if let exportText {
                    ShareLink(item: exportText) {
                        Label("Share journal copy", systemImage: "square.and.arrow.up")
                            .frame(minHeight: 44, alignment: .leading)
                    }
                }

                Button("Delete all local journal data", role: .destructive) {
                    confirmDelete = true
                }
                .frame(minHeight: 44, alignment: .leading)
            }
        }
    }

    private func journalCard<Content: View>(@ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 12, content: content)
            .padding(18)
            .frame(maxWidth: .infinity, alignment: .leading)
            .editorialPanel(.roomCard, cornerRadius: 20)
    }

    private func reloadFromDisk() {
        store = ProJournalStore()
        loadPlan()
        loadReflection()
    }

    private func moveWeek(_ amount: Int) {
        focusedField = nil
        navigate {
            let nextWeek = ProJournalStore.calendar.date(byAdding: .weekOfYear, value: amount, to: week)!
            week = nextWeek
            let currentWeek = ProJournalStore.week(.now)
            if nextWeek == currentWeek {
                reflectionDate = Date.now
            } else if nextWeek < currentWeek {
                reflectionDate = nextWeek
            }
            loadPlan(); loadReflection(); saved = false
        }
    }

    private func navigate(confirmWhen shouldConfirm: Bool? = nil, _ action: @escaping () -> Void) {
        if shouldConfirm ?? hasUnsavedChanges { pendingNavigation = action; confirmDiscard = true }
        else { action() }
    }

    private func sectionHeader(_ title: LocalizedStringKey) -> some View {
        Text(title)
            .font(.suit(.subheadline, weight: .semibold))
            .foregroundStyle(Color.roomInkSecondary)
    }

    private func formattedEntryDate(_ key: String) -> String {
        guard let date = ProJournalStore.date(fromKey: key) else { return key }
        return date.formatted(.dateTime.weekday(.abbreviated).month(.abbreviated).day().year())
    }

    private func loadPlan() {
        let plan = store.data.plans[weekKey]
        intention = plan?.intention ?? ""
        context = plan?.context ?? goal.rawValue
        weekdays = plan?.weekdays ?? [2, 3, 4, 5, 6]
        baseline.plan = planDraft
        planFeedback = nil
        planFeedbackIsError = false
    }

    private func loadReflection() {
        let reflection = store.data.reflections[ProJournalStore.key(reflectionDate)]
        note = reflection?.note ?? ""
        outcome = reflection?.outcome ?? ProJournalStore.outcomes[0]
        baseline.reflection = reflectionDraft
        reflectionFeedback = nil
        reflectionFeedbackIsError = false
    }

    private func perform(section: String? = nil, isDelete: Bool = false, _ action: () throws -> Void) {
        do { try action(); error = nil; exportText = nil; saved = !isDelete }
        catch ProJournalStore.Failure.accessRequired {
            error = roomString("An active Pro subscription is required to save new changes.")
        } catch {
            self.error = roomString("The journal could not be saved. Your previous data is unchanged. Try again.")
        }
        if section == "plan" {
            planFeedbackIsError = error != nil
            planFeedback = error ?? roomString("Saved on this iPhone.")
            reflectionFeedback = nil; reflectionFeedbackIsError = false; saved = false; error = nil
        } else if section == "reflection" {
            reflectionFeedbackIsError = error != nil
            reflectionFeedback = error ?? roomString("Saved on this iPhone.")
            planFeedback = nil; planFeedbackIsError = false; saved = false; error = nil
        } else {
            planFeedback = nil; planFeedbackIsError = false
            reflectionFeedback = nil; reflectionFeedbackIsError = false
        }
    }
}

struct ProJournalView: View {
    let goal: FocusGoal
    @Environment(\.dismiss) private var dismiss
    @State private var hasUnsavedChanges = false

    var body: some View {
        ScrollView {
            ProJournalContent(
                goal: goal,
                isEmbedded: false,
                onUnsavedChangesChanged: { hasUnsavedChanges = $0 },
                onRequestDismiss: { dismiss() }
            )
            .frame(maxWidth: 560, alignment: .leading)
            .padding(.horizontal, 20)
            .padding(.vertical, 18)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .scrollDismissesKeyboard(.interactively)
        .background(Color.roomCanvas)
        .tint(Color.roomAction)
        .navigationTitle("Plans & reflections")
        .navigationBarTitleDisplayMode(.inline)
        .interactiveDismissDisabled(hasUnsavedChanges)
    }
}
