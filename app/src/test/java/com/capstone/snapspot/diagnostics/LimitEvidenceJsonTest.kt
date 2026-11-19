package com.capstone.snapspot.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The `limit` evidence lands in events.jsonl under the names docs/alerts/알림-한도-측정.md queries with jq. */
class LimitEvidenceJsonTest {
    @TempDir
    lateinit var dir: File

    private fun lines(): List<JsonObject> =
        File(dir, "events.jsonl").readLines().filter { it.isNotBlank() }.map { Json.parseToJsonElement(it).jsonObject }

    @Test
    fun `a held back alert writes its reason and the evidence with the documented field names`() {
        val history = EventHistory(JsonlEventSink(dir))
        history.record(
            "notification_suppressed", Trace(regionId = "p1"), "min_gap",
            limit = LimitEvidence(kind = "place", urgent = true, urgentQuota = false, normalToday = 2, urgentToday = 1,
                sinceLastMin = 90, nearestM = 640, coupons = 1, places = 2, regionLimitHours = 12),
        )
        val event = lines().single()
        assertEquals("notification_suppressed", event["type"]!!.jsonPrimitive.content)
        assertEquals("min_gap", event["outcome"]!!.jsonPrimitive.content)
        val limit = event["limit"]!!.jsonObject
        assertEquals("place", limit["kind"]!!.jsonPrimitive.content)
        assertTrue(limit["urgent"]!!.jsonPrimitive.boolean)
        assertFalse(limit["urgentQuota"]!!.jsonPrimitive.boolean)
        assertEquals(2, limit["normalToday"]!!.jsonPrimitive.int)
        assertEquals(1, limit["urgentToday"]!!.jsonPrimitive.int)
        assertEquals(90, limit["sinceLastMin"]!!.jsonPrimitive.int)
        assertEquals(640, limit["nearestM"]!!.jsonPrimitive.int)
        assertEquals(1, limit["coupons"]!!.jsonPrimitive.int)
        assertEquals(2, limit["places"]!!.jsonPrimitive.int)
        assertEquals(12, limit["regionLimitHours"]!!.jsonPrimitive.int)
        assertTrue(event["timeMs"]!!.jsonPrimitive.content.toLong() > 0)
    }

    @Test
    fun `the daily cap and the gap are written with the documented field names`() {
        EventHistory(JsonlEventSink(dir)).record(
            "notification_request", Trace(regionId = "p1"), "sent",
            limit = LimitEvidence(kind = "coupon", urgent = false, normalToday = 1, urgentToday = 0,
                coupons = 1, places = 0, dailyCap = 5, minGapHours = 6),
        )
        val limit = lines().single()["limit"]!!.jsonObject
        assertEquals(5, limit["dailyCap"]!!.jsonPrimitive.int)
        assertEquals(6, limit["minGapHours"]!!.jsonPrimitive.int)
        assertEquals(18, limit["regionLimitHours"]!!.jsonPrimitive.int)
    }

    @Test
    fun `evidence written before the cap and the gap were settings reads with 3 and 3`() {
        val old = """{"kind":"place","urgent":false,"urgentQuota":false,"normalToday":2,"urgentToday":0,"sinceLastMin":90,"nearestM":640,"coupons":0,"places":1,"regionLimitHours":12}"""
        val e = Json.decodeFromString(LimitEvidence.serializer(), old)
        assertEquals(3, e.dailyCap)
        assertEquals(3, e.minGapHours)
        assertEquals(12, e.regionLimitHours)
        assertEquals(2, e.normalToday)
    }

    @Test
    fun `an event without evidence carries no limit values`() {
        EventHistory(JsonlEventSink(dir)).record("notification_suppressed", Trace(), "app_on_screen")
        val event = lines().single()
        assertEquals("app_on_screen", event["outcome"]!!.jsonPrimitive.content)
        assertTrue(event["limit"] == null || event["limit"].toString() == "null")
    }
}
