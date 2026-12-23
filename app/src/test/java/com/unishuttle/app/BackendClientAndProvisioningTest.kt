package com.unishuttle.app

import com.sun.net.httpserver.HttpServer
import com.unishuttle.app.config.BackendConfig
import com.unishuttle.app.data.remote.BackendClient
import com.unishuttle.app.data.remote.BackendException
import com.unishuttle.app.data.repository.DriverAssignmentUnavailableException
import com.unishuttle.app.data.repository.FirebaseAuthRepository
import com.unishuttle.app.data.repository.FirebaseDriverProvisioningRepository
import com.unishuttle.app.data.repository.ProfileUnavailableException
import com.unishuttle.app.domain.repository.ReassignmentConfirmationRequiredException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger

class BackendClientAndProvisioningTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private var nextStatusCode: Int = 200
    private var nextResponseJson: String = """{"result":{}}"""
    private var lastPath: String? = null
    private var lastAuthHeader: String? = null
    private var lastRequestBody: String? = null
    private val requestCount = AtomicInteger(0)

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requestCount.incrementAndGet()
            lastPath = exchange.requestURI.path
            lastAuthHeader = exchange.requestHeaders.getFirst("Authorization")
            lastRequestBody = exchange.requestBody.bufferedReader().readText()

            val bytes = nextResponseJson.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(nextStatusCode, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun `BackendConfig never falls back to production URL in emulator mode`() {
        val url = BackendConfig.resolveBaseUrl(
            useFirebaseEmulators = true,
            backendBaseUrl = "https://unishuttle-prod.onrender.com",
            emulatorBackendBaseUrl = "",
            emulatorHost = "127.0.0.1",
            emulatorProjectId = "demo-unishuttle",
        )
        assertEquals("http://127.0.0.1:5001/demo-unishuttle/us-central1", url)

        val customLocal = BackendConfig.resolveBaseUrl(
            useFirebaseEmulators = true,
            backendBaseUrl = "https://unishuttle-prod.onrender.com",
            emulatorBackendBaseUrl = "http://127.0.0.1:3000/",
        )
        assertEquals("http://127.0.0.1:3000", customLocal)

        assertThrows(IllegalStateException::class.java) {
            BackendConfig.resolveBaseUrl(
                useFirebaseEmulators = true,
                backendBaseUrl = "https://unishuttle-prod.onrender.com",
                emulatorBackendBaseUrl = "https://unishuttle-prod.onrender.com",
            )
        }
    }

    @Test
    fun `BackendConfig enforces non-blank HTTPS URL in release mode`() {
        val prodUrl = BackendConfig.resolveBaseUrl(
            useFirebaseEmulators = false,
            backendBaseUrl = "https://unishuttle-backend.onrender.com/",
        )
        assertEquals("https://unishuttle-backend.onrender.com", prodUrl)

        assertThrows(IllegalStateException::class.java) {
            BackendConfig.resolveBaseUrl(
                useFirebaseEmulators = false,
                backendBaseUrl = "",
            )
        }
        assertThrows(IllegalStateException::class.java) {
            BackendConfig.resolveBaseUrl(
                useFirebaseEmulators = false,
                backendBaseUrl = "DEFAULT_BACKEND_BASE_URL",
            )
        }
        assertThrows(IllegalStateException::class.java) {
            BackendConfig.resolveBaseUrl(
                useFirebaseEmulators = false,
                backendBaseUrl = "http://unishuttle-backend.onrender.com",
            )
        }
    }

    @Test
    fun `provisioning repository sends Bearer token and parses success and reassignment confirmation`() = runBlocking {
        val client = BackendClient(
            okHttpClient = OkHttpClient(),
            baseUrlProvider = { baseUrl },
            idTokenProvider = { "test-firebase-id-token" },
        )
        val repo = FirebaseDriverProvisioningRepository(client)

        nextStatusCode = 200
        nextResponseJson = """{"result":{"shuttleId":"s-10","vehicleNumber":"TN 37 BT 1190"}}"""
        val reg = repo.registerVehicle("TN 37 BT 1190").getOrThrow()
        assertEquals("s-10", reg.shuttleId)
        assertEquals("TN 37 BT 1190", reg.vehicleNumber)
        assertEquals("/registerVehicle", lastPath)
        assertEquals("Bearer test-firebase-id-token", lastAuthHeader)
        assertTrue(lastRequestBody.orEmpty().contains(""""vehicleNumber":"TN 37 BT 1190""""))

        nextStatusCode = 200
        nextResponseJson = """{"result":{"vehicles":[{"shuttleId":"s-10","vehicleNumber":"TN 37 BT 1190","isActive":true,"assignedDriverUid":"uid-1"}]}}"""
        val vehicles = repo.listVehicles().getOrThrow()
        assertEquals(1, vehicles.size)
        assertEquals("uid-1", vehicles[0].assignedDriverUid)

        nextStatusCode = 400
        nextResponseJson = """
            {
              "error": {
                "status": "FAILED_PRECONDITION",
                "message": "Confirm reassignment before changing existing driver or vehicle assignments.",
                "details": {
                  "code": "REASSIGNMENT_CONFIRMATION_REQUIRED",
                  "displacedDriverUid": "uid-a",
                  "displacedDriverEmail": "a@example.test",
                  "previousShuttleId": "s-2",
                  "previousVehicleNumber": "TN 37 CA 3302"
                }
              }
            }
        """.trimIndent()
        val assignFailure = repo.assignDriver("b@example.test", "s-10").exceptionOrNull()
        assertTrue(assignFailure is ReassignmentConfirmationRequiredException)
        val confirm = (assignFailure as ReassignmentConfirmationRequiredException).confirmation
        assertEquals("uid-a", confirm.displacedDriverUid)
        assertEquals("a@example.test", confirm.displacedDriverEmail)
        assertEquals("s-2", confirm.previousShuttleId)
        assertEquals("TN 37 CA 3302", confirm.previousVehicleNumber)

        nextStatusCode = 200
        nextResponseJson = """{"result":{"shuttleId":"s-10"}}"""
        val validated = repo.validateMyDriverAssignment().getOrThrow()
        assertEquals("s-10", validated.shuttleId)
        assertEquals("/validateMyDriverAssignment", lastPath)
    }

    @Test
    fun `BackendClient refreshes token once on 401 and fails closed when unauthenticated`() = runBlocking {
        val refreshCalls = AtomicInteger(0)
        val client = BackendClient(
            okHttpClient = OkHttpClient(),
            baseUrlProvider = { baseUrl },
            idTokenProvider = { forceRefresh ->
                if (forceRefresh) {
                    refreshCalls.incrementAndGet()
                    "fresh-token"
                } else {
                    "stale-token"
                }
            },
        )

        var callNum = 0
        server.removeContext("/")
        server.createContext("/") { exchange ->
            callNum++
            val auth = exchange.requestHeaders.getFirst("Authorization")
            val (code, body) = if (auth == "Bearer fresh-token") {
                200 to """{"result":{"shuttleId":"s-1"}}"""
            } else {
                401 to """{"error":{"status":"UNAUTHENTICATED","message":"Expired"}}"""
            }
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(code, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }

        val result = client.call("validateMyDriverAssignment")
        assertEquals("s-1", result["shuttleId"])
        assertEquals(1, refreshCalls.get())
        assertEquals(2, callNum)

        val unauthClient = BackendClient(
            okHttpClient = OkHttpClient(),
            baseUrlProvider = { baseUrl },
            idTokenProvider = { null },
        )
        var unauthError: Throwable? = null
        try {
            unauthClient.call("listVehicles")
        } catch (t: Throwable) {
            unauthError = t
        }
        assertTrue(unauthError is BackendException)
        assertEquals("UNAUTHENTICATED", (unauthError as BackendException).status)
        assertNull(unauthError.details)
    }

    @Test
    fun `BackendClient maps HTML 502 cold-start error to INTERNAL and driver validation distinguishes transient vs revoked`() = runBlocking {
        server.removeContext("/")
        server.createContext("/") { exchange ->
            val bytes = "<html><body>502 Bad Gateway</body></html>".toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "text/html")
            exchange.sendResponseHeaders(502, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }

        val client = BackendClient(
            okHttpClient = OkHttpClient(),
            baseUrlProvider = { baseUrl },
            idTokenProvider = { "valid-token" },
        )
        var html502: BackendException? = null
        try {
            client.call("validateMyDriverAssignment")
        } catch (e: BackendException) {
            html502 = e
        }
        assertEquals("INTERNAL", html502?.status)
        assertTrue(FirebaseAuthRepository.classifyDriverValidationError(html502!!) is ProfileUnavailableException)
        assertTrue(FirebaseAuthRepository.classifyDriverValidationError(SocketTimeoutException("timeout")) is ProfileUnavailableException)
        assertTrue(FirebaseAuthRepository.classifyDriverValidationError(IOException("offline")) is ProfileUnavailableException)

        assertTrue(
            FirebaseAuthRepository.classifyDriverValidationError(
                BackendException("FAILED_PRECONDITION", "Inactive"),
            ) is DriverAssignmentUnavailableException,
        )
        assertTrue(
            FirebaseAuthRepository.classifyDriverValidationError(
                BackendException("PERMISSION_DENIED", "Denied"),
            ) is DriverAssignmentUnavailableException,
        )
    }
}
