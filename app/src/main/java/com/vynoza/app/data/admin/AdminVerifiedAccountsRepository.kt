package com.vynoza.app.data.admin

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

data class AdminVerifiedAccount(
  val uid: String,
  val username: String,
  val displayName: String,
  val avatarUrl: String? = null,
  val isVerified: Boolean = false,
  val isOwnerProtected: Boolean = false,
  val verifiedSource: String = "none",
  val verifiedByUid: String? = null,
  val verifiedAtMs: Long? = null,
)

data class AdminVerificationAuditEntry(
  val auditId: String,
  val actorUid: String,
  val actorUsername: String? = null,
  val targetUserId: String,
  val targetUsername: String? = null,
  val action: String,
  val note: String = "",
  val createdAtMs: Long = 0L,
)

data class AdminVerifiedAccountsSnapshot(
  val totalVerified: Int,
  val verifiedAccounts: List<AdminVerifiedAccount>,
  val searchResults: List<AdminVerifiedAccount>,
  val auditLogs: List<AdminVerificationAuditEntry>,
)

data class AdminVerifiedMutationResult(
  val userId: String,
  val isVerified: Boolean,
  val isOwnerProtected: Boolean,
  val verifiedSource: String = "none",
  val actorUid: String? = null,
  val updatedAtMs: Long = 0L,
  val alreadyVerified: Boolean = false,
)

interface AdminVerifiedAccountsSource {
  suspend fun listVerifiedAccounts(
    query: String = "",
    limit: Int = DEFAULT_LIMIT,
  ): Result<AdminVerifiedAccountsSnapshot>

  suspend fun grantVerification(
    userId: String,
    note: String = "",
  ): Result<AdminVerifiedMutationResult>

  suspend fun revokeVerification(
    userId: String,
    note: String = "",
  ): Result<AdminVerifiedMutationResult>

  companion object {
    const val DEFAULT_LIMIT = 50
  }
}

class WorkerAdminVerifiedAccountsRepository(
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
) : AdminVerifiedAccountsSource {

  private val appContext = context.applicationContext

  private suspend fun resolveWorkerAuth(
    forceRefreshToken: Boolean = false,
  ): Result<Triple<String, String, String>> {
    val cleanBase =
      PushDispatchClient.resolveConfiguredWorkerUrl(workerBaseUrl)?.removeSuffix("/notify")
        ?: return Result.failure(
          AdminVerificationException(
            reason = AdminVerificationFailureReason.SERVER_ERROR,
            errorCode = "worker_url_missing",
            message = "VYNOZA Worker URL is not configured.",
          )
        )
    val resolvedAuth = auth ?: runCatching { Firebase.auth }.getOrNull()
    val user =
      resolvedAuth?.currentUser
        ?: return Result.failure(
          AdminVerificationException(
            reason = AdminVerificationFailureReason.AUTH_REQUIRED,
            errorCode = "no_signed_in_user",
            message = "Sign in as the VYNOZA owner to manage verified accounts.",
          )
        )
    val idToken =
      runCatching { user.getIdToken(forceRefreshToken).await()?.token?.trim().orEmpty() }
        .getOrDefault("")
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
      runCatching { VynozaPreferencesProvider.get(appContext).getOrCreateInstallationId() }
        .getOrDefault("")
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
        val (retryBase, retryToken, retryInst) =
          resolveWorkerAuth(forceRefreshToken = true).getOrThrow()
        postJson(retryBase, path, bodyJson, retryToken, retryInst)
      } else {
        throw err
      }
    }
  }

  private fun postJson(
    baseUrl: String,
    path: String,
    bodyJson: JSONObject,
    idToken: String,
    installationId: String,
  ): String {
    val url = "${baseUrl.trimEnd('/')}$path"
    val request =
      Request.Builder()
        .url(url)
        .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
        .header("Authorization", "Bearer $idToken")
        .apply {
          if (installationId.isNotBlank()) {
            header("x-vynoza-installation-id", installationId)
          }
        }
        .build()

    httpClient.newCall(request).execute().use { response ->
      val bodyText = response.body?.string().orEmpty()
      if (response.isSuccessful) {
        return bodyText
      }
      val parsed = runCatching { JSONObject(bodyText) }.getOrNull()
      val errorMsg =
        parsed?.optString("error").orEmpty().ifBlank {
          "Verified accounts request failed (HTTP ${response.code})."
        }
      val errorCode = parsed?.optString("code")?.takeIf { it.isNotBlank() }
      val reason =
        when (response.code) {
          401 -> {
            if (errorCode == "session_not_registered" || errorCode == "session_revoked") {
              AdminVerificationFailureReason.SESSION_NOT_REGISTERED
            } else {
              AdminVerificationFailureReason.AUTH_REQUIRED
            }
          }
          403 -> AdminVerificationFailureReason.FORBIDDEN
          else -> AdminVerificationFailureReason.SERVER_ERROR
        }
      throw AdminVerificationException(
        reason = reason,
        httpStatus = response.code,
        errorCode = errorCode,
        message = errorMsg,
      )
    }
  }

  override suspend fun listVerifiedAccounts(
    query: String,
    limit: Int,
  ): Result<AdminVerifiedAccountsSnapshot> =
    withContext(ioDispatcher) {
      runCatching {
        val payload =
          JSONObject().apply {
            put("query", query.trim().take(80))
            put("limit", limit.coerceIn(1, 100))
          }
        val raw = executeAuthorizedPost("/admin/verified/list", payload)
        parseSnapshot(JSONObject(raw))
      }.fold(
        onSuccess = { Result.success(it) },
        onFailure = { Result.failure(toTypedException(it)) },
      )
    }

  override suspend fun grantVerification(
    userId: String,
    note: String,
  ): Result<AdminVerifiedMutationResult> =
    withContext(ioDispatcher) {
      runCatching {
        val payload =
          JSONObject().apply {
            put("userId", userId.trim())
            if (note.isNotBlank()) {
              put("note", note.trim().take(200))
            }
          }
        val raw = executeAuthorizedPost("/admin/verified/grant", payload)
        parseMutation(JSONObject(raw), defaultVerified = true)
      }.fold(
        onSuccess = { Result.success(it) },
        onFailure = { Result.failure(toTypedException(it)) },
      )
    }

  override suspend fun revokeVerification(
    userId: String,
    note: String,
  ): Result<AdminVerifiedMutationResult> =
    withContext(ioDispatcher) {
      runCatching {
        val payload =
          JSONObject().apply {
            put("userId", userId.trim())
            if (note.isNotBlank()) {
              put("note", note.trim().take(200))
            }
          }
        val raw = executeAuthorizedPost("/admin/verified/revoke", payload)
        parseMutation(JSONObject(raw), defaultVerified = false)
      }.fold(
        onSuccess = { Result.success(it) },
        onFailure = { Result.failure(toTypedException(it)) },
      )
    }

  private fun parseSnapshot(json: JSONObject): AdminVerifiedAccountsSnapshot {
    val verifiedArray = json.optJSONArray("verifiedAccounts") ?: JSONArray()
    val searchArray = json.optJSONArray("searchResults") ?: JSONArray()
    val auditArray = json.optJSONArray("auditLogs") ?: JSONArray()
    val verified =
      (0 until verifiedArray.length()).map { idx -> parseAccount(verifiedArray.getJSONObject(idx)) }
    val search =
      (0 until searchArray.length()).map { idx -> parseAccount(searchArray.getJSONObject(idx)) }
    val audit =
      (0 until auditArray.length()).map { idx -> parseAuditEntry(auditArray.getJSONObject(idx)) }
    return AdminVerifiedAccountsSnapshot(
      totalVerified = json.optInt("totalVerified", verified.size).coerceAtLeast(0),
      verifiedAccounts = verified,
      searchResults = search,
      auditLogs = audit,
    )
  }

  private fun parseAccount(json: JSONObject): AdminVerifiedAccount =
    AdminVerifiedAccount(
      uid = json.optString("uid", ""),
      username = json.optString("username", ""),
      displayName = json.optString("displayName", "VYNOZA User"),
      avatarUrl = json.optString("avatarUrl").takeIf { it.isNotBlank() && it != "null" },
      isVerified = json.optBoolean("isVerified", false),
      isOwnerProtected = json.optBoolean("isOwnerProtected", false),
      verifiedSource = json.optString("verifiedSource", "none"),
      verifiedByUid = json.optString("verifiedByUid").takeIf { it.isNotBlank() && it != "null" },
      verifiedAtMs =
        if (json.has("verifiedAtMs") && !json.isNull("verifiedAtMs")) {
          json.optLong("verifiedAtMs")
        } else {
          null
        },
    )

  private fun parseAuditEntry(json: JSONObject): AdminVerificationAuditEntry =
    AdminVerificationAuditEntry(
      auditId = json.optString("auditId", ""),
      actorUid = json.optString("actorUid", ""),
      actorUsername = json.optString("actorUsername").takeIf { it.isNotBlank() && it != "null" },
      targetUserId = json.optString("targetUserId", ""),
      targetUsername = json.optString("targetUsername").takeIf { it.isNotBlank() && it != "null" },
      action = json.optString("action", ""),
      note = json.optString("note", ""),
      createdAtMs = json.optLong("createdAtMs", 0L),
    )

  private fun parseMutation(json: JSONObject, defaultVerified: Boolean): AdminVerifiedMutationResult =
    AdminVerifiedMutationResult(
      userId = json.optString("userId", ""),
      isVerified = json.optBoolean("isVerified", defaultVerified),
      isOwnerProtected = json.optBoolean("isOwnerProtected", false),
      verifiedSource = json.optString("verifiedSource", if (defaultVerified) "admin_grant" else "none"),
      actorUid =
        json.optString(if (defaultVerified) "verifiedByUid" else "revokedByUid")
          .takeIf { it.isNotBlank() && it != "null" },
      updatedAtMs =
        if (defaultVerified) json.optLong("verifiedAtMs", 0L) else json.optLong("updatedAtMs", 0L),
      alreadyVerified = json.optBoolean("alreadyVerified", false),
    )

  private fun toTypedException(err: Throwable): Throwable =
    when (err) {
      is AdminVerificationException -> err
      is IOException ->
        AdminVerificationException(
          reason = AdminVerificationFailureReason.NETWORK_ERROR,
          message = err.localizedMessage ?: "Network error contacting VYNOZA backend.",
          cause = err,
        )
      else ->
        AdminVerificationException(
          reason = AdminVerificationFailureReason.SERVER_ERROR,
          message = err.localizedMessage ?: "Unexpected error processing verified accounts response.",
          cause = err,
        )
    }

  private companion object {
    val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
  }
}
