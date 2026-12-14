package dev.runningengine.run

import android.content.Context
import android.location.Location
import android.os.SystemClock
import android.util.Log
import dev.runningengine.audio.EngineLibrary
import dev.runningengine.audio.EnginePlayer
import dev.runningengine.audio.OtherAudio
import dev.runningengine.audio.PlaybackWatcher
import dev.runningengine.audio.SoundBank
import dev.runningengine.core.EffortModel
import dev.runningengine.core.EffortState
import dev.runningengine.core.NitroController
import dev.runningengine.data.AppSettings
import dev.runningengine.data.SettingsStore
import dev.runningengine.hr.HeartRateMonitor
import dev.runningengine.hr.HrStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class RunMode { IDLE, RUNNING, TEST_DRIVE }

data class RunUiState(
    val mode: RunMode = RunMode.IDLE,
    val effort: EffortState = EffortState(),
    val rpm: Double = 0.0,
    val redline: Double = 7000.0,
    val gear: Int = 1,
    val upshifts: Int = 0,
    val nitroTank: Double = 0.0,
    val nitroLevel: Int = 0,
    val elapsedSec: Double = 0.0,
    val distanceM: Double = 0.0,
    val gpsAccuracy: Float? = null,
    val gpsFresh: Boolean = false,
    val heartRate: Int? = null,
    val hrStatus: HrStatus = HrStatus.OFF,
    val engineName: String = "",
    val engineLoading: Boolean = false,
    val engineError: String? = null,
    val testSpeed: Double = 0.0,
    val otherAudio: OtherAudio = OtherAudio(),
)

/**
 * App-wide owner of the run: GPS + HR in, effort model + nitro + engine sound out.
 * Lives as long as the process; the foreground [RunService] keeps the process alive during a run.
 */
class RunController private constructor(private val app: Context) {
    val settings = SettingsStore(app)
    val library = EngineLibrary(app)
    val hr = HeartRateMonitor(app)

    private val player = EnginePlayer(app)
    private val effortModel = EffortModel(settings.value.effortConfig())
    private val nitro = NitroController(settings.value.nitroConfig())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val bankMutex = Mutex()

    private val _state = MutableStateFlow(RunUiState())
    val state: StateFlow<RunUiState> = _state.asStateFlow()

    private var tickJob: Job? = null
    private var bank: SoundBank? = null
    private var bankId: String? = null

    // Location state, written from the main thread.
    private val lock = Any()
    private var lastGoodFix: Location? = null
    private var lastFixAt = 0L
    private var gpsSpeed: Double? = null
    private var gpsAccuracy: Float? = null
    private var distance = 0.0
    private var runStartedAt = 0L

    @Volatile private var testSpeed = 0.0
    @Volatile private var otherAudio = OtherAudio()
    private var duck = 1f

    private val watcher = PlaybackWatcher(app) { otherAudio = it }

    init {
        scope.launch {
            settings.flow.collect { applySettings(it) }
        }
    }

    private fun applySettings(s: AppSettings) {
        effortModel.config = s.effortConfig()
        nitro.config = s.nitroConfig()
        player.mixer?.let {
            it.setEngineConfig(s.engineConfig())
            it.backfireChance = if (s.backfires) 0.35 else 0.0
        }
        if (player.isRunning && s.engineId != bankId) {
            scope.launch { loadBankAndPlay(s) }
        }
    }

    // ---- Run lifecycle ------------------------------------------------------------------

    fun startRun() {
        if (_state.value.mode == RunMode.RUNNING) return
        stopTestDriveInternal()
        synchronized(lock) {
            lastGoodFix = null
            lastFixAt = 0L
            gpsSpeed = null
            gpsAccuracy = null
            distance = 0.0
            runStartedAt = SystemClock.elapsedRealtime()
        }
        effortModel.reset()
        nitro.reset(0.5)
        _state.value = _state.value.copy(mode = RunMode.RUNNING, elapsedSec = 0.0, distanceM = 0.0)
        val s = settings.value
        if (s.useHeartRate && s.hrDeviceAddress != null) hr.connect(s.hrDeviceAddress)
        startAudioAndLoop()
    }

    fun stopRun() {
        if (_state.value.mode != RunMode.RUNNING) return
        hr.disconnect()
        stopAudioAndLoop()
        _state.value = _state.value.copy(mode = RunMode.IDLE)
    }

    /** Play the engine without GPS, driven by a speed slider. */
    fun startTestDrive() {
        if (_state.value.mode != RunMode.IDLE) return
        effortModel.reset()
        nitro.reset(1.0)
        synchronized(lock) {
            distance = 0.0
            runStartedAt = SystemClock.elapsedRealtime()
        }
        _state.value = _state.value.copy(mode = RunMode.TEST_DRIVE)
        startAudioAndLoop()
    }

    fun stopTestDrive() = stopTestDriveInternal()

    private fun stopTestDriveInternal() {
        if (_state.value.mode != RunMode.TEST_DRIVE) return
        stopAudioAndLoop()
        testSpeed = 0.0
        _state.value = _state.value.copy(mode = RunMode.IDLE, testSpeed = 0.0)
    }

    fun setTestSpeed(mps: Double) {
        testSpeed = mps
        _state.value = _state.value.copy(testSpeed = mps)
    }

    fun toggleNitro(): Boolean = nitro.requestToggle()

    private fun startAudioAndLoop() {
        watcher.start()
        tickJob?.cancel()
        tickJob = scope.launch {
            loadBankAndPlay(settings.value)
            player.mixer?.resetEngine()
            var last = SystemClock.elapsedRealtime()
            while (isActive) {
                delay(TICK_MS)
                val now = SystemClock.elapsedRealtime()
                tick((now - last) / 1000.0, now)
                last = now
            }
        }
    }

    private fun stopAudioAndLoop() {
        tickJob?.cancel()
        tickJob = null
        player.stop()
        watcher.stop()
    }

    private suspend fun loadBankAndPlay(s: AppSettings) = bankMutex.withLock {
        val id = s.engineId
        if (bank == null || bankId != id) {
            _state.value = _state.value.copy(engineLoading = true, engineError = null)
            val loaded = withContext(Dispatchers.IO) {
                runCatching { library.loadBank(id, player.sampleRate) }
            }
            val b = loaded.getOrElse { e ->
                Log.e(TAG, "Engine load failed", e)
                _state.value = _state.value.copy(engineError = "Couldn't load engine: ${e.message}")
                withContext(Dispatchers.IO) { library.loadBank(dev.runningengine.data.BUILTIN_ENGINE_ID, player.sampleRate) }
            }
            bank = b
            bankId = id
            _state.value = _state.value.copy(engineLoading = false, engineName = b.name, redline = b.redlineRpm)
        }
        if (_state.value.mode != RunMode.IDLE) {
            player.start(bank!!, s.engineConfig())
            player.mixer?.backfireChance = if (s.backfires) 0.35 else 0.0
        }
    }

    // ---- Inputs ---------------------------------------------------------------------------

    fun onLocation(loc: Location) {
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            gpsAccuracy = if (loc.hasAccuracy()) loc.accuracy else null
            if (loc.hasAccuracy() && loc.accuracy > 40f) return
            val prev = lastGoodFix
            val dtFix = if (prev != null) (loc.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1e9 else 0.0
            val speed = when {
                loc.hasSpeed() -> loc.speed.toDouble()
                prev != null && dtFix > 0.2 -> loc.distanceTo(prev) / dtFix
                else -> null
            }
            if (speed != null) gpsSpeed = speed.coerceIn(0.0, 12.0)
            if (prev != null && _state.value.mode == RunMode.RUNNING) {
                val d = loc.distanceTo(prev).toDouble()
                val moving = (speed ?: 0.0) > 0.6
                if (moving && d < 100.0) distance += d
            }
            lastGoodFix = loc
            lastFixAt = now
        }
    }

    // ---- Main loop ------------------------------------------------------------------------

    private fun tick(dt: Double, now: Long) {
        val s = settings.value
        val mode = _state.value.mode
        val speedInput: Double?
        val fresh: Boolean
        val elapsed: Double
        val dist: Double
        val acc: Float?
        synchronized(lock) {
            if (mode == RunMode.TEST_DRIVE) {
                speedInput = testSpeed
                fresh = true
                distance += testSpeed * dt
            } else {
                val age = if (lastFixAt == 0L) Long.MAX_VALUE else now - lastFixAt
                fresh = age < 6000
                speedInput = when {
                    fresh -> gpsSpeed ?: 0.0
                    age < 20_000 -> null // brief dropout (tunnel, trees): hold last speed
                    else -> 0.0
                }
            }
            elapsed = (now - runStartedAt) / 1000.0
            dist = distance
            acc = gpsAccuracy
        }

        val bpm = if (s.useHeartRate) hr.freshBpm() else null
        val e = effortModel.update(dt, speedInput, bpm)
        nitro.update(dt, e)

        // Self-ducking: we never take audio focus, so get quiet when others need to be heard.
        val oa = otherAudio
        val inCall = oa.call || watcher.inCall()
        val duckTarget = when {
            inCall -> 0f
            oa.voicePrompt -> s.promptDuck
            oa.music -> s.musicMix
            else -> 1f
        }
        val rate = if (duckTarget < duck) dt.toFloat() / 0.25f else dt.toFloat() / 1.5f
        duck = if (duckTarget < duck) maxOf(duckTarget, duck - rate) else minOf(duckTarget, duck + rate)

        val m = player.mixer
        if (m != null) {
            m.throttle = e.effort
            m.surge = e.surge
            m.nitroLevel = nitro.level
            m.volume = s.volume * duck
        }

        _state.value = _state.value.copy(
            effort = e,
            rpm = m?.rpm ?: 0.0,
            gear = m?.gear ?: 1,
            upshifts = m?.upshifts ?: 0,
            nitroTank = nitro.tank,
            nitroLevel = nitro.level,
            elapsedSec = elapsed,
            distanceM = dist,
            gpsAccuracy = acc,
            gpsFresh = fresh,
            heartRate = hr.bpm.value,
            hrStatus = hr.status.value,
            otherAudio = oa.copy(call = inCall),
        )
    }

    companion object {
        private const val TAG = "RunController"
        private const val TICK_MS = 100L

        @Volatile private var instance: RunController? = null

        fun get(context: Context): RunController =
            instance ?: synchronized(this) {
                instance ?: RunController(context.applicationContext).also { instance = it }
            }
    }
}
