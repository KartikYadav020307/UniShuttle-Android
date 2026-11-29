package com.unishuttle.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.messaging.FirebaseMessaging
import dagger.hilt.android.HiltAndroidApp
import timber.log.Timber

@HiltAndroidApp
class UniShuttleApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
        configureFirebaseEmulators()
        createNotificationChannel()
        requestFcmRegistrationToken()
    }

    private fun configureFirebaseEmulators() {
        if (!BuildConfig.USE_FIREBASE_EMULATORS) return
        val app = com.google.firebase.FirebaseApp.getInstance()
        check(app.options.projectId == BuildConfig.FIREBASE_EMULATOR_PROJECT_ID) {
            "Debug Firebase config must use the isolated demo-unishuttle project."
        }
        val host = BuildConfig.FIREBASE_EMULATOR_HOST
        FirebaseAuth.getInstance(app).useEmulator(host, 9099)
        FirebaseFirestore.getInstance(app).useEmulator(host, 8080)
        FirebaseDatabase.getInstance(app).useEmulator(host, 9000)
        FirebaseFunctions.getInstance(app, "us-central1").useEmulator(host, 5001)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Shuttle Alerts",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Notifications for shuttle arrivals and announcements"
            }

            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun requestFcmRegistrationToken() {
        // The local Firebase Emulator Suite does not emulate FCM. Keep the
        // demo debug build from contacting Google's FCM registration endpoint.
        if (BuildConfig.USE_FIREBASE_EMULATORS) return
        FirebaseMessaging.getInstance().token.addOnSuccessListener {
            Log.d("UniShuttle", "FCM registration token available")
        }
    }

    private companion object {
        const val CHANNEL_ID = "shuttle_alerts"
    }
}
