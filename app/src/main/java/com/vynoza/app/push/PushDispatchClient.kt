package com.vynoza.app.push

import android.util.Log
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
  data class PermanentFailure(
    val reason: String,
    val code: String? = null,
  ) : PushDispatchOutcome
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
    installationId: String? = null,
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
    return executeJsonPost(targetUrl, firebaseIdToken, bodyJson, installationId)
  }

  fun postSessionLogin(
    workerBaseUrl: String,
    firebaseIdToken: String,
    installationId: String,
    deviceName: String,
    appVersion: String,
  ): PushDispatchOutcome {
    val cleanUrl = resolveConfiguredWorkerUrl(workerBaseUrl)
      ?: return PushDispatchOutcome.Success
    if (firebaseIdToken.isBlank()) {
      return PushDispatchOutcome.Unauthorized
    }
    val base = cleanUrl.removeSuffix("/notify")
    val bodyJson =
      JSONObject().apply {
        put("installationId", installationId)
        put("deviceName", deviceName)
        put("appVersion", appVersion)
      }
    return executeJsonPost("$base/session/login", firebaseIdToken, bodyJson, installationId)
  }

  fun postSessionRevoke(
    workerBaseUrl: String,
    firebaseIdToken: String,
    targetInstallationId: String,
    installationId: String? = null,
  ): PushDispatchOutcome {
    val cleanUrl = resolveConfiguredWorkerUrl(workerBaseUrl)
      ?: return PushDispatchOutcome.Success
    if (firebaseIdToken.isBlank()) {
      return PushDispatchOutcome.Unauthorized
    }
    val base = cleanUrl.removeSuffix("/notify")
    val bodyJson =
      JSONObject().apply {
        put("targetInstallationId", targetInstallationId)
      }
    return executeJsonPost("$base/session/revoke", firebaseIdToken, bodyJson, installationId)
  }

  fun postSessionLogout(
    workerBaseUrl: String,
    firebaseIdToken: String,
    installationId: String,
  ): PushDispatchOutcome {
    val cleanUrl = resolveConfiguredWorkerUrl(workerBaseUrl)
      ?: return PushDispatchOutcome.Success
    if (firebaseIdToken.isBlank()) {
      return PushDispatchOutcome.Unauthorized
    }
    val base = cleanUrl.removeSuffix("/notify")
    val bodyJson =
      JSONObject().apply {
        put("installationId", installationId)
      }
    return executeJsonPost("$base/session/logout", firebaseIdToken, bodyJson, installationId)
  }

  fun fetchDiscoverCreators(
    workerBaseUrl: String,
    firebaseIdToken: String,
    installationId: String?,
  ): String? =
    executeJsonPostForBody(
      targetPath = "/discover/creators",
      workerBaseUrl = workerBaseUrl,
      firebaseIdToken = firebaseIdToken,
      bodyJson = JSONObject(),
      installationId = installationId,
    )

  fun lookupDiscoverableUsername(
    workerBaseUrl: String,
    firebaseIdToken: String,
    username: String,
    installationId: String?,
  ): String? =
    executeJsonPostForBody(
      targetPath = "/discover/username",
      workerBaseUrl = workerBaseUrl,
      firebaseIdToken = firebaseIdToken,
      bodyJson = JSONObject().apply { put("username", username) },
      installationId = installationId,
    )

  private fun executeJsonPostForBody(
    targetPath: String,
    workerBaseUrl: String,
    firebaseIdToken: String,
    bodyJson: JSONObject,
    installationId: String? = null,
  ): String? {
    val cleanUrl = resolveConfiguredWorkerUrl(workerBaseUrl) ?: return null
    if (firebaseIdToken.isBlank()) return null
    val base = cleanUrl.removeSuffix("/notify")
    val requestBuilder =
      Request.Builder()
        .url("$base$targetPath")
        .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
        .header("Authorization", "Bearer $firebaseIdToken")
        .header("Accept", "application/json")
    installationId?.trim()?.takeIf { it.isNotEmpty() }?.let {
      requestBuilder.header("X-Vynoza-Installation-Id", it)
    }
    return try {
      httpClient.newCall(requestBuilder.build()).execute().use { response ->
        if (!response.isSuccessful) return null
        response.body?.string()
      }
    } catch (_: IOException) {
      null
    }
  }

  private fun executeJsonPost(
    targetUrl: String,
    firebaseIdToken: String,
    bodyJson: JSONObject,
    installationId: String? = null,
  ): PushDispatchOutcome {
    val requestBuilder =
      Request.Builder()
        .url(targetUrl)
        .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
        .header("Authorization", "Bearer $firebaseIdToken")
        .header("Accept", "application/json")
    installationId?.trim()?.takeIf { it.isNotEmpty() }?.let {
      requestBuilder.header("X-Vynoza-Installation-Id", it)
    }
    val request = requestBuilder.build()

    val targetPath = runCatching { java.net.URI(targetUrl).path }.getOrNull() ?: targetUrl
    return try {
      httpClient.newCall(request).execute().use { response ->
        val statusCode = response.code
        val bodyText = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
        val errorCode =
          runCatching {
            if (bodyText.isBlank()) null else JSONObject(bodyText).optString("code", "").takeIf { it.isNotBlank() }
          }.getOrNull()
        when {
          statusCode in 200..299 -> {
            if (targetPath == "/session/login") {
              runCatching { Log.d(DIAG_TAG, "POST /session/login -> HTTP $statusCode") }
            }
            PushDispatchOutcome.Success
          }
          statusCode == 401 -> {
            runCatching { Log.w(DIAG_TAG, "POST $targetPath failed: HTTP 401 code=${errorCode ?: "none"}") }
            PushDispatchOutcome.Unauthorized
          }
          statusCode == 408 || statusCode == 429 || statusCode >= 500 -> {
            runCatching { Log.w(DIAG_TAG, "POST $targetPath failed: HTTP $statusCode code=${errorCode ?: "none"}") }
            PushDispatchOutcome.RetryableFailure("HTTP $statusCode")
          }
          else -> {
            runCatching { Log.w(DIAG_TAG, "POST $targetPath failed: HTTP $statusCode code=${errorCode ?: "none"}") }
            PushDispatchOutcome.PermanentFailure("HTTP $statusCode", errorCode)
          }
        }
      }
    } catch (e: IOException) {
      runCatching { Log.w(DIAG_TAG, "POST $targetPath IO failure: ${e.javaClass.simpleName}") }
      PushDispatchOutcome.RetryableFailure(e.message ?: "Network IO error")
    }
  }

  companion object {
    private const val DIAG_TAG = "VynozaAdminDiag"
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
