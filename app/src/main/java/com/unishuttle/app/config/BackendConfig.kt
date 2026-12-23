package com.unishuttle.app.config

import com.unishuttle.app.BuildConfig
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object BackendConfig {
    private val LOCAL_EMULATOR_HOSTS = setOf("127.0.0.1", "localhost", "10.0.2.2")

    fun resolveBaseUrl(
        useFirebaseEmulators: Boolean = BuildConfig.USE_FIREBASE_EMULATORS,
        backendBaseUrl: String = BuildConfig.BACKEND_BASE_URL,
        emulatorBackendBaseUrl: String = BuildConfig.EMULATOR_BACKEND_BASE_URL,
        emulatorHost: String = BuildConfig.FIREBASE_EMULATOR_HOST,
        emulatorProjectId: String = BuildConfig.FIREBASE_EMULATOR_PROJECT_ID,
    ): String {
        if (useFirebaseEmulators) {
            val defaultEmulatorUrl = "http://$emulatorHost:5001/$emulatorProjectId/us-central1"
            val candidate = emulatorBackendBaseUrl.trim().trimEnd('/').ifBlank { defaultEmulatorUrl }
            val url = candidate.toHttpUrlOrNull()
                ?: throw IllegalStateException("Invalid emulator backend URL.")
            val host = url.host.lowercase()
            check(url.scheme == "http" && host in LOCAL_EMULATOR_HOSTS) {
                "Emulator builds must target a local emulator or local backend host, never production."
            }
            return candidate
        }

        val candidate = backendBaseUrl.trim().trimEnd('/')
        check(candidate.isNotBlank() && candidate != PLACEHOLDER_BACKEND_URL) {
            "BACKEND_BASE_URL must be configured in local.properties for non-emulator builds."
        }
        val url = candidate.toHttpUrlOrNull()
            ?: throw IllegalStateException("Invalid BACKEND_BASE_URL configuration.")
        check(url.scheme == "https") {
            "Production BACKEND_BASE_URL must use HTTPS."
        }
        return candidate
    }

    private const val PLACEHOLDER_BACKEND_URL = "DEFAULT_BACKEND_BASE_URL"
}
