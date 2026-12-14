package dev.runningengine.core

import kotlin.math.exp
import kotlin.math.max

data class EngineConfig(
    val idleRpm: Double = 900.0,
    val redlineRpm: Double = 7000.0,
    /** Effort above which the engine keeps accelerating and shifting up (endlessly). */
    val shiftEffort: Double = 0.55,
    /** RPM per second gained per unit of effort above [shiftEffort]. Higher = quicker shifts. */
    val accelRate: Double = 2500.0,
    /** RPM after an upshift as a fraction of the RPM before it. */
    val upshiftDrop: Double = 0.70,
    /** Below this fraction of redline (when not accelerating), shift down. */
    val downshiftFraction: Double = 0.36,
    /** How much each higher gear slows acceleration (gives a sense of building speed). */
    val gearSlowdown: Double = 0.03,
)

enum class ShiftEvent { UP, DOWN }

/**
 * A toy engine + gearbox with an endless number of gears.
 *
 * Throttle (= effort) sets a cruising RPM. When throttle is above the shift point, the engine
 * keeps climbing until it hits the redline, shifts up, drops RPM and climbs again — forever.
 * Easing off lets RPM fall back to cruise; dropping a lot (or stopping) shifts down.
 */
class EngineSim(config: EngineConfig = EngineConfig()) {
    var config: EngineConfig = config

    var rpm: Double = config.idleRpm
        private set
    var gear: Int = 1
        private set
    /** 0..1, how hard the engine is "pulling"; useful for volume/tone. */
    var load: Double = 0.0
        private set
    /** Seconds remaining of the brief throttle cut during an upshift. */
    var shiftCut: Double = 0.0
        private set

    private var sinceShift = 10.0
    private var idleTime = 0.0

    fun reset() {
        rpm = config.idleRpm
        gear = 1
        load = 0.0
        shiftCut = 0.0
        sinceShift = 10.0
        idleTime = 0.0
    }

    /**
     * @param throttle effort, typically 0..1.4
     * @param nitro 0 = off, 1 = nitro, 2 = shockwave/boosted nitro
     * @param onShift called for every gear change during this step
     */
    fun step(dt: Double, throttle: Double, nitro: Int = 0, onShift: (ShiftEvent) -> Unit = {}) {
        if (dt <= 0.0) return
        val c = config
        sinceShift += dt
        val nitroBoost = when (nitro) {
            0 -> 0.0
            1 -> 0.3
            else -> 0.45
        }
        val t = (throttle + nitroBoost).coerceIn(0.0, 2.0)
        val cruise = c.idleRpm + t.coerceIn(0.0, 1.0) * (0.85 * c.redlineRpm - c.idleRpm)
        val excess = t - c.shiftEffort
        val tau = 0.9

        if (shiftCut > 0.0) {
            shiftCut -= dt
            rpm -= rpm * 0.15 * dt
            load = 0.15
            return
        }

        if (excess > 0.0) {
            val gearFactor = max(0.4, 1.0 / (1.0 + c.gearSlowdown * (gear - 1)))
            val nitroFactor = if (nitro > 0) 1.6 else 1.0
            val climb = excess * c.accelRate * gearFactor * nitroFactor
            val approach = (cruise - rpm) / tau
            rpm += max(approach, climb) * dt
            load = (0.6 + excess).coerceIn(0.0, 1.0)
        } else {
            val a = 1.0 - exp(-dt / tau)
            val delta = (cruise - rpm) * a
            rpm += delta
            load = if (delta >= 0) (0.3 + t * 0.4).coerceIn(0.0, 1.0) else 0.1
        }

        // Stopped for a few seconds: drop straight back to first with one downshift,
        // ready to "launch" again, instead of clattering down through every gear.
        idleTime = if (t < 0.1) idleTime + dt else 0.0
        if (idleTime > 2.5 && gear > 3) {
            gear = 1
            rpm = (c.idleRpm * 2.2).coerceAtMost(c.redlineRpm * 0.6)
            sinceShift = 0.0
            onShift(ShiftEvent.DOWN)
            return
        }

        if (rpm >= c.redlineRpm) {
            gear += 1
            rpm = c.redlineRpm * c.upshiftDrop
            shiftCut = 0.12
            sinceShift = 0.0
            onShift(ShiftEvent.UP)
        } else if (excess <= 0.0 && gear > 1 && sinceShift > 0.45 &&
            rpm < c.downshiftFraction * c.redlineRpm
        ) {
            gear -= 1
            rpm = (rpm / c.upshiftDrop).coerceAtMost(c.redlineRpm * 0.9)
            sinceShift = 0.0
            onShift(ShiftEvent.DOWN)
        }
        rpm = rpm.coerceIn(c.idleRpm * 0.8, c.redlineRpm)
    }
}
