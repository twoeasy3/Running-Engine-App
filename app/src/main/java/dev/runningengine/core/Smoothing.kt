package dev.runningengine.core

import kotlin.math.exp

/**
 * Exponential moving average with a time constant in seconds.
 * Handles irregular sample spacing, so it can be fed at any rate.
 */
class Ema(var tau: Double) {
    var value: Double = Double.NaN
        private set

    val hasValue: Boolean get() = !value.isNaN()

    fun update(x: Double, dt: Double, tauOverride: Double = tau): Double {
        value = if (value.isNaN() || tauOverride <= 0.0) {
            x
        } else {
            val a = 1.0 - exp(-dt / tauOverride)
            value + a * (x - value)
        }
        return value
    }

    fun reset(v: Double = Double.NaN) {
        value = v
    }
}

internal fun lerp(a: Double, b: Double, t: Double) = a + (b - a) * t
