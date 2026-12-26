/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 重建管线的版本号丢弃判定：旧协程结果在版本推进后必须判为过期。
 */

package com.linxi.brailleback.tactile

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TactileStripPipelineTest {

    @Test
    fun sameVersionIsNotStale() {
        assertFalse(isStaleVersion(3, 3))
    }

    @Test
    fun versionAfterRebuildIsStale() {
        assertTrue(isStaleVersion(3, 4))
        assertTrue(isStaleVersion(4, 3))
    }
}
