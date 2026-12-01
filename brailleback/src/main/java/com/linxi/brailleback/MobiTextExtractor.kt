/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * Kindle 电子书（.mobi / .azw3 / .prc）正文提取。
 *
 * 这两种格式其实是同一个东西：PalmDB 数据库容器 + 一堆按 4096 字节切开的正文记录，
 * 记录可以原样存，也可以用 PalmDOC 的 LZ77 压缩。.azw3 只是 MOBI 的第八代
 * （KF8），文件里通常还留着一段第一代的正文给老设备读——两段各自是一个完整的
 * PalmDB 段，所以这里按「段」逐个试，取第一段能读出来的正文。
 *
 * 为什么自己写而不引库：JVM 上没有任何维护中的 MOBI 解析库，Android 侧更没有；
 * Apache Tika 那个实现要拖一整套依赖，而且它内部也是同一套 PalmDB 手工解析。
 * 这里只做「取出正文」这一件事，格式规范本身就是公开的。
 *
 * 已知边界：
 * - HUFF/CDIC 压缩（compression = 17480）是 Kindle 自家的字典压缩，很多 azw3 用它。
 *   没实现，遇到就明确告诉用户「转成 EPUB」，不要给出一堆乱码。
 * - 有 DRM 加密的（encryption != 0）同样读不了，也不做解密。
 */

package com.linxi.brailleback

object MobiTextExtractor {

    /** PalmDB 头部：名字 32 + 属性 2 + 版本 2 + 时间 8 + 备份 4 + 修改号 4 + 应用信息 4 + 排序信息 4 + 类型 4 + 创建者 4 = 68，再跟 10 字节保留。 */
    private const val PALM_HEADER_SIZE = 78

    /** 一条记录描述符 8 字节：偏移 4 + 属性与 UID 4。 */
    private const val RECORD_ENTRY_SIZE = 8

    /** PalmDOC 头部长度（记录 0 的前 16 字节）。 */
    private const val PALMDOC_HEADER_SIZE = 16

    /** MOBI 头部紧跟 PalmDOC 头部之后。 */
    private const val MOBI_HEADER_OFFSET = PALMDOC_HEADER_SIZE

    private const val COMPRESSION_NONE = 1
    private const val COMPRESSION_PALMDOC = 2
    private const val COMPRESSION_HUFF_CDIC = 17480

    private val SUPPORTED_EXT = setOf("mobi", "azw3", "prc")

    sealed interface Result {
        data class Success(val text: String) : Result

        sealed interface Failure : Result {
            data object EmptyFile : Failure
            /** 不是 PalmDB/MOBI，或结构坏了。 */
            data object NotMobi : Failure
            /** 有 DRM。 */
            data object Encrypted : Failure
            /** HUFF/CDIC 压缩，暂不支持。 */
            data object CompressionUnsupported : Failure
            /** 能打开，但没有正文。 */
            data object NoText : Failure
        }
    }

    fun supports(fileName: String?): Boolean =
        fileName?.substringAfterLast('.', "")?.lowercase() in SUPPORTED_EXT

    fun extract(bytes: ByteArray): Result {
        if (bytes.isEmpty()) return Result.Failure.EmptyFile
        val sections = splitSections(bytes)
        if (sections.isEmpty()) return Result.Failure.NotMobi

        var sawText = false
        var sawEncrypted = false
        var sawHuff = false
        for (start in sections) {
            when (val one = extractSection(bytes, start)) {
                is Result.Success -> return one
                Result.Failure.Encrypted -> sawEncrypted = true
                Result.Failure.CompressionUnsupported -> sawHuff = true
                Result.Failure.NoText -> sawText = true
                else -> Unit
            }
        }
        return when {
            sawEncrypted -> Result.Failure.Encrypted
            sawHuff -> Result.Failure.CompressionUnsupported
            sawText -> Result.Failure.NoText
            else -> Result.Failure.NotMobi
        }
    }

    /**
     * 找出文件里所有 PalmDB 段的起点。
     *
     * 双格式 azw3 里有两段（第一代正文 + KF8），第二段紧跟在第一段的记录数据之后，
     * 中间可能还有零散数据，所以按签名扫，而不是按偏移推算。
     */
    private fun splitSections(bytes: ByteArray): List<Int> {
        val starts = ArrayList<Int>(2)
        var index = 0
        while (index + 8 <= bytes.size) {
            if (matchesAscii(bytes, index, "BOOKMOBI")) {
                starts.add(maxOf(0, index - 60))
            }
            index++
        }
        // 第一段必须从文件头开始（PalmDB 的名字段在 'BOOKMOBI' 前面 60 字节）。
        return starts.filter { it + PALM_HEADER_SIZE <= bytes.size }
    }

    private fun matchesAscii(bytes: ByteArray, offset: Int, text: String): Boolean {
        if (offset + text.length > bytes.size) return false
        for (i in text.indices) {
            if (bytes[offset + i].toInt().toChar() != text[i]) return false
        }
        return true
    }

    private fun extractSection(bytes: ByteArray, start: Int): Result {
        val recordCount = readU16(bytes, start + 76) ?: return Result.Failure.NotMobi
        if (recordCount <= 0 || start + PALM_HEADER_SIZE + recordCount * RECORD_ENTRY_SIZE > bytes.size) {
            return Result.Failure.NotMobi
        }
        val offsets = IntArray(recordCount) { i ->
            readU32(bytes, start + PALM_HEADER_SIZE + i * RECORD_ENTRY_SIZE) ?: -1
        }
        if (offsets.any { it < 0 || it >= bytes.size }) return Result.Failure.NotMobi

        val compression = readU16(bytes, offsets[0]) ?: return Result.Failure.NotMobi
        val textLength = readU32(bytes, offsets[0] + 4) ?: return Result.Failure.NotMobi
        val textRecords = readU16(bytes, offsets[0] + 8) ?: return Result.Failure.NotMobi
        val encryption = readU16(bytes, offsets[0] + 12) ?: 0
        if (encryption != 0) return Result.Failure.Encrypted

        val encoding = readU32(bytes, offsets[0] + MOBI_HEADER_OFFSET + 12) ?: 1252
        if (readAscii(bytes, offsets[0] + MOBI_HEADER_OFFSET, 4) != "MOBI") {
            return Result.Failure.NotMobi
        }

        when (compression) {
            COMPRESSION_HUFF_CDIC -> return extractHuff(
                bytes, offsets, recordCount, textLength, textRecords, encoding)
            COMPRESSION_NONE, COMPRESSION_PALMDOC -> Unit
            else -> return Result.Failure.CompressionUnsupported
        }
        if (textRecords <= 0) return Result.Failure.NoText

        // 逐条解压，每条只取前 recordSize 字节（默认 4096）：
        // 记录尾部的字节能多解出几个字符，但那是压缩流的填充，硬拼进去会让
        // 正文从每 4096 字节处错位，表现是乱码和标签残片。
        val recordSize = (readU16(bytes, offsets[0] + 10) ?: 4096).takeIf { it > 0 } ?: 4096
        val out = java.io.ByteArrayOutputStream(textLength.coerceAtLeast(4096))
        val last = minOf(textRecords, recordCount - 1)
        for (index in 1..last) {
            val begin = offsets[index]
            val end = if (index + 1 < recordCount) offsets[index + 1] else bytes.size
            if (end <= begin) continue
            val record = bytes.copyOfRange(begin, end)
            val plain = if (compression == COMPRESSION_NONE) record else decompressPalmDoc(record)
            out.write(plain, 0, minOf(recordSize, plain.size))
        }
        val plain = out.toByteArray()
        val raw = if (textLength in 1..plain.size) plain.copyOf(textLength) else plain
        return succeeded(decode(raw, encoding))
    }

    /**
     * HUFF/CDIC 压缩的正文。
     *
     * HUFF 记录与紧随其后的 CDIC 记录位置由 MOBI 头 0x60 / 0x64 给出（后者把
     * HUFF 自己也算进去）。每条记录尾部还挂着 1～4 字节额外数据，长度由 EXTH 121
     * 的位标记描述，必须先剪掉再解，否则每条记录边界都会冒出几个乱码字。
     */
    private fun extractHuff(
        bytes: ByteArray,
        offsets: IntArray,
        recordCount: Int,
        textLength: Int,
        textRecords: Int,
        encoding: Int,
    ): Result {
        val mo = offsets[0] + MOBI_HEADER_OFFSET
        val huffIndex = readU32(bytes, mo + 0x60) ?: return Result.Failure.NotMobi
        val huffCount = readU32(bytes, mo + 0x64) ?: 0
        if (huffIndex <= 0 || huffIndex >= recordCount) return Result.Failure.NotMobi
        val cdicEnd = minOf(huffIndex + huffCount, recordCount)
        if (cdicEnd - huffIndex < 2) return Result.Failure.CompressionUnsupported

        val decoder = runCatching {
            MobiHuffCdic(
                recordSlice(bytes, offsets, recordCount, huffIndex),
                (huffIndex + 1 until cdicEnd).map {
                    recordSlice(bytes, offsets, recordCount, it)
                },
            )
        }.getOrNull() ?: return Result.Failure.CompressionUnsupported

        val flags = extraDataFlags(bytes, mo)
        val out = java.io.ByteArrayOutputStream(textLength.coerceAtLeast(4096))
        for (index in 1..textRecords) {
            val record = recordSlice(bytes, offsets, recordCount, index)
            if (record.isEmpty()) continue
            val trim = trailingBytes(record, flags)
            out.write(decoder.decode(record.copyOf(maxOf(0, record.size - trim))))
        }
        val plain = out.toByteArray()
        val raw = if (textLength in 1..plain.size) plain.copyOf(textLength) else plain
        return succeeded(decode(raw, encoding))
    }

    /** 取第 [index] 条记录的字节（末条记录到文件末尾为止）。 */
    private fun recordSlice(bytes: ByteArray, offsets: IntArray, recordCount: Int, index: Int): ByteArray {
        if (index !in 0 until recordCount) return ByteArray(0)
        val begin = offsets[index]
        val end = if (index + 1 < recordCount) offsets[index + 1] else bytes.size
        if (begin < 0 || end <= begin || end > bytes.size) return ByteArray(0)
        return bytes.copyOfRange(begin, end)
    }

    /**
     * EXTH 里的「额外数据标记」（类型 121）。
     *
     * 只有 bit0（多字节字符重叠）与其余各位（每位置一条尾记录）有用；
     * 取不到就是 0，表示记录是干净的、不用剪。
     */
    private fun extraDataFlags(bytes: ByteArray, mobiHeaderOffset: Int): Int {
        val headerLength = readU32(bytes, mobiHeaderOffset + 4) ?: return 0
        val exth = mobiHeaderOffset + headerLength
        if (readAscii(bytes, exth, 4) != "EXTH") return 0
        val count = readU32(bytes, exth + 8) ?: return 0
        var cursor = exth + 12
        repeat(count.coerceIn(0, 512)) {
            val type = readU32(bytes, cursor) ?: return 0
            val length = readU32(bytes, cursor + 4) ?: return 0
            if (length < 8) return 0
            if (type == 121) return readU32(bytes, cursor + 8) ?: 0
            cursor += length
        }
        return 0
    }

    /**
     * 一条记录尾部额外数据的字节数。
     *
     * bit0 是多字节字符重叠（末字节低 2 位 + 1 字节），其余每位各表示一条尾记录，
     * 尾记录是「7 位一组、从末尾往前读」的可变长整数。
     */
    internal fun trailingBytes(record: ByteArray, flags: Int): Int {
        if (flags == 0) return 0
        var total = 0
        var bits = flags ushr 1
        while (bits != 0) {
            if (bits and 1 != 0) {
                var bitPos = 0
                var value = 0
                var cursor = record.size - total
                while (cursor > 0) {
                    val v = record[cursor - 1].toInt() and 0xFF
                    value = value or ((v and 0x7F) shl bitPos)
                    bitPos += 7
                    cursor--
                    if (v and 0x80 != 0 || bitPos >= 28 || cursor == 0) break
                }
                total += value
            }
            bits = bits ushr 1
        }
        if (flags and 1 != 0) {
            val last = record.size - total - 1
            if (last in record.indices) total += (record[last].toInt() and 0x03) + 1
        }
        return total.coerceIn(0, maxOf(0, record.size - 1))
    }

    /**
     * PalmDOC 的 LZ77 逆变换。
     *
     * - 0x00：一个 0 字节
     * - 0x01～0x08：后面跟着这么多个原样字节
     * - 0x09～0x7F：一个字面字符
     * - 0x80～0xBF：两字节的距离/长度对，往回抄
     * - 0xC0～0xFF：一个空格 + (b ^ 0x80)
     */
    internal fun decompressPalmDoc(data: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(data.size * 4)
        var index = 0
        fun put(byte: Int) {
            out.write(byte)
        }
        while (index < data.size) {
            val b = data[index++].toInt() and 0xFF
            when {
                b == 0 -> put(0)
                b <= 0x08 -> {
                    repeat(b) {
                        if (index < data.size) put(data[index++].toInt() and 0xFF)
                    }
                }
                b <= 0x7F -> put(b)
                b >= 0xC0 -> {
                    put(' '.code)
                    put(b xor 0x80)
                }
                else -> {
                    if (index >= data.size) break
                    val second = data[index++].toInt() and 0xFF
                    // 距离占了首字节的低 6 位（不是 5 位），范围 0..2047。
                    val distance = ((b and 0x3F) shl 5) or (second shr 3)
                    val length = (second and 0x07) + 3
                    val history = out.toByteArray()
                    if (distance <= 0 || distance > history.size) break
                    // 起点按「当前输出末尾往回 distance」算一次，之后顺序往后抄；
                    // 每抄一个都要重新取一次输出，因为长度可能超过 distance（自引用复制）。
                    var from = history.size - distance
                    repeat(length) {
                        val all = out.toByteArray()
                        if (from >= all.size) return@repeat
                        put(all[from].toInt() and 0xFF)
                        from++
                    }
                }
            }
        }
        return out.toByteArray()
    }

    private fun decode(raw: ByteArray, encoding: Int): String {
        val clean = raw.filterNot { it == 0.toByte() }
        val charset = if (encoding == 65001) Charsets.UTF_8 else charset("windows-1252")
        val text = String(clean.toByteArray(), charset)
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        // 真实 MOBI 的正文记录里装的是 HTML（<html><body><p ...>…</p>），
        // 直接交给翻译链路会把标签一起念出来，所以先按 EPUB 那套规则剥一遍。
        val plain = if (MARKUP.containsMatchIn(text)) EbookTextExtractor.htmlToText(text) else text
        return plain
            .replace(MULTI_NEWLINE, "\n")
            .trim()
    }

    /** 粗判：正文里是否带 HTML 标签。 */
    private val MARKUP = Regex("<[a-zA-Z/!][^>]{0,200}>")
    private val MULTI_NEWLINE = Regex("\\n{2,}")

    private fun succeeded(text: String): Result =
        if (text.isBlank()) Result.Failure.NoText else Result.Success(text)

    private fun readU16(bytes: ByteArray, offset: Int): Int? {
        if (offset < 0 || offset + 2 > bytes.size) return null
        return ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
    }

    private fun readU32(bytes: ByteArray, offset: Int): Int? {
        if (offset < 0 || offset + 4 > bytes.size) return null
        var value = 0
        for (i in 0 until 4) value = (value shl 8) or (bytes[offset + i].toInt() and 0xFF)
        return if (value < 0) null else value
    }

    private fun readAscii(bytes: ByteArray, offset: Int, length: Int): String {
        if (offset < 0 || offset + length > bytes.size) return ""
        return String(bytes, offset, length, Charsets.US_ASCII)
    }
}


