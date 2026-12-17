package com.exchip.offzone

import android.app.Activity
import android.content.Context
import androidx.annotation.StringRes
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseOptions
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.*
import com.google.firebase.firestore.*
import com.revenuecat.purchases.*
import com.revenuecat.purchases.Package
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.io.IOException

enum class AuthOutcomeKind {
    PRO_RESTORED,
    SIGNED_IN_NO_PRO,
    CHECK_FAILED,
    ERROR,
}

data class AuthOutcome(
    val kind: AuthOutcomeKind,
    val email: String = "",
    val message: String? = null,
)

// Account services never own or disable local restrictions or free active-session recovery.
data class AccountState(
    val configured: Boolean = false,
    val uid: String? = null,
    val email: String = "",
    val name: String = "",
    val emailVerified: Boolean = false,
    val providers: Set<String> = emptySet(),
    val verified: Boolean = false,
    val busy: Boolean = false,
    val loadingOfferings: Boolean = false,
    val offeringsError: String? = null,
    val error: String? = null,
    val notice: String? = null,
    val lastAuthOutcome: AuthOutcome? = null,
    val savedGoal: String? = null,
    val pro: Boolean = false,
    val proExpiresAt: Long? = null,
    val isLifetimePro: Boolean = false,
    val managementURL: String? = null,
    val purchasesConfigured: Boolean = false,
    val packages: List<Package> = emptyList(),
)

internal object AccountIdentity {
    fun verified(providers: Set<String>, emailVerified: Boolean) =
        "apple.com" in providers || "google.com" in providers || ("password" in providers && emailVerified)

    fun accepts(currentUID: String?, requestedUID: String?, currentGeneration: Long, requestedGeneration: Long) =
        currentUID != null && currentUID == requestedUID && currentGeneration == requestedGeneration

    fun proAccess(uid: String?, entitlementUID: String?, active: Boolean, expiresAt: Long?, now: Long) =
        uid != null && uid == entitlementUID && active && (expiresAt == null || expiresAt > now)

    fun cachedProAccess(
        cachedUID: String?,
        currentUID: String?,
        cachedPro: Boolean,
        cachedExpiresAt: Long?,
        now: Long,
    ): Boolean = proAccess(currentUID, cachedUID, cachedPro, cachedExpiresAt, now)

    fun effectiveEntitlementUID(
        currentUID: String?,
        livePurchaseUID: String?,
        entitlementUID: String?,
        cachedHydratedUID: String?,
    ): String? {
        if (currentUID == null || entitlementUID != currentUID) return null
        if (livePurchaseUID == currentUID) return currentUID
        if (livePurchaseUID == null && cachedHydratedUID == currentUID) return currentUID
        return null
    }

    fun isLifetimeEntitlement(
        expirationDateMillis: Long?,
        isPromotional: Boolean,
        productIdentifier: String?,
    ): Boolean = expirationDateMillis == null ||
        isPromotional ||
        productIdentifier.orEmpty().contains("lifetime", ignoreCase = true)

    fun classifyAuthOutcome(
        signedIn: Boolean,
        verified: Boolean,
        hasPro: Boolean,
        email: String,
        error: String?,
        purchaseCheckFailed: Boolean = false,
        purchaseCheckError: String? = null,
    ): AuthOutcome? = when {
        error != null -> AuthOutcome(AuthOutcomeKind.ERROR, email, error)
        signedIn && verified && purchaseCheckFailed -> AuthOutcome(AuthOutcomeKind.CHECK_FAILED, email, purchaseCheckError)
        signedIn && verified && hasPro -> AuthOutcome(AuthOutcomeKind.PRO_RESTORED, email)
        signedIn && verified && !hasPro -> AuthOutcome(AuthOutcomeKind.SIGNED_IN_NO_PRO, email)
        else -> null
    }

    fun isValidEmail(value: String): Boolean {
        val trimmed = value.trim()
        return trimmed.length in 3..254 &&
            trimmed.matches(Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$"))
    }

    fun entitlementActive(
        verificationFailed: Boolean,
        hasEntitlement: Boolean,
        isDebug: Boolean,
        isSandbox: Boolean,
        isPlayStore: Boolean,
    ) = !verificationFailed && hasEntitlement && (isDebug || !isSandbox || isPlayStore)

    fun sessionID(value: String) = value.matches(Regex("[a-f0-9]{64}"))

    fun hasCompleteFirebaseOptions(apiKey: String?, applicationId: String?, projectId: String?): Boolean =
        !apiKey.isNullOrBlank() && !applicationId.isNullOrBlank() && !projectId.isNullOrBlank()

    fun shouldPreserveIdentity(
        currentUID: String?,
        purchaseUID: String?,
        nextUID: String?,
        verified: Boolean,
        purchasesConfigured: Boolean,
        storeUserID: String?,
    ): Boolean = nextUID != null &&
        currentUID == nextUID &&
        purchaseUID == nextUID &&
        verified &&
        purchasesConfigured &&
        storeUserID == nextUID

    fun canAttemptStoreRestore(verified: Boolean, offersEnabled: Boolean, purchasesConfigured: Boolean): Boolean =
        verified && (purchasesConfigured || offersEnabled)

    fun shouldShowSignInAction(uid: String?): Boolean = uid == null

    fun shouldAutoReturnToPaywall(accountReturnRoute: String, resumePlanId: String?, verified: Boolean): Boolean =
        accountReturnRoute == HardPaywallFlow.ROUTE_PAYWALL && resumePlanId != null && verified

    val goals = setOf("work", "rest", "presence", "personal")
}

private class LocalizedAccountException(@param:StringRes val resId: Int) : IllegalStateException()

class AccountStore(context: Context, firebaseApp: FirebaseApp? = null) {
    private val context = context.applicationContext
    // A supplied Firebase app isolates emulator tests from the process-wide billing identity.
    private val purchasesAllowed = firebaseApp == null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val purchaseLock = Mutex()
    private val mutable = MutableStateFlow(AccountState())
    val state = mutable.asStateFlow()
    private val entitlementPrefs = context.getSharedPreferences(ENTITLEMENT_CACHE_PREFS, Context.MODE_PRIVATE)
    private var generation = 0L
    private var purchaseUID: String? = null
    private var entitlementUID: String? = null
    private var cachedEntitlementUID: String? = null
    private var identityJob: Job? = null
    private var expiryJob: Job? = null
    private var offeringsRequests = 0
    private var purchaseCheckFailedStamp: Long = -1L
    private var purchaseCheckError: String? = null
    private var purchaseCheckConfirmedUID: String? = null
    private val auth: FirebaseAuth?
    private val db: FirebaseFirestore?
    private val listener = FirebaseAuth.AuthStateListener { identityChanged() }

    val googleConfigured get() = state.value.configured && BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()
    val appleConfigured get() = state.value.configured && BuildConfig.APPLE_SIGN_IN_ENABLED
    val offersEnabled get() = BuildConfig.PRO_OFFER_READY && BuildConfig.PRO_ENTITLEMENT_ID.isNotBlank() &&
        BuildConfig.PRO_OFFERING_ID.isNotBlank() && https(BuildConfig.TERMS_URL) && https(BuildConfig.PRIVACY_URL)
    val hasProAccess: Boolean
        get() {
            val uid = AccountIdentity.effectiveEntitlementUID(
                currentUID = auth?.currentUser?.uid?.takeIf { state.value.verified },
                livePurchaseUID = currentPurchaseUID(),
                entitlementUID = entitlementUID,
                cachedHydratedUID = cachedEntitlementUID,
            )
            return AccountIdentity.proAccess(uid, entitlementUID, state.value.pro, state.value.proExpiresAt, System.currentTimeMillis())
        }

    /** Effective Pro entitlement after applying any debug-only override in debug builds. */
    val hasProAccessEffective: Boolean
        get() = ProAccessGate.effectiveProAccess(hasProAccess)

    val starterRemainingDays: Int
        get() = if (hasProAccessEffective) 0 else StarterAccess.remainingDays(context)

    val isStarterAccessActive: Boolean
        get() = !hasProAccessEffective && starterRemainingDays > 0

    /** Full feature access via paid Offzone Pro or the initial 14-day free starter period. */
    val hasAppAccessEffective: Boolean
        get() = hasProAccessEffective || isStarterAccessActive

    init {
        StarterAccess.ensureStarted(this.context)
        val configured = AccountIdentity.hasCompleteFirebaseOptions(
            BuildConfig.FIREBASE_API_KEY,
            BuildConfig.FIREBASE_APP_ID,
            BuildConfig.FIREBASE_PROJECT_ID,
        )
        val app = firebaseApp ?: if (configured) {
            val existing = FirebaseApp.getApps(this.context)
                .firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
            if (existing != null && AccountIdentity.hasCompleteFirebaseOptions(
                    existing.options.apiKey,
                    existing.options.applicationId,
                    existing.options.projectId,
                )
            ) {
                existing
            } else {
                // FirebaseInitProvider can auto-initialize [DEFAULT] from google_app_id alone with projectId=null.
                // Replace any incomplete [DEFAULT] instance before FirebaseFirestore.getInstance() checks projectId.
                if (existing != null) runCatching { existing.delete() }
                runCatching {
                    FirebaseApp.initializeApp(
                        this.context,
                        FirebaseOptions.Builder()
                            .setApiKey(BuildConfig.FIREBASE_API_KEY)
                            .setApplicationId(BuildConfig.FIREBASE_APP_ID)
                            .setProjectId(BuildConfig.FIREBASE_PROJECT_ID)
                            .build(),
                    )
                }.getOrNull()
            }
        } else null
        auth = app?.let { runCatching { FirebaseAuth.getInstance(it) }.getOrNull() }
        db = app?.let {
            runCatching {
                FirebaseFirestore.getInstance(it).apply {
                    firestoreSettings = FirebaseFirestoreSettings.Builder()
                        .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build()).build()
                }
            }.getOrNull()
        }
        mutable.update { it.copy(configured = auth != null && db != null) }
        hydrateCachedIdentity()
        auth?.addAuthStateListener(listener)
    }

    private fun hydrateCachedIdentity() {
        val current = auth?.currentUser
        if (current == null) {
            if (purchasesAllowed) clearCachedEntitlement()
            return
        }
        val providers = current.providerData.map { it.providerId }.toSet()
        val verified = AccountIdentity.verified(providers, current.isEmailVerified)
        var hydratedPro = false
        var hydratedExpires: Long? = null
        var hydratedLifetime = false
        var hydratedManagementURL: String? = null
        if (purchasesAllowed && verified) {
            val cachedUid = entitlementPrefs.getString(KEY_CACHE_UID, null)
            val cachedPro = entitlementPrefs.getBoolean(KEY_CACHE_PRO, false)
            val rawExpires = entitlementPrefs.getLong(KEY_CACHE_EXPIRES, NO_EXPIRY_SENTINEL)
            val expires = rawExpires.takeIf { it != NO_EXPIRY_SENTINEL }
            val now = System.currentTimeMillis()
            if (AccountIdentity.cachedProAccess(cachedUid, current.uid, cachedPro, expires, now)) {
                hydratedPro = true
                hydratedExpires = expires
                hydratedLifetime = entitlementPrefs.getBoolean(KEY_CACHE_LIFETIME, false)
                hydratedManagementURL = entitlementPrefs.getString(KEY_CACHE_MANAGEMENT_URL, null)?.takeIf(::https)
                entitlementUID = current.uid
                cachedEntitlementUID = current.uid
            } else if (cachedUid != null) {
                clearCachedEntitlement()
            }
        }
        mutable.update {
            it.copy(
                uid = current.uid,
                email = current.email.orEmpty(),
                name = current.displayName ?: current.email.orEmpty(),
                emailVerified = current.isEmailVerified,
                providers = providers,
                verified = verified,
                pro = hydratedPro,
                proExpiresAt = hydratedExpires,
                isLifetimePro = hydratedLifetime,
                managementURL = hydratedManagementURL,
            )
        }
        if (hydratedPro && hydratedExpires != null) {
            val uid = current.uid
            val stamp = generation
            expiryJob?.cancel()
            expiryJob = scope.launch {
                delay((hydratedExpires - System.currentTimeMillis()).coerceAtLeast(0))
                if (same(uid, stamp)) {
                    clearCachedEntitlement()
                    mutable.update { it.copy(pro = false, isLifetimePro = false) }
                    refresh(silent = true)
                }
            }
        }
    }

    private fun writeCachedEntitlement(uid: String, pro: Boolean, expiresAt: Long?, isLifetime: Boolean, managementURL: String?) {
        if (!purchasesAllowed) return
        entitlementPrefs.edit {
            putString(KEY_CACHE_UID, uid)
            putBoolean(KEY_CACHE_PRO, pro)
            putLong(KEY_CACHE_EXPIRES, expiresAt ?: NO_EXPIRY_SENTINEL)
            putBoolean(KEY_CACHE_LIFETIME, isLifetime)
            if (managementURL != null) putString(KEY_CACHE_MANAGEMENT_URL, managementURL)
            else remove(KEY_CACHE_MANAGEMENT_URL)
        }
    }

    private fun clearCachedEntitlement() {
        cachedEntitlementUID = null
        entitlementPrefs.edit { clear() }
    }

    private fun message(@StringRes id: Int) = context.getString(id)
    private fun fail(@StringRes id: Int): Nothing = throw LocalizedAccountException(id)
    private fun user() = auth?.currentUser ?: fail(R.string.account_identity_error)
    private fun verifiedUser(): FirebaseUser = user().also {
        if (!AccountIdentity.verified(it.providerData.map { p -> p.providerId }.toSet(), it.isEmailVerified))
            fail(R.string.account_verify_required)
    }

    private fun same(uid: String, stamp: Long) = AccountIdentity.accepts(auth?.currentUser?.uid, uid, generation, stamp)
    private fun currentPurchaseUID(): String? = auth?.currentUser?.uid?.takeIf {
        state.value.verified && purchaseUID == it && Purchases.isConfigured && Purchases.sharedInstance.appUserID == it
    }

    private fun identityChanged(force: Boolean = false) {
        val user = auth?.currentUser
        val providers = user?.providerData?.map { it.providerId }?.toSet().orEmpty()
        val verified = AccountIdentity.verified(providers, user?.isEmailVerified == true)
        if (!force && identityJob != null && state.value.uid == user?.uid && state.value.verified == verified && state.value.providers == providers) return
        val stamp = ++generation
        val storeUserID = if (purchasesAllowed && Purchases.isConfigured) Purchases.sharedInstance.appUserID else null
        val keepingSameVerifiedIdentity = AccountIdentity.shouldPreserveIdentity(
            currentUID = state.value.uid,
            purchaseUID = purchaseUID,
            nextUID = user?.uid,
            verified = verified,
            purchasesConfigured = state.value.purchasesConfigured,
            storeUserID = storeUserID,
        )
        val keepingHydratedCache = user != null &&
            verified &&
            state.value.uid == user.uid &&
            cachedEntitlementUID == user.uid &&
            purchaseUID == null &&
            !force
        if (!keepingSameVerifiedIdentity && !keepingHydratedCache) {
            if (user == null || !verified || user.uid != cachedEntitlementUID) {
                if (purchasesAllowed) clearCachedEntitlement()
            }
            purchaseUID = null
            if (cachedEntitlementUID == null || user?.uid != cachedEntitlementUID) {
                entitlementUID = null
                expiryJob?.cancel()
            }
            val keepCachedPro = purchasesAllowed && user != null && verified && cachedEntitlementUID == user.uid &&
                AccountIdentity.proAccess(user.uid, entitlementUID, state.value.pro, state.value.proExpiresAt, System.currentTimeMillis())
            mutable.update {
                AccountState(
                    configured = it.configured,
                    uid = user?.uid,
                    email = user?.email.orEmpty(),
                    name = user?.displayName ?: user?.email.orEmpty(),
                    emailVerified = user?.isEmailVerified == true,
                    providers = providers,
                    verified = verified,
                    busy = it.busy,
                    loadingOfferings = it.loadingOfferings,
                    offeringsError = it.offeringsError,
                    error = it.error,
                    notice = it.notice,
                    lastAuthOutcome = if (it.uid == user?.uid) it.lastAuthOutcome else null,
                    pro = keepCachedPro,
                    proExpiresAt = if (keepCachedPro) it.proExpiresAt else null,
                    isLifetimePro = if (keepCachedPro) it.isLifetimePro else false,
                    managementURL = if (keepCachedPro) it.managementURL else null,
                    purchasesConfigured = purchasesAllowed && Purchases.isConfigured,
                )
            }
        } else {
            mutable.update {
                it.copy(
                    email = user?.email.orEmpty(),
                    name = user?.displayName ?: user?.email.orEmpty(),
                    emailVerified = user?.isEmailVerified == true,
                    providers = providers,
                    verified = verified,
                )
            }
        }
        identityJob = scope.launch {
            if (user != null && verified) {
                val uid = user.uid
                purchaseLock.withLock {
                    if (generation != stamp) return@withLock
                    purchaseCheckFailedStamp = -1L
                    purchaseCheckError = null
                    try {
                        val checked = ensurePurchaseIdentityLocked(uid, stamp, fallbackToCache = true)
                        if (checked && same(uid, stamp)) {
                            purchaseCheckConfirmedUID = uid
                        }
                    } catch (e: Exception) {
                        if (generation == stamp) {
                            purchaseCheckConfirmedUID = null
                            purchaseCheckFailedStamp = stamp
                            purchaseCheckError = message(errorMessageRes(e))
                        }
                    }
                }
                // Load optional Firestore goal & starter anchor best-effort outside purchaseLock and error surface,
                // bounded by a short timeout so offline outages never stall login while online reads stay deterministic.
                val profile = withTimeoutOrNull(4_000L) {
                    runCatching {
                        db?.collection("users")?.document(uid)?.get(Source.SERVER)?.await()
                    }.getOrNull()
                }
                if (profile != null && same(uid, stamp)) {
                    val remoteGoal = profile.getString("goal")?.takeIf(AccountIdentity.goals::contains)
                    val remoteStarter = runCatching { profile.getLong("starterStartedAt") }.getOrNull()
                    val mergedStarter = StarterAccess.mergeRemoteStart(context, remoteStarter)
                    mutable.update { it.copy(savedGoal = remoteGoal ?: it.savedGoal) }
                    if (remoteStarter == null || mergedStarter < remoteStarter) {
                        val goalToWrite = remoteGoal ?: OnboardingProfile.goal(context)
                        withTimeoutOrNull(4_000L) {
                            runCatching {
                                db?.collection("users")?.document(uid)?.set(
                                    mapOf(
                                        "goal" to goalToWrite,
                                        "starterStartedAt" to mergedStarter,
                                        "updatedAt" to FieldValue.serverTimestamp(),
                                    ),
                                    SetOptions.merge(),
                                )?.await()
                            }
                        }
                    }
                }
            } else {
                purchaseCheckConfirmedUID = null
                purchaseCheckFailedStamp = -1L
                purchaseCheckError = null
                purchaseLock.withLock {
                    if (generation != stamp) return@withLock
                    try {
                        if (purchasesAllowed && Purchases.isConfigured && !Purchases.sharedInstance.isAnonymous) {
                            Purchases.sharedInstance.updatedCustomerInfoListener = null
                            Purchases.sharedInstance.awaitLogOut()
                        }
                    } catch (_: Exception) { }
                }
            }
        }
    }

    private suspend fun ensurePurchaseIdentityLocked(uid: String, stamp: Long, fallbackToCache: Boolean): Boolean {
        if (!purchasesAllowed || !BuildConfig.REVENUECAT_PUBLIC_KEY.startsWith("goog_")) return false
        if (!Purchases.isConfigured) {
            Purchases.configure(
                PurchasesConfiguration.Builder(context, BuildConfig.REVENUECAT_PUBLIC_KEY)
                    .appUserID(uid)
                    .entitlementVerificationMode(EntitlementVerificationMode.INFORMATIONAL)
                    .build(),
            )
        }
        if (!same(uid, stamp)) return false
        mutable.update { it.copy(purchasesConfigured = true) }
        val info = try {
            if (purchaseUID == uid && Purchases.sharedInstance.appUserID == uid) {
                Purchases.sharedInstance.awaitCustomerInfo(CacheFetchPolicy.FETCH_CURRENT)
            } else {
                Purchases.sharedInstance.awaitLogIn(uid).customerInfo
            }
        } catch (e: Exception) {
            if (fallbackToCache && same(uid, stamp) && Purchases.sharedInstance.appUserID == uid) {
                val cached = runCatching {
                    Purchases.sharedInstance.awaitCustomerInfo(CacheFetchPolicy.CACHE_ONLY)
                }.getOrNull()
                if (cached != null) {
                    purchaseUID = uid
                    applyInfo(cached, uid, stamp)
                    Purchases.sharedInstance.updatedCustomerInfoListener =
                        com.revenuecat.purchases.interfaces.UpdatedCustomerInfoListener { refresh(silent = true) }
                    return true
                }
            }
            throw e
        }
        if (!same(uid, stamp)) return false
        purchaseUID = uid
        applyInfo(info, uid, stamp)
        // Listener events are only invalidations: their buffered value can belong to an old identity.
        Purchases.sharedInstance.updatedCustomerInfoListener =
            com.revenuecat.purchases.interfaces.UpdatedCustomerInfoListener { refresh(silent = true) }
        return true
    }

    @StringRes
    private fun errorMessageRes(e: Exception): Int = when (e) {
        is LocalizedAccountException -> e.resId
        is PurchasesException -> when (e.code) {
            PurchasesErrorCode.NetworkError -> R.string.account_error_network
            PurchasesErrorCode.StoreProblemError,
            PurchasesErrorCode.UnexpectedBackendResponseError,
            PurchasesErrorCode.UnknownBackendError -> R.string.account_error_store
            PurchasesErrorCode.PurchaseNotAllowedError,
            PurchasesErrorCode.IneligibleError,
            PurchasesErrorCode.InsufficientPermissionsError -> R.string.account_error_purchase_not_allowed
            PurchasesErrorCode.ProductAlreadyPurchasedError,
            PurchasesErrorCode.ReceiptAlreadyInUseError -> R.string.account_error_already_purchased
            else -> R.string.account_unavailable
        }
        is FirebaseNetworkException -> R.string.account_error_network
        is FirebaseTooManyRequestsException -> R.string.account_error_too_many_requests
        is FirebaseAuthUserCollisionException -> R.string.account_collision
        is FirebaseAuthInvalidCredentialsException -> R.string.account_error_invalid_credentials
        is FirebaseAuthInvalidUserException -> R.string.account_error_user_not_found
        is FirebaseAuthRecentLoginRequiredException -> R.string.account_error_recent_login
        is FirebaseAuthWeakPasswordException -> R.string.account_invalid_password
        is FirebaseAuthEmailException -> R.string.account_invalid_email
        is FirebaseAuthException -> when (e.errorCode) {
            "ERROR_INVALID_EMAIL" -> R.string.account_invalid_email
            "ERROR_WRONG_PASSWORD", "ERROR_INVALID_CREDENTIAL" -> R.string.account_error_invalid_credentials
            "ERROR_USER_NOT_FOUND", "ERROR_USER_DISABLED" -> R.string.account_error_user_not_found
            "ERROR_EMAIL_ALREADY_IN_USE", "ERROR_ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL",
            "ERROR_CREDENTIAL_ALREADY_IN_USE" -> R.string.account_collision
            "ERROR_REQUIRES_RECENT_LOGIN" -> R.string.account_error_recent_login
            "ERROR_TOO_MANY_REQUESTS" -> R.string.account_error_too_many_requests
            "ERROR_NETWORK_REQUEST_FAILED" -> R.string.account_error_network
            else -> R.string.account_identity_error
        }
        is FirebaseFirestoreException -> when (e.code) {
            FirebaseFirestoreException.Code.UNAVAILABLE,
            FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> R.string.account_error_network
            else -> R.string.account_unavailable
        }
        is NoCredentialException -> R.string.account_google_credential_missing
        is GetCredentialException -> {
            val detail = "${e.type} ${e.message.orEmpty()}".lowercase()
            when {
                "network" in detail || "timeout" in detail || "connect" in detail -> R.string.account_error_network
                "no_credential" in detail -> R.string.account_google_credential_missing
                else -> R.string.account_identity_error
            }
        }
        is GoogleIdTokenParsingException -> R.string.account_identity_error
        is IOException -> R.string.account_error_network
        else -> R.string.account_unavailable
    }

    private fun report(e: Exception) {
        if (e is CancellationException || e is GetCredentialCancellationException ||
            (e is FirebaseAuthException && e.errorCode == "ERROR_WEB_CONTEXT_CANCELED")) return
        if (e is PurchasesTransactionException && e.userCancelled) { notice(R.string.account_purchase_cancelled); return }
        if (e is PurchasesException && e.code == PurchasesErrorCode.PurchaseCancelledError) { notice(R.string.account_purchase_cancelled); return }
        if (e is PurchasesException && e.code == PurchasesErrorCode.PaymentPendingError) { notice(R.string.account_purchase_pending); return }
        mutable.update { it.copy(error = message(errorMessageRes(e))) }
    }

    private fun action(block: suspend () -> Unit) {
        if (!state.value.configured || state.value.busy) return
        mutable.update { it.copy(busy = true, error = null, notice = null) }
        scope.launch {
            try { auth?.useAppLanguage(); block() }
            catch (e: Exception) { report(e) }
            finally { mutable.update { it.copy(busy = false) } }
        }
    }

    private fun authAction(
        recordSignInOutcome: Boolean = false,
        onSuccess: (() -> Unit)? = null,
        block: suspend () -> Unit,
    ) {
        if (!state.value.configured || state.value.busy) return
        mutable.update { it.copy(busy = true, error = null, notice = null, lastAuthOutcome = if (recordSignInOutcome) null else it.lastAuthOutcome) }
        scope.launch {
            var succeeded = true
            try {
                auth?.useAppLanguage()
                try { block() } finally { identityChanged(force = true); identityJob?.join() }
            } catch (e: Exception) {
                succeeded = false
                report(e)
            } finally {
                val outcome = if (recordSignInOutcome) {
                    val user = auth?.currentUser
                    val outcomeEmail = user?.email.orEmpty().ifBlank { user?.displayName.orEmpty() }
                    val errorMsg = if (!succeeded) state.value.error else null
                    val checkFailed = succeeded && user != null && state.value.verified &&
                        !hasProAccess && purchaseCheckFailedStamp == generation && purchaseCheckError != null
                    AccountIdentity.classifyAuthOutcome(
                        signedIn = user != null,
                        verified = state.value.verified,
                        hasPro = hasProAccess,
                        email = outcomeEmail,
                        error = errorMsg,
                        purchaseCheckFailed = checkFailed,
                        purchaseCheckError = if (checkFailed) purchaseCheckError else null,
                    )
                } else {
                    state.value.lastAuthOutcome
                }
                val outcomeNotice = when (outcome?.kind) {
                    AuthOutcomeKind.PRO_RESTORED -> if (recordSignInOutcome) message(R.string.account_pro_restored) else null
                    AuthOutcomeKind.SIGNED_IN_NO_PRO -> if (recordSignInOutcome) {
                        context.getString(R.string.account_signed_in_no_pro, outcome.email)
                    } else null
                    AuthOutcomeKind.CHECK_FAILED -> null
                    else -> null
                }
                mutable.update {
                    it.copy(
                        busy = false,
                        lastAuthOutcome = outcome,
                        notice = outcomeNotice ?: it.notice,
                    )
                }
            }
            if (succeeded) {
                onSuccess?.invoke()
                if (auth?.currentUser != null && state.value.verified) {
                    loadOfferings(silent = true)
                }
            }
        }
    }

    fun clearAuthOutcome() {
        mutable.update { it.copy(lastAuthOutcome = null) }
    }

    /** Retries RevenueCat entitlement verification after a CHECK_FAILED login outcome. */
    fun retryProCheck() = action {
        val user = auth?.currentUser ?: return@action
        if (!state.value.verified) return@action
        val stamp = generation
        val emailLabel = user.email.orEmpty().ifBlank { user.displayName.orEmpty() }
        var failedMsg: String? = null
        purchaseLock.withLock {
            if (!same(user.uid, stamp)) return@withLock
            try {
                if (currentPurchaseUID() == null) {
                    ensurePurchaseIdentityLocked(user.uid, stamp, fallbackToCache = false)
                } else {
                    applyInfo(Purchases.sharedInstance.awaitCustomerInfo(CacheFetchPolicy.FETCH_CURRENT), user.uid, stamp)
                }
                purchaseCheckConfirmedUID = user.uid
                purchaseCheckFailedStamp = -1L
                purchaseCheckError = null
            } catch (e: Exception) {
                purchaseCheckConfirmedUID = null
                purchaseCheckFailedStamp = stamp
                failedMsg = message(errorMessageRes(e))
                purchaseCheckError = failedMsg
            }
        }
        val outcome = AccountIdentity.classifyAuthOutcome(
            signedIn = true,
            verified = state.value.verified,
            hasPro = hasProAccess,
            email = emailLabel,
            error = null,
            purchaseCheckFailed = failedMsg != null,
            purchaseCheckError = failedMsg,
        )
        mutable.update {
            it.copy(
                lastAuthOutcome = outcome,
                notice = when (outcome?.kind) {
                    AuthOutcomeKind.PRO_RESTORED -> message(R.string.account_pro_restored)
                    AuthOutcomeKind.SIGNED_IN_NO_PRO -> context.getString(R.string.account_signed_in_no_pro, emailLabel)
                    else -> it.notice
                },
            )
        }
        loadOffersInternal()
    }

    /** Completes an in-flight provider redirect after Android recreates the process. */
    fun checkPendingAuthResult() {
        val firebaseAuth = auth ?: return
        if (!state.value.configured || state.value.busy) return
        val pending = firebaseAuth.pendingAuthResult ?: return
        authAction { pending.await() }
    }

    private fun email(value: String): String = value.trim().also {
        if (it.length > 254 || !android.util.Patterns.EMAIL_ADDRESS.matcher(it).matches()) fail(R.string.account_invalid_email)
    }

    private fun password(value: String) { if (value.length !in 8..4096) fail(R.string.account_invalid_password) }

    fun signIn(email: String, password: String) = authAction(recordSignInOutcome = true) {
        check(auth!!.currentUser == null); if (password.isEmpty()) fail(R.string.account_invalid_password)
        auth.signInWithEmailAndPassword(email(email), password).await()
    }

    fun createAccount(email: String, password: String) = authAction {
        check(auth!!.currentUser == null); password(password)
        auth.createUserWithEmailAndPassword(email(email), password).await().user!!.sendEmailVerification().await()
        notice(R.string.account_verification_sent)
    }

    fun linkEmail(email: String, password: String, onSuccess: (() -> Unit)? = null) = authAction(onSuccess = onSuccess) {
        val user = verifiedUser(); val uid = user.uid; password(password)
        user.linkWithCredential(EmailAuthProvider.getCredential(email(email), password)).await()
        check(auth!!.currentUser?.uid == uid)
        if (!user.isEmailVerified) user.sendEmailVerification().await()
        notice(R.string.account_linked)
    }

    fun sendVerification() = authAction { user().sendEmailVerification().await(); notice(R.string.account_verification_sent) }

    fun reloadVerification() = authAction {
        val user = user(); user.reload().await(); user.getIdToken(true).await()
        notice(if (user.isEmailVerified) R.string.account_verified else R.string.account_verify_required)
    }

    fun resetPassword(email: String) = action {
        try { auth!!.sendPasswordResetEmail(email(email)).await() }
        catch (e: FirebaseAuthException) { if (e.errorCode != "ERROR_USER_NOT_FOUND") throw e }
        notice(R.string.account_reset_sent)
    }

    private suspend fun googleCredential(activity: Activity): AuthCredential {
        if (!googleConfigured) fail(R.string.account_unavailable)
        val option = GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_WEB_CLIENT_ID).build()
        val credential = try {
            CredentialManager.create(activity).getCredential(activity,
                GetCredentialRequest.Builder().addCredentialOption(option).build()).credential
        } catch (_: NoCredentialException) { fail(R.string.account_google_credential_missing) }
        if (credential !is CustomCredential || credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL)
            fail(R.string.account_identity_error)
        return GoogleAuthProvider.getCredential(GoogleIdTokenCredential.createFrom(credential.data).idToken, null)
    }

    fun google(activity: Activity, linking: Boolean = false, deleting: Boolean = false) =
        authAction(recordSignInOutcome = !linking && !deleting) {
        val previous = auth!!.currentUser
        if (linking || deleting) verifiedUser() else check(previous == null)
        val credential = googleCredential(activity)
        check(auth.currentUser?.uid == previous?.uid)
        when {
            deleting -> { check("apple.com" !in state.value.providers); previous!!.reauthenticate(credential).await(); delete(previous) }
            linking -> { previous!!.linkWithCredential(credential).await(); check(auth.currentUser?.uid == previous.uid); notice(R.string.account_linked) }
            else -> auth.signInWithCredential(credential).await()
        }
    }

    fun apple(activity: Activity, linking: Boolean = false, deleting: Boolean = false) =
        authAction(recordSignInOutcome = !linking && !deleting) {
        val previous = auth!!.currentUser
        if (linking) verifiedUser() else if (deleting) user() else check(previous == null)
        val provider = OAuthProvider.newBuilder("apple.com", auth).setScopes(listOf("email", "name")).build()
        val result = when {
            deleting -> previous!!.startActivityForReauthenticateWithProvider(activity, provider).await()
            linking -> previous!!.startActivityForLinkWithProvider(activity, provider).await()
            else -> (auth.pendingAuthResult ?: auth.startActivityForSignInWithProvider(activity, provider)).await()
        }
        if (linking || deleting) check(auth.currentUser?.uid == previous?.uid && result.user?.uid == previous?.uid)
        if (deleting) {
            val token = (result.credential as? OAuthCredential)?.accessToken ?: fail(R.string.account_identity_error)
            auth.revokeAccessToken(token).await(); delete(previous!!)
        } else if (linking) notice(R.string.account_linked)
    }

    fun deleteWithPassword(password: String, onSuccess: (() -> Unit)? = null) = authAction(onSuccess = onSuccess) {
        val user = user(); check("apple.com" !in state.value.providers)
        user.reauthenticate(EmailAuthProvider.getCredential(user.email ?: fail(R.string.account_identity_error), password)).await()
        delete(user)
    }

    private suspend fun delete(user: FirebaseUser) {
        check(auth!!.currentUser?.uid == user.uid)
        db!!.collection("users").document(user.uid).delete().await()
        check(auth.currentUser?.uid == user.uid)
        user.delete().await() // Existing Auth onDelete trigger removes the RevenueCat customer.
        clearCachedEntitlement()
        runCatching { CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest()) }
    }

    fun signOut() = authAction {
        clearCachedEntitlement()
        auth!!.signOut()
        runCatching { CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest()) }
    }

    fun saveGoal(goal: String) = action {
        val payload = goalWritePayload(goal); val uid = verifiedUser().uid; val stamp = generation
        db!!.collection("users").document(uid).set(payload, GOAL_WRITE_OPTIONS).await()
        if (same(uid, stamp)) mutable.update { it.copy(savedGoal = goal) }
    }

    suspend fun submitFeedback(category: String, message: String, contact: String): Int? {
        val clean = FeedbackValidation.sanitize(category, message, contact) ?: return R.string.feedback_message_too_short
        val firestore = db ?: return R.string.feedback_send_failed
        val localeTag = context.resources.configuration.locales[0]?.toLanguageTag().orEmpty().ifBlank { "en" }.take(35)
        val accessTier = when {
            hasProAccessEffective -> "pro"
            isStarterAccessActive -> "starter"
            else -> "expired"
        }
        val payload = hashMapOf<String, Any>(
            "category" to clean.category,
            "message" to clean.message,
            "platform" to "android",
            "appVersion" to "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})".take(40),
            "osVersion" to android.os.Build.VERSION.RELEASE.orEmpty().take(40),
            "locale" to localeTag,
            "accessTier" to accessTier,
            "createdAt" to FieldValue.serverTimestamp(),
        )
        clean.contact?.let { payload["contact"] = it }
        auth?.currentUser?.uid?.let { payload["uid"] = it }
        return try {
            withTimeout(FEEDBACK_TIMEOUT_MS) {
                firestore.collection("userFeedback").add(payload).await()
            }
            FunnelAnalytics.log(context, "feedback_submitted")
            null
        } catch (_: TimeoutCancellationException) {
            R.string.feedback_send_failed
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            R.string.feedback_send_failed
        }
    }

    private fun notice(@StringRes id: Int) { mutable.update { it.copy(notice = message(id)) } }

    private suspend fun reloadUnverifiedEmailIfNeeded(user: FirebaseUser): Boolean {
        val providers = user.providerData.map { it.providerId }.toSet()
        if (AccountIdentity.verified(providers, user.isEmailVerified) || "password" !in providers) return false
        runCatching { user.reload().await() }
        if (!user.isEmailVerified) return false
        runCatching { user.getIdToken(true).await() }
        identityChanged(force = true)
        identityJob?.join()
        return true
    }

    fun refresh(silent: Boolean = false) {
        if (silent) {
            scope.launch {
                identityJob?.join()
                val user = auth?.currentUser ?: return@launch
                if (!state.value.verified) {
                    reloadUnverifiedEmailIfNeeded(user)
                    if (!state.value.verified) return@launch
                }
                val stamp = generation
                purchaseLock.withLock {
                    if (!same(user.uid, stamp)) return@withLock
                    runCatching {
                        if (currentPurchaseUID() == null) {
                            ensurePurchaseIdentityLocked(user.uid, stamp, fallbackToCache = true)
                        } else {
                            applyInfo(Purchases.sharedInstance.awaitCustomerInfo(CacheFetchPolicy.FETCH_CURRENT), user.uid, stamp)
                        }
                    }
                }
            }
            return
        }
        action {
            identityJob?.join()
            val user = auth?.currentUser ?: return@action
            if (!state.value.verified) {
                reloadUnverifiedEmailIfNeeded(user)
                if (!state.value.verified) return@action
            }
            val stamp = generation
            purchaseLock.withLock {
                if (!same(user.uid, stamp)) return@withLock
                if (currentPurchaseUID() == null) {
                    ensurePurchaseIdentityLocked(user.uid, stamp, fallbackToCache = false)
                } else {
                    applyInfo(Purchases.sharedInstance.awaitCustomerInfo(CacheFetchPolicy.FETCH_CURRENT), user.uid, stamp)
                }
            }
            loadOffersInternal()
        }
    }

    /** Prices are public, so this skips the busy flag: the first-run funnel must not wait on, or be dropped by, another action (D-50). */
    fun loadOfferings(silent: Boolean = false): Job = scope.launch {
        identityJob?.join()
        mutable.update { it.copy(offeringsError = null) }
        try {
            loadOffersInternal()
        } catch (e: Exception) {
            if (!silent && e !is CancellationException) {
                mutable.update { it.copy(offeringsError = message(errorMessageRes(e))) }
            }
        }
    }

    /** Purchases is configured without an identity until someone signs in; `logIn` later moves it onto the account (D-50). */
    private suspend fun ensurePurchasesLocked(): Boolean {
        if (!purchasesAllowed || !BuildConfig.REVENUECAT_PUBLIC_KEY.startsWith("goog_")) return false
        return purchaseLock.withLock {
            if (!Purchases.isConfigured) {
                Purchases.configure(
                    PurchasesConfiguration.Builder(context, BuildConfig.REVENUECAT_PUBLIC_KEY)
                        .entitlementVerificationMode(EntitlementVerificationMode.INFORMATIONAL)
                        .build(),
                )
            }
            true
        }
    }

    /** Signed out: prices for display only (no purchase identity). Signed in: the same list, tied to the verified account. */
    private suspend fun loadOffersInternal() {
        if (!offersEnabled || !ensurePurchasesLocked()) return
        offeringsRequests++
        mutable.update { it.copy(loadingOfferings = true) }
        try {
            val uid = currentPurchaseUID(); val stamp = generation
            val offerings = Purchases.sharedInstance.awaitOfferings()
            val plans = offerings[BuildConfig.PRO_OFFERING_ID]?.availablePackages.orEmpty().filter {
                (it.packageType in setOf(PackageType.ANNUAL, PackageType.MONTHLY) && it.product.type == ProductType.SUBS) ||
                    (it.packageType == PackageType.LIFETIME && it.product.type == ProductType.INAPP)
            }
            val current = if (uid != null) same(uid, stamp) else generation == stamp && currentPurchaseUID() == null
            if (current) mutable.update { it.copy(packages = plans, offeringsError = null) }
        } finally {
            offeringsRequests = (offeringsRequests - 1).coerceAtLeast(0)
            mutable.update { it.copy(loadingOfferings = offeringsRequests > 0) }
        }
    }

    fun purchase(activity: Activity, plan: Package) = action {
        identityJob?.join()
        val user = auth?.currentUser?.takeIf { state.value.verified } ?: fail(R.string.account_verify_required)
        val stamp = generation
        check(offersEnabled && !hasProAccess && state.value.packages.any { it === plan })
        purchaseLock.withLock {
            if (currentPurchaseUID() == null) {
                ensurePurchaseIdentityLocked(user.uid, stamp, fallbackToCache = false)
            }
            val uid = currentPurchaseUID() ?: fail(R.string.account_unavailable)
            if (hasProAccess) return@withLock
            check(same(uid, stamp))
            applyInfo(Purchases.sharedInstance.awaitPurchase(PurchaseParams.Builder(activity, plan).build()).customerInfo, uid, stamp)
        }
    }

    fun restorePurchases() = action {
        identityJob?.join()
        val user = auth?.currentUser?.takeIf { state.value.verified } ?: fail(R.string.account_verify_required)
        val stamp = generation
        purchaseLock.withLock {
            if (currentPurchaseUID() == null) {
                ensurePurchaseIdentityLocked(user.uid, stamp, fallbackToCache = false)
            }
            val uid = currentPurchaseUID() ?: fail(R.string.account_unavailable)
            check(same(uid, stamp))
            applyInfo(Purchases.sharedInstance.awaitRestore(), uid, stamp)
        }
        if (same(user.uid, stamp)) notice(if (hasProAccess) R.string.account_pro_active else R.string.account_no_purchase)
    }

    private fun applyInfo(info: CustomerInfo, uid: String, stamp: Long) {
        if (!same(uid, stamp) || currentPurchaseUID() != uid) return
        val entitlement = info.entitlements.active[BuildConfig.PRO_ENTITLEMENT_ID]
        entitlementUID = uid
        cachedEntitlementUID = null
        val active = AccountIdentity.entitlementActive(
            verificationFailed = info.entitlements.verification == VerificationResult.FAILED,
            hasEntitlement = entitlement != null,
            isDebug = BuildConfig.DEBUG,
            isSandbox = entitlement?.isSandbox == true,
            isPlayStore = entitlement?.store == Store.PLAY_STORE,
        )
        val expires = entitlement?.expirationDate?.time
        val proActive = AccountIdentity.proAccess(uid, uid, active, expires, System.currentTimeMillis())
        val isLifetime = proActive && entitlement != null && AccountIdentity.isLifetimeEntitlement(
            expirationDateMillis = expires,
            isPromotional = entitlement.store == Store.PROMOTIONAL,
            productIdentifier = entitlement.productIdentifier,
        )
        val managementUrl = info.managementURL?.toString()?.takeIf(::https)
        writeCachedEntitlement(uid, proActive, expires, isLifetime, managementUrl)
        mutable.update {
            it.copy(
                pro = proActive,
                proExpiresAt = expires,
                isLifetimePro = isLifetime,
                managementURL = managementUrl,
            )
        }
        expiryJob?.cancel()
        if (proActive && expires != null) expiryJob = scope.launch {
            delay((expires - System.currentTimeMillis()).coerceAtLeast(0))
            if (same(uid, stamp)) {
                clearCachedEntitlement()
                mutable.update { it.copy(pro = false, isLifetimePro = false) }
                refresh(silent = true)
            }
        }
    }

    fun manageSubscription(activity: Activity) {
        activity.openExternalUrl(state.value.managementURL ?: "https://play.google.com/store/account/subscriptions")
    }

    fun close() {
        auth?.removeAuthStateListener(listener)
        if (purchasesAllowed && Purchases.isConfigured) Purchases.sharedInstance.updatedCustomerInfoListener = null
        scope.cancel()
    }

    companion object {
        const val FEEDBACK_TIMEOUT_MS = 12_000L
        internal val GOAL_WRITE_OPTIONS: SetOptions = SetOptions.merge()
        private const val ENTITLEMENT_CACHE_PREFS = "account_entitlement_cache"
        private const val KEY_CACHE_UID = "uid"
        private const val KEY_CACHE_PRO = "pro"
        private const val KEY_CACHE_EXPIRES = "pro_expires_at"
        private const val KEY_CACHE_LIFETIME = "is_lifetime_pro"
        private const val KEY_CACHE_MANAGEMENT_URL = "management_url"
        private const val NO_EXPIRY_SENTINEL = -1L

        internal fun goalWritePayload(goal: String): Map<String, Any> {
            require(goal in AccountIdentity.goals)
            return mapOf("goal" to goal, "updatedAt" to FieldValue.serverTimestamp())
        }

        fun https(value: String) = runCatching { value.toUri().let { it.scheme == "https" && !it.host.isNullOrBlank() } }.getOrDefault(false)
    }
}
