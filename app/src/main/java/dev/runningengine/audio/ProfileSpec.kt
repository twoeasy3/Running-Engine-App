package dev.runningengine.audio

/** What each special (non-loop) sound in an engine folder is for. */
enum class SoundRole {
    SHIFT_UP, SHIFT_DOWN, BACKFIRE, NITRO_START, NITRO_LOOP, NITRO_END, SHOCKWAVE
}

/** Values that may come from an optional engine.json manifest. */
data class Manifest(
    val name: String? = null,
    val idleRpm: Double? = null,
    val redlineRpm: Double? = null,
    /** RPM a single untagged loop was recorded at. */
    val refRpm: Double? = null,
    val gain: Double? = null,
    val layers: List<Pair<String, Double>> = emptyList(),
    val roles: Map<SoundRole, String> = emptyMap(),
)

/** The resolved plan for building a [SoundBank] from a folder of files. */
data class ProfileSpec(
    val name: String,
    val idleRpm: Double,
    val redlineRpm: Double,
    val layers: List<Pair<String, Double>>,
    val roles: Map<SoundRole, String>,
    val gain: Double,
)

/**
 * Works out which file is which from file names (and an optional manifest).
 *
 * Naming rules (case-insensitive, any audio extension):
 *  - Engine loops: any name containing an RPM number, e.g. `loop_2500.ogg`, `3000rpm.wav`,
 *    `high_6500.mp3`. A single loop without a number is assumed to be at `refRpm` (3500).
 *  - `shift_up` / `upshift` / `shift`: played on every upshift.
 *  - `shift_down` / `downshift` / `blip`: played on downshifts.
 *  - `backfire` / `pop` / `crackle`: sometimes played after upshifts.
 *  - `nitro_start` / `nos_on`, `nitro_loop` / `nitro` / `nos`, `nitro_end` / `nos_off`.
 *  - `shockwave` / `nitro_perfect`: full-tank nitro.
 */
object ProfileRules {
    val audioExtensions = setOf("wav", "ogg", "mp3", "m4a", "aac", "flac", "opus", "3gp", "webm", "mp4")

    private const val NITRO = "(nitro|nos|n2o|boost)"
    private val rolePatterns: List<Pair<SoundRole, Regex>> = listOf(
        SoundRole.SHOCKWAVE to Regex("^(shockwave|shock_?wave|${NITRO}_?(perfect|super|shock|shockwave))"),
        SoundRole.NITRO_START to Regex("^${NITRO}_?(start|on|activate|activation|in|begin)"),
        SoundRole.NITRO_END to Regex("^${NITRO}_?(end|off|stop|out|finish)"),
        SoundRole.NITRO_LOOP to Regex("^${NITRO}(_?(loop|active|sustain|hold|run))?$"),
        SoundRole.SHIFT_DOWN to Regex("^(shift_?down|down_?shift|blip|downchange)"),
        SoundRole.SHIFT_UP to Regex("^(shift_?up|up_?shift|shift|gear|gearchange)"),
        SoundRole.BACKFIRE to Regex("^(backfire|back_?fire|pop|pops|crackle|afterfire)"),
    )
    private val rpmNumber = Regex("(\\d{3,5})")

    fun isAudio(fileName: String): Boolean =
        fileName.substringAfterLast('.', "").lowercase() in audioExtensions

    fun normalizedBase(fileName: String): String =
        fileName.substringBeforeLast('.').lowercase().replace(Regex("[\\s\\-.]+"), "_")

    fun roleOf(fileName: String): SoundRole? {
        val base = normalizedBase(fileName)
        return rolePatterns.firstOrNull { it.second.containsMatchIn(base) }?.first
    }

    fun rpmOf(fileName: String): Double? {
        val base = normalizedBase(fileName)
        return rpmNumber.findAll(base).map { it.value.toDouble() }.firstOrNull { it in 300.0..20000.0 }
    }

    fun resolve(folderName: String, files: List<String>, manifest: Manifest?): ProfileSpec {
        val audio = files.filter { isAudio(it) }.sorted()
        val roles = HashMap<SoundRole, String>()
        val layers = ArrayList<Pair<String, Double>>()
        val untagged = ArrayList<String>()

        for (f in audio) {
            val role = roleOf(f)
            if (role != null) {
                roles.putIfAbsent(role, f)
                continue
            }
            val rpm = rpmOf(f)
            if (rpm != null) layers.add(f to rpm) else untagged.add(f)
        }

        manifest?.roles?.forEach { (role, file) -> if (file in files) roles[role] = file }
        if (manifest != null && manifest.layers.isNotEmpty()) {
            layers.clear()
            layers.addAll(manifest.layers.filter { it.first in files })
        }

        val idleWord = untagged.firstOrNull { normalizedBase(it).startsWith("idle") }
        val idle = manifest?.idleRpm ?: if (layers.isNotEmpty()) (layers.minOf { it.second } * 0.6).coerceIn(600.0, 1200.0) else 900.0
        if (layers.isEmpty() && untagged.isNotEmpty()) {
            val pick = untagged.firstOrNull { it != idleWord } ?: untagged.first()
            layers.add(pick to (manifest?.refRpm ?: 3500.0))
        }
        if (idleWord != null && layers.none { it.first == idleWord }) layers.add(idleWord to idle)

        val maxLayer = layers.maxOfOrNull { it.second } ?: 6000.0
        val redline = manifest?.redlineRpm ?: maxOf(7000.0, maxLayer * 1.1)

        return ProfileSpec(
            name = manifest?.name ?: folderName,
            idleRpm = idle,
            redlineRpm = redline,
            layers = layers.distinctBy { it.first }.sortedBy { it.second },
            roles = roles,
            gain = manifest?.gain ?: 1.0,
        )
    }
}
