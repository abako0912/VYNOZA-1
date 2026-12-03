package com.vynoza.app.push

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.vynoza.app.BuildConfig
import com.vynoza.app.data.preferences.VynozaPreferencesProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class PushDispatchWorker(
  appContext: Context,
  params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

  override suspend fun doWork(): Result {
    val workerUrl =
      PushDispatchClient.resolveConfiguredWorkerUrl(BuildConfig.VYNOZA_PUSH_WORKER_URL)
        ?: return Result.success()

    val notificationId = inputData.getString(KEY_NOTIFICATION_ID).orEmpty()
    val type = inputData.getString(KEY_TYPE).orEmpty()
    val recipientId = inputData.getString(KEY_RECIPIENT_ID).orEmpty()
    val targetVideoId = inputData.getString(KEY_TARGET_VIDEO_ID)?.takeIf { it.isNotBlank() }
    val targetCommentId = inputData.getString(KEY_TARGET_COMMENT_ID)?.takeIf { it.isNotBlank() }

    if (notificationId.isBlank() || type.isBlank() || recipientId.isBlank()) {
      return Result.failure()
    }

    val currentUser = Firebase.auth.currentUser ?: return Result.failure()
    val requestPayload =
      PushNotificationDispatchRequest(
        notificationId = notificationId,
        type = type,
        recipientId = recipientId,
        targetVideoId = targetVideoId,
        targetCommentId = targetCommentId,
      )

    return try {
      val installationId =
        VynozaPreferencesProvider.get(applicationContext).getOrCreateInstallationId()
      val initialToken = currentUser.getIdToken(false).await()?.token.orEmpty()
      val client = PushDispatchClient()
      var outcome =
        withContext(Dispatchers.IO) {
          client.dispatch(workerUrl, initialToken, requestPayload, installationId)
        }
      if (outcome is PushDispatchOutcome.Unauthorized) {
        val refreshedToken = currentUser.getIdToken(true).await()?.token.orEmpty()
        outcome =
          withContext(Dispatchers.IO) {
            client.dispatch(workerUrl, refreshedToken, requestPayload, installationId)
          }
      }

      when (outcome) {
        PushDispatchOutcome.Success -> Result.success()
        is PushDispatchOutcome.RetryableFailure -> {
          if (runAttemptCount >= MAX_ATTEMPTS) Result.failure() else Result.retry()
        }
        PushDispatchOutcome.Unauthorized,
        is PushDispatchOutcome.PermanentFailure -> {
          Log.w(TAG, "Push dispatch failed permanently: $outcome")
          Result.failure()
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w(TAG, "Push dispatch transient failure", e)
      if (runAttemptCount >= MAX_ATTEMPTS) Result.failure() else Result.retry()
    }
  }

  companion object {
    const val KEY_NOTIFICATION_ID = "notification_id"
    const val KEY_TYPE = "type"
    const val KEY_RECIPIENT_ID = "recipient_id"
    const val KEY_TARGET_VIDEO_ID = "target_video_id"
    const val KEY_TARGET_COMMENT_ID = "target_comment_id"
    private const val MAX_ATTEMPTS = 5
    private const val TAG = "VynozaPushWorker"

    fun buildInputData(request: PushNotificationDispatchRequest): Data =
      Data.Builder()
        .putString(KEY_NOTIFICATION_ID, request.notificationId)
        .putString(KEY_TYPE, request.type)
        .putString(KEY_RECIPIENT_ID, request.recipientId)
        .apply {
          request.targetVideoId?.let { putString(KEY_TARGET_VIDEO_ID, it) }
          request.targetCommentId?.let { putString(KEY_TARGET_COMMENT_ID, it) }
        }
        .build()
  }
}

class WorkManagerPushDispatchScheduler(
  context: Context,
  private val workerUrlProvider: () -> String = { BuildConfig.VYNOZA_PUSH_WORKER_URL },
) : PushDispatchScheduler {
  private val appContext = context.applicationContext

  override fun schedule(request: PushNotificationDispatchRequest) {
    if (PushDispatchClient.resolveConfiguredWorkerUrl(workerUrlProvider()) == null) {
      return
    }
    if (request.notificationId.isBlank() || request.recipientId.isBlank()) {
      return
    }
    val constraints =
      Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    val workRequest =
      OneTimeWorkRequestBuilder<PushDispatchWorker>()
        .setConstraints(constraints)
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .setInputData(PushDispatchWorker.buildInputData(request))
        .build()

    runCatching {
      WorkManager.getInstance(appContext).enqueueUniqueWork(
        "push_dispatch_${request.recipientId}_${request.notificationId}",
        ExistingWorkPolicy.KEEP,
        workRequest,
      )
    }.onFailure { err ->
      Log.w(TAG, "Unable to enqueue push dispatch worker", err)
    }
  }

  private companion object {
    const val TAG = "VynozaPushScheduler"
  }
}
