/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 单本分卷写盘：命名、页间分隔符、三策略、以及「拼回去跟单本整本导出逐字节一致」。
 *
 * 这里用内存流替 SAF，所以能直接断言字节。三条容易写错的点：
 * 1. 不超过上限时名字必须还是 `书名.brf`（多出个 `-01` 会让用户以为拆坏了）；
 * 2. 卷内页之间是「FF + CRLF」，非末卷末尾补一个 FF——与拆分页「切点在 FF 之后」同口径；
 * 3. 撞名按三策略走：改名的必须真的换了名字，跳过的必须一个字都不写。
 */

package com.linxi.brailleback.batch

import com.linxi.brailleback.BrailleExportFormat
import com.linxi.brailleback.BrailleExporter
import com.linxi.brailleback.BrailleWrapMode
import com.linxi.brailleback.PageGeometry
import com.linxi.brailleback.export.DuplicatePolicy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

import java.io.ByteArrayOutputStream
import java.io.OutputStream

class BatchVolumeWriterTest {

    /** 内存里的「输出目录」：名字 → 字节，用来断言写了什么、写了几个文件。 */
    private class MemoryDir(val existing: Set<String> = emptySet()) {
        val files = LinkedHashMap<String, ByteArray>()
        val opened = ArrayList<String>()

        fun open(name: String): OutputStream? {
            if (name in existing && name !in files) {
                // 目录里已有同名文件：覆盖策略下会被替换，所以先占位成空。
                files[name] = ByteArray(0)
            }
            opened += name
            return object : ByteArrayOutputStream() {
                override fun close() {
                    super.close()
                    files[name] = toByteArray()
                }
            }
        }
    }

    private fun writer(
        dir: MemoryDir,
        baseName: String,
        pageLimit: Int,
        taken: MutableSet<String>,
        policy: DuplicatePolicy = DuplicatePolicy.RENAME,
        rule: String = "book_index",
    ) = BatchVolumeWriter(
        open = dir::open,
        baseName = baseName,
        pageLimit = pageLimit,
        nameRule = rule,
        policy = policy,
        taken = taken,
    )

    @Test
    fun `不超过上限时只用书名不带序号`() {
        val dir = MemoryDir()
        val taken = HashSet<String>()
        val w = writer(dir, "书.brf", pageLimit = 500, taken = taken)
        repeat(3) { w.accept("line$it") }
        assertTrue(w.finish())
        assertEquals(listOf("书.brf"), w.outputs)
        // 页与页之间是「FF + CRLF」（与整本导出的字节一致），不是普通换行。
        assertEquals(
            "line0\u000C\r\nline1\u000C\r\nline2",
            String(dir.files.getValue("书.brf"), Charsets.US_ASCII),
        )
        assertTrue("写出的名字要进 taken，批内后一本才不会撞", "书.brf" in taken)
    }

    @Test
    fun `超过上限按书名加序号分卷且卷尾停在换页符`() {
        val dir = MemoryDir()
        val w = writer(dir, "书.brf", pageLimit = 2, taken = HashSet())
        repeat(5) { w.accept("page$it") }
        assertTrue(w.finish())
        assertEquals(listOf("书-01.brf", "书-02.brf", "书-03.brf"), w.outputs)
        // 卷一：两页，页间 FF+CRLF，末尾补 FF（非末卷）。
        assertEquals(
            "page0\u000C\r\npage1\u000C",
            String(dir.files.getValue("书-01.brf"), Charsets.US_ASCII),
        )
        // 卷三（末卷）：只有一页，末尾不补 FF。
        assertEquals("page4", String(dir.files.getValue("书-03.brf"), Charsets.US_ASCII))
    }

    @Test
    fun `分卷内容拼回去等于单本整本导出`() {
        val geometry = PageGeometry(16, 4)
        val source = BrailleExporter.normalizeStream(
            (1..30).joinToString("\n") { "⠁⠃⠉⠙⠑⠋⠛⠓⠊⠚⠁⠃⠉⠙⠑⠋⠛⠓⠊⠚" },
        )
        // 整本导出的基准（不分卷）。
        val pages = ArrayList<String>()
        val pager = com.linxi.brailleback.BraillePagedWriter(
            geometry, BrailleWrapMode.CELL, null, null) { _, text -> pages += text }
        pager.feed(source)
        pager.finish()
        val whole = BrailleExporter.export(
            source, BrailleExportFormat.BRF, geometry, BrailleWrapMode.CELL,
            rules = null, pageHeader = null, listCells = emptySet())

        // 每卷 3 页切一遍，卷内按「FF + CRLF」拼、非末卷末尾补 FF。
        val dir = MemoryDir()
        val w = writer(dir, "书.brf", pageLimit = 3, taken = HashSet())
        pages.forEach { w.accept(it) }
        assertTrue(w.finish())
        assertEquals((pages.size + 2) / 3, w.outputs.size)

        val rebuilt = StringBuilder()
        w.outputs.forEachIndexed { index, name ->
            val text = String(dir.files.getValue(name), Charsets.US_ASCII)
            val body = if (index == w.outputs.lastIndex) text else text.dropLast(1)
            if (rebuilt.isNotEmpty()) rebuilt.append("\u000C\r\n")
            rebuilt.append(body)
        }
        assertEquals("分卷拼回去必须与整本导出逐字节一致", whole.content, rebuilt.toString())
    }

    @Test
    fun `只用书名规则下每卷同名按改名策略加序号`() {
        val dir = MemoryDir()
        val taken = HashSet<String>()
        val w = writer(dir, "书.brf", pageLimit = 1, taken = taken, rule = "book_only")
        w.accept("page0")
        w.accept("page1")
        assertTrue(w.finish())
        // 第一本叫「书.brf」，第二本撞名按改名策略变成「书-2.brf」。
        assertEquals(listOf("书.brf", "书-2.brf"), w.outputs)
    }

    @Test
    fun `跳过策略撞名时一个字都不写`() {
        val dir = MemoryDir(existing = setOf("书.brf"))
        val w = writer(dir, "书.brf", pageLimit = 0, taken = HashSet(setOf("书.brf")),
            policy = DuplicatePolicy.SKIP)
        w.accept("page0")
        assertFalse(w.finish())
        assertTrue(w.skipped)
        assertTrue(dir.files.isEmpty())
        assertTrue(w.outputs.isEmpty())
    }

    @Test
    fun `覆盖策略沿用原名且不算撞名跳过`() {
        val dir = MemoryDir(existing = setOf("书.brf"))
        val taken = HashSet(setOf("书.brf"))
        val w = writer(dir, "书.brf", pageLimit = 0, taken = taken,
            policy = DuplicatePolicy.OVERWRITE)
        w.accept("new-content")
        assertTrue(w.finish())
        assertFalse(w.skipped)
        assertEquals(listOf("书.brf"), w.outputs)
        // 目录里仍然只有一个文件，而且是这次写进去的内容。
        assertEquals(1, dir.files.size)
        assertEquals("new-content", String(dir.files.getValue("书.brf"), Charsets.US_ASCII))
    }

    @Test
    fun `一页都没有时不建空文件`() {
        val dir = MemoryDir()
        val w = writer(dir, "书.brf", pageLimit = 100, taken = HashSet())
        w.accept("only-page")
        assertTrue(w.finish())
        assertEquals(1, dir.files.size)
    }
}