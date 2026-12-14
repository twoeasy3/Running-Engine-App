package dev.runningengine.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.runningengine.core.NitroMode
import dev.runningengine.data.Units
import dev.runningengine.hr.HrStatus
import dev.runningengine.run.RunController
import dev.runningengine.run.RunMode
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun RunScreen(controller: RunController, onStartRun: () -> Unit, onStopRun: () -> Unit) {
    val st by controller.state.collectAsStateWithLifecycle()
    val settings by controller.settings.flow.collectAsStateWithLifecycle()
    val units = settings.units

    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Tachometer(
            rpm = st.rpm,
            redline = st.redline,
            gear = st.gear,
            nitroLevel = st.nitroLevel,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1.15f),
        )

        EffortBar(st.effort.effort)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Pace", formatPace(st.effort.speed, units), units.paceLabel(), Modifier.weight(1f))
            StatTile("Distance", formatDistance(st.distanceM, units), units.distanceLabel(), Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Time", formatDuration(st.elapsedSec), "", Modifier.weight(1f))
            StatTile("Heart rate", st.heartRate?.toString() ?: "--", "bpm", Modifier.weight(1f))
        }

        EffortBreakdown(st.effort, units)

        if (settings.nitroMode != NitroMode.OFF) {
            NitroPanel(
                tank = st.nitroTank,
                level = st.nitroLevel,
                manual = settings.nitroMode.manualAllowed,
                enabled = st.mode != RunMode.IDLE,
                onToggle = { controller.toggleNitro() },
            )
        }

        when (st.mode) {
            RunMode.RUNNING -> Button(
                onClick = onStopRun,
                modifier = Modifier.fillMaxWidth().height(56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = RedlineRed, contentColor = Color.White),
            ) { Text("STOP", fontWeight = FontWeight.Bold, fontSize = 18.sp) }

            else -> Button(
                onClick = onStartRun,
                modifier = Modifier.fillMaxWidth().height(56.dp),
            ) { Text("START RUN", fontWeight = FontWeight.Bold, fontSize = 18.sp) }
        }

        if (st.mode != RunMode.RUNNING) {
            TestDriveCard(
                active = st.mode == RunMode.TEST_DRIVE,
                speed = st.testSpeed,
                units = units,
                onToggle = { if (st.mode == RunMode.TEST_DRIVE) controller.stopTestDrive() else controller.startTestDrive() },
                onSpeed = { controller.setTestSpeed(it) },
            )
        }

        StatusLines(st, settings.hrDeviceName)
    }
}

@Composable
private fun Tachometer(rpm: Double, redline: Double, gear: Int, nitroLevel: Int, modifier: Modifier) {
    val needle by animateFloatAsState((rpm / redline).toFloat().coerceIn(0f, 1.02f), tween(90), label = "needle")
    val arcColor = when (nitroLevel) {
        0 -> RaceOrange
        1 -> NitroBlue
        else -> NitroPurple
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val stroke = size.minDimension * 0.06f
            val diameter = size.minDimension * 0.9f
            val topLeft = Offset((size.width - diameter) / 2, (size.height - diameter) / 2 + size.height * 0.04f)
            val arcSize = Size(diameter, diameter)
            val start = 135f
            val sweep = 270f
            val redFrom = 0.86f
            drawArc(GaugeGrey, start, sweep, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            drawArc(RedlineRed.copy(alpha = 0.6f), start + sweep * redFrom, sweep * (1 - redFrom), false, topLeft, arcSize, style = Stroke(stroke))
            drawArc(arcColor, start, sweep * needle.coerceAtMost(1f), false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))

            val c = Offset(topLeft.x + diameter / 2, topLeft.y + diameter / 2)
            val r = diameter / 2
            val ticks = (redline / 1000).toInt()
            for (i in 0..ticks) {
                val a = Math.toRadians((start + sweep * (i * 1000 / redline)).toDouble())
                val p1 = Offset(c.x + (r - stroke * 1.4f) * cos(a).toFloat(), c.y + (r - stroke * 1.4f) * sin(a).toFloat())
                val p2 = Offset(c.x + (r - stroke * 2.4f) * cos(a).toFloat(), c.y + (r - stroke * 2.4f) * sin(a).toFloat())
                drawLine(Color.LightGray, p1, p2, strokeWidth = 4f)
            }
            val na = Math.toRadians((start + sweep * needle).toDouble())
            val tip = Offset(c.x + (r - stroke * 1.2f) * cos(na).toFloat(), c.y + (r - stroke * 1.2f) * sin(na).toFloat())
            drawLine(Color.White, c, tip, strokeWidth = 7f, cap = StrokeCap.Round)
            drawCircle(Color.White, radius = stroke * 0.45f, center = c)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 40.dp)) {
            Text(
                gear.toString(),
                fontSize = if (gear >= 100) 52.sp else 64.sp,
                fontWeight = FontWeight.Black,
                color = if (nitroLevel > 0) arcColor else MaterialTheme.colorScheme.onBackground,
            )
            Text("GEAR", fontSize = 12.sp, color = Color.Gray, letterSpacing = 3.sp)
            Text("${(rpm / 100).roundToInt() * 100} rpm", fontSize = 13.sp, color = Color.Gray)
        }
    }
}

@Composable
private fun EffortBar(effort: Double) {
    val pct = (effort * 100).roundToInt()
    val color = when {
        effort < 0.5 -> Color(0xFF66BB6A)
        effort < 0.75 -> Color(0xFFFFCA28)
        effort < 0.95 -> RaceOrange
        else -> RedlineRed
    }
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("EFFORT", fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
            Text("$pct%", fontWeight = FontWeight.Bold, color = color)
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { (effort / 1.4).toFloat().coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(12.dp),
            color = color,
            trackColor = GaugeGrey,
        )
    }
}

@Composable
private fun StatTile(label: String, value: String, unit: String, modifier: Modifier) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(12.dp)) {
            Text(label, fontSize = 12.sp, color = Color.Gray)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                if (unit.isNotEmpty()) Text(" $unit", fontSize = 12.sp, color = Color.Gray, modifier = Modifier.padding(bottom = 4.dp))
            }
        }
    }
}

@Composable
private fun EffortBreakdown(e: dev.runningengine.core.EffortState, units: Units) {
    fun pct(x: Double) = "${(x * 100).roundToInt()}%"
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("How effort is built", fontSize = 12.sp, color = Color.Gray)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Mini("Pace", pct(e.paceEffort))
                Mini("HR", e.hrEffort?.let { pct(it) } ?: "--")
                Mini("Surge", (if (e.surge >= 0) "+" else "") + pct(e.surge))
                Mini("Reserve", pct(e.reserve))
                Mini("Drift", "x%.2f".format(e.drift))
            }
            Text(
                "Baseline pace ${formatPace(e.baselineSpeed, units)}${units.paceLabel()}",
                fontSize = 11.sp, color = Color.Gray,
            )
        }
    }
}

@Composable
private fun Mini(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontWeight = FontWeight.SemiBold)
        Text(label, fontSize = 11.sp, color = Color.Gray)
    }
}

@Composable
private fun NitroPanel(tank: Double, level: Int, manual: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val active = level > 0
    val color = if (level == 2) NitroPurple else NitroBlue
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    when (level) {
                        2 -> "SHOCKWAVE!"
                        1 -> "NITRO ACTIVE"
                        else -> if (tank >= 0.999) "NITRO FULL - shockwave ready" else "NITRO"
                    },
                    fontWeight = FontWeight.Bold, color = if (active) color else MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { tank.toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(10.dp),
                    color = color,
                    trackColor = GaugeGrey,
                )
            }
            if (manual) {
                Spacer(Modifier.width(12.dp))
                Button(
                    onClick = onToggle,
                    enabled = enabled,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Color.Black),
                    modifier = Modifier.height(56.dp),
                ) { Text(if (active) "CUT" else "NOS", fontWeight = FontWeight.Black, fontSize = 18.sp) }
            }
        }
    }
}

@Composable
private fun TestDriveCard(active: Boolean, speed: Double, units: Units, onToggle: () -> Unit, onSpeed: (Double) -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Test drive", fontWeight = FontWeight.Bold)
                    Text("Hear the engine without running. Drag to fake your speed.", fontSize = 12.sp, color = Color.Gray)
                }
                OutlinedButton(onClick = onToggle) { Text(if (active) "Stop" else "Start") }
            }
            if (active) {
                Slider(
                    value = speed.toFloat(),
                    onValueChange = { onSpeed(it.toDouble()) },
                    valueRange = 0f..6f,
                )
                Text(
                    "${formatPace(speed, units)}${units.paceLabel()}  (${"%.1f".format(speed * 3.6)} km/h)",
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun StatusLines(st: dev.runningengine.run.RunUiState, hrName: String?) {
    val lines = buildList {
        add("Engine: ${if (st.engineLoading) "loading..." else st.engineName.ifEmpty { "-" }}")
        st.engineError?.let { add(it) }
        if (st.mode == RunMode.RUNNING) {
            add(
                if (st.gpsFresh) "GPS: ok" + (st.gpsAccuracy?.let { " (±${it.roundToInt()} m)" } ?: "")
                else "GPS: waiting for signal..."
            )
        }
        if (hrName != null) {
            add(
                "HR sensor $hrName: " + when (st.hrStatus) {
                    HrStatus.CONNECTED -> "connected"
                    HrStatus.CONNECTING -> "connecting"
                    HrStatus.RECONNECTING -> "reconnecting"
                    HrStatus.NO_PERMISSION -> "needs Bluetooth permission"
                    HrStatus.NO_BLUETOOTH -> "Bluetooth is off"
                    HrStatus.SCANNING -> "scanning"
                    HrStatus.OFF -> "off"
                }
            )
        }
        val oa = st.otherAudio
        when {
            oa.call -> add("Call in progress: engine muted")
            oa.voicePrompt -> add("Voice prompt playing: engine ducked")
            oa.music -> add("Music playing: engine mixed under it")
        }
    }
    Column {
        for (l in lines) Text(l, fontSize = 12.sp, color = Color.Gray)
    }
}
