package dev.pockettts.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LsdStepScheduleTest {
    @Test
    fun oneStepCoversTheWholeFlowInterval() {
        val interval = LsdStepSchedule.interval(step = 0, totalSteps = 1)
        assertEquals(0f, interval.start, 0f)
        assertEquals(1f, interval.end, 0f)
    }

    @Test
    fun ordinaryScheduleDividesTheUnitInterval() {
        val first = LsdStepSchedule.interval(step = 0, totalSteps = 8)
        val middle = LsdStepSchedule.interval(step = 3, totalSteps = 8)
        val last = LsdStepSchedule.interval(step = 7, totalSteps = 8)

        assertEquals(0f, first.start, 0f)
        assertEquals(0.125f, first.end, 0f)
        assertEquals(0.375f, middle.start, 0f)
        assertEquals(0.5f, middle.end, 0f)
        assertEquals(0.875f, last.start, 0f)
        assertEquals(1f, last.end, 0f)
    }

    @Test
    fun maximumPositiveLongDoesNotOverflowTheScheduleArithmetic() {
        val interval = LsdStepSchedule.interval(
            step = Long.MAX_VALUE - 1L,
            totalSteps = Long.MAX_VALUE,
        )

        assertTrue(interval.start.isFinite())
        assertTrue(interval.end.isFinite())
        assertTrue(interval.start >= 0f)
        assertTrue(interval.end <= 1f)
        assertTrue(interval.start <= interval.end)
        assertEquals(1f, interval.end, 0f)
    }

    @Test
    fun extremeStepCountsCanReachFloat32ResolutionLimit() {
        val interval = LsdStepSchedule.interval(
            step = Long.MAX_VALUE / 2L,
            totalSteps = Long.MAX_VALUE,
        )

        // Around 0.5, the step delta is smaller than half a Float32 ULP, so both
        // endpoint values can round to the same representable number. This is a precision
        // limit, not an application-side cap or an integer overflow.
        assertEquals(interval.start, interval.end, 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroStepCountIsRejected() {
        LsdStepSchedule.interval(step = 0, totalSteps = 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeStepCountIsRejected() {
        LsdStepSchedule.interval(step = 0, totalSteps = -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun outOfRangeStepIndexIsRejected() {
        LsdStepSchedule.interval(step = 8, totalSteps = 8)
    }
}
