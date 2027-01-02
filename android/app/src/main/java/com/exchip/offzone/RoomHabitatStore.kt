package com.exchip.offzone

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import java.time.LocalDate

enum class RoomItemId(val wire: String) {
    CUSHION("cushion"),
    YARN("yarn"),
    LAMP("lamp"),
    PLANT("plant"),
    RUG("rug"),
    TOWER("tower"),
    CLOCK("clock"),
    FISHBOWL("fishbowl");

    companion object {
        fun fromWire(value: String?): RoomItemId? = entries.firstOrNull { it.wire == value }
    }
}

enum class RoomItemInteractionMood {
    NAP,
    PLAY,
    PERCH,
    WATCH,
    COZY,
}

data class RoomItemSpec(
    val id: RoomItemId,
    val cost: Int,
    @param:DrawableRes val drawableRes: Int,
    @param:StringRes val nameRes: Int,
    @param:StringRes val descRes: Int,
    val slotX: Float,
    val slotY: Float,
    val sizeFraction: Float,
    val zOrder: Int,
    val interactionMood: RoomItemInteractionMood,
) {
    fun resolvedSlot(placedIds: Set<RoomItemId>): Pair<Float, Float> =
        if (id == RoomItemId.FISHBOWL && RoomItemId.LAMP !in placedIds) {
            0.82f to 0.80f
        } else {
            slotX to slotY
        }
}

data class RoomHabitatState(
    val credits: Int = RoomHabitatStore.STARTER_CREDITS,
    val unlockedIds: Set<RoomItemId> = RoomHabitatStore.STARTER_ITEMS,
    val placedIds: Set<RoomItemId> = RoomHabitatStore.STARTER_ITEMS,
    val recentRewardDelta: Int = 0,
    val recentRewardTick: Long = 0L,
    val lastPlacedItem: RoomItemId? = null,
)

enum class UnlockResult {
    UNLOCKED_AND_PLACED,
    PLACED,
    REMOVED,
    INSUFFICIENT_CREDITS,
}

/**
 * Persistent credit economy and 16-bit Pixel Nook room furniture store.
 * Uses idempotent reward keys and an injectable [HabitatStorage] backend for pure JVM unit tests.
 */
object RoomHabitatStore {
    const val PREFS_NAME = "room_habitat"
    const val STARTER_CREDITS = 20
    const val COOLDOWN_RESIST_REWARD = 5
    const val COOLDOWN_RESIST_DAILY_CAP = 3
    const val FIRST_RULE_REWARD = 10
    const val COMPLETED_SESSION_REWARD = 10
    const val DAILY_LIMIT_KEPT_REWARD = 15
    const val STREAK_3_REWARD = 20
    const val STREAK_7_REWARD = 50
    const val STREAK_14_REWARD = 100
    const val MAX_REWARD_KEYS = 256

    val STARTER_ITEMS: Set<RoomItemId> = setOf(RoomItemId.CUSHION, RoomItemId.YARN)

    private const val KEY_INITIALIZED = "initialized"
    private const val KEY_CREDITS = "credits"
    private const val KEY_UNLOCKED = "unlocked_ids"
    private const val KEY_PLACED = "placed_ids"
    private const val KEY_REWARD_KEYS = "reward_keys"

    val catalog: List<RoomItemSpec> = listOf(
        RoomItemSpec(
            id = RoomItemId.CUSHION,
            cost = 0,
            drawableRes = R.drawable.nook_px_item_cushion,
            nameRes = R.string.room_item_cushion,
            descRes = R.string.room_item_cushion_desc,
            slotX = 0.44f,
            slotY = 0.84f,
            sizeFraction = 0.20f,
            zOrder = 2,
            interactionMood = RoomItemInteractionMood.NAP,
        ),
        RoomItemSpec(
            id = RoomItemId.YARN,
            cost = 0,
            drawableRes = R.drawable.nook_px_item_yarn,
            nameRes = R.string.room_item_yarn,
            descRes = R.string.room_item_yarn_desc,
            slotX = 0.62f,
            slotY = 0.87f,
            sizeFraction = 0.12f,
            zOrder = 3,
            interactionMood = RoomItemInteractionMood.PLAY,
        ),
        RoomItemSpec(
            id = RoomItemId.LAMP,
            cost = 15,
            drawableRes = R.drawable.nook_px_item_lamp,
            nameRes = R.string.room_item_lamp,
            descRes = R.string.room_item_lamp_desc,
            slotX = 0.74f,
            slotY = 0.74f,
            sizeFraction = 0.26f,
            zOrder = 2,
            interactionMood = RoomItemInteractionMood.COZY,
        ),
        RoomItemSpec(
            id = RoomItemId.PLANT,
            cost = 15,
            drawableRes = R.drawable.nook_px_item_plant,
            nameRes = R.string.room_item_plant,
            descRes = R.string.room_item_plant_desc,
            slotX = 0.86f,
            slotY = 0.70f,
            sizeFraction = 0.21f,
            zOrder = 2,
            interactionMood = RoomItemInteractionMood.COZY,
        ),
        RoomItemSpec(
            id = RoomItemId.RUG,
            cost = 20,
            drawableRes = R.drawable.nook_px_item_rug,
            nameRes = R.string.room_item_rug,
            descRes = R.string.room_item_rug_desc,
            slotX = 0.50f,
            slotY = 0.85f,
            sizeFraction = 0.36f,
            zOrder = 1,
            interactionMood = RoomItemInteractionMood.COZY,
        ),
        RoomItemSpec(
            id = RoomItemId.TOWER,
            cost = 25,
            drawableRes = R.drawable.nook_px_item_tower,
            nameRes = R.string.room_item_tower,
            descRes = R.string.room_item_tower_desc,
            slotX = 0.15f,
            slotY = 0.73f,
            sizeFraction = 0.26f,
            zOrder = 2,
            interactionMood = RoomItemInteractionMood.PERCH,
        ),
        RoomItemSpec(
            id = RoomItemId.CLOCK,
            cost = 30,
            drawableRes = R.drawable.nook_px_item_clock,
            nameRes = R.string.room_item_clock,
            descRes = R.string.room_item_clock_desc,
            slotX = 0.30f,
            slotY = 0.31f,
            sizeFraction = 0.15f,
            zOrder = 1,
            interactionMood = RoomItemInteractionMood.COZY,
        ),
        RoomItemSpec(
            id = RoomItemId.FISHBOWL,
            cost = 35,
            drawableRes = R.drawable.nook_px_item_fishbowl,
            nameRes = R.string.room_item_fishbowl,
            descRes = R.string.room_item_fishbowl_desc,
            slotX = 0.81f,
            slotY = 0.63f,
            sizeFraction = 0.14f,
            zOrder = 3,
            interactionMood = RoomItemInteractionMood.WATCH,
        ),
    )

    private val catalogById: Map<RoomItemId, RoomItemSpec> = catalog.associateBy { it.id }

    fun spec(id: RoomItemId): RoomItemSpec = catalogById.getValue(id)

    internal interface HabitatStorage {
        fun isInitialized(): Boolean
        fun setInitialized(value: Boolean)
        fun getCredits(): Int
        fun setCredits(value: Int)
        fun getUnlockedIds(): Set<RoomItemId>
        fun setUnlockedIds(ids: Set<RoomItemId>)
        fun getPlacedIds(): Set<RoomItemId>
        fun setPlacedIds(ids: Set<RoomItemId>)
        fun getRewardKeys(): List<String>
        fun setRewardKeys(keys: List<String>)
    }

    internal class InMemoryHabitatStorage : HabitatStorage {
        private var initialized = false
        private var credits = STARTER_CREDITS
        private var unlocked: Set<RoomItemId> = STARTER_ITEMS
        private var placed: Set<RoomItemId> = STARTER_ITEMS
        private var keys: List<String> = emptyList()

        override fun isInitialized(): Boolean = initialized
        override fun setInitialized(value: Boolean) { initialized = value }
        override fun getCredits(): Int = credits
        override fun setCredits(value: Int) { credits = value }
        override fun getUnlockedIds(): Set<RoomItemId> = unlocked
        override fun setUnlockedIds(ids: Set<RoomItemId>) { unlocked = ids.toSet() }
        override fun getPlacedIds(): Set<RoomItemId> = placed
        override fun setPlacedIds(ids: Set<RoomItemId>) { placed = ids.toSet() }
        override fun getRewardKeys(): List<String> = keys.toList()
        override fun setRewardKeys(keys: List<String>) { this.keys = keys.toList() }
    }

    private fun prefsStorage(context: Context): HabitatStorage {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return object : HabitatStorage {
            override fun isInitialized(): Boolean = prefs.getBoolean(KEY_INITIALIZED, false)
            override fun setInitialized(value: Boolean) {
                prefs.edit().putBoolean(KEY_INITIALIZED, value).commit()
            }
            override fun getCredits(): Int = prefs.getInt(KEY_CREDITS, STARTER_CREDITS).coerceAtLeast(0)
            override fun setCredits(value: Int) {
                prefs.edit().putInt(KEY_CREDITS, value.coerceAtLeast(0)).commit()
            }
            override fun getUnlockedIds(): Set<RoomItemId> = decodeItemSet(prefs.getString(KEY_UNLOCKED, null))
            override fun setUnlockedIds(ids: Set<RoomItemId>) {
                prefs.edit().putString(KEY_UNLOCKED, encodeItemSet(ids)).commit()
            }
            override fun getPlacedIds(): Set<RoomItemId> = decodeItemSet(prefs.getString(KEY_PLACED, null))
            override fun setPlacedIds(ids: Set<RoomItemId>) {
                prefs.edit().putString(KEY_PLACED, encodeItemSet(ids)).commit()
            }
            override fun getRewardKeys(): List<String> {
                val arr = runCatching { JSONArray(prefs.getString(KEY_REWARD_KEYS, "[]") ?: "[]") }.getOrDefault(JSONArray())
                return (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
            }
            override fun setRewardKeys(keys: List<String>) {
                prefs.edit().putString(KEY_REWARD_KEYS, JSONArray(keys).toString()).commit()
            }
        }
    }

    private val mutableState = MutableStateFlow(RoomHabitatState())
    val state: StateFlow<RoomHabitatState> = mutableState.asStateFlow()

    @Volatile
    private var loadedFromPrefs = false

    @Synchronized
    fun initialize(context: Context): RoomHabitatState {
        if (!loadedFromPrefs) {
            return reload(context)
        }
        return mutableState.value
    }

    @Synchronized
    fun reload(context: Context): RoomHabitatState {
        val store = prefsStorage(context)
        val snap = ensureSeededAndRead(store)
        mutableState.value = snap.copy(
            recentRewardDelta = mutableState.value.recentRewardDelta,
            recentRewardTick = mutableState.value.recentRewardTick,
            lastPlacedItem = mutableState.value.lastPlacedItem?.takeIf { it in snap.placedIds },
        )
        loadedFromPrefs = true
        return mutableState.value
    }

    @Synchronized
    fun award(context: Context, rewardKey: String, amount: Int): Boolean {
        val store = prefsStorage(context)
        val awarded = award(store, rewardKey, amount)
        if (awarded) {
            val current = readState(store)
            mutableState.value = current.copy(
                recentRewardDelta = amount,
                recentRewardTick = System.currentTimeMillis(),
                lastPlacedItem = mutableState.value.lastPlacedItem?.takeIf { it in current.placedIds },
            )
            loadedFromPrefs = true
        } else if (!loadedFromPrefs) {
            reload(context)
        }
        return awarded
    }

    internal fun award(store: HabitatStorage, rewardKey: String, amount: Int): Boolean {
        if (rewardKey.isBlank() || amount <= 0) return false
        ensureSeededAndRead(store)
        val keys = store.getRewardKeys().toMutableList()
        if (rewardKey in keys) return false
        keys.add(rewardKey)
        val trimmed = if (keys.size > MAX_REWARD_KEYS) keys.takeLast(MAX_REWARD_KEYS) else keys
        val nextCredits = (store.getCredits().coerceAtLeast(0).toLong() + amount.toLong())
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        store.setRewardKeys(trimmed)
        store.setCredits(nextCredits)
        return true
    }

    @Synchronized
    fun awardCooldownResist(
        context: Context,
        dayKey: String = FocusStatsStore.dayKey(LocalDate.now()),
    ): Boolean {
        val store = prefsStorage(context)
        val awarded = awardCooldownResist(store, dayKey)
        if (awarded) {
            val current = readState(store)
            mutableState.value = current.copy(
                recentRewardDelta = COOLDOWN_RESIST_REWARD,
                recentRewardTick = System.currentTimeMillis(),
                lastPlacedItem = mutableState.value.lastPlacedItem?.takeIf { it in current.placedIds },
            )
            loadedFromPrefs = true
        } else if (!loadedFromPrefs) {
            reload(context)
        }
        return awarded
    }

    internal fun awardCooldownResist(store: HabitatStorage, dayKey: String): Boolean {
        if (dayKey.isBlank()) return false
        ensureSeededAndRead(store)
        val existing = store.getRewardKeys().toSet()
        for (slot in 1..COOLDOWN_RESIST_DAILY_CAP) {
            val key = "cooldown_resist_${dayKey}_$slot"
            if (key !in existing) {
                return award(store, key, COOLDOWN_RESIST_REWARD)
            }
        }
        return false
    }

    @Synchronized
    fun awardFirstRule(context: Context): Boolean =
        award(context, "rule_first_created", FIRST_RULE_REWARD)

    internal fun awardFirstRule(store: HabitatStorage): Boolean =
        award(store, "rule_first_created", FIRST_RULE_REWARD)

    @Synchronized
    fun awardCompletedSession(context: Context, sessionKey: String): Boolean {
        if (sessionKey.isBlank()) return false
        return award(context, "session_complete_$sessionKey", COMPLETED_SESSION_REWARD)
    }

    internal fun awardCompletedSession(store: HabitatStorage, sessionKey: String): Boolean {
        if (sessionKey.isBlank()) return false
        return award(store, "session_complete_$sessionKey", COMPLETED_SESSION_REWARD)
    }

    @Synchronized
    fun syncDailyAndStreakRewards(
        context: Context,
        hasEnabledRules: Boolean,
        statsSnapshot: FocusStatsSnapshot,
        today: LocalDate = LocalDate.now(),
    ): Int {
        val store = prefsStorage(context)
        val totalAwarded = syncDailyAndStreakRewards(store, hasEnabledRules, statsSnapshot, today)
        if (totalAwarded > 0) {
            val current = readState(store)
            mutableState.value = current.copy(
                recentRewardDelta = totalAwarded,
                recentRewardTick = System.currentTimeMillis(),
                lastPlacedItem = mutableState.value.lastPlacedItem?.takeIf { it in current.placedIds },
            )
            loadedFromPrefs = true
        } else if (!loadedFromPrefs) {
            reload(context)
        }
        return totalAwarded
    }

    internal fun syncDailyAndStreakRewards(
        store: HabitatStorage,
        hasEnabledRules: Boolean,
        statsSnapshot: FocusStatsSnapshot,
        today: LocalDate = LocalDate.now(),
    ): Int {
        ensureSeededAndRead(store)
        var gained = 0
        val dayKey = FocusStatsStore.dayKey(today)
        if (statsSnapshot.todayMinutes > 0 || (hasEnabledRules && statsSnapshot.streakDays > 0)) {
            if (award(store, "daily_limit_kept_$dayKey", DAILY_LIMIT_KEPT_REWARD)) {
                gained += DAILY_LIMIT_KEPT_REWARD
            }
        }
        if (statsSnapshot.streakDays >= 3 && award(store, "streak_3", STREAK_3_REWARD)) {
            gained += STREAK_3_REWARD
        }
        if (statsSnapshot.streakDays >= 7 && award(store, "streak_7", STREAK_7_REWARD)) {
            gained += STREAK_7_REWARD
        }
        if (statsSnapshot.streakDays >= 14 && award(store, "streak_14", STREAK_14_REWARD)) {
            gained += STREAK_14_REWARD
        }
        return gained
    }

    @Synchronized
    fun unlockOrTogglePlace(context: Context, itemId: RoomItemId): UnlockResult {
        val store = prefsStorage(context)
        val result = unlockOrTogglePlace(store, itemId)
        val current = readState(store)
        val lastPlaced = when (result) {
            UnlockResult.UNLOCKED_AND_PLACED, UnlockResult.PLACED -> itemId
            UnlockResult.REMOVED -> mutableState.value.lastPlacedItem?.takeIf { it != itemId && it in current.placedIds }
            UnlockResult.INSUFFICIENT_CREDITS -> mutableState.value.lastPlacedItem?.takeIf { it in current.placedIds }
        }
        mutableState.value = current.copy(
            recentRewardDelta = mutableState.value.recentRewardDelta,
            recentRewardTick = mutableState.value.recentRewardTick,
            lastPlacedItem = lastPlaced,
        )
        loadedFromPrefs = true
        return result
    }

    internal fun unlockOrTogglePlace(store: HabitatStorage, itemId: RoomItemId): UnlockResult {
        ensureSeededAndRead(store)
        val spec = spec(itemId)
        val unlocked = store.getUnlockedIds().toMutableSet()
        val placed = store.getPlacedIds().toMutableSet()
        if (itemId !in unlocked) {
            val credits = store.getCredits().coerceAtLeast(0)
            if (credits < spec.cost) {
                return UnlockResult.INSUFFICIENT_CREDITS
            }
            store.setCredits(credits - spec.cost)
            unlocked.add(itemId)
            placed.add(itemId)
            store.setUnlockedIds(unlocked)
            store.setPlacedIds(placed)
            return UnlockResult.UNLOCKED_AND_PLACED
        }
        return if (itemId in placed) {
            placed.remove(itemId)
            store.setPlacedIds(placed)
            UnlockResult.REMOVED
        } else {
            placed.add(itemId)
            store.setPlacedIds(placed)
            UnlockResult.PLACED
        }
    }

    internal fun readState(store: HabitatStorage): RoomHabitatState {
        ensureSeededAndRead(store)
        val unlocked = store.getUnlockedIds() + STARTER_ITEMS
        val placed = store.getPlacedIds().filter { it in unlocked }.toSet()
        return RoomHabitatState(
            credits = store.getCredits().coerceAtLeast(0),
            unlockedIds = unlocked,
            placedIds = placed,
        )
    }

    private fun ensureSeededAndRead(store: HabitatStorage): RoomHabitatState {
        if (!store.isInitialized()) {
            store.setCredits(STARTER_CREDITS)
            store.setUnlockedIds(STARTER_ITEMS)
            store.setPlacedIds(STARTER_ITEMS)
            store.setRewardKeys(emptyList())
            store.setInitialized(true)
        }
        val unlocked = store.getUnlockedIds() + STARTER_ITEMS
        val placed = store.getPlacedIds().filter { it in unlocked }.toSet()
        return RoomHabitatState(
            credits = store.getCredits().coerceAtLeast(0),
            unlockedIds = unlocked,
            placedIds = placed,
        )
    }

    @Synchronized
    internal fun resetForTest(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        loadedFromPrefs = false
        mutableState.value = RoomHabitatState()
        reload(context)
    }

    private fun encodeItemSet(ids: Set<RoomItemId>): String =
        JSONArray(ids.map { it.wire }.sorted()).toString()

    private fun decodeItemSet(raw: String?): Set<RoomItemId> {
        if (raw.isNullOrBlank()) return emptySet()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptySet()
        val out = mutableSetOf<RoomItemId>()
        for (i in 0 until arr.length()) {
            RoomItemId.fromWire(arr.optString(i))?.let(out::add)
        }
        return out
    }
}
