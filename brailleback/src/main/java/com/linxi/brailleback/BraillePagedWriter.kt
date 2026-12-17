/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 分页产出器：把阅读流按版面**一页一页**交给调用方，而不是先拼出整本书的字符串。
 *
 * 为什么要有它：批量导出几十本上百本时，原来的 `BrailleExporter.exportBrf` 会同时持有
 * 「全部原始行 + 全部折行结果 + 整份输出字符串」三份大对象，一本 70 万字节的书就吃掉
 * 好几 MB 堆；改成逐页交给写盘侧之后，常驻内存只剩「源流 + 一页」，大书不再随书数累积。
 *
 * 字节必须与 `exportBrf` 完全一致，口径照抄它：
 * - 页内行之间是 CRLF；页文本本身不带首尾换行，页与页之间的分隔是「换页符 FF + CRLF」；
 * - 首行页眉时页眉占一行，正文容量 = 每页行数 − 1（保底 1 行）；
 * 等价性由 `BraillePagedWriterTest` 逐字节对比钉住：把页用 FF+CRLF 拼回去必须与 `export()` 一致。
 */

package com.linxi.brailleback

/**
 * 逐页产出 BRF 的一行行内容。
 *
 * [sink] 每满一页调用一次，参数是这一页的完整文本（不含页间 FF）。
 */
internal class BraillePagedWriter(
    private val geometry: PageGeometry,
    private val wrapMode: BrailleWrapMode,
    private val rules: BrailleBreakRules? = null,
    private val pageHeader: ((Int) -> String)? = null,
    private val listCells: Set<Int> = emptySet(),
    /**
     * 协作式取消检查：在段落 / 分页边界回调，返回真即中止产出。
     * 为 null 时不检查（旧调用方默认行为）。取消时抛 [ExportCancelledException]，
     * 由调用方决定清理与播报口径。
     */
    private val isCancelled: (() -> Boolean)? = null,
    /** 进度回调：按已处理的源字符数周期通知（约每 4096 字符一次，finish 时补一次）。 */
    private val onProgress: ((processedChars: Int) -> Unit)? = null,
    private val sink: (pageIndex: Int, text: String) -> Unit,
) {

    private var processedChars = 0
    private var sinceProgress = 0

    /** 不可映射点位（八点或 NABCC 表外）计数，BRF 里回写成 `?`。 */
    var unmappable: Int = 0
        private set

    /** 混进来的明眼字符数（丢弃，但计数给体检看）。 */
    var dropped: Int = 0
        private set

    /** 八点点位数。 */
    var eightDot: Int = 0
        private set

    private val page = StringBuilder()
    private var linesInPage = 0
    private var pageIndex = 0
    private var cellsBefore = 0
    private val line = StringBuilder()

    private val contentLines: Int =
        if (pageHeader == null) {
            geometry.linesPerPage
        } else {
            (geometry.linesPerPage - 1).coerceAtLeast(1)
        }

    /** 喂入一条阅读流；可以分多次喂，行不会跨块丢失（未闭合的行留在缓冲里）。 */
    fun feed(stream: CharSequence) {
        for (c in stream) {
            processedChars++
            if (onProgress != null && ++sinceProgress >= PROGRESS_BATCH_CHARS) {
                onProgress.invoke(processedChars)
                sinceProgress = 0
            }
            when {
                c == '\n' -> flushRawLine()
                c == '\r' -> Unit
                c.code in 0x2800..0x28FF -> {
                    val dots = c.code - 0x2800
                    if (dots >= 64) eightDot++
                    val mask6 = dots and 0x3F
                    if (c == BLANK || mask6 == 0) {
                        line.append(' ')
                    } else {
                        val ascii = BrailleFileDecoder.dotsToAscii(mask6)
                        if (ascii == null) {
                            unmappable++
                            line.append('?')
                        } else {
                            line.append(ascii)
                        }
                    }
                    cellsBefore++
                }
                else -> dropped++
            }
        }
    }

    /** 收尾：把未闭合的行与未满的一页交出去。 */
    fun finish() {
        flushRawLine()
        if (linesInPage > 0 || pageIndex == 0) flushPage()
        onProgress?.invoke(processedChars)
    }

    private fun flushRawLine() {
        checkCancelled()
        val raw = line.toString()
        line.clear()
        val firstCell = cellsBefore - raw.length
        val indent = listIndentFor(raw, firstCell, ' ', listCells, geometry.columns)
        val body = if (indent.isEmpty()) raw else raw.substring(raw.indexOfFirst { it != ' ' })
        val bodyStart = firstCell + (raw.length - body.length)
        val wrapped = BrailleLineWrap.wrap(
            body, geometry.columns, wrapMode, ' ', rules, bodyStart, indent)
        wrapped.forEach { appendWrapped(it) }
    }

    private fun appendWrapped(text: String) {
        if (linesInPage == 0 && pageHeader != null) {
            page.append(brfPageHeader(pageHeader(pageIndex + 1), geometry.columns))
            page.append(CRLF)
        } else if (linesInPage > 0) {
            page.append(CRLF)
        }
        page.append(text)
        linesInPage++
        if (linesInPage >= contentLines) flushPage()
    }

    private fun flushPage() {
        if (page.isEmpty()) return
        checkCancelled()
        sink(pageIndex, page.toString())
        pageIndex++
        page.setLength(0)
        linesInPage = 0
    }

    /**
     * 列表项行的悬垂缩进前缀：与 `BrailleExporter.listIndentFor` 同一口径。
     * 这里复制一份是因为那个函数在导出器里是私有的，而两处必须逐字一致——
     * 等价性测试会同时对比行内容，改一处漏另一处会立刻红。
     */
    private fun listIndentFor(
        raw: String,
        firstCell: Int,
        blank: Char,
        listCells: Set<Int>,
        columns: Int,
    ): String {
        if (listCells.isEmpty() || columns <= ListIndent.CELLS + 1) return ""
        var i = 0
        while (i < raw.length && raw[i] == blank) i++
        if (i >= raw.length || firstCell + i !in listCells) return ""
        return blank.toString().repeat(ListIndent.CELLS)
    }

    /** 页眉一行：与 `BrailleExporter.brfPageHeader` 同一口径（NABCC 回写 + 居中 + 截断）。 */
    private fun brfPageHeader(cells: String, columns: Int): String {
        val sb = StringBuilder(cells.length)
        for (c in cells) {
            when {
                c.code in 0x2801..0x28FF ->
                    sb.append(BrailleFileDecoder.dotsToAscii(c.code - 0x2800) ?: '?')
                c == ' ' -> sb.append(' ')
                else -> Unit
            }
        }
        if (sb.length > columns) return sb.substring(0, columns)
        val pad = (columns - sb.length) / 2
        return " ".repeat(pad) + sb
    }

    private fun checkCancelled() {
        if (isCancelled != null && isCancelled.invoke()) throw ExportCancelledException()
    }

    private companion object {
        const val CRLF = "\r\n"
        const val BLANK = '\u2800'
        const val PROGRESS_BATCH_CHARS = 4096
    }
}
