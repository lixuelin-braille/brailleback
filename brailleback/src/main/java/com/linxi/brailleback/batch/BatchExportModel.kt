/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 批量导出的纯逻辑：格式白名单、文件名拼装与重名去重。
 *
 * 这里不碰 Context、SAF、线程，也不读偏好，所以能在 JVM 单测里逐条钉住：
 * 「同名文件加 -2」「原文件另存跟源后缀」「目录页不进批量」这些口径一旦跑偏，
 * 用户拿到的是覆盖了旧文件或后缀对不上的东西，比导出失败更难发现。
 *
 * 同名三策略（改名 / 跳过 / 覆盖）的实现不在本包：它和「拆分 BrF」共用
 * 「同名文件处理」这一项设置，统一由 `export/ExportNaming` 给清单，这里只转手。
 */

package com.linxi.brailleback.batch

import java.util.Locale

import com.linxi.brailleback.BrailleExportFormat
import com.linxi.brailleback.BrailleExporter
import com.linxi.brailleback.export.DuplicatePolicy
import com.linxi.brailleback.export.ExportNaming

internal object BatchFormats {

    /**
     * 批量支持的格式，顺序即弹窗顺序。
     *
     * 目录页（[BrailleExportFormat.TOC_BRF]）刻意不在里面：它要先把全书排一遍
     * 拿到每章页码，再排一遍正文，一本书等于两遍排版；批量里成本翻倍，
     * 而且没有章节的书会直接失败。需要目录就在阅读器里单本导。
     */
    val formats: List<BrailleExportFormat> = listOf(
        BrailleExportFormat.BRF,
        BrailleExportFormat.BRL,
        BrailleExportFormat.UNICODE_TXT,
        BrailleExportFormat.HANZI_TXT,
        BrailleExportFormat.ORIGINAL,
    )

    fun supports(format: BrailleExportFormat): Boolean = format in formats

    /** 汉字版要过反译引擎：翻译服务没就绪就不出这份文件，绝不导一堆问号。 */
    fun needsTranslator(format: BrailleExportFormat): Boolean =
        format == BrailleExportFormat.HANZI_TXT
}

internal object BatchNames {

    /**
     * 一份导出文件的名字：书名（清洗后）+ 扩展名。
     *
     * 批量不接时间戳：一屏几十本，名字里再塞 `20261212_2015` 只会让读屏念得
     * 又长又分不清；重名交给同名策略（默认加 `-2`）比时间戳更容易预期。
     */
    fun fileName(
        bookName: String,
        format: BrailleExportFormat,
        sourceName: String? = null,
    ): String {
        val base = BrailleExporter.sanitizeFileName(bookName)
        val ext = if (format == BrailleExportFormat.ORIGINAL) {
            sourceExt(sourceName)
        } else {
            format.extension
        }
        return if (ext.isEmpty()) base else "$base.$ext"
    }

    /**
     * 源文件扩展名：只收字母数字、长度 1..8。
     *
     * 和阅读器单本「原文件另存」同一口径：拿不到像样后缀时宁可不带点，
     * 也不把 `book`、`content` 这种路径片段当后缀拼进去。
     */
    fun sourceExt(sourceName: String?): String = sourceName
        ?.substringAfterLast('.', "")
        ?.lowercase(Locale.ROOT)
        ?.takeIf { it.length in 1..8 && it.all { c -> c.isLetterOrDigit() } }
        .orEmpty()

    /**
     * 重名去重（「改名」策略）：第一次出现原样，第二次起在扩展名前加 `-2`、`-3`。
     *
     * [taken] 是输出目录里已经存在的文件名；批内重名与目录重名同一套规则，
     * 保证这一批里不会有两条写出同一个文件。三策略统一入口是 `ExportNaming.plan`。
     */
    fun unique(desired: List<String>, taken: Set<String> = emptySet()): List<String> =
        ExportNaming.plan(desired, taken, DuplicatePolicy.RENAME).map { it.fileName }

    /** 按设置里的「同名文件处理」算清单；批量跑批只认这一份。 */
    fun plan(
        desired: List<String>,
        taken: Set<String> = emptySet(),
        policy: DuplicatePolicy = DuplicatePolicy.RENAME,
    ) = ExportNaming.plan(desired, taken, policy)

    /** 去掉最后一个扩展名的部分：分卷命名要拿它拼「书名 + 序号」。 */
    fun stemOf(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot <= 0) fileName else fileName.substring(0, dot)
    }

    /** 扩展名（带点）；没有扩展名时返回空串。 */
    fun extOf(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot <= 0) "" else fileName.substring(dot)
    }
}
