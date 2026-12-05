package com.meowtaversegames.cadence.core.focus

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class FocusFixtureTest(private val name: String, private val file: Path) {
    @Test
    fun matchesSharedFixture() {
        val f = Json.parseToJsonElement(Files.readString(file)).jsonObject
        assertEquals(name, f.getValue("name").jsonPrimitive.content)
        assertTrue(f.getValue("description").jsonPrimitive.content.isNotBlank())
        when (f.getValue("kind").jsonPrimitive.content) {
            "id" -> assertEquals(f.getValue("expected").jsonObject.getValue("valid").jsonPrimitive.boolean,
                Focus.validSessionId(f.getValue("sessionId").jsonPrimitive.content))
            "assessment" -> {
                val result = Focus.assess(f.getValue("current").fields(), f.getValue("now").jsonPrimitive.long)
                val actual = buildJsonObject {
                    put("valid", result.valid)
                    put("state", result.state.name.lowercase())
                    put("endsAt", result.endsAt?.let(::JsonPrimitive) ?: JsonNull)
                    put("pausedRemainingMs", result.pausedRemainingMs?.let(::JsonPrimitive) ?: JsonNull)
                    put("pausedActiveMs", result.pausedActiveMs?.let(::JsonPrimitive) ?: JsonNull)
                    put("blocked", result.blocked)
                    put("nextBoundary", result.nextBoundary?.let(::JsonPrimitive) ?: JsonNull)
                }
                assertEquals(f.getValue("expected"), actual)
            }
            "operations" -> {
                var current = f.getValue("current").fields()
                for ((index, value) in f.getValue("steps").jsonArray.withIndex()) {
                    val step = value.jsonObject
                    val expected = step.getValue("expected").jsonObject
                    val now = step.getValue("now").jsonPrimitive.long
                    val writeAt = step["writeAt"]?.jsonPrimitive?.long ?: now
                    val result = Focus.apply(current, now, step.getValue("source").jsonPrimitive.content,
                        step.getValue("operation").jsonObject.operation())
                    when (result) {
                        is FocusResult.Rejected -> {
                            assertFalse("step $index", expected.getValue("applied").jsonPrimitive.boolean)
                            assertEquals(expected.getValue("reason").jsonPrimitive.content, result.reason)
                        }
                        is FocusResult.Applied -> {
                            assertTrue("step $index", expected.getValue("applied").jsonPrimitive.boolean)
                            // Check the transforms before materialising them: concrete writer-clock
                            // timestamps would otherwise pass cases where the clocks happen to agree.
                            val serverFields = result.current.filterValues { it == FocusValue.ServerTime }
                                .keys.map { "current.$it" } +
                                (result.record?.fields?.filterValues { it == FocusValue.ServerTime }
                                    ?.keys?.map { "record.$it" } ?: emptyList())
                            assertEquals(expected.getValue("serverTimeFields").jsonArray.map {
                                it.jsonPrimitive.content }.toSet(), serverFields.toSet())
                            val next = result.current.materialise(writeAt)
                            assertEquals("current step $index", expected.getValue("current"), next)
                            val record = result.record?.let { r ->
                                buildJsonObject {
                                    put("sessionId", r.sessionId)
                                    put("fields", r.fields.materialise(writeAt))
                                }
                            } ?: JsonNull
                            assertEquals("record step $index", expected.getValue("record"), record)
                            current = next.fields()
                        }
                    }
                }
            }
            else -> error("Unknown fixture kind")
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun fixtures(): List<Array<Any>> {
            val directory = Path.of(requireNotNull(System.getProperty("cadence.focusFixtures")))
            val files = Files.list(directory).use { paths ->
                paths.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }
                    .sorted().toList()
            }
            require(files.isNotEmpty()) { "No focus fixtures found in $directory" }
            return files.map { arrayOf(it.fileName.toString().removeSuffix(".json"), it) }
        }
    }
}

private fun JsonElement.fields(): FocusFields? = when (this) {
    JsonNull -> null
    is JsonObject -> mapValues { (_, value) ->
        when {
            value !is JsonPrimitive || value == JsonNull -> FocusValue.Invalid
            value.isString -> FocusValue.Text(value.content)
            value.booleanOrNull != null -> FocusValue.Invalid
            else -> FocusValue.Number(value.content)
        }
    }
    else -> mapOf("invalidDocument" to FocusValue.Invalid)
}

private fun FocusFields.materialise(writeAt: Long): JsonObject = JsonObject(mapValues { (_, value) ->
    when (value) {
        is FocusValue.Text -> JsonPrimitive(value.value)
        is FocusValue.Number -> Json.parseToJsonElement(value.raw)
        FocusValue.ServerTime -> JsonPrimitive(writeAt)
        FocusValue.Invalid -> error("Invalid value in an applied write")
    }
})

private fun JsonObject.operation(): FocusOperation = when (getValue("type").jsonPrimitive.content) {
    "start" -> FocusOperation.Start(getValue("phase").jsonPrimitive.content,
        getValue("minutes").jsonPrimitive.int, getValue("sessionId").jsonPrimitive.content)
    "pause" -> FocusOperation.Pause
    "resume" -> FocusOperation.Resume
    "end" -> FocusOperation.End
    "clean" -> FocusOperation.Clean
    "toggle" -> FocusOperation.Toggle(getValue("sessionId").jsonPrimitive.content)
    else -> error("Unknown operation")
}
