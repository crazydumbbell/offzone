import CoreGraphics
import Foundation

enum RoomItemID: String, CaseIterable, Codable, Identifiable, Hashable {
    case cushion
    case yarn
    case lamp
    case plant
    case rug
    case tower
    case clock
    case fishbowl

    var id: String { rawValue }

    var titleKey: String {
        "room_item_\(rawValue)_title"
    }
}

struct RoomItemSpec: Equatable, Identifiable {
    let id: RoomItemID
    let cost: Int
    let slot: CGPoint
    let alternateSlotWhenLampMissing: CGPoint?
    let sizeFraction: CGFloat
    let zOrder: Int
    let assetName: String

    func resolvedSlot(placedIDs: Set<RoomItemID>) -> CGPoint {
        if let alternate = alternateSlotWhenLampMissing, !placedIDs.contains(.lamp) {
            return alternate
        }
        return slot
    }

    static let catalog: [RoomItemSpec] = [
        RoomItemSpec(
            id: .cushion,
            cost: 0,
            slot: CGPoint(x: 0.44, y: 0.84),
            alternateSlotWhenLampMissing: nil,
            sizeFraction: 0.20,
            zOrder: 2,
            assetName: "NookPixel-item-cushion"
        ),
        RoomItemSpec(
            id: .yarn,
            cost: 0,
            slot: CGPoint(x: 0.62, y: 0.87),
            alternateSlotWhenLampMissing: nil,
            sizeFraction: 0.12,
            zOrder: 3,
            assetName: "NookPixel-item-yarn"
        ),
        RoomItemSpec(
            id: .lamp,
            cost: 15,
            slot: CGPoint(x: 0.74, y: 0.74),
            alternateSlotWhenLampMissing: nil,
            sizeFraction: 0.26,
            zOrder: 2,
            assetName: "NookPixel-item-lamp"
        ),
        RoomItemSpec(
            id: .plant,
            cost: 15,
            slot: CGPoint(x: 0.86, y: 0.70),
            alternateSlotWhenLampMissing: nil,
            sizeFraction: 0.21,
            zOrder: 2,
            assetName: "NookPixel-item-plant"
        ),
        RoomItemSpec(
            id: .rug,
            cost: 20,
            slot: CGPoint(x: 0.50, y: 0.85),
            alternateSlotWhenLampMissing: nil,
            sizeFraction: 0.36,
            zOrder: 1,
            assetName: "NookPixel-item-rug"
        ),
        RoomItemSpec(
            id: .tower,
            cost: 25,
            slot: CGPoint(x: 0.15, y: 0.73),
            alternateSlotWhenLampMissing: nil,
            sizeFraction: 0.26,
            zOrder: 2,
            assetName: "NookPixel-item-tower"
        ),
        RoomItemSpec(
            id: .clock,
            cost: 30,
            slot: CGPoint(x: 0.30, y: 0.31),
            alternateSlotWhenLampMissing: nil,
            sizeFraction: 0.15,
            zOrder: 1,
            assetName: "NookPixel-item-clock"
        ),
        RoomItemSpec(
            id: .fishbowl,
            cost: 35,
            slot: CGPoint(x: 0.81, y: 0.63),
            alternateSlotWhenLampMissing: CGPoint(x: 0.82, y: 0.80),
            sizeFraction: 0.14,
            zOrder: 3,
            assetName: "NookPixel-item-fishbowl"
        )
    ]

    static let byID: [RoomItemID: RoomItemSpec] = Dictionary(
        uniqueKeysWithValues: catalog.map { ($0.id, $0) }
    )

    static func spec(for id: RoomItemID) -> RoomItemSpec {
        byID[id]!
    }
}

enum RoomUnlockOutcome: Equatable {
    case unlockedAndPlaced
    case placed
    case removed
    case insufficientCredits(needed: Int)
}

@MainActor
final class RoomHabitatStore: ObservableObject {
    static let starterCredits = 20
    static let starterItems: Set<RoomItemID> = [.cushion, .yarn]
    static let maxAwardHistory = 256

    private enum Keys {
        static let credits = "roomHabitat.v1.credits"
        static let unlocked = "roomHabitat.v1.unlocked"
        static let placed = "roomHabitat.v1.placed"
        static let awarded = "roomHabitat.v1.awardedKeys"
        static let initialized = "roomHabitat.v1.initialized"
    }

    private let defaults: UserDefaults
    private var awardedHistory: [String]
    private var awardedSet: Set<String>

    @Published private(set) var credits: Int
    @Published private(set) var unlockedIDs: Set<RoomItemID>
    @Published private(set) var placedIDs: Set<RoomItemID>
    @Published private(set) var recentRewardDelta: Int = 0
    @Published private(set) var recentRewardTick: Int = 0

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        if defaults.bool(forKey: Keys.initialized) {
            let storedCredits = max(0, defaults.integer(forKey: Keys.credits))
            let unlockedRaw = defaults.stringArray(forKey: Keys.unlocked) ?? []
            let placedRaw = defaults.stringArray(forKey: Keys.placed) ?? []
            var unlocked = Set(unlockedRaw.compactMap(RoomItemID.init(rawValue:)))
            unlocked.formUnion(Self.starterItems)
            let placed = Set(placedRaw.compactMap(RoomItemID.init(rawValue:))).intersection(unlocked)
            let history = defaults.stringArray(forKey: Keys.awarded) ?? []

            self.credits = storedCredits
            self.unlockedIDs = unlocked
            self.placedIDs = placed
            self.awardedHistory = Array(history.suffix(Self.maxAwardHistory))
            self.awardedSet = Set(self.awardedHistory)
        } else {
            self.credits = Self.starterCredits
            self.unlockedIDs = Self.starterItems
            self.placedIDs = Self.starterItems
            self.awardedHistory = []
            self.awardedSet = []
            persist()
        }
    }

    static func reset(defaults: UserDefaults = .standard) {
        defaults.removeObject(forKey: Keys.credits)
        defaults.removeObject(forKey: Keys.unlocked)
        defaults.removeObject(forKey: Keys.placed)
        defaults.removeObject(forKey: Keys.awarded)
        defaults.removeObject(forKey: Keys.initialized)
    }

    var placedSpecsSorted: [RoomItemSpec] {
        RoomItemSpec.catalog
            .filter { placedIDs.contains($0.id) }
            .sorted { lhs, rhs in
                if lhs.zOrder != rhs.zOrder { return lhs.zOrder < rhs.zOrder }
                return lhs.id.rawValue < rhs.id.rawValue
            }
    }

    @discardableResult
    func award(rewardKey: String, amount: Int) -> Bool {
        let key = rewardKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !key.isEmpty, amount > 0, !awardedSet.contains(key) else {
            return false
        }
        awardedSet.insert(key)
        awardedHistory.append(key)
        if awardedHistory.count > Self.maxAwardHistory {
            let overflow = awardedHistory.count - Self.maxAwardHistory
            let dropped = awardedHistory.prefix(overflow)
            awardedHistory.removeFirst(overflow)
            for oldKey in dropped {
                awardedSet.remove(oldKey)
            }
        }
        credits += amount
        recentRewardDelta = amount
        recentRewardTick &+= 1
        persist()
        return true
    }

    @discardableResult
    func awardCooldownResist(dayKey: String) -> Bool {
        let trimmed = dayKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        for slot in 1...3 {
            if award(rewardKey: "cooldown_resist_\(trimmed)_\(slot)", amount: 5) {
                return true
            }
        }
        return false
    }

    @discardableResult
    func awardFirstRule() -> Bool {
        award(rewardKey: "rule_first_created", amount: 10)
    }

    @discardableResult
    func awardCompletedSession(sessionKey: String) -> Bool {
        let trimmed = sessionKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        return award(rewardKey: "session_complete_\(trimmed)", amount: 10)
    }

    func syncDailyAndStreakRewards(
        hasEnabledRules: Bool,
        streakDays: Int,
        todayMinutes: Int,
        dayKey: String
    ) {
        let trimmed = dayKey.trimmingCharacters(in: .whitespacesAndNewlines)
        var totalGained = 0
        if !trimmed.isEmpty && (todayMinutes > 0 || (hasEnabledRules && streakDays > 0)) {
            if awardSilent(rewardKey: "daily_limit_kept_\(trimmed)", amount: 15) {
                totalGained += 15
            }
        }
        if streakDays >= 3 && awardSilent(rewardKey: "streak_3", amount: 20) {
            totalGained += 20
        }
        if streakDays >= 7 && awardSilent(rewardKey: "streak_7", amount: 50) {
            totalGained += 50
        }
        if streakDays >= 14 && awardSilent(rewardKey: "streak_14", amount: 100) {
            totalGained += 100
        }
        if totalGained > 0 {
            recentRewardDelta = totalGained
            recentRewardTick &+= 1
            persist()
        }
    }

    private func awardSilent(rewardKey: String, amount: Int) -> Bool {
        let key = rewardKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !key.isEmpty, amount > 0, !awardedSet.contains(key) else {
            return false
        }
        awardedSet.insert(key)
        awardedHistory.append(key)
        if awardedHistory.count > Self.maxAwardHistory {
            let overflow = awardedHistory.count - Self.maxAwardHistory
            let dropped = awardedHistory.prefix(overflow)
            awardedHistory.removeFirst(overflow)
            for oldKey in dropped {
                awardedSet.remove(oldKey)
            }
        }
        credits += amount
        return true
    }

    @discardableResult
    func unlockOrTogglePlace(_ itemID: RoomItemID) -> RoomUnlockOutcome {
        if unlockedIDs.contains(itemID) {
            if placedIDs.contains(itemID) {
                placedIDs.remove(itemID)
                persist()
                return .removed
            } else {
                placedIDs.insert(itemID)
                persist()
                return .placed
            }
        }

        let cost = RoomItemSpec.spec(for: itemID).cost
        guard credits >= cost else {
            return .insufficientCredits(needed: cost - credits)
        }
        credits -= cost
        unlockedIDs.insert(itemID)
        placedIDs.insert(itemID)
        persist()
        return .unlockedAndPlaced
    }

    private func persist() {
        defaults.set(true, forKey: Keys.initialized)
        defaults.set(credits, forKey: Keys.credits)
        defaults.set(unlockedIDs.map(\.rawValue).sorted(), forKey: Keys.unlocked)
        defaults.set(placedIDs.map(\.rawValue).sorted(), forKey: Keys.placed)
        defaults.set(awardedHistory, forKey: Keys.awarded)
    }
}
