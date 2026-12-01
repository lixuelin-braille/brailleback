/*
 * Copyright (C) 2026 The BrailleBack Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package com.linxi.brailleback

import com.googlecode.eyesfree.utils.RollingFileLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 连接事件日志必须独立于主日志滚动。
 *
 * 现场问题：主日志被 `driver stats` / `dots stats` 在几十分钟内刷满并按
 * 100 KB 轮转，连接瞬间的 `Display ready`（驱动、方数、键表）被冲掉，
 * 事后看日志只能看到统计行，回答不了“连的哪台、几方”。
 */
class EventLogTest {

    /** android.util.Log.INFO；单测里直接引用常量避免依赖 android.jar 桩。 */
    private val infoPriority = 4

    @Test
    fun eventLogSurvivesMainLogRotation() {
        val directory = Files.createTempDirectory("event-log").toFile()
        try {
            val main = RollingFileLog(
                directory,
                RollingFileLog.MAIN_LOG_NAME,
                /* maxBytes= */ 200L,
                /* keepFiles= */ 2,
            )
            val events = RollingFileLog(
                directory,
                RollingFileLog.EVENT_LOG_NAME,
                RollingFileLog.EVENT_MAX_BYTES,
                RollingFileLog.EVENT_KEEP_FILES,
            )
            assertTrue(main.open())
            assertTrue(events.open())

            events.onLog(infoPriority, "BrlttyWrapper",
                "Display ready: driver=sk textCells=16")
            // 主日志写入足够多的统计行，强制滚动两次以上，握手行必被挤出。
            repeat(60) { main.onLog(infoPriority, "DisplayService", "dots stats: calls=$it digest=DEADBEEF") }

            val mainText = main.readAll()
            assertFalse("主日志滚动后不再保留握手行", mainText.contains("Display ready"))

            val eventText = events.readAll()
            assertTrue("事件日志必须保留握手行", eventText.contains("Display ready"))
            assertTrue("事件日志要带驱动与方数", eventText.contains("driver=sk"))
            assertEquals("事件行不应被复制成多份", 1,
                eventText.lines().count { it.contains("Display ready") })
            assertTrue("事件日志写入独立文件",
                File(directory, RollingFileLog.EVENT_LOG_NAME).isFile)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun eventLogNameAndCapAreSeparateFromMainLog() {
        assertEquals("brailleback-events.log", RollingFileLog.EVENT_LOG_NAME)
        assertTrue("事件日志容量应远大于主日志单文件",
            RollingFileLog.EVENT_MAX_BYTES > RollingFileLog.TEST_MAX_BYTES)
        assertEquals("事件日志保留份数少于主日志", 2, RollingFileLog.EVENT_KEEP_FILES)
    }

    @Test
    fun clearLogFilesRemovesEventLogToo() {
        val directory = Files.createTempDirectory("event-clear").toFile()
        try {
            File(directory, RollingFileLog.EVENT_LOG_NAME).writeText("Display ready: x=1\n")
            RollingFileLog.clearLogFiles(
                directory,
                RollingFileLog.EVENT_LOG_NAME,
                RollingFileLog.EVENT_KEEP_FILES,
            )
            assertFalse("清除日志必须连带删掉事件日志",
                File(directory, RollingFileLog.EVENT_LOG_NAME).exists())
        } finally {
            directory.deleteRecursively()
        }
    }
}
