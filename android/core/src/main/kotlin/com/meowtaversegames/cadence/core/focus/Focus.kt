package com.meowtaversegames.cadence.core.focus

import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.random.Random

/** SDK/REST-independent values. Timestamp inputs are epoch milliseconds, rounded down by adapters. */
sealed interface FocusValue {
    data class Text(val value: String) : FocusValue
    data class Number(val raw: String) : FocusValue
    /** Map to FieldValue.serverTimestamp() or REST REQUEST_TIME, not a client timestamp. */
    data object ServerTime : FocusValue
    /** Null, booleans, arrays and objects are invalid field values; never coerce them. */
    data object Invalid : FocusValue
}

typealias FocusFields = Map<String, FocusValue>

enum class FocusState { NONE, RUNNING, PAUSED, UNCLEAN }

data class FocusAssessment(
    val valid: Boolean,
    val state: FocusState,
    val endsAt: Long? = null,
    val pausedRemainingMs: Long? = null,
    val pausedActiveMs: Long? = null,
    val blocked: Boolean = false,
    /** Earliest future manual boundary. Caller combines this with timetable boundaries. */
    val nextBoundary: Long? = null,
)

sealed interface FocusOperation {
    data class Start(val phase: String, val minutes: Int, val sessionId: String) : FocusOperation
    data object Pause : FocusOperation
    data object Resume : FocusOperation
    data object End : FocusOperation
    data object Clean : FocusOperation
    data class Toggle(val newSessionId: String) : FocusOperation
}

data class FocusRecord(val sessionId: String, val fields: FocusFields)

sealed interface FocusResult {
    data class Applied(val current: FocusFields, val record: FocusRecord?) : FocusResult
    data class Rejected(val reason: String) : FocusResult
}

object Focus {
    private const val MAX_MS = 14_400_000L
    private const val PAUSE_LIMIT = 43_200_000L
    private val base = setOf("schemaVersion", "rev", "phase", "source", "updatedAt")
    private val segment = setOf("status", "sessionId", "plannedMinutes", "startedAt",
        "runningSince", "remainingMs", "activeMs")
    private val sources = setOf("ios", "android", "windows", "api")
    private val idPattern = Regex("[A-Za-z0-9][A-Za-z0-9_-]{7,63}")
    private val utc = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

    fun validSessionId(id: String): Boolean = idPattern.matches(id)

    /** Random source is injectable; default randomness is sufficient for collision-resistant IDs. */
    fun newSessionId(epochMs: Long, random: Random = Random.Default): String {
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
        return utc.format(Instant.ofEpochMilli(epochMs)) + "-" +
            (1..12).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
    }

    private fun FocusFields.text(key: String) = (get(key) as? FocusValue.Text)?.value
    private fun FocusFields.number(key: String): Long? = try {
        (get(key) as? FocusValue.Number)?.raw?.let { BigDecimal(it).longValueExact() }
    } catch (_: NumberFormatException) { null } catch (_: ArithmeticException) { null }
    private fun FocusFields.n(key: String) = requireNotNull(number(key))
    private fun num(value: Long) = FocusValue.Number(value.toString())
    private fun txt(value: String) = FocusValue.Text(value)
    private fun add(a: Long, b: Long) = Math.addExact(a, b)
    private fun sub(a: Long, b: Long) = Math.subtractExact(a, b)

    /** Validates shape and field ranges, not historical transitions (which require the prior snapshot). */
    fun validDocument(d: FocusFields?): Boolean {
        if (d == null) return true
        val phase = d.text("phase")
        val status = d.text("status")
        val required = base + if (phase == "none") emptySet() else
            segment + if (status == "paused") setOf("pausedAt") else emptySet()
        return d.keys.containsAll(required) && (d.keys - required - "releasedAt").isEmpty() &&
            d.number("schemaVersion") == 1L && (d.number("rev") ?: 0) >= 1 &&
            phase in setOf("none", "focus", "break") && d.text("source") in sources &&
            d.number("updatedAt") != null &&
            (!d.containsKey("releasedAt") || d.number("releasedAt") != null) &&
            (phase == "none" || (
                status in setOf("running", "paused") &&
                d.text("sessionId")?.let(::validSessionId) == true &&
                d.number("plannedMinutes") in 1L..240L &&
                d.number("remainingMs") in 0L..MAX_MS && d.number("activeMs") in 0L..MAX_MS &&
                d.number("startedAt") != null && d.number("runningSince") != null &&
                (status != "paused" || d.number("pausedAt") != null)))
    }

    fun assess(d: FocusFields?, now: Long): FocusAssessment {
        val invalid = FocusAssessment(false, FocusState.NONE)
        if (!validDocument(d)) return invalid
        if (d == null) return FocusAssessment(true, FocusState.NONE)
        return try {
            val hasSession = d.text("phase") != "none"
            val ends = if (hasSession) add(d.n("runningSince"), d.n("remainingMs")) else null
            val elapsed = if (hasSession && d.text("status") == "paused")
                sub(d.n("pausedAt"), d.n("runningSince")) else null
            val remaining = elapsed?.let { sub(d.n("remainingMs"), it) }
            val active = elapsed?.let { add(d.n("activeMs"), it) }
            val state = when {
                !hasSession -> FocusState.NONE
                elapsed != null -> if (remaining!! <= 0 || sub(now, d.n("pausedAt")) > PAUSE_LIMIT)
                    FocusState.UNCLEAN else FocusState.PAUSED
                now >= ends!! -> FocusState.UNCLEAN
                else -> FocusState.RUNNING
            }
            val graceEnd = d.number("releasedAt")?.let { add(it, 60_000) }
            val blocked = (d.text("phase") == "focus" && state == FocusState.RUNNING &&
                sub(ends!!, now) <= 14_460_000) || (graceEnd != null && now < graceEnd)
            val blockStart = if (d.text("phase") == "focus" && state == FocusState.RUNNING && !blocked)
                sub(ends!!, 14_460_000).takeIf { it > now } else null
            val next = listOfNotNull(blockStart, ends?.takeIf { state == FocusState.RUNNING && it > now },
                graceEnd?.takeIf { it > now }).minOrNull()
            FocusAssessment(true, state, ends, remaining, active, blocked, next)
        } catch (_: ArithmeticException) { invalid }
    }

    /**
     * Uses the writer clock for decisions/estimates; timestamps in the write remain ServerTime.
     * Retry, existing-record lookup and transaction orchestration belong to the application.
     */
    fun apply(d: FocusFields?, now: Long, source: String, operation: FocusOperation): FocusResult {
        val a = assess(d, now)
        if (!a.valid) return FocusResult.Rejected("invalid_document")
        if (source !in sources) return FocusResult.Rejected("invalid_source")
        val op = if (operation is FocusOperation.Toggle) when (a.state) {
            FocusState.NONE, FocusState.UNCLEAN -> FocusOperation.Start("focus", 25, operation.newSessionId)
            FocusState.RUNNING -> FocusOperation.Pause
            FocusState.PAUSED -> FocusOperation.Resume
        } else operation
        if (op is FocusOperation.Start && (op.phase !in setOf("focus", "break") ||
                op.minutes !in 1..240 || !validSessionId(op.sessionId) ||
                (d?.text("phase") != "none" && d?.text("sessionId") == op.sessionId)))
            return FocusResult.Rejected("invalid_start")
        if ((op == FocusOperation.Pause && a.state != FocusState.RUNNING) ||
            (op == FocusOperation.Resume && a.state != FocusState.PAUSED) ||
            (op == FocusOperation.End && a.state == FocusState.NONE) ||
            (op == FocusOperation.Clean && a.state != FocusState.UNCLEAN))
            return FocusResult.Rejected("not_applicable")
        return try {
            val next = mutableMapOf<String, FocusValue>(
                "schemaVersion" to num(1), "rev" to num(add(d?.n("rev") ?: 0, 1)),
                "phase" to txt("none"), "source" to txt(source), "updatedAt" to FocusValue.ServerTime)
            val leaves = op is FocusOperation.Start || op == FocusOperation.End || op == FocusOperation.Clean
            val record = if (leaves && a.state != FocusState.NONE) {
                val old = requireNotNull(d)
                val completed = (old.text("status") == "running" && a.state == FocusState.UNCLEAN) ||
                    (a.pausedRemainingMs != null && a.pausedRemainingMs <= 0)
                val ended = when {
                    completed -> num(requireNotNull(a.endsAt))
                    old.text("status") == "paused" -> num(old.n("pausedAt"))
                    else -> FocusValue.ServerTime
                }
                val active = when {
                    completed -> add(old.n("activeMs"), old.n("remainingMs"))
                    a.pausedActiveMs != null -> a.pausedActiveMs
                    else -> add(old.n("activeMs"), sub(now, old.n("runningSince")).coerceIn(0, old.n("remainingMs")))
                }
                FocusRecord(requireNotNull(old.text("sessionId")), mapOf(
                    "schemaVersion" to num(1), "phase" to old.getValue("phase"),
                    "plannedMinutes" to old.getValue("plannedMinutes"), "startedAt" to old.getValue("startedAt"),
                    "endedAt" to ended, "activeMs" to num(active),
                    "outcome" to txt(if (completed) "completed" else "stopped")))
            } else null
            when (op) {
                is FocusOperation.Start -> next.putAll(mapOf(
                    "phase" to txt(op.phase), "status" to txt("running"), "sessionId" to txt(op.sessionId),
                    "plannedMinutes" to num(op.minutes.toLong()), "startedAt" to FocusValue.ServerTime,
                    "runningSince" to FocusValue.ServerTime, "remainingMs" to num(op.minutes * 60_000L),
                    "activeMs" to num(0)))
                FocusOperation.Pause, FocusOperation.Resume -> {
                    next.putAll(requireNotNull(d).filterKeys { it !in base && it != "releasedAt" && it != "pausedAt" })
                    next["phase"] = d.getValue("phase")
                    if (op == FocusOperation.Pause) {
                        next["status"] = txt("paused")
                        next["pausedAt"] = FocusValue.ServerTime
                    } else {
                        next["status"] = txt("running")
                        next["runningSince"] = FocusValue.ServerTime
                        next["remainingMs"] = num(requireNotNull(a.pausedRemainingMs))
                        next["activeMs"] = num(requireNotNull(a.pausedActiveMs))
                    }
                }
                else -> Unit
            }
            if (d?.text("phase") == "focus" && a.state == FocusState.RUNNING)
                next["releasedAt"] = FocusValue.ServerTime
            FocusResult.Applied(next.toMap(), record)
        } catch (_: ArithmeticException) { FocusResult.Rejected("numeric_overflow") }
    }
}
