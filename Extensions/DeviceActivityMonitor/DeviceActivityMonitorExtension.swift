import DeviceActivity
import Foundation

final class RoomDNSMonitor: DeviceActivityMonitor {
    override func intervalDidStart(for activity: DeviceActivityName) {
        super.intervalDidStart(for: activity)
        if let slot = DeviceActivityName.slot(for: activity) {
            // Location authorization belongs to the main app's TCC identity; never query CLLocationManager here.
            SharedState.handleDailySlotIntervalStart(slot: slot)
            SharedState.reconcileRestrictions(locationAllowed: nil, intervalEnded: false, intervalStarted: true, startedSlot: slot, waitForNotifications: true)
            return
        }
        guard activity == .roomDNS else { return }
        SharedState.reconcileRestrictions(locationAllowed: nil, intervalEnded: false, intervalStarted: true, waitForNotifications: true)
    }

    override func intervalDidEnd(for activity: DeviceActivityName) {
        super.intervalDidEnd(for: activity)
        if activity == .openLimitReapply || activity == .openLimitPass {
            OpenCountLedger.reapplyExpiredPasses(coalescingGraceSeconds: 30)
            SharedState.reconcileRestrictions(locationAllowed: nil, intervalEnded: false, waitForNotifications: true)
            return
        }
        if activity == .quickFocus || activity == .intervalResume {
            QuickFocus.finishFromMonitor()
            scheduleNextIntervalResumeIfResting()
            return
        }
        if let slot = DeviceActivityName.slot(for: activity) {
            SharedState.reconcileRestrictions(
                locationAllowed: nil,
                intervalEnded: true,
                endedSlot: slot,
                waitForNotifications: true
            )
            return
        }
        guard activity == .roomDNS else { return }
        SharedState.reconcileRestrictions(locationAllowed: nil, intervalEnded: true, waitForNotifications: true)
    }

    override func intervalWillEndWarning(for activity: DeviceActivityName) {
        super.intervalWillEndWarning(for: activity)
        if activity == .openLimitReapply || activity == .openLimitPass {
            OpenCountLedger.reapplyExpiredPasses(coalescingGraceSeconds: 30)
            SharedState.reconcileRestrictions(locationAllowed: nil, intervalEnded: false, waitForNotifications: true)
            return
        }
        guard activity == .intervalResume else { return }
        QuickFocus.resumeIntervalFromExtension()
    }

    override func eventDidReachThreshold(
        _ event: DeviceActivityEvent.Name,
        activity: DeviceActivityName
    ) {
        super.eventDidReachThreshold(event, activity: activity)
        if activity == .openLimitPass || DeviceActivityEvent.Name.isOpenLimitPassEvent(event) {
            OpenCountLedger.handleOpenLimitPassThreshold(eventName: event.rawValue)
            OpenCountLedger.reapplyExpiredPasses(coalescingGraceSeconds: 30)
            SharedState.reconcileRestrictions(locationAllowed: nil, intervalEnded: false, waitForNotifications: true)
            return
        }
        guard let parsed = DeviceActivityEvent.Name.parseDailyEvent(event) else { return }
        if let activitySlot = DeviceActivityName.slot(for: activity), activitySlot != parsed.slot {
            return
        }
        SharedState.handleDailyThresholdEvent(slot: parsed.slot, quarter: parsed.quarter)
    }

    private func scheduleNextIntervalResumeIfResting() {
#if !targetEnvironment(simulator)
        guard let state = QuickFocus.intervalState,
              state.phase == .rest,
              state.currentRound < state.totalRounds else {
            return
        }
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = .gmt
        let parts: Set<Calendar.Component> = [.year, .month, .day, .hour, .minute, .second, .timeZone]
        let resumeEnd = state.phaseEndsAt.addingTimeInterval(TimeInterval(state.preset.focusMinutes * 60))
        let schedule = DeviceActivitySchedule(
            intervalStart: utc.dateComponents(parts, from: state.phaseStartedAt),
            intervalEnd: utc.dateComponents(parts, from: resumeEnd),
            repeats: false,
            warningTime: DateComponents(minute: state.preset.focusMinutes)
        )
        try? DeviceActivityCenter().startMonitoring(.intervalResume, during: schedule)
#endif
    }
}
