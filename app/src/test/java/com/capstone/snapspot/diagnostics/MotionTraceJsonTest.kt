package com.capstone.snapspot.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The variant and what it read land in events.jsonl under the names docs/motion/활동-인식-측정.md queries. */
class MotionTraceJsonTest {
    @TempDir lateinit var dir: File

    @Test fun `variant and motion are written under their documented names`() {
        EventHistory(JsonlEventSink(dir)).record(
            "vehicle_hold", Trace(regionId = "p1", variant = "activity", motion = "activity=vehicle;age=12s"), "activity_vehicle",
        )
        val trace = Json.parseToJsonElement(File(dir, "events.jsonl").readLines().single { it.isNotBlank() })
            .jsonObject["trace"]!!.jsonObject
        assertEquals("activity", trace["variant"]!!.jsonPrimitive.content)
        assertEquals("activity=vehicle;age=12s", trace["motion"]!!.jsonPrimitive.content)
    }

    @Test fun `records written before these fields existed still decode`() {
        val old = """{"regionId":"p1","reason":"geofence","retry":0}"""
        val t = Json { ignoreUnknownKeys = true }.decodeFromString(Trace.serializer(), old)
        assertNull(t.variant)
        assertNull(t.motion)
    }
}
