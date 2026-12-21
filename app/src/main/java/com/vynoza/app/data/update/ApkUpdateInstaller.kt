package com.vynoza.app.data.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.FileProvider
import com.vynoza.app.core.update.AppReleaseInfo
import com.vynoza.app.core.update.AppUpdateFailureException
import com.vynoza.app.core.update.UpdateDownloadStage
import com.vynoza.app.core.update.UpdateErrorCategory
import com.vynoza.app.core.update.UpdateErrorClassifier
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

interface ApkInstallerPort {
  suspend fun downloadAndVerifyApk(
    context: Context,
    release: AppReleaseInfo,
    currentVersionCode: Int,
    onProgress: (downloadedBytes: Long, totalBytes: Long?, progress: Float?) -> Unit,
  ): Result<File>

  fun canRequestPackageInstalls(context: Context): Boolean

  fun launchUnknownSourcesSettings(context: Context): Result<Unit>

  fun launchPackageInstaller(context: Context, apkFile: File): Result<Unit>
}

class AndroidApkUpdateInstaller(
  private val client: OkHttpClient = defaultDownloadClient(),
  private val maxTransientRetries: Int = DEFAULT_MAX_TRANSIENT_RETRIES,
  private val retryDelayMs: Long = DEFAULT_RETRY_DELAY_MS,
) : ApkInstallerPort {

  override suspend fun downloadAndVerifyApk(
    context: Context,
    release: AppReleaseInfo,
    currentVersionCode: Int,
    onProgress: (downloadedBytes: Long, totalBytes: Long?, progress: Float?) -> Unit,
  ): Result<File> =
    withContext(Dispatchers.IO) {
      var activeCall: Call? = null
      var partFile: File? = null
      var currentStage = UpdateDownloadStage.DOWNLOAD_APK
      try {
        if (!UpdateNetworkSecurity.isSafeHttpsUrl(release.apkDownloadUrl)) {
          return@withContext Result.failure(
            AppUpdateFailureException(
              category = UpdateErrorCategory.CERTIFICATE_TLS,
              stage = UpdateDownloadStage.DOWNLOAD_APK,
              userMessage = "Update download blocked because the link does not use secure HTTPS.",
            )
          )
        }

        ensureEnoughStorageForApk(context, release.apkSizeBytes).getOrThrow()

        val updatesDir = File(context.cacheDir, UPDATES_CACHE_DIR).apply { mkdirs() }
        val safeName =
          release.apkFileName
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .ifBlank { "vynoza-update.apk" }
        val finalFile = File(updatesDir, safeName)
        partFile = File(updatesDir, "$safeName.part")

        var attempt = 0
        var lastError: AppUpdateFailureException? = null

        while (attempt <= maxTransientRetries) {
          currentCoroutineContext().ensureActive()
          safeDelete(partFile)
          currentStage = UpdateDownloadStage.DOWNLOAD_APK
          var downloadedBytes = 0L
          var serverContentLength: Long? = null

          try {
            val request =
              Request.Builder()
                .url(release.apkDownloadUrl)
                .header("Accept", "application/vnd.android.package-archive, application/octet-stream")
                .header("User-Agent", "VYNOZA-Android")
                .get()
                .build()

            val call = client.newCall(request)
            activeCall = call

            call.execute().use { response ->
              if (!response.isSuccessful) {
                throw UpdateErrorClassifier.forHttpStatus(
                  status = response.code,
                  stage = UpdateDownloadStage.DOWNLOAD_APK,
                )
              }
              val body =
                response.body
                  ?: throw AppUpdateFailureException(
                    category = UpdateErrorCategory.NETWORK,
                    stage = UpdateDownloadStage.DOWNLOAD_APK,
                    userMessage = "The update server returned an empty file. Please try again.",
                  )

              serverContentLength = body.contentLength().takeIf { it > 0L }
              val expectedTotal = serverContentLength ?: release.apkSizeBytes

              body.byteStream().use { input ->
                FileOutputStream(partFile).use { output ->
                  val buffer = ByteArray(BUFFER_SIZE_BYTES)
                  var lastProgressPct = -1

                  while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                    downloadedBytes += read

                    val pctFraction =
                      expectedTotal?.takeIf { it > 0L }?.let { total ->
                        (downloadedBytes.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
                      }
                    val pctInt = pctFraction?.let { (it * 100).toInt() } ?: -1
                    if (pctInt != lastProgressPct || pctFraction == null) {
                      lastProgressPct = pctInt
                      onProgress(downloadedBytes, expectedTotal, pctFraction)
                    }
                  }
                  output.flush()
                }
              }
            }

            if (serverContentLength != null && downloadedBytes != serverContentLength) {
              throw AppUpdateFailureException(
                category = UpdateErrorCategory.NETWORK,
                stage = UpdateDownloadStage.DOWNLOAD_APK,
                userMessage =
                  "The update download was interrupted before completing. Tap Retry Download to try again.",
              )
            }

            lastError = null
            break
          } catch (e: CancellationException) {
            runCatching { activeCall?.cancel() }
            safeDelete(partFile)
            throw e
          } catch (e: Exception) {
            safeDelete(partFile)
            val classified = UpdateErrorClassifier.classify(e, UpdateDownloadStage.DOWNLOAD_APK)
            lastError = classified
            if (
              attempt < maxTransientRetries &&
                UpdateErrorClassifier.isTransientRetryable(classified.category)
            ) {
              attempt += 1
              if (retryDelayMs > 0L) delay(retryDelayMs)
              continue
            }
            throw classified
          }
        }

        if (lastError != null) {
          throw lastError
        }

        currentCoroutineContext().ensureActive()
        currentStage = UpdateDownloadStage.VERIFY_APK
        verifyDownloadedApk(
          context = context,
          apkFile = partFile,
          release = release,
          currentVersionCode = currentVersionCode,
        ).getOrThrow()

        if (finalFile.exists()) {
          finalFile.delete()
        }
        if (!partFile.renameTo(finalFile)) {
          partFile.copyTo(finalFile, overwrite = true)
          partFile.delete()
        }

        Result.success(finalFile)
      } catch (e: CancellationException) {
        runCatching { activeCall?.cancel() }
        safeDelete(partFile)
        throw e
      } catch (e: Exception) {
        safeDelete(partFile)
        val classified = UpdateErrorClassifier.classify(e, currentStage)
        Result.failure(classified)
      }
    }

  override fun canRequestPackageInstalls(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      context.packageManager.canRequestPackageInstalls()
    } else {
      true
    }
  }

  override fun launchUnknownSourcesSettings(context: Context): Result<Unit> =
    runCatching {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val intent =
          Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
          ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          }
        context.startActivity(intent)
      }
    }.recoverCatching { err ->
      throw AppUpdateFailureException(
        category = UpdateErrorCategory.INSTALL_PERMISSION,
        stage = UpdateDownloadStage.PERMISSION,
        userMessage = "Unable to open Android install permission settings on this device.",
        cause = err,
      )
    }

  override fun launchPackageInstaller(context: Context, apkFile: File): Result<Unit> =
    runCatching {
      if (!apkFile.exists() || apkFile.length() <= 0L) {
        throw AppUpdateFailureException(
          category = UpdateErrorCategory.INVALID_APK,
          stage = UpdateDownloadStage.INSTALL,
          userMessage = "The downloaded update file is missing. Tap Retry Download to fetch it again.",
        )
      }
      val apkUri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
      val intent =
        Intent(Intent.ACTION_VIEW).apply {
          setDataAndType(apkUri, APK_MIME_TYPE)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
      context.startActivity(intent)
    }.recoverCatching { err ->
      if (err is AppUpdateFailureException) throw err
      throw AppUpdateFailureException(
        category = UpdateErrorCategory.INSTALLER_LAUNCH,
        stage = UpdateDownloadStage.INSTALL,
        userMessage = "Unable to open the Android installer for this update.",
        cause = err,
      )
    }

  companion object {
    private const val UPDATES_CACHE_DIR = "updates"
    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private const val BUFFER_SIZE_BYTES = 16 * 1024
    private const val MIN_FALLBACK_FREE_BYTES = 35L * 1024L * 1024L
    private const val DEFAULT_MAX_TRANSIENT_RETRIES = 1
    private const val DEFAULT_RETRY_DELAY_MS = 600L

    private fun defaultDownloadClient(): OkHttpClient =
      UpdateNetworkSecurity.buildHardenedClient(
        connectTimeoutSeconds = 20,
        readTimeoutSeconds = 90,
        callTimeoutSeconds = 5 * 60,
        stage = UpdateDownloadStage.DOWNLOAD_APK,
      )

    internal fun ensureEnoughStorageForApk(context: Context, expectedSizeBytes: Long?): Result<Unit> {
      val required =
        maxOf(
          MIN_FALLBACK_FREE_BYTES,
          ((expectedSizeBytes ?: 0L).coerceAtMost(300L * 1024L * 1024L) * 1.25).toLong(),
        )
      val available = queryAvailableBytes(context)
      return if (available != null && available < required) {
        Result.failure(
          AppUpdateFailureException(
            category = UpdateErrorCategory.STORAGE,
            stage = UpdateDownloadStage.DOWNLOAD_APK,
            userMessage =
              "Not enough free storage to download this update " +
                "(${available / (1024 * 1024)} MB free, ${required / (1024 * 1024)} MB needed). " +
                "Free up space and tap Retry Download.",
          )
        )
      } else {
        Result.success(Unit)
      }
    }

    internal fun verifyDownloadedApk(
      context: Context,
      apkFile: File,
      release: AppReleaseInfo,
      currentVersionCode: Int,
    ): Result<Unit> =
      runCatching {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
          throw AppUpdateFailureException(
            category = UpdateErrorCategory.INVALID_APK,
            stage = UpdateDownloadStage.VERIFY_APK,
            userMessage = "The downloaded update file was empty and could not be installed.",
          )
        }

        val expectedSize = release.apkSizeBytes
        if (expectedSize != null && expectedSize > 0L && apkFile.length() != expectedSize) {
          throw AppUpdateFailureException(
            category = UpdateErrorCategory.INVALID_APK,
            stage = UpdateDownloadStage.VERIFY_APK,
            userMessage =
              "The downloaded update was incomplete or altered in size. It was removed for your safety.",
          )
        }

        // Verify ZIP/APK magic header (PK\x03\x04)
        val magic = ByteArray(4)
        FileInputStream(apkFile).use { input ->
          if (input.read(magic) < 4) {
            throw AppUpdateFailureException(
              category = UpdateErrorCategory.INVALID_APK,
              stage = UpdateDownloadStage.VERIFY_APK,
              userMessage = "The downloaded file is incomplete and is not a valid Android update.",
            )
          }
        }
        if (
          magic[0] != 0x50.toByte() ||
            magic[1] != 0x4B.toByte() ||
            magic[2] != 0x03.toByte() ||
            magic[3] != 0x04.toByte()
        ) {
          throw AppUpdateFailureException(
            category = UpdateErrorCategory.INVALID_APK,
            stage = UpdateDownloadStage.VERIFY_APK,
            userMessage = "The downloaded file is not a valid Android APK package.",
          )
        }

        // Verify essential Android APK entries inside archive
        try {
          ZipFile(apkFile).use { zip ->
            val manifestEntry = zip.getEntry("AndroidManifest.xml")
            val dexEntry = zip.getEntry("classes.dex")
            if (manifestEntry == null || dexEntry == null) {
              throw AppUpdateFailureException(
                category = UpdateErrorCategory.INVALID_APK,
                stage = UpdateDownloadStage.VERIFY_APK,
                userMessage = "The downloaded update package is incomplete and was blocked for safety.",
              )
            }
          }
        } catch (e: AppUpdateFailureException) {
          throw e
        } catch (e: Exception) {
          throw AppUpdateFailureException(
            category = UpdateErrorCategory.INVALID_APK,
            stage = UpdateDownloadStage.VERIFY_APK,
            userMessage = "The downloaded update package appears corrupted and was removed.",
            cause = e,
          )
        }

        // Verify SHA-256 checksum strictly whenever provided (and fail closed if malformed)
        val expectedSha256 = release.sha256?.trim()?.lowercase()
        if (!expectedSha256.isNullOrBlank()) {
          if (!UpdateNetworkSecurity.isValidSha256Hex(expectedSha256)) {
            throw AppUpdateFailureException(
              category = UpdateErrorCategory.CHECKSUM_MISMATCH,
              stage = UpdateDownloadStage.VERIFY_APK,
              userMessage =
                "The release checksum metadata is invalid. Installation was blocked for your safety.",
            )
          }
          val actualSha256 = computeSha256Hex(apkFile)
          if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
            throw AppUpdateFailureException(
              category = UpdateErrorCategory.CHECKSUM_MISMATCH,
              stage = UpdateDownloadStage.VERIFY_APK,
              userMessage =
                "The update integrity check (SHA-256) failed. Installation was blocked and the file was deleted.",
            )
          }
        }

        // Inspect PackageManager archive metadata when available on Android runtime
        val archiveInfo = readPackageArchiveInfo(context.packageManager, apkFile.absolutePath)
        if (archiveInfo != null) {
          if (archiveInfo.packageName != context.packageName) {
            throw AppUpdateFailureException(
              category = UpdateErrorCategory.INVALID_APK,
              stage = UpdateDownloadStage.VERIFY_APK,
              userMessage =
                "The downloaded package does not match VYNOZA and was blocked for your safety.",
            )
          }
          val archiveVersionCode =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
              archiveInfo.longVersionCode
            } else {
              @Suppress("DEPRECATION")
              archiveInfo.versionCode.toLong()
            }
          if (archiveVersionCode <= currentVersionCode.toLong()) {
            throw AppUpdateFailureException(
              category = UpdateErrorCategory.INVALID_APK,
              stage = UpdateDownloadStage.VERIFY_APK,
              userMessage =
                "The downloaded update is not newer than your installed version of VYNOZA.",
            )
          }
        }
      }

    internal fun computeSha256Hex(file: File): String {
      val digest = MessageDigest.getInstance("SHA-256")
      val buffer = ByteArray(BUFFER_SIZE_BYTES)
      FileInputStream(file).use { input ->
        while (true) {
          val read = input.read(buffer)
          if (read == -1) break
          digest.update(buffer, 0, read)
        }
      }
      return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }

    @Suppress("DEPRECATION")
    private fun readPackageArchiveInfo(pm: PackageManager, path: String) =
      try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(0))
        } else {
          pm.getPackageArchiveInfo(path, 0)
        }
      } catch (_: Exception) {
        null
      }

    private fun queryAvailableBytes(context: Context): Long? {
      return try {
        val stat = StatFs(context.cacheDir.absolutePath)
        if (stat.totalBytes <= 0L) null else stat.availableBytes
      } catch (_: Exception) {
        null
      }
    }

    private fun safeDelete(file: File?) {
      if (file != null && file.exists()) {
        runCatching { file.delete() }
      }
    }
  }
}
