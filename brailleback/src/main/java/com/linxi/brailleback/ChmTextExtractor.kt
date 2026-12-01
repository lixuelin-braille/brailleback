package com.linxi.brailleback

/**
 * CHM（Microsoft HTML Help，ITSS 容器）正文提取。
 *
 * 结构照 chmlib 的口径：ITSF 头 → ITSP 目录头 → PMGL 目录块（每块 blockLen 字节，
 * 条目是「压缩变长整数 + UTF-8 名字 + 三个压缩变长整数」）→ 数据区。
 * 正文在 `::DataSpace/Storage/MSCompressed/Content` 里，按 32K 一块用 LZX 压，
 * 每块的压缩边界由 ResetTable 给，解压到 `blockLen` 字节后拼成一条流；
 * 目录里 section=1 的条目，其 offset 就是这条流里的偏移。
 *
 * 只读不写；不做 DRM（CHM 没有）、不处理图片，只要文字。
 */
internal class ChmArchive private constructor(private val data: ByteArray) {

    data class Entry(val path: String, val section: Int, val start: Long, val length: Long)

    private var dirOffset = 0L
    private var dataOffset = 0L
    private var indexHead = -1
    private var blockLen = 0

    private var contentStart = 0L
    private var uncompressed: ByteArray? = null

    /** 目录里所有条目，按 chm 里的顺序（就是路径升序）。 */
    fun entries(): List<Entry> {
        if (indexHead < 0 || blockLen <= 0) return emptyList()
        val out = ArrayList<Entry>(256)
        var page = indexHead
        var guard = 0
        while (page >= 0 && guard++ < 100_000) {
            val base = (dirOffset + page.toLong() * blockLen).toInt()
            if (base < 0 || base + PMGL_LEN > data.size) break
            if (!matchesAscii(base, "PMGL")) break
            val freeSpace = readU32(base + 4)
            var cur = base + PMGL_LEN
            val end = base + blockLen - freeSpace
            while (cur < end && cur < data.size) {
                val nameLen = readCWord(cur)?.toInt() ?: break
                cur = cwordEnd
                if (nameLen <= 0 || cur + nameLen > data.size) break
                val path = String(data, cur, nameLen, Charsets.UTF_8)
                cur += nameLen
                val section = readCWord(cur)?.toInt() ?: break
                cur = cwordEnd
                val start = readCWord(cur) ?: break
                cur = cwordEnd
                val length = readCWord(cur) ?: break
                cur = cwordEnd
                out.add(Entry(path, section, start, length))
            }
            page = readI32(base + 16) // block_next
        }
        return out
    }

    /** 读一个条目。section 0 是数据区原样，section 1 在 LZX 解压后的流里。 */
    fun read(entry: Entry): ByteArray? {
        if (entry.length <= 0 || entry.length > MAX_ENTRY_BYTES) return null
        return when (entry.section) {
            0 -> slice(dataOffset + entry.start, entry.length)
            1 -> {
                val stream = content() ?: return null
                val from = entry.start.toInt()
                if (from < 0 || from + entry.length > stream.size) {
                    // 文件没下完或 ResetTable 偏小：能取多少给多少。
                    if (from in 0 until stream.size) {
                        return stream.copyOfRange(from, stream.size)
                    }
                    return null
                }
                stream.copyOfRange(from, from + entry.length.toInt())
            }
            else -> null
        }
    }

    private fun slice(offset: Long, length: Long): ByteArray? {
        val from = offset.toInt()
        val len = length.toInt()
        if (from < 0 || from + len > data.size) return null
        return data.copyOfRange(from, from + len)
    }

    /** 把 Content 整段解出来（小块书几 MB，够放；超过上限就放弃）。 */
    private fun content(): ByteArray? {
        uncompressed?.let { return it }
        val list = entries()
        val contentEntry = list.firstOrNull { it.path.equals(CONTENT_PATH, ignoreCase = true) }
            ?: return null
        val resetEntry = list.firstOrNull { it.path.equals(RESET_TABLE_PATH, ignoreCase = true) }
            ?: return null
        val controlEntry = list.firstOrNull { it.path.equals(CONTROL_DATA_PATH, ignoreCase = true) }
            ?: return null

        val control = read(controlEntry) ?: return null
        if (control.size < 0x18 || !matchesAscii(control, 4, "LZXC")) return null
        var resetInterval = readU32(control, 0x0C).toLong()
        var windowSize = readU32(control, 0x10).toLong()
        val windowsPerReset = readU32(control, 0x14).toLong()
        val version = readU32(control, 0x08)
        if (version == 2) {
            resetInterval *= 0x8000
            windowSize *= 0x8000
        }
        if (resetInterval <= 0 || windowSize < 0x8000) return null

        val table = read(resetEntry) ?: return null
        if (table.size < 0x28) return null
        val blockCount = readU32(table, 0x04)
        val tableOffset = readU32(table, 0x0C)
        val uncompressedLen = readU64(table, 0x10)
        val compressedLen = readU64(table, 0x18)
        val blockLen = readU64(table, 0x20)
        if (blockCount <= 0 || blockLen <= 0 || blockLen > 256 * 1024) return null
        if (compressedLen <= 0 || compressedLen > data.size) return null

        val total = minOf(blockCount.toLong() * blockLen, if (uncompressedLen > 0) uncompressedLen else Long.MAX_VALUE)
        if (total <= 0 || total > MAX_CONTENT_BYTES) return null
        if (resetInterval % (windowSize / 2) != 0L) return null
        val resetBlocks = (resetInterval / (windowSize / 2) * windowsPerReset).toInt()
            .coerceAtLeast(1)

        val windowBits = 63 - java.lang.Long.numberOfLeadingZeros(windowSize)
        val decoder = LzxDecoder(windowBits.toInt())
        val out = java.io.ByteArrayOutputStream(total.toInt())
        val buf = ByteArray(blockLen.toInt())
        val tableBase = tableOffset
        var remaining = total

        for (block in 0 until blockCount) {
            if (remaining <= 0) break
            val startOff = tableBase + block * 8
            if (startOff + 8 > table.size) break
            val start = readU64(table, startOff)
            val end = if (block < blockCount - 1) readU64(table, startOff + 8) else compressedLen
            val len = end - start
            if (len <= 0 || len > blockLen + 6144) break
            val cmpStart = (dataOffset + contentEntry.start + start).toInt()
            if (cmpStart < 0 || cmpStart + len > data.size) break
            if (block % resetBlocks == 0) decoder.reset()
            // 最后一块只装半块数据：只解还缺的那部分，别硬凑满 32K。
            val want = minOf(blockLen, remaining).toInt()
            val ok = try {
                decoder.decompress(data, cmpStart, len.toInt(), buf, want)
            } catch (e: Exception) {
                false
            }
            if (!ok) return null
            out.write(buf, 0, want)
            remaining -= want
        }
        val result = out.toByteArray()
        uncompressed = result
        return result
    }

    // ------------------------------------------------------------ 头部解析

    private fun parse(): Boolean {
        if (data.size < 0x60 || !matchesAscii(0, "ITSF")) return false
        val version = readI32(4)
        val headerLen = readI32(8)
        if (version != 3 && version != 2) return false
        if (headerLen < 0x58 || headerLen > data.size) return false
        dirOffset = readU64(0x48)
        val dirLen = readU64(0x50)
        dataOffset = if (version == 3 && headerLen >= 0x60) readU64(0x58) else dirOffset + dirLen
        if (dirOffset <= 0 || dirOffset + 0x54 > data.size) return false

        val it = dirOffset.toInt()
        if (!matchesAscii(it, "ITSP")) return false
        if (readI32(it + 8) != 0x54) return false
        blockLen = readU32(it + 0x10)
        indexHead = readI32(it + 0x20)
        if (blockLen <= 0 || blockLen > 1 shl 20) return false
        dirOffset += 0x54
        return true
    }

    // ------------------------------------------------------------ 小工具

    private var cwordEnd = 0

    /** 压缩变长整数：每字节 7 位，最高位是续位。 */
    private fun readCWord(at: Int): Long? = readCWord(data, at)?.also { cwordEnd = it.second }?.first

    private fun readCWord(bytes: ByteArray, at: Int): Pair<Long, Int>? {
        var pos = at
        var accum = 0L
        while (pos < bytes.size) {
            val b = bytes[pos].toInt() and 0xFF
            pos++
            if (b and 0x80 == 0) return (accum shl 7) + b to pos
            accum = (accum shl 7) or (b and 0x7F).toLong()
            if (pos - at > 4) return null
        }
        return null
    }

    private fun matchesAscii(offset: Int, text: String): Boolean {
        if (offset < 0 || offset + text.length > data.size) return false
        for (i in text.indices) {
            if ((data[offset + i].toInt() and 0xFF) != text[i].code) return false
        }
        return true
    }

    private fun matchesAscii(bytes: ByteArray, offset: Int, text: String): Boolean {
        if (offset < 0 || offset + text.length > bytes.size) return false
        for (i in text.indices) {
            if ((bytes[offset + i].toInt() and 0xFF) != text[i].code) return false
        }
        return true
    }

    private fun readU32(at: Int): Int = readU32(data, at)

    private fun readU32(bytes: ByteArray, at: Int): Int {
        if (at < 0 || at + 4 > bytes.size) return 0
        return (bytes[at].toInt() and 0xFF) or
            ((bytes[at + 1].toInt() and 0xFF) shl 8) or
            ((bytes[at + 2].toInt() and 0xFF) shl 16) or
            ((bytes[at + 3].toInt() and 0xFF) shl 24)
    }

    private fun readI32(at: Int): Int = readU32(at)

    private fun readU64(at: Int): Long = readU64(data, at)

    private fun readU64(bytes: ByteArray, at: Int): Long {
        if (at < 0 || at + 8 > bytes.size) return 0
        var v = 0L
        for (i in 7 downTo 0) {
            v = (v shl 8) or (bytes[at + i].toLong() and 0xFF)
        }
        return v
    }

    companion object {
        private const val PMGL_LEN = 0x14
        private const val MAX_ENTRY_BYTES = 64 * 1024 * 1024L
        private const val MAX_CONTENT_BYTES = 96L * 1024 * 1024

        private const val CONTENT_PATH = "::DataSpace/Storage/MSCompressed/Content"
        private const val CONTROL_DATA_PATH = "::DataSpace/Storage/MSCompressed/ControlData"
        private const val RESET_TABLE_PATH =
            "::DataSpace/Storage/MSCompressed/Transform/" +
                "{7FC28940-9D31-11D0-9B27-00A0C91E9C7C}/InstanceData/ResetTable"

        fun open(bytes: ByteArray): ChmArchive? {
            if (bytes.size < 0x60) return null
            val archive = ChmArchive(bytes)
            return if (archive.parse()) archive else null
        }
    }
}

/**
 * CHM 里的文字。
 *
 * 目录里剔掉 `/#` `/$` `::` 开头的系统项，剩下的按路径顺序（第 001 章、第 002 章…）
 * 挑 html/htm/xhtml/txt 读出来，剥标签、去重、拼成一本。
 */
object ChmTextExtractor {

    sealed interface Result {
        data class Success(val text: String) : Result

        sealed interface Failure : Result {
            data object NotChm : Failure
            data object Broken : Failure
            data object NoText : Failure
            data object TooLarge : Failure
        }
    }

    private val PAGE_EXT = setOf("htm", "html", "xhtml", "xht", "txt", "text", "md")

    fun supports(fileName: String?): Boolean =
        fileName?.substringAfterLast('.', "")?.lowercase() == "chm"

    fun extract(bytes: ByteArray): Result {
        val archive = ChmArchive.open(bytes) ?: return Result.Failure.NotChm
        val entries = try {
            archive.entries()
        } catch (e: Exception) {
            return Result.Failure.Broken
        }
        if (entries.isEmpty()) return Result.Failure.Broken

        val pages = entries.filter { entry ->
            val path = entry.path
            if (path.startsWith("/#") || path.startsWith("/$") || path.startsWith("::")) return@filter false
            if (entry.length <= 0) return@filter false
            path.substringAfterLast('.', "").lowercase() in PAGE_EXT
        }.sortedBy { it.path }

        val totalBytes = pages.sumOf { it.length }
        if (totalBytes > MAX_TOTAL_BYTES) return Result.Failure.TooLarge
        // 目录里一条文字页都没有：扫描图做的 CHM（整页 GIF/JPG），换文字版才行。
        if (pages.isEmpty()) return Result.Failure.NoText

        val out = StringBuilder(64 * 1024)
        var lastBlock = ""
        var read = 0
        for (page in pages) {
            val raw = try {
                archive.read(page)
            } catch (e: Exception) {
                null
            }
            if (raw == null || raw.isEmpty()) continue
            read++
            val html = decode(raw)
            val plain = if (MARKUP.containsMatchIn(html)) EbookTextExtractor.htmlToText(html) else html
            val trimmed = plain.trim()
            if (trimmed.isEmpty()) continue
            // 同一个导航/版权页被复制成多个名字的情况不少，连续重复的直接吞掉。
            if (trimmed == lastBlock) continue
            lastBlock = trimmed
            out.append(trimmed).append("\n\n")
        }
        if (read == 0) return Result.Failure.Broken
        val text = out.toString().trim()
        return if (text.isBlank()) Result.Failure.NoText else Result.Success(text)
    }

    /** CHM 里的页多半是 GBK，也有 UTF-8：先看 meta，再严格试 UTF-8，最后按 GBK。 */
    private fun decode(raw: ByteArray): String {
        val head = String(raw, 0, minOf(raw.size, 1024), Charsets.ISO_8859_1).lowercase()
        val declared = Regex("charset\\s*=\\s*[\"']?([a-z0-9\\-_]+)").find(head)?.groupValues?.get(1)
        if (declared != null && (declared.contains("gb") || declared.contains("936"))) {
            return String(raw, charset("GBK"))
        }
        if (declared != null && declared.contains("utf")) {
            return String(raw, Charsets.UTF_8)
        }
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return try {
            decoder.decode(java.nio.ByteBuffer.wrap(raw)).toString()
        } catch (e: Exception) {
            String(raw, charset("GBK"))
        }
    }

    private val MARKUP = Regex("<[a-zA-Z/!][^>]{0,200}>")
    private const val MAX_TOTAL_BYTES = 96L * 1024 * 1024
}
