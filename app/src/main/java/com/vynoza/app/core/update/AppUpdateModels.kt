package com.vynoza.app.core.update

import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

enum class UpdateErrorCategory(
  val wireValue: String,
  val displayLabel: String,
) {
  NETWORK("network", "Network connection"),
  CERTIFICATE_TLS("certificate_tls", "Secure connection (SSL/TLS)"),
  TIMEOUT("timeout", "Connection timed out"),
  SERVER_HTTP("server_http", "Update server error"),
  STORAGE("storage", "Low storage"),
  CHECKSUM_MISMATCH("checksum_mismatch", "Integrity check failed"),
  INVALID_APK("invalid_apk", "Invalid package"),
  INSTALL_PERMISSION("install_permission", "Install permission"),
  INSTALLER_LAUNCH("installer_launch", "Installer error"),
  UNKNOWN("unknown", "Update error");

  companion object {
    fun fromWire(value: String?): UpdateErrorCategory {
      val normalized = value?.trim()?.lowercase().orEmpty()
      return entries.firstOrNull { it.wireValue == normalized } ?: UNKNOWN
    }
  }
}

enum class UpdateDownloadStage(
  val wireValue: String,
  val displayLabel: String,
) {
  CHECK_RELEASE("check_release", "Checking for updates"),
  FETCH_METADATA("fetch_metadata", "Reading release info"),
  DOWNLOAD_APK("download_apk", "Downloading APK"),
  VERIFY_APK("verify_apk", "Verifying package"),
  PERMISSION("permission", "Install permission"),
  INSTALL("install", "Opening installer");

  companion object {
    fun fromWire(value: String?): UpdateDownloadStage {
      val normalized = value?.trim()?.lowercase().orEmpty()
      return entries.firstOrNull { it.wireValue == normalized } ?: CHECK_RELEASE
    }
  }
}

class AppUpdateFailureException(
  val category: UpdateErrorCategory,
  val stage: UpdateDownloadStage,
  val userMessage: String,
  val httpStatus: Int? = null,
  cause: Throwable? = null,
) : IOException(userMessage, cause)

object UpdateErrorClassifier {
  private const val MAX_CAUSE_DEPTH = 8

  fun classify(
    throwable: Throwable,
    defaultStage: UpdateDownloadStage,
  ): AppUpdateFailureException {
    if (throwable is AppUpdateFailureException) {
      return throwable
    }

    var cursor: Throwable? = throwable
    var depth = 0
    while (cursor != null && depth < MAX_CAUSE_DEPTH) {
      when (cursor) {
        is AppUpdateFailureException -> return cursor
        is CertPathValidatorException,
        is CertificateException,
        is SSLHandshakeException,
        is SSLPeerUnverifiedException,
        is SSLException -> {
          return AppUpdateFailureException(
            category = UpdateErrorCategory.CERTIFICATE_TLS,
            stage = defaultStage,
            userMessage =
              "Could not establish a verified secure connection to the update server. " +
                "Check that your device date & time are correct, try another Wi-Fi or mobile network, " +
                "or update your device's system certificates.",
            cause = throwable,
          )
        }
        is SocketTimeoutException -> {
          return AppUpdateFailureException(
            category = UpdateErrorCategory.TIMEOUT,
            stage = defaultStage,
            userMessage =
              "The connection to the update server timed out. Check your internet speed and tap Retry.",
            cause = throwable,
          )
        }
        is UnknownHostException,
        is ConnectException,
        is SocketException -> {
          return AppUpdateFailureException(
            category = UpdateErrorCategory.NETWORK,
            stage = defaultStage,
            userMessage =
              "Unable to reach the update server. Check your internet connection and try again.",
            cause = throwable,
          )
        }
      }
      cursor = cursor.cause
      depth += 1
    }

    // Fallback check on class name / message strictly for mapping — never exposed to the user.
    val rawMessage = throwable.message?.lowercase().orEmpty()
    if (
      rawMessage.contains("certpath") ||
        rawMessage.contains("trust anchor") ||
        rawMessage.contains("certificate") ||
        rawMessage.contains("ssl") ||
        rawMessage.contains("tls")
    ) {
      return AppUpdateFailureException(
        category = UpdateErrorCategory.CERTIFICATE_TLS,
        stage = defaultStage,
        userMessage =
          "Could not establish a verified secure connection to the update server. " +
            "Check that your device date & time are correct, try another network, " +
            "or update your device's system certificates.",
        cause = throwable,
      )
    }

    if (throwable is IOException) {
      return AppUpdateFailureException(
        category = UpdateErrorCategory.NETWORK,
        stage = defaultStage,
        userMessage =
          when (defaultStage) {
            UpdateDownloadStage.DOWNLOAD_APK ->
              "The download was interrupted before it finished. Tap Retry Download to try again."
            else ->
              "A network error interrupted the update check. Check your connection and try again."
          },
        cause = throwable,
      )
    }

    return AppUpdateFailureException(
      category = UpdateErrorCategory.UNKNOWN,
      stage = defaultStage,
      userMessage =
        when (defaultStage) {
          UpdateDownloadStage.CHECK_RELEASE,
          UpdateDownloadStage.FETCH_METADATA ->
            "Unable to read update information right now. Please try again later."
          UpdateDownloadStage.DOWNLOAD_APK ->
            "Unable to download the update right now. Tap Retry Download to try again."
          UpdateDownloadStage.VERIFY_APK ->
            "The downloaded update could not be verified and was deleted for your safety."
          UpdateDownloadStage.PERMISSION ->
            "Unable to open Android install permission settings on this device."
          UpdateDownloadStage.INSTALL ->
            "Unable to launch the Android installer for this update."
        },
      cause = throwable,
    )
  }

  fun forHttpStatus(
    status: Int,
    stage: UpdateDownloadStage,
  ): AppUpdateFailureException {
    val message =
      when (status) {
        403, 429 ->
          "The update server is temporarily busy (code $status). Please wait a moment and try again."
        404 ->
          "The update package could not be found on the release server (code 404)."
        in 500..599 ->
          "The update server is temporarily unavailable (code $status). Please try again shortly."
        else ->
          "The update server returned an unexpected response (code $status). Please try again."
      }
    return AppUpdateFailureException(
      category = UpdateErrorCategory.SERVER_HTTP,
      stage = stage,
      userMessage = message,
      httpStatus = status,
    )
  }

  fun isTransientRetryable(category: UpdateErrorCategory): Boolean =
    category == UpdateErrorCategory.NETWORK || category == UpdateErrorCategory.TIMEOUT
}

data class AppReleaseInfo(
  val versionCode: Int?,
  val versionName: String,
  val tagName: String,
  val title: String,
  val releaseNotes: String,
  val apkDownloadUrl: String,
  val apkFileName: String,
  val apkSizeBytes: Long? = null,
  val sha256: String? = null,
  val publishedAt: String? = null,
  val htmlUrl: String? = null,
) {
  val formattedVersionLabel: String
    get() =
      if (versionCode != null) {
        "v$versionName (Build $versionCode)"
      } else {
        "v$versionName"
      }
}

sealed interface UpdateReportSubmitState {
  data object Idle : UpdateReportSubmitState
  data object Submitting : UpdateReportSubmitState
  data class Submitted(val reportId: String) : UpdateReportSubmitState
  data class Failed(val message: String) : UpdateReportSubmitState
}

sealed interface AppUpdateCheckResult {
  data class UpToDate(
    val currentVersionName: String,
    val currentVersionCode: Int,
    val statusMessage: String? = null,
  ) : AppUpdateCheckResult

  data class UpdateAvailable(val release: AppReleaseInfo) : AppUpdateCheckResult

  data class Error(
    val message: String,
    val category: UpdateErrorCategory = UpdateErrorCategory.UNKNOWN,
    val stage: UpdateDownloadStage = UpdateDownloadStage.CHECK_RELEASE,
    val httpStatus: Int? = null,
  ) : AppUpdateCheckResult
}

sealed interface AppUpdateUiState {
  data object Idle : AppUpdateUiState

  data object Checking : AppUpdateUiState

  data class UpToDate(
    val currentVersionName: String,
    val currentVersionCode: Int,
    val statusMessage: String? = null,
  ) : AppUpdateUiState

  data class UpdateAvailable(val release: AppReleaseInfo) : AppUpdateUiState

  data class Downloading(
    val release: AppReleaseInfo,
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val progress: Float?,
    val retryAttempt: Int = 0,
  ) : AppUpdateUiState

  data class Verifying(val release: AppReleaseInfo) : AppUpdateUiState

  data class NeedsInstallPermission(
    val release: AppReleaseInfo,
    val apkFile: File,
  ) : AppUpdateUiState

  data class ReadyToInstall(
    val release: AppReleaseInfo,
    val apkFile: File,
  ) : AppUpdateUiState

  data class Error(
    val message: String,
    val release: AppReleaseInfo? = null,
    val category: UpdateErrorCategory = UpdateErrorCategory.UNKNOWN,
    val stage: UpdateDownloadStage = UpdateDownloadStage.CHECK_RELEASE,
    val httpStatus: Int? = null,
    val timestampMs: Long = System.currentTimeMillis(),
  ) : AppUpdateUiState
}

object AppVersionComparator {
  fun isUpdateNewer(
    remote: AppReleaseInfo,
    currentVersionCode: Int,
    currentVersionName: String,
  ): Boolean {
    val remoteCode = remote.versionCode
    if (remoteCode != null) {
      return remoteCode > currentVersionCode
    }
    return compareSemanticVersions(remote.versionName, currentVersionName) > 0
  }

  fun compareSemanticVersions(a: String, b: String): Int {
    val partsA = parseNumericParts(a)
    val partsB = parseNumericParts(b)
    val count = maxOf(partsA.size, partsB.size)
    for (i in 0 until count) {
      val va = partsA.getOrElse(i) { 0 }
      val vb = partsB.getOrElse(i) { 0 }
      if (va != vb) return va.compareTo(vb)
    }
    return 0
  }

  private fun parseNumericParts(raw: String): List<Int> {
    val cleaned =
      raw
        .trim()
        .removePrefix("v")
        .removePrefix("V")
        .substringBefore('+')
        .substringBefore('-')
    return cleaned
      .split('.')
      .mapNotNull { segment ->
        val digits = segment.takeWhile { it.isDigit() }
        digits.toIntOrNull()
      }
  }
}
