package com.exchip.offzone

import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Calendar
import java.util.Locale
import java.util.UUID

/** Formats a minute-of-day value using the system 12/24-hour preference on [context]. */
internal fun timeLabel(context: Context, minutes: Int): String {
    val calendar = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, minutes / 60)
        set(Calendar.MINUTE, minutes % 60)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    return DateFormat.getTimeFormat(context).format(calendar.time)
}

internal fun dayLabel(day: DayOfWeek, style: TextStyle = TextStyle.FULL, locale: Locale = Locale.getDefault()): String =
    day.getDisplayName(style, locale)

@Composable
internal fun daysLabel(days: Int): String {
    val locale = LocalConfiguration.current.locales[0]
    return when (days) {
        RulePolicy.EVERY_DAY -> stringResource(R.string.days_every)
        RulePolicy.WEEKDAYS -> stringResource(R.string.days_weekdays)
        RulePolicy.EVERY_DAY - RulePolicy.WEEKDAYS -> stringResource(R.string.days_weekends)
        else -> DayOfWeek.entries.filter { RulePolicy.dayOn(days, it) }.joinToString(", ") { dayLabel(it, TextStyle.SHORT, locale) }
    }
}

@Composable
internal fun scheduleLabel(rule: FocusRule): String {
    val context = LocalContext.current
    return "${timeLabel(context, rule.startMinutes)} – ${timeLabel(context, rule.endMinutes)} · ${daysLabel(rule.days)}"
}

@Composable
private fun EditorCard(title: String, detail: String, onClick: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        color = WarmIvory,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, PineHairline),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Ink)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = InkMuted)
        }
    }
}

@Composable
internal fun lockModeTitle(mode: FocusLockMode): String = when (mode) {
    FocusLockMode.DEEP_LOCK -> stringResource(R.string.lock_mode_deep_title)
    FocusLockMode.COOLDOWN -> stringResource(R.string.lock_mode_cooldown_title)
    FocusLockMode.FLEXIBLE -> stringResource(R.string.lock_mode_flexible_title)
}

@Composable
internal fun LockModeSelector(
    selected: FocusLockMode,
    onSelect: (FocusLockMode) -> Unit,
    isQuickFocus: Boolean = false,
    hasFullAccess: Boolean = true,
    onRequirePro: (() -> Unit)? = null,
) {
    val haptic = LocalHapticFeedback.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            stringResource(R.string.lock_mode_section_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = Ink,
        )
        FocusLockMode.entries.forEach { mode ->
            val isSelected = selected == mode
            val lockedByPro = !ProAccessGate.canUseLockMode(mode, hasFullAccess)
            val descRes = when (mode) {
                FocusLockMode.DEEP_LOCK -> if (isQuickFocus) R.string.lock_mode_deep_desc_quick else R.string.lock_mode_deep_desc_android
                FocusLockMode.COOLDOWN -> R.string.lock_mode_cooldown_desc
                FocusLockMode.FLEXIBLE -> R.string.lock_mode_flexible_desc
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .clickable {
                        if (lockedByPro) {
                            haptic.segmentTick()
                            onRequirePro?.invoke()
                        } else if (selected != mode) {
                            haptic.segmentTick()
                            onSelect(mode)
                        }
                    },
                color = if (isSelected) Mint else WarmIvory,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, if (isSelected) Pine else PineHairline),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RadioButton(
                        selected = isSelected,
                        onClick = null,
                        colors = RadioButtonDefaults.colors(selectedColor = Pine, unselectedColor = InkMuted),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                lockModeTitle(mode),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Ink,
                            )
                            if (lockedByPro) {
                                Surface(color = SoftButter, shape = CircleShape) {
                                    Text(
                                        stringResource(R.string.lock_mode_pro_tag),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Pine,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }
                        Text(
                            stringResource(descRes),
                            style = MaterialTheme.typography.bodyMedium,
                            color = InkMuted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun LockModeCompactPill(
    selected: FocusLockMode,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable {
                haptic.segmentTick()
                onClick()
            },
        color = WarmIvory,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, PineLine),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(OffzoneIcons.Lock, contentDescription = null, tint = Pine, modifier = Modifier.size(18.dp))
            Text(
                lockModeTitle(selected),
                style = MaterialTheme.typography.labelLarge,
                color = Ink,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Text("▾", style = MaterialTheme.typography.bodySmall, color = InkMuted)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LockModeBottomSheet(
    selected: FocusLockMode,
    isQuickFocus: Boolean,
    hasFullAccess: Boolean,
    onDismiss: () -> Unit,
    onSelect: (FocusLockMode) -> Unit,
    onRequirePro: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Butter,
        contentColor = Ink,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 28.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                stringResource(R.string.lock_mode_sheet_title),
                style = MaterialTheme.typography.headlineSmall,
                color = Ink,
            )
            LockModeSelector(
                selected = selected,
                onSelect = {
                    onSelect(it)
                    onDismiss()
                },
                isQuickFocus = isQuickFocus,
                hasFullAccess = hasFullAccess,
                onRequirePro = {
                    onDismiss()
                    onRequirePro()
                },
            )
        }
    }
}

@Composable
internal fun UsageAccessDisclosureDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.android_usage_disclosure_title)) },
        text = {
            Text(
                stringResource(R.string.android_usage_disclosure_body),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.agree))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.not_now))
            }
        },
    )
}

internal fun openUsageAccessSettings(context: Context): Boolean {
    val scoped = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
        data = "package:${context.packageName}".toUri()
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val fallback = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return listOf(scoped, fallback).any {
        runCatching { context.startActivity(it) }.isSuccess
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RuleEditorScreen(
    rule: FocusRule?,
    defaultStart: Int,
    onBack: () -> Unit,
    onSaved: (FocusRule) -> Unit,
    defaultEnd: Int = (defaultStart + 60) % 1440,
    template: SmartRuleTemplate? = null,
    hasFullAccess: Boolean = true,
    onRequirePro: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val locale = LocalConfiguration.current.locales[0]
    val lifecycleOwner = LocalLifecycleOwner.current
    val suggestedName = when (OnboardingProfile.goal(context)) {
        "rest" -> R.string.editor_name_rest
        "presence" -> R.string.editor_name_presence
        "personal" -> R.string.editor_name_personal
        else -> R.string.editor_name_work
    }
    val initialKey = "${rule?.id.orEmpty()}|${template?.id.orEmpty()}"
    var name by rememberSaveable(initialKey) {
        mutableStateOf(
            rule?.name ?: template?.let { context.getString(it.titleRes) } ?: context.getString(suggestedName),
        )
    }
    var kindWire by rememberSaveable(initialKey) {
        mutableStateOf((rule?.kind ?: template?.kind ?: RuleKind.SCHEDULE).wire)
    }
    val kind = RuleKind.fromWire(kindWire)
    var dailyLimitMinutes by rememberSaveable(initialKey) {
        mutableIntStateOf(rule?.dailyLimitMinutes ?: template?.dailyLimitMinutes ?: 30)
    }
    var dailyOpenLimit by rememberSaveable(initialKey) {
        mutableIntStateOf(rule?.dailyOpenLimit?.coerceIn(1, 50) ?: 3)
    }
    var perAppOpenLimits by rememberSaveable(
        initialKey,
        stateSaver = listSaver<Map<String, Int>, String>(
            save = { map -> map.entries.map { (k, v) -> "$k=$v" } },
            restore = { list ->
                list.mapNotNull { entry ->
                    val sep = entry.lastIndexOf('=')
                    if (sep <= 0) null
                    else entry.substring(0, sep) to (entry.substring(sep + 1).toIntOrNull() ?: 3).coerceIn(1, 50)
                }.toMap()
            },
        ),
    ) {
        mutableStateOf(rule?.perAppOpenLimits ?: emptyMap())
    }
    var autoStart by rememberSaveable(initialKey) {
        mutableStateOf(rule?.autoStart ?: template?.autoStart ?: false)
    }
    var start by rememberSaveable(initialKey) {
        mutableIntStateOf(rule?.startMinutes ?: template?.startMinutes ?: defaultStart)
    }
    var end by rememberSaveable(initialKey) {
        mutableIntStateOf(rule?.endMinutes ?: template?.endMinutes ?: defaultEnd)
    }
    var days by rememberSaveable(initialKey) {
        mutableIntStateOf(rule?.days ?: template?.days ?: RulePolicy.EVERY_DAY)
    }
    var packages by rememberSaveable(
        initialKey,
        stateSaver = listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() }),
    ) {
        mutableStateOf(rule?.packages ?: emptySet())
    }
    var latitude by rememberSaveable(initialKey) { mutableStateOf(if (rule?.anywhere == false) rule.latitude else null) }
    var longitude by rememberSaveable(initialKey) { mutableStateOf(if (rule?.anywhere == false) rule.longitude else null) }
    var label by rememberSaveable(initialKey) { mutableStateOf(if (rule?.anywhere == false) rule.placeLabel else "") }
    var anywhere by rememberSaveable(initialKey) {
        mutableStateOf(
            rule?.anywhere ?: if (!hasFullAccess) true else (template?.anywhereDefault ?: true),
        )
    }
    var lockModeWire by rememberSaveable(initialKey) {
        mutableStateOf(
            (rule?.lockMode ?: if (!hasFullAccess) FocusLockMode.FLEXIBLE else (template?.lockMode ?: FocusLockMode.FLEXIBLE)).wire,
        )
    }
    val lockMode = FocusLockMode.fromWire(lockModeWire)
    var lockSheetOpen by rememberSaveable(initialKey) { mutableStateOf(false) }
    var step by rememberSaveable(initialKey) { mutableIntStateOf(0) }
    var picker by remember { mutableStateOf(false) }
    var place by rememberSaveable(initialKey) { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var usageDisclosure by rememberSaveable { mutableStateOf(false) }
    var usageAccessGranted by remember { mutableStateOf(UsageLimitTracker.hasUsageAccess(context)) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                usageAccessGranted = UsageLimitTracker.hasUsageAccess(context)
                FocusController.refreshUsageAccess()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val appInfoMap by produceState(emptyMap<String, SelectableApp>(), kind, packages) {
        value = if (kind == RuleKind.OPEN_LIMIT && packages.isNotEmpty()) {
            withContext(Dispatchers.IO) { loadAppDisplayInfo(context, packages) }
        } else {
            emptyMap()
        }
    }
    val openLimitIconPx = with(LocalDensity.current) { 36.dp.roundToPx() }
    val hasPlace = !anywhere && latitude != null && longitude != null
    val placeName = if (!hasPlace) {
        stringResource(R.string.editor_place_empty)
    } else {
        label.ifBlank { String.format(locale, "%.5f, %.5f", latitude, longitude) }
    }
    val overnight = end < start
    val windowTooShort = kind == RuleKind.SCHEDULE && RulePolicy.intervalMinutes(start, end) < 15
    val durationValid = when (kind) {
        RuleKind.SCHEDULE -> !windowTooShort && days != 0
        RuleKind.DAILY_LIMIT -> dailyLimitMinutes in 5..720 && days != 0
        RuleKind.OPEN_LIMIT -> dailyOpenLimit in 1..50 && days != 0
    }
    val placeValid = kind != RuleKind.SCHEDULE || anywhere || hasPlace
    val saveValid = name.isNotBlank() && packages.isNotEmpty() && durationValid && placeValid
    val compactDays = LocalConfiguration.current.fontScale < 1.3f
    val nextEnabled = if (step == 0) packages.isNotEmpty() else saveValid
    val nextLabel = if (step == 0) R.string.onboarding_continue else R.string.m_save_rule

    BackHandler(place) { place = false }
    BackHandler(step > 0 && !place && !picker) { step = 0 }
    if (place) {
        PlacePickerScreen(latitude, longitude, label, onBack = { place = false }) { lat, lon, title ->
            latitude = lat
            longitude = lon
            label = title
            anywhere = false
            place = false
        }
        return
    }

    Scaffold(
        containerColor = Butter,
        bottomBar = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).navigationBarsPadding()) {
                PrimaryButton(
                    onClick = {
                        if (step == 0) {
                            step = 1
                        } else {
                            if (!saveValid) return@PrimaryButton
                            val finalAnywhere = kind != RuleKind.SCHEDULE || anywhere || !hasPlace
                            val finalPerAppLimits = if (kind == RuleKind.OPEN_LIMIT) {
                                perAppOpenLimits.filterKeys { it in packages }.mapValues { it.value.coerceIn(1, 50) }
                            } else {
                                emptyMap()
                            }
                            val draft = FocusRule(
                                id = rule?.id ?: UUID.randomUUID().toString(),
                                name = name.trim(),
                                packages = packages,
                                startMinutes = if (kind == RuleKind.SCHEDULE) start else 0,
                                endMinutes = if (kind == RuleKind.SCHEDULE) end else 1439,
                                latitude = if (!finalAnywhere) latitude!! else 0.0,
                                longitude = if (!finalAnywhere) longitude!! else 0.0,
                                placeLabel = if (!finalAnywhere) label else "",
                                days = days,
                                anywhere = finalAnywhere,
                                lockMode = lockMode,
                                kind = kind,
                                dailyLimitMinutes = dailyLimitMinutes.coerceIn(5, 720),
                                autoStart = kind == RuleKind.SCHEDULE && finalAnywhere && autoStart,
                                templateId = rule?.templateId ?: template?.id,
                                dailyOpenLimit = dailyOpenLimit.coerceIn(1, 50),
                                perAppOpenLimits = finalPerAppLimits,
                            )
                            if (FocusController.ruleStore.save(draft)) {
                                haptic.confirm()
                                onSaved(draft)
                            } else {
                                failed = true
                            }
                        }
                    },
                    enabled = nextEnabled,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(nextLabel), modifier = Modifier.weight(1f))
                        Text("→", modifier = Modifier.clearAndSetSemantics { })
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            Modifier.fillMaxSize().padding(innerPadding).imePadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = { if (step == 0) onBack() else step = 0 },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(if (step == 0) R.string.editor_cancel else R.string.m_back))
                }
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleMedium, color = Ink)
                Spacer(Modifier.weight(1f))
                Text(
                    stringResource(R.string.pro_step_of, step + 1, 2),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = InkMuted,
                )
            }
            StepProgress((step + 1) / 2f)
            Text(
                stringResource(if (step == 0) R.string.editor_apps_title else R.string.editor_schedule_title),
                style = MaterialTheme.typography.headlineMedium,
                color = Ink,
            )
            if (step == 0) {
                EditorCard(
                    if (packages.isEmpty()) stringResource(R.string.editor_apps_choose) else stringResource(R.string.editor_apps_choose_again),
                    if (packages.isEmpty()) stringResource(R.string.editor_apps_empty) else stringResource(R.string.apps_selected, packages.size),
                ) { picker = true }
            } else {
                Surface(
                    color = WarmIvory,
                    shape = RoundedCornerShape(24.dp),
                    border = BorderStroke(1.dp, PineHairline),
                ) {
                    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it.take(120) },
                            label = { Text(stringResource(R.string.m_rule_name)) },
                            placeholder = { Text(stringResource(R.string.editor_name_placeholder)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                        Text(
                            stringResource(R.string.editor_rule_kind_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Ink,
                        )
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            RuleKind.entries.forEachIndexed { index, option ->
                                SegmentedButton(
                                    selected = kind == option,
                                    onClick = {
                                        if (kind != option) {
                                            haptic.segmentTick()
                                            kindWire = option.wire
                                        }
                                    },
                                    shape = SegmentedButtonDefaults.itemShape(index = index, count = RuleKind.entries.size),
                                    icon = {},
                                    colors = SegmentedButtonDefaults.colors(
                                        activeContainerColor = Mint,
                                        activeContentColor = Ink,
                                        inactiveContainerColor = Butter.copy(alpha = 0.45f),
                                        inactiveContentColor = InkMuted,
                                        activeBorderColor = Pine,
                                        inactiveBorderColor = PineLine,
                                    ),
                                ) {
                                    Text(
                                        stringResource(
                                            when (option) {
                                                RuleKind.SCHEDULE -> R.string.rule_kind_schedule
                                                RuleKind.DAILY_LIMIT -> R.string.rule_kind_daily_limit
                                                RuleKind.OPEN_LIMIT -> R.string.rule_kind_open_limit
                                            },
                                        ),
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
                Surface(
                    color = WarmIvory,
                    shape = RoundedCornerShape(24.dp),
                    border = BorderStroke(1.dp, PineHairline),
                ) {
                    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text(
                            stringResource(R.string.editor_days),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Ink,
                        )
                        if (compactDays) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                DayOfWeek.entries.forEach { day ->
                                    val bit = 1 shl (day.value - 1)
                                    val selected = days and bit != 0
                                    val full = dayLabel(day, TextStyle.FULL, locale)
                                    val narrow = dayLabel(day, TextStyle.NARROW, locale)
                                    val shape = RoundedCornerShape(12.dp)
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .clip(shape)
                                            .background(if (selected) Mint else WarmIvory, shape)
                                            .border(if (selected) 1.5.dp else 1.dp, if (selected) Pine else PineLine, shape)
                                            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { days = days xor bit })
                                            .semantics { contentDescription = full },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            narrow,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                            ),
                                            color = Ink,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        } else {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                DayOfWeek.entries.forEach { day ->
                                    val bit = 1 shl (day.value - 1)
                                    val full = dayLabel(day, TextStyle.FULL, locale)
                                    val short = dayLabel(day, TextStyle.SHORT, locale)
                                    OffzoneChip(
                                        selected = days and bit != 0,
                                        onClick = { days = days xor bit },
                                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = full },
                                    ) { Text(short) }
                                }
                            }
                        }
                        if (days == 0) Text(stringResource(R.string.editor_days_warning), color = MaterialTheme.colorScheme.error)
                        HorizontalDivider(color = PineHairline)
                        if (kind == RuleKind.SCHEDULE) {
                            Text(
                                stringResource(R.string.m_schedule),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Ink,
                            )
                            SecondaryButton(
                                onClick = {
                                    TimePickerDialog(
                                        context,
                                        { _, hour, minute -> start = hour * 60 + minute },
                                        start / 60,
                                        start % 60,
                                        DateFormat.is24HourFormat(context),
                                    ).show()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(stringResource(R.string.m_start_time, timeLabel(context, start))) }
                            SecondaryButton(
                                onClick = {
                                    TimePickerDialog(
                                        context,
                                        { _, hour, minute -> end = hour * 60 + minute },
                                        end / 60,
                                        end % 60,
                                        DateFormat.is24HourFormat(context),
                                    ).show()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(stringResource(R.string.m_end_time, timeLabel(context, end)))
                                    if (overnight) {
                                        Surface(color = Mint, shape = CircleShape) {
                                            Text(
                                                stringResource(R.string.editor_next_day_badge),
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = Pine,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            if (windowTooShort) {
                                Text(stringResource(R.string.editor_schedule_warning), color = MaterialTheme.colorScheme.error)
                            }
                            if (anywhere) {
                                HorizontalDivider(color = PineHairline)
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Text(
                                        stringResource(R.string.rule_auto_start_toggle),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = Ink,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Switch(
                                        checked = autoStart,
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = Butter,
                                            checkedTrackColor = Pine,
                                            uncheckedThumbColor = InkMuted,
                                            uncheckedTrackColor = WarmIvory,
                                            uncheckedBorderColor = PineLine,
                                        ),
                                        onCheckedChange = {
                                            haptic.toggle(it)
                                            autoStart = it
                                        },
                                    )
                                }
                            }
                        } else if (kind == RuleKind.DAILY_LIMIT) {
                            Text(
                                stringResource(R.string.editor_daily_limit_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Ink,
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(15, 30, 60, 120).forEach { presetMin ->
                                    OffzoneChip(
                                        selected = dailyLimitMinutes == presetMin,
                                        onClick = {
                                            haptic.segmentTick()
                                            dailyLimitMinutes = presetMin
                                        },
                                    ) { Text(stringResource(R.string.minutes, presetMin)) }
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                OutlinedIconButton(
                                    onClick = {
                                        haptic.segmentTick()
                                        dailyLimitMinutes = (dailyLimitMinutes - 5).coerceAtLeast(5)
                                    },
                                    enabled = dailyLimitMinutes > 5,
                                    modifier = Modifier.size(48.dp),
                                    border = BorderStroke(1.dp, PineLine),
                                ) {
                                    Icon(
                                        OffzoneIcons.Minus,
                                        contentDescription = stringResource(R.string.editor_limit_decrease),
                                        tint = Ink,
                                    )
                                }
                                Text(
                                    stringResource(R.string.minutes, dailyLimitMinutes),
                                    style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                                    color = Pine,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedIconButton(
                                    onClick = {
                                        haptic.segmentTick()
                                        dailyLimitMinutes = (dailyLimitMinutes + 5).coerceAtMost(720)
                                    },
                                    enabled = dailyLimitMinutes < 720,
                                    modifier = Modifier.size(48.dp),
                                    border = BorderStroke(1.dp, PineLine),
                                ) {
                                    Icon(
                                        Icons.Filled.Add,
                                        contentDescription = stringResource(R.string.editor_limit_increase),
                                        tint = Ink,
                                    )
                                }
                            }
                            HorizontalDivider(color = PineHairline)
                            if (usageAccessGranted) {
                                Surface(color = Mint, shape = RoundedCornerShape(14.dp)) {
                                    Text(
                                        stringResource(R.string.android_usage_granted),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Pine,
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                    )
                                }
                            } else {
                                Text(
                                    stringResource(R.string.android_usage_fallback_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = InkMuted,
                                )
                                SecondaryButton(
                                    onClick = { usageDisclosure = true },
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(stringResource(R.string.android_usage_allow_cta)) }
                            }
                        } else {
                            Text(
                                stringResource(R.string.editor_open_limit_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Ink,
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(1, 3, 5, 10).forEach { presetCount ->
                                    OffzoneChip(
                                        selected = dailyOpenLimit == presetCount,
                                        onClick = {
                                            haptic.segmentTick()
                                            dailyOpenLimit = presetCount
                                        },
                                    ) { Text(presetCount.toString()) }
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                OutlinedIconButton(
                                    onClick = {
                                        haptic.segmentTick()
                                        dailyOpenLimit = (dailyOpenLimit - 1).coerceAtLeast(1)
                                    },
                                    enabled = dailyOpenLimit > 1,
                                    modifier = Modifier.size(48.dp),
                                    border = BorderStroke(1.dp, PineLine),
                                ) {
                                    Icon(
                                        OffzoneIcons.Minus,
                                        contentDescription = stringResource(R.string.editor_open_limit_decrease),
                                        tint = Ink,
                                    )
                                }
                                Text(
                                    stringResource(R.string.rule_open_limit_summary, dailyOpenLimit),
                                    style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                                    color = Pine,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedIconButton(
                                    onClick = {
                                        haptic.segmentTick()
                                        dailyOpenLimit = (dailyOpenLimit + 1).coerceAtMost(50)
                                    },
                                    enabled = dailyOpenLimit < 50,
                                    modifier = Modifier.size(48.dp),
                                    border = BorderStroke(1.dp, PineLine),
                                ) {
                                    Icon(
                                        Icons.Filled.Add,
                                        contentDescription = stringResource(R.string.editor_open_limit_increase),
                                        tint = Ink,
                                    )
                                }
                            }
                            HorizontalDivider(color = PineHairline)
                            Text(
                                stringResource(R.string.editor_open_limit_per_app_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Ink,
                            )
                            val sortedPkgs = remember(packages) { packages.sorted() }
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                sortedPkgs.forEach { pkg ->
                                    val info = appInfoMap[pkg]
                                    val appLabel = info?.label ?: pkg
                                    val appIcon = remember(pkg, info?.icon) { info?.icon?.toComposeBitmap(openLimitIconPx) }
                                    val hasOverride = pkg in perAppOpenLimits
                                    val appLimit = (perAppOpenLimits[pkg] ?: dailyOpenLimit).coerceIn(1, 50)
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 52.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        if (appIcon != null) {
                                            Image(
                                                bitmap = appIcon,
                                                contentDescription = null,
                                                modifier = Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)),
                                            )
                                        } else {
                                            Box(
                                                Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)).background(Mint),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    appLabel.take(1).uppercase(locale),
                                                    style = MaterialTheme.typography.titleSmall,
                                                    color = Pine,
                                                )
                                            }
                                        }
                                        Text(
                                            appLabel,
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = Ink,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        OutlinedIconButton(
                                            onClick = {
                                                haptic.segmentTick()
                                                perAppOpenLimits = perAppOpenLimits + (pkg to (appLimit - 1).coerceAtLeast(1))
                                            },
                                            enabled = appLimit > 1,
                                            modifier = Modifier.size(48.dp).semantics {
                                                contentDescription = "$appLabel -1"
                                            },
                                            border = BorderStroke(1.dp, PineLine),
                                        ) {
                                            Icon(OffzoneIcons.Minus, contentDescription = null, tint = Ink, modifier = Modifier.size(18.dp))
                                        }
                                        Text(
                                            appLimit.toString(),
                                            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                                            color = if (hasOverride) Pine else Ink,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.widthIn(min = 28.dp),
                                        )
                                        OutlinedIconButton(
                                            onClick = {
                                                haptic.segmentTick()
                                                perAppOpenLimits = perAppOpenLimits + (pkg to (appLimit + 1).coerceAtMost(50))
                                            },
                                            enabled = appLimit < 50,
                                            modifier = Modifier.size(48.dp).semantics {
                                                contentDescription = "$appLabel +1"
                                            },
                                            border = BorderStroke(1.dp, PineLine),
                                        ) {
                                            Icon(Icons.Filled.Add, contentDescription = null, tint = Ink, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(color = PineHairline)
                            if (usageAccessGranted) {
                                Surface(color = Mint, shape = RoundedCornerShape(14.dp)) {
                                    Text(
                                        stringResource(R.string.android_usage_granted),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Pine,
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                    )
                                }
                            } else {
                                Text(
                                    stringResource(R.string.android_usage_open_limit_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = InkMuted,
                                )
                                SecondaryButton(
                                    onClick = { usageDisclosure = true },
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(stringResource(R.string.android_usage_allow_cta)) }
                            }
                        }
                    }
                }
                if (kind == RuleKind.SCHEDULE) {
                    Surface(
                        color = if (!anywhere) Mint else WarmIvory,
                        shape = RoundedCornerShape(24.dp),
                        border = BorderStroke(1.dp, if (!anywhere) PineLine else PineHairline),
                    ) {
                        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                val placeSwitchLabel = stringResource(R.string.editor_place_optional)
                                Text(
                                    placeSwitchLabel,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Ink,
                                    modifier = Modifier.weight(1f),
                                )
                                Switch(
                                    checked = !anywhere,
                                    modifier = Modifier.semantics { contentDescription = placeSwitchLabel },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = Butter,
                                        checkedTrackColor = Pine,
                                        uncheckedThumbColor = InkMuted,
                                        uncheckedTrackColor = WarmIvory,
                                        uncheckedBorderColor = PineLine,
                                    ),
                                    onCheckedChange = { usePlace ->
                                        if (usePlace && !ProAccessGate.canUsePlaceCondition(hasFullAccess)) {
                                            haptic.segmentTick()
                                            onRequirePro?.invoke()
                                        } else {
                                            haptic.toggle(usePlace)
                                            anywhere = !usePlace
                                        }
                                    },
                                )
                            }
                            if (!anywhere) {
                                Text(placeName, style = MaterialTheme.typography.bodyLarge, color = Ink)
                                if (!hasPlace) {
                                    Text(
                                        stringResource(R.string.editor_place_required_hint),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Warning,
                                    )
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SecondaryButton(onClick = { place = true }) { Text(stringResource(R.string.m_choose_place)) }
                                    if (hasPlace) {
                                        TextButton(
                                            onClick = { anywhere = true; latitude = null; longitude = null; label = "" },
                                            modifier = Modifier.heightIn(min = 56.dp),
                                        ) { Text(stringResource(R.string.editor_clear_place)) }
                                    }
                                }
                            } else {
                                Text(
                                    stringResource(if (hasFullAccess) R.string.editor_time_only_place else R.string.place_pro_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = InkMuted,
                                )
                            }
                        }
                    }
                }
                Surface(
                    color = WarmIvory,
                    shape = RoundedCornerShape(24.dp),
                    border = BorderStroke(1.dp, PineHairline),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            stringResource(R.string.lock_mode_section_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = Ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        LockModeCompactPill(
                            selected = lockMode,
                            onClick = { lockSheetOpen = true },
                        )
                    }
                }
                if (failed) Text(stringResource(R.string.save_error), color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (lockSheetOpen) {
        LockModeBottomSheet(
            selected = lockMode,
            isQuickFocus = false,
            hasFullAccess = hasFullAccess,
            onDismiss = { lockSheetOpen = false },
            onSelect = { lockModeWire = it.wire },
            onRequirePro = { onRequirePro?.invoke() },
        )
    }
    if (picker) {
        AppPicker(packages, onClose = { picker = false }) {
            packages = it
            picker = false
        }
    }
    if (usageDisclosure) {
        UsageAccessDisclosureDialog(
            onDismiss = { usageDisclosure = false },
            onConfirm = {
                usageDisclosure = false
                openUsageAccessSettings(context)
            },
        )
    }
}
