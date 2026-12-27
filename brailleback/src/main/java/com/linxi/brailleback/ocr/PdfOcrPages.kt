/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描 PDF 逐页识别的纯文本约定：
 * - 缓存文件名固定 pNNNN.txt（4 位补零，翻页时人眼/日志都能对上）；
 * - 整本拼文本时只把各页正文按顺序接起来，不再往正文里塞「第 N 页」行；
 *   每页起点由 [joinWithPageStarts] 另行返回，阅读器用它做原 PDF 跳页；
 * - 书页自己印的页码、页眉会被清掉；跨页被截断的句子会拼回同一段。
 */

package com.linxi.brailleback.ocr

import com.linxi.brailleback.PdfParagraphs
import com.linxi.brailleback.reader.ReaderChapters

/** 拼好的正文 + 每个输入页在正文里的起点（无字页取下一处有字页的起点）。 */
internal data class PdfOcrText(
    val text: String,
    val pageStarts: IntArray,
)

internal object PdfOcrPages {

    /** 0 起页号 → p0001.txt。 */
    fun cacheName(pageIndex: Int): String = "p%04d.txt".format(pageIndex + 1)

    /**
     * 从第 1 页（下标 0）起连续已缓存的页；中间缺一页就停。
     *
     * 直接打开已读扫描件时只能拿这一段拼正文：后面的文字层页/零散缓存若跳过缺口
     * 一起拼进来，页起点和原 PDF 页码就会错位。
     */
    fun contiguousPrefix(pages: List<Pair<Int, String>>): List<Pair<Int, String>> {
        val sorted = pages.sortedBy { it.first }
        val out = ArrayList<Pair<Int, String>>()
        var expect = 0
        for (page in sorted) {
            if (page.first != expect) break
            out += page
            expect++
        }
        return out
    }

    /** 从 URI 末段或文件名里取书名（去掉路径和扩展名），供清页眉比对。 */
    fun titleFromPath(path: String?): String? {
        val name = path?.trim().orEmpty()
            .substringAfterLast('/')
            .substringAfterLast('\\')
        if (name.isEmpty()) return null
        return name.substringBeforeLast('.', name).trim().takeIf { it.isNotEmpty() }
    }

    /**
     * 把逐页结果拼成一本连续文本，不把「第 N 页」塞进正文。
     *
     * OCR 给的是视觉行，阅读器又按「非空行即一段」处理汉字正文；每页正文先清掉
     * 书页自己印的页码、章节号与重复页眉，再经 [PdfParagraphs.rebuild] 把书本
     * 版面的硬换行拼回段落；跨页被截断的句子在这里一并接回同一段。
     * 旧缓存里仍是逐行文本，也在这里统一处理，不用把已认过的页重新识别一遍。
     */
    fun join(pages: List<Pair<Int, String>>, bookTitle: String? = null): String =
        joinWithPageStarts(pages, bookTitle).text

    /**
     * 同 [join]，同时给出每一页正文在拼好文本里的起始字符下标。
     *
     * 起点按输入页顺序返回；空页没有正文，起点记到下一处有字页的开头，
     * 免得跳到空页时落在上一页末尾。
     */
    fun joinWithPageStarts(
        pages: List<Pair<Int, String>>,
        bookTitle: String? = null,
    ): PdfOcrText {
        val sorted = pages.sortedBy { it.first }
        val out = StringBuilder()
        val starts = IntArray(sorted.size)
        val pendingEmpty = ArrayList<Int>()
        for ((pos, page) in sorted.withIndex()) {
            val body = cleanBody(page.second, bookTitle)
            if (body.isEmpty()) {
                pendingEmpty.add(pos)
                continue
            }
            val cut = body.indexOf("\n\n")
            val first = if (cut >= 0) body.substring(0, cut) else body
            val rest = if (cut >= 0) body.substring(cut + 2) else ""
            val previousTail = out.toString().substringAfterLast("\n\n")
            val merge = out.isNotEmpty() && shouldMergeAcrossPage(previousTail, first)
            if (merge) {
                starts[pos] = out.length
                out.append(first)
                if (rest.isNotEmpty()) out.append("\n\n").append(rest)
            } else {
                if (out.isNotEmpty()) out.append("\n\n")
                starts[pos] = out.length
                out.append(body)
            }
            for (empty in pendingEmpty) starts[empty] = starts[pos]
            pendingEmpty.clear()
        }
        for (empty in pendingEmpty) starts[empty] = out.length
        return PdfOcrText(out.toString(), starts)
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
        mergeHuiHeadingLines(lines)
        return PdfParagraphs.rebuild(lines.joinToString("\n"))
    }

    /** 把单独一行的「第X回」（容忍 OCR 插空格）和紧接的回目并成同一行。 */
    private fun mergeHuiHeadingLines(lines: MutableList<String>) {
        var i = 0
        while (i + 1 < lines.size) {
            val merged = ReaderChapters.mergeHuiHeadingLine(lines[i], lines[i + 1])
            if (merged == null) {
                i++
            } else {
                lines[i] = merged
                lines.removeAt(i + 1)
            }
        }
    }

    /**
     * 书页自己的印刷页码：独占一行的 1–4 位数字，或前言/目录常用的罗马数字（如 xxxiii）。
     * 页首只认 2 位以上的数字，免得误删单数字章节号。
     */
    private fun isPrintedPageNumber(line: String, atEnd: Boolean): Boolean {
        if (line.isEmpty() || line.length > 4 || line.any { !it.isDigit() }) {
            return line.length in 2..8 && line.all { it in "ivxlcdm" }
        }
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
        if (common >= 2 && common * 2 >= cleanTitle.length) return true
        // 书名被 OCR 认花时可能只剩最后一个字（如《出麦田记》的“记”）：
        // 页眉仍是页顶短行、无句读，长度也和书名接近；章节标题（“第一记”）不删。
        return common >= 1 &&
            cleanLine.last() == cleanTitle.last() &&
            cleanLine.length in (cleanTitle.length - 1)..(cleanTitle.length + 2) &&
            !looksLikeChapterHeading(cleanLine)
    }

    private fun looksLikeChapterHeading(line: String): Boolean {
        if (!line.startsWith("第")) return false
        var at = 1
        while (at < line.length && line[at].isWhitespace()) at++
        if (at >= line.length) return false
        return line[at].isDigit() || line[at] in "零〇一二三四五六七八九十百千万两"
    }

    /** 项目符号页首不并入上一句。 */
    private const val PAGE_BREAK_MARKERS = "·•●-—*"

    /** 下一页开头就是章节标题时，不能当上一页的续句粘过去；OCR 在编号里插空格也算。 */
    private val CHAPTER_START = Regex(
        "^\\s*第\\s*[0-9０-９零〇一二三四五六七八九十百千万两]" +
            "(?:\\s*[0-9０-９零〇一二三四五六七八九十百千万两])*\\s*" +
            "(?:[章节回话幕场课讲卷部篇集编辑册季]|单元|部分)",
    )

    /** 上一页最后一段没收尾（不是句号/问号等），下一页第一段就是同一句的后半截。 */
    private fun shouldMergeAcrossPage(previousTail: String, nextFirst: String): Boolean {
        val previous = previousTail.trimEnd()
        val next = nextFirst.trimStart()
        if (previous.isEmpty() || next.isEmpty()) return false
        if (next.first() in PAGE_BREAK_MARKERS) return false
        if (CHAPTER_START.containsMatchIn(next)) return false
        return !endsSentence(previous)
    }

    private fun endsSentence(text: String): Boolean {
        var i = text.lastIndex
        while (i >= 0 && text[i] in "”’」』》）)】\"'") i--
        if (i < 0) return false
        return text[i] in "。！？；：…!?;:."
    }

    /**
     * 旧版临时文本里的页码行起点（兼容旧 txt）；新版正文已经不再带「第 N 页」行。
     *
     * 只认 [join] 旧版写出的页码行：页与页之间空一行，所以除了第一页之外，
     * 页码行必须正好位于 `\n\n` 之后。这样正文里恰好出现一行“第 2 页”也不会抢着当页界。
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
