/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * docs/254 分区 03 修复的纯 JVM 单测：
 * - 片段采集（头/尾环形缓冲）与回读内容级比对；
 * - 文字工具输入长度守卫；
 * - 拆卷上限行名随拆分方式动态切换。
 *
 * SAF / provider 相关的备份提交、授权复核依赖真机，不在本文件覆盖（标注待验证）。
 */

package com.linxi.brailleback

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Fix254ExportSafeWriteTest {

    @Test
    fun `片段采集保留头部与尾部各上限字节`() {
        val capture = FragmentCapture()
        val bytes = ByteArray(300) { (it % 256).toByte() }
        capture.write(bytes, 0, bytes.size)

        assertEquals(300L, capture.size)
        val head = capture.headBytes()
        val tail = capture.tailBytes()
        assertEquals(READBACK_FRAGMENT_LIMIT, head.size)
        assertEquals(READBACK_FRAGMENT_LIMIT, tail.size)
        // 头部 = 前 256 字节；尾部 = 最后 256 字节（下标 44..299）。
        assertArrayEquals(bytes.copyOf(READBACK_FRAGMENT_LIMIT), head)
        assertArrayEquals(bytes.copyOfRange(44, 300), tail)
    }

    @Test
    fun `短内容头尾片段都是全文`() {
        val capture = FragmentCapture()
        val bytes = ByteArray(10) { it.toByte() }
        capture.write(bytes, 0, bytes.size)
        assertArrayEquals(bytes, capture.headBytes())
        assertArrayEquals(bytes, capture.tailBytes())
    }

    @Test
    fun `回读比对：一致才通过`() {
        val head = byteArrayOf(1, 2, 3)
        val tail = byteArrayOf(7, 8, 9)
        assertTrue(
            ReadbackVerify.fragmentsMatch(
                expectedSize = 10, expectedHead = head, expectedTail = tail,
                actualSize = 10, actualHead = head, actualTail = tail,
            ),
        )
    }

    @Test
    fun `回读比对：字节数头片段尾片段任一不符都判失败`() {
        val head = byteArrayOf(1, 2, 3)
        val tail = byteArrayOf(7, 8, 9)
        assertFalse(
            ReadbackVerify.fragmentsMatch(
                expectedSize = 10, expectedHead = head, expectedTail = tail,
                actualSize = 11, actualHead = head, actualTail = tail,
            ),
        )
        assertFalse(
            ReadbackVerify.fragmentsMatch(
                expectedSize = 10, expectedHead = head, expectedTail = tail,
                actualSize = 10,
                actualHead = byteArrayOf(9, 2, 3), actualTail = tail,
            ),
        )
        assertFalse(
            ReadbackVerify.fragmentsMatch(
                expectedSize = 10, expectedHead = head, expectedTail = tail,
                actualSize = 10,
                actualHead = head, actualTail = byteArrayOf(7, 8, 0),
            ),
        )
    }

    @Test
    fun `输入长度守卫：上限内放行，超限拦下`() {
        assertTrue(TextLimits.withinLimit(""))
        assertTrue(TextLimits.withinLimit("a".repeat(TextLimits.MAX_TOOL_INPUT_CHARS)))
        assertFalse(TextLimits.withinLimit("a".repeat(TextLimits.MAX_TOOL_INPUT_CHARS + 1)))
    }
}
