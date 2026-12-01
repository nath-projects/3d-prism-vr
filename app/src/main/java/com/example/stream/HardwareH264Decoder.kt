package com.example.stream

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hardware-accelerated ultra-low-latency H.264 decoder outputting directly to an OpenGL SurfaceTexture.
 * Includes automatic safe fallback if a device rejects high KEY_OPERATING_RATE / KEY_LOW_LATENCY hints
 * and proper INFO_OUTPUT_FORMAT_CHANGED draining so the first frame NEVER gets stuck!
 */
class HardwareH264Decoder {

    private var codec: MediaCodec? = null
    private val isConfigured = AtomicBoolean(false)
    private val bufferInfo = MediaCodec.BufferInfo()

    fun configure(surface: Surface, width: Int = 1920, height: Int = 1080, targetFps: Int = 120): Boolean {
        release()
        // Attempt 1: Low-latency realtime profile (Snapdragon 8 Gen 2 / flagship decoders)
        if (tryConfigure(surface, width, height, targetFps.coerceIn(60, 120), useLowLatencyHints = true)) {
            return true
        }
        // Attempt 2: Universal baseline MediaFormat (guaranteed compatibility across all Android SoCs)
        return tryConfigure(surface, width, height, 60, useLowLatencyHints = false)
    }

    private fun tryConfigure(
        surface: Surface,
        width: Int,
        height: Int,
        safeFps: Int,
        useLowLatencyHints: Boolean
    ): Boolean {
        var decoder: MediaCodec? = null
        return try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
                if (useLowLatencyHints) {
                    setInteger(MediaFormat.KEY_OPERATING_RATE, safeFps)
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    }
                }
            }
            decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            decoder.configure(format, surface, null, 0)
            decoder.start()
            codec = decoder
            isConfigured.set(true)
            true
        } catch (_: Exception) {
            runCatching { decoder?.release() }
            release()
            false
        }
    }

    fun isReady(): Boolean = isConfigured.get() && codec != null

    fun decodeAccessUnit(nalData: ByteArray, presentationTimeUs: Long): Boolean {
        val decoder = codec ?: return false
        if (!isConfigured.get() || nalData.isEmpty()) return false

        return try {
            val inputIndex = decoder.dequeueInputBuffer(4_000L)
            if (inputIndex >= 0) {
                val inputBuffer = decoder.getInputBuffer(inputIndex)
                if (inputBuffer != null && inputBuffer.capacity() >= nalData.size) {
                    inputBuffer.clear()
                    inputBuffer.put(nalData)
                    decoder.queueInputBuffer(inputIndex, 0, nalData.size, presentationTimeUs, 0)
                } else {
                    decoder.queueInputBuffer(inputIndex, 0, 0, presentationTimeUs, 0)
                }
            }

            // Drain format-change notices AND output frames, rendering ONLY the freshest frame (zero backlog!)
            var rendered = false
            var lastValidOutIdx = -1
            var spins = 0
            while (spins < 16) {
                spins++
                val outIdx = decoder.dequeueOutputBuffer(bufferInfo, if (spins == 1) 1_000L else 0L)
                when {
                    outIdx >= 0 -> {
                        if (lastValidOutIdx >= 0) {
                            decoder.releaseOutputBuffer(lastValidOutIdx, false)
                        }
                        lastValidOutIdx = outIdx
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        // Continue draining immediately — the first decoded frame is often right behind this!
                        continue
                    }
                    else -> break
                }
            }
            if (lastValidOutIdx >= 0) {
                decoder.releaseOutputBuffer(lastValidOutIdx, true)
                rendered = true
            }
            rendered
        } catch (_: Exception) {
            false
        }
    }

    fun release() {
        isConfigured.set(false)
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
    }
}
