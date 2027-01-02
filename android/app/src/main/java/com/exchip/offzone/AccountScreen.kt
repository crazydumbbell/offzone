package com.exchip.offzone

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

import kotlinx.coroutines.launch

@Composable
fun AccountScreen(
    store: AccountStore,
    hasProAccess: Boolean,
    hasActiveSession: Boolean,
    onRestoreSession: () -> Unit,
    onBack: () -> Unit,
    onJournal: (() -> Unit)? = null,
    starterRemainingDays: Int = 0,
    onUpgrade: (() -> Unit)? = null,
    onFeedback: (() -> Unit)? = null,
    onContinueFreeBasics: (() -> Unit)? = null,
    initialManage: Boolean = false,
) {
    val state by store.state.collectAsState()
    val context = LocalContext.current
    val activity = context.findActivity()
    var managingAccount by rememberSaveable(initialManage) { mutableStateOf(initialManage) }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf("signin") }
    var deleting by remember { mutableStateOf(false) }
    var resetDialogOpen by rememberSaveable { mutableStateOf(false) }
    var resetEmail by rememberSaveable { mutableStateOf("") }
    var resetEmailInvalid by remember { mutableStateOf(false) }
    var mismatch by remember { mutableStateOf(false) }
    var signInExpanded by rememberSaveable { mutableStateOf(false) }
    var previousUid by remember { mutableStateOf(state.uid) }
    LaunchedEffect(state.uid) {
        if (previousUid == null && state.uid != null && "password" in state.providers && !state.emailVerified) {
            managingAccount = true
        }
        previousUid = state.uid
        deleting = false; signInExpanded = false; password = ""; confirmation = ""; mode = "signin"
        if (state.uid != null) store.refresh(silent = true)
    }
    BackHandler(managingAccount && !initialManage) { managingAccount = false }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.notice, state.error) {
        (state.error ?: state.notice)?.let { snackbar.showSnackbar(it) }
    }
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (!managingAccount) {
                TextButton(onClick = onBack) { Text(stringResource(R.string.account_done)) }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.account_title), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    NookCatView(NookExpression.WELCOME_FULL, Modifier.size(72.dp))
                }
                if (!hasProAccess && ProAccessGate.canRestoreActiveSession(hasActiveSession)) {
                    PrimaryButton(onClick = onRestoreSession, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.restore))
                    }
                }
                AuthOutcomeBanner(
                    outcome = state.lastAuthOutcome,
                    fallbackEmail = state.email,
                    busy = state.busy,
                    onUpgrade = onUpgrade,
                    onContinueFreeBasics = onContinueFreeBasics,
                    onRetryProCheck = store::retryProCheck,
                )
                if (hasProAccess) {
                    Surface(color = WarmIvory, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.5.dp, PineHairline)) {
                        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text(stringResource(R.string.account_pro_active), style = MaterialTheme.typography.bodyLarge)
                            if (state.isLifetimePro) {
                                Surface(color = Mint, shape = RoundedCornerShape(14.dp)) {
                                    Text(
                                        stringResource(R.string.pro_lifetime_sub),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = Pine,
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                    )
                                }
                            } else {
                                PrimaryButton(
                                    onClick = { activity?.let(store::manageSubscription) },
                                    enabled = activity != null && !state.busy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(stringResource(R.string.account_manage)) }
                            }
                        }
                    }
                } else if (starterRemainingDays > 0) {
                    Surface(color = WarmIvory, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.5.dp, PineHairline)) {
                        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text(stringResource(R.string.starter_title), style = MaterialTheme.typography.titleLarge)
                            Text(
                                if (starterRemainingDays == 1) stringResource(R.string.starter_days_left_one)
                                else stringResource(R.string.starter_days_left_many, starterRemainingDays),
                                style = MaterialTheme.typography.bodyLarge,
                                color = InkMuted,
                            )
                            if (onUpgrade != null) {
                                PrimaryButton(
                                    onClick = onUpgrade,
                                    enabled = !state.busy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(stringResource(R.string.pro_see_plans)) }
                            }
                        }
                    }
                } else if (state.configured && state.uid == null) {
                    AccountSignInCard(
                        store = store,
                        state = state,
                        activity = activity,
                        email = email, onEmail = { email = it },
                        password = password, onPassword = { password = it },
                        confirmation = confirmation, onConfirmation = { confirmation = it },
                        mode = mode, onMode = { mode = it },
                        mismatch = mismatch, onMismatch = { mismatch = it },
                        onOpenResetPassword = {
                            resetEmail = email.trim()
                            resetEmailInvalid = false
                            resetDialogOpen = true
                        },
                    )
                } else {
                    Surface(color = WarmIvory, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.5.dp, PineHairline)) {
                        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Text(stringResource(R.string.account_free_space), style = MaterialTheme.typography.bodyLarge)
                            if (onUpgrade != null) {
                                PrimaryButton(
                                    onClick = onUpgrade,
                                    enabled = !state.busy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(stringResource(R.string.pro_see_plans)) }
                            }
                            when {
                                AccountIdentity.canAttemptStoreRestore(state.verified, store.offersEnabled, state.purchasesConfigured) -> {
                                    if (onUpgrade != null) {
                                        SecondaryButton(
                                            onClick = store::restorePurchases,
                                            enabled = !state.busy,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) { Text(stringResource(R.string.account_restore)) }
                                    } else {
                                        PrimaryButton(
                                            onClick = store::restorePurchases,
                                            enabled = !state.busy,
                                            modifier = Modifier.fillMaxWidth(),
                                        ) { Text(stringResource(R.string.account_restore)) }
                                    }
                                }
                                state.uid != null && "password" in state.providers && !state.emailVerified -> SecondaryButton(
                                    onClick = store::reloadVerification,
                                    enabled = !state.busy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(stringResource(R.string.account_check_verification)) }
                                !state.configured -> Text(
                                    stringResource(R.string.account_unavailable),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = InkMuted,
                                )
                            }
                        }
                    }
                }
                if (state.busy) CircularProgressIndicator()
                if (onFeedback != null && state.uid != null) {
                    SecondaryButton(
                        onClick = onFeedback,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.feedback_open)) }
                }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TextButton(
                        onClick = { managingAccount = true },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(R.string.account_manage_account),
                            style = MaterialTheme.typography.bodyMedium,
                            color = InkMuted,
                        )
                    }
                }
            } else {
                TextButton(
                    onClick = { if (initialManage) onBack() else managingAccount = false },
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 8.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.m_back))
                }
                Text(stringResource(R.string.account_manage_account), style = MaterialTheme.typography.headlineSmall)
                if (!hasProAccess && ProAccessGate.canRestoreActiveSession(hasActiveSession)) {
                    PrimaryButton(onClick = onRestoreSession, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.restore))
                    }
                }
                AuthOutcomeBanner(
                    outcome = state.lastAuthOutcome,
                    fallbackEmail = state.email,
                    busy = state.busy,
                    onUpgrade = onUpgrade,
                    onContinueFreeBasics = onContinueFreeBasics,
                    onRetryProCheck = store::retryProCheck,
                )
                if (!state.configured) {
                    Surface(color = WarmIvory, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.5.dp, PineHairline)) {
                        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.account_unavailable), style = MaterialTheme.typography.bodyMedium, color = InkMuted)
                        }
                    }
                } else if (state.uid == null) {
                    if (hasProAccess && !signInExpanded) {
                        SecondaryButton(
                            onClick = { signInExpanded = true },
                            enabled = !state.busy,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.account_signin_options)) }
                    } else {
                        AccountSignInCard(
                            store = store,
                            state = state,
                            activity = activity,
                            email = email, onEmail = { email = it },
                            password = password, onPassword = { password = it },
                            confirmation = confirmation, onConfirmation = { confirmation = it },
                            mode = mode, onMode = { mode = it },
                            mismatch = mismatch, onMismatch = { mismatch = it },
                            onOpenResetPassword = {
                                resetEmail = email.trim()
                                resetEmailInvalid = false
                                resetDialogOpen = true
                            },
                        )
                    }
                } else {
                    Surface(color = WarmIvory, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.5.dp, PineHairline)) {
                        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(state.name.ifBlank { state.email }, style = MaterialTheme.typography.titleMedium)
                            if ("password" in state.providers && !state.emailVerified) {
                                Text(stringResource(R.string.account_verify_required), style = MaterialTheme.typography.bodyMedium)
                                TextButton(onClick = store::sendVerification, enabled = !state.busy) { Text(stringResource(R.string.account_resend)) }
                                TextButton(onClick = store::reloadVerification, enabled = !state.busy) { Text(stringResource(R.string.account_check_verification)) }
                            }
                            HorizontalDivider(color = PineHairline)
                            Text(stringResource(R.string.account_link_methods), style = MaterialTheme.typography.titleMedium)
                            state.providers.filter { it != "firebase" }.forEach { provider ->
                                Text(stringResource(R.string.account_provider_linked, when (provider) {
                                    "google.com" -> "Google"
                                    "apple.com" -> "Apple"
                                    "password" -> stringResource(R.string.account_email)
                                    else -> provider
                                }))
                            }
                            if (state.verified) {
                                if (activity != null && store.googleConfigured && "google.com" !in state.providers) {
                                    TextButton(onClick = { store.google(activity, linking = true) }, enabled = !state.busy) { Text(stringResource(R.string.account_link_google)) }
                                }
                                if (activity != null && store.appleConfigured && "apple.com" !in state.providers) {
                                    TextButton(onClick = { store.apple(activity, linking = true) }, enabled = !state.busy) { Text(stringResource(R.string.account_link_apple)) }
                                }
                                if ("password" !in state.providers) {
                                    TextButton(onClick = { mode = if (mode == "link") "signin" else "link" }, enabled = !state.busy) { Text(stringResource(R.string.account_link_email)) }
                                    if (mode == "link") {
                                        AccountEmailFields(email, { email = it }, password, { password = it }, confirmation, { confirmation = it }, true)
                                        if (mismatch) Text(stringResource(R.string.account_password_mismatch), color = MaterialTheme.colorScheme.error)
                                        PrimaryButton(onClick = {
                                            mismatch = password != confirmation
                                            if (!mismatch) {
                                                store.linkEmail(email, password) {
                                                    password = ""
                                                    confirmation = ""
                                                }
                                            }
                                        }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.account_link_email)) }
                                    }
                                } else {
                                    TextButton(onClick = {
                                        resetEmail = state.email.trim()
                                        resetEmailInvalid = false
                                        resetDialogOpen = true
                                    }, enabled = !state.busy) { Text(stringResource(R.string.account_reset)) }
                                }
                            }
                            if (AccountIdentity.canAttemptStoreRestore(state.verified, store.offersEnabled, state.purchasesConfigured)) {
                                HorizontalDivider(color = PineHairline)
                                TextButton(onClick = store::restorePurchases, enabled = !state.busy) { Text(stringResource(R.string.account_restore)) }
                            }
                            HorizontalDivider(color = PineHairline)
                            TextButton(onClick = store::signOut, enabled = !state.busy) { Text(stringResource(R.string.account_signout)) }
                            TextButton(onClick = { deleting = true; password = "" }, enabled = !state.busy) {
                                Text(stringResource(R.string.account_delete), color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
                if (state.busy) CircularProgressIndicator()
                val linkActions = buildList<Pair<Int, () -> Unit>> {
                    if (onJournal != null) add(R.string.m_journal to onJournal)
                    if (AccountStore.https(BuildConfig.TERMS_URL)) add(R.string.account_terms to { context.openExternalUrl(BuildConfig.TERMS_URL) })
                    if (AccountStore.https(BuildConfig.PRIVACY_URL)) add(R.string.account_privacy to { context.openExternalUrl(BuildConfig.PRIVACY_URL) })
                }
                if (linkActions.isNotEmpty()) {
                    Surface(color = WarmIvory, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.5.dp, PineHairline)) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                            linkActions.forEachIndexed { index, (label, action) ->
                                if (index > 0) HorizontalDivider(color = PineHairline, modifier = Modifier.padding(horizontal = 8.dp))
                                TextButton(
                                    onClick = action,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
                                ) {
                                    Text(
                                        stringResource(label),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = Ink,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).safeDrawingPadding().imePadding().padding(16.dp))
    }
    if (deleting && state.uid != null) AlertDialog(
        onDismissRequest = { if (!state.busy) deleting = false },
        title = { Text(stringResource(R.string.account_delete)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.account_delete_warning))
                if ("apple.com" !in state.providers && "google.com" !in state.providers) OutlinedTextField(
                    value = password, onValueChange = { password = it },
                    label = { Text(stringResource(R.string.account_password)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            val needsActivity = "apple.com" in state.providers || "google.com" in state.providers
            TextButton(onClick = {
                when {
                    "apple.com" in state.providers -> activity?.let { store.apple(it, deleting = true) }
                    "google.com" in state.providers -> activity?.let { store.google(it, deleting = true) }
                    else -> store.deleteWithPassword(password) { password = "" }
                }
            }, enabled = !state.busy && (!needsActivity || activity != null)) { Text(stringResource(R.string.account_confirm_delete)) }
        },
        dismissButton = { TextButton(onClick = { deleting = false; password = "" }, enabled = !state.busy) { Text(stringResource(R.string.account_keep)) } },
    )
    if (resetDialogOpen) AlertDialog(
        onDismissRequest = { if (!state.busy) resetDialogOpen = false },
        title = { Text(stringResource(R.string.account_reset)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.account_reset_dialog_body), style = MaterialTheme.typography.bodyMedium, color = InkMuted)
                OutlinedTextField(
                    value = resetEmail,
                    onValueChange = {
                        resetEmail = it
                        if (resetEmailInvalid) resetEmailInvalid = false
                    },
                    label = { Text(stringResource(R.string.account_email)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    isError = resetEmailInvalid,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (resetEmailInvalid) {
                    Text(stringResource(R.string.account_invalid_email), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmed = resetEmail.trim()
                    if (!AccountIdentity.isValidEmail(trimmed)) {
                        resetEmailInvalid = true
                    } else {
                        resetDialogOpen = false
                        store.resetPassword(trimmed)
                    }
                },
                enabled = !state.busy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.feedback_send)) }
        },
        dismissButton = {
            TextButton(
                onClick = { resetDialogOpen = false },
                enabled = !state.busy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.journal_cancel)) }
        },
    )
}

@Composable
private fun AuthOutcomeBanner(
    outcome: AuthOutcome?,
    fallbackEmail: String,
    busy: Boolean,
    onUpgrade: (() -> Unit)?,
    onContinueFreeBasics: (() -> Unit)?,
    onRetryProCheck: (() -> Unit)?,
) {
    if (outcome == null) return
    when (outcome.kind) {
        AuthOutcomeKind.PRO_RESTORED -> Surface(
            color = Mint,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, PineLine),
        ) {
            Text(
                stringResource(R.string.account_pro_restored),
                style = MaterialTheme.typography.bodyLarge,
                color = Pine,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            )
        }
        AuthOutcomeKind.SIGNED_IN_NO_PRO -> Surface(
            color = SoftButter,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, PineLine),
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    stringResource(R.string.account_signed_in_no_pro, outcome.email.ifBlank { fallbackEmail }),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink,
                )
                if (onUpgrade != null) {
                    PrimaryButton(onClick = onUpgrade, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.pro_see_plans))
                    }
                }
                if (onContinueFreeBasics != null) {
                    TextButton(onClick = onContinueFreeBasics, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.free_basics_continue), color = Pine)
                    }
                }
            }
        }
        AuthOutcomeKind.CHECK_FAILED -> Surface(
            color = SoftButter,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, Warning.copy(alpha = 0.45f)),
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    stringResource(R.string.account_check_failed_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Ink,
                )
                outcome.message?.takeIf { it.isNotBlank() }?.let { detail ->
                    Text(detail, style = MaterialTheme.typography.bodyMedium, color = InkMuted)
                }
                if (onRetryProCheck != null) {
                    PrimaryButton(onClick = onRetryProCheck, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.account_retry_pro_check))
                    }
                }
            }
        }
        AuthOutcomeKind.ERROR -> outcome.message?.takeIf { it.isNotBlank() }?.let { msg ->
            Surface(
                color = SoftButter,
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, Warning.copy(alpha = 0.45f)),
            ) {
                Text(msg, style = MaterialTheme.typography.bodyMedium, color = Warning, modifier = Modifier.fillMaxWidth().padding(16.dp))
            }
        }
    }
}

/** Multi-color Google "G" mark drawn directly in Compose with official brand hues. */
@Composable
private fun GoogleGMark(modifier: Modifier = Modifier) {
    Canvas(modifier.size(20.dp)) {
        val strokeWidth = size.minDimension * 0.22f
        val inset = strokeWidth / 2f
        val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
        val topLeft = Offset(inset, inset)
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
        drawArc(Color(0xFFEA4335), startAngle = -155f, sweepAngle = 115f, useCenter = false, topLeft = topLeft, size = arcSize, style = stroke)
        drawArc(Color(0xFFFBBC05), startAngle = 135f, sweepAngle = 70f, useCenter = false, topLeft = topLeft, size = arcSize, style = stroke)
        drawArc(Color(0xFF34A853), startAngle = 35f, sweepAngle = 100f, useCenter = false, topLeft = topLeft, size = arcSize, style = stroke)
        drawArc(Color(0xFF4285F4), startAngle = -15f, sweepAngle = 55f, useCenter = false, topLeft = topLeft, size = arcSize, style = stroke)
        drawLine(
            color = Color(0xFF4285F4),
            start = Offset(size.width * 0.50f, size.height * 0.50f),
            end = Offset(size.width - inset * 0.35f, size.height * 0.50f),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Butt,
        )
    }
}

/** Filled Apple mark for Apple Sign-In when BuildConfig.APPLE_SIGN_IN_ENABLED is true. */
@Composable
private fun AppleMark(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        val body = Path().apply {
            moveTo(w * 0.50f, h * 0.30f)
            cubicTo(w * 0.36f, h * 0.24f, w * 0.19f, h * 0.32f, w * 0.19f, h * 0.56f)
            cubicTo(w * 0.19f, h * 0.77f, w * 0.32f, h * 0.94f, w * 0.42f, h * 0.94f)
            cubicTo(w * 0.46f, h * 0.94f, w * 0.48f, h * 0.91f, w * 0.52f, h * 0.91f)
            cubicTo(w * 0.56f, h * 0.91f, w * 0.58f, h * 0.94f, w * 0.62f, h * 0.94f)
            cubicTo(w * 0.71f, h * 0.94f, w * 0.82f, h * 0.79f, w * 0.85f, h * 0.67f)
            cubicTo(w * 0.72f, h * 0.61f, w * 0.72f, h * 0.45f, w * 0.83f, h * 0.39f)
            cubicTo(w * 0.76f, h * 0.28f, w * 0.63f, h * 0.25f, w * 0.50f, h * 0.30f)
            close()
        }
        val leaf = Path().apply {
            moveTo(w * 0.52f, h * 0.25f)
            cubicTo(w * 0.52f, h * 0.14f, w * 0.61f, h * 0.06f, w * 0.69f, h * 0.06f)
            cubicTo(w * 0.69f, h * 0.17f, w * 0.60f, h * 0.26f, w * 0.52f, h * 0.25f)
            close()
        }
        drawPath(body, color = tint)
        drawPath(leaf, color = tint)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountSignInCard(
    store: AccountStore,
    state: AccountState,
    activity: Activity?,
    email: String, onEmail: (String) -> Unit,
    password: String, onPassword: (String) -> Unit,
    confirmation: String, onConfirmation: (String) -> Unit,
    mode: String, onMode: (String) -> Unit,
    mismatch: Boolean, onMismatch: (Boolean) -> Unit,
    onOpenResetPassword: () -> Unit,
) {
    val showGoogle = activity != null && (store.googleConfigured || BuildConfig.DEBUG)
    Surface(color = WarmIvory, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.5.dp, PineHairline)) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (activity != null && store.appleConfigured) {
                Button(
                    onClick = { store.apple(activity) },
                    enabled = !state.busy,
                    colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Butter),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        AppleMark(tint = Butter)
                        Text(stringResource(R.string.account_apple), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            if (showGoogle) {
                SecondaryButton(
                    onClick = { if (store.googleConfigured) store.google(activity) },
                    enabled = !state.busy && store.googleConfigured,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GoogleGMark()
                        Text(stringResource(R.string.account_google), style = MaterialTheme.typography.labelLarge, color = Ink)
                    }
                }
            }
            if ((activity != null && store.appleConfigured) || showGoogle) {
                HorizontalDivider(color = PineHairline, modifier = Modifier.padding(vertical = 2.dp))
            }
            AccountEmailFields(email, onEmail, password, onPassword, confirmation, onConfirmation, mode == "create")
            if (mismatch) Text(stringResource(R.string.account_password_mismatch), color = MaterialTheme.colorScheme.error)
            PrimaryButton(onClick = {
                val hasMismatch = mode == "create" && password != confirmation
                onMismatch(hasMismatch)
                if (!hasMismatch) {
                    if (mode == "create") store.createAccount(email, password) else store.signIn(email, password)
                }
            }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (mode == "create") R.string.account_create else R.string.account_signin))
            }
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(
                    onClick = { onMode(if (mode == "create") "signin" else "create"); onPassword(""); onConfirmation(""); onMismatch(false) },
                    enabled = !state.busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(if (mode == "create") R.string.account_signin else R.string.account_create))
                }
                TextButton(
                    onClick = onOpenResetPassword,
                    enabled = !state.busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.account_reset)) }
            }
        }
    }
}

@Composable
private fun AccountEmailFields(
    email: String, onEmail: (String) -> Unit,
    password: String, onPassword: (String) -> Unit,
    confirmation: String, onConfirmation: (String) -> Unit,
    creating: Boolean,
) {
    OutlinedTextField(email, onEmail, label = { Text(stringResource(R.string.account_email)) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(password, onPassword, label = { Text(stringResource(R.string.account_password)) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
    if (creating) OutlinedTextField(confirmation, onConfirmation, label = { Text(stringResource(R.string.account_confirm_password)) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FeedbackScreen(
    store: AccountStore,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var category by rememberSaveable { mutableStateOf("bug") }
    var message by rememberSaveable { mutableStateOf("") }
    var contact by rememberSaveable { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var sent by rememberSaveable { mutableStateOf(false) }
    var errorRes by remember { mutableStateOf<Int?>(null) }

    BackHandler { onBack() }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TextButton(onClick = onBack) { Text(stringResource(R.string.m_back)) }
        Text(stringResource(R.string.feedback_open), style = MaterialTheme.typography.headlineLarge)

        if (sent) {
            Surface(color = Mint, shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.feedback_sent_title), style = MaterialTheme.typography.titleLarge, color = Ink)
                    Text(stringResource(R.string.feedback_sent_body), style = MaterialTheme.typography.bodyLarge, color = InkMuted)
                }
            }
            PrimaryButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.account_done))
            }
        } else {
            Surface(color = WarmIvory, shape = RoundedCornerShape(18.dp), border = BorderStroke(1.5.dp, PineHairline)) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            "bug" to R.string.feedback_category_bug,
                            "feature" to R.string.feedback_category_idea,
                            "general" to R.string.feedback_category_general,
                        ).forEach { (id, labelRes) ->
                            OffzoneChip(selected = category == id, onClick = { category = id }) {
                                Text(stringResource(labelRes))
                            }
                        }
                    }
                    OutlinedTextField(
                        value = message,
                        onValueChange = { if (it.length <= FeedbackValidation.MAX_MESSAGE_LENGTH) message = it },
                        label = { Text(stringResource(R.string.feedback_placeholder)) },
                        minLines = 4,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = contact,
                        onValueChange = { if (it.length <= FeedbackValidation.MAX_CONTACT_LENGTH) contact = it },
                        label = { Text(stringResource(R.string.feedback_contact_placeholder)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.feedback_privacy_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = InkMuted,
                    )
                }
            }

            errorRes?.let {
                Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }

            PrimaryButton(
                onClick = {
                    errorRes = null
                    sending = true
                    scope.launch {
                        val err = store.submitFeedback(category, message, contact)
                        sending = false
                        if (err != null) errorRes = err else sent = true
                    }
                },
                enabled = !sending && FeedbackValidation.sanitize(category, message, contact) != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (sending) CircularProgressIndicator(Modifier.size(20.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp)
                else Text(stringResource(R.string.feedback_send))
            }
        }

        TextButton(
            onClick = { context.openExternalUrl("https://github.com/crazydumbbell/offzone/issues") },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.feedback_open_github), color = Pine)
        }
    }
}
