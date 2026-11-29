package com.meowtaversegames.cadence

import kotlinx.serialization.json.*

val APP_LIMIT_MINUTES = listOf(5, 10, 15, 20, 30, 45, 60, 90, 120)
const val APP_LIMIT_READ_ERROR = "使う時間の区切りを読み込めません。数えず、元のファイルを保護するため変更を保存しません"

data class AppLimitSession(val packageName: String, val startedAt: Long, val deadline: Long) {
    val minutes: Int get() = ((deadline - startedAt) / 60_000).toInt()
}
enum class AppLimitDecision { NONE, RESCHEDULE, NOTICE }

/** The same per-activity reducer as blocking; screen-off uses the last non-home resume. */
fun decideAppLimit(session: AppLimitSession?, events: List<ActivityEvent>?, interactive: Boolean,
    locked: Boolean, now: Long, homePackage: String): AppLimitDecision {
    if (session == null) return AppLimitDecision.NONE
    if (now < session.deadline) return AppLimitDecision.RESCHEDULE
    if (events == null) return AppLimitDecision.NONE
    val relevant = events.filter { it.time in (session.startedAt - 10_000)..now }
    val foreground = if (!interactive || locked) {
        relevant.sortedBy { it.time }.lastOrNull {
            it.type == ActivityEventType.RESUMED && it.key.packageName != homePackage
        }?.key?.packageName == session.packageName
    } else session.packageName in reduceForeground(ForegroundState(), relevant, now, emptySet(), BlockWindow()).packages
    return if (foreground) AppLimitDecision.NOTICE else AppLimitDecision.NONE
}

fun startAppLimit(packageName: String, limits: ReadValue<Map<String, Int>>, protected: Set<String>, now: Long): AppLimitSession? {
    if (limits.failed || packageName in protected) return null
    val minutes = limits.value?.get(packageName) ?: return null
    require(minutes in APP_LIMIT_MINUTES)
    return AppLimitSession(packageName, now, Math.addExact(now, minutes * 60_000L))
}

object AppLimitJson {
    private fun validPackage(name: String) = name.isNotBlank() && name.none { it.isWhitespace() || it == '/' }
    fun encodeLimits(limits: Map<String, Int>): String {
        require(limits.all { validPackage(it.key) && it.value in APP_LIMIT_MINUTES })
        return JsonObject(limits.toSortedMap().mapValues { JsonPrimitive(it.value) }).toString()
    }
    fun decodeLimits(text: String): Map<String, Int> = Json.parseToJsonElement(text).jsonObject.mapValues {
        require(!it.value.jsonPrimitive.isString)
        it.value.jsonPrimitive.int
    }.also { encodeLimits(it) } // Reject the entire file, preserving invalid data on disk.

    fun encodeSession(session: AppLimitSession?): String = session?.let {
        require(validPackage(it.packageName) && it.startedAt >= 0 && it.deadline > it.startedAt)
        require(it.deadline - it.startedAt in APP_LIMIT_MINUTES.map { minutes -> minutes * 60_000L })
        buildJsonObject {
            put("packageName", it.packageName); put("startedAt", it.startedAt); put("deadline", it.deadline)
        }.toString()
    } ?: "null"
    fun decodeSession(text: String): AppLimitSession? {
        val element = Json.parseToJsonElement(text)
        if (element == JsonNull) return null
        val doc = element.jsonObject
        val name = doc.getValue("packageName").jsonPrimitive
        require(name.isString)
        fun number(key: String): Long = doc.getValue(key).jsonPrimitive.let { require(!it.isString); it.long }
        return AppLimitSession(name.content, number("startedAt"), number("deadline")).also { encodeSession(it) }
    }
}

/** No last-good fallback: a failed read disables limits and protects the original bytes. */
class AppLimitStore(private val readFile: () -> String?, private val writeFile: (String) -> Unit,
    private val logFailure: () -> Unit) {
    @Synchronized fun read(): ReadValue<Map<String, Int>> = try {
        ReadValue(readFile()?.let(AppLimitJson::decodeLimits) ?: emptyMap(), false)
    } catch (_: Exception) { logFailure(); ReadValue(emptyMap(), true) }
    @Synchronized fun save(limits: Map<String, Int>) {
        check(!read().failed) { "Unreadable limits must be preserved" }
        writeFile(AppLimitJson.encodeLimits(limits))
    }
}

class AppLimitSessionStore(private val readFile: () -> String?, private val writeFile: (String) -> Unit,
    private val logFailure: () -> Unit) {
    @Synchronized fun read(): ReadValue<AppLimitSession> = try {
        ReadValue(readFile()?.let(AppLimitJson::decodeSession), false)
    } catch (_: Exception) { logFailure(); ReadValue(null, true) }
    @Synchronized fun save(session: AppLimitSession?) {
        read() // Log corruption, but transient session state may always be replaced.
        writeFile(AppLimitJson.encodeSession(session))
    }
}

/** Retained for unlock only when the deadline arrived with the screen off or locked. */
data class AppLimitDelivery(val token: String, val session: AppLimitSession, val requestedAt: Long,
    val acknowledgedAt: Long? = null, val checked: Boolean = false, val waitingForUnlock: Boolean = false)

object AppLimitDeliveryJson {
    fun encode(value: AppLimitDelivery?): String = value?.let {
        buildJsonObject {
            put("token", it.token); put("session", Json.parseToJsonElement(AppLimitJson.encodeSession(it.session)))
            put("requestedAt", it.requestedAt); put("acknowledgedAt", it.acknowledgedAt?.let(::JsonPrimitive) ?: JsonNull)
            put("checked", it.checked); put("waitingForUnlock", it.waitingForUnlock)
        }.toString()
    } ?: "null"
    fun decode(text: String): AppLimitDelivery? {
        val element = Json.parseToJsonElement(text)
        if (element == JsonNull) return null
        val doc = element.jsonObject
        return AppLimitDelivery(doc.getValue("token").jsonPrimitive.content,
            requireNotNull(AppLimitJson.decodeSession(doc.getValue("session").toString())),
            doc.getValue("requestedAt").jsonPrimitive.long,
            doc.getValue("acknowledgedAt").takeUnless { it == JsonNull }?.jsonPrimitive?.long,
            doc.getValue("checked").jsonPrimitive.boolean,
            doc["waitingForUnlock"]?.jsonPrimitive?.boolean ?: false)
    }
}

fun appLimitDeliveryFailed(delivery: AppLimitDelivery, now: Long): Boolean =
    !delivery.checked && now >= delivery.requestedAt + 3_000 &&
        delivery.acknowledgedAt == null

/** Expiry is measured from the original deadline, not from a delayed alarm or unlock. */
fun appLimitNoticeValid(delivery: AppLimitDelivery, now: Long): Boolean =
    now - delivery.session.deadline < 30 * 60_000L &&
        !(delivery.checked && delivery.acknowledgedAt == null && !delivery.waitingForUnlock)
