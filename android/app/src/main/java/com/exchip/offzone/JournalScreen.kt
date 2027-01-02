package com.exchip.offzone

import android.app.DatePickerDialog
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit

@Stable
internal class JournalUiState(
    val context: Context,
    val scope: CoroutineScope,
    val snackbar: SnackbarHostState,
    val accessCheckState: State<() -> Boolean>,
    val onReflectionSavedState: State<() -> Unit>,
) {
    var store by mutableStateOf<JournalStore?>(null)
    var revision by mutableIntStateOf(0)
    var planRevision by mutableIntStateOf(0)
    var reflectionRevision by mutableIntStateOf(0)
    var week by mutableStateOf(JournalStore.week(LocalDate.now()))
    var date by mutableStateOf(LocalDate.now())
    var intention by mutableStateOf("")
    var goal by mutableStateOf(OnboardingProfile.goal(context))
    var days by mutableStateOf(setOf(2, 3, 4, 5, 6))
    var note by mutableStateOf("")
    var outcome by mutableStateOf(JournalStore.outcomes.first())
    var message by mutableStateOf<Int?>(null)
    var busy by mutableStateOf(false)
    var confirmDelete by mutableStateOf(false)
    var exported by mutableStateOf<Uri?>(null)
    var planDirty by mutableStateOf(false)
    var reflectionDirty by mutableStateOf(false)
    var pendingNavigation by mutableStateOf<(() -> Unit)?>(null)
    var pendingDelete by mutableStateOf<(() -> Unit)?>(null)

    fun navigate(next: () -> Unit) {
        if (busy) return
        if (planDirty || reflectionDirty) pendingNavigation = next else next()
    }

    fun selectWeek(targetWeek: LocalDate) {
        val today = LocalDate.now()
        val currentWeek = JournalStore.week(today)
        val offset = ChronoUnit.DAYS.between(week, date).coerceIn(0L, 6L)
        val candidate = targetWeek.plusDays(offset)
        week = targetWeek
        if (targetWeek <= currentWeek) {
            date = if (targetWeek == currentWeek) candidate.coerceAtMost(today) else candidate
        }
    }

    fun runAction(
        reloadPlan: Boolean = false,
        reloadReflection: Boolean = false,
        onSuccess: (() -> Unit)? = null,
        block: () -> Unit,
    ) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
                revision++
                if (reloadPlan) {
                    planDirty = false
                    planRevision++
                }
                if (reloadReflection) {
                    reflectionDirty = false
                    reflectionRevision++
                }
                exported = null
                message = R.string.journal_saved
                onSuccess?.invoke()
            } catch (_: Exception) {
                message = R.string.journal_error
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun rememberJournalUiState(
    accessCheck: () -> Boolean,
    onReflectionSaved: () -> Unit,
): JournalUiState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val accessState = rememberUpdatedState(accessCheck)
    val savedState = rememberUpdatedState(onReflectionSaved)

    val dateSaver = Saver<LocalDate, String>(save = { it.toString() }, restore = { LocalDate.parse(it) })
    var week by rememberSaveable(stateSaver = dateSaver) { mutableStateOf(JournalStore.week(LocalDate.now())) }
    var date by rememberSaveable(stateSaver = dateSaver) { mutableStateOf(LocalDate.now()) }
    var intention by rememberSaveable { mutableStateOf("") }
    var goal by rememberSaveable { mutableStateOf(OnboardingProfile.goal(context)) }
    var days by rememberSaveable(stateSaver = Saver<Set<Int>, ArrayList<Int>>(save = { ArrayList(it) }, restore = { it.toSet() })) {
        mutableStateOf(setOf(2, 3, 4, 5, 6))
    }
    var note by rememberSaveable { mutableStateOf("") }
    var outcome by rememberSaveable { mutableStateOf(JournalStore.outcomes.first()) }
    var planDirty by rememberSaveable { mutableStateOf(false) }
    var reflectionDirty by rememberSaveable { mutableStateOf(false) }

    val ui = remember(context, scope, snackbar) {
        JournalUiState(context, scope, snackbar, accessState, savedState).apply {
            this.week = week
            this.date = date
            this.intention = intention
            this.goal = goal
            this.days = days
            this.note = note
            this.outcome = outcome
            this.planDirty = planDirty
            this.reflectionDirty = reflectionDirty
        }
    }
    // Keep saveable drafts synchronized so recreation restores drafts before async IO load finishes.
    SideEffect {
        if (ui.week != week) week = ui.week
        if (ui.date != date) date = ui.date
        if (ui.intention != intention) intention = ui.intention
        if (ui.goal != goal) goal = ui.goal
        if (ui.days != days) days = ui.days
        if (ui.note != note) note = ui.note
        if (ui.outcome != outcome) outcome = ui.outcome
        if (ui.planDirty != planDirty) planDirty = ui.planDirty
        if (ui.reflectionDirty != reflectionDirty) reflectionDirty = ui.reflectionDirty
    }
    LaunchedEffect(Unit) {
        ui.store = withContext(Dispatchers.IO) { JournalStore(context) { accessState.value() } }
    }
    LaunchedEffect(ui.message) {
        ui.message?.let {
            snackbar.showSnackbar(context.getString(it))
            ui.message = null
        }
    }
    LaunchedEffect(ui.week, ui.store, ui.planRevision) {
        if (ui.store == null || ui.planDirty) return@LaunchedEffect
        val plan = ui.store?.data?.plans?.get(ui.week.toString())
        ui.intention = plan?.intention ?: ""
        ui.goal = plan?.context ?: OnboardingProfile.goal(context)
        ui.days = plan?.weekdays ?: setOf(2, 3, 4, 5, 6)
        intention = ui.intention
        goal = ui.goal
        days = ui.days
    }
    LaunchedEffect(ui.date, ui.store, ui.reflectionRevision) {
        if (ui.store == null || ui.reflectionDirty) return@LaunchedEffect
        val entry = ui.store?.data?.reflections?.get(ui.date.toString())
        ui.note = entry?.note ?: ""
        ui.outcome = entry?.outcome ?: JournalStore.outcomes.first()
        note = ui.note
        outcome = ui.outcome
    }
    return ui
}

@Composable
internal fun rememberJournalExportLauncher(ui: JournalUiState): ManagedActivityResultLauncher<String, Uri?> =
    rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            ui.busy = true
            ui.scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val bytes = checkNotNull(ui.store).export()
                        checkNotNull(ui.context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                    }
                    ui.exported = uri
                    ui.message = R.string.journal_exported
                } catch (_: Exception) {
                    ui.message = R.string.journal_error
                } finally {
                    ui.busy = false
                }
            }
        }
    }

@Composable
internal fun rememberJournalImportLauncher(ui: JournalUiState): ManagedActivityResultLauncher<Array<String>, Uri?> =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            ui.runAction(reloadPlan = true, reloadReflection = true) {
                val bytes = checkNotNull(ui.context.contentResolver.openInputStream(uri)).use { stream ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val n = stream.read(buffer)
                        if (n < 0) break
                        require(output.size() + n <= JournalStore.MAX_BYTES)
                        output.write(buffer, 0, n)
                    }
                    output.toByteArray()
                }
                checkNotNull(ui.store).import(bytes)
            }
        }
    }

@Composable
fun JournalScreen(
    hasPro: Boolean,
    onBack: () -> Unit,
    accessCheck: () -> Boolean = { hasPro },
    onReflectionSaved: () -> Unit = {},
    onUpgrade: (() -> Unit)? = null,
) {
    val ui = rememberJournalUiState(accessCheck, onReflectionSaved)
    val exportLauncher = rememberJournalExportLauncher(ui)
    val importLauncher = rememberJournalImportLauncher(ui)
    val config = LocalConfiguration.current
    val locale = config.locales[0]
    val largeFont = config.fontScale >= 1.5f
    val dateFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }

    BackHandler { ui.navigate(onBack) }

    Surface(Modifier.fillMaxSize(), color = Butter, contentColor = Ink) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 24.dp, top = 8.dp, end = 24.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                item {
                    TextButton(onClick = { ui.navigate(onBack) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.journal_back))
                    }
                    Text(stringResource(R.string.journal_title), style = MaterialTheme.typography.headlineSmall)
                }
                item {
                    Surface(color = WarmIvory, shape = RoundedCornerShape(24.dp), border = BorderStroke(1.dp, PineHairline)) {
                        Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.journal_intro), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                            NookCatView(NookExpression.REFLECTION, Modifier.size(96.dp))
                        }
                    }
                }
                journalItems(
                    ui = ui,
                    hasPro = hasPro,
                    largeFont = largeFont,
                    dateFormat = dateFormat,
                    onExport = { exportLauncher.launch("offzone-journal-${LocalDate.now()}.json") },
                    onImport = { ui.navigate { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) } },
                    onUpgrade = onUpgrade,
                )
            }
            SnackbarHost(ui.snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
        }
    }
    JournalDialogs(ui)
}

@Composable
fun JournalContent(
    hasPro: Boolean,
    accessCheck: () -> Boolean = { hasPro },
    onReflectionSaved: () -> Unit = {},
) {
    val ui = rememberJournalUiState(accessCheck, onReflectionSaved)
    val exportLauncher = rememberJournalExportLauncher(ui)
    val importLauncher = rememberJournalImportLauncher(ui)
    val config = LocalConfiguration.current
    val locale = config.locales[0]
    val largeFont = config.fontScale >= 1.5f
    val dateFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item {
                Text(stringResource(R.string.journal_title), style = MaterialTheme.typography.headlineSmall)
            }
            journalItems(
                ui = ui,
                hasPro = hasPro,
                largeFont = largeFont,
                dateFormat = dateFormat,
                onExport = { exportLauncher.launch("offzone-journal-${LocalDate.now()}.json") },
                onImport = { ui.navigate { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) } },
            )
        }
        SnackbarHost(ui.snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
    }
    JournalDialogs(ui)
}

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.journalItems(
    ui: JournalUiState,
    hasPro: Boolean,
    largeFont: Boolean,
    dateFormat: DateTimeFormatter,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onUpgrade: (() -> Unit)? = null,
) {
    if (!hasPro && onUpgrade != null) {
        item {
            Surface(color = SoftButter, shape = RoundedCornerShape(20.dp), border = BorderStroke(1.dp, PineHairline)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.free_basics_journal_upgrade), style = MaterialTheme.typography.bodyMedium, color = Ink)
                    SecondaryButton(onClick = onUpgrade, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.pro_see_plans))
                    }
                }
            }
        }
    }
    val store = ui.store
    if (store == null) {
        item { CircularProgressIndicator() }
    } else if (store.loadFailed) {
        item {
            Surface(color = SoftButter, shape = RoundedCornerShape(16.dp)) {
                Text(
                    stringResource(R.string.journal_corrupt),
                    modifier = Modifier.fillMaxWidth().padding(18.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    } else {
        item {
            val locale = LocalConfiguration.current.locales[0]
            val summary = remember(store, ui.revision, ui.week) { store.summary(ui.week) }
            JournalPanel(stringResource(R.string.journal_weekly_overview)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val previous = stringResource(R.string.journal_previous)
                    val next = stringResource(R.string.journal_next)
                    IconButton(
                        onClick = { ui.navigate { ui.selectWeek(ui.week.minusWeeks(1)) } },
                        enabled = !ui.busy,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = previous },
                    ) { Text("‹", fontSize = 30.sp) }
                    Text(
                        ui.week.format(dateFormat),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                    )
                    IconButton(
                        onClick = { ui.navigate { ui.selectWeek(ui.week.plusWeeks(1)) } },
                        enabled = !ui.busy,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = next },
                    ) { Text("›", fontSize = 30.sp) }
                }
                val hasWeekData = summary.first > 0 || summary.second > 0 || summary.third > 0
                if (hasWeekData) {
                    if (largeFont) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            JournalMetric(summary.first, stringResource(R.string.journal_planned_days), Modifier.fillMaxWidth())
                            JournalMetric(summary.second, stringResource(R.string.journal_reflected_days), Modifier.fillMaxWidth())
                            JournalMetric(summary.third, stringResource(R.string.journal_kept_days), Modifier.fillMaxWidth())
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                JournalMetric(summary.first, stringResource(R.string.journal_planned_days), Modifier.weight(1f))
                                JournalMetric(summary.second, stringResource(R.string.journal_reflected_days), Modifier.weight(1f))
                            }
                            JournalMetric(summary.third, stringResource(R.string.journal_kept_days), Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
        item {
            val locale = LocalConfiguration.current.locales[0]
            val data = remember(store, ui.revision) { store.data }
            JournalPanel(stringResource(R.string.journal_weekly_intention)) {
                if (hasPro) {
                    OutlinedTextField(
                        value = ui.intention,
                        onValueChange = {
                            if (it != ui.intention && JournalStore.characterCount(it) <= 160) {
                                ui.intention = it
                                ui.planDirty = true
                            }
                        },
                        enabled = !ui.busy,
                        label = { Text(stringResource(R.string.journal_intention)) },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        JournalStore.contexts.forEach { key ->
                            OffzoneChip(
                                selected = ui.goal == key,
                                onClick = {
                                    if (ui.goal != key) {
                                        ui.goal = key
                                        ui.planDirty = true
                                    }
                                },
                                enabled = !ui.busy,
                            ) { Text(stringResource(goalLabel(key))) }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(2, 3, 4, 5, 6, 7, 1).forEach { day ->
                            OffzoneChip(
                                selected = day in ui.days,
                                onClick = {
                                    ui.days = if (day in ui.days) ui.days - day else ui.days + day
                                    ui.planDirty = true
                                },
                                enabled = !ui.busy,
                            ) {
                                Text(DayOfWeek.of(if (day == 1) 7 else day - 1).getDisplayName(TextStyle.SHORT, locale))
                            }
                        }
                    }
                    PrimaryButton(
                        onClick = {
                            val plan = JournalPlan(ui.intention.trim(), ui.goal, ui.days)
                            val selectedWeek = ui.week
                            ui.runAction(reloadPlan = true) { store.setPlan(plan, selectedWeek) }
                        },
                        enabled = !ui.busy && ui.intention.isNotBlank() && ui.days.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.journal_plan_save)) }
                } else {
                    val savedPlan = data.plans[ui.week.toString()]
                    SelectionContainer {
                        Text(savedPlan?.intention ?: stringResource(R.string.journal_plan_empty), style = MaterialTheme.typography.bodyLarge)
                    }
                    savedPlan?.let { plan ->
                        Text(stringResource(goalLabel(plan.context)), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            listOf(2, 3, 4, 5, 6, 7, 1).filter { it in plan.weekdays }.joinToString(" · ") {
                                DayOfWeek.of(if (it == 1) 7 else it - 1).getDisplayName(TextStyle.SHORT, locale)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                if (data.plans.containsKey(ui.week.toString())) {
                    TextButton(
                        onClick = {
                            val selectedWeek = ui.week
                            ui.pendingDelete = { ui.runAction(reloadPlan = true) { store.deletePlan(selectedWeek) } }
                        },
                        enabled = !ui.busy,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.journal_plan_delete)) }
                }
            }
        }
        if (hasPro && ui.week <= JournalStore.week(LocalDate.now())) {
            item {
                val locale = LocalConfiguration.current.locales[0]
                val today = LocalDate.now()
                val data = remember(store, ui.revision) { store.data }
                JournalPanel(stringResource(R.string.journal_daily_reflection)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (offset in 0L..6L) {
                            val day = ui.week.plusDays(offset)
                            val selectedDay = day == ui.date
                            val selectable = day <= today
                            val shape = RoundedCornerShape(14.dp)
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .clip(shape)
                                    .background(if (selectedDay) Pine else Butter, shape)
                                    .border(1.dp, if (selectedDay) Pine else PineHairline, shape)
                                    .clickable(enabled = selectable && !ui.busy) {
                                        if (day != ui.date) ui.navigate { ui.date = day }
                                    }
                                    .padding(vertical = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    day.dayOfWeek.getDisplayName(TextStyle.NARROW, locale),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (selectedDay) Butter else if (selectable) InkMuted else InkMuted.copy(alpha = 0.45f),
                                )
                                Text(
                                    day.dayOfMonth.toString(),
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selectedDay) Butter else if (selectable) Ink else InkMuted.copy(alpha = 0.45f),
                                )
                            }
                        }
                    }
                    SecondaryButton(
                        onClick = {
                            DatePickerDialog(
                                ui.context,
                                { _, y, m, d ->
                                    val selected = LocalDate.of(y, m + 1, d)
                                    if (selected != ui.date) {
                                        ui.navigate {
                                            ui.week = JournalStore.week(selected)
                                            ui.date = selected
                                        }
                                    }
                                },
                                ui.date.year,
                                ui.date.monthValue - 1,
                                ui.date.dayOfMonth,
                            ).apply {
                                datePicker.maxDate = System.currentTimeMillis()
                                show()
                            }
                        },
                        enabled = !ui.busy,
                    ) { Text(stringResource(R.string.journal_date) + ": " + ui.date.format(dateFormat)) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        JournalStore.outcomes.forEachIndexed { i, value ->
                            OffzoneChip(
                                selected = ui.outcome == value,
                                onClick = {
                                    if (ui.outcome != value) {
                                        ui.outcome = value
                                        ui.reflectionDirty = true
                                    }
                                },
                                enabled = !ui.busy,
                            ) { Text(stringResource(outcomeLabel(i))) }
                        }
                    }
                    OutlinedTextField(
                        value = ui.note,
                        onValueChange = {
                            if (it != ui.note && JournalStore.characterCount(it) <= 2000) {
                                ui.note = it
                                ui.reflectionDirty = true
                            }
                        },
                        enabled = !ui.busy,
                        label = { Text(stringResource(R.string.journal_note)) },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                        supportingText = if (ui.note.isNotEmpty()) {
                            {
                                Text(
                                    "${JournalStore.characterCount(ui.note)} / 2000",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                )
                            }
                        } else null,
                    )
                    PrimaryButton(
                        onClick = {
                            val reflection = JournalReflection(ui.note.trim(), ui.outcome)
                            val selectedDate = ui.date
                            ui.runAction(reloadReflection = true, onSuccess = ui.onReflectionSavedState.value) {
                                store.reflect(reflection, selectedDate)
                            }
                        },
                        enabled = !ui.busy && ui.note.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.journal_reflect_save)) }
                    if (data.reflections.containsKey(ui.date.toString())) {
                        Text(stringResource(R.string.journal_once), style = MaterialTheme.typography.bodyMedium, color = InkMuted)
                    }
                }
            }
        }
        val data = store.data
        val entries = data.reflections
            .filterKeys { it >= ui.week.toString() && it < ui.week.plusDays(7).toString() }
            .toSortedMap(reverseOrder())
            .toList()
        item { Text(stringResource(R.string.journal_entries), style = MaterialTheme.typography.titleLarge) }
        if (entries.isEmpty()) {
            item {
                Surface(color = WarmIvory, shape = RoundedCornerShape(24.dp), border = BorderStroke(1.dp, PineHairline)) {
                    Text(
                        stringResource(R.string.journal_empty),
                        modifier = Modifier.fillMaxWidth().padding(20.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = InkMuted,
                    )
                }
            }
        }
        items(entries, key = { "journal_entry_${it.first}" }) { (key, reflection) ->
            val formattedDate = remember(key, dateFormat) {
                runCatching { LocalDate.parse(key).format(dateFormat) }.getOrDefault(key)
            }
            Surface(color = WarmIvory, shape = RoundedCornerShape(24.dp), border = BorderStroke(1.dp, PineHairline)) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(formattedDate, style = MaterialTheme.typography.bodyMedium, color = InkMuted)
                    Text(stringResource(outcomeLabel(JournalStore.outcomes.indexOf(reflection.outcome))), style = MaterialTheme.typography.titleMedium)
                    SelectionContainer { Text(reflection.note, style = MaterialTheme.typography.bodyMedium) }
                    TextButton(
                        onClick = {
                            ui.pendingDelete = {
                                ui.runAction(reloadReflection = key == ui.date.toString()) {
                                    store.deleteReflection(key)
                                }
                            }
                        },
                        enabled = !ui.busy,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.journal_reflect_delete)) }
                }
            }
        }
    }
    item {
        JournalPanel(stringResource(R.string.journal_your_data)) {
            if (ui.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = PineHairline)
            Text(stringResource(R.string.journal_local), style = MaterialTheme.typography.bodyMedium, color = InkMuted)
            PrimaryButton(
                onClick = onExport,
                enabled = store != null && !ui.busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.journal_export)) }
            ui.exported?.let { uri ->
                TextButton(
                    onClick = {
                        try {
                            ui.context.startActivity(
                                Intent.createChooser(
                                    Intent(Intent.ACTION_SEND)
                                        .setType("application/json")
                                        .putExtra(Intent.EXTRA_STREAM, uri)
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        .apply { clipData = ClipData.newRawUri("Journal", uri) },
                                    null,
                                ),
                            )
                        } catch (_: Exception) {
                            ui.message = R.string.journal_error
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.journal_share)) }
                Text(stringResource(R.string.journal_private), style = MaterialTheme.typography.bodyMedium, color = InkMuted)
            }
            if (hasPro) {
                SecondaryButton(
                    onClick = onImport,
                    enabled = store != null && !store.loadFailed && !ui.busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.journal_import)) }
            }
            HorizontalDivider(color = PineHairline)
            TextButton(
                onClick = { ui.confirmDelete = true },
                enabled = store != null && !ui.busy,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = Warning),
            ) { Text(stringResource(R.string.journal_delete_all)) }
        }
    }
}

@Composable
internal fun JournalDialogs(ui: JournalUiState) {
    if (ui.pendingNavigation != null) {
        AlertDialog(
            onDismissRequest = { ui.pendingNavigation = null },
            title = { Text(stringResource(R.string.audit_journal_unsaved)) },
            text = { Text(stringResource(R.string.audit_journal_discard_message)) },
            confirmButton = {
                TextButton(onClick = {
                    val next = ui.pendingNavigation
                    ui.pendingNavigation = null
                    ui.planDirty = false
                    ui.reflectionDirty = false
                    ui.planRevision++
                    ui.reflectionRevision++
                    next?.invoke()
                }) { Text(stringResource(R.string.audit_journal_discard)) }
            },
            dismissButton = {
                TextButton(onClick = { ui.pendingNavigation = null }) {
                    Text(stringResource(R.string.audit_journal_keep_editing))
                }
            },
        )
    }
    if (ui.pendingDelete != null) {
        AlertDialog(
            onDismissRequest = { ui.pendingDelete = null },
            title = { Text(stringResource(R.string.audit_journal_delete_entry)) },
            text = { Text(stringResource(R.string.audit_journal_delete_message)) },
            confirmButton = {
                TextButton(onClick = {
                    val remove = ui.pendingDelete
                    ui.pendingDelete = null
                    remove?.invoke()
                }) { Text(stringResource(R.string.audit_journal_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { ui.pendingDelete = null }) {
                    Text(stringResource(R.string.journal_cancel))
                }
            },
        )
    }
    if (ui.confirmDelete) {
        AlertDialog(
            onDismissRequest = { ui.confirmDelete = false },
            title = { Text(stringResource(R.string.journal_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    ui.confirmDelete = false
                    ui.runAction(reloadPlan = true, reloadReflection = true) { ui.store!!.deleteAll() }
                }) { Text(stringResource(R.string.journal_delete_all)) }
            },
            dismissButton = {
                TextButton(onClick = { ui.confirmDelete = false }) {
                    Text(stringResource(R.string.journal_cancel))
                }
            },
        )
    }
}

@Composable
private fun JournalPanel(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = WarmIvory, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.5.dp, PineHairline)) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

@Composable
private fun JournalMetric(value: Int, label: String, modifier: Modifier = Modifier) {
    Surface(modifier, color = Butter, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.5.dp, PineHairline)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(value.toString(), style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"))
            Text(label, style = MaterialTheme.typography.bodyMedium, color = InkMuted)
        }
    }
}

private fun outcomeLabel(index: Int) = when (index) {
    0 -> R.string.journal_kept
    1 -> R.string.journal_partly
    else -> R.string.journal_again
}
