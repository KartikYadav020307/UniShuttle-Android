package com.unishuttle.app

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelStore
import com.unishuttle.app.data.repository.ProfileUnavailableException
import com.unishuttle.app.data.repository.SessionExpiredException
import com.unishuttle.app.domain.model.AppUser
import com.unishuttle.app.domain.model.UserRole
import com.unishuttle.app.domain.repository.AuthRepository
import com.unishuttle.app.domain.repository.AuthState
import com.unishuttle.app.presentation.viewmodel.AuthUiState
import com.unishuttle.app.presentation.viewmodel.AuthViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class AuthViewModelTest {

    private lateinit var viewModelStore: ViewModelStore
    private lateinit var fakeRepo: FakeAuthRepository
    private lateinit var viewModel: AuthViewModel

    @Before
    fun setUp() {
        viewModelStore = ViewModelStore()
        fakeRepo = FakeAuthRepository()
        val app = RuntimeEnvironment.getApplication()
        viewModel = AuthViewModel(app, fakeRepo)
        viewModelStore.put("auth", viewModel)
        shadowOf(Looper.getMainLooper()).idle()
        runUntil { viewModel.uiState.value is AuthUiState.Loading }
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
    }

    @Test
    fun `signedIn emissions route every role immediately`() {
        val roles = listOf(UserRole.STUDENT, UserRole.DRIVER, UserRole.ADMIN)
        for (role in roles) {
            val user = AppUser(uid = "uid-${role.name}", email = "u@example.test", displayName = "Test", role = role)
            fakeRepo.emit(AuthState.SignedIn(user))
            runUntil {
                val state = viewModel.uiState.value
                state is AuthUiState.SignedIn && state.role == role && state.user == user
            }
        }
    }

    @Test
    fun `signedOut then signedIn transitions immediately without restart`() {
        fakeRepo.emit(AuthState.SignedOut)
        runUntil { viewModel.uiState.value is AuthUiState.SignedOut }

        val admin = AppUser(uid = "admin-1", email = "admin@example.test", displayName = "Admin", role = UserRole.ADMIN)
        fakeRepo.emit(AuthState.SignedIn(admin))
        runUntil {
            val state = viewModel.uiState.value
            state is AuthUiState.SignedIn && state.role == UserRole.ADMIN && state.user == admin
        }
    }

    @Test
    fun `duplicate signedOut does not wipe active error message`() {
        fakeRepo.emit(AuthState.SignedOut)
        runUntil { viewModel.uiState.value is AuthUiState.SignedOut }

        val mismatch = "This account is registered as Driver. Select Driver to sign in."
        viewModel.setError(mismatch)
        shadowOf(Looper.getMainLooper()).idle()

        // Duplicate SignedOut emitted after abortSession()
        fakeRepo.emit(AuthState.SignedOut)
        shadowOf(Looper.getMainLooper()).idle()

        val state = viewModel.uiState.value as AuthUiState.SignedOut
        assertEquals(mismatch, state.error)
        assertFalse(state.showRetry)
    }

    @Test
    fun `selectRole clears error and showRetry`() {
        fakeRepo.emit(AuthState.ProfileUnavailable("Couldn't load your account."))
        runUntil {
            val state = viewModel.uiState.value
            state is AuthUiState.SignedOut && state.showRetry
        }

        viewModel.selectRole(UserRole.DRIVER)
        shadowOf(Looper.getMainLooper()).idle()

        val state = viewModel.uiState.value as AuthUiState.SignedOut
        assertEquals(UserRole.DRIVER, viewModel.selectedRole.value)
        assertNull(state.error)
        assertFalse(state.showRetry)
    }

    @Test
    fun `retryLoadProfile success transitions to SignedIn`() {
        fakeRepo.emit(AuthState.ProfileUnavailable("Couldn't load your account."))
        runUntil {
            val state = viewModel.uiState.value
            state is AuthUiState.SignedOut && state.showRetry
        }

        val student = AppUser(uid = "stu-1", email = "stu@example.test", displayName = "Student", role = UserRole.STUDENT)
        fakeRepo.nextReloadResult = Result.success(student)
        viewModel.retryLoadProfile()
        runUntil {
            val state = viewModel.uiState.value
            state is AuthUiState.SignedIn && state.role == UserRole.STUDENT && state.user == student
        }
    }

    @Test
    fun `logout from signedIn clears any previous error`() {
        val admin = AppUser(uid = "admin-1", email = "admin@example.test", displayName = "Admin", role = UserRole.ADMIN)
        fakeRepo.emit(AuthState.SignedIn(admin))
        runUntil { viewModel.uiState.value is AuthUiState.SignedIn }

        viewModel.logout()
        runUntil { viewModel.uiState.value is AuthUiState.SignedOut }

        val state = viewModel.uiState.value as AuthUiState.SignedOut
        assertNull(state.error)
        assertFalse(state.showRetry)
    }

    @Test
    fun `two viewModels stay in sync when repository publishes signedIn via authState`() {
        val navGuardStore = ViewModelStore()
        val navGuardVm = AuthViewModel(RuntimeEnvironment.getApplication(), fakeRepo)
        navGuardStore.put("nav", navGuardVm)
        shadowOf(Looper.getMainLooper()).idle()
        try {
            fakeRepo.emit(AuthState.SignedOut)
            runUntil {
                viewModel.uiState.value is AuthUiState.SignedOut &&
                    navGuardVm.uiState.value is AuthUiState.SignedOut
            }

            val driver = AppUser(uid = "drv-1", email = "drv@example.test", displayName = "Driver", role = UserRole.DRIVER, shuttleId = "s-1")
            fakeRepo.emit(AuthState.SignedIn(driver))
            runUntil {
                val navState = navGuardVm.uiState.value
                val loginState = viewModel.uiState.value
                navState is AuthUiState.SignedIn && navState.role == UserRole.DRIVER &&
                    loginState is AuthUiState.SignedIn && loginState.role == UserRole.DRIVER
            }
        } finally {
            navGuardStore.clear()
        }
    }

    @Test
    fun `signOutWithError pins message on next signedOut emission`() {
        val user = AppUser(uid = "u-1", email = "u@example.test", displayName = "User", role = UserRole.ADMIN)
        fakeRepo.emit(AuthState.SignedIn(user))
        runUntil { viewModel.uiState.value is AuthUiState.SignedIn }

        viewModel.signOutWithError("This account type isn't available yet.")
        runUntil {
            val state = viewModel.uiState.value
            state is AuthUiState.SignedOut && state.error == "This account type isn't available yet."
        }

        val state = viewModel.uiState.value as AuthUiState.SignedOut
        assertFalse(state.showRetry)
    }

    @Test
    fun `non-retryable profileUnavailable hides retry and survives trailing signedOut`() {
        val message = "Your driver assignment is inactive. Contact an administrator."
        fakeRepo.emit(AuthState.ProfileUnavailable(message, canRetry = false))
        runUntil {
            val state = viewModel.uiState.value
            state is AuthUiState.SignedOut && state.error == message
        }

        val initial = viewModel.uiState.value as AuthUiState.SignedOut
        assertFalse(initial.showRetry)

        fakeRepo.emit(AuthState.SignedOut)
        shadowOf(Looper.getMainLooper()).idle()

        val afterSignedOut = viewModel.uiState.value as AuthUiState.SignedOut
        assertEquals(message, afterSignedOut.error)
        assertFalse(afterSignedOut.showRetry)
    }

    @Test
    fun `retryLoadProfile with SessionExpiredException clears busy and disables retry`() {
        fakeRepo.emit(AuthState.ProfileUnavailable("Couldn't load your account.", canRetry = true))
        runUntil {
            val state = viewModel.uiState.value
            state is AuthUiState.SignedOut && state.showRetry
        }

        fakeRepo.nextReloadResult = Result.failure(SessionExpiredException("Couldn't load your account."))
        viewModel.retryLoadProfile()
        runUntil {
            val state = viewModel.uiState.value
            state is AuthUiState.SignedOut && !state.isBusy && !state.showRetry
        }
    }

    @Test
    fun `retryLoadProfile with retryable failure clears busy and keeps retry`() {
        fakeRepo.emit(AuthState.ProfileUnavailable("Couldn't load your account.", canRetry = true))
        runUntil {
            val state = viewModel.uiState.value
            state is AuthUiState.SignedOut && state.showRetry
        }

        fakeRepo.nextReloadResult = Result.failure(ProfileUnavailableException("Network error."))
        viewModel.retryLoadProfile()
        runUntil {
            val state = viewModel.uiState.value
            state is AuthUiState.SignedOut && !state.isBusy && state.error == "Network error." && state.showRetry
        }
    }

    @Test
    fun `logout clears stale pendingError before signedOut`() {
        val admin = AppUser(uid = "admin-1", email = "admin@example.test", displayName = "Admin", role = UserRole.ADMIN)
        fakeRepo.emit(AuthState.SignedIn(admin))
        runUntil { viewModel.uiState.value is AuthUiState.SignedIn }

        viewModel.setError("Stale error")
        viewModel.logout()
        runUntil { viewModel.uiState.value is AuthUiState.SignedOut }

        val state = viewModel.uiState.value as AuthUiState.SignedOut
        assertNull(state.error)
        assertFalse(state.showRetry)
    }

    private fun runUntil(condition: () -> Boolean) {
        val looper = shadowOf(Looper.getMainLooper())
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline) {
            looper.idle()
            if (condition()) return
            Thread.yield()
        }
        looper.idle()
        assertTrue("Condition timed out; state=${viewModel.uiState.value}", condition())
    }

    private class FakeAuthRepository : AuthRepository {
        private val events = MutableSharedFlow<AuthState>(extraBufferCapacity = 16)
        override val authState: Flow<AuthState> = events

        var nextSignInResult: Result<AppUser> = Result.failure(IllegalStateException("unused"))
        var nextReloadResult: Result<AppUser> = Result.failure(IllegalStateException("unused"))

        fun emit(state: AuthState) {
            assertTrue(events.tryEmit(state))
        }

        override suspend fun getCurrentUser(): AppUser? = null

        override suspend fun signInWithGoogle(idToken: String, role: UserRole): Result<AppUser> = nextSignInResult

        override suspend fun reloadProfile(): Result<AppUser> = nextReloadResult

        override suspend fun logout() {
            events.tryEmit(AuthState.SignedOut)
        }

        override suspend fun refreshIdToken(): String? = null
    }
}
