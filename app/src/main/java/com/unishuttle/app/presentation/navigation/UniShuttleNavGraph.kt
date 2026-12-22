package com.unishuttle.app.presentation.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.unishuttle.app.domain.model.UserRole
import com.unishuttle.app.presentation.ui.screen.admin.AdminPanelScreen
import com.unishuttle.app.presentation.ui.screen.auth.LoginScreen
import com.unishuttle.app.presentation.ui.screen.auth.RegisterScreen
import com.unishuttle.app.presentation.ui.screen.driver.DriverDashboardScreen
import com.unishuttle.app.presentation.ui.screen.notifications.NotificationCenterScreen
import com.unishuttle.app.presentation.ui.screen.student.StudentMapScreen
import com.unishuttle.app.presentation.viewmodel.AuthUiState
import com.unishuttle.app.presentation.viewmodel.AuthViewModel

private fun roleRoute(role: UserRole): String = when (role) {
    UserRole.STUDENT -> NavRoute.StudentMap.route
    UserRole.DRIVER -> NavRoute.DriverDashboard.route
    UserRole.ADMIN -> NavRoute.AdminPanel.route
}

/**
 * Root navigation graph with the auth guard.
 *
 * - Loading → plain theme-background view (no flash of any screen).
 * - SignedOut → login, back stack cleared.
 * - SignedIn(student) → student graph only.
 * - SignedIn(driver) → driver graph only.
 * - SignedIn(admin) → admin graph only.
 *
 * The manifest declares no deep links, so the guard is the only way the role
 * destinations can be reached — students cannot get to the driver graph and
 * drivers cannot get to the student graph.
 */
@Composable
fun UniShuttleNavGraph(
    navController: NavHostController,
    modifier: Modifier = Modifier,
    authViewModel: AuthViewModel = hiltViewModel(),
) {
    val authState by authViewModel.uiState.collectAsStateWithLifecycle()

    // Show nothing but the themed background until Firebase resolves the session.
    if (authState is AuthUiState.Loading) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }
        return
    }

    val targetRoute = when (val state = authState) {
        is AuthUiState.SignedIn -> roleRoute(state.role)
        is AuthUiState.SignedOut,
        AuthUiState.Loading,
        -> NavRoute.Login.route
    }

    // Keep startDestination fixed after the initial session check resolves so
    // NavHost does not rebuild its entire graph on subsequent auth transitions.
    val startDestination = remember { targetRoute }

    // Guard: react to every auth destination change and clear the back stack on each
    // transition so a role change or sign-out can never leave stale history.
    LaunchedEffect(targetRoute) {
        val currentRoute = navController.currentDestination?.route
        if (currentRoute != null && currentRoute != targetRoute) {
            navController.navigate(targetRoute) {
                popUpTo(0) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier,
    ) {
        // ── Auth ──
        composable(NavRoute.Login.route) {
            LoginScreen(viewModel = authViewModel)
        }

        composable(NavRoute.Register.route) {
            RegisterScreen(
                onBack = { navController.popBackStack() },
            )
        }

        // ── Student ──
        composable(NavRoute.StudentMap.route) {
            StudentMapScreen(
                onNavigateToNotifications = {
                    navController.navigate(NavRoute.NotificationCenter.route)
                },
                onLogout = { authViewModel.logout() },
            )
        }

        // ── Driver ──
        composable(NavRoute.DriverDashboard.route) {
            DriverDashboardScreen(
                onLogout = { authViewModel.logout() },
            )
        }

        // ── Admin ──
        composable(NavRoute.AdminPanel.route) {
            AdminPanelScreen(
                onLogout = { authViewModel.logout() },
            )
        }

        // ── Shared ──
        composable(NavRoute.NotificationCenter.route) {
            NotificationCenterScreen(onBack = { navController.popBackStack() })
        }
    }
}
