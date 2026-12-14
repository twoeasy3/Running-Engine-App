package dev.runningengine.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

/** Simple RBJ biquad filter. */
private class Biquad {
    private var b0 = 1.0; private var b1 = 0.0; private var b2 = 0.0
    private var a1 = 0.0; private var a2 = 0.0
    private var x1 = 0.0; private var x2 = 0.0; private var y1 = 0.0; private var y2 = 0.0

    fun lowpass(sr: Int, f: Double, q: Double = 0.707): Biquad {
        val w = 2 * PI * f.coerceIn(10.0, sr * 0.45) / sr
        val alpha = sin(w) / (2 * q)
        val cw = cos(w)
        val a0 = 1 + alpha
        b0 = (1 - cw) / 2 / a0; b1 = (1 - cw) / a0; b2 = b0
        a1 = -2 * cw / a0; a2 = (1 - alpha) / a0
        return this
    }

    fun bandpass(sr: Int, f: Double, q: Double): Biquad {
        val w = 2 * PI * f.coerceIn(10.0, sr * 0.45) / sr
        val alpha = sin(w) / (2 * q)
        val cw = cos(w)
        val a0 = 1 + alpha
        b0 = alpha / a0; b1 = 0.0; b2 = -alpha / a0
        a1 = -2 * cw / a0; a2 = (1 - alpha) / a0
        return this
    }

    fun process(x: Double): Double {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1; x1 = x; y2 = y1; y1 = y
        return y
    }
}

/**
 * Procedurally generated placeholder sounds, so the app works before you add your own.
 * Everything here is synthesized from scratch.
 */
object Synth {

    fun builtInBank(sr: Int): SoundBank = SoundBank(
        name = "Built-in synth V8",
        idleRpm = 900.0,
        redlineRpm = 7000.0,
        layers = listOf(
            EngineLayer(1500.0, Clip(engineLoop(sr, 1500.0, 0.15, 11))),
            EngineLayer(3500.0, Clip(engineLoop(sr, 3500.0, 0.5, 23))),
            EngineLayer(6000.0, Clip(engineLoop(sr, 6000.0, 0.85, 37))),
        ),
        shiftUp = Clip(shiftUp(sr)),
        shiftDown = Clip(shiftDown(sr)),
        backfire = Clip(backfire(sr)),
        nitroStart = Clip(nitroStart(sr)),
        nitroLoop = Clip(nitroLoop(sr)),
        nitroEnd = Clip(nitroEnd(sr)),
        shockwave = Clip(shockwave(sr)),
    )

    /** Synth-only nitro sounds, used when an engine has none of its own. */
    fun nitroBank(sr: Int, base: SoundBank): SoundBank = SoundBank(
        name = "synth nitro", idleRpm = base.idleRpm, redlineRpm = base.redlineRpm,
        layers = base.layers,
        nitroStart = Clip(nitroStart(sr)),
        nitroLoop = Clip(nitroLoop(sr)),
        nitroEnd = Clip(nitroEnd(sr)),
        shockwave = Clip(shockwave(sr)),
    )

    /**
     * A seamless loop of a cross-plane V8 at a fixed RPM: uneven firing pulses (the "burble")
     * exciting a couple of exhaust resonances, plus combustion noise.
     */
    fun engineLoop(sr: Int, rpm: Double, brightness: Double, seed: Int): FloatArray {
        val rnd = Random(seed)
        val cycleHz = rpm / 120.0 // one 4-stroke cycle = two crank revolutions
        val cycles = max(1, (0.6 * cycleHz).roundToInt())
        val n = (cycles / cycleHz * sr).roundToInt()
        val period = n.toDouble() / cycles
        val out = DoubleArray(n)

        val offsets = doubleArrayOf(0.0, 0.92, 2.06, 3.0, 4.0, 4.94, 6.08, 7.0)
        val amps = doubleArrayOf(1.0, 0.78, 0.95, 0.72, 1.0, 0.84, 0.9, 0.7)
        val firingInterval = 1.0 / (rpm / 60.0 * 4.0)
        val decay = firingInterval * 0.9
        val f1 = 80.0 + rpm * 0.018
        val f2 = 300.0 + 700.0 * brightness
        val pulseLen = (decay * 5 * sr).toInt().coerceAtLeast(16)

        for (c in 0 until cycles) {
            for (k in 0 until 8) {
                val start = ((c + offsets[k] / 8.0) * period).roundToInt()
                val amp = amps[k] * (1.0 + 0.1 * (rnd.nextDouble() - 0.5))
                val noiseAmt = 0.35 + 0.4 * brightness
                for (i in 0 until pulseLen) {
                    val t = i.toDouble() / sr
                    val env = exp(-t / decay)
                    val tone = sin(2 * PI * f1 * t) + 0.55 * sin(2 * PI * f2 * t)
                    val noise = (rnd.nextDouble() * 2 - 1) * exp(-t / (decay * 0.4)) * noiseAmt
                    out[(start + i) % n] += amp * (env * tone + noise)
                }
            }
        }

        // Low-pass with wrap-around so the loop stays seamless: run twice, keep the 2nd pass.
        val lp = Biquad().lowpass(sr, 900.0 + 3500.0 * brightness, 0.8)
        val res = FloatArray(n)
        for (pass in 0 until 2) {
            for (i in 0 until n) {
                val y = lp.process(out[i])
                if (pass == 1) res[i] = tanh(y * 0.8).toFloat()
            }
        }
        return ClipTools.normalize(ClipTools.removeDc(res), 0.7f)
    }

    fun shiftUp(sr: Int): FloatArray {
        val rnd = Random(5)
        val n = (0.35 * sr).toInt()
        val out = FloatArray(n)
        val bp = Biquad().bandpass(sr, 2800.0, 0.9)
        val lp = Biquad().lowpass(sr, 1800.0)
        for (i in 0 until n) {
            val t = i.toDouble() / sr
            val thump = sin(2 * PI * 55 * t) * exp(-t / 0.05)
            val clunk = lp.process(rnd.nextDouble() * 2 - 1) * exp(-t / 0.015)
            // turbo blow-off "pssh"
            val pssh = bp.process(rnd.nextDouble() * 2 - 1) * exp(-t / 0.12) * (1 - exp(-t / 0.01))
            out[i] = (0.8 * thump + 0.6 * clunk + 0.9 * pssh).toFloat()
        }
        return ClipTools.normalize(out, 0.75f)
    }

    fun shiftDown(sr: Int): FloatArray {
        val rnd = Random(9)
        val n = (0.3 * sr).toInt()
        val out = FloatArray(n)
        val lp = Biquad().lowpass(sr, 1500.0)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / sr
            val f = 110.0 + 170.0 * (1 - exp(-t / 0.05))
            phase += 2 * PI * f / sr
            val saw = (phase / (2 * PI)) % 1.0 * 2 - 1
            val env = (1 - exp(-t / 0.01)) * exp(-t / 0.09)
            out[i] = (lp.process(saw * 0.7 + (rnd.nextDouble() * 2 - 1) * 0.3) * env).toFloat()
        }
        return ClipTools.normalize(out, 0.6f)
    }

    fun backfire(sr: Int): FloatArray {
        val rnd = Random(13)
        val n = (0.4 * sr).toInt()
        val out = FloatArray(n)
        val pops = doubleArrayOf(0.0, 0.085, 0.16, 0.21)
        val popAmp = doubleArrayOf(1.0, 0.7, 0.85, 0.5)
        for ((p, start) in pops.withIndex()) {
            val lp = Biquad().lowpass(sr, 700.0 + 300 * p)
            val s0 = (start * sr).toInt()
            for (i in 0 until (0.08 * sr).toInt()) {
                if (s0 + i >= n) break
                val t = i.toDouble() / sr
                val v = (lp.process(rnd.nextDouble() * 2 - 1) * 2.5 + sin(2 * PI * 70 * t)) * exp(-t / 0.022)
                out[s0 + i] += (v * popAmp[p]).toFloat()
            }
        }
        return ClipTools.normalize(out, 0.7f)
    }

    private fun sweep(sr: Int, seconds: Double, f0: Double, f1: Double, attack: Double, release: Double, seed: Int): FloatArray {
        val rnd = Random(seed)
        val n = (seconds * sr).toInt()
        val out = FloatArray(n)
        val bp = Biquad()
        for (i in 0 until n) {
            val t = i.toDouble() / sr
            val x = t / seconds
            if (i % 32 == 0) bp.bandpass(sr, f0 * exp(ln(f1 / f0) * x), 1.3)
            val env = (1 - exp(-t / attack)) * (if (t > seconds - release) (seconds - t) / release else 1.0)
            out[i] = (bp.process(rnd.nextDouble() * 2 - 1) * env).toFloat()
        }
        return out
    }

    fun nitroStart(sr: Int): FloatArray {
        val whoosh = sweep(sr, 1.0, 300.0, 2600.0, 0.03, 0.35, 21)
        val rnd = Random(22)
        val hp = Biquad().bandpass(sr, 5000.0, 0.7)
        for (i in whoosh.indices) {
            val t = i.toDouble() / sr
            whoosh[i] += (hp.process(rnd.nextDouble() * 2 - 1) * exp(-t / 0.15) * 0.8).toFloat()
        }
        return ClipTools.normalize(whoosh, 0.8f)
    }

    fun nitroLoop(sr: Int): FloatArray {
        val rnd = Random(31)
        val seconds = 2.0
        val n = (seconds * sr).toInt()
        val raw = FloatArray(n + (0.05 * sr).toInt())
        val hiss = Biquad().bandpass(sr, 1900.0, 0.8)
        val rumble = Biquad().bandpass(sr, 260.0, 1.0)
        for (i in raw.indices) {
            val t = i.toDouble() / sr
            val flutter = 1.0 + 0.18 * sin(2 * PI * 6.0 * t)
            val w = rnd.nextDouble() * 2 - 1
            raw[i] = ((hiss.process(w) * 1.0 + rumble.process(w) * 1.4) * flutter).toFloat()
        }
        return ClipTools.normalize(ClipTools.makeLoopable(raw, sr, 0.05), 0.55f)
    }

    fun nitroEnd(sr: Int): FloatArray =
        ClipTools.normalize(sweep(sr, 0.7, 2400.0, 350.0, 0.01, 0.4, 41), 0.6f)

    fun shockwave(sr: Int): FloatArray {
        val n = (1.3 * sr).toInt()
        val out = FloatArray(n)
        val whoosh = nitroStart(sr)
        val rnd = Random(51)
        val lp = Biquad().lowpass(sr, 400.0)
        var phase = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / sr
            phase += 2 * PI * (55.0 - 20.0 * (t / 1.3)) / sr
            val boom = sin(phase) * exp(-t / 0.3) * 1.2
            val blast = lp.process(rnd.nextDouble() * 2 - 1) * exp(-t / 0.12) * 2.0
            val w = if (i < whoosh.size) whoosh[i] * 0.8 else 0.0
            out[i] = (boom + blast + w).toFloat()
        }
        return ClipTools.normalize(out, 0.9f)
    }
}
