/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.googlecode.eyesfree.braille.service.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 换行在中文盲文表里到底占几格。
 *
 * 这件事直接决定「空一行」在单行点显器上值不值得：换行若不占格，
 * 段落间的空行在盲文流里根本摸不到；若占格，每个换行就是 1 个空方，
 * 「空一行」＝ 2 个空方。
 *
 * 实测结论（本测试锁住）：`zhcn-g1.ctb` 经 `en-ueb-chardefs.uti` →
 * `spaces.uti` 定义 `space \x000a 0  LINE FEED (LF)`，即**换行占 1 个
 * 空方**。源码依据：[liblouis] `lou_translateString.c` 的 `putCharacter` →
 * `undefinedCharacter` → `for_updatePositions(..., dotslen=1, ...)`，
 * `space` 规则每字符产生且仅产生 1 个点位，点位 0 就是空方。
 *
 * 为什么需要这个测试：换表（比如引入 compress.cti 或 controlchars.cti）
 * 会把换行改成别的点位或改变占位，届时「空行」的代价与可读性都会变，
 * 而排版代码里没有任何断言会发现这件事。
 */
class TableLineFeedTest {

    private val tableDir = "jni/liblouiswrapper/liblouis/tables"

    private fun locate(name: String): File? = listOf(
        "$tableDir/$name",
        "service/$tableDir/$name",
        "../service/$tableDir/$name",
        "src/main/assets/$name",
    ).map(::File).firstOrNull { it.isFile }

    /** 递归展开 include 链，返回所有有效行（去注释）。 */
    private fun expand(name: String, seen: MutableSet<String> = HashSet()): List<String> {
        if (!seen.add(name)) {
            return emptyList()
        }
        val file = locate(name) ?: return emptyList()
        val out = ArrayList<String>()
        for (raw in file.readLines()) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) {
                continue
            }
            if (line.startsWith("include ")) {
                val inc = line.removePrefix("include ").trim().substringBefore(' ')
                out += expand(inc, seen)
            } else {
                out += line
            }
        }
        return out
    }

    private val spaceLf = Regex("""^space\s+\\x000[aA]\s+0\b""")
    private val signLf = Regex("""^sign\s+\\x000[aA]\s+""")

    @Test
    fun tableLoadsAtAll() {
        // 前提自检：表没找到时后面几条会「空断言」通过，必须先卡住。
        assertTrue("未找到 zhcn-g1.ctb，路径约定变了", locate("zhcn-g1.ctb") != null)
        assertTrue("include 链展开为空", expand("zhcn-g1.ctb").size > 100)
    }

    @Test
    fun lineFeedIsExactlyOneBlankCell() {
        val lines = expand("zhcn-g1.ctb")
        val defs = lines.filter { spaceLf.containsMatchIn(it) }
        assertEquals(
            "换行应恰好有一条 space 定义（多一条会让空行代价翻倍）：$defs",
            1, defs.size)
        assertTrue(
            "换行不能定义成可见点位，否则空行会变成一排摸得到的点：$defs",
            defs.none { signLf.containsMatchIn(it) })
    }

    @Test
    fun undefinedCharactersAlsoCollapseToBlank() {
        val lines = expand("zhcn-g1.ctb")
        assertTrue(
            "未定义字符应兜底成空方（undefined 0），否则正文里混进的控制字符会变成可见点",
            lines.any { it.trim() == "undefined 0" })
    }
}
