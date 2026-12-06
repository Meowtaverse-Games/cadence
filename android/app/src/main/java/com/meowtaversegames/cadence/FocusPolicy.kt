package com.meowtaversegames.cadence

import com.meowtaversegames.cadence.core.focus.*
import java.time.Instant

internal fun FocusFields.focusText(key: String) = (get(key) as? FocusValue.Text)?.value
internal fun FocusFields.focusLong(key: String) = (get(key) as? FocusValue.Number)?.raw?.toLongOrNull()

/** Assessment owns blocking; these times only describe the already assessed block. */
fun focusBlockEnd(fields: FocusFields?, now: Long): Long? {
    val a = Focus.assess(fields, now)
    if (!a.blocked) return null
    val grace = fields?.focusLong("releasedAt")?.let { Math.addExact(it, 60_000) }?.takeIf { it > now }
    val end = a.endsAt?.takeIf { fields?.focusText("phase") == "focus" && a.state == FocusState.RUNNING && it - now <= 14_460_000 }
    return listOfNotNull(grace, end).maxOrNull()
}

fun combineFocus(timetable: BlockingDecision, fields: FocusFields?, now: Instant, hasTargets: Boolean): BlockingDecision {
    val a = Focus.assess(fields, now.toEpochMilli())
    return BlockingDecision(timetable.runService || (a.blocked && hasTargets),
        listOfNotNull(timetable.end, focusBlockEnd(fields, now.toEpochMilli())?.let(Instant::ofEpochMilli)).maxOrNull(),
        listOfNotNull(timetable.nextBoundary, a.nextBoundary?.let(Instant::ofEpochMilli)).minOrNull())
}

/** Compare at the same clock instant, not a stale previous assessment. No alarm for metadata/rev only. */
fun focusNeedsReconcile(timetable: BlockingDecision, before: FocusFields?, after: FocusFields?, now: Instant,
    hasTargets: Boolean): Boolean = combineFocus(timetable, before, now, hasTargets) != combineFocus(timetable, after, now, hasTargets)

fun canStartFocus(signedIn: Boolean, fields: FocusFields?, now: Long, writing: Boolean = false): Boolean =
    signedIn && !writing && Focus.assess(fields, now).let { it.valid && !it.blocked }

fun focusStatusText(fields: FocusFields?, now: Long): String? {
    val a = Focus.assess(fields, now)
    if (!a.valid) return null
    val grace = fields?.focusLong("releasedAt")?.let { Math.addExact(it, 60_000) }?.takeIf { it > now }
    return when {
        grace != null && grace == focusBlockEnd(fields, now) -> "集中を外しました · ${clockText(Instant.ofEpochMilli(grace))} まで"
        a.state == FocusState.RUNNING -> "${if (fields?.focusText("phase") == "focus") "手動の集中" else "休憩"} · ${clockText(Instant.ofEpochMilli(a.endsAt!!))} まで"
        a.state == FocusState.PAUSED -> "一時停止中 · 残り ${(a.pausedRemainingMs!! + 59_999) / 60_000} 分"
        else -> null
    }
}

/** Home status keeps the manual detail alongside the overall blocking deadline. */
fun combinedFocusStatus(timetable: BlockingDecision, fields: FocusFields?, now: Instant): String? {
    val manual = focusStatusText(fields, now.toEpochMilli()) ?: return null
    val combined = combineFocus(timetable, fields, now, false)
    return if (timetable.end != null) "集中の時間 · ${clockText(combined.end!!)} まで（時間割を含む）\n$manual" else manual
}

/** Notification and blocking-screen copy are distinct from the home header's wording. */
data class BlockingText(val notificationTitle: String, val screenTitle: String, val screenDeadline: String?,
    val notificationDetail: String? = null)

fun blockingText(end: Instant?, fields: FocusFields?, now: Instant): BlockingText {
    val manualEnd = focusBlockEnd(fields, now.toEpochMilli())?.let(Instant::ofEpochMilli)
    val combinedEnd = listOfNotNull(end, manualEnd).maxOrNull()
    val until = combinedEnd?.let { "${clockText(it)} まで" }
    val grace = fields?.focusLong("releasedAt")?.let { Instant.ofEpochMilli(it).plusSeconds(60) }
    val graceDominates = manualEnd != null && grace == manualEnd
    if (graceDominates && combinedEnd != manualEnd) {
        // Keep the later overall deadline first and the actual grace deadline on the second line.
        val title = "集中の時間です · $until"
        val detail = "集中を外しました · ${clockText(manualEnd!!)} まで"
        return BlockingText(title, title, detail, detail)
    }
    val title = when {
        graceDominates -> "集中を外しました"
        manualEnd != null -> "手動の集中"
        else -> "集中の時間です"
    }
    return BlockingText(if (until != null) "$title · $until" else title, title, until)
}

enum class FocusRetry { STOP, RELOAD, CHECK_RECORDS, REPAIR_RECORDS, WAIT_FOR_BOUNDARY }
data class FocusAttempt(val before: FocusFields?, val now: Long, val startId: String?, val recordId: String?)

/** Order is significant: revision, record collisions, then a single clock-boundary retry. */
fun focusRetry(attempt: FocusAttempt, fresh: FocusFields?, now: Long, retries: Int, waited: Boolean,
    recordsChecked: Boolean = false, oldRecordExists: Boolean = false, newRecordExists: Boolean = false,
    alreadySkippedRecord: Boolean = false, cleaning: Boolean = false): FocusRetry {
    if (cleaning || waited || retries >= 4 || !canStartFocus(true, fresh, now)) return FocusRetry.STOP
    if ((attempt.before?.focusLong("rev") ?: 0) != (fresh?.focusLong("rev") ?: 0)) return FocusRetry.RELOAD
    if (!recordsChecked) return FocusRetry.CHECK_RECORDS
    if ((oldRecordExists && !alreadySkippedRecord) || newRecordExists) return FocusRetry.REPAIR_RECORDS
    val ends = Focus.assess(attempt.before, attempt.now).endsAt
    val nearEnd = ends != null && java.math.BigInteger.valueOf(ends)
        .subtract(java.math.BigInteger.valueOf(attempt.now)).abs() <= java.math.BigInteger.valueOf(5_000)
    if (attempt.before?.focusText("status") == "running" && nearEnd) return FocusRetry.WAIT_FOR_BOUNDARY
    return FocusRetry.STOP
}

fun focusWriteFailure(code: String?): String = "集中を始められませんでした（${when (code) {
    "UNAVAILABLE", "DEADLINE_EXCEEDED" -> "オフライン・接続を確認してください"
    "ABORTED", "not_applicable" -> "ほかの端末と同時の操作"
    "UNAUTHENTICATED" -> "サインインが必要です"
    "PERMISSION_DENIED" -> "書き込みが拒否されました"
    else -> "通信またはデータを確認してください"
}}）"
