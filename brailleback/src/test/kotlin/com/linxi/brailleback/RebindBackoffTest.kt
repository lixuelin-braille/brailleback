package com.linxi.brailleback

import com.googlecode.eyesfree.braille.display.RebindBackoff
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 覆盖点显服务绑定失败后的退避策略（06-02）。
 *
 * 前 5 次沿用指数退避；封顶后转分钟级低频固定间隔，既不无限快速重试，
 * 也不在客户端生命周期内永久放弃回连。
 */
class RebindBackoffTest {

    @Test
    fun fastPhaseUsesExponentialBackoff() {
        assertEquals(500L, RebindBackoff.delayFor(0))
        assertEquals(1000L, RebindBackoff.delayFor(1))
        assertEquals(2000L, RebindBackoff.delayFor(2))
        assertEquals(4000L, RebindBackoff.delayFor(3))
        assertEquals(8000L, RebindBackoff.delayFor(4))
    }

    @Test
    fun fastPhaseIsNotLowFrequency() {
        for (attempt in 0 until RebindBackoff.MAX_FAST_ATTEMPTS) {
            assertFalse("attempt $attempt 不应进入低频档",
                RebindBackoff.isLowFrequency(attempt))
        }
    }

    @Test
    fun cappedPhaseFallsBackToMinuteLevelInterval() {
        assertTrue(RebindBackoff.isLowFrequency(RebindBackoff.MAX_FAST_ATTEMPTS))
        assertEquals(
            RebindBackoff.LOW_FREQUENCY_INTERVAL_MILLIS,
            RebindBackoff.delayFor(RebindBackoff.MAX_FAST_ATTEMPTS))
        // 低频档之后保持固定间隔，不再继续指数放大。
        assertEquals(
            RebindBackoff.LOW_FREQUENCY_INTERVAL_MILLIS,
            RebindBackoff.delayFor(RebindBackoff.MAX_FAST_ATTEMPTS + 3))
        assertTrue(RebindBackoff.LOW_FREQUENCY_INTERVAL_MILLIS >= 60_000L)
    }

    @Test
    fun negativeAttemptTreatedAsFirst() {
        assertEquals(RebindBackoff.BASE_DELAY_MILLIS, RebindBackoff.delayFor(-1))
        assertFalse(RebindBackoff.isLowFrequency(-1))
    }

    @Test
    fun delaysAreNonDecreasing() {
        var previous = -1L
        for (attempt in 0 until RebindBackoff.MAX_FAST_ATTEMPTS + 5) {
            val delay = RebindBackoff.delayFor(attempt)
            assertTrue("attempt $attempt 间隔不应回退", delay >= previous)
            previous = delay
        }
    }
}
