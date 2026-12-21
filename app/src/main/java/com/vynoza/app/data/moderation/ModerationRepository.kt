package com.vynoza.app.data.moderation

import android.content.Context
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.vynoza.app.BuildConfig
import com.vynoza.app.data.music.AdminVerificationException
import com.vynoza.app.data.music.AdminVerificationFailureReason
import com.vynoza.app.data.preferences.VynozaPreferencesProvider
import com.vynoza.app.push.PushDispatchClient
import java.io.IOException
import java.util.concurrent.TimeUnit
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

enum class ReportReason(val wireValue: String) {
  SPAM("Spam"),
  HARASSMENT("Harassment or bullying"),
  HATE_OR_ABUSE("Hate or abusive content"),
  SEXUAL_OR_INAPPROPRIATE("Sexual or inappropriate content"),
  VIOLENCE("Violence"),
  IMPERSONATION("Impersonation"),
  OTHER("Other"),
}

enum class ReportTargetType(val wireValue: String) {
  VIDEO("video"),
  USER("user"),
}

enum class ModerationStatusTab(val wireValue: String, val label: String) {
  NEW("new", "New"),
  REVIEWED("reviewed", "Reviewed"),
  DISMISSED("dismissed", "Dismissed"),
  ACTIONED("actioned", "Actioned"),
}

enum class ModerationAction(val wireValue: String, val label: String) {
  MARK_REVIEWED("mark_reviewed", "Mark Reviewed"),
  DISMISS("dismiss", "Dismiss"),
  MARK_ACTIONED("mark_actioned", "Mark Actioned"),
  HIDE_VIDEO("hide_video", "Hide Video"),
  RESTORE_VIDEO("restore_video", "Restore Video"),
  RESTRICT_USER("restrict_user", "Restrict Account"),
  RESTORE_USER("restore_user", "Restore Account"),
}

data class ModerationReportCounts(
  val newCount: Int = 0,
  val reviewedCount: Int = 0,
  val dismissedCount: Int = 0,
  val actionedCount: Int = 0,
  val allCount: Int = 0,
) {
  fun countFor(tab: ModerationStatusTab): Int =
    when (tab) {
      ModerationStatusTab.NEW -> newCount
      ModerationStatusTab.REVIEWED -> reviewedCount
      ModerationStatusTab.DISMISSED -> dismissedCount
      ModerationStatusTab.ACTIONED -> actionedCount
    }
}

data class ModerationReportItem(
  val reportId: String,
  val targetType: ReportTargetType,
  val targetUserId: String,
  val targetVideoId: String?,
  val targetUsername: String,
  val targetDisplayName: String,
  val targetAvatarUrl: String?,
  val targetAccountStatus: String,
  val reporterUserId: String,
  val reporterUsername: String,
  val reporterDisplayName: String,
  val reason: String,
  val details: String,
  val status: ModerationStatusTab,
  val moderatorNote: String,
  val lastAction: String?,
  val videoCaption: String?,
  val videoVisibility: String?,
  val videoModerationHidden: Boolean,
  val videoExists: Boolean,
  val createdAtMs: Long,
  val updatedAtMs: Long,
) {
  val isTargetRestricted: Boolean
    get() = targetAccountStatus.equals("restricted", ignoreCase = true)
}

data class ModerationInboxPage(
  val filter: ModerationStatusTab,
  val counts: ModerationReportCounts,
  val reports: List<ModerationReportItem>,
)

data class ModerationActionResult(
  val reportId: String,
  val status: ModerationStatusTab,
  val action: String,
  val videoModerationHidden: Boolean?,
  val targetAccountStatus: String?,
  val updatedAtMs: Long,
)

interface ModerationSource {
  suspend fun submitReport(
    targetType: ReportTargetType,
    targetUserId: String,
    targetVideoId: String? = null,
    reason: ReportReason,
    details: String = "",
  ): Result<String>

  suspend fun listReports(status: ModerationStatusTab): Result<ModerationInboxPage>

  suspend fun performAction(
    reportId: String,
    action: ModerationAction,
    note: String = "",
  ): Result<ModerationActionResult>
}

class WorkerModerationRepository(
  context: Context,
  private val auth: FirebaseAuth? = null,
  private val workerBaseUrl: String = BuildConfig.VYNOZA_PUSH_WORKER_URL,
  private val httpClient: OkHttpClient =
    OkHttpClient.Builder()
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(30, TimeUnit.SECONDS)
      .writeTimeout(30, TimeUnit.SECONDS)
      .build(),
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ModerationSource {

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
          message = "Unable to verify Firebase session token.",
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
        message = "Unable to reach VYNOZA moderation server. Check your connection.",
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
        503 -> AdminVerificationFailureReason.SERVER_ERROR
        else -> AdminVerificationFailureReason.SERVER_ERROR
      }
    return AdminVerificationException(
      reason = reason,
      httpStatus = status,
      errorCode = errorCode,
      message = serverMessage ?: "Moderation request failed ($status).",
    )
  }

  override suspend fun submitReport(
    targetType: ReportTargetType,
    targetUserId: String,
    targetVideoId: String?,
    reason: ReportReason,
    details: String,
  ): Result<String> = runCatching {
    val payload =
      JSONObject().apply {
        put("targetType", targetType.wireValue)
        put("reason", reason.wireValue)
        put("details", details.trim().take(500))
        if (targetType == ReportTargetType.VIDEO) {
          put("targetVideoId", targetVideoId?.trim().orEmpty())
        } else {
          put("targetUserId", targetUserId.trim())
        }
      }
    val raw = executeAuthorizedPost("/reports/submit", payload)
    JSONObject(raw).optString("reportId").ifBlank { "submitted" }
  }

  override suspend fun listReports(status: ModerationStatusTab): Result<ModerationInboxPage> =
    runCatching {
      val payload = JSONObject().apply { put("status", status.wireValue) }
      val raw = executeAuthorizedPost("/admin/moderation/list", payload)
      val json = JSONObject(raw)
      val countsObj = json.optJSONObject("counts") ?: JSONObject()
      val counts =
        ModerationReportCounts(
          newCount = countsObj.optInt("new", 0),
          reviewedCount = countsObj.optInt("reviewed", 0),
          dismissedCount = countsObj.optInt("dismissed", 0),
          actionedCount = countsObj.optInt("actioned", 0),
          allCount = countsObj.optInt("all", 0),
        )
      val reportsArr = json.optJSONArray("reports") ?: JSONArray()
      val items = buildList {
        for (i in 0 until reportsArr.length()) {
          val obj = reportsArr.optJSONObject(i) ?: continue
          add(parseReportItem(obj))
        }
      }
      ModerationInboxPage(filter = status, counts = counts, reports = items)
    }

  override suspend fun performAction(
    reportId: String,
    action: ModerationAction,
    note: String,
  ): Result<ModerationActionResult> = runCatching {
    val payload =
      JSONObject().apply {
        put("reportId", reportId.trim())
        put("action", action.wireValue)
        if (note.isNotBlank()) put("note", note.trim().take(300))
      }
    val raw = executeAuthorizedPost("/admin/moderation/action", payload)
    val json = JSONObject(raw)
    ModerationActionResult(
      reportId = json.optString("reportId", reportId),
      status = parseStatusTab(json.optString("status", "actioned")),
      action = json.optString("action", action.wireValue),
      videoModerationHidden = if (json.has("videoModerationHidden") && !json.isNull("videoModerationHidden")) {
        json.optBoolean("videoModerationHidden")
      } else null,
      targetAccountStatus = json.optString("targetAccountStatus").takeIf { it.isNotBlank() && it != "null" },
      updatedAtMs = json.optLong("updatedAtMs", System.currentTimeMillis()),
    )
  }

  private fun parseStatusTab(raw: String): ModerationStatusTab =
    when (raw.trim().lowercase()) {
      "reviewed" -> ModerationStatusTab.REVIEWED
      "dismissed" -> ModerationStatusTab.DISMISSED
      "actioned" -> ModerationStatusTab.ACTIONED
      else -> ModerationStatusTab.NEW
    }

  private fun parseReportItem(obj: JSONObject): ModerationReportItem {
    val targetVideoId = obj.optString("targetVideoId").takeIf { it.isNotBlank() && it != "null" }
    val targetType =
      if (obj.optString("targetType").equals("video", ignoreCase = true) || targetVideoId != null) {
        ReportTargetType.VIDEO
      } else {
        ReportTargetType.USER
      }
    return ModerationReportItem(
      reportId = obj.optString("reportId"),
      targetType = targetType,
      targetUserId = obj.optString("targetUserId"),
      targetVideoId = targetVideoId,
      targetUsername = obj.optString("targetUsername"),
      targetDisplayName = obj.optString("targetDisplayName"),
      targetAvatarUrl = obj.optString("targetAvatarUrl").takeIf { it.isNotBlank() && it != "null" },
      targetAccountStatus = obj.optString("targetAccountStatus", "active"),
      reporterUserId = obj.optString("reporterUserId"),
      reporterUsername = obj.optString("reporterUsername"),
      reporterDisplayName = obj.optString("reporterDisplayName"),
      reason = obj.optString("reason", "Other"),
      details = obj.optString("details"),
      status = parseStatusTab(obj.optString("status", "new")),
      moderatorNote = obj.optString("moderatorNote"),
      lastAction = obj.optString("lastAction").takeIf { it.isNotBlank() && it != "null" },
      videoCaption = obj.optString("videoCaption").takeIf { !obj.isNull("videoCaption") },
      videoVisibility = obj.optString("videoVisibility").takeIf { it.isNotBlank() && it != "null" },
      videoModerationHidden = obj.optBoolean("videoModerationHidden", false),
      videoExists = obj.optBoolean("videoExists", false),
      createdAtMs = obj.optLong("createdAtMs", 0L),
      updatedAtMs = obj.optLong("updatedAtMs", 0L),
    )
  }

  private companion object {
    val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
  }
}
