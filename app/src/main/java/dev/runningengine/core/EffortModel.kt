package dev.runningengine.core

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow

/**
 * Tunables for the effort model. Paces are in seconds per kilometre.
 */
data class EffortConfig(
    /** A comfortable, conversational pace. Maps to ~45% effort. */
    val easyPaceSecPerKm: Double = 360.0,
    /** Roughly the pace you could hold for ~1 hour (critical speed). Maps to ~80% effort. */
    val thresholdPaceSecPerKm: Double = 300.0,
    val restingHr: Int = 60,
    val maxHr: Int = 190,
    val useHeartRate: Boolean = true,
    /** 0 = speed only, 1 = heart rate only (when a HR sensor is connected). */
    val hrWeight: Double = 0.5,
    /** Multiplier for how strongly speeding up vs. your recent pace revs the engine. */
    val surgeSensitivity: Double = 1.0,
    /** Whether effort for a given pace rises as the run goes on. */
    val fatigueEnabled: Boolean = true,
    /** Fractional increase in pace-effort per hour of running (time drift). */
    val driftPerHour: Double = 0.08,
    /** Size of the "anaerobic reserve" (metres run above threshold pace before it is empty). */
    val reserveMeters: Double = 150.0,
)

/** A snapshot of the effort model's output and the pieces it was built from. */
data class EffortState(
    /** Smoothed total effort. ~0 standing, ~0.45 easy, ~0.8 threshold, up to 1.4 all-out. */
    val effort: Double = 0.0,
    /** Effort implied by speed vs. your paces, including fatigue. */
    val paceEffort: Double = 0.0,
    /** Effort implied by heart rate reserve, or null when no HR is used. */
    val hrEffort: Double? = null,
    /** Relative change of current speed vs. your recent baseline, e.g. 0.1 = 10% faster. */
    val surge: Double = 0.0,
    /** Anaerobic reserve remaining, 1 = full, 0 = empty. */
    val reserve: Double = 1.0,
    /** Multiplier from time-on-feet drift (1.0 at start). */
    val drift: Double = 1.0,
    /** Smoothed current speed (m/s). */
    val speed: Double = 0.0,
    /** Slowly adapting baseline speed (m/s). */
    val baselineSpeed: Double = 0.0,
    /** Seconds since you last started moving (resets after a stop). */
    val movingFor: Double = 0.0,
)

/**
 * Turns speed (and optionally heart rate) into a relative "effort" signal that drives the engine.
 *
 * Effort is built from four parts:
 *  1. Pace effort: current speed placed on a curve anchored at your easy and threshold paces.
 *  2. Heart-rate effort: % of heart-rate reserve (Karvonen), blended in when available.
 *  3. Fatigue: the same pace costs more later in a run (time drift), and running above threshold
 *     drains a finite reserve (W'-balance style) that pushes effort up until you recover.
 *  4. Surge: how much faster you are going than your own recent baseline, so speeding up
 *     always revs the engine, whatever your absolute pace.
 */
class EffortModel(config: EffortConfig = EffortConfig()) {
    var config: EffortConfig = config
        set(value) {
            if (value.reserveMeters != field.reserveMeters) {
                reserveBalance = value.reserveMeters * (reserveBalance / field.reserveMeters.coerceAtLeast(1.0))
            }
            field = value
        }

    private val fastSpeed = Ema(3.0)
    private val baseSpeed = Ema(90.0)
    private val hrSmooth = Ema(3.0)
    private val output = Ema(1.2)
    private var reserveBalance = config.reserveMeters
    private var lastSpeed = 0.0
    private var movingSeconds = 0.0
    private var stoppedSeconds = 0.0
    private var runningSeconds = 0.0

    var state = EffortState()
        private set

    fun reset() {
        fastSpeed.reset()
        baseSpeed.reset()
        hrSmooth.reset()
        output.reset()
        reserveBalance = config.reserveMeters
        lastSpeed = 0.0
        movingSeconds = 0.0
        stoppedSeconds = 0.0
        runningSeconds = 0.0
        state = EffortState()
    }

    /**
     * Advance the model.
     * @param dt seconds since the last update
     * @param speedMps latest speed, or null to hold the previous value (e.g. brief GPS dropout)
     * @param heartRate latest heart rate in bpm, or null if none
     */
    fun update(dt: Double, speedMps: Double?, heartRate: Int?): EffortState {
        if (dt <= 0.0) return state
        val cfg = config
        val v = (speedMps ?: lastSpeed).coerceIn(0.0, 12.0)
        lastSpeed = v

        val vEasy = 1000.0 / cfg.easyPaceSecPerKm.coerceIn(120.0, 1200.0)
        val vThr = max(1000.0 / cfg.thresholdPaceSecPerKm.coerceIn(100.0, 1200.0), vEasy * 1.03)

        val vf = fastSpeed.update(v, dt)

        if (vf > 1.0) {
            movingSeconds += dt
            stoppedSeconds = 0.0
        } else {
            stoppedSeconds += dt
            if (stoppedSeconds > 5.0) movingSeconds = 0.0
        }
        if (vf > vEasy * 0.6) runningSeconds += dt

        // Baseline: adapts quickly when you (re)start moving, so pulling away is a short
        // "launch" rev rather than a never-ending surge; slowly once settled; a bit faster
        // when you slow down.
        val tauUp = (movingSeconds * 0.5).coerceIn(4.0, 90.0)
        val tauDown = 40.0
        val prevBase = if (baseSpeed.hasValue) baseSpeed.value else vf
        val vb = baseSpeed.update(vf, dt, if (vf >= prevBase) tauUp else tauDown)

        var paceE = speedToEffort(vf, vEasy, vThr)

        // Anaerobic reserve (W'-balance-like): drains above threshold, refills below.
        val wMax = cfg.reserveMeters.coerceAtLeast(10.0)
        if (vf > vThr) {
            reserveBalance -= (vf - vThr) * dt
        } else {
            // Recovers faster the further below threshold you are (~2 min time constant when easy).
            val recoveryFactor = (2.0 * (vThr - vf) / vThr).coerceIn(0.3, 1.0)
            reserveBalance += (wMax - reserveBalance) * (1.0 - exp(-dt * recoveryFactor / 120.0))
        }
        reserveBalance = reserveBalance.coerceIn(0.0, wMax)
        val reserve = reserveBalance / wMax

        var drift = 1.0
        if (cfg.fatigueEnabled) {
            drift = 1.0 + cfg.driftPerHour * (runningSeconds / 3600.0)
            paceE = paceE * drift + 0.3 * (1.0 - reserve)
        }

        var hrE: Double? = null
        if (cfg.useHeartRate && heartRate != null && heartRate in 30..240 && cfg.maxHr > cfg.restingHr) {
            val hr = hrSmooth.update(heartRate.toDouble(), dt)
            val hrr = ((hr - cfg.restingHr) / (cfg.maxHr - cfg.restingHr).toDouble()).coerceIn(0.0, 1.1)
            hrE = hrr.pow(1.3)
        }

        val base = if (hrE != null) {
            val w = cfg.hrWeight.coerceIn(0.0, 1.0)
            (1 - w) * paceE + w * hrE
        } else paceE

        val surge = if (vb > 0.8) (vf - vb) / vb else 0.0
        val surgeTerm = (surge * 2.5 * cfg.surgeSensitivity).coerceIn(-0.25, 0.4)

        // Standing still: no surge contribution, effort falls to whatever HR says.
        val raw = (base + if (vf > 0.5) surgeTerm else 0.0).coerceIn(0.0, 1.4)
        val eff = output.update(raw, dt)

        state = EffortState(
            effort = eff,
            paceEffort = paceE,
            hrEffort = hrE,
            surge = surge,
            reserve = reserve,
            drift = drift,
            speed = vf,
            baselineSpeed = vb,
            movingFor = movingSeconds,
        )
        return state
    }

    companion object {
        /** Piecewise-linear mapping of speed onto effort using your easy and threshold speeds. */
        fun speedToEffort(v: Double, vEasy: Double, vThr: Double): Double {
            val xs = doubleArrayOf(0.0, vEasy * 0.6, vEasy, vThr, vThr * 1.15)
            val ys = doubleArrayOf(0.0, 0.2, 0.45, 0.8, 1.0)
            if (v <= 0.0) return 0.0
            for (i in 1 until xs.size) {
                if (v <= xs[i]) {
                    val t = (v - xs[i - 1]) / (xs[i] - xs[i - 1])
                    return lerp(ys[i - 1], ys[i], t)
                }
            }
            val n = xs.size - 1
            val slope = (ys[n] - ys[n - 1]) / (xs[n] - xs[n - 1])
            return (ys[n] + slope * (v - xs[n])).coerceAtMost(1.3)
        }
    }
}
