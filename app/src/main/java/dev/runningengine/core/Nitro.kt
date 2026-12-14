package dev.runningengine.core

enum class NitroMode {
    OFF,
    /** Only the on-screen button fires nitro. */
    MANUAL,
    /** Nitro fires by itself when you surge (speed up clearly above your recent pace). */
    AUTO,
    /** Both of the above. */
    BOTH;

    val manualAllowed get() = this == MANUAL || this == BOTH
    val autoAllowed get() = this == AUTO || this == BOTH
}

data class NitroConfig(
    val mode: NitroMode = NitroMode.BOTH,
    /** Seconds of steady (~easy) running to fill an empty tank. Harder running fills faster. */
    val fillSeconds: Double = 180.0,
    /** Seconds a full tank lasts once lit. */
    val burnSeconds: Double = 15.0,
    /** Surge (fraction above baseline speed) needed for auto-nitro. */
    val surgeThreshold: Double = 0.10,
    /** How long the surge must be held before auto-nitro fires. */
    val surgeHoldSeconds: Double = 2.0,
    /** Tank level required to fire. */
    val minTank: Double = 0.3,
)

enum class NitroEvent { STARTED, SHOCKWAVE, ENDED }

/**
 * Asphalt-style nitro: a tank that fills while you run and burns while lit.
 * Lighting it with a completely full tank gives a stronger "shockwave" boost.
 */
class NitroController(var config: NitroConfig = NitroConfig()) {
    var tank: Double = 0.5
        private set
    /** 0 = off, 1 = nitro, 2 = shockwave. */
    var level: Int = 0
        private set
    val active get() = level > 0

    private var surgeTimer = 0.0
    private var activeTime = 0.0
    private var cooldown = 0.0
    private var lowSurgeTimer = 0.0
    private var manualRequest = false
    private var autoLit = false

    fun reset(startTank: Double = 0.5) {
        tank = startTank
        level = 0
        surgeTimer = 0.0
        activeTime = 0.0
        cooldown = 0.0
        lowSurgeTimer = 0.0
        manualRequest = false
        autoLit = false
    }

    /** Toggle nitro from the button. Returns false if the request is ignored right now. */
    fun requestToggle(): Boolean {
        if (!config.mode.manualAllowed) return false
        if (!active && tank < config.minTank * 0.5) return false
        manualRequest = true
        return true
    }

    fun update(dt: Double, effort: EffortState, onEvent: (NitroEvent) -> Unit = {}) {
        if (dt <= 0.0) return
        val cfg = config
        if (cfg.mode == NitroMode.OFF) {
            if (active) end(onEvent)
            manualRequest = false
            return
        }
        cooldown = (cooldown - dt).coerceAtLeast(0.0)

        if (active) {
            activeTime += dt
            tank -= dt / cfg.burnSeconds.coerceAtLeast(1.0)
            lowSurgeTimer = if (effort.surge < 0.0) lowSurgeTimer + dt else 0.0
            val turnOff = manualRequest ||
                tank <= 0.0 ||
                (autoLit && activeTime > 4.0 && lowSurgeTimer > 2.0)
            manualRequest = false
            if (turnOff) end(onEvent)
            tank = tank.coerceIn(0.0, 1.0)
            return
        }

        // Fill while moving, faster when working harder.
        if (effort.speed > 1.0) {
            tank += dt / cfg.fillSeconds.coerceAtLeast(10.0) * (0.5 + effort.effort).coerceIn(0.3, 2.0)
            tank = tank.coerceAtMost(1.0)
        }

        // Ignore the launch after a stop: that's pulling away, not a surge.
        val settled = effort.movingFor > 30.0
        surgeTimer = if (settled && effort.surge >= cfg.surgeThreshold && effort.speed > 1.5) surgeTimer + dt else 0.0

        val manual = manualRequest
        manualRequest = false
        val auto = cfg.mode.autoAllowed && surgeTimer >= cfg.surgeHoldSeconds &&
            tank >= cfg.minTank && cooldown <= 0.0
        if (manual && tank >= cfg.minTank * 0.5 || auto) {
            val shockwave = tank >= 0.999
            level = if (shockwave) 2 else 1
            autoLit = !manual
            activeTime = 0.0
            lowSurgeTimer = 0.0
            surgeTimer = 0.0
            onEvent(if (shockwave) NitroEvent.SHOCKWAVE else NitroEvent.STARTED)
        }
    }

    private fun end(onEvent: (NitroEvent) -> Unit) {
        level = 0
        cooldown = 8.0
        onEvent(NitroEvent.ENDED)
    }
}
