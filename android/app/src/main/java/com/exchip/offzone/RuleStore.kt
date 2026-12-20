package com.exchip.offzone

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

class RuleStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("rules", Context.MODE_PRIVATE)
    private val mutableRules = MutableStateFlow(emptyList<FocusRule>())
    private val mutableError = MutableStateFlow(false)
    val rules = mutableRules.asStateFlow()
    val error = mutableError.asStateFlow()
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_SAVED || key == null) reload()
    }

    init {
        reload()
        preferences.registerOnSharedPreferenceChangeListener(listener)
    }

    @Synchronized
    private fun reload() {
        runCatching {
            val array = JSONArray(preferences.getString(KEY_SAVED, "[]") ?: "[]")
            val read = (0 until array.length()).map { decode(array.getJSONObject(it)) }
            require(read.map { it.id }.distinct().size == read.size)
            mutableRules.value = read
            mutableError.value = false
        }.onFailure { mutableError.value = true }
    }

    @Synchronized
    fun save(rule: FocusRule): Boolean {
        if (!rule.valid() || error.value) return false
        if (FocusController.isRuleLocked(rule.id)) return false
        val copy = rule.copy(packages = rule.packages.toSet(), perAppOpenLimits = rule.perAppOpenLimits.toMap())
        val updated = if (rules.value.any { it.id == copy.id }) {
            rules.value.map { if (it.id == copy.id) copy else it }
        } else {
            rules.value + copy
        }
        return write(updated)
    }

    @Synchronized
    fun delete(id: String): Boolean {
        if (error.value) return false
        if (FocusController.isRuleLocked(id)) return false
        val previous = rules.value
        val updated = previous.filterNot { it.id == id }
        if (!write(updated)) return false
        clearPendingAutoEnable(id)
        if (FocusController.state.value.enabledRules.any { it.id == id } && !FocusController.disableRule(id)) {
            write(previous)
            return false
        }
        return true
    }

    @Synchronized
    fun markPendingAutoEnable(id: String): Boolean {
        if (id.isBlank() || error.value) return false
        val current = preferences.getStringSet(KEY_PENDING_AUTO_ENABLE, emptySet()).orEmpty().toMutableSet()
        if (!current.add(id)) return true
        return preferences.edit().putStringSet(KEY_PENDING_AUTO_ENABLE, current).commit()
    }

    @Synchronized
    fun clearPendingAutoEnable(id: String? = null): Boolean {
        if (id == null) {
            return preferences.edit().remove(KEY_PENDING_AUTO_ENABLE).commit()
        }
        val current = preferences.getStringSet(KEY_PENDING_AUTO_ENABLE, emptySet()).orEmpty()
        if (id !in current) return true
        val next = current - id
        return preferences.edit().apply {
            if (next.isEmpty()) remove(KEY_PENDING_AUTO_ENABLE)
            else putStringSet(KEY_PENDING_AUTO_ENABLE, next)
        }.commit()
    }

    @Synchronized
    fun consumePendingAutoEnableIds(): List<String> {
        val raw = preferences.getStringSet(KEY_PENDING_AUTO_ENABLE, emptySet()).orEmpty()
        if (raw.isEmpty()) return emptyList()
        preferences.edit().remove(KEY_PENDING_AUTO_ENABLE).commit()
        val orderedSaved = rules.value.map { it.id }.filter { it in raw }
        val remainder = (raw - orderedSaved.toSet()).sorted()
        return orderedSaved + remainder
    }

    fun hasUnappliedChanges(id: String): Boolean =
        hasUnappliedChanges(
            id = id,
            enabledSnapshot = FocusController.state.value.enabledRules.ifEmpty {
                listOfNotNull(FocusController.state.value.appliedRule)
            },
        )

    internal fun hasUnappliedChanges(id: String, enabledSnapshot: List<FocusRule>): Boolean {
        val enabled = enabledSnapshot.firstOrNull { it.id == id } ?: return false
        return rules.value.firstOrNull { it.id == id }?.let { it != enabled } == true
    }

    @Synchronized
    private fun write(rules: List<FocusRule>): Boolean {
        val editor = preferences.edit()
        if (!preferences.contains(KEY_ORIGINAL)) {
            preferences.getString(KEY_SAVED, null)?.let { editor.putString(KEY_ORIGINAL, it) }
        }
        val ok = editor.putString(KEY_SAVED, JSONArray(rules.map(::encode)).toString()).commit()
        if (ok) mutableRules.value = rules
        return ok
    }

    internal fun appliedList(): List<FocusRule> = readAppliedList(preferences)

    internal fun applyList(rules: List<FocusRule>): Boolean = writeAppliedList(preferences, rules)

    internal fun applied(): FocusRule? = appliedList().firstOrNull()

    internal fun apply(rule: FocusRule?): Boolean = applyList(listOfNotNull(rule))

    companion object {
        private const val KEY_SAVED = "saved"
        private const val KEY_ORIGINAL = "original"
        private const val KEY_PENDING_AUTO_ENABLE = "pending_auto_enable_ids"
        internal const val KEY_APPLIED_LEGACY = "applied"
        internal const val KEY_APPLIED_LIST = "applied_list"

        /**
         * Reads enabled rule snapshots from `"applied_list"`, falling back seamlessly to
         * the legacy single `"applied"` entry when upgrading from v2.3.0.
         */
        internal fun readAppliedList(preferences: SharedPreferences): List<FocusRule> {
            val rawList = preferences.getString(KEY_APPLIED_LIST, null)
            val listMaps = rawList?.let { raw ->
                val array = JSONArray(raw)
                (0 until array.length()).map { jsonToMap(array.getJSONObject(it)) }
            }
            val legacyMap = if (listMaps == null) {
                preferences.getString(KEY_APPLIED_LEGACY, null)?.let { jsonToMap(JSONObject(it)) }
            } else {
                null
            }
            return resolveAppliedListFromMaps(listMaps, legacyMap)
        }

        internal fun writeAppliedList(preferences: SharedPreferences, rules: List<FocusRule>): Boolean {
            if (!validateAppliedList(rules)) return false
            return preferences.edit().apply {
                if (rules.isEmpty()) {
                    remove(KEY_APPLIED_LIST)
                    remove(KEY_APPLIED_LEGACY)
                } else {
                    putString(KEY_APPLIED_LIST, JSONArray(rules.map(::encode)).toString())
                    putString(KEY_APPLIED_LEGACY, encode(rules.first()).toString())
                }
            }.commit()
        }

        internal fun resolveAppliedListFromMaps(
            appliedList: List<Map<String, Any?>>?,
            legacyApplied: Map<String, Any?>?,
        ): List<FocusRule> {
            if (appliedList != null) {
                val parsed = appliedList.map(::decodeMap)
                require(parsed.size <= RulePolicy.MAX_ENABLED_RULES)
                require(parsed.map { it.id }.distinct().size == parsed.size)
                return parsed
            }
            if (legacyApplied == null) return emptyList()
            return listOf(decodeMap(legacyApplied))
        }

        internal fun validateAppliedList(rules: List<FocusRule>): Boolean =
            rules.size <= RulePolicy.MAX_ENABLED_RULES &&
                rules.map { it.id }.distinct().size == rules.size &&
                rules.all { it.valid() }

        internal fun hasUnappliedChangesInMaps(saved: List<FocusRule>, enabled: List<FocusRule>, id: String): Boolean {
            val armed = enabled.firstOrNull { it.id == id } ?: return false
            return saved.firstOrNull { it.id == id }?.let { it != armed } == true
        }

        internal fun encodeMap(rule: FocusRule): Map<String, Any?> = buildMap {
            put("id", rule.id)
            put("name", rule.name)
            put("packages", rule.packages.sorted())
            put("start", rule.startMinutes)
            put("end", rule.endMinutes)
            put("latitude", rule.latitude)
            put("longitude", rule.longitude)
            put("placeLabel", rule.placeLabel)
            put("days", rule.days)
            put("anywhere", rule.anywhere)
            put("lockMode", rule.lockMode.wire)
            put("kind", rule.kind.wire)
            put("dailyLimitMinutes", rule.dailyLimitMinutes)
            put("autoStart", rule.autoStart)
            put("dailyOpenLimit", rule.dailyOpenLimit)
            if (rule.perAppOpenLimits.isNotEmpty()) {
                put("perAppOpenLimits", rule.perAppOpenLimits.toSortedMap())
            }
            rule.templateId?.let { put("templateId", it) }
        }

        internal fun decodeMap(map: Map<String, Any?>): FocusRule {
            val appsRaw = map["packages"] as? List<*> ?: error("packages")
            val packages = appsRaw.map { it as String }.toSet()
            val perAppRaw = map["perAppOpenLimits"] as? Map<*, *>
            val perAppOpenLimits = perAppRaw?.entries?.associate { (k, v) ->
                (k as String) to (v as Number).toInt()
            } ?: emptyMap()
            return FocusRule(
                id = map["id"] as String,
                name = map["name"] as String,
                packages = packages,
                startMinutes = (map["start"] as Number).toInt(),
                endMinutes = (map["end"] as Number).toInt(),
                latitude = (map["latitude"] as Number).toDouble(),
                longitude = (map["longitude"] as Number).toDouble(),
                placeLabel = (map["placeLabel"] as? String).orEmpty(),
                days = (map["days"] as? Number)?.toInt() ?: RulePolicy.EVERY_DAY,
                anywhere = (map["anywhere"] as? Boolean) ?: false,
                lockMode = FocusLockMode.fromWire(map["lockMode"] as? String),
                kind = RuleKind.fromWire(map["kind"] as? String),
                dailyLimitMinutes = (map["dailyLimitMinutes"] as? Number)?.toInt() ?: 30,
                autoStart = (map["autoStart"] as? Boolean) ?: false,
                templateId = (map["templateId"] as? String)?.takeIf { it.isNotBlank() },
                dailyOpenLimit = (map["dailyOpenLimit"] as? Number)?.toInt() ?: 3,
                perAppOpenLimits = perAppOpenLimits,
            ).also { require(it.valid()) }
        }

        private fun jsonToMap(value: JSONObject): Map<String, Any?> {
            val apps = value.getJSONArray("packages")
            val pkgList = (0 until apps.length()).map { apps.getString(it) }
            return buildMap {
                put("id", value.getString("id"))
                put("name", value.getString("name"))
                put("packages", pkgList)
                put("start", value.getInt("start"))
                put("end", value.getInt("end"))
                put("latitude", value.getDouble("latitude"))
                put("longitude", value.getDouble("longitude"))
                put("placeLabel", value.optString("placeLabel"))
                if (value.has("days") && !value.isNull("days")) put("days", value.getInt("days"))
                if (value.has("anywhere") && !value.isNull("anywhere")) put("anywhere", value.getBoolean("anywhere"))
                if (value.has("lockMode") && !value.isNull("lockMode")) put("lockMode", value.getString("lockMode"))
                if (value.has("kind") && !value.isNull("kind")) put("kind", value.getString("kind"))
                if (value.has("dailyLimitMinutes") && !value.isNull("dailyLimitMinutes")) put("dailyLimitMinutes", value.getInt("dailyLimitMinutes"))
                if (value.has("autoStart") && !value.isNull("autoStart")) put("autoStart", value.getBoolean("autoStart"))
                if (value.has("dailyOpenLimit") && !value.isNull("dailyOpenLimit")) put("dailyOpenLimit", value.getInt("dailyOpenLimit"))
                if (value.has("perAppOpenLimits") && !value.isNull("perAppOpenLimits")) {
                    val limitsObj = value.getJSONObject("perAppOpenLimits")
                    val limits = mutableMapOf<String, Int>()
                    val keys = limitsObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        limits[k] = limitsObj.getInt(k)
                    }
                    put("perAppOpenLimits", limits)
                }
                val tpl = value.optString("templateId", "").takeIf { it.isNotBlank() }
                if (tpl != null) put("templateId", tpl)
            }
        }

        internal fun encode(rule: FocusRule): JSONObject = JSONObject()
            .put("id", rule.id)
            .put("name", rule.name)
            .put("packages", JSONArray(rule.packages.sorted()))
            .put("start", rule.startMinutes)
            .put("end", rule.endMinutes)
            .put("latitude", rule.latitude)
            .put("longitude", rule.longitude)
            .put("placeLabel", rule.placeLabel)
            .put("days", rule.days)
            .put("anywhere", rule.anywhere)
            .put("lockMode", rule.lockMode.wire)
            .put("kind", rule.kind.wire)
            .put("dailyLimitMinutes", rule.dailyLimitMinutes)
            .put("autoStart", rule.autoStart)
            .put("dailyOpenLimit", rule.dailyOpenLimit)
            .apply {
                if (rule.perAppOpenLimits.isNotEmpty()) {
                    val limitsJson = JSONObject()
                    rule.perAppOpenLimits.toSortedMap().forEach { (k, v) -> limitsJson.put(k, v) }
                    put("perAppOpenLimits", limitsJson)
                }
                rule.templateId?.let { put("templateId", it) }
            }

        internal fun decode(value: JSONObject): FocusRule = decodeMap(jsonToMap(value))
    }
}
