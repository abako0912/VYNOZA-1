package com.vynoza.app.data.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLES20
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.StaticOverlaySettings
import com.vynoza.app.core.templates.OverlapTimelinePlan
import com.vynoza.app.core.templates.TemplateRecipeEngine
import com.vynoza.app.core.templates.TemplateRecipeSlot
import com.vynoza.app.core.templates.TemplateRecipeTextOverlay
import com.vynoza.app.core.templates.TemplateTextAlign
import com.vynoza.app.core.templates.TemplateTextAnimation
import com.vynoza.app.core.templates.TemplateTextFontFamily
import com.vynoza.app.core.templates.TemplateTransitionType
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Applies per-slot static transform (scale, position, rotation) plus time-based motion animation
 * using the same math helper as the live Compose preview player.
 */
@OptIn(UnstableApi::class)
class RecipeSlotMotionTransformation(
  private val slot: TemplateRecipeSlot,
  private val clipDurationUs: Long,
) : MatrixTransformation {
  override fun getMatrix(presentationTimeUs: Long): Matrix {
    val safeDur = clipDurationUs.coerceAtLeast(1_000L)
    val progress = (presentationTimeUs.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f)
    val motion = TemplateRecipeEngine.evaluateSlotMotion(slot, progress)
    return Matrix().apply {
      postScale(motion.scale, motion.scale)
      postRotate(motion.rotationDeg)
      // Media3 NDC coordinates are -1..1 with +Y upward
      postTranslate(motion.translateXNorm, -motion.translateYNorm)
    }
  }
}

/**
 * Per-slot GL transition shader supporting cross-fade, dip-to-black, flash-white, slide-left, and zoom-in.
 */
@OptIn(UnstableApi::class)
class RecipeSlotTransitionGlEffect(
  private val clipDurationUs: Long,
  private val fadeInTransition: TemplateTransitionType,
  private val fadeInDurationUs: Long,
  private val fadeOutTransition: TemplateTransitionType,
  private val fadeOutDurationUs: Long,
) : GlEffect {
  override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
    return object : BaseGlShaderProgram(false, 1) {
      private val glProgram = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER)

      override fun configure(inputWidth: Int, inputHeight: Int): Size = Size(inputWidth, inputHeight)

      override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        var gain = 1f
        var flash = 0f
        var offsetX = 0f
        var zoom = 1f

        val maxHalfUs = (clipDurationUs / 2L).coerceAtLeast(1L)
        if (fadeInTransition != TemplateTransitionType.NONE && fadeInDurationUs > 0L) {
          val dur = fadeInDurationUs.coerceAtMost(maxHalfUs)
          if (presentationTimeUs < dur) {
            val t = (presentationTimeUs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
            when (fadeInTransition) {
              TemplateTransitionType.CROSS_FADE -> gain = minOf(gain, 0.2f + 0.8f * t)
              TemplateTransitionType.DIP_TO_BLACK -> gain = minOf(gain, t)
              TemplateTransitionType.FLASH_WHITE -> flash = maxOf(flash, 1f - t)
              TemplateTransitionType.SLIDE_LEFT -> offsetX += (1f - t) * 0.45f
              TemplateTransitionType.ZOOM_IN -> {
                zoom = maxOf(zoom, 1f + (1f - t) * 0.28f)
                gain = minOf(gain, 0.35f + 0.65f * t)
              }
              TemplateTransitionType.NONE -> Unit
            }
          }
        }

        val remainingUs = (clipDurationUs - presentationTimeUs).coerceAtLeast(0L)
        if (fadeOutTransition != TemplateTransitionType.NONE && fadeOutDurationUs > 0L) {
          val dur = fadeOutDurationUs.coerceAtMost(maxHalfUs)
          if (remainingUs < dur) {
            val t = (remainingUs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
            when (fadeOutTransition) {
              TemplateTransitionType.CROSS_FADE -> gain = minOf(gain, 0.2f + 0.8f * t)
              TemplateTransitionType.DIP_TO_BLACK -> gain = minOf(gain, t)
              TemplateTransitionType.FLASH_WHITE -> flash = maxOf(flash, 1f - t)
              TemplateTransitionType.SLIDE_LEFT -> offsetX -= (1f - t) * 0.45f
              TemplateTransitionType.ZOOM_IN -> {
                zoom = maxOf(zoom, 1f + (1f - t) * 0.28f)
                gain = minOf(gain, 0.35f + 0.65f * t)
              }
              TemplateTransitionType.NONE -> Unit
            }
          }
        }

        glProgram.use()
        glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
        glProgram.setBufferAttribute(
          "aFramePosition",
          GlUtil.getNormalizedCoordinateBounds(),
          GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
        )
        glProgram.setFloatUniform("uGain", gain)
        glProgram.setFloatUniform("uFlash", flash)
        glProgram.setFloatUniform("uOffsetX", offsetX)
        glProgram.setFloatUniform("uZoom", zoom)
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
uniform float uFlash;
uniform float uOffsetX;
uniform float uZoom;
varying vec2 vTexSamplingCoord;

void main() {
  vec2 uv = (vTexSamplingCoord - 0.5) / max(uZoom, 0.5) + 0.5 + vec2(uOffsetX, 0.0);
  if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
    gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
    return;
  }
  vec4 base = texture2D(uTexSampler, uv);
  vec3 c = base.rgb * uGain;
  c = mix(c, vec3(1.0), clamp(uFlash, 0.0, 1.0));
  gl_FragColor = vec4(clamp(c, 0.0, 1.0), base.a);
}
"""
  }
}

/**
 * Renders an individual timed, positioned, styled, and animated recipe text overlay inside Media3 Transformer.
 */
@OptIn(UnstableApi::class)
class RecipeTimedTextBitmapOverlay(
  private val overlay: TemplateRecipeTextOverlay,
  private val clipStartTimeMs: Long,
  private val outputWidth: Int,
  private val outputHeight: Int,
) : BitmapOverlay() {

  private val fullText = overlay.displayText.take(160)
  private val transparentBitmap: Bitmap by lazy {
    Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
  }
  private var cachedTextCount: Int = -1
  private var cachedBitmap: Bitmap? = null

  override fun getBitmap(presentationTimeUs: Long): Bitmap {
    val globalMs = clipStartTimeMs + presentationTimeUs / 1_000L
    if (fullText.isBlank() || globalMs < overlay.startTimeMs || globalMs > overlay.endTimeMs) {
      return transparentBitmap
    }
    val visibleCount =
      if (overlay.animation == TemplateTextAnimation.TYPEWRITER) {
        val elapsed = (globalMs - overlay.startTimeMs).coerceAtLeast(0L).toFloat()
        val revealWindow = (overlay.effectiveDurationMs * 0.65f).coerceAtLeast(300f)
        val frac = (elapsed / revealWindow).coerceIn(0f, 1f)
        (fullText.length * frac).roundToInt().coerceIn(1, fullText.length)
      } else {
        fullText.length
      }

    if (cachedBitmap == null || cachedTextCount != visibleCount) {
      cachedBitmap = renderTextBitmap(fullText.take(visibleCount))
      cachedTextCount = visibleCount
    }
    return cachedBitmap ?: transparentBitmap
  }

  override fun getOverlaySettings(presentationTimeUs: Long): StaticOverlaySettings {
    val globalMs = clipStartTimeMs + presentationTimeUs / 1_000L
    if (fullText.isBlank() || globalMs < overlay.startTimeMs || globalMs > overlay.endTimeMs) {
      return StaticOverlaySettings.Builder()
        .setAlphaScale(0f)
        .build()
    }
    val localMs = (globalMs - overlay.startTimeMs).coerceAtLeast(0L)
    val remainingMs = (overlay.endTimeMs - globalMs).coerceAtLeast(0L)
    val animInMs = 300f
    val animOutMs = 260f

    var alpha = 1f
    var scale = 1f
    var extraYOffset = 0f

    when (overlay.animation) {
      TemplateTextAnimation.NONE -> Unit
      TemplateTextAnimation.FADE_IN_OUT -> {
        if (localMs < animInMs) alpha = (localMs / animInMs).coerceIn(0f, 1f)
        if (remainingMs < animOutMs) alpha = minOf(alpha, (remainingMs / animOutMs).coerceIn(0f, 1f))
      }
      TemplateTextAnimation.SLIDE_UP -> {
        if (localMs < animInMs) {
          val p = (localMs / animInMs).coerceIn(0f, 1f)
          alpha = p
          extraYOffset = -(1f - p) * 0.08f
        }
        if (remainingMs < animOutMs) alpha = minOf(alpha, (remainingMs / animOutMs).coerceIn(0f, 1f))
      }
      TemplateTextAnimation.POP_IN -> {
        if (localMs < animInMs) {
          val p = (localMs / animInMs).coerceIn(0f, 1f)
          alpha = p
          scale = 0.65f + 0.42f * sin(p * Math.PI * 0.7).toFloat()
        }
        if (remainingMs < animOutMs) alpha = minOf(alpha, (remainingMs / animOutMs).coerceIn(0f, 1f))
      }
      TemplateTextAnimation.TYPEWRITER -> {
        if (remainingMs < animOutMs) alpha = (remainingMs / animOutMs).coerceIn(0f, 1f)
      }
    }

    val anchorX = (overlay.positionX.coerceIn(0.05f, 0.95f) * 2f - 1f)
    // Flip Y because recipe stores 0=top..1=bottom while Media3 NDC uses -1=bottom..+1=top
    val anchorY = (1f - overlay.positionY.coerceIn(0.05f, 0.95f) * 2f) + extraYOffset
    return StaticOverlaySettings.Builder()
      .setBackgroundFrameAnchor(anchorX.coerceIn(-0.95f, 0.95f), anchorY.coerceIn(-0.95f, 0.95f))
      .setScale(scale, scale)
      .setAlphaScale(alpha.coerceIn(0f, 1f))
      .build()
  }

  private fun renderTextBitmap(visibleText: String): Bitmap {
    val scaleFactor = (outputWidth.toFloat() / 720f).coerceIn(0.6f, 2.2f)
    val fontSizePx = overlay.fontSizeSp.coerceIn(12f, 56f) * 2.0f * scaleFactor
    val typeface =
      when (overlay.fontFamily) {
        TemplateTextFontFamily.SANS_BOLD -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        TemplateTextFontFamily.SANS_CLEAN -> Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        TemplateTextFontFamily.SERIF_EDITORIAL -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
        TemplateTextFontFamily.MONO_TYPE -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
      }
    val paintAlign =
      when (overlay.alignment) {
        TemplateTextAlign.LEFT -> Paint.Align.LEFT
        TemplateTextAlign.CENTER -> Paint.Align.CENTER
        TemplateTextAlign.RIGHT -> Paint.Align.RIGHT
      }
    val paint =
      Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = overlay.colorArgb.toInt()
        textSize = fontSizePx
        textAlign = paintAlign
        this.typeface = typeface
        setShadowLayer(6f * scaleFactor, 0f, 2f * scaleFactor, Color.argb(180, 0, 0, 0))
      }
    val maxWrapW = (outputWidth * 0.82f).coerceAtLeast(180f)
    val lines = visibleText.split('\n').flatMap { wrapLine(it, paint, maxWrapW) }.take(6)
    val lineHeight = (paint.descent() - paint.ascent()) * 1.24f
    val maxLineWidth = lines.maxOfOrNull { paint.measureText(it) } ?: 80f
    val padX = 24f * scaleFactor
    val padY = 14f * scaleFactor
    val maxBmpH = (outputHeight * 0.65f).toInt().coerceAtLeast(64)
    val bmpW = (maxLineWidth + padX * 2f).toInt().coerceIn(48, outputWidth.coerceAtLeast(64))
    val bmpH = (lines.size * lineHeight + padY * 2f).toInt().coerceIn(40, maxBmpH)

    val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val bgAlpha = Color.alpha(overlay.backgroundColorArgb.toInt())
    if (bgAlpha > 0) {
      val bgPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = overlay.backgroundColorArgb.toInt()
        }
      canvas.drawRoundRect(
        RectF(0f, 0f, bmpW.toFloat(), bmpH.toFloat()),
        18f * scaleFactor,
        18f * scaleFactor,
        bgPaint,
      )
    }
    var y = padY - paint.ascent()
    val xAnchor =
      when (overlay.alignment) {
        TemplateTextAlign.LEFT -> padX
        TemplateTextAlign.CENTER -> bmpW / 2f
        TemplateTextAlign.RIGHT -> bmpW - padX
      }
    for (line in lines) {
      canvas.drawText(line, xAnchor, y, paint)
      y += lineHeight
    }
    return bmp
  }

  private fun wrapLine(text: String, paint: Paint, maxWidth: Float): List<String> {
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

/**
 * Sample-accurate PCM audio processor applying target volume plus optional fade-in and fade-out envelopes.
 */
@OptIn(UnstableApi::class)
class FadeVolumeAudioProcessor(
  private val baseVolume: Float,
  private val totalDurationMs: Long,
  private val fadeInMs: Long,
  private val fadeOutMs: Long,
) : BaseAudioProcessor() {

  private var processedFrames: Long = 0L

  override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
    return when (inputAudioFormat.encoding) {
      C.ENCODING_PCM_16BIT,
      C.ENCODING_PCM_FLOAT -> inputAudioFormat
      else -> throw UnhandledAudioFormatException(inputAudioFormat)
    }
  }

  override fun isActive(): Boolean =
    super.isActive() && (baseVolume < 0.999f || fadeInMs > 0L || fadeOutMs > 0L)

  override fun onFlush() {
    processedFrames = 0L
  }

  override fun onReset() {
    processedFrames = 0L
  }

  override fun queueInput(inputBuffer: ByteBuffer) {
    val remaining = inputBuffer.remaining()
    if (remaining == 0) return
    val output = replaceOutputBuffer(remaining)
    val bytesPerFrame = inputAudioFormat.bytesPerFrame.coerceAtLeast(1)
    val sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(1)
    val frameCount = remaining / bytesPerFrame
    val channels = inputAudioFormat.channelCount.coerceAtLeast(1)

    when (inputAudioFormat.encoding) {
      C.ENCODING_PCM_16BIT -> {
        var pos = inputBuffer.position()
        for (f in 0 until frameCount) {
          val gain = computeGainAtFrame(processedFrames + f, sampleRate)
          for (ch in 0 until channels) {
            val sample = inputBuffer.getShort(pos)
            val scaled =
              (sample * gain).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            output.putShort(scaled.toShort())
            pos += 2
          }
        }
        inputBuffer.position(inputBuffer.limit())
      }

      C.ENCODING_PCM_FLOAT -> {
        var pos = inputBuffer.position()
        for (f in 0 until frameCount) {
          val gain = computeGainAtFrame(processedFrames + f, sampleRate)
          for (ch in 0 until channels) {
            val sample = inputBuffer.getFloat(pos)
            output.putFloat((sample * gain).coerceIn(-1f, 1f))
            pos += 4
          }
        }
        inputBuffer.position(inputBuffer.limit())
      }
    }
    processedFrames += frameCount
    output.flip()
  }

  private fun computeGainAtFrame(frameIndex: Long, sampleRate: Int): Float {
    val elapsedMs = (frameIndex * 1_000.0 / sampleRate.toDouble()).toFloat()
    var envelope = 1f
    if (fadeInMs > 0L && elapsedMs < fadeInMs) {
      envelope = minOf(envelope, (elapsedMs / fadeInMs.toFloat()).coerceIn(0f, 1f))
    }
    if (fadeOutMs > 0L && totalDurationMs > 0L) {
      val remainingMs = totalDurationMs.toFloat() - elapsedMs
      if (remainingMs < fadeOutMs) {
        envelope = minOf(envelope, (remainingMs / fadeOutMs.toFloat()).coerceIn(0f, 1f))
      }
    }
    return (baseVolume * envelope).coerceIn(0f, 1f)
  }
}

/**
 * Dual-sequence [VideoCompositorSettings] enabling genuine overlapping two-stream transitions
 * (`CROSS_FADE`, `SLIDE_LEFT`, `ZOOM_IN`) inside Media3 Transformer via [DefaultVideoCompositor].
 */
@OptIn(UnstableApi::class)
class RecipeOverlapVideoCompositorSettings(
  private val overlapPlan: OverlapTimelinePlan,
  private val outputWidth: Int,
  private val outputHeight: Int,
) : VideoCompositorSettings {

  override fun getOutputSize(inputSizes: List<Size>): Size =
    Size(outputWidth.coerceAtLeast(2), outputHeight.coerceAtLeast(2))

  override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings {
    val timeMs = (presentationTimeUs / 1_000L).coerceAtLeast(0L)
    val layer = TemplateRecipeEngine.evaluateCompositorLayerState(overlapPlan, inputId, timeMs)
    return StaticOverlaySettings.Builder()
      .setAlphaScale(layer.alpha.coerceIn(0f, 1f))
      .setBackgroundFrameAnchor(layer.anchorXNorm, layer.anchorYNorm)
      .setScale(layer.scale.coerceIn(0.2f, 3f), layer.scale.coerceIn(0.2f, 3f))
      .build()
  }
}

