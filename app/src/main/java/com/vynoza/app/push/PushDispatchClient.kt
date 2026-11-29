package com.vynoza.app.push

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed interface PushDispatchOutcome {
  data object Success : PushDispatchOutcome
  data object Unauthorized : PushDispatchOutcome
  data class RetryableFailure(val reason: String) : PushDispatchOutcome
  data class PermanentFailure(val reason: String) : PushDispatchOutcome
}

class PushDispatchClient(
  private val httpClient: OkHttpClient =
    OkHttpClient.Builder()
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(15, TimeUnit.SECONDS)
      .writeTimeout(15, TimeUnit.SECONDS)
      .build(),
) {
  fun dispatch(
    workerBaseUrl: String,
    firebaseIdToken: String,
    requestPayload: PushNotificationDispatchRequest,
  ): PushDispatchOutcome {
    val cleanUrl = resolveConfiguredWorkerUrl(workerBaseUrl)
      ?: return PushDispatchOutcome.Success
    if (firebaseIdToken.isBlank()) {
      return PushDispatchOutcome.Unauthorized
    }

    val bodyJson =
      JSONObject().apply {
        put("notificationId", requestPayload.notificationId)
        put("type", requestPayload.type)
        put("recipientId", requestPayload.recipientId)
        requestPayload.targetVideoId?.takeIf { it.isNotBlank() }?.let { put("targetVideoId", it) }
        requestPayload.targetCommentId?.takeIf { it.isNotBlank() }?.let { put("targetCommentId", it) }
      }

    val targetUrl = if (cleanUrl.endsWith("/notify")) cleanUrl else "$cleanUrl/notify"
    val request =
      Request.Builder()
        .url(targetUrl)
        .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
        .header("Authorization", "Bearer $firebaseIdToken")
        .header("Accept", "application/json")
        .build()

    return try {
      httpClient.newCall(request).execute().use { response ->
        val code = response.code
        when {
          code in 200..299 -> PushDispatchOutcome.Success
          code == 401 -> PushDispatchOutcome.Unauthorized
          code == 408 || code == 429 || code >= 500 ->
            PushDispatchOutcome.RetryableFailure("HTTP $code")
          else ->
            PushDispatchOutcome.PermanentFailure("HTTP $code")
        }
      }
    } catch (e: IOException) {
      PushDispatchOutcome.RetryableFailure(e.message ?: "Network IO error")
    }
  }

  companion object {
    internal const val WORKER_URL_PLACEHOLDER = "VYNOZA_PUSH_WORKER_URL_DEFAULT_VALUE"
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    fun resolveConfiguredWorkerUrl(rawUrl: String?): String? {
      val trimmed = rawUrl?.trim()?.trimEnd('/') ?: return null
      if (trimmed.isEmpty() || trimmed == WORKER_URL_PLACEHOLDER) return null
      if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://")) return null
      return trimmed
    }
  }
}
