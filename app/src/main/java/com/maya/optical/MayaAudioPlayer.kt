package com.maya.optical

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import java.util.concurrent.Executors

/**
 * Pure native Android AudioTrack 24kHz MONO PCM_16BIT MODE_STREAM player.
 * Zero Web Audio, zero DSP filters, zero resampling — eliminates electric/radio WebView artifacts completely.
 */
class MayaAudioPlayer {
    private val sampleRate = 24000
    private val executor = Executors.newSingleThreadExecutor()
    private var track: AudioTrack? = null

    private fun ensureTrack(): AudioTrack {
        track?.let {
            if (it.state == AudioTrack.STATE_INITIALIZED) {
                if (it.playState != AudioTrack.PLAYSTATE_PLAYING) it.play()
                return it
            }
        }
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(2048)
        val bufSize = minBuf * 3
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        t.play()
        track = t
        return t
    }

    fun enqueueBase64Pcm(b64: String) {
        executor.execute {
            try {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                if (bytes.isEmpty()) return@execute
                val t = ensureTrack()
                var offset = 0
                while (offset < bytes.size) {
                    val chunk = minOf(2048, bytes.size - offset)
                    t.write(bytes, offset, chunk)
                    offset += chunk
                }
            } catch (_: Throwable) {}
        }
    }

    fun stopAndFlush() {
        executor.execute {
            try {
                track?.pause()
                track?.flush()
            } catch (_: Throwable) {}
        }
    }

    fun release() {
        executor.execute {
            try {
                track?.stop()
                track?.release()
            } catch (_: Throwable) {}
            track = null
        }
        executor.shutdown()
    }
}
