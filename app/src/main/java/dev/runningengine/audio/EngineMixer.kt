package dev.runningengine.audio

import dev.runningengine.core.EngineConfig
import dev.runningengine.core.EngineSim
import dev.runningengine.core.ShiftEvent
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

/**
 * Renders the engine sound. Pure Kotlin (no Android), driven by whoever owns the audio output.
 *
 * Inputs are written from other threads through the volatile fields; [render] is called from
 * the audio thread only.
 */
class EngineMixer(val sampleRate: Int, bank: SoundBank, engineConfig: EngineConfig) {

    /** Effort, ~0..1.4. */
    @Volatile var throttle: Double = 0.0
    /** Speed vs. recent baseline (0.1 = 10% faster); speeds up shifting. */
    @Volatile var surge: Double = 0.0
    /** 0 = off, 1 = nitro, 2 = shockwave. */
    @Volatile var nitroLevel: Int = 0
    /** Final output gain (user volume x ducking). Smoothed internally. */
    @Volatile var volume: Float = 1f
    @Volatile var backfireChance: Double = 0.35

    @Volatile var rpm: Double = 0.0
        private set
    @Volatile var gear: Int = 1
        private set
    @Volatile var upshifts: Int = 0
        private set

    @Volatile private var pendingBank: SoundBank? = null
    @Volatile private var pendingConfig: EngineConfig? = null
    @Volatile private var resetRequested = false

    private var bank: SoundBank = bank
    private val sim = EngineSim(engineConfig.withBank(bank))
    private var baseConfig = engineConfig
    private var layerPos = DoubleArray(bank.layers.size)
    private val voices = ArrayList<Voice>()
    private var nitroLoopPos = 0
    private var nitroLoopGain = 0f
    private var prevNitro = 0
    private var prevRpm = sim.rpm
    private var prevGain = 0f
    private var curVolume = 0f
    private var w0 = DoubleArray(bank.layers.size)
    private var w1 = DoubleArray(bank.layers.size)
    private val rnd = Random(System.nanoTime())
    private val shifts = ArrayList<ShiftEvent>(4)

    private class Voice(val clip: Clip, val gain: Float, var pos: Int = 0, var delay: Int = 0)

    fun setBank(newBank: SoundBank) {
        pendingBank = newBank
    }

    fun setEngineConfig(config: EngineConfig) {
        pendingConfig = config
    }

    /** Return to idle in first gear. */
    fun resetEngine() {
        resetRequested = true
    }

    private fun EngineConfig.withBank(b: SoundBank) =
        copy(idleRpm = b.idleRpm, redlineRpm = b.redlineRpm)

    private fun applyPending() {
        pendingConfig?.let {
            pendingConfig = null
            baseConfig = it
            sim.config = it.withBank(bank)
        }
        pendingBank?.let {
            pendingBank = null
            bank = it
            layerPos = DoubleArray(it.layers.size)
            w0 = DoubleArray(it.layers.size)
            w1 = DoubleArray(it.layers.size)
            sim.config = baseConfig.withBank(it)
            voices.clear()
        }
        if (resetRequested) {
            resetRequested = false
            sim.reset()
            prevRpm = sim.rpm
            voices.clear()
        }
    }

    private fun play(clip: Clip?, gain: Float, delaySeconds: Double = 0.0) {
        if (clip == null || clip.size == 0) return
        if (voices.size > 12) voices.removeAt(0)
        voices.add(Voice(clip, gain, delay = (delaySeconds * sampleRate).toInt()))
    }

    /** Equal-power crossfade weights across the RPM-tagged layers. */
    private fun weights(rpm: Double, out: DoubleArray) {
        val layers = bank.layers
        out.fill(0.0)
        if (layers.size == 1 || rpm <= layers[0].rpm) {
            out[0] = 1.0; return
        }
        if (rpm >= layers.last().rpm) {
            out[layers.size - 1] = 1.0; return
        }
        for (i in 0 until layers.size - 1) {
            val a = layers[i].rpm
            val b = layers[i + 1].rpm
            if (rpm in a..b) {
                val x = (rpm - a) / (b - a)
                out[i] = cos(x * PI / 2)
                out[i + 1] = sin(x * PI / 2)
                return
            }
        }
    }

    /** Fill [out] with [frames] mono samples. */
    fun render(out: FloatArray, frames: Int) {
        applyPending()
        val b = bank
        val dt = frames.toDouble() / sampleRate

        // Nitro transitions.
        val nitro = nitroLevel
        if (nitro > 0 && prevNitro == 0) {
            if (nitro == 2 && b.shockwave != null) play(b.shockwave, 1f) else play(b.nitroStart, 1f)
        } else if (nitro == 0 && prevNitro > 0) {
            play(b.nitroEnd, 0.9f)
        }
        prevNitro = nitro

        // Engine simulation.
        shifts.clear()
        sim.step(dt, throttle, surge, nitro) { shifts.add(it) }
        for (s in shifts) {
            when (s) {
                ShiftEvent.UP -> {
                    upshifts++
                    play(b.shiftUp, 0.9f)
                    if (rnd.nextDouble() < backfireChance + if (nitro > 0) 0.3 else 0.0) {
                        play(b.backfire, 0.8f, 0.04 + rnd.nextDouble() * 0.08)
                    }
                }
                ShiftEvent.DOWN -> play(b.shiftDown, 0.8f)
            }
        }
        val rpm0 = prevRpm
        val rpm1 = sim.rpm
        rpm = rpm1
        gear = sim.gear
        prevRpm = rpm1

        val load = sim.load
        val gainTarget = ((if (sim.shiftCut > 0) 0.45 else 0.55 + 0.45 * load) * b.gain).toFloat()
        val g0 = prevGain
        prevGain = gainTarget

        weights(rpm0, w0)
        weights(rpm1, w1)

        val layers = b.layers
        val nLayers = layers.size
        val invFrames = 1.0 / frames
        for (i in 0 until frames) {
            val f = i * invFrames
            val r = rpm0 + (rpm1 - rpm0) * f
            var s = 0.0
            for (l in 0 until nLayers) {
                val layer = layers[l]
                val data = layer.clip.samples
                val len = data.size
                var p = layerPos[l]
                val w = w0[l] + (w1[l] - w0[l]) * f
                if (w > 1e-4) {
                    val j = p.toInt()
                    val frac = p - j
                    val a = data[j]
                    val c = data[if (j + 1 >= len) 0 else j + 1]
                    s += w * (a + (c - a) * frac)
                }
                p += r / layer.rpm
                if (p >= len) p %= len
                layerPos[l] = p
            }
            out[i] = (s * (g0 + (gainTarget - g0) * f)).toFloat()
        }

        // Nitro loop with a short fade in/out.
        val loop = b.nitroLoop
        val loopTarget = if (nitro > 0) 0.75f else 0f
        if (loop != null && (nitroLoopGain > 0f || loopTarget > 0f)) {
            val step = 1f / (0.2f * sampleRate)
            val data = loop.samples
            for (i in 0 until frames) {
                nitroLoopGain = if (nitroLoopGain < loopTarget) {
                    (nitroLoopGain + step).coerceAtMost(loopTarget)
                } else {
                    (nitroLoopGain - step).coerceAtLeast(loopTarget)
                }
                out[i] += data[nitroLoopPos] * nitroLoopGain
                nitroLoopPos++
                if (nitroLoopPos >= data.size) nitroLoopPos = 0
            }
        }

        // One-shots.
        val it = voices.iterator()
        while (it.hasNext()) {
            val v = it.next()
            val data = v.clip.samples
            var i = 0
            if (v.delay > 0) {
                val skip = minOf(v.delay, frames)
                v.delay -= skip
                i = skip
            }
            while (i < frames && v.pos < data.size) {
                out[i] += data[v.pos] * v.gain
                v.pos++
                i++
            }
            if (v.pos >= data.size) it.remove()
        }

        // Volume smoothing + gentle limiter.
        val vTarget = volume
        val v0 = curVolume
        curVolume = vTarget
        for (i in 0 until frames) {
            val g = v0 + (vTarget - v0) * (i * invFrames).toFloat()
            out[i] = softClip(out[i] * g)
        }
    }

    private fun softClip(x: Float): Float {
        val a = abs(x)
        if (a < 0.8f) return x
        val y = 0.8f + 0.2f * tanh((a - 0.8f) / 0.2f)
        return if (x < 0) -y else y
    }
}
