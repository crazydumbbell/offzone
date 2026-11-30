import DeviceActivity

final class RoomDNSMonitor: DeviceActivityMonitor {
    override func intervalDidStart(for activity: DeviceActivityName) {
        super.intervalDidStart(for: activity)
        guard activity == .roomDNS else { return }
        // Location authorization belongs to the main app's TCC identity; never query CLLocationManager here.
        SharedState.reconcileRestrictions(locationAllowed: nil, intervalEnded: false, waitForNotifications: true)
    }

    override func intervalDidEnd(for activity: DeviceActivityName) {
        super.intervalDidEnd(for: activity)
        if activity == .quickFocus { QuickFocus.finish(completed: true); return }
        guard activity == .roomDNS else { return }
        SharedState.reconcileRestrictions(locationAllowed: nil, intervalEnded: true, waitForNotifications: true)
    }
}
