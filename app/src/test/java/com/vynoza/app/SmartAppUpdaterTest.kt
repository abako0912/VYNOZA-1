package com.vynoza.app

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.vynoza.app.core.update.AppReleaseInfo
import com.vynoza.app.core.update.AppUpdateCheckResult
import com.vynoza.app.core.update.AppUpdateFailureException
import com.vynoza.app.core.update.AppUpdateUiState
import com.vynoza.app.core.update.UpdateDownloadStage
import com.vynoza.app.core.update.UpdateErrorCategory
import com.vynoza.app.core.update.UpdateErrorClassifier
import com.vynoza.app.core.update.UpdateReportSubmitState
import com.vynoza.app.data.music.AdminVerificationException
import com.vynoza.app.data.music.AdminVerificationFailureReason
import com.vynoza.app.data.update.AndroidApkUpdateInstaller
import com.vynoza.app.data.update.ApkInstallerPort
import com.vynoza.app.data.update.AppUpdateSource
import com.vynoza.app.data.update.GitHubAppUpdateRepository
import com.vynoza.app.data.update.UpdateDiagnosticsCounts
import com.vynoza.app.data.update.UpdateDiagnosticsFilter
import com.vynoza.app.data.update.UpdateDiagnosticsPage
import com.vynoza.app.data.update.UpdateDiagnosticsSource
import com.vynoza.app.data.update.UpdateDiagnosticsSummary
import com.vynoza.app.data.update.UpdateErrorReportItem
import com.vynoza.app.data.update.UpdateErrorReportPayload
import com.vynoza.app.data.update.UpdateReportStatus
import com.vynoza.app.data.update.WorkerUpdateDiagnosticsRepository
import com.vynoza.app.ui.admin.AdminUpdateDiagnosticsScreen
import com.vynoza.app.ui.admin.AdminUpdateDiagnosticsViewModel
import com.vynoza.app.ui.theme.VynozaTheme
import com.vynoza.app.ui.update.AppUpdateDialogHost
import com.vynoza.app.ui.update.AppUpdateViewModel
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-mdpi")
class SmartAppUpdaterTest {

  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun `successful download verifies SHA-256 and saves APK`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val apkBytes = createSyntheticApkBytes()
    val tmpApk = File(context.cacheDir, "expected_valid.apk").apply { writeBytes(apkBytes) }
    val validSha = AndroidApkUpdateInstaller.computeSha256Hex(tmpApk)
    tmpApk.delete()

    val client =
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Length", apkBytes.size.toString())
            .body(apkBytes.toResponseBody("application/vnd.android.package-archive".toMediaType()))
            .build()
        }
        .build()

    val installer = AndroidApkUpdateInstaller(client = client, retryDelayMs = 0L)
    val release = sampleRelease(apkSizeBytes = apkBytes.size.toLong(), sha256 = validSha)
    val result = installer.downloadAndVerifyApk(context, release, currentVersionCode = 17) { _, _, _ -> }

    assertTrue("Expected download success, got ${result.exceptionOrNull()}", result.isSuccess)
    val saved = result.getOrThrow()
    assertTrue(saved.exists())
    assertEquals(apkBytes.size.toLong(), saved.length())
    saved.delete()
    Unit
  }

  @Test
  fun `failed connection and invalid certificate chain produce safe messages with no raw exceptions`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()

      val certException =
        SSLHandshakeException("Chain validation failed").apply {
          initCause(CertPathValidatorException("Trust anchor for certification path not found."))
        }
      val classifiedCert = UpdateErrorClassifier.classify(certException, UpdateDownloadStage.DOWNLOAD_APK)
      assertEquals(UpdateErrorCategory.CERTIFICATE_TLS, classifiedCert.category)
      assertFalse(classifiedCert.userMessage.contains("CertPathValidatorException"))
      assertFalse(classifiedCert.userMessage.contains("SSLHandshakeException"))
      assertTrue(classifiedCert.userMessage.contains("secure connection", ignoreCase = true))

      val certAttempts = AtomicInteger(0)
      val certClient =
        OkHttpClient.Builder()
          .addInterceptor {
            certAttempts.incrementAndGet()
            throw certException
          }
          .build()
      val certInstaller = AndroidApkUpdateInstaller(client = certClient, maxTransientRetries = 2, retryDelayMs = 0L)
      val certResult = certInstaller.downloadAndVerifyApk(context, sampleRelease(), 17) { _, _, _ -> }
      assertTrue(certResult.isFailure)
      assertEquals("Certificate failures must never be blindly retried", 1, certAttempts.get())
      val certErr = certResult.exceptionOrNull() as AppUpdateFailureException
      assertEquals(UpdateErrorCategory.CERTIFICATE_TLS, certErr.category)

      val netClient =
        OkHttpClient.Builder()
          .addInterceptor { throw UnknownHostException("api.github.com") }
          .build()
      val netInstaller = AndroidApkUpdateInstaller(client = netClient, maxTransientRetries = 0, retryDelayMs = 0L)
      val netResult = netInstaller.downloadAndVerifyApk(context, sampleRelease(), 17) { _, _, _ -> }
      assertTrue(netResult.isFailure)
      val netErr = netResult.exceptionOrNull() as AppUpdateFailureException
      assertEquals(UpdateErrorCategory.NETWORK, netErr.category)
      assertFalse(netErr.userMessage.contains("UnknownHostException"))
    }

  @Test
  fun `interrupted download cleans partial file and transient retry succeeds`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val apkBytes = createSyntheticApkBytes()
    val tmpApk = File(context.cacheDir, "expected_retry.apk").apply { writeBytes(apkBytes) }
    val validSha = AndroidApkUpdateInstaller.computeSha256Hex(tmpApk)
    tmpApk.delete()

    val attempts = AtomicInteger(0)
    val interruptedClient =
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          val body =
            object : okhttp3.ResponseBody() {
              override fun contentType() = "application/vnd.android.package-archive".toMediaType()
              override fun contentLength() = apkBytes.size.toLong()
              override fun source(): BufferedSource {
                val base = Buffer().write(apkBytes.copyOfRange(0, 12))
                return object : ForwardingSource(base) {
                  var readOnce = false
                  override fun read(sink: Buffer, byteCount: Long): Long {
                    if (readOnce) throw IOException("Socket reset mid-stream")
                    readOnce = true
                    return super.read(sink, byteCount)
                  }
                }.buffer()
              }
            }
          Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body)
            .build()
        }
        .build()

    val failInstaller = AndroidApkUpdateInstaller(client = interruptedClient, maxTransientRetries = 0, retryDelayMs = 0L)
    val failResult = failInstaller.downloadAndVerifyApk(context, sampleRelease(sha256 = validSha), 17) { _, _, _ -> }
    assertTrue(failResult.isFailure)
    val partFile = File(context.cacheDir, "updates/vynoza-v1.0.17.apk.part")
    assertFalse("Partial APK file must be deleted on interruption", partFile.exists())

    val retryClient =
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          if (attempts.incrementAndGet() == 1) {
            throw IOException("Temporary socket reset")
          }
          Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Length", apkBytes.size.toString())
            .body(apkBytes.toResponseBody("application/vnd.android.package-archive".toMediaType()))
            .build()
        }
        .build()
    val retryInstaller = AndroidApkUpdateInstaller(client = retryClient, maxTransientRetries = 1, retryDelayMs = 0L)
    val retryResult =
      retryInstaller.downloadAndVerifyApk(
        context,
        sampleRelease(apkSizeBytes = apkBytes.size.toLong(), sha256 = validSha),
        17,
      ) { _, _, _ -> }
    assertTrue(retryResult.isSuccess)
    assertEquals(2, attempts.get())
    retryResult.getOrThrow().delete()
    Unit
  }

  @Test
  fun `invalid or malformed checksum blocks APK installation and removes partial file`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val apkBytes = createSyntheticApkBytes()

    val client =
      OkHttpClient.Builder()
        .addInterceptor { chain ->
          Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Length", apkBytes.size.toString())
            .body(apkBytes.toResponseBody("application/vnd.android.package-archive".toMediaType()))
            .build()
        }
        .build()

    val installer = AndroidApkUpdateInstaller(client = client, retryDelayMs = 0L)
    val badShaRelease = sampleRelease(apkSizeBytes = apkBytes.size.toLong(), sha256 = "a".repeat(64))
    val badResult = installer.downloadAndVerifyApk(context, badShaRelease, 17) { _, _, _ -> }
    assertTrue(badResult.isFailure)
    val badErr = badResult.exceptionOrNull() as AppUpdateFailureException
    assertEquals(UpdateErrorCategory.CHECKSUM_MISMATCH, badErr.category)
    assertFalse(File(context.cacheDir, "updates/vynoza-v1.0.17.apk").exists())

    // Malformed SHA-256 in release body is preserved and rejected instead of silently bypassed
    val malformedJson =
      """
      {
        "tag_name": "v1.0.17",
        "draft": false,
        "body": "versionCode: 18\nsha256: not-a-real-hash",
        "assets": [{
          "name": "vynoza-v1.0.17.apk",
          "browser_download_url": "https://github.com/abako0912/VYNOZA-1/releases/download/v1.0.17/vynoza-v1.0.17.apk"
        }]
      }
      """.trimIndent()
    val parsedMalformed = GitHubAppUpdateRepository.parseLatestReleaseJson(malformedJson)
    assertNotNull(parsedMalformed)
    assertEquals("not-a-real-hash", parsedMalformed!!.sha256)
    val malformedResult = installer.downloadAndVerifyApk(context, parsedMalformed, 17) { _, _, _ -> }
    assertTrue(malformedResult.isFailure)
    assertEquals(
      UpdateErrorCategory.CHECKSUM_MISMATCH,
      (malformedResult.exceptionOrNull() as AppUpdateFailureException).category,
    )
  }

  @Test
  fun `error dialog supports Report Update Problem with sanitized payload and Retry Download`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val release = sampleRelease()
    val fakeDiagnostics = FakeUpdateDiagnosticsSource()
    val certError =
      AppUpdateFailureException(
        category = UpdateErrorCategory.CERTIFICATE_TLS,
        stage = UpdateDownloadStage.DOWNLOAD_APK,
        userMessage = "Could not establish a verified secure connection to the update server.",
      )
    val fakeInstaller = FakeResultInstaller(nextResult = Result.failure(certError))
    val vm =
      AppUpdateViewModel(
        updateRepository = FakeReleaseSource(release),
        apkInstaller = fakeInstaller,
        diagnosticsSource = fakeDiagnostics,
        currentVersionCode = 17,
        currentVersionName = "1.0.16",
      )

    composeTestRule.setContent {
      val state by vm.uiState.collectAsState()
      val visible by vm.isDialogVisible.collectAsState()
      val reportState by vm.reportSubmitState.collectAsState()
      VynozaTheme {
        AppUpdateDialogHost(
          uiState = state,
          isDialogVisible = visible,
          currentVersionName = vm.currentVersionName,
          currentVersionCode = vm.currentVersionCode,
          onUpdateNow = { vm.startDownloadAndInstall(context, it) },
          onCancelDownload = vm::cancelDownload,
          onDismiss = { vm.dismissUpdateDialog(context) },
          onAllowUnknownSources = { vm.requestInstallPermission(context) },
          onOpenInstaller = { vm.launchInstaller(context) },
          onRetryCheck = { vm.checkForUpdates(context, force = true) },
          reportSubmitState = reportState,
          onSubmitReport = vm::submitUpdateFailureReport,
          onResetReportState = vm::resetReportState,
        )
      }
    }

    vm.startDownloadAndInstall(context, release)
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("update_error_message").assertIsDisplayed()
    composeTestRule.onNodeWithTag("update_retry_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("update_report_problem_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("update_report_problem_button").performClick()
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("update_report_note_input").performTextInput("Failed on home Wi-Fi")
    composeTestRule.onNodeWithTag("update_report_submit_button").performClick()
    composeTestRule.waitUntil(timeoutMillis = 3_000) {
      fakeDiagnostics.submittedReports.isNotEmpty()
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithTag("update_report_submitted_banner").assertIsDisplayed()
    assertEquals(1, fakeDiagnostics.submittedReports.size)
    val report = fakeDiagnostics.submittedReports.single()
    assertEquals(UpdateErrorCategory.CERTIFICATE_TLS, report.errorCategory)
    assertEquals(UpdateDownloadStage.DOWNLOAD_APK, report.downloadStage)
    assertEquals("Failed on home Wi-Fi", report.userDescription)

    val json = WorkerUpdateDiagnosticsRepository.buildReportJson(report)
    assertFalse(json.has("password"))
    assertFalse(json.has("token"))
    assertFalse(json.has("email"))
    assertTrue(fakeDiagnostics.events.contains("attempt"))

    // Retry succeeds cleanly and records download_success event
    val validFile = File(context.cacheDir, "updates/retry_ok.apk").apply {
      parentFile?.mkdirs()
      writeBytes(createSyntheticApkBytes())
    }
    fakeInstaller.nextResult = Result.success(validFile)
    composeTestRule.onNodeWithTag("update_retry_button").performClick()
    composeTestRule.waitForIdle()

    assertTrue(vm.uiState.value is AppUpdateUiState.ReadyToInstall)
    composeTestRule.onNodeWithTag("update_install_instructions").assertIsDisplayed()
    assertTrue(fakeDiagnostics.events.contains("download_success"))
    validFile.delete()
  }

  @Test
  fun `owner diagnostics screen displays real counts, resolves reports, and enforces access denied`() {
    val fakeDiagnostics =
      FakeUpdateDiagnosticsSource(
        initialAttempts = 12,
        initialDownloads = 9,
        initialReports =
          mutableListOf(
            UpdateErrorReportItem(
              reportId = "uerr_1",
              appVersionName = "1.0.16",
              appVersionCode = 17,
              androidVersion = "11",
              androidSdkInt = 30,
              deviceManufacturer = "Samsung",
              deviceModel = "SM-A525F",
              errorCategory = UpdateErrorCategory.CERTIFICATE_TLS,
              downloadStage = UpdateDownloadStage.DOWNLOAD_APK,
              targetVersionName = "1.0.17",
              targetVersionCode = 18,
              httpStatus = null,
              userDescription = "Cert error on mobile data",
              status = UpdateReportStatus.NEW,
              ownerNote = "",
              createdAtMs = 1_766_230_000_000L,
              updatedAtMs = 1_766_230_000_000L,
            )
          ),
      )
    val vm = AdminUpdateDiagnosticsViewModel(diagnosticsSource = fakeDiagnostics)

    composeTestRule.setContent {
      VynozaTheme {
        AdminUpdateDiagnosticsScreen(viewModel = vm, onBack = {})
      }
    }
    composeTestRule.waitForIdle()

    composeTestRule.onNodeWithText("12").assertIsDisplayed()
    composeTestRule.onNodeWithText("9").assertIsDisplayed()
    composeTestRule.onNodeWithText("Samsung SM-A525F", substring = true).assertIsDisplayed()
    composeTestRule.onNodeWithTag("update_diag_resolve_uerr_1").performClick()
    composeTestRule.waitUntil(timeoutMillis = 3_000) {
      fakeDiagnostics.reports.single().status == UpdateReportStatus.RESOLVED
    }
    composeTestRule.waitForIdle()

    assertEquals(UpdateReportStatus.RESOLVED, fakeDiagnostics.reports.single().status)

    // Non-owner access denied view
    fakeDiagnostics.denyAccess = true
    vm.refresh()
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("update_diagnostics_access_denied").assertIsDisplayed()
  }

  private fun sampleRelease(
    apkSizeBytes: Long? = null,
    sha256: String? = null,
  ) =
    AppReleaseInfo(
      versionCode = 18,
      versionName = "1.0.17",
      tagName = "v1.0.17",
      title = "VYNOZA v1.0.17",
      releaseNotes = "Stability update",
      apkDownloadUrl = "https://github.com/abako0912/VYNOZA-1/releases/download/v1.0.17/vynoza-v1.0.17.apk",
      apkFileName = "vynoza-v1.0.17.apk",
      apkSizeBytes = apkSizeBytes,
      sha256 = sha256,
    )

  private fun createSyntheticApkBytes(): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
      zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
      zip.write(byteArrayOf(0x03, 0x00, 0x08, 0x00))
      zip.closeEntry()
      zip.putNextEntry(ZipEntry("classes.dex"))
      zip.write(byteArrayOf(0x64, 0x65, 0x78, 0x0A))
      zip.closeEntry()
    }
    return out.toByteArray()
  }

  private class FakeReleaseSource(private val release: AppReleaseInfo) : AppUpdateSource {
    override suspend fun checkForLatestUpdate(
      context: Context,
      currentVersionCode: Int,
      currentVersionName: String,
      force: Boolean,
    ): AppUpdateCheckResult = AppUpdateCheckResult.UpdateAvailable(release)

    override fun isVersionDismissed(context: Context, release: AppReleaseInfo) = false
    override fun dismissVersion(context: Context, release: AppReleaseInfo) {}
    override fun clearDismissedVersion(context: Context) {}
  }

  private class FakeResultInstaller(
    var nextResult: Result<File>,
  ) : ApkInstallerPort {
    override suspend fun downloadAndVerifyApk(
      context: Context,
      release: AppReleaseInfo,
      currentVersionCode: Int,
      onProgress: (downloadedBytes: Long, totalBytes: Long?, progress: Float?) -> Unit,
    ): Result<File> = nextResult

    override fun canRequestPackageInstalls(context: Context) = true
    override fun launchUnknownSourcesSettings(context: Context) = Result.success(Unit)
    override fun launchPackageInstaller(context: Context, apkFile: File) = Result.success(Unit)
  }

  private class FakeUpdateDiagnosticsSource(
    initialAttempts: Int = 0,
    initialDownloads: Int = 0,
    initialReports: MutableList<UpdateErrorReportItem> = mutableListOf(),
  ) : UpdateDiagnosticsSource {
    var denyAccess = false
    val events = mutableListOf<String>()
    val submittedReports = mutableListOf<UpdateErrorReportPayload>()
    val reports = initialReports
    private var attempts = initialAttempts
    private var downloads = initialDownloads

    override suspend fun recordUpdateEvent(eventType: String): Result<Unit> {
      events.add(eventType)
      if (eventType == "attempt") attempts += 1
      if (eventType == "download_success") downloads += 1
      return Result.success(Unit)
    }

    override suspend fun submitErrorReport(payload: UpdateErrorReportPayload): Result<String> {
      submittedReports.add(payload)
      return Result.success("uerr_test_1")
    }

    override suspend fun listDiagnostics(filter: UpdateDiagnosticsFilter): Result<UpdateDiagnosticsPage> {
      if (denyAccess) {
        return Result.failure(
          AdminVerificationException(
            reason = AdminVerificationFailureReason.FORBIDDEN,
            httpStatus = 403,
            errorCode = "forbidden",
            message = "Access restricted.",
          )
        )
      }
      val counts =
        UpdateDiagnosticsCounts(
          newCount = reports.count { it.status == UpdateReportStatus.NEW },
          investigatingCount = reports.count { it.status == UpdateReportStatus.INVESTIGATING },
          resolvedCount = reports.count { it.status == UpdateReportStatus.RESOLVED },
          totalCount = reports.size,
        )
      val filtered =
        when (filter) {
          UpdateDiagnosticsFilter.ALL -> reports.toList()
          UpdateDiagnosticsFilter.NEW -> reports.filter { it.status == UpdateReportStatus.NEW }
          UpdateDiagnosticsFilter.INVESTIGATING -> reports.filter { it.status == UpdateReportStatus.INVESTIGATING }
          UpdateDiagnosticsFilter.RESOLVED -> reports.filter { it.status == UpdateReportStatus.RESOLVED }
        }
      return Result.success(
        UpdateDiagnosticsPage(
          filter = filter,
          summary = UpdateDiagnosticsSummary(attempts, downloads, counts),
          reports = filtered,
        )
      )
    }

    override suspend fun updateReportStatus(
      reportId: String,
      status: UpdateReportStatus,
      note: String,
    ): Result<UpdateReportStatus> {
      val idx = reports.indexOfFirst { it.reportId == reportId }
      if (idx >= 0) {
        reports[idx] = reports[idx].copy(status = status, ownerNote = note)
      }
      return Result.success(status)
    }
  }
}
