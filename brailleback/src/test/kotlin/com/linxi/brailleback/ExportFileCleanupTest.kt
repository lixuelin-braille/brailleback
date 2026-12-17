/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportFileCleanupTest {

    @Test
    fun primarySuccessSkipsFallback() {
        var fallbackCalled = false
        val deleted = ExportFileCleanup.deleteFirstSuccessful(
            primary = { true },
            fallback = {
                fallbackCalled = true
                true
            },
        )
        assertTrue(deleted)
        assertFalse("主路成功就不能再走回退删除", fallbackCalled)
    }

    @Test
    fun primaryFalseTriesFallback() {
        var fallbackCalled = false
        val deleted = ExportFileCleanup.deleteFirstSuccessful(
            primary = { false },
            fallback = {
                fallbackCalled = true
                true
            },
        )
        assertTrue(deleted)
        assertTrue("主路返回 false 时必须尝试回退路", fallbackCalled)
    }

    @Test
    fun primaryExceptionTriesFallback() {
        val deleted = ExportFileCleanup.deleteFirstSuccessful(
            primary = { error("provider refuses DocumentsContract") },
            fallback = { true },
        )
        assertTrue("主路抛异常后回退成功仍应视为已清理", deleted)
    }

    @Test
    fun bothPathsFailingReportsFalseWithoutThrowing() {
        val deleted = ExportFileCleanup.deleteFirstSuccessful(
            primary = { error("primary failed") },
            fallback = { error("fallback failed") },
        )
        assertFalse("两条路径都失败时只返回 false，不能盖住取消播报", deleted)
    }
}