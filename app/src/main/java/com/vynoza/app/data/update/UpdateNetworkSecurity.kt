package com.vynoza.app.data.update

import com.vynoza.app.core.update.AppUpdateFailureException
import com.vynoza.app.core.update.UpdateDownloadStage
import com.vynoza.app.core.update.UpdateErrorCategory
import java.util.concurrent.TimeUnit
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.TlsVersion

/**
 * Shared hardened OkHttp client configuration for app updates.
 * Strictly relies on the Android system trust store and default hostname verifier.
 * Never disables certificate validation, never trusts all certificates, and refuses
 * insecure HTTP requests or HTTPS-to-HTTP redirects.
 */
object UpdateNetworkSecurity {
  private val MODERN_TLS_ONLY =
    ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
      .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
      .build()

  fun buildHardenedClient(
    connectTimeoutSeconds: Long,
    readTimeoutSeconds: Long,
    callTimeoutSeconds: Long,
    stage: UpdateDownloadStage,
  ): OkHttpClient =
    OkHttpClient.Builder()
      .connectionSpecs(listOf(MODERN_TLS_ONLY))
      .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
      .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
      .callTimeout(callTimeoutSeconds, TimeUnit.SECONDS)
      .followRedirects(true)
      .followSslRedirects(true)
      .addNetworkInterceptor { chain ->
        val request = chain.request()
        if (!request.url.isHttps) {
          throw AppUpdateFailureException(
            category = UpdateErrorCategory.CERTIFICATE_TLS,
            stage = stage,
            userMessage = "Blocked an insecure update redirect. Only verified HTTPS downloads are allowed.",
          )
        }
        chain.proceed(request)
      }
      .build()

  fun isSafeHttpsUrl(url: String): Boolean = url.trim().startsWith("https://", ignoreCase = true)

  fun isValidSha256Hex(value: String): Boolean {
    val trimmed = value.trim().lowercase()
    return trimmed.length == 64 && trimmed.all { it in '0'..'9' || it in 'a'..'f' }
  }
}
