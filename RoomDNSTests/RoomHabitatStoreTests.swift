import UIKit
import XCTest
@testable import RoomDNS

@MainActor
final class RoomHabitatStoreTests: XCTestCase {
    private var suiteName: String!
    private var defaults: UserDefaults!

    override func setUp() {
        super.setUp()
        suiteName = "com.exchip.offzone.habitat.tests.\(UUID().uuidString)"
        defaults = UserDefaults(suiteName: suiteName)!
        defaults.removePersistentDomain(forName: suiteName)
    }

    override func tearDown() {
        defaults.removePersistentDomain(forName: suiteName)
        defaults = nil
        suiteName = nil
        super.tearDown()
    }

    func testStarterStateAndAllPixelAssetsLoad() {
        let store = RoomHabitatStore(defaults: defaults)
        XCTAssertEqual(store.credits, 20)
        XCTAssertEqual(store.unlockedIDs, [.cushion, .yarn])
        XCTAssertEqual(store.placedIDs, [.cushion, .yarn])
        XCTAssertEqual(RoomItemID.allCases.count, 8)
        XCTAssertEqual(RoomItemSpec.catalog.count, 8)

        let allAssets = [
            "NookPixel-room-day", "NookPixel-room-night",
            "NookPixel-cat-idle", "NookPixel-cat-walk", "NookPixel-cat-nap",
            "NookPixel-cat-play", "NookPixel-cat-guard", "NookPixel-cat-alert",
            "NookPixel-cat-temptation", "NookPixel-cat-celebrate", "NookPixel-cat-sleepy",
            "NookPixel-item-cushion", "NookPixel-item-yarn", "NookPixel-item-tower",
            "NookPixel-item-fishbowl", "NookPixel-item-lamp", "NookPixel-item-plant",
            "NookPixel-item-rug", "NookPixel-item-clock"
        ]
        for asset in allAssets {
            XCTAssertNotNil(UIImage(named: asset), "Missing pixel asset: \(asset)")
        }
    }

    func testIdempotentRewardKeysAndValidation() {
        let store = RoomHabitatStore(defaults: defaults)
        XCTAssertFalse(store.award(rewardKey: "", amount: 10))
        XCTAssertFalse(store.award(rewardKey: "   ", amount: 10))
        XCTAssertFalse(store.award(rewardKey: "zero_amount", amount: 0))
        XCTAssertFalse(store.award(rewardKey: "neg_amount", amount: -5))
        XCTAssertEqual(store.credits, 20)
        XCTAssertEqual(store.recentRewardTick, 0)

        XCTAssertTrue(store.award(rewardKey: "custom_1", amount: 12))
        XCTAssertEqual(store.credits, 32)
        XCTAssertEqual(store.recentRewardDelta, 12)
        XCTAssertEqual(store.recentRewardTick, 1)

        XCTAssertFalse(store.award(rewardKey: "custom_1", amount: 12))
        XCTAssertEqual(store.credits, 32)
        XCTAssertEqual(store.recentRewardTick, 1)

        XCTAssertTrue(store.awardFirstRule())
        XCTAssertFalse(store.awardFirstRule())
        XCTAssertEqual(store.credits, 42)

        XCTAssertTrue(store.awardCompletedSession(sessionKey: "sess_1"))
        XCTAssertFalse(store.awardCompletedSession(sessionKey: "sess_1"))
        XCTAssertEqual(store.credits, 52)
    }

    func testCooldownResistCapsAtThreePerDay() {
        let store = RoomHabitatStore(defaults: defaults)
        XCTAssertTrue(store.awardCooldownResist(dayKey: "2027-01-02"))
        XCTAssertTrue(store.awardCooldownResist(dayKey: "2027-01-02"))
        XCTAssertTrue(store.awardCooldownResist(dayKey: "2027-01-02"))
        XCTAssertFalse(store.awardCooldownResist(dayKey: "2027-01-02"))
        XCTAssertEqual(store.credits, 35)

        // New day grants another 3x cap
        XCTAssertTrue(store.awardCooldownResist(dayKey: "2027-01-03"))
        XCTAssertEqual(store.credits, 40)
    }

    func testUnlockDeductionAndTogglePlaceWithoutLosingOwnership() {
        let store = RoomHabitatStore(defaults: defaults)

        // Fishbowl costs 35, starter has 20 -> rejected
        XCTAssertEqual(store.unlockOrTogglePlace(.fishbowl), .insufficientCredits(needed: 15))
        XCTAssertEqual(store.credits, 20)
        XCTAssertFalse(store.unlockedIDs.contains(.fishbowl))
        XCTAssertFalse(store.placedIDs.contains(.fishbowl))

        // Lamp costs 15 -> unlocked and placed, leaves 5 credits
        XCTAssertEqual(store.unlockOrTogglePlace(.lamp), .unlockedAndPlaced)
        XCTAssertEqual(store.credits, 5)
        XCTAssertTrue(store.unlockedIDs.contains(.lamp))
        XCTAssertTrue(store.placedIDs.contains(.lamp))

        // Toggle off removes from room without losing ownership or charging
        XCTAssertEqual(store.unlockOrTogglePlace(.lamp), .removed)
        XCTAssertEqual(store.credits, 5)
        XCTAssertTrue(store.unlockedIDs.contains(.lamp))
        XCTAssertFalse(store.placedIDs.contains(.lamp))

        // Toggle on places back without charging again
        XCTAssertEqual(store.unlockOrTogglePlace(.lamp), .placed)
        XCTAssertEqual(store.credits, 5)
        XCTAssertTrue(store.unlockedIDs.contains(.lamp))
        XCTAssertTrue(store.placedIDs.contains(.lamp))

        // Persists across reload
        let reloaded = RoomHabitatStore(defaults: defaults)
        XCTAssertEqual(reloaded.credits, 5)
        XCTAssertTrue(reloaded.unlockedIDs.contains(.lamp))
        XCTAssertTrue(reloaded.placedIDs.contains(.lamp))
    }

    func testDailyAndStreakMilestonesAreIdempotent() {
        let store = RoomHabitatStore(defaults: defaults)

        // No enabled rules and 0 minutes today -> no daily credit
        store.syncDailyAndStreakRewards(hasEnabledRules: false, streakDays: 0, todayMinutes: 0, dayKey: "2027-01-02")
        XCTAssertEqual(store.credits, 20)

        // Fresh install with enabled rules but 0 minutes and 0 streak -> must NOT prematurely award +15!
        store.syncDailyAndStreakRewards(hasEnabledRules: true, streakDays: 0, todayMinutes: 0, dayKey: "2027-01-02")
        XCTAssertEqual(store.credits, 20)
        XCTAssertEqual(store.recentRewardTick, 0)

        // Active rules + 3-day streak -> +15 daily +20 streak_3 = +35 combined delta (total 55)
        store.syncDailyAndStreakRewards(hasEnabledRules: true, streakDays: 3, todayMinutes: 0, dayKey: "2027-01-02")
        XCTAssertEqual(store.credits, 55)
        XCTAssertEqual(store.recentRewardDelta, 35)
        XCTAssertEqual(store.recentRewardTick, 1)

        // Re-sync same day -> no duplicate award
        store.syncDailyAndStreakRewards(hasEnabledRules: true, streakDays: 3, todayMinutes: 30, dayKey: "2027-01-02")
        XCTAssertEqual(store.credits, 55)

        // Reach 7-day streak -> +50 (total 105)
        store.syncDailyAndStreakRewards(hasEnabledRules: true, streakDays: 7, todayMinutes: 30, dayKey: "2027-01-02")
        XCTAssertEqual(store.credits, 105)

        // Reach 14-day streak -> +100 (total 205)
        store.syncDailyAndStreakRewards(hasEnabledRules: true, streakDays: 14, todayMinutes: 30, dayKey: "2027-01-02")
        XCTAssertEqual(store.credits, 205)

        // Re-sync 14-day streak -> idempotent
        store.syncDailyAndStreakRewards(hasEnabledRules: true, streakDays: 14, todayMinutes: 45, dayKey: "2027-01-02")
        XCTAssertEqual(store.credits, 205)
    }

    func testFishbowlResolvesAlternateSlotWhenLampNotPlaced() {
        let fishbowl = RoomItemSpec.spec(for: .fishbowl)
        XCTAssertEqual(fishbowl.resolvedSlot(placedIDs: [.lamp, .fishbowl]), CGPoint(x: 0.81, y: 0.63))
        XCTAssertEqual(fishbowl.resolvedSlot(placedIDs: [.fishbowl]), CGPoint(x: 0.82, y: 0.80))
    }
}
