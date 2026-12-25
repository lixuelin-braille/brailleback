/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描 PDF 逐页识别的纯文本约定：
 * - 缓存文件名固定 pNNNN.txt（4 位补零，翻页时人眼/日志都能对上）；
 * - 整本拼文本时每页前加一行「第 N 页」，这里的 N 是 PDF 文件里的页序，
 *   跳页也按它定位；书页自己印的页码、页眉会被清掉，免得和它混在一起；
 *   空页只留 PDF 页码行，不编造「此页无内容」之类的解释。
 */

package com.linxi.brailleback.ocr

import com.linxi.brailleback.PdfParagraphs

internal object PdfOcrPages {

    /** 0 起页号 → p0001.txt。 */
    fun cacheName(pageIndex: Int): String = "p%04d.txt".format(pageIndex + 1)

    /** 从 URI 末段或文件名里取书名（去掉路径和扩展名），供清页眉比对。 */
    fun titleFromPath(path: String?): String? {
        val name = path?.trim().orEmpty()
            .substringAfterLast('/')
            .substringAfterLast('\\')
        if (name.isEmpty()) return null
        return name.substringBeforeLast('.', name).trim().takeIf { it.isNotEmpty() }
    }

    /**
     * 把逐页结果拼成一本连续文本。
     *
     * OCR 给的是视觉行，阅读器又按「非空行即一段」处理汉字正文；每页正文先清掉
     * 书页自己印的页码、章节号与重复页眉，再经 [PdfParagraphs.rebuild] 把书本
     * 版面的硬换行拼回段落，最后拼上 PDF 页码行。旧缓存里仍是逐行文本，也在这里
     * 统一处理，不用把已认过的页重新识别一遍。
     * 页与页之间空一行；页码行不带方括号，读屏和盲文都按普通句子读。
     */
    fun join(pages: List<Pair<Int, String>>, bookTitle: String? = null): String = pages
        .sortedBy { it.first }
        .joinToString("\n\n") { (index, text) ->
            val body = cleanBody(text, bookTitle)
            if (body.isEmpty()) "第 ${index + 1} 页" else "第 ${index + 1} 页\n$body"
        }

    /**
     * 清掉扫描页上不属于正文的版心外杂字，再把视觉行拼成段落：
     * - 页首页尾独占一行的纯数字印刷页码；
     * - 页首独占一行、跟书名相近的页眉（OCR 经常认错一两个字）；
     * - 页首的章节号（如单独一个 1、2）并到下一行正文前，不单独占一段。
     */
    private fun cleanBody(text: String, bookTitle: String?): String {
        val lines = text.lines().map { it.trim() }.toMutableList()
        while (lines.isNotEmpty() && lines.first().isEmpty()) lines.removeAt(0)
        while (lines.isNotEmpty() && lines.last().isEmpty()) lines.removeAt(lines.lastIndex)
        if (lines.size > 1 && isPrintedPageNumber(lines.last(), atEnd = true)) {
            lines.removeAt(lines.lastIndex)
        }
        if (lines.size > 1 && isPrintedPageNumber(lines.first(), atEnd = false)) {
            lines.removeAt(0)
        }
        val title = bookTitle?.takeIf { it.isNotBlank() }
        if (title != null && lines.size >= 6 && isRunningTitle(lines.first(), title)) {
            lines.removeAt(0)
        }
        if (lines.size >= 2 && isChapterNumber(lines.first())) {
            lines[0] = lines[0] + " " + lines[1]
            lines.removeAt(1)
        }
        return PdfParagraphs.rebuild(lines.joinToString("\n"))
    }

    /** 书页自己的印刷页码：独占一行的 1–4 位数字；页首只认 2–4 位，免得误删章节号。 */
    private fun isPrintedPageNumber(line: String, atEnd: Boolean): Boolean {
        if (line.isEmpty() || line.length > 4 || line.any { !it.isDigit() }) return false
        return atEnd || line.length >= 2
    }

    /** 页首标题号：1–3 位数字，跟下一行正文并成一段。 */
    private fun isChapterNumber(line: String): Boolean =
        line.length in 1..3 && line.all { it.isDigit() }

    /** 页眉书名：短行、无句末标点，且和书名有足够的共同字（容忍 OCR 错字）。 */
    private fun isRunningTitle(line: String, bookTitle: String): Boolean {
        val cleanLine = line.filter { it.isLetterOrDigit() }
        val cleanTitle = bookTitle.filter { it.isLetterOrDigit() }
        if (cleanLine.length < 2 || cleanTitle.length < 2) return false
        if (cleanLine.length > maxOf(cleanTitle.length + 2, 6)) return false
        if (cleanLine.any { it in "。！？；：，,.!?;:" }) return false
        val pool = cleanTitle.toMutableList()
        var common = 0
        for (ch in cleanLine) {
            val at = pool.indexOf(ch)
            if (at >= 0) {
                common++
                pool.removeAt(at)
            }
        }
        return common >= 2 && common * 2 >= cleanTitle.length
    }

    /**
     * 已识别各页在拼合文本里的起点（0 起字符下标），按第 1、2、3……页顺序返回。
     *
     * 只认 [join] 自己写出的页码行：页与页之间空一行，所以除了第一页之外，
     * 页码行必须正好位于 `\n\n` 之后。这样正文里恰好出现一行“第 2 页”也不会抢着当页界。
     * 跳原 PDF 页码时用它查起点，不另存一套会跟正文走散的索引。
     */
    fun pageStarts(text: String): IntArray {
        val out = ArrayList<Int>()
        var pos = 0
        var expected = 1
        while (pos <= text.length) {
            val lineEnd = text.indexOf('\n', pos).let { if (it < 0) text.length else it }
            val line = text.substring(pos, lineEnd).trim()
            val atBoundary = pos == 0 ||
                (pos >= 2 && text[pos - 2] == '\n' && text[pos - 1] == '\n')
            if (atBoundary && line == "第 $expected 页") {
                out.add(pos)
                expected++
            }
            if (lineEnd >= text.length) break
            pos = lineEnd + 1
        }
        return out.toIntArray()
    }
}
