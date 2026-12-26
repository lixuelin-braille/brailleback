package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 纯 JVM 覆盖 BrailleView 绘制侧文本区间夹紧（06-08）。
 *
 * 映射表里出现负起点或越界下标时，绘制区间必须收成合法范围，
 * 避免 measureText / drawText 用非法下标越界。
 */
class BrailleViewTextRangeTest {

    @Test
    fun negativeStartClampedToZero() {
        assertEquals(0, BrailleView.clampTextStart(-5, 10))
        assertEquals(0, BrailleView.clampTextStart(-1, 0))
    }

    @Test
    fun startBeyondLengthClampedToLength() {
        assertEquals(10, BrailleView.clampTextStart(12, 10))
        assertEquals(10, BrailleView.clampTextStart(10, 10))
    }

    @Test
    fun inRangeStartPreserved() {
        assertEquals(3, BrailleView.clampTextStart(3, 10))
    }

    @Test
    fun endClampedToLength() {
        assertEquals(10, BrailleView.clampTextEnd(15, 0, 10))
        assertEquals(0, BrailleView.clampTextEnd(-3, 0, 10))
    }

    @Test
    fun endBeforeStartRaisedToStart() {
        assertEquals(4, BrailleView.clampTextEnd(2, 4, 10))
    }

    @Test
    fun inRangeEndPreserved() {
        assertEquals(7, BrailleView.clampTextEnd(7, 3, 10))
    }
}
