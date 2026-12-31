package com.exchip.offzone

import android.content.ComponentName
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils

enum class AccessibilityStatus {
    CONNECTED,
    INTERRUPTED_BY_OS,
    NOT_ENABLED,
}

/**
 * Inspects Android Accessibility and battery optimization state without requiring
 * restricted permissions so Offzone can distinguish "not enabled" from "enabled in
 * Settings but stopped/killed by OEM (e.g., Samsung One UI Sleeping apps)".
 */
object AccessibilityHealth {
    internal fun isServiceListed(
        rawEnabledServices: String?,
        packageName: String,
        serviceClassName: String,
    ): Boolean {
        if (rawEnabledServices.isNullOrBlank()) return false
        val fullName = "$packageName/$serviceClassName"
        val shortName = if (serviceClassName.startsWith("$packageName.")) {
            "$packageName/${serviceClassName.removePrefix(packageName)}"
        } else {
            fullName
        }
        return rawEnabledServices
            .split(':')
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .any { entry ->
                entry.equals(fullName, ignoreCase = true) ||
                    entry.equals(shortName, ignoreCase = true) ||
                    run {
                        val slash = entry.indexOf('/')
                        if (slash <= 0 || slash >= entry.length - 1) return@run false
                        val pkg = entry.substring(0, slash)
                        val clsRaw = entry.substring(slash + 1)
                        val cls = if (clsRaw.startsWith(".")) "$pkg$clsRaw" else clsRaw
                        pkg.equals(packageName, ignoreCase = true) && cls.equals(serviceClassName, ignoreCase = true)
                    }
            }
    }

    fun isEnabledInSettings(context: Context): Boolean {
        val raw = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )
        }.getOrNull()
        val expected = ComponentName(context, FocusAccessibilityService::class.java)
        if (isServiceListed(raw, expected.packageName, expected.className)) return true
        if (raw.isNullOrBlank()) return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(raw)
        while (splitter.hasNext()) {
            val parsed = ComponentName.unflattenFromString(splitter.next())
            if (parsed == expected) return true
        }
        return false
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return true
        return runCatching { pm.isIgnoringBatteryOptimizations(context.packageName) }.getOrDefault(true)
    }

    fun evaluate(connected: Boolean, enabledInSettings: Boolean): AccessibilityStatus = when {
        connected -> AccessibilityStatus.CONNECTED
        enabledInSettings -> AccessibilityStatus.INTERRUPTED_BY_OS
        else -> AccessibilityStatus.NOT_ENABLED
    }

    fun currentStatus(context: Context, connected: Boolean): AccessibilityStatus =
        evaluate(connected = connected, enabledInSettings = isEnabledInSettings(context))
}
