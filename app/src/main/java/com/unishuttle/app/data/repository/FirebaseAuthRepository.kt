package com.unishuttle.app.data.repository

import android.content.Context
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import com.unishuttle.app.domain.model.AppUser
import com.unishuttle.app.domain.model.UserRole
import com.unishuttle.app.domain.repository.AuthRepository
import com.unishuttle.app.domain.repository.AuthState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FirebaseAuthRepository @Inject constructor(
    @ApplicationContext appContext: Context,
    private val auth: FirebaseAuth,
    private val firestore: FirebaseFirestore,
    private val functions: FirebaseFunctions,
) : AuthRepository {

    private val usersRef = firestore.collection("users")

    // clearCredentialState() works with the application context; only the account
    // picker (getCredential) needs an Activity, so that call stays in the ViewModel.
    private val credentialManager = CredentialManager.create(appContext)

    // ── Reactive auth state ──────────────────────────────────────────────────

    override val authState: Flow<AuthState> = callbackFlow {
        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            val firebaseUser = firebaseAuth.currentUser
            if (firebaseUser == null) {
                trySend(AuthState.SignedOut)
            } else {
                launch {
                    val resolved = runCatching { usersRef.document(firebaseUser.uid).get().await().toAppUser(firebaseUser.uid) }.getOrNull()
                    if (auth.currentUser?.uid != firebaseUser.uid) return@launch
                    if (resolved == null) {
                        trySend(AuthState.ProfileUnavailable(PROFILE_LOAD_MESSAGE))
                    } else {
                        runCatching { validateDriverAssignment(firebaseUser, resolved) }
                            .onSuccess { trySend(AuthState.SignedIn(resolved)) }
                            .onFailure { error ->
                                abortSession()
                                trySend(AuthState.ProfileUnavailable(error.message ?: DRIVER_ASSIGNMENT_MESSAGE))
                            }
                    }
                }
            }
        }
        auth.addAuthStateListener(listener)
        awaitClose { auth.removeAuthStateListener(listener) }
    }

    override suspend fun getCurrentUser(): AppUser? {
        val firebaseUser = auth.currentUser ?: return null
        return runCatching {
            usersRef.document(firebaseUser.uid).get().await().toAppUser(firebaseUser.uid)?.also {
                validateDriverAssignment(firebaseUser, it)
            }
        }.getOrNull()
    }

    // ── Google Sign-In ───────────────────────────────────────────────────────

    override suspend fun signInWithGoogle(
        idToken: String,
        role: UserRole,
    ): Result<AppUser> = runCatching {
        // 1. Exchange the Google ID token for a Firebase session
        val firebaseCredential = GoogleAuthProvider.getCredential(idToken, null)
        val firebaseUser = auth.signInWithCredential(firebaseCredential).await().user
            ?: error("Firebase sign-in returned a null user.")

        val email = firebaseUser.email.orEmpty()

        // 2. Campus domain lock for students (case-insensitive, exact domain).
        // TODO(Blaze): enforce the domain server-side with a Firebase blocking
        //   function once the project is on the Blaze plan, so a modified client
        //   cannot bypass this check.
        if (role == UserRole.STUDENT && !email.endsWith(STUDENT_DOMAIN, ignoreCase = true)) {
            abortSession()
            throw DomainRestrictionException(CAMPUS_ACCOUNT_MESSAGE)
        }

        // 3. The Google account email must be verified
        if (!firebaseUser.isEmailVerified) {
            abortSession()
            throw EmailNotVerifiedException(EMAIL_NOT_VERIFIED_MESSAGE)
        }

        // 4. The Firestore document is the source of truth for the role
        val docRef = usersRef.document(firebaseUser.uid)
        val snapshot = try {
            docRef.get().await()
        } catch (_: Exception) {
            throw ProfileUnavailableException(PROFILE_LOAD_MESSAGE)
        }

        if (snapshot.exists()) {
            // Existing profile: use its stored role, whatever the login toggle said.
            val profile = snapshot.toAppUser(firebaseUser.uid)
                ?: throw ProfileUnavailableException(PROFILE_LOAD_MESSAGE)
            if (profile.role == UserRole.DRIVER) validateDriverAssignment(firebaseUser, profile)
            profile
        } else if (role == UserRole.STUDENT) {
            val profile = mapOf(
                "uid" to firebaseUser.uid,
                "email" to email,
                "displayName" to firebaseUser.displayName.orEmpty(),
                "photoUrl" to (firebaseUser.photoUrl?.toString().orEmpty()),
                // The client must never write any role other than "student".
                "role" to ROLE_STUDENT,
                "createdAt" to FieldValue.serverTimestamp(),
            )
            try {
                docRef.set(profile).await()
            } catch (_: Exception) {
                throw ProfileUnavailableException(PROFILE_LOAD_MESSAGE)
            }
            AppUser(
                uid = firebaseUser.uid,
                email = email,
                displayName = firebaseUser.displayName.orEmpty(),
                role = UserRole.STUDENT,
            )
        } else {
            // Only trusted server-side assignment can create a DRIVER profile or grant access.
            abortSession()
            when (role) {
                UserRole.DRIVER -> throw DriverAssignmentUnavailableException(DRIVER_ASSIGNMENT_MESSAGE)
                UserRole.ADMIN -> throw Exception("Admin accounts must be provisioned by an administrator.")
                UserRole.STUDENT -> error("Student profile creation was unexpectedly skipped.")
            }
        }
    }

    // ── Profile retry ────────────────────────────────────────────────────────

    override suspend fun reloadProfile(): Result<AppUser> = runCatching {
        val firebaseUser = auth.currentUser
            ?: throw ProfileUnavailableException(PROFILE_LOAD_MESSAGE)
        val snapshot = try {
            usersRef.document(firebaseUser.uid).get().await()
        } catch (_: Exception) {
            throw ProfileUnavailableException(PROFILE_LOAD_MESSAGE)
        }
        val profile = snapshot.toAppUser(firebaseUser.uid)
            ?: throw ProfileUnavailableException(PROFILE_LOAD_MESSAGE)
        validateDriverAssignment(firebaseUser, profile)
        profile
    }

    // ── Sign Out ─────────────────────────────────────────────────────────────

    override suspend fun logout() {
        auth.signOut()
        clearCredentialState()
    }

    override suspend fun refreshIdToken(): String? {
        val user = auth.currentUser ?: return null
        return runCatching {
            user.getIdToken(true).await().token
        }.getOrNull()
    }

    // ── Internal helpers ─────────────────────────────────────────────────────

    /** Kills the just-created session and the Credential Manager state with it. */
    private suspend fun abortSession() {
        auth.signOut()
        clearCredentialState()
    }

    private suspend fun clearCredentialState() {
        try {
            credentialManager.clearCredentialState(ClearCredentialStateRequest())
        } catch (_: Exception) {
            // Best-effort: the Firebase session is already gone.
        }
    }

    private fun com.google.firebase.firestore.DocumentSnapshot.toAppUser(uid: String): AppUser? {
        if (!exists()) return null
        return AppUser(
            uid = uid,
            email = getString("email").orEmpty(),
            displayName = getString("displayName").orEmpty(),
            role = UserRole.fromString(getString("role").orEmpty()),
            shuttleId = getString("shuttleId").orEmpty(),
        )
    }

    private suspend fun validateDriverAssignment(firebaseUser: com.google.firebase.auth.FirebaseUser, profile: AppUser) {
        if (profile.role != UserRole.DRIVER) return
        if (profile.shuttleId.isBlank()) throw DriverAssignmentUnavailableException(DRIVER_ASSIGNMENT_MESSAGE)
        val claims = firebaseUser.getIdToken(true).await().claims
        if (claims["role"] != "driver" || claims["shuttleId"] != profile.shuttleId) {
            throw DriverAssignmentUnavailableException(DRIVER_REFRESH_MESSAGE)
        }
        try {
            functions.getHttpsCallable("validateMyDriverAssignment").call().await()
        } catch (_: Exception) {
            throw DriverAssignmentUnavailableException(DRIVER_ASSIGNMENT_MESSAGE)
        }
    }

    companion object {
        const val STUDENT_DOMAIN = "@vitstudent.ac.in"
        const val ROLE_STUDENT = "student"
        const val CAMPUS_ACCOUNT_MESSAGE = "Sign in with your campus account (@vitstudent.ac.in)."
        const val EMAIL_NOT_VERIFIED_MESSAGE = "Your Google account email isn't verified."
        const val DRIVER_NOT_ENABLED_MESSAGE = "Driver accounts aren't set up yet."
        const val DRIVER_ASSIGNMENT_MESSAGE = "Your driver assignment is inactive. Contact an administrator."
        const val DRIVER_REFRESH_MESSAGE = "Your driver assignment changed. Sign in again to refresh access."
        const val PROFILE_LOAD_MESSAGE =
            "Couldn't load your account. Check your connection and try again."
    }
}

/** Thrown when an email fails the per-role domain restriction. */
class DomainRestrictionException(message: String) : Exception(message)

/** Thrown when the Google account email is not verified. */
class EmailNotVerifiedException(message: String) : Exception(message)

/** Thrown when driver sign-in is attempted before Step 3 ships. */
class DriverNotEnabledException(message: String) : Exception(message)

class DriverAssignmentUnavailableException(message: String) : Exception(message)

/** Thrown when the Firestore profile cannot be read or written. */
class ProfileUnavailableException(message: String) : Exception(message)
