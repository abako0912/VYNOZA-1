package com.vynoza.app.data.studio

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.opengl.GLES20
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import com.vynoza.app.core.studio.AudioMixSettings
import com.vynoza.app.core.studio.EditorMediaClip
import com.vynoza.app.core.studio.EditorMediaKind
import com.vynoza.app.core.studio.EditorTextAlignment
import com.vynoza.app.core.studio.EditorTextOverlay
import com.vynoza.app.core.studio.EditorTransitionStyle
import com.vynoza.app.core.studio.MusicSource
import com.vynoza.app.core.studio.MusicTrack
import com.vynoza.app.core.studio.MusicTrimSelection
import com.vynoza.app.core.studio.StudioEffectCatalog
import com.vynoza.app.core.templates.TemplateFitMode
import com.vynoza.app.core.templates.TemplateParameters
import com.vynoza.app.core.templates.TemplateRecipe
import com.vynoza.app.core.templates.TemplateRecipeEngine
import com.vynoza.app.core.templates.TemplateTransitionType
import com.vynoza.app.data.music.AudiusLicenseEvaluator
import com.vynoza.app.data.music.AudiusMusicRepository
import com.vynoza.app.data.music.MusicLicenseDecision
import com.vynoza.app.data.templates.CinematicPortraitGlEffect
import com.vynoza.app.data.templates.CloneEchoGlEffect
import com.vynoza.app.data.templates.MotionBlurGlEffect
import com.vynoza.app.data.templates.MultipleExposureGlEffect
import com.vynoza.app.data.templates.TemplateMediaStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

data class StudioExportRequest(
  val clips: List<EditorMediaClip>,
  val effectPresetId: String = StudioEffectCatalog.EFFECT_NONE_ID,
  val transitionStyle: EditorTransitionStyle = EditorTransitionStyle.NONE,
  val textOverlay: EditorTextOverlay = EditorTextOverlay(),
  val stickerOverlay: com.vynoza.app.core.studio.EditorStickerOverlay = com.vynoza.app.core.studio.EditorStickerOverlay(),
  val captionOverlay: com.vynoza.app.core.studio.EditorCaptionOverlay = com.vynoza.app.core.studio.EditorCaptionOverlay(),
  val selectedMusic: MusicTrimSelection? = null,
  val audioMix: AudioMixSettings = AudioMixSettings(),
  val outputPrefix: String = "vynoza_edit",
  val templateRecipe: TemplateRecipe? = null,
)

data class PlannedClipMix(
  val clipId: String,
  val kind: EditorMediaKind,
  val trimStartMs: Long,
  val trimEndMs: Long,
  val includeOriginalAudio: Boolean,
  val originalAudioVolume: Float,
)

data class StudioExportPlan(
  val clips: List<PlannedClipMix>,
  val totalVideoDurationMs: Long,
  val includeBackgroundMusic: Boolean,
  val musicStartMs: Long,
  val musicEndMs: Long,
  val musicSyncOffsetMs: Long,
  val loopMusic: Boolean,
  val musicVolume: Float,
  val licenseDecision: MusicLicenseDecision,
)

interface StudioVideoExportDriver {
  suspend fun exportComposition(
    context: Context,
    composition: Composition,
    outputFile: File,
    onProgress: (Float) -> Unit,
  ): Result<File>
}

interface TransientAudioFetcher {
  suspend fun downloadTransientAudio(
    context: Context,
    track: MusicTrack,
    targetFile: File,
  ): Result<File>
}

interface ClipMediaInspector {
  fun hasAudioTrack(context: Context, uri: Uri): Boolean
  fun verifyOutputMp4Valid(context: Context, outputFile: File): Boolean
}

@OptIn(UnstableApi::class)
class Media3StudioExportDriver : StudioVideoExportDriver {
  override suspend fun exportComposition(
    context: Context,
    composition: Composition,
    outputFile: File,
    onProgress: (Float) -> Unit,
  ): Result<File> =
    withContext(Dispatchers.Main.immediate) {
      suspendCancellableCoroutine { continuation ->
        val mainHandler = Handler(Looper.getMainLooper())
        val progressHolder = ProgressHolder()
        var finished = false
        var transformerRef: Transformer? = null

        val pollRunnable =
          object : Runnable {
            override fun run() {
              if (finished) return
              val t = transformerRef ?: return
              val state = t.getProgress(progressHolder)
              if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                onProgress((progressHolder.progress / 100f).coerceIn(0.05f, 0.98f))
              }
              mainHandler.postDelayed(this, PROGRESS_POLL_INTERVAL_MS)
            }
          }

        val listener =
          object : Transformer.Listener {
            override fun onCompleted(comp: Composition, exportResult: ExportResult) {
              if (finished) return
              finished = true
              mainHandler.removeCallbacks(pollRunnable)
              if (!outputFile.exists() || outputFile.length() <= 0L) {
                TemplateMediaStorage.safeDelete(outputFile)
                if (continuation.isActive) {
                  continuation.resume(
                    Result.failure(IOException("Export finished but produced an empty MP4 file."))
                  )
                }
                return
              }
              onProgress(1f)
              if (continuation.isActive) {
                continuation.resume(Result.success(outputFile))
              }
            }

            override fun onError(
              comp: Composition,
              exportResult: ExportResult,
              exportException: ExportException,
            ) {
              if (finished) return
              finished = true
              mainHandler.removeCallbacks(pollRunnable)
              TemplateMediaStorage.safeDelete(outputFile)
              val rawMessage = exportException.localizedMessage?.takeIf { it.isNotBlank() }
              val friendly =
                when {
                  rawMessage?.contains("codec", ignoreCase = true) == true ->
                    "Device codec error while encoding (${exportException.errorCodeName}). Try trimming shorter or choosing Normal effect."
                  else -> rawMessage ?: "Video export failed (${exportException.errorCodeName})."
                }
              if (continuation.isActive) {
                continuation.resume(Result.failure(IOException(friendly, exportException)))
              }
            }
          }

        try {
          val transformer =
            Transformer.Builder(context.applicationContext)
              .setLooper(Looper.getMainLooper())
              .addListener(listener)
              .build()
          transformerRef = transformer

          continuation.invokeOnCancellation {
            finished = true
            mainHandler.removeCallbacks(pollRunnable)
            mainHandler.post {
              runCatching { transformer.cancel() }
              TemplateMediaStorage.safeDelete(outputFile)
            }
          }

          onProgress(0.08f)
          transformer.start(composition, outputFile.absolutePath)
          mainHandler.postDelayed(pollRunnable, PROGRESS_POLL_INTERVAL_MS)
        } catch (e: CancellationException) {
          finished = true
          mainHandler.removeCallbacks(pollRunnable)
          TemplateMediaStorage.safeDelete(outputFile)
          throw e
        } catch (e: Exception) {
          finished = true
          mainHandler.removeCallbacks(pollRunnable)
          TemplateMediaStorage.safeDelete(outputFile)
          if (continuation.isActive) {
            continuation.resume(
              Result.failure(IOException(e.localizedMessage ?: "Unable to start Media3 video export.", e))
            )
          }
        }
      }
    }

  private companion object {
    const val PROGRESS_POLL_INTERVAL_MS = 120L
  }
}

class OkHttpTransientAudiusAudioFetcher(
  private val apiKey: String? = AudiusMusicRepository.resolveConfiguredApiKey(),
  private val httpClient: OkHttpClient =
    OkHttpClient.Builder()
      .connectTimeout(15, TimeUnit.SECONDS)
      .readTimeout(30, TimeUnit.SECONDS)
      .followRedirects(true)
      .build(),
) : TransientAudioFetcher {
  override suspend fun downloadTransientAudio(
    context: Context,
    track: MusicTrack,
    targetFile: File,
  ): Result<File> =
    withContext(Dispatchers.IO) {
      runCatching {
        val builder =
          Request.Builder()
            .url(track.streamUrl)
            .header("User-Agent", "VYNOZA-Android")
            .get()
        val isAudiusStream =
          track.source == com.vynoza.app.core.studio.MusicSource.AUDIUS ||
            AudiusMusicRepository.isAudiusHost(track.streamUrl)
        val cleanKey = AudiusMusicRepository.sanitizeApiKey(apiKey)
        if (isAudiusStream && !cleanKey.isNullOrBlank()) {
          builder.header("x-api-key", cleanKey)
        }
        val sourceLabel =
          if (track.source == com.vynoza.app.core.studio.MusicSource.VYNOZA_LIBRARY) {
            "VYNOZA Library"
          } else {
            "Audius"
          }
        httpClient.newCall(builder.build()).execute().use { response ->
          if (!response.isSuccessful) {
            throw IOException("Unable to fetch $sourceLabel audio stream (HTTP ${response.code}).")
          }
          val body = response.body ?: throw IOException("Empty $sourceLabel audio stream response.")
          targetFile.parentFile?.mkdirs()
          body.byteStream().use { input ->
            FileOutputStream(targetFile).use { output ->
              input.copyTo(output)
            }
          }
        }
        if (!targetFile.exists() || targetFile.length() <= 0L) {
          throw IOException("Downloaded $sourceLabel audio buffer is empty.")
        }
        targetFile
      }
    }
}

object DefaultClipMediaInspector : ClipMediaInspector {
  override fun hasAudioTrack(context: Context, uri: Uri): Boolean {
    val extractor = MediaExtractor()
    return try {
      if (uri.scheme == "file" && uri.path != null) {
        extractor.setDataSource(uri.path!!)
      } else {
        extractor.setDataSource(context, uri, null)
      }
      (0 until extractor.trackCount).any { idx ->
        val mime = extractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME).orEmpty()
        mime.startsWith("audio/", ignoreCase = true)
      }
    } catch (_: Exception) {
      // Fall back to keeping audio attempt on content URIs if extractor probing fails
      true
    } finally {
      runCatching { extractor.release() }
    }
  }

  override fun verifyOutputMp4Valid(context: Context, outputFile: File): Boolean {
    if (!outputFile.exists() || outputFile.length() <= 0L) return false
    val duration = StudioMediaProcessor.probeVideoDurationMs(context, Uri.fromFile(outputFile))
    return duration != null && duration > 0L
  }
}

@OptIn(UnstableApi::class)
class StudioVideoExporter(
  private val exportDriver: StudioVideoExportDriver = Media3StudioExportDriver(),
  private val audioFetcher: TransientAudioFetcher = OkHttpTransientAudiusAudioFetcher(),
  private val mediaInspector: ClipMediaInspector = DefaultClipMediaInspector,
) {

  fun buildExportPlan(
    request: StudioExportRequest,
    clipHasAudioProvider: (EditorMediaClip) -> Boolean,
  ): Result<StudioExportPlan> =
    runCatching {
      require(request.clips.isNotEmpty()) { "Select or record at least one clip before exporting." }
      val mix = request.audioMix.normalized()

      val recipe = request.templateRecipe?.normalized()
      val compiledSpecs =
        if (recipe != null && recipe.slots.isNotEmpty()) {
          TemplateRecipeEngine.compileClipRenderSpecs(
            clips = request.clips,
            recipe = recipe,
            originalAudioVolumeFallback = mix.originalAudioVolume,
            clipHasAudioProvider = clipHasAudioProvider,
          )
        } else {
          null
        }

      val plannedClips =
        if (compiledSpecs != null) {
          compiledSpecs.map { spec ->
            val clip = spec.clip
            when (clip.kind) {
              EditorMediaKind.PHOTO -> {
                val dur = spec.slot.durationMs.coerceIn(500L, 60_000L)
                PlannedClipMix(
                  clipId = clip.id,
                  kind = EditorMediaKind.PHOTO,
                  trimStartMs = 0L,
                  trimEndMs = dur,
                  includeOriginalAudio = false,
                  originalAudioVolume = 0f,
                )
              }
              EditorMediaKind.VIDEO -> {
                val safeStart = clip.trimStartMs.coerceIn(0L, (clip.durationMs - 500L).coerceAtLeast(0L))
                val safeEnd = clip.trimEndMs.coerceIn((safeStart + 500L).coerceAtMost(clip.durationMs), clip.durationMs)
                PlannedClipMix(
                  clipId = clip.id,
                  kind = EditorMediaKind.VIDEO,
                  trimStartMs = safeStart,
                  trimEndMs = safeEnd,
                  includeOriginalAudio = spec.includeOriginalAudio,
                  originalAudioVolume = spec.resolvedAudioVolume,
                )
              }
            }
          }
        } else {
          request.clips.map { clip ->
            when (clip.kind) {
              EditorMediaKind.PHOTO -> {
                val dur = clip.durationMs.coerceIn(1_000L, 15_000L)
                PlannedClipMix(
                  clipId = clip.id,
                  kind = EditorMediaKind.PHOTO,
                  trimStartMs = 0L,
                  trimEndMs = dur,
                  includeOriginalAudio = false,
                  originalAudioVolume = 0f,
                )
              }

              EditorMediaKind.VIDEO -> {
                val safeStart = clip.trimStartMs.coerceIn(0L, (clip.durationMs - 500L).coerceAtLeast(0L))
                val safeEnd = clip.trimEndMs.coerceIn((safeStart + 500L).coerceAtMost(clip.durationMs), clip.durationMs)
                val sourceHasAudio = clipHasAudioProvider(clip)
                val keepOriginalAudio = sourceHasAudio && mix.originalAudioVolume > 0.001f
                PlannedClipMix(
                  clipId = clip.id,
                  kind = EditorMediaKind.VIDEO,
                  trimStartMs = safeStart,
                  trimEndMs = safeEnd,
                  includeOriginalAudio = keepOriginalAudio,
                  originalAudioVolume = if (keepOriginalAudio) mix.originalAudioVolume else 0f,
                )
              }
            }
          }
        }

      val totalDurationMs =
        plannedClips.sumOf { (it.trimEndMs - it.trimStartMs).coerceAtLeast(500L) }

      val selectedMusic = request.selectedMusic
      val licenseDecision = AudiusLicenseEvaluator.evaluate(selectedMusic?.track)
      val wantsMusic = selectedMusic != null && mix.musicVolume > 0.001f

      if (wantsMusic && !licenseDecision.canEmbed) {
        throw IllegalStateException(
          "Cannot embed \"${selectedMusic.track.title}\": ${licenseDecision.explanation}"
        )
      }

      val includeMusic = wantsMusic && licenseDecision.canEmbed && mix.syncOffsetMs < totalDurationMs
      val musicStartMs = selectedMusic?.clampedStartMs ?: 0L
      val rawMusicEndMs = selectedMusic?.endMs ?: 0L
      val musicWindowMs = (rawMusicEndMs - musicStartMs).coerceAtLeast(500L)
      val remainingAfterOffsetMs = (totalDurationMs - mix.syncOffsetMs).coerceAtLeast(500L)
      val loopMusic = includeMusic && remainingAfterOffsetMs > musicWindowMs
      val effectiveMusicEndMs =
        if (!includeMusic) {
          0L
        } else if (loopMusic) {
          rawMusicEndMs
        } else {
          minOf(rawMusicEndMs, musicStartMs + remainingAfterOffsetMs)
        }

      StudioExportPlan(
        clips = plannedClips,
        totalVideoDurationMs = totalDurationMs,
        includeBackgroundMusic = includeMusic,
        musicStartMs = musicStartMs,
        musicEndMs = effectiveMusicEndMs,
        musicSyncOffsetMs = mix.syncOffsetMs,
        loopMusic = loopMusic,
        musicVolume = mix.musicVolume,
        licenseDecision = licenseDecision,
      )
    }

  suspend fun exportEditedVideo(
    context: Context,
    request: StudioExportRequest,
    onProgress: (Float) -> Unit = {},
  ): Result<File> {
    var transientAudioFile: File? = null
    var outputFile: File? = null
    return try {
      val estimatedInputBytes =
        withContext(Dispatchers.IO) {
          request.clips.sumOf { clip ->
            runCatching {
              context.contentResolver.openAssetFileDescriptor(Uri.parse(clip.uriString), "r")?.use {
                it.length.coerceAtLeast(0L)
              } ?: 0L
            }.getOrDefault(0L)
          }.takeIf { it > 0L }
        }
      TemplateMediaStorage.ensureEnoughStorageForVideo(context, estimatedInputBytes).getOrThrow()

      withContext(Dispatchers.IO) {
        request.clips.forEach { clip ->
          if (!StudioDraftMediaHelper.isUriReadable(context, clip.uriString)) {
            throw IOException("Media file \"${clip.displayName}\" is missing or cannot be opened.")
          }
        }
      }

      val plan =
        withContext(Dispatchers.IO) {
          buildExportPlan(request) { clip ->
            mediaInspector.hasAudioTrack(context, Uri.parse(clip.uriString))
          }.getOrThrow()
        }

      onProgress(0.03f)
      val musicFileUri: Uri? =
        if (plan.includeBackgroundMusic && request.selectedMusic != null) {
          val selectedTrack = request.selectedMusic.track
          if (isLocalAudioTrack(selectedTrack)) {
            val localUri = Uri.parse(selectedTrack.streamUrl)
            if (!StudioDraftMediaHelper.isUriReadable(context, selectedTrack.streamUrl)) {
              throw IOException("Selected phone audio file \"${selectedTrack.title}\" could not be opened.")
            }
            localUri
          } else {
            val ext = resolveTransientAudioExtension(selectedTrack.streamUrl)
            val tempAudio =
              StudioFilePaths.createTempCameraFile(context, "studio_mix_tmp", ext)
            transientAudioFile = tempAudio
            audioFetcher.downloadTransientAudio(context, selectedTrack, tempAudio).getOrThrow()
            Uri.fromFile(tempAudio)
          }
        } else {
          null
        }

      onProgress(0.07f)
      val composition = buildMedia3Composition(request, plan, musicFileUri)
      outputFile =
        StudioFilePaths.createPersistentStudioFile(context, request.outputPrefix, "mp4")

      val exportResult =
        exportDriver.exportComposition(context, composition, outputFile) { p ->
          onProgress((0.07f + p * 0.93f).coerceIn(0.07f, 1f))
        }

      exportResult.onSuccess { exported ->
        val valid =
          withContext(Dispatchers.IO) {
            mediaInspector.verifyOutputMp4Valid(context, exported)
          }
        if (!valid) {
          TemplateMediaStorage.safeDelete(exported)
          return Result.failure(IOException("Exported MP4 file is unreadable or has zero duration."))
        }
      }.onFailure {
        TemplateMediaStorage.safeDelete(outputFile)
      }

      exportResult
    } catch (e: CancellationException) {
      TemplateMediaStorage.safeDelete(outputFile)
      throw e
    } catch (e: Exception) {
      TemplateMediaStorage.safeDelete(outputFile)
      Result.failure(e)
    } finally {
      // Never retain downloaded Audius audio files beyond active mixing
      TemplateMediaStorage.safeDelete(transientAudioFile)
    }
  }

  internal fun buildMedia3Composition(
    request: StudioExportRequest,
    plan: StudioExportPlan,
    transientMusicUri: Uri?,
  ): Composition {
    val recipe = request.templateRecipe?.normalized()
    val compiledSpecs =
      if (recipe != null && recipe.slots.isNotEmpty()) {
        TemplateRecipeEngine.compileClipRenderSpecs(
          clips = request.clips,
          recipe = recipe,
          originalAudioVolumeFallback = request.audioMix.normalized().originalAudioVolume,
          clipHasAudioProvider = { true },
        )
      } else {
        null
      }

    fun buildMusicSequence(): EditedMediaItemSequence? {
      if (!plan.includeBackgroundMusic || transientMusicUri == null) return null
      fun buildMusicItem(startMs: Long, endMs: Long): EditedMediaItem {
        val clipped =
          MediaItem.Builder()
            .setUri(transientMusicUri)
            .setClippingConfiguration(
              MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(startMs)
                .setEndPositionMs(endMs)
                .build()
            )
            .build()
        val musicFadeInMs = recipe?.music?.fadeInMs ?: 0L
        val musicFadeOutMs = recipe?.music?.fadeOutMs ?: 0L
        val processors: List<AudioProcessor> =
          if (musicFadeInMs > 0L || musicFadeOutMs > 0L) {
            listOf(
              FadeVolumeAudioProcessor(
                baseVolume = plan.musicVolume,
                totalDurationMs = (plan.totalVideoDurationMs - plan.musicSyncOffsetMs).coerceAtLeast(500L),
                fadeInMs = musicFadeInMs,
                fadeOutMs = musicFadeOutMs,
              )
            )
          } else if (plan.musicVolume < 0.999f) {
            listOf(VolumeAudioProcessor(plan.musicVolume))
          } else {
            emptyList()
          }
        return EditedMediaItem.Builder(clipped)
          .setRemoveVideo(true)
          .setEffects(Effects(processors, emptyList()))
          .build()
      }

      val musicSequenceBuilder =
        EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
      if (plan.musicSyncOffsetMs > 0L) {
        musicSequenceBuilder.addGap(plan.musicSyncOffsetMs * 1_000L)
      }

      if (plan.loopMusic) {
        if (plan.musicSyncOffsetMs == 0L) {
          musicSequenceBuilder.addItem(buildMusicItem(plan.musicStartMs, plan.musicEndMs))
          musicSequenceBuilder.setIsLooping(true)
        } else {
          val windowMs = (plan.musicEndMs - plan.musicStartMs).coerceAtLeast(500L)
          val remainingMs = (plan.totalVideoDurationMs - plan.musicSyncOffsetMs).coerceAtLeast(500L)
          val fullLoops = (remainingMs / windowMs).toInt()
          val tailMs = remainingMs % windowMs
          repeat(fullLoops) {
            musicSequenceBuilder.addItem(buildMusicItem(plan.musicStartMs, plan.musicEndMs))
          }
          if (tailMs > 0L) {
            musicSequenceBuilder.addItem(buildMusicItem(plan.musicStartMs, plan.musicStartMs + tailMs))
          }
        }
      } else {
        musicSequenceBuilder.addItem(buildMusicItem(plan.musicStartMs, plan.musicEndMs))
      }
      return musicSequenceBuilder.build()
    }

    // Dual-track overlapping Composition for genuine two-stream CROSS_FADE, SLIDE_LEFT, and ZOOM_IN transitions
    if (recipe != null && compiledSpecs != null && request.clips.size > 1) {
      val plannedDurationsMs =
        request.clips.zip(plan.clips).map { (clip, planned) ->
          when (clip.kind) {
            EditorMediaKind.PHOTO -> planned.trimEndMs.coerceAtLeast(500L)
            EditorMediaKind.VIDEO -> (planned.trimEndMs - planned.trimStartMs).coerceAtLeast(500L)
          }
        }
      val overlapPlan =
        TemplateRecipeEngine.buildOverlapTimeline(
          clips = request.clips,
          recipe = recipe,
          originalAudioVolumeFallback = request.audioMix.normalized().originalAudioVolume,
          clipHasAudioProvider = { true },
          plannedDurationsOverrideMs = plannedDurationsMs,
          plannedVideoTrimStartOverrideMs = plan.clips.map { it.trimStartMs },
          plannedVideoTrimEndOverrideMs = plan.clips.map { it.trimEndMs },
        )

      if (overlapPlan.usesDualTrackOverlap) {
        val videoSequences =
          (0..1).map { trackIdx ->
            val seqBuilder = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO))
            var cursorMs = 0L
            overlapPlan.scheduledClips
              .filter { it.trackIndex == trackIdx }
              .forEach { scheduled ->
                if (scheduled.renderStartMs > cursorMs) {
                  seqBuilder.addGap((scheduled.renderStartMs - cursorMs) * 1_000L)
                }
                val clip = scheduled.clip
                val planned = plan.clips[scheduled.clipIndex]
                val spec = scheduled.spec
                val uri = Uri.parse(clip.uriString)
                val renderDurationMs = scheduled.renderDurationMs
                val renderDurationUs = renderDurationMs * 1_000L

                val layoutMode =
                  if (spec.slot.fitMode == TemplateFitMode.CROP_FILL) {
                    Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                  } else {
                    Presentation.LAYOUT_SCALE_TO_FIT
                  }
                val presentationEffect: Effect =
                  Presentation.createForWidthAndHeight(recipe.outputWidth, recipe.outputHeight, layoutMode)
                val motionEffect: Effect =
                  RecipeSlotMotionTransformation(spec.slot, renderDurationUs)
                val colorEffects = buildStyleEffectsForPreset(spec.resolvedEffectPresetId)

                // Apply single-stream GL shader only on non-overlapping boundaries (DIP_TO_BLACK / FLASH_WHITE)
                val nonOverlapFadeIn =
                  if (!scheduled.usesOverlapForFadeIn && !spec.fadeInTransition.supportsTrueOverlap) {
                    spec.fadeInTransition
                  } else {
                    TemplateTransitionType.NONE
                  }
                val nonOverlapFadeOut =
                  if (!scheduled.usesOverlapForFadeOut && !spec.fadeOutTransition.supportsTrueOverlap) {
                    spec.fadeOutTransition
                  } else {
                    TemplateTransitionType.NONE
                  }
                val boundaryEffects: List<Effect> =
                  if (nonOverlapFadeIn != TemplateTransitionType.NONE || nonOverlapFadeOut != TemplateTransitionType.NONE) {
                    listOf(
                      RecipeSlotTransitionGlEffect(
                        clipDurationUs = renderDurationUs,
                        fadeInTransition = nonOverlapFadeIn,
                        fadeInDurationUs = spec.fadeInDurationMs * 1_000L,
                        fadeOutTransition = nonOverlapFadeOut,
                        fadeOutDurationUs = spec.fadeOutDurationMs * 1_000L,
                      )
                    )
                  } else {
                    emptyList()
                  }

                val clipVideoEffects = listOf(presentationEffect, motionEffect) + colorEffects + boundaryEffects
                val item =
                  when (clip.kind) {
                    EditorMediaKind.PHOTO -> {
                      val mediaItem =
                        MediaItem.Builder()
                          .setUri(uri)
                          .setImageDurationMs(renderDurationMs)
                          .build()
                      EditedMediaItem.Builder(mediaItem)
                        .setFrameRate(recipe.fps.coerceIn(24, 60))
                        .setRemoveAudio(true)
                        .setEffects(Effects(emptyList(), clipVideoEffects))
                        .build()
                    }
                    EditorMediaKind.VIDEO -> {
                      val mediaItem =
                        MediaItem.Builder()
                          .setUri(uri)
                          .setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                              .setStartPositionMs(planned.trimStartMs)
                              .setEndPositionMs(planned.trimEndMs + scheduled.outgoingOverlapMs)
                              .build()
                          )
                          .build()
                      EditedMediaItem.Builder(mediaItem)
                        .setRemoveAudio(true)
                        .setEffects(Effects(emptyList(), clipVideoEffects))
                        .build()
                    }
                  }
                seqBuilder.addItem(item)
                cursorMs = scheduled.renderEndMs
              }
            if (cursorMs < overlapPlan.totalDurationMs) {
              seqBuilder.addGap((overlapPlan.totalDurationMs - cursorMs) * 1_000L)
            }
            seqBuilder.build()
          }

        val allSequences = mutableListOf<EditedMediaItemSequence>()
        allSequences.addAll(videoSequences)

        // Separate dedicated audio track for original clip audio so overlaps never duplicate audio
        if (plan.clips.any { it.includeOriginalAudio }) {
          val origAudioBuilder = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
          var audioCursorMs = 0L
          overlapPlan.scheduledClips.forEach { scheduled ->
            val planned = plan.clips[scheduled.clipIndex]
            if (planned.includeOriginalAudio && scheduled.clip.kind == EditorMediaKind.VIDEO) {
              if (scheduled.baseStartMs > audioCursorMs) {
                origAudioBuilder.addGap((scheduled.baseStartMs - audioCursorMs) * 1_000L)
              }
              val mediaItem =
                MediaItem.Builder()
                  .setUri(Uri.parse(scheduled.clip.uriString))
                  .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                      .setStartPositionMs(planned.trimStartMs)
                      .setEndPositionMs(planned.trimEndMs)
                      .build()
                  )
                  .build()
              val procs: List<AudioProcessor> =
                if (planned.originalAudioVolume < 0.999f) {
                  listOf(VolumeAudioProcessor(planned.originalAudioVolume))
                } else {
                  emptyList()
                }
              origAudioBuilder.addItem(
                EditedMediaItem.Builder(mediaItem)
                  .setRemoveVideo(true)
                  .setEffects(Effects(procs, emptyList()))
                  .build()
              )
              audioCursorMs = scheduled.baseStartMs + scheduled.baseDurationMs
            }
          }
          if (audioCursorMs < overlapPlan.totalDurationMs) {
            origAudioBuilder.addGap((overlapPlan.totalDurationMs - audioCursorMs) * 1_000L)
          }
          allSequences.add(origAudioBuilder.build())
        }

        buildMusicSequence()?.let { allSequences.add(it) }

        val compositionVideoEffects: List<Effect> =
          if (recipe.textOverlays.isNotEmpty()) {
            val activeOverlays = recipe.textOverlays.filter { it.displayText.isNotBlank() }
            if (activeOverlays.isNotEmpty()) {
              val textureOverlays: List<TextureOverlay> =
                activeOverlays.map { ov ->
                  RecipeTimedTextBitmapOverlay(
                    overlay = ov,
                    clipStartTimeMs = 0L,
                    outputWidth = recipe.outputWidth,
                    outputHeight = recipe.outputHeight,
                  )
                }
              listOf(OverlayEffect(ImmutableList.copyOf(textureOverlays)))
            } else {
              emptyList()
            }
          } else {
            buildEditorOverlayEffects(request)
          }

        val compositionBuilder =
          Composition.Builder(allSequences)
            .setVideoCompositorSettings(
              RecipeOverlapVideoCompositorSettings(
                overlapPlan = overlapPlan,
                outputWidth = recipe.outputWidth,
                outputHeight = recipe.outputHeight,
              )
            )
        if (compositionVideoEffects.isNotEmpty()) {
          compositionBuilder.setEffects(Effects(emptyList(), compositionVideoEffects))
        }
        return compositionBuilder.build()
      }
    }

    val totalClips = request.clips.size
    var timelineCursorMs = 0L
    val editedVideoItems =
      request.clips.zip(plan.clips).mapIndexed { index, (clip, planned) ->
        val uri = Uri.parse(clip.uriString)
        val clipDurationMs =
          when (clip.kind) {
            EditorMediaKind.PHOTO ->
              if (recipe != null) planned.trimEndMs.coerceAtLeast(500L)
              else planned.trimEndMs.coerceAtLeast(1_000L)
            EditorMediaKind.VIDEO -> (planned.trimEndMs - planned.trimStartMs).coerceAtLeast(500L)
          }
        val clipDurationUs = clipDurationMs * 1_000L
        val clipStartMs = timelineCursorMs
        timelineCursorMs += clipDurationMs

        val spec = compiledSpecs?.getOrNull(index)
        val clipVideoEffects: List<Effect> =
          if (recipe != null && spec != null) {
            val layoutMode =
              if (spec.slot.fitMode == TemplateFitMode.CROP_FILL) {
                Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
              } else {
                Presentation.LAYOUT_SCALE_TO_FIT
              }
            val presentationEffect: Effect =
              Presentation.createForWidthAndHeight(recipe.outputWidth, recipe.outputHeight, layoutMode)
            val colorEffects = buildStyleEffectsForPreset(spec.resolvedEffectPresetId)
            val motionEffect: Effect =
              RecipeSlotMotionTransformation(spec.slot, clipDurationUs)
            val transitionEffects: List<Effect> =
              if (
                spec.fadeInTransition != TemplateTransitionType.NONE ||
                spec.fadeOutTransition != TemplateTransitionType.NONE
              ) {
                listOf(
                  RecipeSlotTransitionGlEffect(
                    clipDurationUs = clipDurationUs,
                    fadeInTransition = spec.fadeInTransition,
                    fadeInDurationUs = spec.fadeInDurationMs * 1_000L,
                    fadeOutTransition = spec.fadeOutTransition,
                    fadeOutDurationUs = spec.fadeOutDurationMs * 1_000L,
                  )
                )
              } else {
                emptyList()
              }
            val recipeOverlayEffects: List<Effect> =
              if (recipe.textOverlays.isNotEmpty()) {
                val activeOverlays =
                  recipe.textOverlays.filter { ov ->
                    ov.displayText.isNotBlank() &&
                      ov.endTimeMs >= clipStartMs &&
                      ov.startTimeMs <= clipStartMs + clipDurationMs
                  }
                if (activeOverlays.isNotEmpty()) {
                  val textureOverlays: List<TextureOverlay> =
                    activeOverlays.map { ov ->
                      RecipeTimedTextBitmapOverlay(
                        overlay = ov,
                        clipStartTimeMs = clipStartMs,
                        outputWidth = recipe.outputWidth,
                        outputHeight = recipe.outputHeight,
                      )
                    }
                  listOf(OverlayEffect(ImmutableList.copyOf(textureOverlays)))
                } else {
                  emptyList()
                }
              } else {
                buildEditorOverlayEffects(request)
              }
            listOf(presentationEffect, motionEffect) + colorEffects + transitionEffects + recipeOverlayEffects
          } else {
            val baseVideoEffects = buildStudioVideoEffects(request.effectPresetId)
            val overlayEffects: List<Effect> = buildEditorOverlayEffects(request)
            val transitionEffects: List<Effect> =
              if (totalClips > 1 && request.transitionStyle != EditorTransitionStyle.NONE) {
                val fadeIn = index > 0
                val fadeOut = index < totalClips - 1
                val fadeDurationUs =
                  when (request.transitionStyle) {
                    EditorTransitionStyle.CROSS_FADE -> 350_000L
                    EditorTransitionStyle.DIP_TO_BLACK -> 280_000L
                    EditorTransitionStyle.NONE -> 0L
                  }
                listOf(
                  StudioClipFadeGlEffect(
                    clipDurationUs = clipDurationUs,
                    fadeDurationUs = fadeDurationUs,
                    fadeIn = fadeIn,
                    fadeOut = fadeOut,
                    softAlphaBlend = request.transitionStyle == EditorTransitionStyle.CROSS_FADE,
                  )
                )
              } else {
                emptyList()
              }
            baseVideoEffects + transitionEffects + overlayEffects
          }

        val audioProcessors: List<AudioProcessor> =
          if (planned.includeOriginalAudio && planned.originalAudioVolume < 0.999f) {
            listOf(VolumeAudioProcessor(planned.originalAudioVolume))
          } else {
            emptyList()
          }

        when (clip.kind) {
          EditorMediaKind.PHOTO -> {
            val mediaItem =
              MediaItem.Builder()
                .setUri(uri)
                .setImageDurationMs(planned.trimEndMs)
                .build()
            EditedMediaItem.Builder(mediaItem)
              .setFrameRate(recipe?.fps?.coerceIn(24, 60) ?: 30)
              .setRemoveAudio(true)
              .setEffects(Effects(emptyList(), clipVideoEffects))
              .build()
          }

          EditorMediaKind.VIDEO -> {
            val mediaItem =
              MediaItem.Builder()
                .setUri(uri)
                .setClippingConfiguration(
                  MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(planned.trimStartMs)
                    .setEndPositionMs(planned.trimEndMs)
                    .build()
                )
                .build()
            val itemBuilder =
              EditedMediaItem.Builder(mediaItem)
                .setEffects(Effects(audioProcessors, clipVideoEffects))
            if (!planned.includeOriginalAudio) {
              itemBuilder.setRemoveAudio(true)
            }
            itemBuilder.build()
          }
        }
      }

    val anyOriginalAudioKept = plan.clips.any { it.includeOriginalAudio }
    val primarySequence =
      if (anyOriginalAudioKept) {
        EditedMediaItemSequence.withAudioAndVideoFrom(editedVideoItems)
      } else {
        EditedMediaItemSequence.withVideoFrom(editedVideoItems)
      }

    val musicSeq = buildMusicSequence()
    if (musicSeq != null) {
      return Composition.Builder(primarySequence, musicSeq).build()
    }

    return Composition.Builder(primarySequence).build()
  }

  private fun buildStudioVideoEffects(effectPresetId: String): List<Effect> {
    val baseScaling = Presentation.createForShortSide(720)
    return listOf(baseScaling) + buildStyleEffectsForPreset(effectPresetId)
  }

  private fun buildEditorOverlayEffects(request: StudioExportRequest): List<Effect> {
    val overlays = buildList<TextureOverlay> {
      if (request.textOverlay.isVisible) {
        add(StudioTextBitmapOverlay(request.textOverlay))
      }
      if (request.stickerOverlay.isVisible) {
        add(StudioStickerBitmapOverlay(request.stickerOverlay))
      }
      if (request.captionOverlay.isVisible) {
        add(StudioCaptionBitmapOverlay(request.captionOverlay))
      }
    }
    return if (overlays.isNotEmpty()) {
      listOf(OverlayEffect(ImmutableList.copyOf(overlays)))
    } else {
      emptyList()
    }
  }

  private fun buildStyleEffectsForPreset(effectPresetId: String): List<Effect> =
    when (effectPresetId) {
      StudioEffectCatalog.EFFECT_NONE_ID, "" -> emptyList()
      "cinematic_noir" ->
        listOf(StudioColorMatrixGlEffect(saturation = 0f, contrast = 1.24f, rBias = 0f, gBias = 0f, bBias = 0f))
      "violet_aura" ->
        listOf(StudioColorMatrixGlEffect(saturation = 1.12f, contrast = 1.06f, rBias = 0.04f, gBias = -0.02f, bBias = 0.09f))
      "golden_hour" ->
        listOf(StudioColorMatrixGlEffect(saturation = 1.12f, contrast = 1.04f, rBias = 0.07f, gBias = 0.03f, bBias = -0.05f))
      "cyber_prism" ->
        listOf(StudioColorMatrixGlEffect(saturation = 1.25f, contrast = 1.14f, rBias = 0.03f, gBias = -0.01f, bBias = 0.08f))
      "vhs_memories" ->
        listOf(StudioColorMatrixGlEffect(saturation = 0.88f, contrast = 0.96f, rBias = 0.05f, gBias = 0.03f, bBias = -0.03f))
      "polaroid_fade" ->
        listOf(StudioColorMatrixGlEffect(saturation = 0.90f, contrast = 0.90f, rBias = 0.06f, gBias = 0.05f, bBias = 0.07f))
      "clone_echo" -> listOf(CloneEchoGlEffect(TemplateParameters()))
      "motion_streak" -> listOf(MotionBlurGlEffect(TemplateParameters()))
      "double_exposure" -> listOf(MultipleExposureGlEffect(TemplateParameters()))
      else -> listOf(CinematicPortraitGlEffect(TemplateParameters()))
    }

  companion object {
    internal fun isLocalAudioTrack(track: MusicTrack): Boolean =
      track.source == MusicSource.LOCAL_DEVICE ||
        track.streamUrl.startsWith("content://", ignoreCase = true) ||
        track.streamUrl.startsWith("file://", ignoreCase = true)

    internal fun resolveTransientAudioExtension(streamUrl: String): String {
      val path = runCatching { Uri.parse(streamUrl).lastPathSegment.orEmpty() }.getOrDefault("")
      val ext = path.substringAfterLast('.', "").lowercase()
      return when (ext) {
        "mp3", "m4a", "aac", "ogg", "opus", "wav", "flac" -> ext
        else -> "mp3"
      }
    }
  }
}

@OptIn(UnstableApi::class)
private class StudioTextBitmapOverlay(
  private val overlay: EditorTextOverlay,
) : BitmapOverlay() {
  private val bitmap: android.graphics.Bitmap by lazy { renderTextBitmap(overlay) }

  override fun getBitmap(presentationTimeUs: Long): android.graphics.Bitmap = bitmap

  override fun getOverlaySettings(presentationTimeUs: Long): StaticOverlaySettings {
    val anchorY =
      when (overlay.position) {
        EditorTextAlignment.TOP -> 0.72f
        EditorTextAlignment.CENTER -> 0f
        EditorTextAlignment.BOTTOM -> -0.72f
      }
    return StaticOverlaySettings.Builder()
      .setBackgroundFrameAnchor(0f, anchorY)
      .build()
  }

  private fun renderTextBitmap(config: EditorTextOverlay): android.graphics.Bitmap {
    val text = config.text.trim().take(120)
    val fontSizePx = (44f * config.fontScale.coerceIn(0.6f, 1.8f))
    val paint =
      android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = config.colorArgb.toInt()
        textSize = fontSizePx
        textAlign = android.graphics.Paint.Align.CENTER
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        setShadowLayer(8f, 0f, 3f, android.graphics.Color.argb(190, 0, 0, 0))
      }
    val lines = text.split('\n').flatMap { line -> wrapLine(line, paint, 600f) }.take(6)
    val lineHeight = (paint.descent() - paint.ascent()) * 1.25f
    val maxWidth = lines.maxOfOrNull { paint.measureText(it) } ?: 100f
    val padX = 28f
    val padY = 18f
    val bmpW = (maxWidth + padX * 2f).toInt().coerceIn(64, 680)
    val bmpH = (lines.size * lineHeight + padY * 2f).toInt().coerceIn(48, 520)

    val bmp = android.graphics.Bitmap.createBitmap(bmpW, bmpH, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    val bgPaint =
      android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.argb(128, 12, 10, 20)
      }
    canvas.drawRoundRect(
      android.graphics.RectF(0f, 0f, bmpW.toFloat(), bmpH.toFloat()),
      20f,
      20f,
      bgPaint,
    )
    var y = padY - paint.ascent()
    val cx = bmpW / 2f
    for (line in lines) {
      canvas.drawText(line, cx, y, paint)
      y += lineHeight
    }
    return bmp
  }

  private fun wrapLine(text: String, paint: android.graphics.Paint, maxWidth: Float): List<String> {
    if (text.isBlank()) return listOf("")
    val words = text.split(" ")
    val out = mutableListOf<String>()
    var current = StringBuilder()
    for (word in words) {
      val candidate = if (current.isEmpty()) word else "$current $word"
      if (paint.measureText(candidate) <= maxWidth) {
        current = StringBuilder(candidate)
      } else {
        if (current.isNotEmpty()) out.add(current.toString())
        current = StringBuilder(word)
      }
    }
    if (current.isNotEmpty()) out.add(current.toString())
    return out
  }
}

@OptIn(UnstableApi::class)
private class StudioStickerBitmapOverlay(
  private val overlay: com.vynoza.app.core.studio.EditorStickerOverlay,
) : BitmapOverlay() {
  private val bitmap: android.graphics.Bitmap by lazy { renderStickerBitmap(overlay) }

  override fun getBitmap(presentationTimeUs: Long): android.graphics.Bitmap = bitmap

  override fun getOverlaySettings(presentationTimeUs: Long): StaticOverlaySettings {
    val anchorY =
      when (overlay.position) {
        EditorTextAlignment.TOP -> 0.58f
        EditorTextAlignment.CENTER -> 0f
        EditorTextAlignment.BOTTOM -> -0.50f
      }
    return StaticOverlaySettings.Builder()
      .setBackgroundFrameAnchor(0.55f, anchorY)
      .build()
  }

  private fun renderStickerBitmap(config: com.vynoza.app.core.studio.EditorStickerOverlay): android.graphics.Bitmap {
    val textSizePx = 112f * config.scale.coerceIn(0.7f, 1.8f)
    val paint =
      android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        textSize = textSizePx
        textAlign = android.graphics.Paint.Align.CENTER
      }
    val size = (textSizePx * 1.45f).toInt().coerceIn(96, 260)
    val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    val y = (size / 2f) - ((paint.descent() + paint.ascent()) / 2f)
    canvas.drawText(config.symbol, size / 2f, y, paint)
    return bmp
  }
}

@OptIn(UnstableApi::class)
private class StudioCaptionBitmapOverlay(
  private val overlay: com.vynoza.app.core.studio.EditorCaptionOverlay,
) : BitmapOverlay() {
  private val bitmap: android.graphics.Bitmap by lazy { renderCaptionBitmap(overlay) }

  override fun getBitmap(presentationTimeUs: Long): android.graphics.Bitmap = bitmap

  override fun getOverlaySettings(presentationTimeUs: Long): StaticOverlaySettings =
    StaticOverlaySettings.Builder()
      .setBackgroundFrameAnchor(0f, -0.78f)
      .build()

  private fun renderCaptionBitmap(config: com.vynoza.app.core.studio.EditorCaptionOverlay): android.graphics.Bitmap {
    val text = config.text.trim().take(120)
    val textColor =
      when (config.style) {
        com.vynoza.app.core.studio.EditorCaptionStyle.DARK -> android.graphics.Color.WHITE
        com.vynoza.app.core.studio.EditorCaptionStyle.PURPLE -> android.graphics.Color.WHITE
        com.vynoza.app.core.studio.EditorCaptionStyle.LIGHT -> android.graphics.Color.rgb(18, 14, 28)
      }
    val bgColor =
      when (config.style) {
        com.vynoza.app.core.studio.EditorCaptionStyle.DARK -> android.graphics.Color.argb(205, 12, 10, 20)
        com.vynoza.app.core.studio.EditorCaptionStyle.PURPLE -> android.graphics.Color.argb(220, 123, 44, 191)
        com.vynoza.app.core.studio.EditorCaptionStyle.LIGHT -> android.graphics.Color.argb(232, 248, 245, 255)
      }
    val paint =
      android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = textColor
        textSize = 36f
        textAlign = android.graphics.Paint.Align.CENTER
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
      }
    val words = text.split(" ")
    val lines = mutableListOf<String>()
    var cur = StringBuilder()
    for (word in words) {
      val candidate = if (cur.isEmpty()) word else "$cur $word"
      if (paint.measureText(candidate) <= 580f) {
        cur = StringBuilder(candidate)
      } else {
        if (cur.isNotEmpty()) lines.add(cur.toString())
        cur = StringBuilder(word)
      }
    }
    if (cur.isNotEmpty()) lines.add(cur.toString())
    val clippedLines = lines.take(3)
    val lineHeight = (paint.descent() - paint.ascent()) * 1.25f
    val maxWidth = clippedLines.maxOfOrNull { paint.measureText(it) } ?: 120f
    val padX = 28f
    val padY = 16f
    val bmpW = (maxWidth + padX * 2f).toInt().coerceIn(80, 680)
    val bmpH = (clippedLines.size * lineHeight + padY * 2f).toInt().coerceIn(52, 320)

    val bmp = android.graphics.Bitmap.createBitmap(bmpW, bmpH, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    val bgPaint =
      android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = bgColor
      }
    canvas.drawRoundRect(
      android.graphics.RectF(0f, 0f, bmpW.toFloat(), bmpH.toFloat()),
      22f,
      22f,
      bgPaint,
    )
    var y = padY - paint.ascent()
    for (line in clippedLines) {
      canvas.drawText(line, bmpW / 2f, y, paint)
      y += lineHeight
    }
    return bmp
  }
}

@OptIn(UnstableApi::class)
private class StudioClipFadeGlEffect(
  private val clipDurationUs: Long,
  private val fadeDurationUs: Long,
  private val fadeIn: Boolean,
  private val fadeOut: Boolean,
  private val softAlphaBlend: Boolean,
) : GlEffect {
  override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
    return object : BaseGlShaderProgram(false, 1) {
      private val glProgram = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER)

      override fun configure(inputWidth: Int, inputHeight: Int): Size = Size(inputWidth, inputHeight)

      override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        val safeFade = fadeDurationUs.coerceAtLeast(1L).coerceAtMost(clipDurationUs / 2L)
        var gain = 1f
        if (fadeIn && presentationTimeUs < safeFade) {
          val t = (presentationTimeUs.toFloat() / safeFade.toFloat()).coerceIn(0f, 1f)
          gain = minOf(gain, if (softAlphaBlend) 0.25f + 0.75f * t else t)
        }
        val remaining = (clipDurationUs - presentationTimeUs).coerceAtLeast(0L)
        if (fadeOut && remaining < safeFade) {
          val t = (remaining.toFloat() / safeFade.toFloat()).coerceIn(0f, 1f)
          gain = minOf(gain, if (softAlphaBlend) 0.25f + 0.75f * t else t)
        }
        glProgram.use()
        glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
        glProgram.setBufferAttribute(
          "aFramePosition",
          GlUtil.getNormalizedCoordinateBounds(),
          GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
        )
        glProgram.setFloatUniform("uGain", gain)
        glProgram.bindAttributesAndUniforms()
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GlUtil.checkGlError()
      }

      override fun release() {
        super.release()
        glProgram.delete()
      }
    }
  }

  private companion object {
    const val VERTEX_SHADER = """
attribute vec4 aFramePosition;
varying vec2 vTexSamplingCoord;
void main() {
  gl_Position = aFramePosition;
  vTexSamplingCoord = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""
    const val FRAGMENT_SHADER = """
precision mediump float;
uniform sampler2D uTexSampler;
uniform float uGain;
varying vec2 vTexSamplingCoord;

void main() {
  vec4 base = texture2D(uTexSampler, vTexSamplingCoord);
  gl_FragColor = vec4(base.rgb * uGain, base.a);
}
"""
  }
}

@OptIn(UnstableApi::class)
private class StudioColorMatrixGlEffect(
  private val saturation: Float,
  private val contrast: Float,
  private val rBias: Float,
  private val gBias: Float,
  private val bBias: Float,
) : GlEffect {
  override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
    return object : BaseGlShaderProgram(false, 1) {
      private val glProgram = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER)

      override fun configure(inputWidth: Int, inputHeight: Int): Size = Size(inputWidth, inputHeight)

      override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        glProgram.use()
        glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
        glProgram.setBufferAttribute(
          "aFramePosition",
          GlUtil.getNormalizedCoordinateBounds(),
          GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
        )
        glProgram.setFloatUniform("uSaturation", saturation)
        glProgram.setFloatUniform("uContrast", contrast)
        glProgram.setFloatUniform("uBiasR", rBias)
        glProgram.setFloatUniform("uBiasG", gBias)
        glProgram.setFloatUniform("uBiasB", bBias)
        glProgram.bindAttributesAndUniforms()
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GlUtil.checkGlError()
      }

      override fun release() {
        super.release()
        glProgram.delete()
      }
    }
  }

  private companion object {
    const val VERTEX_SHADER = """
attribute vec4 aFramePosition;
varying vec2 vTexSamplingCoord;
void main() {
  gl_Position = aFramePosition;
  vTexSamplingCoord = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""
    const val FRAGMENT_SHADER = """
precision mediump float;
uniform sampler2D uTexSampler;
uniform float uSaturation;
uniform float uContrast;
uniform float uBiasR;
uniform float uBiasG;
uniform float uBiasB;
varying vec2 vTexSamplingCoord;

void main() {
  vec4 base = texture2D(uTexSampler, vTexSamplingCoord);
  vec3 c = (base.rgb - 0.5) * uContrast + 0.5;
  float luma = dot(c, vec3(0.299, 0.587, 0.114));
  c = vec3(luma) + (c - vec3(luma)) * uSaturation;
  c += vec3(uBiasR, uBiasG, uBiasB);
  gl_FragColor = vec4(clamp(c, 0.0, 1.0), base.a);
}
"""
  }
}
