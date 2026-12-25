package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class GestureAxisLockTest {
    @Test
    fun locksToHorizontalMotionAndStaysLocked() {
        val lock = GestureAxisLock(lockThresholdPx = 8f, forcedLockPx = 24f)
        assertEquals(GestureAxis.HORIZONTAL, lock.update(panDx = 10f, panDy = 1f, spanDx = 0f, spanDy = 0f))
        assertEquals(GestureAxis.HORIZONTAL, lock.update(panDx = 0f, panDy = 100f, spanDx = 0f, spanDy = 100f))
    }

    @Test
    fun locksToVerticalMotion() {
        val lock = GestureAxisLock(lockThresholdPx = 8f, forcedLockPx = 24f)
        assertEquals(GestureAxis.VERTICAL, lock.update(panDx = 1f, panDy = 10f, spanDx = 0f, spanDy = 0f))
    }

    @Test
    fun ambiguousMotionDoesNotLockUntilOneAxisDominates() {
        val lock = GestureAxisLock(lockThresholdPx = 8f, forcedLockPx = 24f)
        assertEquals(GestureAxis.NONE, lock.update(panDx = 10f, panDy = 10f, spanDx = 0f, spanDy = 0f))
        assertEquals(GestureAxis.HORIZONTAL, lock.update(panDx = 30f, panDy = 0f, spanDx = 0f, spanDy = 0f))
    }

    @Test
    fun aLargeSingleAxisMovementForcesALock() {
        val lock = GestureAxisLock(lockThresholdPx = 8f, forcedLockPx = 24f)
        assertEquals(GestureAxis.VERTICAL, lock.update(panDx = 2f, panDy = 12f, spanDx = 0f, spanDy = 12f))
    }

    @Test
    fun resetClearsLockAndScores() {
        val lock = GestureAxisLock(lockThresholdPx = 8f, forcedLockPx = 24f)
        lock.update(panDx = 10f, panDy = 0f, spanDx = 0f, spanDy = 0f)
        lock.reset()
        assertSame(GestureAxis.NONE, lock.axis)
        assertEquals(GestureAxis.VERTICAL, lock.update(panDx = 0f, panDy = 10f, spanDx = 0f, spanDy = 0f))
    }
}
