/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.googlecode.eyesfree.braille.service.display

import android.util.Log
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * brltty 日志级别映射的契约。
 *
 * 这几条是「现场能不能抓到驱动收发」的开关：映射写错、或把 debug 折成 info，
 * 编译与打包都不会报错，只是 logcat 里永远缺包级日志。
 */
class BrlttyLogLevelsTest {

    @Test
    fun verboseAndDebugBothOpenBrlttyDebug() {
        assertEquals("debug", BrlttyLogLevels.nameFor(Log.VERBOSE))
        assertEquals("debug", BrlttyLogLevels.nameFor(Log.DEBUG))
    }

    @Test
    fun infoStaysAtTheDefault() {
        assertEquals(BrlttyLogLevels.DEFAULT, BrlttyLogLevels.nameFor(Log.INFO))
    }

    @Test
    fun warnAndErrorMapToTheirOwnLevels() {
        assertEquals("warning", BrlttyLogLevels.nameFor(Log.WARN))
        assertEquals("error", BrlttyLogLevels.nameFor(Log.ERROR))
    }

    @Test
    fun unknownLevelsFallBackToDefault() {
        // android.util.Log.ASSERT 没有对应的 brltty 档位，按 error 收口。
        assertEquals("error", BrlttyLogLevels.nameFor(Log.ASSERT))
        // 负数不是合法级别，回落到默认，不能返回空串（空串会被 brltty 拒掉）。
        assertEquals(BrlttyLogLevels.DEFAULT, BrlttyLogLevels.nameFor(-1))
    }

    @Test
    fun pendingLevelFollowsTheAndroidLevel() {
        try {
            BrlttyLogLevels.setPending(Log.DEBUG)
            assertEquals("debug", BrlttyLogLevels.pendingName())
            BrlttyLogLevels.setPending(Log.ERROR)
            assertEquals("error", BrlttyLogLevels.pendingName())
        } finally {
            BrlttyLogLevels.setPending(Log.INFO)
        }
        assertEquals(BrlttyLogLevels.DEFAULT, BrlttyLogLevels.pendingName())
    }

    @Test
    fun blankPendingNameIsIgnored() {
        try {
            BrlttyLogLevels.setPendingName("warning")
            BrlttyLogLevels.setPendingName("   ")
            assertEquals("warning", BrlttyLogLevels.pendingName())
        } finally {
            BrlttyLogLevels.setPending(Log.INFO)
        }
    }

    @Test
    fun namesAreAcceptedByBrlttyPrefixMatching() {
        // brltty 用输入长度做前缀匹配（Programs/parse.c:209），这些名字必须
        // 是 logLevelNames 里对应项的前缀，拼错一个字母就会被当成未知类别。
        val brlttyLevelNames = listOf(
            "emergency", "alert", "critical", "error",
            "warning", "notice", "information", "debug",
        )
        listOf("debug", "notice", "warning", "error").forEach { name ->
            assertEquals(
                "$name 必须是某个 brltty 级别名的前缀",
                true,
                brlttyLevelNames.any { it.startsWith(name) },
            )
        }
    }
}
