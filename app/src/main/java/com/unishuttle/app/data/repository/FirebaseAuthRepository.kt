package com.unishuttle.app.data.repository

import android.content.Context
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.unishuttle.app.data.remote.BackendClient
import com.unishuttle.app.data.remote.BackendException
import com.unishuttle.app.domain.model.AppUser
import com.unishuttle.app.domain.model.UserRole
import com.unishuttle.app.domain.repository.AuthRepository
import com.unishuttle.app.domain.repository.AuthState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FirebaseAuthRepository @Inject constructor(
    @ApplicationContext appContext: Context,
    private val auth: FirebaseAuth,
    private val firestore: FirebaseFirestore,
    private val backendClient: BackendClient,
) : AuthRepository {

    private val usersRef = firestore.collection("users")

    // Suppresses intermediate AuthStateListener emissions while signInWithGoogle()
    // validates role/domain and creates initial student profiles, preventing races
    // (ProfileUnavailable on first sign-in or wrong-role flashes/errors).
    private val signInDepth = AtomicInteger(0)

    // Incremented whenever a new sign-in, reload, abort, or logout supersedes older
    // in-flight AuthStateListener reads so stale callbacks cannot overwrite state.
    private val sessionEpoch = AtomicLong(0)

    // Updated synchronously before signInDepth decrements so trailing AuthStateListener
    // callbacks for an already-verified UID do not redundantly re-fetch or re-validate.
    private val lastVerifiedUid = AtomicReference<String?>(null)

    // Holds the resolved state during the narrow window between publishState() and
    // signInDepth decrementing, so a collector attaching mid-teardown does not stall.
    private val lastResolvedDuringSignIn = AtomicReference<AuthState?>(null)

    // Publishes the final resolved auth state after suppressed sign-in / retry flows
    // so every authState collector (including the root nav guard) updates immediately.
    private val authStateUpdates = MutableSharedFlow<AuthState>(extraBufferCapacity = 16)

    // clearCredentialState() works with the application context; only the account
    // picker (getCredential) needs an Activity, so that call stays in the ViewModel.
    private val credentialManager = CredentialManager.create(appContext)

    // ── Reactive auth state ──────────────────────────────────────────────────

    override val authState: Flow<AuthState> = callbackFlow {
        val updatesJob = launch(start = CoroutineStart.UNDISPATCHED) {
            authStateUpdates.collect { state ->
                trySend(state)
            }
        }
        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            if (signInDepth.get() > 0) {
                lastResolvedDuringSignIn.get()?.let { trySend(it) }
                return@AuthStateListener
            }
            val firebaseUser = firebaseAuth.currentUser
            if (firebaseUser == null) {
                lastVerifiedUid.set(null)
                trySend(AuthState.SignedOut)
            } else {
                if (firebaseUser.uid == lastVerifiedUid.get()) return@AuthStateListener
                val epoch = sessionEpoch.get()
                launch {
                    val resolved = try {
                        usersRef.document(firebaseUser.uid).get().await().toAppUser(firebaseUser.uid)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (isStaleListener(epoch, firebaseUser.uid)) return@launch
                    if (resolved == null) {
                        lastVerifiedUid.set(null)
                        trySend(AuthState.ProfileUnavailable(PROFILE_LOAD_MESSAGE, canRetry = true))
                    } else {
                        try {
                            validateDriverAssignment(firebaseUser, resolved)
                            if (isStaleListener(epoch, firebaseUser.uid)) return@launch
                            lastVerifiedUid.set(resolved.uid)
                            trySend(AuthState.SignedIn(resolved))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (error: ProfileUnavailableException) {
                            if (isStaleListener(epoch, firebaseUser.uid)) return@launch
                            lastVerifiedUid.set(null)
                            trySend(
                                AuthState.ProfileUnavailable(
                                    message = error.message ?: PROFILE_LOAD_MESSAGE,
                                    canRetry = true,
                                ),
                            )
                        } catch (error: Exception) {
                            if (isStaleListener(epoch, firebaseUser.uid)) return@launch
                            lastVerifiedUid.set(null)
                            sessionEpoch.incrementAndGet()
                            abortSession()
                            trySend(
                                AuthState.ProfileUnavailable(
                                    message = error.message ?: DRIVER_ASSIGNMENT_MESSAGE,
                                    canRetry = false,
                                ),
                            )
                        }
                    }
                }
            }
        }
        auth.addAuthStateListener(listener)
        awaitClose {
            updatesJob.cancel()
            auth.removeAuthStateListener(listener)
        }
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
    ): Result<AppUser> {
        if (signInDepth.getAndIncrement() == 0) {
            lastResolvedDuringSignIn.set(null)
        }
        sessionEpoch.incrementAndGet()
        lastVerifiedUid.set(null)
        return try {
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
                abortSignIn()
                throw DomainRestrictionException(CAMPUS_ACCOUNT_MESSAGE)
            }

            // 3. The Google account email must be verified
            if (!firebaseUser.isEmailVerified) {
                abortSignIn()
                throw EmailNotVerifiedException(EMAIL_NOT_VERIFIED_MESSAGE)
            }

            // 4. The Firestore document is the source of truth for the role
            val docRef = usersRef.document(firebaseUser.uid)
            val snapshot = try {
                docRef.get().await()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                abortSignIn()
                throw ProfileUnavailableException(PROFILE_LOAD_MESSAGE)
            }

            val resolvedUser = if (snapshot.exists()) {
                // Reject sign-in if the account's stored server role does not match the selected login tab.
                // Never allow the client toggle to elevate or override the server-owned role.
                val profile = try {
                    snapshot.toAppUser(firebaseUser.uid)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } ?: run {
                    abortSignIn()
                    throw ProfileUnavailableException(PROFILE_LOAD_MESSAGE)
                }
                if (profile.role != role) {
                    abortSignIn()
                    val actualRole = when (profile.role) {
                        UserRole.STUDENT -> "Student"
                        UserRole.DRIVER -> "Driver"
                        UserRole.ADMIN -> "Admin"
                    }
                    throw RoleMismatchException("This account is registered as $actualRole. Select $actualRole to sign in.")
                }
                if (profile.role == UserRole.DRIVER) {
                    try {
                        validateDriverAssignment(firebaseUser, profile)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        abortSignIn()
                        throw e
                    }
                }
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
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    abortSignIn()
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
                abortSignIn()
                when (role) {
                    UserRole.DRIVER -> throw DriverAssignmentUnavailableException(DRIVER_ASSIGNMENT_MESSAGE)
                    UserRole.ADMIN -> throw Exception("Admin accounts must be provisioned by an administrator.")
                    UserRole.STUDENT -> error("Student profile creation was unexpectedly skipped.")
                }
            }
            publishState(AuthState.SignedIn(resolvedUser))
            Result.success(resolvedUser)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            if (signInDepth.decrementAndGet() == 0) {
                val resolved = lastResolvedDuringSignIn.getAndSet(null)
                if (resolved == null && auth.currentUser == null) {
                    authStateUpdates.tryEmit(AuthState.SignedOut)
                }
            }
        }
    }

    // ── Profile retry ────────────────────────────────────────────────────────

    override suspend fun reloadProfile(): Result<AppUser> {
        val firebaseUser = auth.currentUser
            ?: return Result.failure(SessionExpiredException(PROFILE_LOAD_MESSAGE))
        val epoch = sessionEpoch.incrementAndGet()
        return try {
            val snapshot = try {
                usersRef.document(firebaseUser.uid).get().await()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                throw ProfileUnavailableException(PROFILE_LOAD_MESSAGE)
            }
            val profile = snapshot.toAppUser(firebaseUser.uid)
                ?: throw ProfileUnavailableException(PROFILE_LOAD_MESSAGE)
            validateDriverAssignment(firebaseUser, profile)
            if (epoch != sessionEpoch.get() || auth.currentUser?.uid != firebaseUser.uid) {
                throw SessionExpiredException(PROFILE_LOAD_MESSAGE)
            }
            publishState(AuthState.SignedIn(profile))
            Result.success(profile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (epoch == sessionEpoch.get() && auth.currentUser?.uid == firebaseUser.uid) {
                lastVerifiedUid.set(null)
            }
            Result.failure(e)
        }
    }

    // ── Sign Out ─────────────────────────────────────────────────────────────

    override suspend fun logout() {
        sessionEpoch.incrementAndGet()
        lastVerifiedUid.set(null)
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

    private fun isStaleListener(epoch: Long, uid: String): Boolean =
        signInDepth.get() > 0 || epoch != sessionEpoch.get() || auth.currentUser?.uid != uid

    private fun publishState(state: AuthState) {
        when (state) {
            is AuthState.SignedIn -> lastVerifiedUid.set(state.user.uid)
            AuthState.SignedOut,
            is AuthState.ProfileUnavailable,
            -> lastVerifiedUid.set(null)
        }
        sessionEpoch.incrementAndGet()
        if (signInDepth.get() > 0) {
            lastResolvedDuringSignIn.set(state)
        }
        authStateUpdates.tryEmit(state)
    }

    /** Kills the just-created session, clears credentials, and notifies authState listeners. */
    private suspend fun abortSignIn() {
        sessionEpoch.incrementAndGet()
        lastVerifiedUid.set(null)
        abortSession()
        publishState(AuthState.SignedOut)
    }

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
        val tokenResult = try {
            firebaseUser.getIdToken(true).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseNetworkException) {
            throw ProfileUnavailableException(PROFILE_LOAD_MESSAGE)
        } catch (e: IOException) {
            throw ProfileUnavailableException(PROFILE_LOAD_MESSAGE)
        }
        val claims = tokenResult.claims
        if (claims["role"] != "driver" || claims["shuttleId"] != profile.shuttleId) {
            throw DriverAssignmentUnavailableException(DRIVER_REFRESH_MESSAGE)
        }
        val idToken = tokenResult.token
            ?: throw DriverAssignmentUnavailableException(DRIVER_ASSIGNMENT_MESSAGE)
        try {
            backendClient.call("validateMyDriverAssignment", idToken = idToken)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw classifyDriverValidationError(e)
        }
    }

    companion object {
        internal fun classifyDriverValidationError(error: Exception): Exception = when (error) {
            is IOException,
            is FirebaseNetworkException,
            -> ProfileUnavailableException(PROFILE_LOAD_MESSAGE)
            is BackendException -> when (error.status) {
                "FAILED_PRECONDITION",
                "PERMISSION_DENIED",
                "UNAUTHENTICATED",
                "NOT_FOUND",
                -> DriverAssignmentUnavailableException(DRIVER_ASSIGNMENT_MESSAGE)
                else -> ProfileUnavailableException(PROFILE_LOAD_MESSAGE)
            }
            else -> DriverAssignmentUnavailableException(DRIVER_ASSIGNMENT_MESSAGE)
        }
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

/** Thrown when the account's stored role does not match the role selected on the login screen. */
class RoleMismatchException(message: String) : Exception(message)

/** Thrown when the Firestore profile cannot be read or written. */
open class ProfileUnavailableException(message: String) : Exception(message)

/** Thrown when reloading a profile fails because no active Firebase session remains. */
class SessionExpiredException(message: String) : ProfileUnavailableException(message)
