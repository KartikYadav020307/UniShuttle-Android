package com.unishuttle.app.driver

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

data class DriverBroadcastStatus(
    val lastFixReceivedAtMillis: Long? = null,
    val lastSentAtMillis: Long? = null,
    val lastLatitude: Double? = null,
    val lastLongitude: Double? = null,
    val lastAccuracyMeters: Float? = null,
    val sentCount: Long = 0L,
    val isLocationEnabled: Boolean = true,
    val isLocationAvailable: Boolean = true,
    val locationStatusMessage: String? = null,
    val lastErrorMessage: String? = null,
    val lastErrorAtMillis: Long? = null,
)

sealed interface ServiceStartResult {
    object Success : ServiceStartResult
    data class Failure(val reason: String, val throwable: Throwable? = null) : ServiceStartResult
}

sealed interface ServiceShutdownResult {
    object Success : ServiceShutdownResult
    data class Failure(val reason: String, val throwable: Throwable? = null) : ServiceShutdownResult
    object TimedOut : ServiceShutdownResult
}

@Singleton
class DriverServiceBridge @Inject constructor() {
    private val mutex = Mutex()
    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    private val _isFixtureMode = MutableStateFlow(false)
    val isFixtureMode: StateFlow<Boolean> = _isFixtureMode.asStateFlow()
    val isTestFixture: Boolean get() = _isFixtureMode.value

    private val _broadcastStatus = MutableStateFlow(DriverBroadcastStatus())
    val broadcastStatus: StateFlow<DriverBroadcastStatus> = _broadcastStatus.asStateFlow()

    private var activeStartRequestId: Long = 0L
    private var activeShutdownRequestId: Long = 0L
    private var startDeferred: CompletableDeferred<ServiceStartResult>? = null
    private var shutdownDeferred: CompletableDeferred<ServiceShutdownResult>? = null
    private var stopCallback: ((Long) -> Unit)? = null

    fun recordLocationFix(
        latitude: Double,
        longitude: Double,
        accuracyMeters: Float?,
        receivedAtMillis: Long,
    ) {
        _broadcastStatus.update { current ->
            current.copy(
                lastFixReceivedAtMillis = receivedAtMillis,
                lastLatitude = latitude,
                lastLongitude = longitude,
                lastAccuracyMeters = accuracyMeters,
                isLocationAvailable = true,
                locationStatusMessage = null,
            )
        }
    }

    fun recordLocationSent(
        latitude: Double,
        longitude: Double,
        accuracyMeters: Float?,
        sentAtMillis: Long,
    ) {
        _broadcastStatus.update { current ->
            current.copy(
                lastFixReceivedAtMillis = current.lastFixReceivedAtMillis ?: sentAtMillis,
                lastSentAtMillis = sentAtMillis,
                lastLatitude = latitude,
                lastLongitude = longitude,
                lastAccuracyMeters = accuracyMeters,
                sentCount = current.sentCount + 1L,
                isLocationEnabled = true,
                isLocationAvailable = true,
                locationStatusMessage = null,
                lastErrorMessage = null,
                lastErrorAtMillis = null,
            )
        }
    }

    fun updateLocationAvailability(available: Boolean, message: String? = null) {
        _broadcastStatus.update { current ->
            current.copy(
                isLocationAvailable = available,
                locationStatusMessage = if (available) null else message,
            )
        }
    }

    fun recordLocationError(message: String, atMillis: Long) {
        _broadcastStatus.update { current ->
            current.copy(
                lastErrorMessage = message,
                lastErrorAtMillis = atMillis,
            )
        }
    }

    fun updateLocationEnabled(enabled: Boolean) {
        _broadcastStatus.update { current ->
            val recovered = enabled && !current.isLocationEnabled
            current.copy(
                isLocationEnabled = enabled,
                isLocationAvailable = if (recovered) true else current.isLocationAvailable,
                locationStatusMessage = if (recovered) null else current.locationStatusMessage,
            )
        }
    }

    fun resetBroadcastStatus(keepLocationEnabled: Boolean = true) {
        _broadcastStatus.update { current ->
            DriverBroadcastStatus(
                isLocationEnabled = if (keepLocationEnabled) current.isLocationEnabled else true,
            )
        }
    }

    suspend fun registerService(isFixture: Boolean = false, stopTrigger: (Long) -> Unit) = mutex.withLock {
        _isServiceRunning.value = true
        _isFixtureMode.value = isFixture
        stopCallback = stopTrigger
        _broadcastStatus.update { current ->
            DriverBroadcastStatus(isLocationEnabled = current.isLocationEnabled)
        }
    }

    suspend fun unregisterService() = mutex.withLock {
        forceReset()
    }

    suspend fun reset() = mutex.withLock {
        forceReset()
    }

    fun forceReset() {
        _isServiceRunning.value = false
        _isFixtureMode.value = false
        stopCallback = null
        startDeferred?.cancel()
        startDeferred = null
        shutdownDeferred?.cancel()
        shutdownDeferred = null
    }

    // ── Start Handshake ──

    suspend fun prepareStart(): Pair<Long, CompletableDeferred<ServiceStartResult>> = mutex.withLock {
        activeStartRequestId++
        val deferred = CompletableDeferred<ServiceStartResult>()
        startDeferred = deferred
        Pair(activeStartRequestId, deferred)
    }

    suspend fun cancelStart(requestId: Long, reason: String = "Startup cancelled") = mutex.withLock {
        if (requestId == activeStartRequestId) {
            startDeferred?.complete(ServiceStartResult.Failure(reason))
            startDeferred = null
            _isServiceRunning.value = false
            _isFixtureMode.value = false
            stopCallback = null
        }
    }

    suspend fun notifyStartComplete(requestId: Long, result: ServiceStartResult) = mutex.withLock {
        if (requestId != activeStartRequestId) {
            // Late acknowledgement from a timed-out attempt; ignore
            return@withLock
        }
        val deferred = startDeferred
        if (deferred == null || deferred.isCompleted) {
            // Start was already cancelled or completed; ignore late arrival
            return@withLock
        }
        deferred.complete(result)
        startDeferred = null
        if (result is ServiceStartResult.Failure) {
            _isServiceRunning.value = false
            _isFixtureMode.value = false
            stopCallback = null
        }
    }

    // ── Shutdown Handshake ──

    suspend fun requestShutdown(timeoutMillis: Long = 10_000L): ServiceShutdownResult {
        var callbackToInvoke: ((Long) -> Unit)? = null
        var reqId = 0L
        val deferred = mutex.withLock {
            if (!_isServiceRunning.value) return ServiceShutdownResult.Success
            val existing = shutdownDeferred
            if (existing != null && !existing.isCompleted) {
                return@withLock existing
            }
            val callback = stopCallback ?: return ServiceShutdownResult.Failure(
                "Service registered as running but stopCallback is missing."
            )
            activeShutdownRequestId++
            reqId = activeShutdownRequestId
            val newDeferred = CompletableDeferred<ServiceShutdownResult>()
            shutdownDeferred = newDeferred
            callbackToInvoke = callback
            newDeferred
        }

        callbackToInvoke?.invoke(reqId)

        val result = withTimeoutOrNull(timeoutMillis) { deferred.await() }
            ?: ServiceShutdownResult.TimedOut

        mutex.withLock {
            if (shutdownDeferred == deferred) {
                shutdownDeferred = null
            }
            // CRITICAL: Unregister ONLY on confirmed success. Do not unregister on Failure or Timeout!
            if (result is ServiceShutdownResult.Success) {
                _isServiceRunning.value = false
                _isFixtureMode.value = false
                stopCallback = null
            }
        }
        return result
    }

    suspend fun notifyShutdownComplete(result: ServiceShutdownResult, requestId: Long) = mutex.withLock {
        if (requestId != activeShutdownRequestId) {
            // Late or mismatched shutdown response; ignore
            return@withLock
        }
        shutdownDeferred?.complete(result)
        shutdownDeferred = null
        if (result is ServiceShutdownResult.Success) {
            _isServiceRunning.value = false
            _isFixtureMode.value = false
            stopCallback = null
        }
    }
}
