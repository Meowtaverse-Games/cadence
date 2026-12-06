package com.meowtaversegames.cadence

import android.content.Context
import android.util.AtomicFile
import com.meowtaversegames.cadence.core.Timetable
import com.meowtaversegames.cadence.core.TimetableParser
import com.meowtaversegames.cadence.core.TimetableValue
import java.io.File
import java.time.Instant
import java.util.concurrent.Executors

class LocalStore(context: Context) {
    private val directory = context.filesDir
    val homeTheme = HomeThemeStore({ read("home-theme.json") },
        { write("home-theme.json", it) }, { log("home_theme_read_failed") })
    val widgets = WidgetStore({ read("widgets.json") }, { write("widgets.json", it) },
        { log("widgets_read_failed") })
    val categories = CategoryStore({ read("categories.json") }, { write("categories.json", it) },
        { log("categories_read_failed") })
    val appLimits = AppLimitStore({ read("app-limits.json") }, { write("app-limits.json", it) },
        { log("app_limits_read_failed") })
    val appLimitSession = AppLimitSessionStore({ read("app-limit-session.json") }, { write("app-limit-session.json", it) },
        { log("app_limit_session_read_failed") })
    fun readAppLimitDelivery(): AppLimitDelivery? = try {
        read("app-limit-delivery.json")?.let(AppLimitDeliveryJson::decode)
    } catch (_: Exception) { log("app_limit_delivery_read_failed"); null }
    fun saveAppLimitDelivery(value: AppLimitDelivery?) = write("app-limit-delivery.json", AppLimitDeliveryJson.encode(value))
    val focus = FocusCache({ read("focus-current.json") }, { write("focus-current.json", it) }, ::log)
    private val timetable = LastGoodValue<CachedTimetable>()
    private val targets = LastGoodValue<Set<String>>()

    fun readTimetable(): ReadValue<CachedTimetable> = timetable.read {
        val text = read("timetable.json")
        if (text == null) CachedTimetable(null) else {
            val content = TimetableJson.decode(text)
            CachedTimetable(requireNotNull(TimetableParser.parse(content).timetable), content)
        }
    }

    fun readTargets(): ReadValue<Set<String>> = targets.read {
        val text = read("targets.json")
        if (text == null) emptySet() else {
            val array = TimetableJson.decode(text) as TimetableValue.ArrayValue
            array.values.map { (it as TimetableValue.StringValue).value.also { name ->
                require(name.isNotBlank() && name.none { char -> char.isWhitespace() })
            } }.toSet()
        }
    }

    fun saveTargets(packages: Set<String>) = write("targets.json", TimetableJson.encode(
        TimetableValue.ArrayValue(packages.sorted().map { TimetableValue.StringValue(it) }),
    ))

    /** An unreadable file is never treated as a missing file when saving. */
    @Synchronized
    fun readFavorites(): ReadValue<List<String>> = try {
        val text = read("favorites.json")
        val ids = if (text == null) emptyList() else {
            val array = TimetableJson.decode(text) as TimetableValue.ArrayValue
            array.values.map { (it as TimetableValue.StringValue).value.also { id ->
                require(id.isNotBlank() && '/' in id && id.none(Char::isWhitespace))
            } }.also { require(it.distinct().size == it.size) }
        }
        ReadValue(ids, false)
    } catch (_: Exception) {
        log("favorites_read_failed")
        ReadValue(emptyList(), true)
    }

    // Preserve every saved ID, including temporarily unavailable components.
    @Synchronized
    fun saveFavorites(ids: List<String>) {
        check(!readFavorites().failed) { "Unreadable favorites must be preserved" }
        require(ids.distinct().size == ids.size)
        require(ids.all { it.isNotBlank() && '/' in it && it.none(Char::isWhitespace) })
        write("favorites.json", TimetableJson.encode(
            TimetableValue.ArrayValue(ids.map { TimetableValue.StringValue(it) }),
        ))
    }

    fun saveTimetable(value: TimetableValue) {
        require(TimetableParser.parse(value).valid)
        write("timetable.json", TimetableJson.encode(value))
    }

    fun readLastSync(): Instant? = try {
        read("last-sync.txt")?.let(Instant::parse)
    } catch (_: Exception) { null }

    fun saveLastSync(value: Instant) = write("last-sync.txt", value.toString())

    private fun read(name: String): String? {
        val file = AtomicFile(File(directory, name))
        // AtomicFile may recover a backup even when its base file is missing.
        if (!file.baseFile.exists() && !File(directory, "$name.bak").exists()) return null
        return file.openRead().bufferedReader().use { it.readText() }
    }

    private fun write(name: String, text: String) {
        val file = AtomicFile(File(directory, name))
        atomicTextWrite(text, file::startWrite, file::finishWrite, file::failWrite)
    }

    /** Only callers' fixed event names, permission flags and blocked package names are recorded. */
    fun log(event: String) {
        val entry = "${Instant.now()} $event"
        logWriter.execute { appendLog(entry) }
    }

    private fun appendLog(entry: String) {
        try {
            val file = File(directory, "blocking.log")
            val previous = if (file.exists()) file.readLines().takeLast(499) else emptyList()
            write("blocking.log", (previous + entry).joinToString("\n", postfix = "\n"))
        } catch (_: Exception) {
            // Logging must never prevent enforcement. No external logging or crash payloads.
        }
    }

    companion object {
        // Process-wide ordering, including across service restarts. Only this executor writes logs.
        private val logWriter = Executors.newSingleThreadExecutor { task -> Thread(task, "cadence-log") }
    }
}
data class CachedTimetable(val timetable: Timetable?, val content: TimetableValue? = null)
