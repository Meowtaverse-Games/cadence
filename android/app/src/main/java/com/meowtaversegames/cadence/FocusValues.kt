package com.meowtaversegames.cadence

import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.meowtaversegames.cadence.core.TimetableValue
import com.meowtaversegames.cadence.core.focus.Focus
import com.meowtaversegames.cadence.core.focus.FocusFields
import com.meowtaversegames.cadence.core.focus.FocusValue

/** Missing documents are none; null fields and floating point SDK numbers are never coerced. */
fun focusFields(data: Map<String, Any?>?): FocusFields? = data?.mapValues { (_, value) ->
    when (value) {
        is Long -> FocusValue.Number(value.toString())
        is String -> FocusValue.Text(value)
        is Timestamp -> FocusValue.Number((value.seconds * 1_000 + value.nanoseconds / 1_000_000).toString())
        else -> FocusValue.Invalid
    }
}

private val focusTimestampKeys = setOf("startedAt", "runningSince", "pausedAt", "releasedAt", "updatedAt", "endedAt")

fun focusFirestoreValues(fields: FocusFields): Map<String, Any> = fields.mapValues { (key, value) ->
    when (value) {
        FocusValue.ServerTime -> FieldValue.serverTimestamp()
        is FocusValue.Text -> value.value
        is FocusValue.Number -> value.raw.toBigDecimal().longValueExact().let { millis ->
            if (key in focusTimestampKeys) Timestamp(Math.floorDiv(millis, 1_000),
                (Math.floorMod(millis, 1_000) * 1_000_000).toInt()) else millis
        }
        FocusValue.Invalid -> error("Invalid focus write")
    }
}

/** Local format has already passed the SDK type adapter; preserve numbers without Double. */
object FocusJson {
    fun encode(fields: FocusFields?): String = TimetableJson.encode(if (fields == null) TimetableValue.NullValue
        else TimetableValue.ObjectValue(fields.mapValues { (_, value) -> when (value) {
            is FocusValue.Text -> TimetableValue.StringValue(value.value)
            is FocusValue.Number -> TimetableValue.NumberValue(value.raw)
            else -> error("Only resolved focus snapshots can be cached")
        } }))

    fun decode(text: String): FocusFields? {
        val value = TimetableJson.decode(text)
        if (value == TimetableValue.NullValue) return null
        val fields = (value as TimetableValue.ObjectValue).fields.mapValues { (_, child) -> when (child) {
            is TimetableValue.StringValue -> FocusValue.Text(child.value)
            is TimetableValue.NumberValue -> FocusValue.Number(child.raw)
            else -> FocusValue.Invalid
        } }
        require(Focus.validDocument(fields))
        return fields
    }
}

/** Failed/invalid reads retain the last valid interval, which expires via Focus.assess. */
class FocusCache(private val read: () -> String?, private val write: (String) -> Unit,
    private val log: (String) -> Unit) {
    var current: FocusFields? = try { read()?.let(FocusJson::decode) }
        catch (_: Exception) { log("focus_cache_read_failed"); null }
        private set

    fun accept(fields: FocusFields?, now: Long): Boolean {
        if (!Focus.assess(fields, now).valid) { log("focus_snapshot_invalid"); return false }
        // A disk failure must not discard the newest valid snapshot in this process.
        current = fields
        try { write(FocusJson.encode(fields)) } catch (_: Exception) { log("focus_cache_write_failed") }
        return true
    }
}
