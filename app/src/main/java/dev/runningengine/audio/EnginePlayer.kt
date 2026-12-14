package dev.runningengine.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import dev.runningengine.core.EngineConfig

/**
 * Streams [EngineMixer] output to an [AudioTrack].
 *
 * Deliberately does NOT request audio focus and does NOT create a MediaSession, so:
 *  - music apps keep playing (we mix on top of them instead of pausing them),
 *  - media buttons / watch music controls keep controlling your music app,
 *  - other apps' voice prompts are never blocked; we lower ourselves instead (see PlaybackWatcher).
 */
class EnginePlayer(context: Context) {
    val sampleRate: Int = (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
        .getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()?.takeIf { it in 8000..192000 }
        ?: 48000

    @Volatile var mixer: EngineMixer? = null
        private set
    private var thread: Thread? = null
    @Volatile private var running = false

    val isRunning: Boolean get() = running

    @Synchronized
    fun start(bank: SoundBank, config: EngineConfig) {
        if (running) {
            mixer?.setBank(bank)
            mixer?.setEngineConfig(config)
            return
        }
        val m = EngineMixer(sampleRate, bank, config)
        mixer = m
        running = true
        thread = Thread({ loop(m) }, "engine-audio").apply { start() }
    }

    @Synchronized
    fun stop() {
        running = false
        thread?.join(1000)
        thread = null
        mixer = null
    }

    private fun loop(m: EngineMixer) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val minBytes = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val bufferBytes = maxOf(minBytes, sampleRate / 12 * 4)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            Log.e(TAG, "AudioTrack init failed", e)
            running = false
            return
        }
        val frames = 256
        val buf = FloatArray(frames)
        try {
            track.play()
            while (running) {
                m.render(buf, frames)
                var off = 0
                while (off < frames && running) {
                    val n = track.write(buf, off, frames - off, AudioTrack.WRITE_BLOCKING)
                    if (n < 0) {
                        Log.w(TAG, "AudioTrack write error $n")
                        running = false
                        break
                    }
                    off += n
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Audio loop failed", e)
        } finally {
            runCatching { track.pause(); track.flush() }
            track.release()
        }
    }

    companion object {
        private const val TAG = "EnginePlayer"
    }
}
