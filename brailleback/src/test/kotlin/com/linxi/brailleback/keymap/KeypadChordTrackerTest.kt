/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package com.linxi.brailleback.keymap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeypadChordTrackerTest {

    @Test
    fun allSixDotsHeld_reportsAllSixOnceAndPasses() {
        val tracker = KeypadChordTracker()
        var announceCount = 0
        for ((index, dot) in KeypadChordTracker.DOT_ORDER.withIndex()) {
            val allSix = tracker.downDot(dot)
            if (allSix) {
                announceCount++
                assertEquals(5, index)
            }
            assertEquals(index + 1, tracker.heldDotCount)
        }
        assertEquals(1, announceCount)
        assertEquals(KeypadChordTracker.DOT_ORDER, tracker.heldLabels)

        for (dot in KeypadChordTracker.DOT_ORDER) {
            tracker.upDot(dot)
        }
        val result = tracker.finishIfAllReleased()
        assertNotNull(result)
        assertTrue(result!!.passed)
        assertEquals(6, result.dotCount)
        assertEquals(emptyList<String>(), result.missingDots)
        assertTrue(tracker.allReleased)
        assertNull(tracker.finishIfAllReleased())
    }

    @Test
    fun missingKeys_reportsMaxAndMissing() {
        val tracker = KeypadChordTracker()
        for (dot in listOf("7", "4", "1", "9", "6")) {
            tracker.downDot(dot)
        }
        // 第六个键没被识别，用户开始松手。
        tracker.upDot("6")
        assertNull(tracker.finishIfAllReleased())
        tracker.upDot("9")
        tracker.upDot("1")
        tracker.upDot("4")
        tracker.upDot("7")

        val result = tracker.finishIfAllReleased()!!
        assertFalse(result.passed)
        assertEquals(5, result.dotCount)
        assertEquals(listOf("3"), result.missingDots)
    }

    @Test
    fun singleOtherKey_reportsRecognizedKey() {
        val tracker = KeypadChordTracker()
        tracker.downOther("减号")
        tracker.upOther("减号")

        val result = tracker.finishIfAllReleased()!!
        assertEquals(0, result.dotCount)
        assertFalse(result.passed)
        assertEquals(listOf("减号"), result.otherLabels)
    }

    @Test
    fun secondAttempt_isIndependentFromFirst() {
        val tracker = KeypadChordTracker()
        tracker.downDot("7")
        tracker.upDot("7")
        val first = tracker.finishIfAllReleased()!!
        assertEquals(1, first.dotCount)

        for (dot in KeypadChordTracker.DOT_ORDER) {
            tracker.downDot(dot)
        }
        for (dot in KeypadChordTracker.DOT_ORDER) {
            tracker.upDot(dot)
        }
        val second = tracker.finishIfAllReleased()!!
        assertTrue(second.passed)
        assertEquals(6, second.dotCount)
    }

    @Test
    fun releasesBeforeSix_doNotPassAndResetAnnouncement() {
        val tracker = KeypadChordTracker()
        for (dot in KeypadChordTracker.DOT_ORDER) {
            if (dot != "3") tracker.downDot(dot)
        }
        tracker.upDot("7")
        // 重新按下 7，仍缺 3。
        assertFalse(tracker.downDot("7"))
        tracker.upDot("4")
        tracker.upDot("1")
        tracker.upDot("9")
        tracker.upDot("6")
        tracker.upDot("7")
        val result = tracker.finishIfAllReleased()!!
        assertEquals(5, result.dotCount)
        assertEquals(listOf("3"), result.missingDots)
    }
}