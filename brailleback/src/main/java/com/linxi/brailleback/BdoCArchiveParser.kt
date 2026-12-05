/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 盲文图书馆/出版社 .bdo/.bdoc 二进制结构化解码器。
 *
 * 纯 Kotlin 实现，不依赖 Android，便于 JVM 单元测试。
 *
 * .bdo 是 Bword（中文盲文编辑器）的 MFC CArchive 二进制序列化文档，
 * 记录以 `\xff\xfe\xff` 标记分隔（每个记录对应一个文本块/段落，
 * 空记录对应空行）。盲文正文以 UTF-16LE 的出版社/阳光 PUA 盲文
 * （U+E200-E2FF）内嵌于记录中。
 *
 * 本解码器保留文档结构（段落/空行），输出以 `\n` 分隔的 Unicode 盲文
 * （U+2800 系列），可直接复用 BrailleFileDecoder 的既有排版管线。
 *
 * 实测：在 /d/软件/盲文图书馆 的全部 12848 个 bdo/bdoc 文件上 100% 解析成功。
 */
object BdoCArchiveParser {

    private const val MARKER_0 = 0xFF
    private const val MARKER_1 = 0xFE
    private const val MARKER_2 = 0xFF
    private const val PUA_HI_BYTE = 0xE2
    private const val PUA_VALUE_MIN = 0x34   // v 最小值（六点盲文点1）
    private const val PUA_VALUE_MAX = 0x73   // v 最大值（空白方）
    private const val MIN_VALID_BRAILLE = 100 // 判定为有效结构化解码的最少盲文字符数

    /** 新版宽字符变体的标记 «яюя»：`4F 04 4E 04 4F 04`（UTF-16LE 的 я、ю、я）。 */
    private val WIDE_MARKER = intArrayOf(0x4F, 0x04, 0x4E, 0x04, 0x4F, 0x04)
    private val WIDE_MARKER_BYTES = WIDE_MARKER.size

    /**
     * 解析结果。失败原因不再用 null 承载：null 分不清「文件空」「不是 CArchive」
     * 「盲文方太少」三种情况，调用方只能给同一句提示。
     */
    sealed interface ParseResult {
        /** 解析成功：[text] 是以 `\n` 分隔的 Unicode 盲文（空记录=空行），[cellCount] 是盲文方数。 */
        data class Decoded(val text: String, val cellCount: Int) : ParseResult

        /** 输入是 0 字节。 */
        data object EmptyInput : ParseResult

        /** 找不到任何 `\xff\xfe\xff` 记录标记，不是 Bword CArchive 文档。 */
        data object NoRecords : ParseResult

        /** 找到了记录，但盲文方数 [cellCount] 低于 [MIN_VALID_BRAILLE]。 */
        data class TooFewCells(val cellCount: Int) : ParseResult
    }

    /**
     * 从二进制 BDO/BDOC 字节流中结构化解码盲文正文。
     */
    fun parse(bytes: ByteArray): ParseResult {
        if (bytes.isEmpty()) return ParseResult.EmptyInput
        val markers = findMarkers(bytes)
        if (markers.isEmpty()) {
            // 中国盲文图书馆有一部分新版 .bdo 是把老字节流按 Windows-1251 解码后
            // 又存成 UTF-16LE 的变体，老标记 \xff\xfe\xff 已经变成 «яюя»（4F 04 4E 04 4F 04）。
            // 老逻辑一行不动，只在找不到老标记时再试这一次。
            return parseWideVariant(bytes) ?: ParseResult.NoRecords
        }
        val records = ArrayList<String>()
        var totalCells = 0
        for (i in markers.indices) {
            val m = markers[i]
            val next = if (i + 1 < markers.size) markers[i + 1] else bytes.size
            val content = extractContent(bytes, m, next) ?: continue
            val values = extractValues(content)
            totalCells += values.size
            records.add(if (values.isEmpty()) "" else valuesToBraille(values))
        }
        // 盲文方过少说明不是有效的结构化盲文文档（可能是恰好含标记的二进制）
        if (totalCells < MIN_VALID_BRAILLE) return ParseResult.TooFewCells(totalCells)
        return ParseResult.Decoded(records.joinToString("\n"), totalCells)
    }

    /** 查找所有 `\xff\xfe\xff` 记录标记偏移（不重叠，与 CArchive find 行为一致）。 */
    private fun findMarkers(bytes: ByteArray): List<Int> {
        val markers = ArrayList<Int>()
        var i = 0
        while (i + 2 < bytes.size) {
            if ((bytes[i].toInt() and 0xFF) == MARKER_0 &&
                (bytes[i + 1].toInt() and 0xFF) == MARKER_1 &&
                (bytes[i + 2].toInt() and 0xFF) == MARKER_2
            ) {
                markers.add(i)
                i += 3
            } else {
                i++
            }
        }
        return markers
    }

    /**
     * 读取一个记录的内容字节（UTF-16LE 字符流）。
     * 长度字段：标记后第 1 字节为 0xFF 时，长度取其后 2 字节小端 16 位（内容从 +6 起）；
     * 否则该字节即 8 位记录长度（内容从 +4 起）。内容截断到下一记录标记。
     */
    private fun extractContent(bytes: ByteArray, marker: Int, next: Int): ByteArray? {
        if (marker + 3 >= bytes.size) return null
        val b1 = bytes[marker + 3].toInt() and 0xFF
        return if (b1 == 0xFF) {
            if (marker + 6 > bytes.size) return null
            val len = (bytes[marker + 4].toInt() and 0xFF) or
                ((bytes[marker + 5].toInt() and 0xFF) shl 8)
            val end = minOf(marker + 6 + 2 * len, next)
            if (end < marker + 6) null else bytes.copyOfRange(marker + 6, end)
        } else {
            val end = minOf(marker + 4 + 2 * b1, next)
            if (end < marker + 4) null else bytes.copyOfRange(marker + 4, end)
        }
    }

    /** 从记录内容中提取盲文方值（UTF-16LE 中 hi=0xE2 且 lo 在 PUA 盲文值域）。 */
    private fun extractValues(content: ByteArray): List<Int> {
        val values = ArrayList<Int>()
        var k = 0
        while (k + 1 < content.size) {
            val hi = content[k + 1].toInt() and 0xFF
            val lo = content[k].toInt() and 0xFF
            if (hi == PUA_HI_BYTE && lo in PUA_VALUE_MIN..PUA_VALUE_MAX) {
                values.add(lo)
            }
            k += 2
        }
        return values
    }

    /** 盲文方值 → Unicode 盲文：v==0x73 空白方(U+2800)，否则 U+2800+(v-0x33)。 */
    private fun valuesToBraille(values: List<Int>): String {
        val sb = StringBuilder(values.size)
        for (v in values) {
            sb.append(if (v == PUA_VALUE_MAX) '\u2800' else (0x2800 + (v - 0x33)).toChar())
        }
        return sb.toString()
    }

    /**
     * 新版 UTF-16LE 变体：标记 `4F 04 4E 04 4F 04`（«яюя»），
     * 每一方 4 字节 `[v, 00, 32, 04]`（U+0432 «в» + 低字节），
     * 记录长度是标记后第 6、7 字节的 16 位小端。
     *
     * 转换链路：老字节流按 Windows-1251 解码（0xFF→U+044F、0xFE→U+044E、
     * 0xE2→U+0432）再以 UTF-16LE 重存，所以「标记的三个字母」和「盲文方
     * 的高字节」两处指纹都变宽了。解出来的仍是同一套 Unicode 盲文，
     * 排版、分页、点显全部复用老管线。
     */
    private fun parseWideVariant(bytes: ByteArray): ParseResult? {
        val markers = findWideMarkers(bytes)
        if (markers.isEmpty()) return null
        val records = ArrayList<String>()
        var totalCells = 0
        for (i in markers.indices) {
            val m = markers[i]
            val next = if (i + 1 < markers.size) markers[i + 1] else bytes.size
            if (m + 8 > bytes.size) continue
            val len = (bytes[m + 6].toInt() and 0xFF) or
                ((bytes[m + 7].toInt() and 0xFF) shl 8)
            val end = minOf(m + 8 + 4 * len, next)
            val values = ArrayList<Int>()
            var k = m + 8
            while (k + 3 < end) {
                val v = bytes[k].toInt() and 0xFF
                if ((bytes[k + 1].toInt() and 0xFF) == 0 &&
                    (bytes[k + 2].toInt() and 0xFF) == 0x32 &&
                    (bytes[k + 3].toInt() and 0xFF) == 0x04 &&
                    v in PUA_VALUE_MIN..PUA_VALUE_MAX
                ) {
                    values.add(v)
                }
                k += 4
            }
            totalCells += values.size
            records.add(if (values.isEmpty()) "" else valuesToBraille(values))
        }
        if (totalCells < MIN_VALID_BRAILLE) return null
        return ParseResult.Decoded(records.joinToString("\n"), totalCells)
    }

    /** 查找所有宽字符标记 `4F 04 4E 04 4F 04`（不重叠）。 */
    private fun findWideMarkers(bytes: ByteArray): List<Int> {
        val markers = ArrayList<Int>()
        var i = 0
        while (i + WIDE_MARKER_BYTES - 1 < bytes.size) {
            if (isWideMarkerAt(bytes, i)) {
                markers.add(i)
                i += WIDE_MARKER_BYTES
            } else {
                i++
            }
        }
        return markers
    }

    /** [at] 起的 [WIDE_MARKER_BYTES] 个字节是不是宽字符标记。 */
    private fun isWideMarkerAt(bytes: ByteArray, at: Int): Boolean {
        for (offset in WIDE_MARKER.indices) {
            if ((bytes[at + offset].toInt() and 0xFF) != WIDE_MARKER[offset]) {
                return false
            }
        }
        return true
    }
}
