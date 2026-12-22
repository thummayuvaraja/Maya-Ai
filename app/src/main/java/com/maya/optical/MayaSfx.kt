package com.maya.optical

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Native procedural cinematic SFX synthesizer:
 * sub-bass drop + metallic filtered whoosh + harmonic iris-lock shimmer.
 */
object MayaSfx {

    fun play(mangekyo: Boolean) {
        thread(name = "maya-sfx") {
            try {
                val sampleRate = 24000
                val durationSec = if (mangekyo) 0.72 else 0.56
                val samples = (sampleRate * durationSec).toInt()
                val pcm = ShortArray(samples)

                var freq = if (mangekyo) 92.0 else 68.0
                var phase = 0.0
                var shimmerPhase = 0.0
                var lpNoise = 0.0

                for (i in 0 until samples) {
                    val t = i.toDouble() / sampleRate
                    val targetFreq = if (mangekyo) 34.0 else 44.0
                    freq += (targetFreq - freq) * 0.00045
                    phase += 2.0 * PI * freq / sampleRate

                    val envSub = (t / 0.04).coerceAtMost(1.0) * exp(-t * 4.2)
                    val sub = sin(phase) * envSub * 0.55

                    val rawNoise = (Random.nextDouble() * 2.0 - 1.0)
                    lpNoise += (rawNoise - lpNoise) * (if (mangekyo) 0.16 else 0.09)
                    val envNoise = (t / 0.06).coerceAtMost(1.0) * exp(-t * 5.8)
                    val whoosh = lpNoise * envNoise * (if (mangekyo) 0.35 else 0.18)

                    shimmerPhase += 2.0 * PI * (if (mangekyo) 784.0 else 523.25) / sampleRate
                    val envShim = (t / 0.10).coerceAtMost(1.0) * exp(-t * 5.2)
                    val shimmer = sin(shimmerPhase) * envShim * 0.14

                    val mixed = (sub + whoosh + shimmer).coerceIn(-0.98, 0.98)
                    pcm[i] = (mixed * Short.MAX_VALUE).toInt().toShort()
                }

                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(pcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()

                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep((durationSec * 1000).toLong() + 120)
                track.release()
            } catch (_: Exception) {
            }
        }
    }
}
