package com.example.capabilities.swarm

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.example.R
import com.google.android.gms.tasks.Task
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val AUTH_TAG = "SwarmGoogleAuth"

data class SwarmFirebaseUserSnapshot(
    val signedIn: Boolean = false,
    val uid: String = "",
    val label: String = "",
)

/** Unwrap ContextWrapper (e.g., Compose ModalBottomSheet / AlertDialog ContextThemeWrapper) to host Activity. */
tailrec fun Context?.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { result ->
        if (cont.isActive) cont.resume(result)
    }
    addOnFailureListener { error ->
        if (cont.isActive) cont.resumeWithException(error)
    }
    addOnCanceledListener {
        if (cont.isActive) cont.cancel()
    }
}

/**
 * Gestor de autenticación con Google vía Jetpack Credential Manager y Firebase Auth.
 * Solo usa `GetSignInWithGoogleOption` / `GetGoogleIdOption` (sin auth anónima ni email/password).
 */
class SwarmGoogleAuthManager(context: Context) {

    private val appContext = context.applicationContext
    private val _userState = MutableStateFlow(SwarmFirebaseUserSnapshot())
    val userState: StateFlow<SwarmFirebaseUserSnapshot> = _userState.asStateFlow()

    private var authListener: FirebaseAuth.AuthStateListener? = null

    init {
        attachListenerIfReady()
    }

    private fun firebaseAuthOrNull(): FirebaseAuth? =
        if (FirebaseApp.getApps(appContext).isNotEmpty()) {
            runCatching { Firebase.auth }.getOrNull()
        } else {
            null
        }

    fun attachListenerIfReady() {
        val auth = firebaseAuthOrNull() ?: return
        _userState.value = snapshotFor(auth.currentUser)
        if (authListener == null) {
            val listener = FirebaseAuth.AuthStateListener { fa ->
                _userState.value = snapshotFor(fa.currentUser)
            }
            auth.addAuthStateListener(listener)
            authListener = listener
        }
    }

    fun currentUidOrNull(): String? = firebaseAuthOrNull()?.currentUser?.uid?.takeIf { it.isNotBlank() }

    private fun snapshotFor(user: FirebaseUser?): SwarmFirebaseUserSnapshot {
        if (user == null) return SwarmFirebaseUserSnapshot()
        val label = user.email?.takeIf { it.isNotBlank() }
            ?: user.displayName?.takeIf { it.isNotBlank() }
            ?: "Cuenta Google (${user.uid.take(8)}…)"
        return SwarmFirebaseUserSnapshot(
            signedIn = true,
            uid = user.uid,
            label = label,
        )
    }

    /** Intento silencioso con cuentas autorizadas en el dispositivo (`GetGoogleIdOption`). */
    fun attemptAutoSignIn(
        context: Context,
        scope: CoroutineScope,
        onAuthSuccess: () -> Unit = {},
        onUnauthenticated: () -> Unit = {},
    ) {
        val auth = firebaseAuthOrNull() ?: run {
            onUnauthenticated()
            return
        }
        if (auth.currentUser != null) {
            _userState.value = snapshotFor(auth.currentUser)
            onAuthSuccess()
            return
        }
        val activity = context.findHostActivity() ?: run {
            onUnauthenticated()
            return
        }
        val clientId = try {
            context.getString(R.string.default_web_client_id)
        } catch (_: Exception) {
            onUnauthenticated()
            return
        }
        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(true)
            .setServerClientId(clientId)
            .setAutoSelectEnabled(true)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()
        val credentialManager = CredentialManager.create(context)
        scope.launch {
            try {
                val cred = credentialManager.getCredential(activity, request).credential
                if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                    auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).awaitTask()
                    _userState.value = snapshotFor(auth.currentUser)
                    onAuthSuccess()
                } else {
                    onUnauthenticated()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onUnauthenticated()
            }
        }
    }

    /** Flujo interactivo obligatorio con `GetSignInWithGoogleOption`. */
    fun signInWithGoogle(
        context: Context,
        scope: CoroutineScope,
        onAuthSuccess: () -> Unit = {},
        onAuthCancelled: () -> Unit = {},
        onAuthError: (String) -> Unit = {},
    ) {
        val auth = firebaseAuthOrNull() ?: run {
            onAuthError("Firebase no está inicializado en este dispositivo.")
            return
        }
        val activity = context.findHostActivity() ?: run {
            onAuthError("No pude abrir Google Sign-In sin una Activity activa.")
            return
        }
        val clientId = try {
            context.getString(R.string.default_web_client_id)
        } catch (_: Exception) {
            onAuthError("Falta default_web_client_id en la configuración de Firebase.")
            return
        }
        val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(signInOption)
            .build()
        val credentialManager = CredentialManager.create(context)
        scope.launch {
            try {
                val cred = credentialManager.getCredential(activity, request).credential
                if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                    val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                    auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).awaitTask()
                    _userState.value = snapshotFor(auth.currentUser)
                    onAuthSuccess()
                } else {
                    onAuthError("Tipo de credencial inesperado.")
                }
            } catch (e: GetCredentialCancellationException) {
                Log.w(AUTH_TAG, "Google Sign-In flow cancelled or dismissed: ${e.message}", e)
                onAuthCancelled()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(AUTH_TAG, "Google Sign-In failed", e)
                onAuthError(e.localizedMessage ?: "No pude completar el inicio de sesión con Google.")
            }
        }
    }

    /**
     * Cierra sesión de Firebase Auth de forma segura: detiene listeners antes del signOut,
     * limpia el estado en Credential Manager y ejecuta en `NonCancellable`.
     */
    fun signOut(
        context: Context,
        scope: CoroutineScope,
        beforeSignOut: () -> Unit = {},
        onComplete: () -> Unit = {},
    ) {
        val auth = firebaseAuthOrNull()
        val credentialManager = runCatching { CredentialManager.create(context) }.getOrNull()
        scope.launch {
            withContext(NonCancellable) {
                runCatching { beforeSignOut() }
                try {
                    credentialManager?.clearCredentialState(ClearCredentialStateRequest())
                } catch (e: Exception) {
                    Log.w(AUTH_TAG, "Failed to clear credential state: ${e.message}")
                } finally {
                    runCatching { auth?.signOut() }
                    _userState.value = SwarmFirebaseUserSnapshot()
                    onComplete()
                }
            }
        }
    }

    fun release() {
        val auth = firebaseAuthOrNull()
        authListener?.let { listener -> auth?.removeAuthStateListener(listener) }
        authListener = null
    }
}
