package com.maya.optical

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.telephony.TelephonyManager

/**
 * Automatically pauses Maya the millisecond:
 * - An incoming or outgoing carrier call starts (RINGING / OFFHOOK)
 * - A WhatsApp / Instagram / Telegram call or video recording grabs Android AudioFocus
 * - The phone screen turns OFF (Pocket Guard)
 * When the call ends (IDLE / AUDIOFOCUS_GAIN), keeps Maya quiet and re-arms "Hey Maya" wake word if enabled.
 */
class MayaCallAudioGuard(
    private val ctx: Context,
    private val onPauseNow: (reason: String) -> Unit,
    private val onCallEndedRearm: () -> Unit
) {
    private val audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var registered = false
    private var wasInCall = false

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                val mode = audioManager.mode
                val isCall = mode == AudioManager.MODE_RINGTONE ||
                    mode == AudioManager.MODE_IN_CALL ||
                    mode == AudioManager.MODE_IN_COMMUNICATION
                if (isCall) wasInCall = true
                onPauseNow(if (isCall) "call" else "audio_focus")
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (wasInCall) {
                    wasInCall = false
                    onCallEndedRearm()
                }
            }
        }
    }

    private val sysReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                TelephonyManager.ACTION_PHONE_STATE_CHANGED -> {
                    val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
                    if (state == TelephonyManager.EXTRA_STATE_RINGING || state == TelephonyManager.EXTRA_STATE_OFFHOOK) {
                        wasInCall = true
                        onPauseNow("phone_call")
                    } else if (state == TelephonyManager.EXTRA_STATE_IDLE && wasInCall) {
                        wasInCall = false
                        onCallEndedRearm()
                    }
                }
                Intent.ACTION_SCREEN_OFF -> {
                    // Pocket Guard: stop mic when screen locks so Maya never listens in pocket
                    onPauseNow("screen_off")
                }
            }
        }
    }

    fun start() {
        if (registered) return
        registered = true
        val filter = IntentFilter().apply {
            addAction(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ctx.registerReceiver(sysReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                ctx.registerReceiver(sysReceiver, filter)
            }
        } catch (_: Throwable) {}

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(focusListener)
                    .build()
                focusRequest = req
                audioManager.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            }
        } catch (_: Throwable) {}
    }

    fun stop() {
        if (!registered) return
        registered = false
        try { ctx.unregisterReceiver(sysReceiver) } catch (_: Throwable) {}
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(focusListener)
            }
        } catch (_: Throwable) {}
    }
}
