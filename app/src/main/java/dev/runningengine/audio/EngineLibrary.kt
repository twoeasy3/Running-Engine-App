package dev.runningengine.audio

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import dev.runningengine.data.BUILTIN_ENGINE_ID
import org.json.JSONObject
import java.io.File
import java.io.IOException

data class EngineInfo(
    val id: String,
    val name: String,
    val builtIn: Boolean,
    val detail: String,
)

/**
 * Stores user-supplied engine sound folders in app storage and turns them into [SoundBank]s.
 *
 * Layout: files/engines/<id>/<audio files + optional engine.json>
 *         files/nitro/<nitro_start, nitro_loop, nitro_end, shockwave>  (shared nitro pack)
 */
class EngineLibrary(private val context: Context) {
    private val enginesDir = File(context.filesDir, "engines").apply { mkdirs() }
    private val nitroDir = File(context.filesDir, "nitro")

    fun list(): List<EngineInfo> {
        val user = enginesDir.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.map { dir ->
            val spec = specFor(dir)
            val extras = buildList {
                if (spec.roles.containsKey(SoundRole.SHIFT_UP)) add("shift")
                if (spec.roles.containsKey(SoundRole.BACKFIRE)) add("backfire")
                if (spec.roles.keys.any { it.name.startsWith("NITRO") || it == SoundRole.SHOCKWAVE }) add("nitro")
            }
            val detail = "${spec.layers.size} loop${if (spec.layers.size == 1) "" else "s"}" +
                (if (extras.isEmpty()) "" else " · " + extras.joinToString(" · ")) +
                " · redline ${spec.redlineRpm.toInt()}"
            EngineInfo(dir.name, spec.name, false, detail)
        } ?: emptyList()
        return listOf(EngineInfo(BUILTIN_ENGINE_ID, "Built-in synth V8", true, "Synthesized placeholder")) + user
    }

    fun nitroPackFiles(): List<String> =
        nitroDir.listFiles()?.map { it.name }?.filter { ProfileRules.isAudio(it) }?.sorted() ?: emptyList()

    private fun specFor(dir: File): ProfileSpec {
        val files = dir.listFiles()?.map { it.name } ?: emptyList()
        val manifest = File(dir, "engine.json").takeIf { it.exists() }?.let { parseManifest(it) }
        return ProfileRules.resolve(dir.name, files, manifest)
    }

    /** Copy an engine folder picked with the system file picker into app storage. */
    fun importFolder(tree: Uri): EngineInfo {
        val root = DocumentFile.fromTreeUri(context, tree) ?: throw IOException("Can't open folder")
        val baseName = sanitize(root.name ?: "engine")
        val dir = uniqueDir(enginesDir, baseName)
        val copied = copyAudioFrom(root, dir, includeManifest = true)
        if (copied == 0) {
            dir.deleteRecursively()
            throw IOException("No audio files found in that folder")
        }
        val spec = specFor(dir)
        if (spec.layers.isEmpty()) {
            dir.deleteRecursively()
            throw IOException("No engine loop found. Name loops like loop_3000.ogg (RPM in the name).")
        }
        return list().first { it.id == dir.name }
    }

    /** Import a single looping recording as a one-layer engine. */
    fun importSingleFile(uri: Uri): EngineInfo {
        val name = displayName(uri) ?: "engine.ogg"
        if (!ProfileRules.isAudio(name)) throw IOException("$name is not a supported audio file")
        val dir = uniqueDir(enginesDir, sanitize(name.substringBeforeLast('.')))
        val target = File(dir, sanitize(name))
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { input.copyTo(it) }
        } ?: throw IOException("Can't read $name")
        return list().first { it.id == dir.name }
    }

    /** Replace the shared nitro pack with the audio files in a picked folder. */
    fun importNitroFolder(tree: Uri): Int {
        val root = DocumentFile.fromTreeUri(context, tree) ?: throw IOException("Can't open folder")
        nitroDir.deleteRecursively()
        nitroDir.mkdirs()
        val n = copyAudioFrom(root, nitroDir, includeManifest = false)
        if (n == 0) throw IOException("No audio files found in that folder")
        return n
    }

    fun clearNitroPack() {
        nitroDir.deleteRecursively()
    }

    fun delete(id: String) {
        if (id == BUILTIN_ENGINE_ID) return
        val dir = File(enginesDir, id)
        if (dir.canonicalPath.startsWith(enginesDir.canonicalPath + File.separator)) dir.deleteRecursively()
    }

    /** Decode an engine. Nitro sounds fall back to the nitro pack, then to synthesized ones. */
    fun loadBank(id: String, sampleRate: Int): SoundBank {
        val builtIn = lazy { Synth.builtInBank(sampleRate) }
        val bank = if (id == BUILTIN_ENGINE_ID || !File(enginesDir, id).isDirectory) {
            builtIn.value
        } else {
            loadDir(File(enginesDir, id), sampleRate)
        }
        val pack = loadNitroPack(sampleRate, bank)
        val synthNitro = if (id == BUILTIN_ENGINE_ID) null else Synth.nitroBank(sampleRate, bank)
        return bank.withNitroFallback(pack).withNitroFallback(synthNitro)
    }

    private fun loadDir(dir: File, sr: Int): SoundBank {
        val spec = specFor(dir)
        if (spec.layers.isEmpty()) throw IOException("${spec.name}: no engine loops")
        fun clip(file: String?, loop: Boolean = false): Clip? {
            if (file == null) return null
            val raw = AudioDecoder.decodeMono(File(dir, file), sr)
            val pcm = if (loop && raw.size > sr / 3) ClipTools.makeLoopable(raw, sr, 0.03) else raw
            return Clip(pcm)
        }
        val layers = spec.layers.map { (file, rpm) -> EngineLayer(rpm, clip(file, loop = true)!!) }
        return SoundBank(
            name = spec.name,
            idleRpm = spec.idleRpm,
            redlineRpm = spec.redlineRpm,
            layers = layers,
            shiftUp = clip(spec.roles[SoundRole.SHIFT_UP]),
            shiftDown = clip(spec.roles[SoundRole.SHIFT_DOWN]),
            backfire = clip(spec.roles[SoundRole.BACKFIRE]),
            nitroStart = clip(spec.roles[SoundRole.NITRO_START]),
            nitroLoop = clip(spec.roles[SoundRole.NITRO_LOOP], loop = true),
            nitroEnd = clip(spec.roles[SoundRole.NITRO_END]),
            shockwave = clip(spec.roles[SoundRole.SHOCKWAVE]),
            gain = spec.gain.toFloat(),
        )
    }

    private fun loadNitroPack(sr: Int, base: SoundBank): SoundBank? {
        val files = nitroPackFiles()
        if (files.isEmpty()) return null
        val roles = HashMap<SoundRole, String>()
        for (f in files) ProfileRules.roleOf(f)?.let { roles.putIfAbsent(it, f) }
        fun clip(role: SoundRole, loop: Boolean = false): Clip? = roles[role]?.let {
            runCatching {
                val raw = AudioDecoder.decodeMono(File(nitroDir, it), sr)
                Clip(if (loop && raw.size > sr / 3) ClipTools.makeLoopable(raw, sr, 0.04) else raw)
            }.getOrNull()
        }
        return SoundBank(
            "nitro pack", base.idleRpm, base.redlineRpm, base.layers,
            nitroStart = clip(SoundRole.NITRO_START),
            nitroLoop = clip(SoundRole.NITRO_LOOP, loop = true),
            nitroEnd = clip(SoundRole.NITRO_END),
            shockwave = clip(SoundRole.SHOCKWAVE),
        )
    }

    private fun copyAudioFrom(root: DocumentFile, dest: File, includeManifest: Boolean): Int {
        var count = 0
        for (f in root.listFiles()) {
            if (!f.isFile) continue
            val name = f.name ?: continue
            val isManifest = includeManifest && name.equals("engine.json", ignoreCase = true)
            if (!ProfileRules.isAudio(name) && !isManifest) continue
            val target = File(dest, if (isManifest) "engine.json" else sanitize(name))
            context.contentResolver.openInputStream(f.uri)?.use { input ->
                target.outputStream().use { input.copyTo(it) }
            }
            if (!isManifest) count++
        }
        return count
    }

    private fun displayName(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    private fun uniqueDir(parent: File, base: String): File {
        var dir = File(parent, base)
        var i = 2
        while (dir.exists()) dir = File(parent, "$base-${i++}")
        dir.mkdirs()
        return dir
    }

    private fun sanitize(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._ \\-]"), "_").trim().trimStart('.').ifEmpty { "file" }.take(80)

    companion object {
        private val roleKeys = mapOf(
            "shiftUp" to SoundRole.SHIFT_UP,
            "shiftDown" to SoundRole.SHIFT_DOWN,
            "backfire" to SoundRole.BACKFIRE,
            "nitroStart" to SoundRole.NITRO_START,
            "nitroLoop" to SoundRole.NITRO_LOOP,
            "nitroEnd" to SoundRole.NITRO_END,
            "shockwave" to SoundRole.SHOCKWAVE,
        )

        fun parseManifest(file: File): Manifest? = runCatching {
            val o = JSONObject(file.readText())
            fun num(key: String): Double? = if (o.has(key)) o.optDouble(key).takeIf { !it.isNaN() } else null
            val layers = ArrayList<Pair<String, Double>>()
            o.optJSONArray("layers")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val l = arr.optJSONObject(i) ?: continue
                    val f = l.optString("file")
                    val rpm = l.optDouble("rpm")
                    if (f.isNotEmpty() && !rpm.isNaN()) layers.add(f to rpm)
                }
            }
            val roles = HashMap<SoundRole, String>()
            for ((k, role) in roleKeys) {
                val v = o.optString(k)
                if (v.isNotEmpty()) roles[role] = v
            }
            Manifest(
                name = o.optString("name").ifEmpty { null },
                idleRpm = num("idleRpm"),
                redlineRpm = num("redlineRpm"),
                refRpm = num("refRpm"),
                gain = num("volume") ?: num("gain"),
                layers = layers,
                roles = roles,
            )
        }.getOrNull()
    }
}
