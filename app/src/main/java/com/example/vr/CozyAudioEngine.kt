package com.example.vr

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.example.data.CozySoundMode
import kotlin.concurrent.thread
import kotlin.math.sin
import kotlin.random.Random

/**
 * Zero-dependency, zero-permission procedural Cozy Ambience Audio Engine.
 * Synthesizes ultra-warm silky rain on glass and gentle crackling fireplace audio in real-time.
 */
class CozyAudioEngine {

    @Volatile
    private var running = false
    @Volatile
    private var currentMode: CozySoundMode = CozySoundMode.OFF
    @Volatile
    private var currentVolume: Float = 0.45f

    private var audioThread: Thread? = null

    fun update(mode: CozySoundMode, volume: Float, active: Boolean) {
        currentMode = mode
        currentVolume = volume.coerceIn(0f, 1f)

        val shouldRun = active && mode != CozySoundMode.OFF && currentVolume > 0.01f
        if (shouldRun && !running) {
            startSynthThread()
        } else if (!shouldRun && running) {
            stop()
        }
    }

    fun stop() {
        running = false
        runCatching { audioThread?.interrupt() }
        audioThread = null
    }

    private fun startSynthThread() {
        running = true
        audioThread = thread(start = true, isDaemon = true, name = "PrismCozyAudio") {
            val sampleRate = 22050
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val track = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }.getOrNull()

            if (track == null) {
                running = false
                return@thread
            }

            try {
                track.play()
                val samplesPerChunk = 1024
                val pcm = ShortArray(samplesPerChunk * 2) // Stereo L/R
                val rng = Random(42)

                // Pink / Brown filter states for lush organic rain & fire rumble
                var lpRainL = 0f; var lpRainR = 0f
                var lpFire = 0f; var lpFire2 = 0f
                var crackleEnv = 0f
                var dropletEnvL = 0f; var dropletEnvR = 0f
                var fadeGain = 0f
                var phase = 0.0

                while (running) {
                    val mode = currentMode
                    val targetGain = if (mode == CozySoundMode.OFF) 0f else currentVolume
                    val wantRain = mode == CozySoundMode.RAIN_GLASS || mode == CozySoundMode.RAIN_AND_FIRE
                    val wantFire = mode == CozySoundMode.FIREPLACE || mode == CozySoundMode.RAIN_AND_FIRE

                    for (i in 0 until samplesPerChunk) {
                        // Smooth anti-click gain ramping
                        fadeGain += (targetGain - fadeGain) * 0.002f
                        phase += 1.0 / sampleRate

                        var outL = 0f
                        var outR = 0f

                        if (wantRain) {
                            val wL = rng.nextFloat() * 2f - 1f
                            val wR = rng.nextFloat() * 2f - 1f
                            // Soft low-passed rain sheet on panoramic window
                            lpRainL = lpRainL * 0.86f + wL * 0.14f
                            lpRainR = lpRainR * 0.86f + wR * 0.14f

                            // Delicate occasional glass raindrop patters
                            if (rng.nextFloat() < 0.00055f) dropletEnvL = 0.28f + rng.nextFloat() * 0.25f
                            if (rng.nextFloat() < 0.00055f) dropletEnvR = 0.28f + rng.nextFloat() * 0.25f
                            dropletEnvL *= 0.992f
                            dropletEnvR *= 0.992f

                            val rainSwirl = 0.85f + 0.15f * sin(phase * 0.45).toFloat()
                            outL += (lpRainL * 0.48f + wL * dropletEnvL * 0.18f) * rainSwirl
                            outR += (lpRainR * 0.48f + wR * dropletEnvR * 0.18f) * rainSwirl
                        }

                        if (wantFire) {
                            val w = rng.nextFloat() * 2f - 1f
                            // Deep warm fireplace hearth rumble (double low-pass)
                            lpFire = lpFire * 0.965f + w * 0.035f
                            lpFire2 = lpFire2 * 0.94f + lpFire * 0.06f

                            // Organic cozy wood pops & gentle crackles
                            if (rng.nextFloat() < 0.00032f) {
                                crackleEnv = 0.35f + rng.nextFloat() * 0.55f
                            }
                            crackleEnv *= 0.978f
                            val crackle = (rng.nextFloat() * 2f - 1f) * crackleEnv * crackleEnv * 0.32f
                            val fireBreath = 0.82f + 0.18f * sin(phase * 1.15).toFloat()

                            val fireSample = (lpFire2 * 2.4f * fireBreath) + crackle
                            outL += fireSample * 0.92f
                            outR += fireSample * 1.05f
                        }

                        val finalL = (outL * fadeGain * 0.55f).coerceIn(-0.95f, 0.95f)
                        val finalR = (outR * fadeGain * 0.55f).coerceIn(-0.95f, 0.95f)
                        pcm[i * 2] = (finalL * 32767f).toInt().toShort()
                        pcm[i * 2 + 1] = (finalR * 32767f).toInt().toShort()
                    }

                    track.write(pcm, 0, pcm.size)
                }
            } catch (_: Exception) {
                // Clean exit on stop/interrupt
            } finally {
                runCatching { track.stop() }
                runCatching { track.release() }
                running = false
            }
        }
    }
}
