/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「导出为盲文」纯 JVM 编码层：折行、分页、点位回写、文件名清洗与两类计数
 * 全部在这里，不依赖 Android，便于单测直接打。Activity 侧只留薄封装：
 * 弹格式/版面菜单、起 SAF 文档、后台线程编码写盘、主线程弹窗/播报。
 *
 * 导出源就是阅读器的全书 Unicode 盲文阅读流（mStream），不重跑翻译、不做分词。
 */

package com.linxi.brailleback

/**
 * 导出版面几何：每行方数、每页数行数，可选页边距。
 *
 * 默认 [Default] 30 方 / 25 行：按用户要求把打印默认行宽从 40 方改成 30 方。
 * 40 方 × 25 行仍作为刻印机常用版面保留在预设里，并继续用旧基线
 * （`export_baseline/sample.*`）按显式几何逐字节校验编码层没有漂移。
 */
data class PageGeometry(
    val columns: Int,
    val linesPerPage: Int,
    val margin: Int? = null,
) {
    init {
        require(columns > 0) { "columns must be > 0" }
        require(linesPerPage > 0) { "linesPerPage must be > 0" }
    }

    companion object {
        /**
         * 每行方数的规范上限：**40 方**。
         *
         * 中文盲文版式最宽就是 40 方一行，没有更宽的标准版面；40 方以上
         * 不能再「越宽越好」，只能是把内容排在左 40 格，余下的格子空着
         * （或日后做左右分栏）。
         *
         * 这个数此前分散在三处且互不一致：显示侧 4096（只判驱动误报）、
         * 导出自定义 40、导出跟随设备 80。同一个设备能排出三种宽度，
         * 所以收到这里做单一来源，凡是「每行多少方」都取它。
         */
        const val MAX_COLUMNS = 40

        /** 默认版面：30 方 × 25 行（打印默认；40 方见 [PRESET_COLUMNS]）。 */
        val Default = PageGeometry(30, 25)

        /** 可选每行方数预设，全部不超过 [MAX_COLUMNS]。 */
        val PRESET_COLUMNS = listOf(20, 30, 32, 40)

        /** 可选每页数行预设。 */
        val PRESET_LINES = listOf(20, 25, 28)

        /**
         * 国标书页常用版面：26/27 行这一档是印刷厂排盲文书时的常见值，
         * 但和 [PRESET_LINES] 的 20/25/28 三档都对不上，只能进自定义手填。
         * 这里单列两条，让菜单里有一项能直接念出来，也不把固定项从 12 涨到 20。
         *
         * 只放最常用的两种组合；其它方数 × 26/27 行仍走「自定义」。
         */
        val STANDARD_LAYOUTS = listOf(PageGeometry(30, 27), PageGeometry(32, 26))
    }
}

/** 盲文导出格式。 */
enum class BrailleExportFormat(val extension: String, val mime: String) {
    BRF("brf", "application/octet-stream"),
    BRL("brl", "text/plain"),
    UNICODE_TXT("txt", "text/plain"),

    /**
     * 汉字版：把盲文逐词反译成汉字，写 UTF-8 纯文本。
     *
     * 与 [UNICODE_TXT] 的区别是「解不解码」：那个仍是盲文（只是换了个编码），
     * 这个是给明眼老师、家长和作业用的汉字。不排版、不分页、不折行——
     * 反译结果是普通文字，按方数折行只会把句子切碎。走独立的写盘路径
     * （`ReaderExport.startHanziExport`），不经过 [export]。
     */
    HANZI_TXT("txt", "text/plain"),

    /**
     * 原文件另存：不解码、不折行、不转码，逐字节复制当前书的源文件。
     *
     * [extension] 留空——原文件的扩展名跟着源文件名走（可能是 .brf、.bdo、.docx），
     * 不在枚举里写死；文件名由 `originalExportName` 按源文件名拼。
     */
    ORIGINAL("", "application/octet-stream"),

    /**
     * 目录页：单独的 BRF 文件，「标题 + 引导点 + 页码」，页码引用正文导出后的页码。
     *
     * 不插进正文——插进去要重算全书页码（两遍排版），正文就必须跟着变。
     * 走独立的写盘路径（`ReaderExport.startTocExport`），不经过 [export]。
     */
    TOC_BRF("brf", "application/octet-stream"),
}

/**
 * 折行方式。
 *
 * - [WORD]（默认）：只在空方处断行，行尾保留该空方；整行没有空方才按方数硬切。
 *   中文经分词后每两个词之间有一个空方，因此不会把词或音节劈开。
 * - [CELL]：改造前的纯方数硬切，每满列数一刀；保留它只为与旧基线逐字节对照。
 * - [NONE]：完全不折行，一段就是一行。阅读流里的换行是装载时按点显器方数
 *   重排的结果，选它等于「行宽跟着点显器走」，适合原书本来就是固定行宽、
 *   或要拿去给同宽设备/刻印机继续排的场景。
 */
enum class BrailleWrapMode {
    WORD,
    CELL,
    NONE,
}

/**
 * 折行内核：把一段不含换行的盲文串切成不超过 [columns] 方的行。
 *
 * 纯逻辑、无依赖，BRF（空方已回写成空格）与 BRL（空方仍是 U+2800）共用，
 * 只把「哪个字符算空方」通过 [blank] 传进来。
 */
internal object BrailleLineWrap {

    /** 兼容旧行为的空格判定不在这里，调用方给 [blank]。 */
    fun wrap(
        raw: String,
        columns: Int,
        mode: BrailleWrapMode,
        blank: Char,
        rules: BrailleBreakRules? = null,
        cellOffset: Int = 0,
        indent: String = "",
    ): List<String> {
        require(columns > 0) { "columns must be > 0" }
        // 悬垂缩进：列表项的每一行都从同一级缩进起头（首行与回行一致）。
        // 缩进本身占方，所以每行可放正文的宽度是 columns - indent.length。
        require(columns > indent.length) { "indent must leave room for content" }
        // 不折行：整段原样一行交出去。段落里本来就没有换行符，所以这里
        // 返回的单行等于「保留阅读流里原有的段落换行」。
        if (mode == BrailleWrapMode.NONE) return listOf(indent + raw)
        val width = columns - indent.length
        val out = ArrayList<String>()
        var start = 0
        while (start < raw.length) {
            val limit = minOf(start + width, raw.length)
            if (limit >= raw.length) {
                out.add(indent + raw.substring(start))
                break
            }
            var cut = limit
            if (mode == BrailleWrapMode.WORD) {
                // 行首连续的空方（缩进）不算断点，否则会切出一行几乎空白的行。
                var firstReal = start
                while (firstReal < limit && raw[firstReal] == blank) firstReal++
                // 从窗口末端往回找最近的空方；找不到（整窗都是实方）就退到
                // 音节边界，绝不能把「声母格 | 韵母格」切到两行。
                var blankAt = limit - 1
                while (blankAt > firstReal && raw[blankAt] != blank) blankAt--
                if (blankAt > firstReal && raw[blankAt] == blank) {
                    // 断点后连着几个空方就一起收进本行，下一行从实字符开始；
                    // 但不越过窗口右边界，保证每行不超过 columns 方。
                    cut = blankAt + 1
                    while (cut < limit && raw[cut] == blank) cut++
                } else if (rules != null) {
                    // 长连写块（5~9 字成语等）没有空方可断：退到最近的音节起点。
                    var p = limit
                    while (p > firstReal && !rules.isSyllableStart(cellOffset + p)) p--
                    if (p > firstReal && p < limit) cut = p
                }
            }
            if (rules != null) {
                // 避头尾对两种折行都要生效：CELL 模式是用户关掉「按词折行」后的
                // 真实导出口径，硬切同样不该把闭标点留在行首。
                cut = retreatForPunctuation(raw, start, cut, blank, rules, cellOffset)
            }
            out.add(indent + raw.substring(start, cut))
            start = cut
        }
        return out
    }

    /**
     * 避头点 / 避尾点：把断点往前挪到上一个空方。
     *
     * 只能在导出路径做「往前退」，不能像显示路径那样把标点收进上一行——BRF
     * 每行有硬性方数上限，行尾多收一格就超宽。退到上一个空方既保住行宽，
     * 又保证下一行行首不是闭标点、本行行尾不是开括号。
     *
     * 三种情况保持原断点：
     * - 规则表没覆盖到这一格（盲文文件导出、无原文）；
     * - 窗口里没有更早的空方可退（一整块长连写）：宁可让标点落在行首，
     *   也不能不前进，负责会死循环并吞内容；
     * - 退到的那一格与本行起点之间没有实方（行首就是标点）。
     */
    private fun retreatForPunctuation(
        raw: String,
        start: Int,
        initialCut: Int,
        blank: Char,
        rules: BrailleBreakRules,
        cellOffset: Int,
    ): Int {
        var cut = initialCut
        var guard = 0
        while (guard++ <= raw.length) {
            val badStart = cut < raw.length && rules.forbidsLineStart(cellOffset + cut)
            val badEnd = cut > start && rules.forbidsLineEnd(cellOffset + cut - 1)
            if (!badStart && !badEnd) {
                return cut
            }
            // 往前找更早的空方作为新断点。必须从 cut-2 开始找：cut 本身就是
            // 「某个空方 + 1」，从 cut-1 找会立刻找回同一个空方，退不动。
            var p = cut - 2
            while (p > start && raw[p] != blank) p--
            if (p <= start || raw[p] != blank) {
                return initialCut
            }
            var next = p + 1
            while (next < cut && raw[next] == blank) next++
            if (next >= cut) {
                return initialCut
            }
            // 退到这一格后本行只剩空方（行首缩进比断点还长）：退过去等于造出
            // 一整行空白，比标点落在行首更糟，宁可保留原断点。
            if ((start until next).all { raw[it] == blank }) {
                return initialCut
            }
            cut = next
        }
        return cut
    }
}

/** 导出结果：编码后的文本与三类计数。 */
data class BrailleExportResult(
    val content: String,
    val unmappableCells: Int,
    val droppedChars: Int,
    val eightDotCells: Int = 0,
)

/**
 * 协作式取消：导出循环在段落 / 分页边界发现 [BraillePagedWriter.isCancelled]
 * （或流式编码器的同等检查）返回真时抛出。不是编码错误，调用方应按「用户取消」
 * 播报，而不是按「导出失败」处理。
 */
internal class ExportCancelledException : RuntimeException("导出已取消")

object BrailleExporter {

    private const val FORM_FEED = '\u000C'
    private const val CRLF = "\r\n"
    private const val BLANK = '\u2800'

    /** 文本流式分批交给 sink 的字符数；同时是取消检查的粒度。 */
    private const val TXT_BATCH_CHARS = 4096

    /**
     * 把阅读流 [stream] 按 [format] 编码，版面取 [geometry]。
     *
     * 折行方式 [wrapMode] 默认按词断：逐行在空方处断，行尾留一个空方；
     * 整行找不到空方（超长词、长英文数字串）才按方数硬切。
     * 传 [BrailleWrapMode.CELL] 可回到改造前的纯方数硬切，用于字节基线对照。
     *
     * 计数口径：
     * - unmappableCells：八点（点位 ≥64）或 NABCC 表外的盲方；BRF 回写成 `?`，
     *   BRL / 文本格式保留原字符但仍计数。
     * - droppedChars：混入的明眼字符（非盲文、非结构符），导出时丢弃并计数。
     */
    fun export(
        stream: String,
        format: BrailleExportFormat,
        geometry: PageGeometry = PageGeometry.Default,
        wrapMode: BrailleWrapMode = BrailleWrapMode.WORD,
        rules: BrailleBreakRules? = null,
        pageHeader: ((Int) -> String)? = null,
        listCells: Set<Int> = emptySet(),
    ): BrailleExportResult {
        // 阳光格式（U+E234～U+E273）先逐字换成 Unicode 盲文再编码：
        // 阅读流按点心点位发到点显器没问题，但写盘侧只认 U+2800 系列，
        // 不转码会把整本书当作「明眼字符」全部丢弃。
        val source = normalizeStream(stream)
        return when (format) {
            BrailleExportFormat.BRF ->
                exportBrf(source, geometry, wrapMode, rules, pageHeader, listCells)
            BrailleExportFormat.BRL -> exportBrl(source, geometry, wrapMode, rules, listCells)
            BrailleExportFormat.UNICODE_TXT -> exportUnicodeTxt(source)
            // 汉字版要过反译引擎，不是点位重排：走 ReaderExport.startHanziExport。
            BrailleExportFormat.HANZI_TXT ->
                error("汉字版走反译导出，不应调用 BrailleExporter.export")
            // 原文件另存不走编码层：字节原样复制在 ReaderExport.onOriginalExportUri。
            BrailleExportFormat.ORIGINAL ->
                error("原文件另存不经过编码层，不应调用 BrailleExporter.export")
            // 目录页是独立生成的一小份 BRF：走 ReaderExport.startTocExport。
            BrailleExportFormat.TOC_BRF ->
                error("目录导出走独立入口，不应调用 BrailleExporter.export")
        }
    }

    /**
     * 流式导出：成型的页 / 行 / 字符逐段交给 [sink]，不驻留整份输出串与整份字节数组。
     *
     * 折行、缩进、避头尾、页眉口径与 [export] 完全一致；区别只在产物落点——
     * 千万格级大书走这条路径时，堆里不再同时持有「全部原始行 + 全部折行结果 +
     * 整份输出串 + 整份字节数组」四份大对象。[isCancelled] 在段落 / 分页边界回调，
     * 返回真即抛 [ExportCancelledException] 中止；为 null 时不检查（旧调用方默认行为）。
     *
     * [sink] 收到的片段已带必要分隔（CRLF、FF+CRLF），调用方直接写盘即可。
     * 返回的 [BrailleExportResult.content] 为空串，只带三类计数；需要整份内容仍用 [export]。
     */
    @Suppress("LongParameterList")
    fun exportStreaming(
        stream: String,
        format: BrailleExportFormat,
        geometry: PageGeometry = PageGeometry.Default,
        wrapMode: BrailleWrapMode = BrailleWrapMode.WORD,
        rules: BrailleBreakRules? = null,
        pageHeader: ((Int) -> String)? = null,
        listCells: Set<Int> = emptySet(),
        isCancelled: (() -> Boolean)? = null,
        sink: (String) -> Unit,
    ): BrailleExportResult {
        val source = normalizeStream(stream)
        return when (format) {
            BrailleExportFormat.BRF ->
                exportStreamingBrf(source, geometry, wrapMode, rules, pageHeader, listCells, isCancelled, sink)
            BrailleExportFormat.BRL ->
                exportStreamingBrl(source, geometry, wrapMode, rules, listCells, isCancelled, sink)
            BrailleExportFormat.UNICODE_TXT -> exportStreamingTxt(source, isCancelled, sink)
            BrailleExportFormat.HANZI_TXT ->
                error("汉字版走反译导出，不应调用 BrailleExporter.exportStreaming")
            BrailleExportFormat.ORIGINAL ->
                error("原文件另存不经过编码层，不应调用 BrailleExporter.exportStreaming")
            BrailleExportFormat.TOC_BRF ->
                error("目录导出走独立入口，不应调用 BrailleExporter.exportStreaming")
        }
    }

    /** BRF 流式：逐页交给 [BraillePagedWriter]，页间补 FF+CRLF（与 [exportBrf] 分隔一致）。 */
    private fun exportStreamingBrf(
        source: String,
        geometry: PageGeometry,
        wrapMode: BrailleWrapMode,
        rules: BrailleBreakRules?,
        pageHeader: ((Int) -> String)?,
        listCells: Set<Int>,
        isCancelled: (() -> Boolean)?,
        sink: (String) -> Unit,
    ): BrailleExportResult {
        val pager = BraillePagedWriter(
            geometry = geometry,
            wrapMode = wrapMode,
            rules = rules,
            pageHeader = pageHeader,
            listCells = listCells,
            isCancelled = isCancelled,
        ) { index, text ->
            if (index > 0) sink("$FORM_FEED$CRLF")
            sink(text)
        }
        pager.feed(source)
        pager.finish()
        return BrailleExportResult("", pager.unmappable, pager.dropped, pager.eightDot)
    }

    /** BRL 流式：逐段折行后逐行交给 sink，行间 CRLF；计数口径同 [exportBrl]。 */
    private fun exportStreamingBrl(
        source: String,
        geometry: PageGeometry,
        wrapMode: BrailleWrapMode,
        rules: BrailleBreakRules?,
        listCells: Set<Int>,
        isCancelled: (() -> Boolean)?,
        sink: (String) -> Unit,
    ): BrailleExportResult {
        var dropped = 0
        var eightDot = 0
        var cellsBefore = 0
        var firstLine = true
        val line = StringBuilder()

        fun flushRawLine() {
            checkCancelled(isCancelled)
            val raw = line.toString()
            line.clear()
            val firstCell = cellsBefore - raw.length
            val indent = listIndentFor(raw, firstCell, BLANK, listCells, geometry.columns)
            val body = if (indent.isEmpty()) raw
            else raw.substring(raw.indexOfFirst { it != BLANK })
            val bodyStart = firstCell + (raw.length - body.length)
            val wrapped = BrailleLineWrap.wrap(
                body, geometry.columns, wrapMode, BLANK, rules, bodyStart, indent)
            wrapped.forEach { w ->
                if (!firstLine) sink(CRLF)
                sink(w)
                firstLine = false
            }
        }

        for (c in source) {
            when {
                c == '\n' -> flushRawLine()
                c == '\r' -> Unit
                c.code in 0x2800..0x28FF -> {
                    if (c.code - 0x2800 >= 64) eightDot++
                    line.append(c)
                    cellsBefore++
                }
                else -> dropped++
            }
        }
        flushRawLine()
        return BrailleExportResult("", 0, dropped, eightDot)
    }

    /** 文本流式：逐字符过滤后分批交给 sink；不折行、不插分页符，口径同 [exportUnicodeTxt]。 */
    private fun exportStreamingTxt(
        source: String,
        isCancelled: (() -> Boolean)?,
        sink: (String) -> Unit,
    ): BrailleExportResult {
        var dropped = 0
        var eightDot = 0
        val batch = StringBuilder()
        var sinceCheck = 0
        for (c in source) {
            when {
                c == '\n' || c == '\r' -> batch.append(c)
                c.code in 0x2800..0x28FF -> {
                    if (c.code - 0x2800 >= 64) eightDot++
                    batch.append(c)
                }
                else -> dropped++
            }
            if (++sinceCheck >= TXT_BATCH_CHARS) {
                checkCancelled(isCancelled)
                sink(batch.toString())
                batch.clear()
                sinceCheck = 0
            }
        }
        if (batch.isNotEmpty()) sink(batch.toString())
        return BrailleExportResult("", 0, dropped, eightDot)
    }

    private fun checkCancelled(isCancelled: (() -> Boolean)?) {
        if (isCancelled != null && isCancelled.invoke()) throw ExportCancelledException()
    }

    /**
     * 导出前的点位归一口径：阳光 PUA 盲文 → Unicode 盲文，其余原样。
     *
     * 一对一映射、长度不变，所以 [CellSource] 索引不会错位；对已经是
     * Unicode 盲文的流是恒等变换。导出与体检都从这里取同一份编码前的流，
     * 否则两边对「这本书有多少格」会给出不同答案。
     */
    fun normalizeStream(stream: String): String =
        BrailleFileDecoder.sunshineToUnicode(stream)

    /** BRF：Unicode 盲文回写 NABCC ASCII，按几何折行、CRLF、每 [linesPerPage] 行一个 FF。 */
    private fun exportBrf(
        stream: String,
        geometry: PageGeometry,
        wrapMode: BrailleWrapMode,
        rules: BrailleBreakRules? = null,
        pageHeader: ((Int) -> String)? = null,
        listCells: Set<Int> = emptySet(),
    ): BrailleExportResult {
        val lines = ArrayList<String>()
        // 每段的起始格号（不含段落换行）：避头尾规则表按格下标查，折行时必须
        // 知道这一段从第几格开始，否则跨段后会整体错位一格。
        val lineStarts = ArrayList<Int>()
        var cellsBefore = 0
        var unmappable = 0
        var dropped = 0
        var eightDot = 0
        val line = StringBuilder()

        fun flushLine() {
            lines.add(line.toString())
            lineStarts.add(cellsBefore - line.length)
            line.clear()
        }

        for (c in stream) {
            when {
                c == '\n' -> flushLine()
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
        flushLine()

        val wrapped = ArrayList<String>()
        for ((idx, raw) in lines.withIndex()) {
            // NABCC 侧空方已经回写成 ASCII 空格，按词断就以空格为断点。
            val indent = listIndentFor(raw, lineStarts[idx], ' ', listCells, geometry.columns)
            val body = if (indent.isEmpty()) raw else raw.substring(raw.indexOfFirst { it != ' ' })
            val bodyStart = lineStarts[idx] + (raw.length - body.length)
            wrapped += BrailleLineWrap.wrap(
                body, geometry.columns, wrapMode, ' ', rules, bodyStart, indent)
        }

        val sb = StringBuilder()
        if (pageHeader == null) {
            wrapped.forEachIndexed { idx, l ->
                if (idx > 0) sb.append(CRLF)
                sb.append(l)
                // 末页不挂尾 FF；满 linesPerPage 行且后面还有内容才插换页符。
                if ((idx + 1) % geometry.linesPerPage == 0 && idx != wrapped.lastIndex) {
                    sb.append(FORM_FEED)
                }
            }
        } else {
            // 页眉占每页第一行，正文容量相应少一行；只在导出路径生效，显示路径不动。
            // 页数极少（1~2 行一页）时保底留一行正文，否则整页只剩页码。
            val contentLines = (geometry.linesPerPage - 1).coerceAtLeast(1)
            wrapped.forEachIndexed { idx, l ->
                val lineInPage = idx % contentLines
                if (lineInPage == 0) {
                    if (idx > 0) sb.append(FORM_FEED).append(CRLF)
                    sb.append(brfPageHeader(pageHeader(idx / contentLines + 1), geometry.columns))
                    sb.append(CRLF)
                } else {
                    sb.append(CRLF)
                }
                sb.append(l)
            }
        }
        return BrailleExportResult(sb.toString(), unmappable, dropped, eightDot)
    }

    /**
     * 列表项行的悬垂缩进前缀：行首实方落在 [listCells] 里就返回两方空方，否则空串。
     *
     * 版面窄到放不下缩进（方数不超过两方）时不缩：宁可少一层缩进，也不能让
     * 正文一格都排不下。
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

    /**
     * 页眉一行：把 Unicode 盲文（U+2800 系列）按正文同一套 NABCC 映射写成 ASCII 盲文，
     * 并在方数内居中。超宽直接截断——页眉不能把版面撑破。
     */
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

    /** BRL：保留 Unicode 盲文不退化 ASCII，按几何折行、CRLF，不插 FF。 */
    private fun exportBrl(
        stream: String,
        geometry: PageGeometry,
        wrapMode: BrailleWrapMode,
        rules: BrailleBreakRules? = null,
        listCells: Set<Int> = emptySet(),
    ): BrailleExportResult {
        val lines = ArrayList<String>()
        val lineStarts = ArrayList<Int>()
        var cellsBefore = 0
        var dropped = 0
        var eightDot = 0
        val line = StringBuilder()

        fun flushLine() {
            lines.add(line.toString())
            lineStarts.add(cellsBefore - line.length)
            line.clear()
        }

        for (c in stream) {
            when {
                c == '\n' -> flushLine()
                c == '\r' -> Unit
                c.code in 0x2800..0x28FF -> {
                    if (c.code - 0x2800 >= 64) eightDot++
                    line.append(c)
                    cellsBefore++
                }
                else -> dropped++
            }
        }
        flushLine()

        val wrapped = ArrayList<String>()
        for ((idx, raw) in lines.withIndex()) {
            // BRL 保留原字符，空方仍是 U+2800，按词断就以它作断点。
            val indent = listIndentFor(raw, lineStarts[idx], BLANK, listCells, geometry.columns)
            val body = if (indent.isEmpty()) raw else raw.substring(raw.indexOfFirst { it != BLANK })
            val bodyStart = lineStarts[idx] + (raw.length - body.length)
            wrapped += BrailleLineWrap.wrap(
                body, geometry.columns, wrapMode, BLANK, rules, bodyStart, indent)
        }
        return BrailleExportResult(wrapped.joinToString(CRLF), 0, dropped, eightDot)
    }

    /** Unicode 文本：不折行，保留原有段落换行；明眼字符丢弃、八点计数。 */
    private fun exportUnicodeTxt(stream: String): BrailleExportResult {
        var dropped = 0
        var eightDot = 0
        val sb = StringBuilder()
        for (c in stream) {
            when {
                c == '\n' || c == '\r' -> sb.append(c)
                c.code in 0x2800..0x28FF -> {
                    if (c.code - 0x2800 >= 64) eightDot++
                    sb.append(c)
                }
                else -> dropped++
            }
        }
        return BrailleExportResult(sb.toString(), 0, dropped, eightDot)
    }

    /**
     * 预估导出版面总页数：按 [BrailleLineWrap.wrap] 的真实折行结果统计物理行数，
     * 再按 [PageGeometry.linesPerPage] 切页。供导出前预览播报「每行 N 方、每页 M 行、
     * 共 K 页」，不写盘、不改流。
     *
     * 折行口径必须与写盘 / 体检同一条内核：按词断、避头尾、悬垂缩进都按 wrap 的
     * 真实返回数行，否则播报页数会少于（或多于）文件里的实际页数。
     *
     * [pageNumbers] 为真时每页页眉占一行，正文容量是 `linesPerPage - 1`，
     * 页数必须按同一个容量算，否则播报的页数和文件里的页数对不上。
     * [rules] 为避头尾规则表；拿不到（盲文文件导出）时传 null，与写盘口径一致。
     */
    fun pageCount(
        stream: String,
        geometry: PageGeometry,
        wrapMode: BrailleWrapMode = BrailleWrapMode.WORD,
        pageNumbers: Boolean = false,
        listCells: Set<Int> = emptySet(),
        rules: BrailleBreakRules? = null,
    ): Int {
        val contentLines = if (pageNumbers) (geometry.linesPerPage - 1).coerceAtLeast(1)
        else geometry.linesPerPage
        var lines = 0
        var cell = 0
        for (raw in stream.split('\n')) {
            val paragraph = raw.trimEnd('\r')
            val indent = estimateIndent(paragraph, cell, listCells, geometry.columns)
            val body = if (indent.isEmpty()) paragraph else paragraph.trimStart(BLANK).trimStart(' ')
            val bodyStart = cell + (paragraph.length - body.length)
            lines += BrailleLineWrap.wrap(
                body, geometry.columns, wrapMode, BLANK, rules, bodyStart, indent).size
            cell += paragraph.length
        }
        if (lines == 0) lines = 1
        return (lines + contentLines - 1) / contentLines
    }

    /** 预估用的列表悬垂缩进：与导出器 / 体检适配层同一口径（行首实方落在列表格上才缩两方）。 */
    private fun estimateIndent(
        raw: String,
        firstCell: Int,
        listCells: Set<Int>,
        columns: Int,
    ): String {
        if (listCells.isEmpty() || columns <= ListIndent.CELLS + 1) return ""
        var i = 0
        while (i < raw.length && isEstimateIndentBlank(raw[i])) i++
        if (i >= raw.length || firstCell + i !in listCells) return ""
        return BLANK.toString().repeat(ListIndent.CELLS)
    }

    private fun isEstimateIndentBlank(c: Char): Boolean = c in ESTIMATE_INDENT_BLANKS

    private val ESTIMATE_INDENT_BLANKS = charArrayOf(BLANK, '\uE273', ' ', '\t')

    /**
     * 清洗导出文件名：去扩展名、非法字符替换为 `_`、去首尾空白；空结果兜底。
     * 不做截断（长度上限由 SAF 文件系统约束），只保证可作为文件名。
     */
    fun sanitizeFileName(name: String): String {
        var base = name.trim()
        val dot = base.lastIndexOf('.')
        if (dot > 0) base = base.substring(0, dot)
        val illegal = Regex("""[\\/:*?"<>|\p{Cntrl}]""")
        val cleaned = illegal.replace(base, "_").trim().trim('_')
        return cleaned.ifEmpty { "braille_export" }
    }
}
