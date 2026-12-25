package com.vynoza.app

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.vynoza.app.data.service.ClipSource
import com.vynoza.app.data.service.ClipValidationResult
import com.vynoza.app.data.service.CloudinaryMediaStorageService
import com.vynoza.app.data.service.LocalVideoClip
import com.vynoza.app.data.service.MediaStorageService
import com.vynoza.app.data.service.VideoUploadResult
import com.vynoza.app.ui.create.CreateViewModel
import com.vynoza.app.ui.create.PublishPostState
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProtectedVideoUploadSecurityTest {

  private fun withTempVideoClip(block: suspend (Context, LocalVideoClip) -> Unit) = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val tempVideo = File.createTempFile("vynoza_protected_test_", ".mp4", context.cacheDir).apply {
      writeBytes(ByteArray(4096) { 0x2A })
    }
    try {
      val service = CloudinaryMediaStorageService()
      val clip = service.inspectLocalClip(context, Uri.fromFile(tempVideo), ClipSource.CAMERA_CAPTURE)
      block(context, clip)
    } finally {
      tempVideo.delete()
    }
  }

  private fun jsonResponse(request: Request, code: Int, body: String): Response =
    Response.Builder()
      .request(request)
      .protocol(Protocol.HTTP_1_1)
      .code(code)
      .message(if (code in 200..299) "OK" else "Error")
      .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
      .build()

  @Test
  fun `private upload fails closed when worker is unavailable and sends zero cloudinary requests`() =
    withTempVideoClip { context, clip ->
      val workerRequests = mutableListOf<String>()
      val cloudinaryRequests = mutableListOf<String>()
      val client =
        OkHttpClient.Builder()
          .addInterceptor { chain ->
            val req = chain.request()
            if (req.url.host.contains("cloudinary")) {
              cloudinaryRequests.add(req.url.toString())
            } else {
              workerRequests.add(req.url.toString())
            }
            throw IOException("Worker unreachable")
          }
          .build()
      val service = CloudinaryMediaStorageService(client = client)

      val result =
        service.uploadVideo(
          context = context,
          clip = clip,
          visibility = "private",
          workerBaseUrl = "https://worker.vynoza.test",
          firebaseIdToken = "valid_jwt_token",
          installationId = "inst_test_1",
          onProgress = {},
        )

      assertTrue("Expected error, got $result", result is VideoUploadResult.Error)
      assertEquals(1, workerRequests.size)
      assertEquals(0, cloudinaryRequests.size)

      // Blank/unconfigured Worker URL also fails closed with zero requests
      val unconfiguredResult =
        service.uploadVideo(
          context = context,
          clip = clip,
          visibility = "private",
          workerBaseUrl = "",
          firebaseIdToken = "valid_jwt_token",
          installationId = "inst_test_1",
          onProgress = {},
        )
      assertTrue(unconfiguredResult is VideoUploadResult.Error)
      assertEquals(1, workerRequests.size)
      assertEquals(0, cloudinaryRequests.size)
    }

  @Test
  fun `followers upload fails closed when worker is unavailable and sends zero cloudinary requests`() =
    withTempVideoClip { context, clip ->
      val workerRequests = mutableListOf<String>()
      val cloudinaryRequests = mutableListOf<String>()
      val client =
        OkHttpClient.Builder()
          .addInterceptor { chain ->
            val req = chain.request()
            if (req.url.host.contains("cloudinary")) {
              cloudinaryRequests.add(req.url.toString())
            } else {
              workerRequests.add(req.url.toString())
            }
            throw IOException("Connection refused")
          }
          .build()
      val service = CloudinaryMediaStorageService(client = client)

      val result =
        service.uploadVideo(
          context = context,
          clip = clip,
          visibility = "followers",
          workerBaseUrl = "https://worker.vynoza.test",
          firebaseIdToken = "valid_jwt_token",
          installationId = "inst_test_1",
          onProgress = {},
        )

      assertTrue(result is VideoUploadResult.Error)
      assertEquals(1, workerRequests.size)
      assertEquals(0, cloudinaryRequests.size)

      val placeholderWorkerResult =
        service.uploadVideo(
          context = context,
          clip = clip,
          visibility = "followers",
          workerBaseUrl = "VYNOZA_PUSH_WORKER_URL_DEFAULT_VALUE",
          firebaseIdToken = "valid_jwt_token",
          installationId = "inst_test_1",
          onProgress = {},
        )
      assertTrue(placeholderWorkerResult is VideoUploadResult.Error)
      assertEquals(1, workerRequests.size)
      assertEquals(0, cloudinaryRequests.size)
    }

  @Test
  fun `protected uploads reject missing or blank auth tokens without calling worker or cloudinary`() =
    withTempVideoClip { context, clip ->
      var networkCalls = 0
      val client =
        OkHttpClient.Builder()
          .addInterceptor { chain ->
            networkCalls += 1
            jsonResponse(chain.request(), 200, "{}")
          }
          .build()
      val service = CloudinaryMediaStorageService(client = client)

      for (visibility in listOf("private", "followers")) {
        for (token in listOf(null, "", "   ")) {
          val result =
            service.uploadVideo(
              context = context,
              clip = clip,
              visibility = visibility,
              workerBaseUrl = "https://worker.vynoza.test",
              firebaseIdToken = token,
              installationId = "inst_test_1",
              onProgress = {},
            )
          assertTrue("Expected error for $visibility / '$token'", result is VideoUploadResult.Error)
        }
      }
      assertEquals(0, networkCalls)
    }

  @Test
  fun `protected uploads reject HTTP 500 and HTTP 503 responses with zero cloudinary requests`() =
    withTempVideoClip { context, clip ->
      for (statusCode in listOf(500, 503)) {
        val cloudinaryRequests = mutableListOf<String>()
        val client =
          OkHttpClient.Builder()
            .addInterceptor { chain ->
              val req = chain.request()
              if (req.url.host.contains("cloudinary")) {
                cloudinaryRequests.add(req.url.toString())
                jsonResponse(req, 200, "{}")
              } else {
                jsonResponse(
                  req,
                  statusCode,
                  """{"error":"Signing service unavailable","code":"cloudinary_credentials_not_configured","signed":false}""",
                )
              }
            }
            .build()
        val service = CloudinaryMediaStorageService(client = client)

        for (visibility in listOf("private", "followers")) {
          val result =
            service.uploadVideo(
              context = context,
              clip = clip,
              visibility = visibility,
              workerBaseUrl = "https://worker.vynoza.test",
              firebaseIdToken = "valid_jwt_token",
              installationId = "inst_test_1",
              onProgress = {},
            )
          assertTrue("Expected error for HTTP $statusCode / $visibility", result is VideoUploadResult.Error)
          assertEquals(0, cloudinaryRequests.size)
        }
      }
    }

  @Test
  fun `protected uploads reject signed false, non-boolean signed, invalid json, and incomplete payloads`() =
    withTempVideoClip { context, clip ->
      val invalidPayloads =
        listOf(
          """{"signed":false,"cloudName":"idkq3e9l","deliveryType":"upload","reason":"cloudinary_credentials_not_configured"}""",
          """{"signed":"true","apiKey":"k","timestamp":"1700000000","signature":"sig","folder":"vynoza/videos","deliveryType":"authenticated","uploadType":"authenticated"}""",
          """{not-valid-json""",
          """""",
          """{"signed":true,"apiKey":"","timestamp":"1700000000","signature":"sig","folder":"vynoza/videos","deliveryType":"authenticated","uploadType":"authenticated"}""",
          """{"signed":true,"apiKey":"k","timestamp":"not-a-timestamp","signature":"sig","folder":"vynoza/videos","deliveryType":"authenticated","uploadType":"authenticated"}""",
          """{"signed":true,"apiKey":"k","timestamp":"1700000000","signature":"sig","folder":"","deliveryType":"authenticated","uploadType":"authenticated"}""",
        )

      for (payload in invalidPayloads) {
        var cloudinaryCalls = 0
        val client =
          OkHttpClient.Builder()
            .addInterceptor { chain ->
              val req = chain.request()
              if (req.url.host.contains("cloudinary")) {
                cloudinaryCalls += 1
                jsonResponse(req, 200, "{}")
              } else {
                jsonResponse(req, 200, payload)
              }
            }
            .build()
        val service = CloudinaryMediaStorageService(client = client)
        val result =
          service.uploadVideo(
            context = context,
            clip = clip,
            visibility = "private",
            workerBaseUrl = "https://worker.vynoza.test",
            firebaseIdToken = "valid_jwt_token",
            installationId = "inst_test_1",
            onProgress = {},
          )
        assertTrue("Expected error for payload=$payload", result is VideoUploadResult.Error)
        assertEquals("Cloudinary must not be called for payload=$payload", 0, cloudinaryCalls)
      }
    }

  @Test
  fun `protected uploads reject invalid uploadType or deliveryType with zero cloudinary requests`() =
    withTempVideoClip { context, clip ->
      val invalidTypePayloads =
        listOf(
          """{"signed":true,"apiKey":"k","timestamp":"1700000000","signature":"sig","folder":"vynoza/videos","deliveryType":"upload","uploadType":"upload"}""",
          """{"signed":true,"apiKey":"k","timestamp":"1700000000","signature":"sig","folder":"vynoza/videos","deliveryType":"authenticated","uploadType":"upload"}""",
          """{"signed":true,"apiKey":"k","timestamp":"1700000000","signature":"sig","folder":"vynoza/videos","deliveryType":"upload","uploadType":"authenticated"}""",
          """{"signed":true,"apiKey":"k","timestamp":"1700000000","signature":"sig","folder":"vynoza/videos","deliveryType":"authenticated"}""",
          """{"signed":true,"apiKey":"k","timestamp":"1700000000","signature":"sig","folder":"vynoza/videos","uploadType":"authenticated"}""",
          """{"signed":true,"apiKey":"k","timestamp":"1700000000","signature":"sig","folder":"vynoza/videos","deliveryType":"private","uploadType":"private"}""",
        )

      for (payload in invalidTypePayloads) {
        var cloudinaryCalls = 0
        val client =
          OkHttpClient.Builder()
            .addInterceptor { chain ->
              val req = chain.request()
              if (req.url.host.contains("cloudinary")) {
                cloudinaryCalls += 1
                jsonResponse(req, 200, "{}")
              } else {
                jsonResponse(req, 200, payload)
              }
            }
            .build()
        val service = CloudinaryMediaStorageService(client = client)

        for (visibility in listOf("private", "followers")) {
          val result =
            service.uploadVideo(
              context = context,
              clip = clip,
              visibility = visibility,
              workerBaseUrl = "https://worker.vynoza.test",
              firebaseIdToken = "valid_jwt_token",
              installationId = "inst_test_1",
              onProgress = {},
            )
          assertTrue(
            "Expected error for $visibility with payload=$payload",
            result is VideoUploadResult.Error,
          )
          assertEquals(0, cloudinaryCalls)
        }
      }
    }

  @Test
  fun `valid authenticated upload succeeds for private and followers without upload_preset`() =
    withTempVideoClip { context, clip ->
      for (visibility in listOf("private", "followers")) {
        var workerPayload = ""
        var capturedAuthHeader: String? = null
        var capturedInstallationHeader: String? = null
        var cloudinaryMultipart = ""
        var workerCalls = 0
        var cloudinaryCalls = 0

        val client =
          OkHttpClient.Builder()
            .addInterceptor { chain ->
              val req = chain.request()
              if (req.url.encodedPath == "/media/upload-signature") {
                workerCalls += 1
                capturedAuthHeader = req.header("Authorization")
                capturedInstallationHeader = req.header("X-Vynoza-Installation-Id")
                val buf = Buffer()
                req.body?.writeTo(buf)
                workerPayload = buf.readUtf8()
                jsonResponse(
                  req,
                  200,
                  """{"signed":true,"cloudName":"idkq3e9l","apiKey":"test_api_key","timestamp":"1700000000","signature":"abcdef123456","folder":"vynoza/videos","deliveryType":"authenticated","uploadType":"authenticated"}""",
                )
              } else {
                cloudinaryCalls += 1
                val buf = Buffer()
                req.body?.writeTo(buf)
                cloudinaryMultipart = buf.readUtf8()
                jsonResponse(
                  req,
                  200,
                  """{"public_id":"vynoza/videos/protected_clip_1","type":"authenticated","secure_url":"https://res.cloudinary.com/idkq3e9l/video/authenticated/s--sig12345--/v1/vynoza/videos/protected_clip_1.mp4"}""",
                )
              }
            }
            .build()

        val service = CloudinaryMediaStorageService(client = client)
        val result =
          service.uploadVideo(
            context = context,
            clip = clip,
            visibility = visibility,
            workerBaseUrl = "https://worker.vynoza.test/notify",
            firebaseIdToken = "valid_jwt_token",
            installationId = "inst_test_1",
            onProgress = {},
          )

        assertTrue("Expected success for $visibility, got $result", result is VideoUploadResult.Success)
        result as VideoUploadResult.Success
        assertEquals("authenticated", result.deliveryType)
        assertEquals("", result.secureUrl)
        assertEquals("vynoza/videos/protected_clip_1", result.publicId)
        assertEquals(1, workerCalls)
        assertEquals(1, cloudinaryCalls)
        assertEquals("Bearer valid_jwt_token", capturedAuthHeader)
        assertEquals("inst_test_1", capturedInstallationHeader)
        assertTrue(workerPayload.contains(""""visibility":"$visibility""""))
        assertTrue(cloudinaryMultipart.contains("name=\"api_key\""))
        assertTrue(cloudinaryMultipart.contains("name=\"timestamp\""))
        assertTrue(cloudinaryMultipart.contains("name=\"signature\""))
        assertTrue(cloudinaryMultipart.contains("name=\"folder\""))
        assertTrue(cloudinaryMultipart.contains("name=\"type\""))
        assertTrue(cloudinaryMultipart.contains("authenticated"))
        assertFalse(cloudinaryMultipart.contains("name=\"upload_preset\""))
      }
    }

  @Test
  fun `final guard rejects cloudinary response indicating public upload delivery for protected videos`() {
    val wrongType =
      CloudinaryMediaStorageService.parseCloudinaryResponse(
        statusCode = 200,
        responseBody = """{"public_id":"vynoza/videos/clip_1","type":"upload","secure_url":"https://res.cloudinary.com/idkq3e9l/video/upload/v1/clip_1.mp4"}""",
        isAuthenticatedUpload = true,
      )
    assertTrue(wrongType is VideoUploadResult.Error)

    val wrongUrlPath =
      CloudinaryMediaStorageService.parseCloudinaryResponse(
        statusCode = 200,
        responseBody = """{"public_id":"vynoza/videos/clip_1","secure_url":"https://res.cloudinary.com/idkq3e9l/video/upload/v1/clip_1.mp4"}""",
        isAuthenticatedUpload = true,
      )
    assertTrue(wrongUrlPath is VideoUploadResult.Error)
  }

  @Test
  fun `public unsigned upload continues working without calling worker`() =
    withTempVideoClip { context, clip ->
      var workerCalls = 0
      var cloudinaryCalls = 0
      var capturedMultipart = ""
      val client =
        OkHttpClient.Builder()
          .addInterceptor { chain ->
            val req = chain.request()
            if (req.url.host.contains("cloudinary")) {
              cloudinaryCalls += 1
              val buf = Buffer()
              req.body?.writeTo(buf)
              capturedMultipart = buf.readUtf8()
              jsonResponse(
                req,
                200,
                """{"public_id":"vynoza/videos/public_clip_1","secure_url":"https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/videos/public_clip_1.mp4"}""",
              )
            } else {
              workerCalls += 1
              jsonResponse(req, 503, "{}")
            }
          }
          .build()

      val service = CloudinaryMediaStorageService(client = client)
      val result =
        service.uploadVideo(
          context = context,
          clip = clip,
          visibility = "public",
          workerBaseUrl = "",
          firebaseIdToken = null,
          installationId = null,
          onProgress = {},
        )

      assertTrue("Expected public upload success, got $result", result is VideoUploadResult.Success)
      result as VideoUploadResult.Success
      assertEquals("upload", result.deliveryType)
      assertEquals(
        "https://res.cloudinary.com/idkq3e9l/video/upload/v1/vynoza/videos/public_clip_1.mp4",
        result.secureUrl,
      )
      assertEquals(0, workerCalls)
      assertEquals(1, cloudinaryCalls)
      assertTrue(capturedMultipart.contains("name=\"upload_preset\""))
      assertTrue(capturedMultipart.contains("vynoza_videos"))
      assertTrue(capturedMultipart.contains("name=\"folder\""))
      assertTrue(capturedMultipart.contains("vynoza/videos"))
      assertFalse(capturedMultipart.contains("name=\"api_key\""))
      assertFalse(capturedMultipart.contains("name=\"signature\""))
    }

  @Test
  fun `unsupported visibility and interface default fail closed`() =
    withTempVideoClip { context, clip ->
      var networkCalls = 0
      val client =
        OkHttpClient.Builder()
          .addInterceptor { chain ->
            networkCalls += 1
            jsonResponse(chain.request(), 200, "{}")
          }
          .build()
      val service = CloudinaryMediaStorageService(client = client)
      val invalidVisibilityResult =
        service.uploadVideo(
          context = context,
          clip = clip,
          visibility = "unlisted",
          workerBaseUrl = "https://worker.vynoza.test",
          firebaseIdToken = "valid_jwt_token",
          installationId = "inst_test_1",
          onProgress = {},
        )
      assertTrue(invalidVisibilityResult is VideoUploadResult.Error)
      assertEquals(0, networkCalls)

      val defaultImplService =
        object : MediaStorageService {
          override fun inspectLocalClip(context: Context, uri: Uri, source: ClipSource) = clip
          override fun validateClipForUpload(context: Context, clip: LocalVideoClip) =
            ClipValidationResult.Valid("video/mp4", 128L)
          override suspend fun uploadVideo(context: Context, clip: LocalVideoClip, onProgress: (Float?) -> Unit) =
            VideoUploadResult.Success("https://res.cloudinary.com/idkq3e9l/video/upload/v1/a.mp4", "a")
        }
      assertTrue(
        defaultImplService.uploadVideo(context, clip, "private", "", null, null) {} is VideoUploadResult.Error
      )
      assertTrue(
        defaultImplService.uploadVideo(context, clip, "followers", "", null, null) {} is VideoUploadResult.Error
      )
      assertTrue(
        defaultImplService.uploadVideo(context, clip, "public", "", null, null) {} is VideoUploadResult.Success
      )
    }

  @Test
  fun `create viewmodel rejects non-authenticated upload success for protected videos before saving`() =
    withTempVideoClip { context, clip ->
      var publishCalls = 0
      val unsafeFakeService =
        object : MediaStorageService {
          override fun inspectLocalClip(context: Context, uri: Uri, source: ClipSource) = clip
          override fun validateClipForUpload(context: Context, clip: LocalVideoClip) =
            ClipValidationResult.Valid("video/mp4", clip.sizeBytes)
          override suspend fun uploadVideo(context: Context, clip: LocalVideoClip, onProgress: (Float?) -> Unit) =
            VideoUploadResult.Success("https://example.com/public.mp4", "public_id", deliveryType = "upload")
          override suspend fun uploadVideo(
            context: Context,
            clip: LocalVideoClip,
            visibility: String,
            workerBaseUrl: String,
            firebaseIdToken: String?,
            installationId: String?,
            onProgress: (Float?) -> Unit,
          ): VideoUploadResult =
            VideoUploadResult.Success(
              secureUrl = "https://res.cloudinary.com/idkq3e9l/video/upload/v1/leak.mp4",
              publicId = "vynoza/videos/leak",
              deliveryType = "upload",
            )
        }

      val vm =
        CreateViewModel(
          mediaStorageService = unsafeFakeService,
          currentUserId = "creator_1",
          postPublisher = { _, _, _, _ ->
            publishCalls += 1
            Result.success("vid_should_not_exist")
          },
        )

      vm.prepareEditedClipForPublish(
        context = context,
        uri = clip.uri,
        source = ClipSource.CAMERA_CAPTURE,
        caption = "Secret video",
        visibility = "private",
        autoPublish = false,
      )
      vm.publishSelectedClip(context)

      val deadline = System.currentTimeMillis() + 3000L
      while (vm.uiState.value.publishState !is PublishPostState.Error &&
        System.currentTimeMillis() < deadline
      ) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(20)
      }

      assertTrue(vm.uiState.value.publishState is PublishPostState.Error)
      assertEquals(0, publishCalls)
    }
}
