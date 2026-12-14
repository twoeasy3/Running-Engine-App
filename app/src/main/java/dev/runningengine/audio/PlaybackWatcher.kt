package dev.runningengine.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper

/** What other apps are currently playing. */
data class OtherAudio(
    /** A voice prompt / notification (e.g. Garmin Connect or a running app's lap or HR alert). */
    val voicePrompt: Boolean = false,
    /** A phone call or ringtone. */
    val call: Boolean = false,
    /** Music or podcasts. */
    val music: Boolean = false,
)

/**
 * Watches the system's active players so the engine can get out of the way:
 * we never take audio focus, so instead we duck ourselves when others speak.
 */
class PlaybackWatcher(context: Context, private val onChange: (OtherAudio) -> Unit) {
    private val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private var registered = false

    private val callback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            onChange(evaluate(configs))
        }
    }

    fun start() {
        if (registered) return
        registered = true
        am.registerAudioPlaybackCallback(callback, handler)
        onChange(evaluate(am.activePlaybackConfigurations))
    }

    fun stop() {
        if (!registered) return
        registered = false
        am.unregisterAudioPlaybackCallback(callback)
        onChange(OtherAudio())
    }

    /** Re-check call state; cheap enough to poll from the run loop. */
    fun inCall(): Boolean = am.mode == AudioManager.MODE_IN_CALL ||
        am.mode == AudioManager.MODE_IN_COMMUNICATION ||
        am.mode == AudioManager.MODE_RINGTONE

    private fun evaluate(configs: List<AudioPlaybackConfiguration>): OtherAudio {
        var voice = false
        var call = inCall()
        var music = false
        for (c in configs) {
            val a = c.audioAttributes
            when (a.usage) {
                AudioAttributes.USAGE_GAME -> Unit // ourselves (or a game): ignore
                AudioAttributes.USAGE_VOICE_COMMUNICATION,
                AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING,
                AudioAttributes.USAGE_NOTIFICATION_RINGTONE -> call = true
                AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
                AudioAttributes.USAGE_ASSISTANT,
                AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY,
                AudioAttributes.USAGE_ASSISTANCE_SONIFICATION,
                AudioAttributes.USAGE_NOTIFICATION,
                AudioAttributes.USAGE_NOTIFICATION_EVENT,
                AudioAttributes.USAGE_ALARM -> voice = true
                // Music and podcasts (podcasts are "speech" too, so don't treat them as prompts).
                AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_UNKNOWN -> music = true
                else -> Unit
            }
        }
        return OtherAudio(voicePrompt = voice, call = call, music = music)
    }
}
