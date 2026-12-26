package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayFrameCoalescerTest {
    @Test
    fun firstSubmitRequestsScheduleAndFollowingSubmitsCoalesce() {
        val coalescer = DisplayFrameCoalescer<Int>()
        assertTrue(coalescer.submit(1))
        assertFalse(coalescer.submit(2))
        assertFalse(coalescer.submit(3))
        assertEquals(3L, coalescer.submitted)
        assertEquals(2L, coalescer.coalesced)
        assertEquals(0L, coalescer.drained)
        assertTrue(coalescer.hasPendingValue)
    }

    @Test
    fun takeReturnsNewestValueAndAllowsNextSchedule() {
        val coalescer = DisplayFrameCoalescer<Int>()
        assertTrue(coalescer.submit(1))
        assertFalse(coalescer.submit(2))
        assertEquals(2, coalescer.take())
        assertEquals(1L, coalescer.drained)
        assertFalse(coalescer.hasPendingValue)
        assertNull(coalescer.take())

        // After draining, the next submission needs a fresh drain request.
        assertTrue(coalescer.submit(3))
        assertEquals(3, coalescer.take())
    }

    @Test
    fun clearDropsPendingValueAndResetsSchedule() {
        val coalescer = DisplayFrameCoalescer<Int>()
        assertTrue(coalescer.submit(1))
        coalescer.clear()
        assertNull(coalescer.take())
        assertTrue(coalescer.submit(2))
        assertEquals(2, coalescer.take())
    }

    @Test
    fun drainAtRefreshCadenceKeepsLatestDeliveryForBothPanelRates() {
        for (refreshHz in intArrayOf(60, 120)) {
            for (deliveryMs in intArrayOf(10, 25)) {
                verifyCadence(refreshHz, deliveryMs)
            }
        }
    }

    /**
     * Simulates deliveries and vsync callbacks on a shared clock. A drain is
     * requested by the first submit after the previous drain and runs at the
     * next refresh tick, mirroring one Choreographer callback per display
     * frame. Every drain must see the newest delivery and no delivery may be
     * lost unless a newer one replaced it.
     */
    private fun verifyCadence(refreshHz: Int, deliveryMs: Int) {
        val coalescer = DisplayFrameCoalescer<Int>()
        val durationMs = 1000.0
        val frameMs = 1000.0 / refreshHz
        var nextDelivery = 0.0
        var nextFrame = frameMs
        var latestDelivered: Int? = null
        var scheduled = false
        var value = 0
        var drains = 0
        var scheduledFrames = 0

        while (true) {
            val nextVsync = if (nextFrame <= durationMs) nextFrame else Double.POSITIVE_INFINITY
            if (nextDelivery <= durationMs && nextDelivery <= nextVsync) {
                value++
                latestDelivered = value
                if (coalescer.submit(value)) {
                    assertFalse("already scheduled", scheduled)
                    scheduled = true
                    scheduledFrames++
                }
                nextDelivery += deliveryMs
                continue
            }
            if (nextFrame <= durationMs) {
                // Refresh tick: the posted callback runs once for this frame.
                if (scheduled) {
                    assertEquals(latestDelivered, coalescer.take())
                    drains++
                    scheduled = false
                }
                nextFrame += frameMs
                continue
            }
            break
        }
        // Flush the (at most one) still-scheduled callback after the window.
        if (scheduled) {
            assertEquals(latestDelivered, coalescer.take())
            drains++
            scheduled = false
        }

        assertEquals("every drained frame had a delivery", drains, scheduledFrames)
        assertTrue("drains must not exceed refresh frames", drains <= refreshHz + 1)
        assertEquals(latestDelivered, value)
        assertFalse(coalescer.hasPendingValue)
    }
}
