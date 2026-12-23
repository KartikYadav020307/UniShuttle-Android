package com.unishuttle.app.data.remote

import com.google.firebase.auth.FirebaseAuth
import com.google.gson.GsonBuilder
import com.google.gson.ToNumberPolicy
import com.unishuttle.app.config.BackendConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class BackendException(
    val status: String,
    override val message: String,
    val details: Map<*, *>? = null,
) : Exception(message)

@Singleton
class BackendClient internal constructor(
    private val okHttpClient: OkHttpClient,
    private val baseUrlProvider: () -> String,
    private val idTokenProvider: suspend (forceRefresh: Boolean) -> String?,
) {
    @Inject
    constructor(
        okHttpClient: OkHttpClient,
        firebaseAuth: FirebaseAuth,
    ) : this(
        // Render Free tier cold starts can take 30-50s; extend timeouts beyond OSRM defaults.
        okHttpClient = okHttpClient.newBuilder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build(),
        baseUrlProvider = { BackendConfig.resolveBaseUrl() },
        idTokenProvider = { forceRefresh ->
            firebaseAuth.currentUser?.getIdToken(forceRefresh)?.await()?.token
        },
    )

    private val gson = GsonBuilder()
        .setObjectToNumberStrategy(ToNumberPolicy.LONG_OR_DOUBLE)
        .create()

    suspend fun call(
        endpoint: String,
        payload: Map<String, Any?> = emptyMap(),
        idToken: String? = null,
    ): Map<*, *> {
        val baseUrl = baseUrlProvider().trimEnd('/')
        val cleanEndpoint = endpoint.trimStart('/')
        val url = "$baseUrl/$cleanEndpoint"

        val initialToken = idToken?.takeIf { it.isNotBlank() }
            ?: idTokenProvider(false)?.takeIf { it.isNotBlank() }
            ?: throw BackendException("UNAUTHENTICATED", "Sign in to continue.")

        val firstAttempt = executePost(url, initialToken, payload)
        if (firstAttempt.httpCode == 401 && idToken == null) {
            val refreshedToken = idTokenProvider(true)?.takeIf { it.isNotBlank() }
            if (refreshedToken != null && refreshedToken != initialToken) {
                return parseSuccessOrThrow(executePost(url, refreshedToken, payload))
            }
        }
        return parseSuccessOrThrow(firstAttempt)
    }

    private data class RawResponse(
        val httpCode: Int,
        val isSuccessful: Boolean,
        val bodyText: String,
    )

    private suspend fun executePost(
        url: String,
        token: String,
        payload: Map<String, Any?>,
    ): RawResponse {
        val jsonBody = gson.toJson(mapOf("data" to payload))
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $token")
            .addHeader("Content-Type", "application/json; charset=utf-8")
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return suspendCancellableCoroutine { continuation ->
            val call = okHttpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        val bodyText = res.body.string()
                        if (continuation.isActive) {
                            continuation.resume(
                                RawResponse(
                                    httpCode = res.code,
                                    isSuccessful = res.isSuccessful,
                                    bodyText = bodyText,
                                ),
                            )
                        }
                    }
                }
            })
        }
    }

    private fun parseSuccessOrThrow(raw: RawResponse): Map<*, *> {
        val parsed = runCatching {
            if (raw.bodyText.isBlank()) {
                emptyMap<String, Any?>()
            } else {
                gson.fromJson(raw.bodyText, Map::class.java)
            }
        }.getOrNull()

        val errorMap = parsed?.get("error") as? Map<*, *>
        if (!raw.isSuccessful || errorMap != null) {
            val status = errorMap?.get("status") as? String ?: "INTERNAL"
            val message = errorMap?.get("message") as? String
                ?: "Request failed with HTTP ${raw.httpCode}."
            val details = errorMap?.get("details") as? Map<*, *>
            throw BackendException(status = status, message = message, details = details)
        }

        val result = parsed?.get("result") ?: parsed?.get("data")
        return result as? Map<*, *> ?: emptyMap<String, Any?>()
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
