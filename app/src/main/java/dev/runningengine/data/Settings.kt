package dev.runningengine.data

import android.content.Context
import dev.runningengine.core.EffortConfig
import dev.runningengine.core.EngineConfig
import dev.runningengine.core.NitroConfig
import dev.runningengine.core.NitroMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Units { METRIC, IMPERIAL }

const val BUILTIN_ENGINE_ID = "builtin:synth"

data class AppSettings(
    val units: Units = Units.METRIC,
    val easyPaceSecPerKm: Double = 360.0,
    val thresholdPaceSecPerKm: Double = 300.0,
    val restingHr: Int = 60,
    val maxHr: Int = 190,
    val useHeartRate: Boolean = true,
    val hrWeight: Double = 0.5,
    val hrDeviceAddress: String? = null,
    val hrDeviceName: String? = null,
    val fatigueEnabled: Boolean = true,
    val driftPerHour: Double = 0.08,
    val surgeSensitivity: Double = 1.0,
    /** Seconds per gear at a steady pace. */
    val gearSeconds: Double = 60.0,
    /** How much speeding up quickens the shifts. */
    val surgeShiftBoost: Double = 1.0,
    val nitroMode: NitroMode = NitroMode.BOTH,
    val nitroBurnSeconds: Double = 15.0,
    val nitroFillMinutes: Double = 3.0,
    val volume: Float = 0.8f,
    val promptDuck: Float = 0.15f,
    val musicMix: Float = 0.7f,
    val backfires: Boolean = true,
    val engineId: String = BUILTIN_ENGINE_ID,
) {
    fun effortConfig() = EffortConfig(
        easyPaceSecPerKm = easyPaceSecPerKm,
        thresholdPaceSecPerKm = thresholdPaceSecPerKm,
        restingHr = restingHr,
        maxHr = maxHr,
        useHeartRate = useHeartRate,
        hrWeight = hrWeight,
        surgeSensitivity = surgeSensitivity,
        fatigueEnabled = fatigueEnabled,
        driftPerHour = driftPerHour,
    )

    fun engineConfig() = EngineConfig(
        gearSeconds = gearSeconds,
        surgeShiftGain = 30.0 * surgeShiftBoost,
    )

    fun nitroConfig() = NitroConfig(
        mode = nitroMode,
        fillSeconds = nitroFillMinutes * 60.0,
        burnSeconds = nitroBurnSeconds,
    )
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _flow = MutableStateFlow(load())
    val flow: StateFlow<AppSettings> = _flow.asStateFlow()
    val value: AppSettings get() = _flow.value

    @Synchronized
    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_flow.value)
        save(next)
        _flow.value = next
    }

    private fun load(): AppSettings {
        val d = AppSettings()
        fun dbl(k: String, def: Double) = prefs.getFloat(k, def.toFloat()).toDouble()
        return AppSettings(
            units = runCatching { Units.valueOf(prefs.getString("units", d.units.name)!!) }.getOrDefault(d.units),
            easyPaceSecPerKm = dbl("easyPace", d.easyPaceSecPerKm),
            thresholdPaceSecPerKm = dbl("thresholdPace", d.thresholdPaceSecPerKm),
            restingHr = prefs.getInt("restingHr", d.restingHr),
            maxHr = prefs.getInt("maxHr", d.maxHr),
            useHeartRate = prefs.getBoolean("useHr", d.useHeartRate),
            hrWeight = dbl("hrWeight", d.hrWeight),
            hrDeviceAddress = prefs.getString("hrAddr", null),
            hrDeviceName = prefs.getString("hrName", null),
            fatigueEnabled = prefs.getBoolean("fatigue", d.fatigueEnabled),
            driftPerHour = dbl("drift", d.driftPerHour),
            surgeSensitivity = dbl("surgeSens", d.surgeSensitivity),
            gearSeconds = dbl("gearSeconds", d.gearSeconds),
            surgeShiftBoost = dbl("surgeShiftBoost", d.surgeShiftBoost),
            nitroMode = runCatching { NitroMode.valueOf(prefs.getString("nitroMode", d.nitroMode.name)!!) }.getOrDefault(d.nitroMode),
            nitroBurnSeconds = dbl("nitroBurn", d.nitroBurnSeconds),
            nitroFillMinutes = dbl("nitroFill", d.nitroFillMinutes),
            volume = prefs.getFloat("volume", d.volume),
            promptDuck = prefs.getFloat("promptDuck", d.promptDuck),
            musicMix = prefs.getFloat("musicMix", d.musicMix),
            backfires = prefs.getBoolean("backfires", d.backfires),
            engineId = prefs.getString("engineId", d.engineId) ?: d.engineId,
        )
    }

    private fun save(s: AppSettings) {
        prefs.edit()
            .putString("units", s.units.name)
            .putFloat("easyPace", s.easyPaceSecPerKm.toFloat())
            .putFloat("thresholdPace", s.thresholdPaceSecPerKm.toFloat())
            .putInt("restingHr", s.restingHr)
            .putInt("maxHr", s.maxHr)
            .putBoolean("useHr", s.useHeartRate)
            .putFloat("hrWeight", s.hrWeight.toFloat())
            .putString("hrAddr", s.hrDeviceAddress)
            .putString("hrName", s.hrDeviceName)
            .putBoolean("fatigue", s.fatigueEnabled)
            .putFloat("drift", s.driftPerHour.toFloat())
            .putFloat("surgeSens", s.surgeSensitivity.toFloat())
            .putFloat("gearSeconds", s.gearSeconds.toFloat())
            .putFloat("surgeShiftBoost", s.surgeShiftBoost.toFloat())
            .putString("nitroMode", s.nitroMode.name)
            .putFloat("nitroBurn", s.nitroBurnSeconds.toFloat())
            .putFloat("nitroFill", s.nitroFillMinutes.toFloat())
            .putFloat("volume", s.volume)
            .putFloat("promptDuck", s.promptDuck)
            .putFloat("musicMix", s.musicMix)
            .putBoolean("backfires", s.backfires)
            .putString("engineId", s.engineId)
            .apply()
    }
}
