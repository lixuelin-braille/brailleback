package com.linxi.brailleback

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * 掌上书苑 UMD（.umd）正文提取。
 *
 * 结构（按真实文件核对过，样本《太虚幻境》110,395 字节）：
 * - 0x00 四字节魔数 89 9B 9A DE；
 * - 0x09 一字节版本：0x01 文本版，0x02 漫画版（漫画只有图片，这里读不了）；
 * - 头部是一串「'#' + 类型 + 长度 + 内容」的段，正文总长度在
 *   `23 0B 00 00 09` 之后的四字节小端里，单位是字节（UTF-16 的 2 倍字符数）；
 * - 正文是一串 zlib 流，每块解出来固定 32768 字节（最后一块补 0 补齐），
 *   块与块之间夹着 `23 84` / `23 F1` 这类二三十字节的块头；
 * - 正文编码 UTF-16LE，段落分隔用 U+2029（不是回车）。
 *
 * 所以这里不按块头长度走（各家写的块头字段不一致），而是扫 zlib 头、
 * 试解、按「解出来像不像中文」验收，块与块之间靠 inflater 的
 * bytesRead 精确接上，遇到块头就往后跳到下一个能解的 zlib 头。
 */
object UmdTextExtractor {

    sealed interface Result {
        data class Success(val text: String) : Result

        sealed interface Failure : Result {
            /** 不是 UMD，或魔数不对。 */
            data object NotUmd : Failure
            /** 漫画版 UMD：只有图片。 */
            data object Comic : Failure
            /** 能认出来，但正文块一个也解不开（多半是加密版）。 */
            data object Broken : Failure
            /** 解开了但没有可读文字。 */
            data object NoText : Failure
        }
    }

    private val MAGIC = byteArrayOf(0x89.toByte(), 0x9B.toByte(), 0x9A.toByte(), 0xDE.toByte())
    private const val VERSION_TEXT = 0x01
    private const val VERSION_COMIC = 0x02
    private const val TEXT_LENGTH_TAG = 0x0B
    /** 每块解压后固定 32K；给足余量，坏块不会把内存吃穿。 */
    private const val BLOCK_LIMIT_BYTES = 64 * 1024
    /** 一块至少这么多字节才当正文块，避免把偶然凑巧的假 zlib 头算进来。 */
    private const val MIN_BLOCK_BYTES = 16
    /** 连续解压零输出的次数上限：损坏流在既不需要输入也不需要字典时不能空转死循环。 */
    private const val MAX_ZERO_OUTPUT = 4

    fun supports(fileName: String?): Boolean =
        fileName?.substringAfterLast('.', "")?.lowercase() == "umd"

    fun extract(bytes: ByteArray): Result {
        if (bytes.size < 16) return Result.Failure.NotUmd
        for (i in MAGIC.indices) {
            if (bytes[i] != MAGIC[i]) return Result.Failure.NotUmd
        }
        when (bytes[9].toInt() and 0xFF) {
            VERSION_COMIC -> return Result.Failure.Comic
            VERSION_TEXT -> Unit
            else -> Unit // 老版本没写这个字节，照文本版试
        }

        val expectedBytes = readTextLength(bytes)
        val out = StringBuilder(if (expectedBytes > 0) expectedBytes / 2 else 64 * 1024)
        var pos = 0
        var blocks = 0
        while (pos < bytes.size - 2) {
            val block = inflateNext(bytes, pos) ?: break
            pos = block.consumed
            appendBlock(out, block.data)
            blocks++
            // 头部给了正文长度就以它为准，避免把尾部的书城广告块也读进来。
            if (expectedBytes > 0 && out.length * 2 >= expectedBytes) break
        }
        if (blocks == 0) return Result.Failure.Broken
        val text = clean(out)
        return if (text.isBlank()) Result.Failure.NoText else Result.Success(text)
    }

    /** 正文总长度（字节）。找不到就返回 0，由块数自然收尾。 */
    private fun readTextLength(bytes: ByteArray): Int {
        val limit = minOf(bytes.size - 8, 4096)
        var i = 0
        while (i < limit) {
            if (bytes[i] == '#'.code.toByte() && (bytes[i + 1].toInt() and 0xFF) == TEXT_LENGTH_TAG) {
                // 实测字节序列：23 0B 00 00 09 + 四字节小端长度。
                return (bytes[i + 5].toInt() and 0xFF) or
                    ((bytes[i + 6].toInt() and 0xFF) shl 8) or
                    ((bytes[i + 7].toInt() and 0xFF) shl 16) or
                    ((bytes[i + 8].toInt() and 0xFF) shl 24)
            }
            i++
        }
        return 0
    }

    private class Block(val data: ByteArray, val consumed: Int)

    /**
     * 从 [from] 起找下一个能解的 zlib 块。
     *
     * 判据只有两个：zlib 头校验通过（CMF/FLG 能被 31 整除），解出来的字节
     * 像 UTF-16LE 中文。压缩数据里偶尔也会撞出 0x78，靠第二条挡掉。
     */
    private fun inflateNext(bytes: ByteArray, from: Int): Block? {
        var i = from
        while (i < bytes.size - 2) {
            val cmf = bytes[i].toInt() and 0xFF
            val flg = bytes[i + 1].toInt() and 0xFF
            if (cmf == 0x78 && (cmf shl 8 or flg) % 31 == 0) {
                val block = inflate(bytes, i)
                if (block != null && block.data.size >= MIN_BLOCK_BYTES && looksLikeText(block.data)) {
                    return block
                }
            }
            i++
        }
        return null
    }

    /** 解一块，同时给出这块压缩数据一共吃掉多少字节（含 zlib 头与校验尾）。 */
    private fun inflate(bytes: ByteArray, offset: Int): Block? {
        val inflater = Inflater()
        try {
            inflater.setInput(bytes, offset, bytes.size - offset)
            val out = ByteArrayOutputStream(32 * 1024)
            val buf = ByteArray(32 * 1024)
            var zeroOutput = 0
            while (!inflater.finished()) {
                val n = try {
                    inflater.inflate(buf)
                } catch (e: DataFormatException) {
                    return null
                }
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                    // 既不需要输入也不需要字典却一直解不出东西：损坏/特制数据会在这里空转，
                    // 连续零输出超过阈值就判这块失败。
                    if (++zeroOutput >= MAX_ZERO_OUTPUT) break
                    continue
                }
                zeroOutput = 0
                out.write(buf, 0, n)
                if (out.size() > BLOCK_LIMIT_BYTES) break
            }
            if (out.size() == 0) return null
            return Block(out.toByteArray(), offset + inflater.bytesRead.toInt())
        } finally {
            inflater.end()
        }
    }

    /** 解出来的字节是不是「UTF-16LE 中文」：汉字 + 全角标点占比要够。 */
    private fun looksLikeText(plain: ByteArray): Boolean {
        if (plain.size < MIN_BLOCK_BYTES) return false
        val chars = plain.size / 2
        var hit = 0
        var i = 0
        while (i + 1 < plain.size) {
            val c = ((plain[i].toInt() and 0xFF) or ((plain[i + 1].toInt() and 0xFF) shl 8)).toChar()
            if (c in '\u4E00'..'\u9FFF' ||
                c == '\u3000' || c == '\u2029' || c == '\u3002' || c == '\uFF0C' ||
                c == '\u3001' || c == '\uFF1A' || c == '\uFF1F' || c == '\uFF01' ||
                c == '\u300C' || c == '\u300D' || c == '\u201C' || c == '\u201D' ||
                c == '\u2026' || c == '\u2014' || c == '\uFF08' || c == '\uFF09'
            ) {
                hit++
            }
            i += 2
        }
        return hit * 100 >= chars * 30
    }

    /**
     * 追加一块正文：去掉尾部补零，U+2029 换行，丢掉控制符。
     * 块是按 32K 硬切的，会在句子中间断开，所以块尾不加额外分隔。
     */
    private fun appendBlock(out: StringBuilder, plain: ByteArray) {
        var end = plain.size - (plain.size % 2)
        while (end >= 2 && plain[end - 1].toInt() == 0 && plain[end - 2].toInt() == 0) end -= 2
        var i = 0
        while (i + 1 < end) {
            val low = plain[i].toInt() and 0xFF
            val high = plain[i + 1].toInt() and 0xFF
            i += 2
            when (high) {
                0x00 -> {
                    val c = low.toChar()
                    when {
                        c == '\n' || c == '\r' -> out.append('\n')
                        c == '\t' -> out.append(' ')
                        c.code < 0x20 -> Unit
                        else -> out.append(c)
                    }
                }
                // 常见中文标点都在 BMP 的 0x20～0xFF 高字节区；私用区（0xE0～0xF8）
                // 与代理对（0xD8～0xDF）一律不要，免得读出乱码。
                in 0x20..0xD7, in 0xF9..0xFF -> out.append((high shl 8 or low).toChar())
                else -> Unit
            }
        }
    }

    private fun clean(sb: StringBuilder): String {
        var s = sb.toString()
        s = s.replace('\u2029', '\n').replace('\u00A0', ' ').replace("\uFEFF", "")
        s = s.replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), "")
        s = s.replace(Regex("[ \\t]*\\n[ \\t]*"), "\n")
        s = s.replace(Regex("\\n{3,}"), "\n\n")
        return s.trim()
    }
}
