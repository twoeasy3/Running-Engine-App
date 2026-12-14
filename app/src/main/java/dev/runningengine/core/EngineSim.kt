package dev.runningengine.core

import kotlin.math.exp

data class EngineConfig(
    val idleRpm: Double = 900.0,
    val redlineRpm: Double = 7000.0,
    /** Seconds per gear when holding a steady pace (at ~60% effort). */
    val gearSeconds: Double = 60.0,
    /** How strongly speeding up (surge) speeds up shifting. */
    val surgeShiftGain: Double = 30.0,
    /** RPM at the bottom of a gear as a fraction of the RPM it shifted at. */
    val upshiftDrop: Double = 0.70,
    /** Most downshifts in a row when slowing down (they never mirror the upshifts). */
    val maxDownshifts: Int = 2,
)

enum class ShiftEvent { UP, DOWN }

/**
 * A toy engine + gearbox with an endless number of gears.
 *
 * Each gear is a slow sweep of RPM from the bottom of the band to the shift point. At a steady
 * pace a gear lasts about [EngineConfig.gearSeconds]; surging or nitro sweeps through gears
 * quickly. Effort also sets the band itself, so working harder is immediately higher-pitched
 * (like a driver who revs further before shifting). Slowing down takes at most a couple of
 * downshifts; stopping resets to first gear.
 */
class EngineSim(config: EngineConfig = EngineConfig()) {
    var config: EngineConfig = config

    var rpm: Double = config.idleRpm
        private set
    var gear: Int = 1
        private set
    /** 0..1, how hard the engine is "pulling"; used for volume/tone. */
    var load: Double = 0.0
        private set
    /** Seconds remaining of the brief throttle cut during an upshift. */
    var shiftCut: Double = 0.0
        private set
    /** Position within the current gear, 0 = just shifted, 1 = at the shift point. */
    var progress: Double = 0.0
        private set

    private var sinceShift = 10.0
    private var idleTime = 0.0
    private var downshiftsInRow = 0

    fun reset() {
        rpm = config.idleRpm
        gear = 1
        load = 0.0
        shiftCut = 0.0
        progress = 0.0
        sinceShift = 10.0
        idleTime = 0.0
        downshiftsInRow = 0
    }

    /**
     * @param throttle effort, typically 0..1.4
     * @param surge speed relative to recent baseline (0.1 = 10% faster), from the effort model
     * @param nitro 0 = off, 1 = nitro, 2 = shockwave
     * @param onShift called for every gear change during this step
     */
    fun step(dt: Double, throttle: Double, surge: Double = 0.0, nitro: Int = 0, onShift: (ShiftEvent) -> Unit = {}) {
        if (dt <= 0.0) return
        val c = config
        sinceShift += dt
        shiftCut = (shiftCut - dt).coerceAtLeast(0.0)

        val t = (throttle + when (nitro) { 0 -> 0.0; 1 -> 0.25; else -> 0.4 }).coerceIn(0.0, 1.6)
        val moving = t >= MOVE_THROTTLE

        // Stopped for a few seconds: back to first with a single downshift, ready to launch.
        idleTime = if (t < 0.1) idleTime + dt else 0.0
        if (idleTime > 2.5 && gear > 1) {
            gear = 1
            progress = 0.0
            downshiftsInRow = 0
            sinceShift = 0.0
            onShift(ShiftEvent.DOWN)
        }

        // How fast we sweep through the gear (fraction of a gear per second).
        val rate = if (!moving) {
            -0.5
        } else {
            val steady = (t / 0.6).coerceIn(0.5, 2.0)
            val surgeBoost = c.surgeShiftGain * (surge - 0.02).coerceAtLeast(0.0)
            var r = (steady + surgeBoost) / c.gearSeconds.coerceAtLeast(5.0)
            // Clearly slowing down: sweep back down the gear.
            if (surge < -0.03) r += (surge + 0.03) * 3.0
            when (nitro) {
                1 -> r = r.coerceAtLeast(0.0) + 0.22
                2 -> r = r.coerceAtLeast(0.0) + 0.32
            }
            r
        }
        if (shiftCut <= 0.0) progress += rate * dt

        if (progress >= 1.0) {
            gear += 1
            progress = 0.0
            shiftCut = 0.12
            sinceShift = 0.0
            downshiftsInRow = 0
            onShift(ShiftEvent.UP)
        } else if (progress <= 0.0) {
            progress = 0.0
            if (moving && rate < 0 && gear > 1 && downshiftsInRow < c.maxDownshifts && sinceShift > 1.5) {
                gear -= 1
                progress = 0.6
                downshiftsInRow++
                sinceShift = 0.0
                onShift(ShiftEvent.DOWN)
            }
        }

        // RPM band for this effort: harder = revs higher before shifting.
        val top = c.redlineRpm * (0.6 + 0.4 * t.coerceIn(0.0, 1.0))
        val bottom = top * c.upshiftDrop
        val blend = (t / MOVE_THROTTLE).coerceIn(0.0, 1.0)
        val target = c.idleRpm + blend * (bottom + progress * (top - bottom) - c.idleRpm)
        val tau = if (shiftCut > 0.0) 0.06 else 0.35
        rpm += (target - rpm) * (1.0 - exp(-dt / tau))
        rpm = rpm.coerceIn(c.idleRpm * 0.8, c.redlineRpm)

        load = when {
            shiftCut > 0.0 -> 0.15
            rate < 0.0 -> 0.25
            else -> (0.5 + 0.5 * t).coerceIn(0.0, 1.0)
        }
    }

    companion object {
        /** Below this throttle we're walking/standing: the engine idles instead of climbing. */
        const val MOVE_THROTTLE = 0.25
    }
}
