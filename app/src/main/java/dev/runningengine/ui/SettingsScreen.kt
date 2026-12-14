package dev.runningengine.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.runningengine.core.NitroMode
import dev.runningengine.data.AppSettings
import dev.runningengine.data.Units
import dev.runningengine.hr.HrStatus
import dev.runningengine.run.RunController
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(controller: RunController, requestBluetooth: (() -> Unit) -> Unit) {
    val s by controller.settings.flow.collectAsStateWithLifecycle()
    val hrStatus by controller.hr.status.collectAsStateWithLifecycle()
    val hrBpm by controller.hr.bpm.collectAsStateWithLifecycle()
    val found by controller.hr.found.collectAsStateWithLifecycle()
    fun update(f: (AppSettings) -> AppSettings) = controller.settings.update(f)

    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Settings", fontSize = 22.sp, fontWeight = FontWeight.Bold)

        Section("Your running") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = s.units == Units.METRIC, onClick = { update { it.copy(units = Units.METRIC) } }, label = { Text("km") })
                FilterChip(selected = s.units == Units.IMPERIAL, onClick = { update { it.copy(units = Units.IMPERIAL) } }, label = { Text("miles") })
            }
            PaceField("Easy pace (chatty, all-day)", s.easyPaceSecPerKm, s.units) { v -> update { it.copy(easyPaceSecPerKm = v) } }
            PaceField("Threshold pace (~1 hour race pace)", s.thresholdPaceSecPerKm, s.units) { v -> update { it.copy(thresholdPaceSecPerKm = v) } }
            Hint("Effort is relative to these two paces. Easy ≈ 45%, threshold ≈ 80%, flat-out 100%+.")
            SwitchRow("Fatigue", "Same pace counts as harder later in the run, and hard surges drain a reserve.", s.fatigueEnabled) { v ->
                update { it.copy(fatigueEnabled = v) }
            }
            if (s.fatigueEnabled) {
                LabeledSlider("Fatigue drift per hour", "+${(s.driftPerHour * 100).roundToInt()}%", s.driftPerHour.toFloat(), 0f..0.3f) { v ->
                    update { it.copy(driftPerHour = v.toDouble()) }
                }
            }
            LabeledSlider("Surge sensitivity", "x%.1f".format(s.surgeSensitivity), s.surgeSensitivity.toFloat(), 0f..3f) { v ->
                update { it.copy(surgeSensitivity = v.toDouble()) }
            }
            Hint("How much speeding up relative to your recent pace revs the engine.")
        }

        Section("Heart rate (optional)") {
            SwitchRow("Use heart rate", "Blend HR into effort when a sensor is connected.", s.useHeartRate) { v -> update { it.copy(useHeartRate = v) } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IntField("Resting HR", s.restingHr, Modifier.weight(1f)) { v -> update { it.copy(restingHr = v) } }
                IntField("Max HR", s.maxHr, Modifier.weight(1f)) { v -> update { it.copy(maxHr = v) } }
            }
            LabeledSlider("HR vs pace weight", "${(s.hrWeight * 100).roundToInt()}% HR", s.hrWeight.toFloat(), 0f..1f) { v ->
                update { it.copy(hrWeight = v.toDouble()) }
            }
            Text(
                "Sensor: " + (s.hrDeviceName ?: "none") +
                    (if (hrStatus == HrStatus.CONNECTED) " · ${hrBpm ?: "--"} bpm" else " · ${hrStatus.name.lowercase().replace('_', ' ')}"),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { requestBluetooth { controller.hr.startScan() } }) {
                    Text(if (hrStatus == HrStatus.SCANNING) "Scanning..." else "Find sensors")
                }
                if (s.hrDeviceAddress != null) {
                    TextButton(onClick = {
                        controller.hr.disconnect()
                        update { it.copy(hrDeviceAddress = null, hrDeviceName = null) }
                    }) { Text("Forget") }
                }
            }
            for (d in found) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            update { it.copy(hrDeviceAddress = d.address, hrDeviceName = d.name) }
                            requestBluetooth { controller.hr.connect(d.address) }
                        }
                        .padding(vertical = 6.dp),
                ) {
                    Text(d.name, Modifier.weight(1f))
                    Text("${d.rssi} dBm", color = Color.Gray)
                }
            }
            Hint(
                "Uses the standard Bluetooth heart-rate service: chest straps (HRM-Pro/HRM-Dual/Polar, which allow " +
                    "a second connection alongside your watch) or a watch with \"Broadcast Heart Rate\" on."
            )
        }

        Section("Engine & gears") {
            LabeledSlider("Upshift at steady pace every", "${s.gearSeconds.roundToInt()} s", s.gearSeconds.toFloat(), 15f..180f) { v ->
                update { it.copy(gearSeconds = (v / 5f).roundToInt() * 5.0) }
            }
            Hint("Gears never run out. Holding a pace climbs one gear about this often (a bit sooner when working harder).")
            LabeledSlider("Surge shift boost", "x%.1f".format(s.surgeShiftBoost), s.surgeShiftBoost.toFloat(), 0f..3f) { v ->
                update { it.copy(surgeShiftBoost = v.toDouble()) }
            }
            Hint("Speeding up and nitro rip through gears quickly. Slowing down takes at most two downshifts; stopping resets to 1st.")
            SwitchRow("Backfires", "Exhaust pops after some upshifts.", s.backfires) { v -> update { it.copy(backfires = v) } }
        }

        Section("Nitro") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (m in NitroMode.entries) {
                    FilterChip(
                        selected = s.nitroMode == m,
                        onClick = { update { it.copy(nitroMode = m) } },
                        label = {
                            Text(
                                when (m) {
                                    NitroMode.OFF -> "Off"
                                    NitroMode.MANUAL -> "Button"
                                    NitroMode.AUTO -> "Auto"
                                    NitroMode.BOTH -> "Both"
                                }
                            )
                        },
                    )
                }
            }
            Hint("Auto lights nitro when you surge clearly above your recent pace for ~2 s. Lighting a full tank gives a Shockwave.")
            LabeledSlider("Tank fills in", "${s.nitroFillMinutes.roundToInt()} min", s.nitroFillMinutes.toFloat(), 1f..15f) { v ->
                update { it.copy(nitroFillMinutes = v.roundToInt().toDouble()) }
            }
            LabeledSlider("Full tank lasts", "${s.nitroBurnSeconds.roundToInt()} s", s.nitroBurnSeconds.toFloat(), 5f..60f) { v ->
                update { it.copy(nitroBurnSeconds = v.roundToInt().toDouble()) }
            }
        }

        Section("Sound") {
            LabeledSlider("Engine volume", "${(s.volume * 100).roundToInt()}%", s.volume, 0f..1f) { v -> update { it.copy(volume = v) } }
            LabeledSlider("While music plays", "${(s.musicMix * 100).roundToInt()}%", s.musicMix, 0f..1f) { v -> update { it.copy(musicMix = v) } }
            LabeledSlider("During voice prompts / alerts", "${(s.promptDuck * 100).roundToInt()}%", s.promptDuck, 0f..1f) { v ->
                update { it.copy(promptDuck = v) }
            }
            Hint(
                "The engine never takes audio focus, so it never pauses your music or blocks a coach / Garmin Connect " +
                    "voice prompt. It turns itself down instead, and goes silent during calls. It also doesn't touch " +
                    "media buttons, so your watch's music controls still go to your music app."
            )
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 17.sp, color = MaterialTheme.colorScheme.primary)
            HorizontalDivider()
            content()
        }
    }
}

@Composable
private fun Hint(text: String) = Text(text, fontSize = 12.sp, color = Color.Gray)

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(subtitle, fontSize = 12.sp, color = Color.Gray)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column {
        Row {
            Text(label, Modifier.weight(1f))
            Text(valueText, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun PaceField(label: String, secPerKm: Double, units: Units, onChange: (Double) -> Unit) {
    val shown = formatMinSec(units.fromSecPerKm(secPerKm))
    var text by remember(units) { mutableStateOf(shown) }
    val parsed = parseMinSec(text)
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            parseMinSec(it)?.takeIf { s -> s in 120.0..1200.0 }?.let { s -> onChange(units.toSecPerKm(s)) }
        },
        label = { Text("$label (m:ss ${units.paceLabel()})") },
        isError = parsed == null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun IntField(label: String, value: Int, modifier: Modifier, onChange: (Int) -> Unit) {
    var text by remember { mutableStateOf(value.toString()) }
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            it.toIntOrNull()?.takeIf { v -> v in 30..240 }?.let(onChange)
        },
        label = { Text(label) },
        isError = text.toIntOrNull()?.let { it !in 30..240 } ?: true,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}
