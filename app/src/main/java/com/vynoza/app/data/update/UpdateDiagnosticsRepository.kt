package com.vynoza.app.data.update

import android.content.Context
import android.os.Build
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.vynoza.app.BuildConfig
import com.vynoza.app.core.update.UpdateDownloadStage
import com.vynoza.app.core.update.UpdateErrorCategory
import com.vynoza.app.data.music.AdminVerificationException
import com.vynoza.app.data.music.AdminVerificationFailureReason
import com.vynoza.app.data.preferences.VynozaPreferencesProvider
import com.vynoza.app.push.PushDispatchClient
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

enum class UpdateReportStatus(val wireValue: String, val label: String) {
  NEW("new", "New"),
  INVESTIGATING("investigating", "Investigating"),
  RESOLVED("resolved", "Resolved");

  companion object {
    fun fromWire(value: String?): UpdateReportStatus =
      when (value?.trim()?.lowercase()) {
        "investigating" -> INVESTIGATING
        "resolved" -> RESOLVED
        else -> NEW
      }
  }
}

enum class UpdateDiagnosticsFilter(val wireValue: String, val label: String) {
  ALL("all", "All"),
  NEW("new", "New"),
  INVESTIGATING("investigating", "Investigating"),
  RESOLVED("resolved", "Resolved"),
}

data class UpdateErrorReportPayload(
  val appVersionName: String,
  val appVersionCode: Int,
  val androidVersion: String = Build.VERSION.RELEASE?.takeIf { it.isNotBlank() } ?: "unknown",
  val androidSdkInt: Int = Build.VERSION.SDK_INT,
  val deviceManufacturer: String = Build.MANUFACTURER?.takeIf { it.isNotBlank() } ?: "unknown",
  val deviceModel: String = Build.MODEL?.takeIf { it.isNotBlank() } ?: "unknown",
  val errorCategory: UpdateErrorCategory,
  val downloadStage: UpdateDownloadStage,
  val targetVersionName: String? = null,
  val targetVersionCode: Int? = null,
  val httpStatus: Int? = null,
  val timestampMs: Long = System.currentTimeMillis(),
  val userDescription: String = "",
)

data class UpdateDiagnosticsCounts(
  val newCount: Int = 0,
  val investigatingCount: Int = 0,
  val resolvedCount: Int = 0,
  val totalCount: Int = 0,
) {
  fun countFor(filter: UpdateDiagnosticsFilter): Int =
    when (filter) {
      UpdateDiagnosticsFilter.ALL -> totalCount
      UpdateDiagnosticsFilter.NEW -> newCount
      UpdateDiagnosticsFilter.INVESTIGATING -> investigatingCount
      UpdateDiagnosticsFilter.RESOLVED -> resolvedCount
    }
}

data class UpdateDiagnosticsSummary(
  val totalAttempts: Int = 0,
  val successfulDownloads: Int = 0,
  val counts: UpdateDiagnosticsCounts = UpdateDiagnosticsCounts(),
)

data class UpdateErrorReportItem(
  val reportId: String,
  val appVersionName: String,
  val appVersionCode: Int,
  val androidVersion: String,
  val androidSdkInt: Int,
  val deviceManufacturer: String,
  val deviceModel: String,
  val errorCategory: UpdateErrorCategory,
  val downloadStage: UpdateDownloadStage,
  val targetVersionName: String?,
  val targetVersionCode: Int?,
  val httpStatus: Int?,
  val userDescription: String,
  val status: UpdateReportStatus,
  val ownerNote: String,
  val createdAtMs: Long,
  val updatedAtMs: Long,
) {
  val deviceLabel: String
    get() =
      if (deviceModel.startsWith(deviceManufacturer, ignoreCase = true)) {
        deviceModel
      } else {
        "$deviceManufacturer $deviceModel".trim()
      }
}

data class UpdateDiagnosticsPage(
  val filter: UpdateDiagnosticsFilter,
  val summary: UpdateDiagnosticsSummary,
  val reports: List<UpdateErrorReportItem>,
)

interface UpdateDiagnosticsSource {
  suspend fun recordUpdateEvent(eventType: String): Result<Unit>

  suspend fun submitErrorReport(payload: UpdateErrorReportPayload): Result<String>

  suspend fun listDiagnostics(filter: UpdateDiagnosticsFilter): Result<UpdateDiagnosticsPage>

  suspend fun updateReportStatus(
    reportId: String,
    status: UpdateReportStatus,
    note: String = "",
  ): Result<UpdateReportStatus>
}

class WorkerUpdateDiagnosticsRepository(
  context: Context,
  private val auth: FirebaseAuth? = null,
  private val workerBaseUrl: String = BuildConfig.VYNOZA_PUSH_WORKER_URL,
  private val httpClient: OkHttpClient =
    UpdateNetworkSecurity.buildHardenedClient(
      connectTimeoutSeconds = 15,
      readTimeoutSeconds = 30,
      callTimeoutSeconds = 35,
      stage = UpdateDownloadStage.CHECK_RELEASE,
    ),
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : UpdateDiagnosticsSource {

  private val appContext = context.applicationContext

  private suspend fun resolveWorkerAuth(
    forceRefreshToken: Boolean = false,
  ): Result<Triple<String, String, String>> {
    val cleanBase = PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl)?.removeSuffix("/notify")
      ?: return Result.failure(
        AdminVerificationException(
          reason = AdminVerificationFailureReason.SERVER_ERROR,
          errorCode = "worker_url_missing",
          message = "VYNOZA Worker URL is not configured.",
        )
      )
    val resolvedAuth = auth ?: runCatching { Firebase.auth }.getOrNull()
    val user = resolvedAuth?.currentUser
      ?: return Result.failure(
        AdminVerificationException(
          reason = AdminVerificationFailureReason.AUTH_REQUIRED,
          errorCode = "no_signed_in_user",
          message = "Sign in to continue.",
        )
      )
    val idToken =
      runCatching { user.getIdToken(forceRefreshToken).await()?.token?.trim().orEmpty() }.getOrDefault("")
    if (idToken.isBlank()) {
      return Result.failure(
        AdminVerificationException(
          reason = AdminVerificationFailureReason.AUTH_REQUIRED,
          errorCode = "blank_firebase_token",
          message = "Unable to verify your session. Please sign in again.",
        )
      )
    }
    val installationId =
      runCatching { VynozaPreferencesProvider.get(appContext).getOrCreateInstallationId() }.getOrDefault("")
    return Result.success(Triple(cleanBase, idToken, installationId))
  }

  private suspend fun executeAuthorizedPost(
    path: String,
    bodyJson: JSONObject,
  ): String {
    val (baseUrl, idToken, installationId) = resolveWorkerAuth(forceRefreshToken = false).getOrThrow()
    return try {
      postJson(baseUrl, path, bodyJson, idToken, installationId)
    } catch (err: AdminVerificationException) {
      if (err.httpStatus == 401 || err.errorCode == "stale_token_auth_time") {
        val (retryBase, retryToken, retryInst) = resolveWorkerAuth(forceRefreshToken = true).getOrThrow()
        postJson(retryBase, path, bodyJson, retryToken, retryInst)
      } else {
        throw err
      }
    }
  }

  private suspend fun postJson(
    baseUrl: String,
    path: String,
    bodyJson: JSONObject,
    idToken: String,
    installationId: String,
  ): String = withContext(ioDispatcher) {
    val requestBody = bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE)
    val requestBuilder =
      Request.Builder()
        .url("$baseUrl$path")
        .post(requestBody)
        .header("Authorization", "Bearer $idToken")
        .header("Content-Type", "application/json")
    if (installationId.isNotBlank()) {
      requestBuilder.header("X-Vynoza-Installation-Id", installationId)
    }
    try {
      httpClient.newCall(requestBuilder.build()).execute().use { response ->
        val rawBody = response.body?.string().orEmpty()
        if (!response.isSuccessful) {
          throw parseWorkerError(response.code, rawBody)
        }
        rawBody
      }
    } catch (e: AdminVerificationException) {
      throw e
    } catch (e: IOException) {
      throw AdminVerificationException(
        reason = AdminVerificationFailureReason.NETWORK_ERROR,
        errorCode = "network_error",
        message = "Unable to reach VYNOZA diagnostics server. Check your connection.",
        cause = e,
      )
    }
  }

  private fun parseWorkerError(status: Int, rawBody: String): AdminVerificationException {
    val json = runCatching { JSONObject(rawBody) }.getOrNull()
    val errorCode = json?.optString("code")?.takeIf { it.isNotBlank() }
    val serverMessage = json?.optString("error")?.takeIf { it.isNotBlank() }
    val reason =
      when (status) {
        401 -> AdminVerificationFailureReason.AUTH_REQUIRED
        403 -> AdminVerificationFailureReason.FORBIDDEN
        else -> AdminVerificationFailureReason.SERVER_ERROR
      }
    return AdminVerificationException(
      reason = reason,
      httpStatus = status,
      errorCode = errorCode,
      message = serverMessage ?: "Diagnostics request failed ($status).",
    )
  }

  override suspend fun recordUpdateEvent(eventType: String): Result<Unit> = runCatching {
    val body = JSONObject().put("eventType", eventType.trim().lowercase())
    executeAuthorizedPost("/updates/diagnostics/event", body)
    Unit
  }

  override suspend fun submitErrorReport(payload: UpdateErrorReportPayload): Result<String> = runCatching {
    val body = buildReportJson(payload)
    val raw = executeAuthorizedPost("/updates/diagnostics/report", body)
    JSONObject(raw).optString("reportId").ifBlank { "submitted" }
  }

  override suspend fun listDiagnostics(filter: UpdateDiagnosticsFilter): Result<UpdateDiagnosticsPage> =
    runCatching {
      val body = JSONObject().put("status", filter.wireValue)
      val raw = executeAuthorizedPost("/admin/updates/diagnostics/list", body)
      val json = JSONObject(raw)
      val summaryObj = json.optJSONObject("summary") ?: JSONObject()
      val countsObj = summaryObj.optJSONObject("counts") ?: JSONObject()
      val summary =
        UpdateDiagnosticsSummary(
          totalAttempts = summaryObj.optInt("totalAttempts", 0),
          successfulDownloads = summaryObj.optInt("successfulDownloads", 0),
          counts =
            UpdateDiagnosticsCounts(
              newCount = countsObj.optInt("new", 0),
              investigatingCount = countsObj.optInt("investigating", 0),
              resolvedCount = countsObj.optInt("resolved", 0),
              totalCount = countsObj.optInt("total", 0),
            ),
        )
      val arr = json.optJSONArray("reports") ?: JSONArray()
      val items = buildList {
        for (i in 0 until arr.length()) {
          val obj = arr.optJSONObject(i) ?: continue
          add(parseReportItem(obj))
        }
      }
      UpdateDiagnosticsPage(filter = filter, summary = summary, reports = items)
    }

  override suspend fun updateReportStatus(
    reportId: String,
    status: UpdateReportStatus,
    note: String,
  ): Result<UpdateReportStatus> = runCatching {
    val body =
      JSONObject().apply {
        put("reportId", reportId.trim())
        put("status", status.wireValue)
        if (note.isNotBlank()) put("note", note.trim().take(300))
      }
    val raw = executeAuthorizedPost("/admin/updates/diagnostics/action", body)
    UpdateReportStatus.fromWire(JSONObject(raw).optString("status", status.wireValue))
  }

  private fun parseReportItem(obj: JSONObject): UpdateErrorReportItem =
    UpdateErrorReportItem(
      reportId = obj.optString("reportId"),
      appVersionName = obj.optString("appVersionName", "unknown"),
      appVersionCode = obj.optInt("appVersionCode", 0),
      androidVersion = obj.optString("androidVersion", "unknown"),
      androidSdkInt = obj.optInt("androidSdkInt", 0),
      deviceManufacturer = obj.optString("deviceManufacturer", "unknown"),
      deviceModel = obj.optString("deviceModel", "unknown"),
      errorCategory = UpdateErrorCategory.fromWire(obj.optString("errorCategory")),
      downloadStage = UpdateDownloadStage.fromWire(obj.optString("downloadStage")),
      targetVersionName = obj.optString("targetVersionName").takeIf { it.isNotBlank() && it != "null" },
      targetVersionCode = if (obj.has("targetVersionCode") && !obj.isNull("targetVersionCode")) obj.optInt("targetVersionCode") else null,
      httpStatus = if (obj.has("httpStatus") && !obj.isNull("httpStatus")) obj.optInt("httpStatus") else null,
      userDescription = obj.optString("userDescription"),
      status = UpdateReportStatus.fromWire(obj.optString("status")),
      ownerNote = obj.optString("ownerNote"),
      createdAtMs = obj.optLong("createdAtMs", 0L),
      updatedAtMs = obj.optLong("updatedAtMs", 0L),
    )

  companion object {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    /**
     * Strictly allowlisted payload builder — never includes passwords, auth tokens,
     * email addresses, private files, or raw Java exception stack traces.
     */
    internal fun buildReportJson(payload: UpdateErrorReportPayload): JSONObject =
      JSONObject().apply {
        put("appVersionName", payload.appVersionName.trim().take(40))
        put("appVersionCode", payload.appVersionCode)
        put("androidVersion", payload.androidVersion.trim().take(32))
        put("androidSdkInt", payload.androidSdkInt)
        put("deviceManufacturer", payload.deviceManufacturer.trim().take(60))
        put("deviceModel", payload.deviceModel.trim().take(80))
        put("errorCategory", payload.errorCategory.wireValue)
        put("downloadStage", payload.downloadStage.wireValue)
        if (!payload.targetVersionName.isNullOrBlank()) {
          put("targetVersionName", payload.targetVersionName.trim().take(40))
        }
        if (payload.targetVersionCode != null && payload.targetVersionCode > 0) {
          put("targetVersionCode", payload.targetVersionCode)
        }
        if (payload.httpStatus != null && payload.httpStatus in 100..599) {
          put("httpStatus", payload.httpStatus)
        }
        put("timestampMs", payload.timestampMs)
        put("userDescription", payload.userDescription.replace(Regex("[\\r\\n\\t]+"), " ").trim().take(300))
      }
  }
}
