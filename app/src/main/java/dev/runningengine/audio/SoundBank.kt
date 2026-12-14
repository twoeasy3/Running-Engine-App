package dev.runningengine.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Mono PCM at the output sample rate. */
class Clip(val samples: FloatArray) {
    val size: Int get() = samples.size
}

class EngineLayer(val rpm: Double, val clip: Clip)

/** Everything the mixer needs for one engine. Missing one-shots are simply not played. */
class SoundBank(
    val name: String,
    val idleRpm: Double,
    val redlineRpm: Double,
    layers: List<EngineLayer>,
    val shiftUp: Clip? = null,
    val shiftDown: Clip? = null,
    val backfire: Clip? = null,
    val nitroStart: Clip? = null,
    val nitroLoop: Clip? = null,
    val nitroEnd: Clip? = null,
    val shockwave: Clip? = null,
    val gain: Float = 1f,
) {
    val layers: List<EngineLayer> = layers.sortedBy { it.rpm }

    init {
        require(this.layers.isNotEmpty()) { "An engine needs at least one loop" }
    }

    /** Returns a copy with any missing nitro sounds taken from [other]. */
    fun withNitroFallback(other: SoundBank?): SoundBank {
        if (other == null) return this
        return SoundBank(
            name, idleRpm, redlineRpm, layers,
            shiftUp, shiftDown, backfire,
            nitroStart ?: other.nitroStart,
            nitroLoop ?: other.nitroLoop,
            nitroEnd ?: other.nitroEnd,
            shockwave ?: other.shockwave,
            gain,
        )
    }
}

object ClipTools {
    /**
     * Makes a clip loop seamlessly by cross-fading its tail into its head (equal power).
     * The result is shorter by the fade length.
     */
    fun makeLoopable(src: FloatArray, sampleRate: Int, fadeSeconds: Double = 0.03): FloatArray {
        val fade = (fadeSeconds * sampleRate).toInt().coerceAtMost(src.size / 4)
        if (fade < 8) return src
        val n = src.size - fade
        val out = src.copyOf(n)
        for (i in 0 until fade) {
            val x = i.toDouble() / fade
            val wIn = sin(x * PI / 2).toFloat()
            val wOut = cos(x * PI / 2).toFloat()
            out[i] = src[i] * wIn + src[n + i] * wOut
        }
        return out
    }

    fun normalize(src: FloatArray, peak: Float = 0.8f): FloatArray {
        var max = 0f
        for (s in src) if (kotlin.math.abs(s) > max) max = kotlin.math.abs(s)
        if (max < 1e-6f) return src
        val g = peak / max
        for (i in src.indices) src[i] *= g
        return src
    }

    fun removeDc(src: FloatArray): FloatArray {
        if (src.isEmpty()) return src
        val mean = src.sum() / src.size
        for (i in src.indices) src[i] -= mean
        return src
    }

    /** Linear-interpolation resampler. */
    fun resample(src: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (fromRate == toRate || src.isEmpty()) return src
        val ratio = fromRate.toDouble() / toRate
        val n = ((src.size - 1) / ratio).toInt() + 1
        val out = FloatArray(n)
        for (i in 0 until n) {
            val p = i * ratio
            val j = p.toInt()
            val f = (p - j).toFloat()
            val a = src[j]
            val b = if (j + 1 < src.size) src[j + 1] else a
            out[i] = a + (b - a) * f
        }
        return out
    }
}
