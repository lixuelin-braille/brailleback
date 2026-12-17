/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 体检适配层：把导出用的盲文阅读流重建成体检单要的「逐行 + 分页 + 逐行原文」中间态。
 *
 * 为什么必须用 BrailleLineWrap.wrap：BRF / BRL 写盘折行用的就是它，换别的函数
 * 重建行，体检结论就会和文件里真实的行列对不上。原先的 ExportDocument.cells
 * 已在 142 号提交里整份删除，这里是唯一的适配入口。
 *
 * 本文件是 audit 包唯一的边界：只有它引用包外的纯数据类型（PageGeometry /
 * BrailleWrapMode / CellSource / BrailleLineWrap），其余 audit 类保持零依赖。
 *
 * 本轮明确不启用的两类检查（不假装跑过）：
 * - 未覆盖字符：翻译器对外只有「翻译 / 反翻译」两个方法，没有「这张表能翻哪些
 *   字符」的枚举接口，拿不到字符集就无从判断谁没被覆盖。调用方传空的
 *   coveredChars 时，该类检查在 BrailleAudit 里按设计直接跳过。
 * - 缩写密度：导出手上只有盲文流，没有分词后的语节与简写标记，segments 留空即跳过。
 */

package com.linxi.brailleback.audit

import com.linxi.brailleback.BrailleBreakRules
import com.linxi.brailleback.BrailleLineWrap
import com.linxi.brailleback.BrailleWrapMode
import com.linxi.brailleback.CellSource
import com.linxi.brailleback.ListIndent
import com.linxi.brailleback.PageGeometry

/**
 * 把阅读流适配成 [AuditInput]。
 *
 * 行宽、行号、页号全部按 [BrailleLineWrap.wrap] 的真实结果生成，因此：
 * - **超宽行**在正常折行下永远不触发——它是「折行函数将来被改坏」的护栏，
 *   不是日常会响的告警；
 * - 页号按每 [PageGeometry.linesPerPage] 个物理行切一页，与 BRF 插换页符
 *   的位置一致；空白段落与导出器同口径（两边都不产出空行）。
 */
object ExportAuditAdapter {

    /** 阅读流里的空方。阅读流是 Unicode 盲文，空方保留 U+2800（与 BRL 导出同口径）。 */
    private const val BLANK_CELL = '\u2800'

    /**
     * @param stream 阅读器的盲文阅读流（段落以 '\n' 分隔，空方为 U+2800）
     * @param geometry 本次导出实际使用的版面（跟随点显器时也是已解析后的值）
     * @param wrapMode 本次导出实际使用的折行方式
     * @param cellSources 逐格源区间，索引即格序号（阅读流的 Unicode 字符序号，
     *   不含段落换行）；缩写/无映射格为 [CellSource.NONE] 或 sourceText 为 null
     * @param sourceText 原文（盲文文件时为空）。只用于「未覆盖字符」按段扫描，
     *   **不**参与逐行对齐
     * @param coveredChars 盲文表可覆盖字符集；空集表示调用方没提供，跳过该检查
     */
    fun build(
        stream: String,
        geometry: PageGeometry,
        wrapMode: BrailleWrapMode,
        cellSources: List<CellSource>? = null,
        sourceText: String? = null,
        coveredChars: Set<Char> = emptySet(),
        listCells: Set<Int> = emptySet(),
    ): AuditInput {
        val cellCount = stream.count { it != '\n' && it != '\r' }
        val breakRules = BrailleBreakRules.fromCellSources(cellCount, sourceText, cellSources)
        val layout = ParagraphLayout(geometry, wrapMode, cellSources, listCells, breakRules)
        val paragraphs = ArrayList<List<AuditLine>>()
        for (raw in stream.split('\n')) {
            paragraphs += layout.layout(raw)
        }
        return AuditInput(
            paragraphs = paragraphs,
            sourceParagraphs = sourceText?.split('\n') ?: emptyList(),
            coveredChars = coveredChars,
            geometry = AuditGeometry(geometry.columns, geometry.linesPerPage),
        )
    }

    /**
     * 流式体检：按段惰性折行并立即交给 [BrailleAudit.auditStreaming]，不在堆里攒整本
     * `AuditInput.paragraphs` 行模型。折行、避头尾、页行号与 [build] + [BrailleAudit.audit]
     * 同一口径，问题列表与顺序也保持一致。
     *
     * 默认 `coveredChars` 为空（与导出链路一致），此时不切 `sourceText`；只有调用方
     * 真正提供可覆盖字符集时才按段落切原文做未覆盖字符统计。
     */
    @Suppress("LongParameterList")
    fun audit(
        stream: String,
        geometry: PageGeometry,
        wrapMode: BrailleWrapMode,
        cellSources: List<CellSource>? = null,
        sourceText: String? = null,
        coveredChars: Set<Char> = emptySet(),
        listCells: Set<Int> = emptySet(),
    ): AuditReport {
        val cellCount = stream.count { it != '\n' && it != '\r' }
        val breakRules = BrailleBreakRules.fromCellSources(cellCount, sourceText, cellSources)
        val layout = ParagraphLayout(geometry, wrapMode, cellSources, listCells, breakRules)
        // splitToSequence 逐段产出，layout 只保留跨段的格序号与物理行号游标。
        val paragraphs = stream.splitToSequence('\n').map { raw -> layout.layout(raw) }
        return BrailleAudit.auditStreaming(
            paragraphs = paragraphs,
            geometry = AuditGeometry(geometry.columns, geometry.linesPerPage),
            sourceParagraphs = if (coveredChars.isEmpty()) {
                emptyList()
            } else {
                sourceText?.split('\n') ?: emptyList()
            },
            coveredChars = coveredChars,
        )
    }

    /**
     * 跨段游标：把一段原文按导出同口径折成 [AuditLine] 列表。
     *
     * 只保留「已走过的格数」和「全书物理行号」两个标量，供 [build]（整本收集）与
     * [audit]（逐段消费）共用，避免两套折行逻辑各自漂移。
     */
    private class ParagraphLayout(
        private val geometry: PageGeometry,
        private val wrapMode: BrailleWrapMode,
        private val cellSources: List<CellSource>?,
        private val listCells: Set<Int>,
        private val breakRules: BrailleBreakRules?,
    ) {
        private var cellsBefore = 0
        private var physicalLine = 0

        fun layout(raw: String): List<AuditLine> {
            // 导出器逐段编码时把 '\r' 整个丢掉；这里同样丢掉，否则格序号会整体错位。
            val paragraph = raw.replace("\r", "")
            // 列表项按导出器同一套悬垂缩进重排：每行先占两方缩进，正文可用宽度
            // 相应少两方；非列表段落 indent 为空，行为与原先完全一致。
            val indent = listIndentFor(paragraph, cellsBefore, listCells, geometry.columns)
            val body = if (indent.isEmpty()) paragraph else paragraph.trimStart(BLANK_CELL)
            val bodyStart = cellsBefore + (paragraph.length - body.length)
            val wrapped = BrailleLineWrap.wrap(
                body, geometry.columns, wrapMode, BLANK_CELL, breakRules, bodyStart, indent)
            val prefixCells = indent.length
            var lineCell = cellsBefore
            val lines = ArrayList<AuditLine>(wrapped.size)
            for (text in wrapped) {
                lines += AuditLine(
                    page = physicalLine / geometry.linesPerPage + 1,
                    lineInPage = physicalLine % geometry.linesPerPage + 1,
                    text = text,
                    sourceText = sourceOfLine(text, lineCell - prefixCells, cellSources),
                )
                // 缩进是导出器加的，不算阅读流里的格；空方本身仍占格。
                lineCell += text.length - prefixCells
                physicalLine++
            }
            cellsBefore = lineCell
            return lines
        }
    }

    /**
     * 把一行盲文格映射回原文。
     *
     * 只有拿到逐格源区间才给值：没有它就只能按字数猜每行对应原文的哪一段，
     * 猜错会让「行首闭标点」这类判断凭空误报。宁可整列给 null（避头尾点
     * 检查于是只看盲文格，不报），也不编一个对不上的原文。
     */
    private fun sourceOfLine(
        text: String,
        firstCell: Int,
        cellSources: List<CellSource>?,
    ): String? {
        if (cellSources == null) return null
        val sb = StringBuilder(text.length)
        for (offset in text.indices) {
            if (isBlankCell(text[offset])) continue
            val index = firstCell + offset
            // 源区间表比流短（翻译还没落到这一格）时整行作废，不做部分对齐。
            val ch = if (index >= 0 && index < cellSources.size) cellSources[index].sourceText
            else null
            if (ch == null) return null
            sb.append(ch)
        }
        return sb.toString().ifEmpty { null }
    }

    private fun isBlankCell(ch: Char): Boolean =
        ch == BLANK_CELL || ch == ' ' || ch == '\t'

    /** 与 BrailleExporter 同口径：行首实方落在列表项格上就返回两方缩进前缀。 */
    private fun listIndentFor(
        paragraph: String,
        firstCell: Int,
        listCells: Set<Int>,
        columns: Int,
    ): String {
        if (listCells.isEmpty() || columns <= ListIndent.CELLS + 1) return ""
        var i = 0
        while (i < paragraph.length && isBlankCell(paragraph[i])) i++
        if (i >= paragraph.length || firstCell + i !in listCells) return ""
        return BLANK_CELL.toString().repeat(ListIndent.CELLS)
    }
}
