package dev.runningengine.ui

import dev.runningengine.data.Units
import kotlin.math.roundToInt

const val METERS_PER_MILE = 1609.344

fun Units.paceLabel() = if (this == Units.METRIC) "/km" else "/mi"
fun Units.distanceLabel() = if (this == Units.METRIC) "km" else "mi"

/** Converts seconds-per-km to seconds-per-unit. */
fun Units.fromSecPerKm(secPerKm: Double) = if (this == Units.METRIC) secPerKm else secPerKm * METERS_PER_MILE / 1000.0
fun Units.toSecPerKm(secPerUnit: Double) = if (this == Units.METRIC) secPerUnit else secPerUnit * 1000.0 / METERS_PER_MILE

fun formatMinSec(totalSeconds: Double): String {
    if (totalSeconds.isNaN() || totalSeconds.isInfinite()) return "--:--"
    val s = totalSeconds.roundToInt()
    return "%d:%02d".format(s / 60, s % 60)
}

fun formatDuration(seconds: Double): String {
    val s = seconds.toInt().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s / 60) % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Pace for a speed in m/s, in the chosen units; "--:--" when (nearly) stopped. */
fun formatPace(speedMps: Double, units: Units): String {
    if (speedMps < 0.5) return "--:--"
    return formatMinSec(units.fromSecPerKm(1000.0 / speedMps))
}

fun formatDistance(meters: Double, units: Units): String {
    val d = if (units == Units.METRIC) meters / 1000.0 else meters / METERS_PER_MILE
    return "%.2f".format(d)
}

/** Parses "m:ss" or plain minutes ("5.5") into seconds. */
fun parseMinSec(text: String): Double? {
    val t = text.trim()
    if (t.contains(':')) {
        val parts = t.split(':')
        if (parts.size != 2) return null
        val m = parts[0].toIntOrNull() ?: return null
        val s = parts[1].toIntOrNull() ?: return null
        if (s !in 0..59 || m < 0) return null
        return (m * 60 + s).toDouble()
    }
    return t.toDoubleOrNull()?.let { it * 60.0 }
}
