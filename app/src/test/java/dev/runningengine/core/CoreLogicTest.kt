package dev.runningengine.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreLogicTest {

    private fun paceToSpeed(secPerKm: Double) = 1000.0 / secPerKm

    private fun runFor(model: EffortModel, seconds: Double, speed: Double, hr: Int? = null): EffortState {
        var s = model.state
        var t = 0.0
        while (t < seconds) {
            s = model.update(0.2, speed, hr)
            t += 0.2
        }
        return s
    }

    @Test
    fun speedCurveIsMonotonicAndAnchored() {
        val vE = paceToSpeed(360.0)
        val vT = paceToSpeed(300.0)
        assertEquals(0.45, EffortModel.speedToEffort(vE, vE, vT), 1e-9)
        assertEquals(0.8, EffortModel.speedToEffort(vT, vE, vT), 1e-9)
        var prev = -1.0
        var v = 0.0
        while (v < 8.0) {
            val e = EffortModel.speedToEffort(v, vE, vT)
            assertTrue(e >= prev)
            prev = e
            v += 0.05
        }
        assertTrue(prev <= 1.3)
    }

    @Test
    fun easyRunSettlesNearEasyEffort() {
        val m = EffortModel(EffortConfig(fatigueEnabled = false))
        val s = runFor(m, 300.0, paceToSpeed(360.0))
        assertEquals(0.45, s.effort, 0.03)
        assertEquals(0.0, s.surge, 0.02)
    }

    @Test
    fun surgeRevsAboveSteadyEffortThenFades() {
        val m = EffortModel(EffortConfig(fatigueEnabled = false))
        runFor(m, 300.0, paceToSpeed(360.0))
        val surging = runFor(m, 8.0, paceToSpeed(320.0))
        val steadyFast = EffortModel.speedToEffort(paceToSpeed(320.0), paceToSpeed(360.0), paceToSpeed(300.0))
        assertTrue("surge ${surging.surge}", surging.surge > 0.05)
        assertTrue(surging.effort > steadyFast)
        val settled = runFor(m, 600.0, paceToSpeed(320.0))
        assertEquals(steadyFast, settled.effort, 0.03)
    }

    @Test
    fun samePaceCostsMoreLaterInRun() {
        val m = EffortModel()
        val early = runFor(m, 300.0, paceToSpeed(340.0))
        val late = runFor(m, 5400.0, paceToSpeed(340.0))
        assertTrue("early ${early.effort} late ${late.effort}", late.effort > early.effort + 0.04)
    }

    @Test
    fun runningAboveThresholdDrainsReserve() {
        val m = EffortModel()
        runFor(m, 120.0, paceToSpeed(360.0))
        val hard = runFor(m, 120.0, paceToSpeed(240.0))
        assertTrue(hard.reserve < 0.5)
        val recovered = runFor(m, 900.0, paceToSpeed(400.0))
        assertTrue(recovered.reserve > 0.9)
    }

    @Test
    fun heartRateBlendsIn() {
        val m = EffortModel(EffortConfig(fatigueEnabled = false, hrWeight = 1.0))
        val s = runFor(m, 120.0, paceToSpeed(360.0), hr = 175)
        assertTrue(s.hrEffort!! > 0.8)
        assertEquals(s.hrEffort!!, s.effort, 0.05)
    }

    private fun countShifts(sim: EngineSim, seconds: Double, throttle: Double, surge: Double, nitro: Int = 0): Pair<Int, Int> {
        var ups = 0
        var downs = 0
        var t = 0.0
        while (t < seconds) {
            sim.step(0.01, throttle, surge, nitro) { if (it == ShiftEvent.UP) ups++ else downs++ }
            t += 0.01
        }
        return ups to downs
    }

    @Test
    fun steadyPaceUpshiftsAboutEveryMinute() {
        val sim = EngineSim()
        val (ups, downs) = countShifts(sim, 600.0, 0.6, 0.0)
        assertTrue("ups=$ups", ups in 9..11)
        assertEquals(0, downs)
        assertEquals(ups + 1, sim.gear)
    }

    @Test
    fun gearsAreEndless() {
        val sim = EngineSim()
        val (ups, _) = countShifts(sim, 3600.0 * 2, 0.8, 0.0)
        assertTrue("ups=$ups", ups > 150)
    }

    @Test
    fun surgeAndNitroShiftQuickly() {
        val surge = countShifts(EngineSim(), 60.0, 0.8, 0.2).first
        assertTrue("surge ups=$surge", surge in 6..20)
        val nitro = countShifts(EngineSim(), 15.0, 0.6, 0.0, nitro = 1).first
        assertTrue("nitro ups=$nitro", nitro in 3..5)
    }

    @Test
    fun slowingDownTakesAtMostTwoDownshifts() {
        val sim = EngineSim()
        countShifts(sim, 120.0, 0.9, 0.25)
        val high = sim.gear
        assertTrue(high > 10)
        val (_, downs) = countShifts(sim, 60.0, 0.45, -0.15)
        assertEquals(2, downs)
        assertEquals(high - 2, sim.gear)
        assertTrue(sim.rpm > 2000)
    }

    @Test
    fun stoppingResetsToFirstWithOneDownshift() {
        val sim = EngineSim()
        countShifts(sim, 120.0, 0.9, 0.25)
        assertTrue(sim.gear > 10)
        val (_, downs) = countShifts(sim, 10.0, 0.0, -0.9)
        assertEquals(1, downs)
        assertEquals(1, sim.gear)
        assertEquals(900.0, sim.rpm, 60.0)
    }

    @Test
    fun launchFromStandstillIsShort() {
        val m = EffortModel(EffortConfig(fatigueEnabled = false))
        runFor(m, 10.0, 0.0)
        runFor(m, 25.0, paceToSpeed(360.0))
        val s = runFor(m, 5.0, paceToSpeed(360.0))
        assertTrue("surge ${s.surge}", s.surge < 0.05)
    }

    @Test
    fun nitroIgnoresLaunchSurge() {
        val n = NitroController(NitroConfig(mode = NitroMode.AUTO))
        n.reset(1.0)
        repeat(100) { n.update(0.1, EffortState(effort = 0.9, surge = 0.5, speed = 3.0, movingFor = 5.0)) }
        assertEquals(0, n.level)
    }

    @Test
    fun nitroAutoFiresOnSurgeAndBurnsOut() {
        val n = NitroController(NitroConfig(mode = NitroMode.AUTO))
        n.reset(0.6)
        val events = mutableListOf<NitroEvent>()
        val surge = EffortState(effort = 0.8, surge = 0.2, speed = 3.5, movingFor = 120.0)
        repeat(30) { n.update(0.1, surge) { events += it } }
        assertEquals(listOf(NitroEvent.STARTED), events)
        var i = 0
        while (n.active && i < 400) { n.update(0.1, surge) { events += it }; i++ }
        assertEquals(NitroEvent.ENDED, events.last())
        assertEquals(0.0, n.tank, 0.02)
        // About 15 s for a full tank, so ~9 s for 60%.
        assertTrue("burned for $i ticks", i in 80..100)
    }

    @Test
    fun fullTankGivesShockwave() {
        val n = NitroController(NitroConfig(mode = NitroMode.MANUAL))
        n.reset(1.0)
        var ev: NitroEvent? = null
        assertTrue(n.requestToggle())
        n.update(0.1, EffortState(speed = 3.0)) { ev = it }
        assertEquals(NitroEvent.SHOCKWAVE, ev)
        assertEquals(2, n.level)
    }

    @Test
    fun manualModeIgnoresSurge() {
        val n = NitroController(NitroConfig(mode = NitroMode.MANUAL))
        n.reset(1.0)
        repeat(100) { n.update(0.1, EffortState(effort = 0.9, surge = 0.3, speed = 4.0)) }
        assertEquals(0, n.level)
    }
}
