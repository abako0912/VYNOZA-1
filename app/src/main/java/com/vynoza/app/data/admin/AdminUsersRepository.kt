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

enum class AdminUserFilter(val wireValue: String, val label: String) {
  ALL("all", "All"),
  ACTIVE("active", "Active"),
  RESTRICTED("restricted", "Restricted"),
  REPORTED("reported", "Reported"),
}

data class AdminManagedUser(
  val uid: String,
  val username: String,
  val displayName: String,
  val bio: String = "",
  val avatarUrl: String? = null,
  val email: String? = null,
  val discoverable: Boolean = true,
  val privateAccount: Boolean = false,
  val followersCount: Int = 0,
  val followingCount: Int = 0,
  val videosCount: Int = 0,
  val createdAtMs: Long = 0L,
  val updatedAtMs: Long = 0L,
  val lastLoginAtMs: Long? = null,
  val accountStatus: String = "active",
  val authDisabled: Boolean = false,
  val restrictedReason: String = "",
  val restrictedAtMs: Long? = null,
  val restrictedByUid: String? = null,
  val reportsCount: Int = 0,
  val accountTier: String = "standard",
) {
  val isRestricted: Boolean
    get() = accountStatus.equals("restricted", ignoreCase = true) || authDisabled
}

data class AdminUsersPage(
  val totalUsers: Int,
  val activeUsers: Int,
  val restrictedUsers: Int,
  val reportedUsers: Int,
  val filteredTotal: Int,
  val hasReportsData: Boolean,
  val authLookupAvailable: Boolean,
  val users: List<AdminManagedUser>,
  val nextOffset: Int? = null,
)

data class AdminUserPublicPost(
  val videoId: String,
  val caption: String,
  val visibility: String,
  val status: String,
  val likesCount: Int,
  val commentsCount: Int,
  val sharesCount: Int,
  val playbackUrl: String?,
  val createdAtMs: Long,
)

data class AdminUserReport(
  val reportId: String,
  val targetUserId: String,
  val reporterUserId: String,
  val reason: String,
  val status: String,
  val createdAtMs: Long,
)

data class AdminUserDetail(
  val user: AdminManagedUser,
  val posts: List<AdminUserPublicPost>,
  val reports: List<AdminUserReport>,
  val authLookupAvailable: Boolean,
)

data class AdminUserStatusChange(
  val userId: String,
  val accountStatus: String,
  val authDisabled: Boolean,
  val reason: String,
  val updatedAtMs: Long,
)

interface AdminUsersSource {
  suspend fun listUsers(
    query: String = "",
    filter: AdminUserFilter = AdminUserFilter.ALL,
    limit: Int = DEFAULT_PAGE_LIMIT,
    offset: Int = 0,
  ): Result<AdminUsersPage>

  suspend fun getUserDetail(userId: String): Result<AdminUserDetail>

  suspend fun restrictUser(userId: String, reason: String): Result<AdminUserStatusChange>

  suspend fun restoreUser(userId: String): Result<AdminUserStatusChange>

  companion object {
    const val DEFAULT_PAGE_LIMIT = 25
  }
}

class WorkerAdminUsersRepository(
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
) : AdminUsersSource {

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
          message = "Sign in as the VYNOZA owner to access User Management.",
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
      val errorMsg = parsed?.optString("error").orEmpty().ifBlank {
        "User management request failed (HTTP ${response.code})."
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

  override suspend fun listUsers(
    query: String,
    filter: AdminUserFilter,
    limit: Int,
    offset: Int,
  ): Result<AdminUsersPage> =
    withContext(ioDispatcher) {
      runCatching {
        val payload = JSONObject().apply {
          put("query", query.trim().take(80))
          put("filter", filter.wireValue)
          put("limit", limit.coerceIn(1, 50))
          put("offset", offset.coerceAtLeast(0))
        }
        val raw = executeAuthorizedPost("/admin/users/list", payload)
        parseUsersPage(JSONObject(raw))
      }.fold(
        onSuccess = { Result.success(it) },
        onFailure = { Result.failure(toTypedException(it)) },
      )
    }

  override suspend fun getUserDetail(userId: String): Result<AdminUserDetail> =
    withContext(ioDispatcher) {
      runCatching {
        val payload = JSONObject().put("userId", userId.trim())
        val raw = executeAuthorizedPost("/admin/users/detail", payload)
        val json = JSONObject(raw)
        val userJson = json.getJSONObject("user")
        val postsArray = json.optJSONArray("posts") ?: JSONArray()
        val reportsArray = json.optJSONArray("reports") ?: JSONArray()
        AdminUserDetail(
          user = parseUser(userJson),
          posts = (0 until postsArray.length()).map { idx -> parsePost(postsArray.getJSONObject(idx)) },
          reports = (0 until reportsArray.length()).map { idx -> parseReport(reportsArray.getJSONObject(idx)) },
          authLookupAvailable = json.optBoolean("authLookupAvailable", false),
        )
      }.fold(
        onSuccess = { Result.success(it) },
        onFailure = { Result.failure(toTypedException(it)) },
      )
    }

  override suspend fun restrictUser(userId: String, reason: String): Result<AdminUserStatusChange> =
    withContext(ioDispatcher) {
      runCatching {
        val payload = JSONObject().apply {
          put("userId", userId.trim())
          put("reason", reason.trim().take(240))
        }
        val raw = executeAuthorizedPost("/admin/users/restrict", payload)
        parseStatusChange(JSONObject(raw))
      }.fold(
        onSuccess = { Result.success(it) },
        onFailure = { Result.failure(toTypedException(it)) },
      )
    }

  override suspend fun restoreUser(userId: String): Result<AdminUserStatusChange> =
    withContext(ioDispatcher) {
      runCatching {
        val payload = JSONObject().put("userId", userId.trim())
        val raw = executeAuthorizedPost("/admin/users/restore", payload)
        parseStatusChange(JSONObject(raw))
      }.fold(
        onSuccess = { Result.success(it) },
        onFailure = { Result.failure(toTypedException(it)) },
      )
    }

  private fun parseUsersPage(json: JSONObject): AdminUsersPage {
    val usersArray = json.optJSONArray("users") ?: JSONArray()
    val users = (0 until usersArray.length()).map { idx -> parseUser(usersArray.getJSONObject(idx)) }
    val nextOffset = if (json.has("nextOffset") && !json.isNull("nextOffset")) json.optInt("nextOffset") else null
    return AdminUsersPage(
      totalUsers = json.optInt("totalUsers", users.size),
      activeUsers = json.optInt("activeUsers", users.count { !it.isRestricted }),
      restrictedUsers = json.optInt("restrictedUsers", users.count { it.isRestricted }),
      reportedUsers = json.optInt("reportedUsers", users.count { it.reportsCount > 0 }),
      filteredTotal = json.optInt("filteredTotal", users.size),
      hasReportsData = json.optBoolean("hasReportsData", false),
      authLookupAvailable = json.optBoolean("authLookupAvailable", false),
      users = users,
      nextOffset = nextOffset,
    )
  }

  private fun parseUser(json: JSONObject): AdminManagedUser =
    AdminManagedUser(
      uid = json.optString("uid", ""),
      username = json.optString("username", ""),
      displayName = json.optString("displayName", "VYNOZA User"),
      bio = json.optString("bio", ""),
      avatarUrl = json.optString("avatarUrl").takeIf { it.isNotBlank() && it != "null" },
      email = json.optString("email").takeIf { it.isNotBlank() && it != "null" },
      discoverable = json.optBoolean("discoverable", true),
      privateAccount = json.optBoolean("privateAccount", false),
      followersCount = json.optInt("followersCount", 0).coerceAtLeast(0),
      followingCount = json.optInt("followingCount", 0).coerceAtLeast(0),
      videosCount = json.optInt("videosCount", 0).coerceAtLeast(0),
      createdAtMs = json.optLong("createdAtMs", 0L),
      updatedAtMs = json.optLong("updatedAtMs", 0L),
      lastLoginAtMs = if (json.has("lastLoginAtMs") && !json.isNull("lastLoginAtMs")) json.optLong("lastLoginAtMs") else null,
      accountStatus = json.optString("accountStatus", "active"),
      authDisabled = json.optBoolean("authDisabled", false),
      restrictedReason = json.optString("restrictedReason", ""),
      restrictedAtMs = if (json.has("restrictedAtMs") && !json.isNull("restrictedAtMs")) json.optLong("restrictedAtMs") else null,
      restrictedByUid = json.optString("restrictedByUid").takeIf { it.isNotBlank() && it != "null" },
      reportsCount = json.optInt("reportsCount", 0).coerceAtLeast(0),
      accountTier = json.optString("accountTier", "standard"),
    )

  private fun parsePost(json: JSONObject): AdminUserPublicPost =
    AdminUserPublicPost(
      videoId = json.optString("videoId", ""),
      caption = json.optString("caption", ""),
      visibility = json.optString("visibility", "public"),
      status = json.optString("status", "ready"),
      likesCount = json.optInt("likesCount", 0).coerceAtLeast(0),
      commentsCount = json.optInt("commentsCount", 0).coerceAtLeast(0),
      sharesCount = json.optInt("sharesCount", 0).coerceAtLeast(0),
      playbackUrl = json.optString("playbackUrl").takeIf { it.isNotBlank() && it != "null" },
      createdAtMs = json.optLong("createdAtMs", 0L),
    )

  private fun parseReport(json: JSONObject): AdminUserReport =
    AdminUserReport(
      reportId = json.optString("reportId", ""),
      targetUserId = json.optString("targetUserId", ""),
      reporterUserId = json.optString("reporterUserId", ""),
      reason = json.optString("reason", "Unspecified report"),
      status = json.optString("status", "open"),
      createdAtMs = json.optLong("createdAtMs", 0L),
    )

  private fun parseStatusChange(json: JSONObject): AdminUserStatusChange =
    AdminUserStatusChange(
      userId = json.optString("userId", ""),
      accountStatus = json.optString("accountStatus", "active"),
      authDisabled = json.optBoolean("authDisabled", false),
      reason = json.optString("reason", ""),
      updatedAtMs = json.optLong("updatedAtMs", 0L),
    )

  private fun toTypedException(err: Throwable): Throwable =
    when (err) {
      is AdminVerificationException -> err
      is IOException -> AdminVerificationException(
        reason = AdminVerificationFailureReason.NETWORK_ERROR,
        message = err.localizedMessage ?: "Network error contacting VYNOZA backend.",
        cause = err,
      )
      else -> AdminVerificationException(
        reason = AdminVerificationFailureReason.SERVER_ERROR,
        message = err.localizedMessage ?: "Unexpected error processing user management response.",
        cause = err,
      )
    }

  private companion object {
    val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
  }
}
