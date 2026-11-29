package com.capstone.snapspot.diagnostics

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

/** Only an event-time observation; never a continuous location trace. Null means unavailable. */
@Serializable
data class LocationEvidence(
    val latitude: Double,
    val longitude: Double,
    val timeMs: Long? = null,
    val elapsedMs: Long? = null,
    val accuracyM: Float? = null,
    val speedMps: Float? = null,
)

@Serializable
data class Trace(
    val attemptId: String? = null,
    val eventId: String? = null,
    val regionId: String? = null,
    val reason: String? = null,
    val retry: Int = 0,
    val workerId: String? = null,
    val attribution: String? = null,
    val location: LocationEvidence? = null,
    /** What the step counter read for this decision, e.g. `steps=1234;counting=61s` (see [describeSteps]). */
    val motion: String? = null,
)

/**
 * One line for the diagnostic record: the step count and for how long the counter had been kept on before `now`
 * (`counting=61s`), which is what makes two counts comparable. "none" when nothing was read.
 */
fun describeSteps(steps: Long?, countingSinceMs: Long?, now: Long): String = when {
    steps == null -> "none"
    countingSinceMs == null -> "steps=$steps"
    else -> "steps=$steps;counting=${(now - countingSinceMs).coerceAtLeast(0) / 1000}s"
}

/**
 * What the alert limits saw when an alert was held back or sent (developer diagnostics, debug builds only).
 * Numbers only: no coordinates, names or ids. `kind` is "coupon" or "place" (each is counted on its own);
 * `normalToday` is alerts of that kind in the last 24h (the cap is `dailyCap`);
 * `sinceLastMin` and `nearestM` describe the latest alert of that kind and the nearest one in the last 18h;
 * `urgent` = the alert holds an item ending within 3 days.
 */
@Serializable
data class LimitEvidence(
    val kind: String,
    val urgent: Boolean,
    val normalToday: Int,
    val sinceLastMin: Int? = null,
    val nearestM: Int? = null,
    val coupons: Int,
    val places: Int,
    /** The region time (hours) the user had set when this was decided; 18 is the default. */
    val regionLimitHours: Int = 18,
    /** The daily cap (alerts per kind per 24h) the user had set when this was decided; 3 is the default. */
    val dailyCap: Int = 3,
    /** The minimum gap (hours) between alerts the user had set when this was decided; 3 is the default. */
    val minGapHours: Int = 3,
)

@Serializable
data class HistoryEvent(
    val version: Int = 1,
    val timeMs: Long,
    /** Android elapsedRealtime: receipt/processing time, NOT the physical boundary crossing time. */
    val elapsedMs: Long,
    val sessionId: String,
    val bootCount: Int?,
    val type: String,
    val trace: Trace,
    val outcome: String? = null,
    val regionIds: List<String>? = null,
    val brand: String? = null,
    val code: Int? = null,
    val limit: LimitEvidence? = null,
)

fun interface EventSink { fun write(event: HistoryEvent) }

/** Every caller, including receivers and tests, uses this failure boundary. Never log exception messages. */
class EventHistory(
    private val sink: EventSink = EventSink {},
    private val wall: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long = { System.nanoTime() / 1_000_000 },
    private val bootCount: Int? = null,
) {
    private val session = UUID.randomUUID().toString()
    fun record(type: String, trace: Trace = Trace(), outcome: String? = null, regionIds: List<String>? = null, brand: String? = null, code: Int? = null, limit: LimitEvidence? = null) {
        try {
            sink.write(HistoryEvent(timeMs = wall(), elapsedMs = elapsed(), sessionId = session, bootCount = bootCount,
                type = type, trace = trace, outcome = outcome, regionIds = regionIds, brand = brand, code = code, limit = limit))
        } catch (_: Exception) {
            // Diagnostics must never prevent an OS registration or an alert.
        }
    }
}

/** One process owns the app (no android:process). Bounded to two files, complete JSONL lines. */
class JsonlEventSink(private val dir: File, private val maxBytes: Long = 1_048_576) : EventSink {
    private val json = Json { encodeDefaults = true }
    @Synchronized
    override fun write(event: HistoryEvent) {
        val line = (json.encodeToString(event) + "\n").toByteArray(Charsets.UTF_8)
        if (line.size > maxBytes) return
        check(dir.isDirectory || dir.mkdirs())
        val file = File(dir, "events.jsonl")
        repairTail(file)
        if (file.length() + line.size > maxBytes) {
            val previous = File(dir, "events.previous.jsonl")
            check(!previous.exists() || previous.delete())
            check(!file.exists() || file.renameTo(previous))
        }
        RandomAccessFile(file, "rw").use { output ->
            val end = output.length()
            output.seek(end)
            try { output.write(line) }
            catch (e: Exception) {
                try { output.setLength(end) } catch (_: Exception) { }
                throw e
            }
        }
    }
    private fun repairTail(file: File) {
        if (!file.exists()) return
        RandomAccessFile(file, "rw").use { output ->
            // Recover a line interrupted by process death or an earlier partial I/O failure.
            var end = output.length()
            if (end > 0) {
                output.seek(end - 1)
                if (output.read() != '\n'.code) {
                    while (end > 0) {
                        output.seek(end - 1)
                        if (output.read() == '\n'.code) break
                        end--
                    }
                    output.setLength(end)
                }
            }
        }
    }

}

/** Diagnostic payload transport cannot prevent WorkManager enqueue/processing either. */
fun encodeLocationEvidence(value: LocationEvidence?): String? = try { value?.let { Json.encodeToString(it) } }
catch (_: Exception) { null }
fun decodeLocationEvidence(value: String?): LocationEvidence? = try { value?.let { Json.decodeFromString<LocationEvidence>(it) } }
catch (_: Exception) { null }
