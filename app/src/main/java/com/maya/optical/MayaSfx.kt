package com.maya.optical

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

object MayaSfx {
    private const val RATE = 24000

    fun playChime() = playToneSequence(listOf(523.25 to 0.08, 783.99 to 0.14), 0.16)
    fun playLock() = playToneSequence(listOf(220.0 to 0.06, 440.0 to 0.09), 0.14)
    fun playShieldAlert() = playToneSequence(listOf(330.0 to 0.08, 220.0 to 0.12), 0.18)

    private fun playToneSequence(notes: List<Pair<Double, Double>>, gain: Double) {
        thread(isDaemon = true) {
            try {
                val totalSamples = notes.sumOf { (it.second * RATE).toInt() }
                val pcm = ShortArray(totalSamples)
                var cursor = 0
                for ((freq, dur) in notes) {
                    val count = (dur * RATE).toInt()
                    for (i in 0 until count) {
                        val t = i.toDouble() / RATE
                        val env = exp(-t * 14.0)
                        val v = sin(2.0 * PI * freq * t) * env * gain
                        pcm[cursor++] = (v * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
                    }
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
                            .setSampleRate(RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(pcm.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep((totalSamples * 1000L / RATE) + 80L)
                track.release()
            } catch (_: Throwable) {
            }
        }
    }
}
