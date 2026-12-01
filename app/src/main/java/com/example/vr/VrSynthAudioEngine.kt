package com.example.vr

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Lightweight zero-asset polyphonic real-time PCM Synthesizer for **Synthé & Beats VR**.
 * Synthesizes warm lo-fi Rhodes chords, punchy 808 kicks, crisp snares, closed hats,
 * synth bass, and bright arpeggio plucks directly on a background audio thread!
 */
class VrSynthAudioEngine {

    private class SynthVoice(
        val type: Int, // 0 = synth tone, 1 = chord, 2 = kick, 3 = snare, 4 = hihat
        val freqHz: Float,
        val freq2Hz: Float = 0f,
        val freq3Hz: Float = 0f,
        val decayRate: Float = 6.5f,
        val gain: Float = 0.42f
    ) {
        var ageSec: Float = 0f
        var phase1: Double = 0.0
        var phase2: Double = 0.0
        var phase3: Double = 0.0
        var noiseState: Int = 133791 + (freqHz * 17).toInt()
    }

    private val voices = CopyOnWriteArrayList<SynthVoice>()
    private val running = AtomicBoolean(false)
    private var audioThread: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        audioThread = Thread(::audioLoop, "PrismSynthAudio").apply {
            priority = Thread.MAX_PRIORITY - 1
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        voices.clear()
        audioThread?.interrupt()
        audioThread = null
    }

    /**
     * Triggers one of the 16 interactive VR Synth & Beat pads (0..15).
     * Row 0 (0..3): Drums (Kick 808, Snare Crisp, Hi-Hat, Clap/Rim)
     * Row 1 (4..7): Warm Bass (C2, Eb2, F2, G2)
     * Row 2 (8..11): Lush Lo-Fi Chords (Cm7, AbMaj7, Fm7, G7)
     * Row 3 (12..15): Bright Aurora Plucks (C4, Eb4, G4, Bb4)
     */
    fun triggerPad(padIndex: Int) {
        if (!running.get()) start()
        if (voices.size > 14) {
            voices.removeAt(0)
        }
        val v = when (padIndex) {
            0 -> SynthVoice(type = 2, freqHz = 135f, decayRate = 11f, gain = 0.65f) // Kick 808
            1 -> SynthVoice(type = 3, freqHz = 210f, decayRate = 16f, gain = 0.50f) // Snare
            2 -> SynthVoice(type = 4, freqHz = 7200f, decayRate = 34f, gain = 0.34f) // Hi-Hat
            3 -> SynthVoice(type = 3, freqHz = 640f, decayRate = 22f, gain = 0.44f) // Clap

            4 -> SynthVoice(type = 0, freqHz = 65.41f, decayRate = 4.2f, gain = 0.52f) // Bass C2
            5 -> SynthVoice(type = 0, freqHz = 77.78f, decayRate = 4.2f, gain = 0.52f) // Bass Eb2
            6 -> SynthVoice(type = 0, freqHz = 87.31f, decayRate = 4.2f, gain = 0.52f) // Bass F2
            7 -> SynthVoice(type = 0, freqHz = 98.00f, decayRate = 4.2f, gain = 0.52f) // Bass G2

            8 -> SynthVoice(type = 1, freqHz = 261.63f, freq2Hz = 311.13f, freq3Hz = 392.00f, decayRate = 2.6f, gain = 0.36f) // Cm
            9 -> SynthVoice(type = 1, freqHz = 207.65f, freq2Hz = 261.63f, freq3Hz = 311.13f, decayRate = 2.6f, gain = 0.36f) // Ab
            10 -> SynthVoice(type = 1, freqHz = 174.61f, freq2Hz = 207.65f, freq3Hz = 261.63f, decayRate = 2.6f, gain = 0.36f) // Fm
            11 -> SynthVoice(type = 1, freqHz = 196.00f, freq2Hz = 246.94f, freq3Hz = 293.66f, decayRate = 2.6f, gain = 0.36f) // G

            12 -> SynthVoice(type = 0, freqHz = 523.25f, decayRate = 6.2f, gain = 0.34f) // Pluck C5
            13 -> SynthVoice(type = 0, freqHz = 622.25f, decayRate = 6.2f, gain = 0.34f) // Pluck Eb5
            14 -> SynthVoice(type = 0, freqHz = 783.99f, decayRate = 6.2f, gain = 0.34f) // Pluck G5
            else -> SynthVoice(type = 0, freqHz = 932.33f, decayRate = 6.2f, gain = 0.34f) // Pluck Bb5
        }
        voices.add(v)
    }

    private fun audioLoop() {
        val sampleRate = 24000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(1024)

        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: run {
            running.set(false)
            return
        }

        val buffer = ShortArray(256)
        val dt = 1f / sampleRate
        val twoPi = 2.0 * PI

        try {
            track.play()
            while (running.get()) {
                if (voices.isEmpty()) {
                    buffer.fill(0)
                    track.write(buffer, 0, buffer.size)
                    continue
                }

                for (i in buffer.indices) {
                    var mix = 0f
                    val iter = voices.iterator()
                    while (iter.hasNext()) {
                        val v = iter.next()
                        val env = exp((-v.ageSec * v.decayRate).toDouble()).toFloat()
                        if (env < 0.003f || v.ageSec > 1.8f) {
                            voices.remove(v)
                            continue
                        }
                        val sample = when (v.type) {
                            0 -> { // Warm synth / bass (fundamental + soft 2nd harmonic)
                                v.phase1 += twoPi * v.freqHz * dt
                                (sin(v.phase1) * 0.78 + sin(v.phase1 * 2.0) * 0.22).toFloat() * env
                            }
                            1 -> { // 3-note lush lo-fi chord
                                v.phase1 += twoPi * v.freqHz * dt
                                v.phase2 += twoPi * v.freq2Hz * dt
                                v.phase3 += twoPi * v.freq3Hz * dt
                                ((sin(v.phase1) + sin(v.phase2) + sin(v.phase3)) * 0.36).toFloat() * env
                            }
                            2 -> { // Pitch-drop 808 Kick
                                val pitch = 44f + (v.freqHz - 44f) * exp((-v.ageSec * 28.0)).toFloat()
                                v.phase1 += twoPi * pitch * dt
                                sin(v.phase1).toFloat() * env * 1.3f
                            }
                            3 -> { // Punchy Snare / Clap (body + filtered white noise)
                                v.phase1 += twoPi * v.freqHz * dt
                                v.noiseState = v.noiseState * 1664525 + 1013904223
                                val n = ((v.noiseState ushr 16) and 0x7FFF) / 16384f - 1f
                                (sin(v.phase1).toFloat() * 0.38f + n * 0.62f) * env
                            }
                            else -> { // Crisp Hi-Hat
                                v.noiseState = v.noiseState * 1664525 + 1013904223
                                val n = ((v.noiseState ushr 16) and 0x7FFF) / 16384f - 1f
                                n * env
                            }
                        }
                        mix += sample * v.gain
                        v.ageSec += dt
                    }
                    val softClip = tanh(mix.toDouble()).toFloat()
                    buffer[i] = (softClip * 28000f).toInt().coerceIn(-32767, 32767).toShort()
                }
                track.write(buffer, 0, buffer.size)
            }
        } catch (_: InterruptedException) {
            // Normal exit
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }
}
