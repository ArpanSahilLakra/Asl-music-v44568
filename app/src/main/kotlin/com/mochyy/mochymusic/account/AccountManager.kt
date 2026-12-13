package com.mochyy.mochymusic.account

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import androidx.datastore.preferences.core.edit
import androidx.work.WorkManager
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.mochyy.mochymusic.BuildConfig
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.constants.AccountModeKey
import com.mochyy.mochymusic.constants.AccountPhotoUrlKey
import com.mochyy.mochymusic.constants.AccountUserIdKey
import com.mochyy.mochymusic.constants.DriveBackupEnabledKey
import com.mochyy.mochymusic.constants.DriveBackupLastErrorKey
import com.mochyy.mochymusic.constants.GoogleAccountEmailKey
import com.mochyy.mochymusic.constants.GoogleAccountNameKey
import com.mochyy.mochymusic.constants.GoogleSignInPromptHandledKey
import com.mochyy.mochymusic.constants.ProfilePicUriKey
import com.mochyy.mochymusic.constants.UsernameKey
import com.mochyy.mochymusic.di.ApplicationScope
import com.mochyy.mochymusic.firebase.CloudSyncRepository
import com.mochyy.mochymusic.utils.dataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

val LocalAccountManager = staticCompositionLocalOf<AccountManager?> { null }

sealed interface AccountState {
    data object Guest : AccountState

    data class SignedIn(
        val googleUserId: String,
        val displayName: String,
        val email: String,
        val photoUrl: String?,
        val firebaseUid: String? = null,
    ) : AccountState
}

sealed interface SignInResult {
    data class Success(val state: AccountState.SignedIn) : SignInResult
    data object Cancelled : SignInResult
    data class Error(val message: String) : SignInResult
}

@Singleton
class AccountManager @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val scope: CoroutineScope,
    private val firebaseAuth: FirebaseAuth,
    private val cloudSyncRepository: CloudSyncRepository,
    private val developerAccountLinkManager: DeveloperAccountLinkManager,
) {
    private val _accountState = MutableStateFlow<AccountState>(AccountState.Guest)
    val accountState: StateFlow<AccountState> = _accountState.asStateFlow()

    private val _firebaseUser = MutableStateFlow<FirebaseUser?>(firebaseAuth.currentUser)
    val firebaseUser: StateFlow<FirebaseUser?> = _firebaseUser.asStateFlow()

    private val _isLoaded = MutableStateFlow(false)
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    private val _isFirstLaunchPromptHandled = MutableStateFlow(true)
    val isFirstLaunchPromptHandled: StateFlow<Boolean> = _isFirstLaunchPromptHandled.asStateFlow()

    /**
     * Kept in memory only — never written to DataStore, SharedPreferences, files, or logs.
     */
    @Volatile
    private var currentIdToken: String? = null

    private val authStateListener = FirebaseAuth.AuthStateListener { auth ->
        val user = auth.currentUser
        _firebaseUser.value = user
        if (user != null) {
            val existing = _accountState.value as? AccountState.SignedIn
            if (existing == null || existing.firebaseUid != user.uid) {
                _accountState.value = AccountState.SignedIn(
                    googleUserId = existing?.googleUserId?.ifBlank { user.uid } ?: user.uid,
                    displayName = existing?.displayName?.ifBlank { user.displayName.orEmpty() }
                        ?: user.displayName.orEmpty(),
                    email = existing?.email?.ifBlank { user.email.orEmpty() }
                        ?: user.email.orEmpty(),
                    photoUrl = existing?.photoUrl ?: user.photoUrl?.toString(),
                    firebaseUid = user.uid,
                )
            }
        } else {
            val existing = _accountState.value as? AccountState.SignedIn
            if (existing != null && existing.firebaseUid != null) {
                _accountState.value = existing.copy(firebaseUid = null)
            }
        }
    }

    val webClientId: String
        get() = resolveDefaultWebClientIdFromResources()
            .takeIf { it.isNotEmpty() }
            ?: BuildConfig.GOOGLE_WEB_CLIENT_ID
                .trim()
                .takeIf { it.isNotEmpty() && !it.startsWith("YOUR_", ignoreCase = true) }
                .orEmpty()

    val isGoogleSignInConfigured: Boolean
        get() = webClientId.isNotEmpty()

    private fun resolveDefaultWebClientIdFromResources(): String {
        val resId = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
        if (resId == 0) return ""
        return runCatching { context.getString(resId).trim() }
            .getOrDefault("")
            .takeIf { it.isNotEmpty() && !it.startsWith("YOUR_", ignoreCase = true) }
            .orEmpty()
    }

    init {
        firebaseAuth.addAuthStateListener(authStateListener)
        scope.launch(Dispatchers.IO) {
            reloadFromDataStore()
        }
    }

    suspend fun reloadFromDataStore() = withContext(Dispatchers.IO) {
        val prefs = runCatching { context.dataStore.data.first() }.getOrNull()
        val currentFbUser = firebaseAuth.currentUser
        _firebaseUser.value = currentFbUser

        if (prefs != null) {
            _isFirstLaunchPromptHandled.value = prefs[GoogleSignInPromptHandledKey] ?: false
            val mode = prefs[AccountModeKey].orEmpty()
            val userId = prefs[AccountUserIdKey].orEmpty()
            val name = prefs[GoogleAccountNameKey].orEmpty()
            val email = prefs[GoogleAccountEmailKey].orEmpty()
            val photo = prefs[AccountPhotoUrlKey]?.takeIf { it.isNotBlank() }
            if (mode == MODE_GOOGLE && (userId.isNotBlank() || currentFbUser != null)) {
                _accountState.value = AccountState.SignedIn(
                    googleUserId = userId.ifBlank { currentFbUser?.uid.orEmpty() },
                    displayName = name.ifBlank { currentFbUser?.displayName.orEmpty() },
                    email = email.ifBlank { currentFbUser?.email.orEmpty() },
                    photoUrl = photo ?: currentFbUser?.photoUrl?.toString(),
                    firebaseUid = currentFbUser?.uid,
                )
            } else if (currentFbUser != null) {
                _accountState.value = AccountState.SignedIn(
                    googleUserId = currentFbUser.uid,
                    displayName = currentFbUser.displayName.orEmpty(),
                    email = currentFbUser.email.orEmpty(),
                    photoUrl = currentFbUser.photoUrl?.toString(),
                    firebaseUid = currentFbUser.uid,
                )
            } else {
                _accountState.value = AccountState.Guest
            }
        } else if (currentFbUser != null) {
            _isFirstLaunchPromptHandled.value = true
            _accountState.value = AccountState.SignedIn(
                googleUserId = currentFbUser.uid,
                displayName = currentFbUser.displayName.orEmpty(),
                email = currentFbUser.email.orEmpty(),
                photoUrl = currentFbUser.photoUrl?.toString(),
                firebaseUid = currentFbUser.uid,
            )
        } else {
            _isFirstLaunchPromptHandled.value = false
            _accountState.value = AccountState.Guest
        }
        _isLoaded.value = true
    }

    fun getInMemoryIdToken(): String? = currentIdToken

    /**
     * Separate silent auto-sign-in request using [GetGoogleIdOption] (returning users only).
     * Never mixed into the same [GetCredentialRequest] as [GetSignInWithGoogleOption].
     */
    suspend fun attemptSilentAutoSignIn(activityContext: Context): Boolean {
        if (firebaseAuth.currentUser != null) return true
        val serverClientId = webClientId
        if (serverClientId.isEmpty()) return false

        val googleIdOption = GetGoogleIdOption.Builder()
            .setServerClientId(serverClientId)
            .setFilterByAuthorizedAccounts(true)
            .setAutoSelectEnabled(true)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()

        val resolvedContext = activityContext.findActivityOrNull() ?: activityContext
        return try {
            val response = CredentialManager.create(resolvedContext)
                .getCredential(request = request, context = resolvedContext)
            val credential = response.credential
            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                val googleCredential = GoogleIdTokenCredential.createFrom(credential.data)
                completeGoogleAndFirebaseSignIn(googleCredential, fromInteractiveSignIn = false) is SignInResult.Success
            } else {
                false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: NoCredentialException) {
            false
        } catch (_: GetCredentialCancellationException) {
            false
        } catch (e: Exception) {
            Log.w("Auth", "Silent Google sign-in skipped: ${e.javaClass.simpleName}")
            false
        }
    }

    /**
     * Interactive sign-in using Credential Manager [GetSignInWithGoogleOption] and Firebase Auth.
     * Requires an Activity context. Never crashes; maps cancel/no-credential/other failures cleanly.
     */
    suspend fun signInWithGoogle(activityContext: Context): SignInResult {
        val serverClientId = webClientId
        if (serverClientId.isEmpty()) {
            return SignInResult.Error(context.getString(R.string.account_not_configured))
        }

        val resolvedContext = activityContext.findActivityOrNull() ?: activityContext
        val credentialManager = CredentialManager.create(resolvedContext)
        val signInOption = GetSignInWithGoogleOption.Builder(serverClientId).build()
        val primaryRequest = GetCredentialRequest.Builder()
            .addCredentialOption(signInOption)
            .build()

        val response: GetCredentialResponse = try {
            credentialManager.getCredential(
                request = primaryRequest,
                context = resolvedContext,
            )
        } catch (e: GetCredentialCancellationException) {
            Log.w("Auth", "Google sign-in cancelled by user", e)
            return SignInResult.Cancelled
        } catch (e: CancellationException) {
            throw e
        } catch (primaryErr: GetCredentialException) {
            Timber.tag(TAG).w("Primary Google sign-in failed (%s), trying fallback option", primaryErr.type)
            // Fallback to GetGoogleIdOption (non-filtered) for devices/Play Services builds
            // where GetSignInWithGoogleOption fails or returns no credentials.
            val fallbackOption = GetGoogleIdOption.Builder()
                .setServerClientId(serverClientId)
                .setFilterByAuthorizedAccounts(false)
                .build()
            val fallbackRequest = GetCredentialRequest.Builder()
                .addCredentialOption(fallbackOption)
                .build()
            try {
                credentialManager.getCredential(
                    request = fallbackRequest,
                    context = resolvedContext,
                )
            } catch (cancelErr: GetCredentialCancellationException) {
                Log.w("Auth", "Google sign-in fallback cancelled by user", cancelErr)
                return SignInResult.Cancelled
            } catch (_: NoCredentialException) {
                return SignInResult.Error(context.getString(R.string.account_sign_in_no_account))
            } catch (fallbackErr: GetCredentialProviderConfigurationException) {
                Timber.tag(TAG).w("Google sign-in provider unavailable: %s", fallbackErr.type)
                return SignInResult.Error(context.getString(R.string.account_sign_in_play_services))
            } catch (fallbackErr: GetCredentialUnsupportedException) {
                Timber.tag(TAG).w("Google sign-in unsupported on device: %s", fallbackErr.type)
                return SignInResult.Error(context.getString(R.string.account_sign_in_play_services))
            } catch (fallbackErr: GetCredentialException) {
                Timber.tag(TAG).w("Google sign-in fallback failed: %s", fallbackErr.type)
                return SignInResult.Error(
                    when (primaryErr) {
                        is NoCredentialException -> context.getString(R.string.account_sign_in_no_account)
                        is GetCredentialProviderConfigurationException,
                        is GetCredentialUnsupportedException,
                        -> context.getString(R.string.account_sign_in_play_services)
                        else -> context.getString(R.string.account_sign_in_failed)
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag(TAG).w("Google sign-in fallback unexpected error: %s", e.javaClass.simpleName)
                return SignInResult.Error(context.getString(R.string.account_sign_in_failed))
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w("Google sign-in unexpected error: %s", e.javaClass.simpleName)
            return SignInResult.Error(context.getString(R.string.account_sign_in_failed))
        }

        val credential = response.credential
        if (credential !is CustomCredential || credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            return SignInResult.Error(context.getString(R.string.account_sign_in_failed))
        }

        val googleCredential = try {
            GoogleIdTokenCredential.createFrom(credential.data)
        } catch (_: GoogleIdTokenParsingException) {
            return SignInResult.Error(context.getString(R.string.account_sign_in_failed))
        }

        return completeGoogleAndFirebaseSignIn(googleCredential, fromInteractiveSignIn = true)
    }

    private suspend fun completeGoogleAndFirebaseSignIn(
        googleCredential: GoogleIdTokenCredential,
        fromInteractiveSignIn: Boolean,
    ): SignInResult {
        val idToken = googleCredential.idToken.trim()
        if (idToken.isEmpty()) {
            return SignInResult.Error(context.getString(R.string.account_sign_in_failed))
        }

        // Authenticate with Firebase Auth using the verified Google ID token.
        val firebaseUser = try {
            val authResult = firebaseAuth
                .signInWithCredential(GoogleAuthProvider.getCredential(idToken, null))
                .await()
            authResult.user
        } catch (e: CancellationException) {
            throw e
        } catch (_: FirebaseNetworkException) {
            return SignInResult.Error(context.getString(R.string.account_sign_in_network_error))
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Firebase Auth signInWithCredential failed")
            return SignInResult.Error(context.getString(R.string.account_sign_in_failed))
        }

        if (firebaseUser == null) {
            return SignInResult.Error(context.getString(R.string.account_sign_in_failed))
        }

        val claims = parseJwtClaimsSafely(idToken)
        val googleUserId = claims?.optString("sub")?.takeIf { it.isNotBlank() }
            ?: firebaseUser.uid
        val email = googleCredential.id.trim().ifBlank {
            firebaseUser.email?.trim().orEmpty().ifBlank {
                claims?.optString("email").orEmpty().trim()
            }
        }
        val displayName = googleCredential.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: firebaseUser.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: claims?.optString("name")?.trim()?.takeIf { it.isNotEmpty() }
            ?: listOfNotNull(
                googleCredential.givenName?.trim()?.takeIf { it.isNotEmpty() },
                googleCredential.familyName?.trim()?.takeIf { it.isNotEmpty() },
            ).joinToString(" ").ifBlank { email.substringBefore('@') }
        val photoUrl = googleCredential.profilePictureUri?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: firebaseUser.photoUrl?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: claims?.optString("picture")?.trim()?.takeIf { it.isNotEmpty() }

        val signedIn = AccountState.SignedIn(
            googleUserId = googleUserId,
            displayName = displayName,
            email = email,
            photoUrl = photoUrl,
            firebaseUid = firebaseUser.uid,
        )

        // Store ID token ONLY in memory; never persist on disk.
        currentIdToken = idToken
        _firebaseUser.value = firebaseUser
        _accountState.value = signedIn
        _isFirstLaunchPromptHandled.value = true

        withContext(Dispatchers.IO) {
            runCatching {
                context.dataStore.edit { prefs ->
                    prefs[AccountModeKey] = MODE_GOOGLE
                    prefs[AccountUserIdKey] = signedIn.googleUserId
                    prefs[GoogleAccountNameKey] = signedIn.displayName
                    prefs[GoogleAccountEmailKey] = signedIn.email
                    if (!signedIn.photoUrl.isNullOrBlank()) {
                        prefs[AccountPhotoUrlKey] = signedIn.photoUrl
                    } else {
                        prefs.remove(AccountPhotoUrlKey)
                    }
                    prefs[GoogleSignInPromptHandledKey] = true

                    // Autofill the app's profile name and avatar; the user can still edit them locally later.
                    if (signedIn.displayName.isNotBlank()) {
                        prefs[UsernameKey] = signedIn.displayName
                    }
                    if (!signedIn.photoUrl.isNullOrBlank()) {
                        prefs[ProfilePicUriKey] = signedIn.photoUrl
                    }
                }
            }
        }

        // Kick off initial two-way Firestore cloud sync in the background.
        scope.launch(Dispatchers.IO) {
            cloudSyncRepository.syncNow()
        }

        // Link Google name and email in Supabase app_users (enabled by default; user can turn off in Settings > Account).
        if (fromInteractiveSignIn) {
            developerAccountLinkManager.onSignedInWithConsent()
        } else {
            developerAccountLinkManager.onSilentSignIn()
        }

        return SignInResult.Success(signedIn)
    }

    /**
     * Signs out to guest mode without deleting any local music, playlists, history, or settings.
     * Runs inside [NonCancellable] so cleanup finishes even if the calling screen unmounts.
     */
    suspend fun signOut(activityOrAppContext: Context = context) = withContext(NonCancellable) {
        val previousState = _accountState.value as? AccountState.SignedIn
        currentIdToken = null

        // Reset Firestore sync UI state before tearing down Firebase Auth.
        cloudSyncRepository.resetStatusOnSignOut()
        _accountState.value = AccountState.Guest
        _firebaseUser.value = null

        runCatching {
            firebaseAuth.signOut()
        }.onFailure { err ->
            Timber.tag(TAG).w(err, "Firebase signOut failed")
        }

        withContext(Dispatchers.IO) {
            runCatching {
                context.dataStore.edit { prefs ->
                    prefs[AccountModeKey] = MODE_GUEST
                    prefs.remove(GoogleAccountNameKey)
                    prefs.remove(GoogleAccountEmailKey)
                    prefs.remove(AccountPhotoUrlKey)
                    prefs.remove(AccountUserIdKey)
                    prefs[DriveBackupEnabledKey] = false
                    prefs.remove(DriveBackupLastErrorKey)
                    // Clear the Google profile photo only if the user hasn't replaced it with a local photo.
                    val currentPic = prefs[ProfilePicUriKey]
                    if (previousState?.photoUrl != null && currentPic == previousState.photoUrl) {
                        prefs.remove(ProfilePicUriKey)
                    }
                }
            }

            // Cancel any scheduled or pending Google Drive backup work.
            runCatching {
                val wm = WorkManager.getInstance(context)
                wm.cancelUniqueWork(DRIVE_PERIODIC_WORK_NAME)
                wm.cancelUniqueWork(DRIVE_IMMEDIATE_WORK_NAME)
            }
        }

        runCatching {
            CredentialManager.create(activityOrAppContext)
                .clearCredentialState(ClearCredentialStateRequest())
        }.onFailure { err ->
            Timber.tag(TAG).d("clearCredentialState skipped: %s", err.javaClass.simpleName)
        }

        // Unlink name & email in Supabase via unlink_account RPC (queues pending-unlink if offline).
        developerAccountLinkManager.onSignedOutOrAccountDeleted()
    }

    private fun Context.findActivityOrNull(): Activity? {
        var current: Context? = this
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return current as? Activity
    }

    private fun parseJwtClaimsSafely(idToken: String): JSONObject? {
        return runCatching {
            val parts = idToken.split('.')
            if (parts.size < 2) return null
            val decoded = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            JSONObject(String(decoded, Charsets.UTF_8))
        }.getOrNull()
    }

    companion object {
        private const val TAG = "AccountManager"
        const val MODE_GUEST = "guest"
        const val MODE_GOOGLE = "google"

        const val DRIVE_PERIODIC_WORK_NAME = "asl_beats_drive_backup_periodic"
        const val DRIVE_IMMEDIATE_WORK_NAME = "asl_beats_drive_backup_immediate"
    }
}
