package com.capstone.snapspot.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PendingTest {
    private val target = Coords(37.5446, 127.0565)
    private val held = PendingAlert("p1", "p1", target.latitude, target.longitude, since = NOW)

    /** `meters` north of the target. */
    private fun north(meters: Double) = Coords(target.latitude + meters / 111_320.0, target.longitude)

    @Test
    fun `10 kmh and up is a vehicle`() {
        assertFalse(isVehicleSpeed(2.7f))
        assertTrue(isVehicleSpeed(2.8f))
        assertFalse(isVehicleSpeed(1.4f))
    }

    @Test
    fun `average speed is the distance over the time between two events`() {
        val a = TimedPos(target, NOW)
        val b = TimedPos(north(1200.0), NOW + 120_000)
        assertEquals(10f, averageSpeed(a, b)!!, 0.05f)
    }

    @Test
    fun `average speed says nothing when the events are too close or too far apart`() {
        val a = TimedPos(target, NOW)
        assertEquals(null, averageSpeed(a, TimedPos(north(500.0), NOW + AVG_SPEED_MIN_MS - 1)))
        assertEquals(null, averageSpeed(a, TimedPos(north(500.0), NOW + AVG_SPEED_MAX_MS + 1)))
        assertEquals(null, averageSpeed(a, TimedPos(north(500.0), NOW - 60_000)))
    }

    @Test
    fun `a slow average is walking and a fast one is a vehicle`() {
        val a = TimedPos(target, NOW)
        assertFalse(isVehicleSpeed(averageSpeed(a, TimedPos(north(168.0), NOW + 120_000))))
        assertTrue(isVehicleSpeed(averageSpeed(a, TimedPos(north(400.0), NOW + 120_000))))
    }

    @Test
    fun `unknown speed counts as walking`() {
        assertFalse(isVehicleSpeed(null))
    }

    @Test
    fun `walking within 1km alerts`() {
        assertEquals(PendingDecision.ALERT, decidePending(held, Fix(north(900.0), 1.2f), NOW + 3 * 60_000))
        assertEquals(PendingDecision.ALERT, decidePending(held, Fix(north(900.0), null), NOW + 3 * 60_000))
    }

    @Test
    fun `still in a vehicle checks again`() {
        assertEquals(PendingDecision.RECHECK, decidePending(held, Fix(north(300.0), 8f), NOW + 3 * 60_000))
    }

    @Test
    fun `no position checks again`() {
        assertEquals(PendingDecision.RECHECK, decidePending(held, null, NOW + 3 * 60_000))
    }

    @Test
    fun `walking more than 1km away gives up`() {
        assertEquals(PendingDecision.DROP, decidePending(held, Fix(north(1100.0), 1.2f), NOW + 3 * 60_000))
    }

    @Test
    fun `30 minutes is the last chance`() {
        assertEquals(PendingDecision.ALERT, decidePending(held, Fix(north(100.0), 1.2f), NOW + PENDING_MAX_MS))
        assertEquals(PendingDecision.DROP, decidePending(held, Fix(north(100.0), 1.2f), NOW + PENDING_MAX_MS + 1))
        assertEquals(PendingDecision.DROP, decidePending(held, Fix(north(100.0), 9f), NOW + PENDING_MAX_MS + 1))
    }

    @Test
    fun `same group merges, keeps the first since, moves the target`() {
        val a = PendingAlert("b|starbucks|1", "starbucks", 37.0, 127.0, since = NOW)
        val b = PendingAlert("b|starbucks|2", "starbucks", 37.1, 127.1, since = NOW + 60_000)
        val other = PendingAlert("p9", "p9", 37.2, 127.2, since = NOW + 30_000)
        val merged = mergePending(mergePending(mergePending(emptyList(), a), other), b)
        assertEquals(2, merged.size)
        val sb = merged.single { it.group == "starbucks" }
        assertEquals("b|starbucks|2", sb.regionId)
        assertEquals(37.1, sb.latitude)
        assertEquals(NOW, sb.since)
    }

    @Test
    fun `a hold past its 30 minutes starts over instead of passing on its old start`() {
        val stale = PendingAlert("b|starbucks|1", "starbucks", 37.0, 127.0, since = NOW)
        val fresh = PendingAlert("b|starbucks|2", "starbucks", 37.1, 127.1, since = NOW + PENDING_MAX_MS + 1)
        assertEquals(NOW + PENDING_MAX_MS + 1, mergePending(listOf(stale), fresh).single().since)
    }

    @Test
    fun `while walk tracking runs a held alert is not decided here, and goes on when tracking ends`() {
        // What happened on a real bus: held at vehicle speed, looked at again three minutes later while the bus stood
        // at a red light. The steps of three minutes are not trusted ("unknown"), and the fix reads 0 m/s.
        val redLight = Fix(north(170.0), 0f)
        assertEquals(PendingDecision.ALERT, decidePending(held, redLight, NOW + 3 * 60_000, stepsPerMin = null))
        assertEquals(PendingDecision.RECHECK, decidePending(held, redLight, NOW + 3 * 60_000, stepsPerMin = null, tracking = true))
        // Walking steps do not decide it here either: the tracker alerts by itself.
        assertEquals(PendingDecision.RECHECK, decidePending(held, Fix(north(170.0), 1.3f), NOW + 3 * 60_000, stepsPerMin = 90f, tracking = true))
        // Tracking over: decided as always. And a hold still ends after its 30 minutes, tracking or not.
        assertEquals(PendingDecision.ALERT, decidePending(held, Fix(north(170.0), 1.3f), NOW + 6 * 60_000, stepsPerMin = 90f))
        assertEquals(PendingDecision.DROP, decidePending(held, redLight, NOW + PENDING_MAX_MS + 1, tracking = true))
    }

    @Test
    fun `an entry is outside the alert radius only when it is farther even after its error radius`() {
        assertEquals(200.0, outsideAlertRadius(north(350.0), 20f, target, 200.0))
        assertEquals(null, outsideAlertRadius(north(150.0), 20f, target, 200.0))
        // 230 m away but good to 40 m: may be inside, so it is decided as before.
        assertEquals(null, outsideAlertRadius(north(230.0), 40f, target, 200.0))
        assertEquals(200.0, outsideAlertRadius(north(230.0), null, target, 200.0))
        // No position: the entry only says the wake circle was reached, so it waits for one inside.
        assertEquals(200.0, outsideAlertRadius(null, null, target, 200.0))
    }

    @Test
    fun `a hold from the wake circle alerts only inside the alert radius and waits while on the way`() {
        val approaching = held.copy(alertWithinM = 200.0)
        val later = NOW + 3 * 60_000
        assertEquals(PendingDecision.RECHECK, decidePending(approaching, Fix(north(350.0), 1.3f, accuracyM = 10f), later))
        assertEquals(PendingDecision.ALERT, decidePending(approaching, Fix(north(180.0), 1.3f, accuracyM = 10f), later))
        // On the edge within the fix's error radius counts as inside, as the entry was judged.
        assertEquals(PendingDecision.ALERT, decidePending(approaching, Fix(north(220.0), 1.3f, accuracyM = 30f), later))
        // Still a vehicle, or gone more than a kilometre, or past 30 minutes: as any hold.
        assertEquals(PendingDecision.RECHECK, decidePending(approaching, Fix(north(150.0), 8f), later))
        assertEquals(PendingDecision.DROP, decidePending(approaching, Fix(north(1100.0), 1.3f), later))
        assertEquals(PendingDecision.DROP, decidePending(approaching, Fix(north(150.0), 1.3f), NOW + PENDING_MAX_MS + 1))
        // A hold by speed still alerts anywhere within a kilometre.
        assertEquals(PendingDecision.ALERT, decidePending(held, Fix(north(350.0), 1.3f), later))
    }

    @Test
    fun `merging takes the alert radius of the latest entry`() {
        val wake = heldAlert("p1", target.latitude, target.longitude, NOW, steps = null, stepCheckInMs = STEP_CHECK_DELAY_MS, trace = null, alertWithinM = 200.0)
        val bus = heldAlert("p1", target.latitude, target.longitude, NOW + 60_000, steps = null, stepCheckInMs = null, trace = null)
        assertEquals(200.0, mergePending(listOf(bus), wake).single().alertWithinM)
        assertEquals(null, mergePending(listOf(wake), bus).single().alertWithinM)
        assertEquals(null, heldAlert("p1", 0.0, 0.0, NOW, null, null, null).alertWithinM)
    }

    @Test
    fun `wake holds of two branches of one brand are kept apart, so walking into the first still alerts`() {
        val a = target
        val b = north(600.0)
        fun wake(id: String, at: Coords, since: Long) = heldAlert(id, at.latitude, at.longitude, since,
            steps = null, stepCheckInMs = STEP_CHECK_DELAY_MS, trace = null, alertWithinM = BRANCH_RADIUS_M)
        val held = mergePending(listOf(wake("b|starbucks|A", a, NOW)), wake("b|starbucks|B", b, NOW + 60_000))
        assertEquals(listOf("b|starbucks|A", "b|starbucks|B"), held.map { it.regionId })
        // 150 m from A, 450 m from B: A alerts (the brand's cooldown keeps B from a second alert), B keeps waiting.
        val here = Fix(north(150.0), 1.3f, accuracyM = 10f)
        val later = NOW + 3 * 60_000
        assertEquals(listOf(PendingDecision.ALERT, PendingDecision.RECHECK), held.map { decidePending(it, here, later) })
        // The same branch entered again still folds into its own hold.
        assertEquals(1, mergePending(held, wake("b|starbucks|A", a, NOW + 120_000)).count { it.regionId == "b|starbucks|A" })
    }

    @Test
    fun `a brand's holds by speed still fold into one, at the latest branch`() {
        val bus = { id: String, since: Long -> heldAlert(id, 37.0, 127.0, since, steps = null, stepCheckInMs = null, trace = null) }
        val held = mergePending(listOf(bus("b|starbucks|A", NOW)), bus("b|starbucks|B", NOW + 60_000))
        assertEquals(listOf("b|starbucks|B"), held.map { it.regionId })
        assertEquals("starbucks", held.single().group)
    }
}
