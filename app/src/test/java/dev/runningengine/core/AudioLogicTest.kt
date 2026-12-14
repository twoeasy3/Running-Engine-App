package dev.runningengine.core

import dev.runningengine.audio.Clip
import dev.runningengine.audio.ClipTools
import dev.runningengine.audio.EngineMixer
import dev.runningengine.audio.Manifest
import dev.runningengine.audio.ProfileRules
import dev.runningengine.audio.SoundRole
import dev.runningengine.audio.Synth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AudioLogicTest {

    @Test
    fun filenamesMapToRoles() {
        assertEquals(SoundRole.SHIFT_UP, ProfileRules.roleOf("Shift.wav"))
        assertEquals(SoundRole.SHIFT_UP, ProfileRules.roleOf("upshift-1.ogg"))
        assertEquals(SoundRole.SHIFT_DOWN, ProfileRules.roleOf("shift_down.mp3"))
        assertEquals(SoundRole.NITRO_START, ProfileRules.roleOf("NOS On.ogg"))
        assertEquals(SoundRole.NITRO_LOOP, ProfileRules.roleOf("nitro.ogg"))
        assertEquals(SoundRole.NITRO_LOOP, ProfileRules.roleOf("nitro_loop.ogg"))
        assertEquals(SoundRole.NITRO_END, ProfileRules.roleOf("nitro-end.wav"))
        assertEquals(SoundRole.SHOCKWAVE, ProfileRules.roleOf("shockwave.wav"))
        assertEquals(SoundRole.BACKFIRE, ProfileRules.roleOf("backfire2.wav"))
        assertNull(ProfileRules.roleOf("loop_3000.wav"))
        assertEquals(3000.0, ProfileRules.rpmOf("loop_3000.wav")!!, 0.0)
        assertEquals(6500.0, ProfileRules.rpmOf("V10 high 6500rpm.ogg")!!, 0.0)
    }

    @Test
    fun resolvesFolder() {
        val spec = ProfileRules.resolve(
            "V10",
            listOf("loop_6500.ogg", "loop_2000.ogg", "shift.wav", "nitro.ogg", "readme.txt", "idle.wav"),
            null,
        )
        assertEquals(listOf("idle.wav", "loop_2000.ogg", "loop_6500.ogg"), spec.layers.map { it.first })
        assertEquals("shift.wav", spec.roles[SoundRole.SHIFT_UP])
        assertEquals("nitro.ogg", spec.roles[SoundRole.NITRO_LOOP])
        assertTrue(spec.redlineRpm > 6500)
    }

    @Test
    fun singleUntaggedLoopUsesRefRpm() {
        val spec = ProfileRules.resolve("x", listOf("engine.mp3"), Manifest(refRpm = 4200.0))
        assertEquals(listOf("engine.mp3" to 4200.0), spec.layers)
    }

    @Test
    fun loopableIsSeamless() {
        val sr = 8000
        val src = FloatArray(sr) { kotlin.math.sin(it * 0.0123).toFloat() + (it % 7) * 0.01f }
        val out = ClipTools.makeLoopable(src, sr, 0.03)
        // The jump across the loop point should be no bigger than a normal step.
        val seam = abs(out[0] - out[out.size - 1])
        assertTrue("seam $seam", seam < 0.05f)
    }

    @Test
    fun mixerProducesSaneAudioAndShifts() {
        val sr = 22050
        val mixer = EngineMixer(sr, Synth.builtInBank(sr), EngineConfig())
        val buf = FloatArray(256)
        mixer.throttle = 1.0
        mixer.surge = 0.3
        var peak = 0f
        var energy = 0.0
        repeat(sr * 20 / 256) {
            mixer.render(buf, buf.size)
            for (x in buf) {
                assertTrue(!x.isNaN() && abs(x) <= 1f)
                peak = maxOf(peak, abs(x))
                energy += x * x
            }
        }
        assertTrue("peak $peak", peak > 0.1f)
        assertTrue(energy > 0)
        assertTrue("gear ${mixer.gear}", mixer.gear > 3)
    }

    @Test
    fun singleLayerBankWorks() {
        val sr = 8000
        val loop = Clip(FloatArray(800) { kotlin.math.sin(it * 0.2).toFloat() * 0.5f })
        val bank = dev.runningengine.audio.SoundBank("one", 900.0, 7000.0, listOf(dev.runningengine.audio.EngineLayer(3000.0, loop)))
        val mixer = EngineMixer(sr, bank, EngineConfig())
        val buf = FloatArray(128)
        mixer.throttle = 1.2
        mixer.nitroLevel = 1
        repeat(500) { mixer.render(buf, buf.size) }
        assertTrue(buf.any { it != 0f })
    }
}
