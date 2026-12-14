package dev.runningengine.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.runningengine.audio.EngineInfo
import dev.runningengine.data.BUILTIN_ENGINE_ID
import dev.runningengine.run.RunController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun EnginesScreen(controller: RunController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by controller.settings.flow.collectAsStateWithLifecycle()
    var engines by remember { mutableStateOf(controller.library.list()) }
    var nitroFiles by remember { mutableStateOf(controller.library.nitroPackFiles()) }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<EngineInfo?>(null) }

    fun refresh() {
        engines = controller.library.list()
        nitroFiles = controller.library.nitroPackFiles()
    }

    fun runImport(block: () -> String) {
        busy = true
        scope.launch {
            val msg = withContext(Dispatchers.IO) { runCatching { block() }.getOrElse { "Import failed: ${it.message}" } }
            busy = false
            refresh()
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) runImport {
            val info = controller.library.importFolder(uri)
            controller.settings.update { it.copy(engineId = info.id) }
            "Imported ${info.name} (${info.detail})"
        }
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runImport {
            val info = controller.library.importSingleFile(uri)
            controller.settings.update { it.copy(engineId = info.id) }
            "Imported ${info.name}"
        }
    }
    val pickNitro = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) runImport {
            val n = controller.library.importNitroFolder(uri)
            "Nitro pack: $n sound${if (n == 1) "" else "s"} imported"
        }
    }

    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Engines", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        for (e in engines) {
            Card(
                Modifier
                    .fillMaxWidth()
                    .clickable { controller.settings.update { it.copy(engineId = e.id) } },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(
                        selected = settings.engineId == e.id,
                        onClick = { controller.settings.update { it.copy(engineId = e.id) } },
                    )
                    Column(Modifier.weight(1f)) {
                        Text(e.name, fontWeight = FontWeight.SemiBold)
                        Text(e.detail, fontSize = 12.sp, color = Color.Gray)
                    }
                    if (!e.builtIn) {
                        IconButton(onClick = { confirmDelete = e }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Delete ${e.name}")
                        }
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { pickFolder.launch(null) }, enabled = !busy, modifier = Modifier.weight(1f)) {
                Text("Import folder")
            }
            OutlinedButton(onClick = { pickFile.launch(arrayOf("audio/*")) }, enabled = !busy, modifier = Modifier.weight(1f)) {
                Text("Single loop")
            }
        }
        if (busy) Text("Importing...", color = Color.Gray)

        Text("Nitro sound pack", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text(
            if (nitroFiles.isEmpty()) "None. Engines without their own nitro sounds use the built-in synth whoosh."
            else "Used by engines without their own nitro sounds: " + nitroFiles.joinToString(", "),
            fontSize = 13.sp, color = Color.Gray,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { pickNitro.launch(null) }, enabled = !busy) { Text("Import nitro folder") }
            if (nitroFiles.isNotEmpty()) {
                TextButton(onClick = { controller.library.clearNitroPack(); refresh() }) { Text("Remove") }
            }
        }

        HelpCard()
    }

    confirmDelete?.let { e ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete ${e.name}?") },
            text = { Text("This removes the app's copy of these sounds. Your original files are not touched.") },
            confirmButton = {
                TextButton(onClick = {
                    controller.library.delete(e.id)
                    if (settings.engineId == e.id) controller.settings.update { it.copy(engineId = BUILTIN_ENGINE_ID) }
                    confirmDelete = null
                    refresh()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun HelpCard() {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Making an engine folder", fontWeight = FontWeight.Bold)
            Text(
                "Put your sounds in one folder and pick it with Import folder. Files are recognised by name " +
                    "(wav, ogg, mp3, m4a, flac...):",
                fontSize = 13.sp,
            )
            val mono = FontFamily.Monospace
            Text(
                "loop_1500.ogg   steady loop recorded at 1500 rpm\n" +
                    "loop_4000.ogg   ...more loops at other rpm (any number)\n" +
                    "loop_7000.ogg\n" +
                    "shift.wav       upshift (gear change / blow-off)\n" +
                    "downshift.wav   downshift blip\n" +
                    "backfire.wav    pops after some upshifts\n" +
                    "nitro_start.wav nitro lit\n" +
                    "nitro_loop.wav  while nitro burns (looped)\n" +
                    "nitro_end.wav   nitro runs out\n" +
                    "shockwave.wav   full-tank nitro",
                fontFamily = mono, fontSize = 11.sp,
            )
            Text(
                "Only loops are required; one loop is enough (it's pitch-shifted). With several loops the app " +
                    "cross-fades between them by rpm, which sounds much more real. Optional engine.json can set " +
                    "\"name\", \"idleRpm\", \"redlineRpm\", \"volume\" and explicit \"layers\": [{\"file\":..., \"rpm\":...}].",
                fontSize = 13.sp, color = Color.Gray,
            )
        }
    }
}
