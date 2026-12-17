/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * Kindle 的 HUFF/CDIC 解压（compression = 17480）。
 *
 * 市面上大量 azw3 / 由 KindleGen 生成的 mobi 用这套压缩：正文是一串变长
 * Huffman 码，每个码指到 CDIC 词典里的一段字节；词典项本身也可能是压缩过的
 * （flag 位为 0），要递归解开。这套格式没有公开规范文档，实现按 kindleunpack
 * 的既有做法逐条对齐：HUFF 记录里的 dict1（256 项）给「码长 + 是否终结 + 上界」，
 * dict2（64 项）给每个码长的下界与上界；CDIC 记录给词典切片。
 *
 * 解码是逐条记录独立的：每条正文记录从字节边界重新开始，所以可以按记录并行拆。
 * 记录尾部还有 1～4 字节的额外数据（多字节字符重叠 + TBS），数量由 EXTH 121
 * 的位标记决定，不先剪掉会解出乱码——真实书上就这么错过。
 */

package com.linxi.brailleback

internal class MobiHuffCdic(huffRecord: ByteArray, cdicRecords: List<ByteArray>) {

    private class Entry(val slice: ByteArray, var expanded: Boolean)

    /** 256 项：按码的前 8 位直接索引。 */
    private val codeLength = IntArray(256)
    private val terminal = BooleanArray(256)
    private val upperBound = LongArray(256)

    /** 每个码长（1..32）的码字下界与上界，用的是 32 位无符号值的 64 位表示。 */
    private val lowerBound = LongArray(33)
    private val boundByLength = LongArray(33)

    private val dictionary = ArrayList<Entry>(4096)

    /** 词典项递归展开的深度上限：超出就安全返回空，不再向下解。 */
    private val maxExpandDepth = 64

    init {
        require(huffRecord.size >= 16 && readAscii(huffRecord, 0, 4) == "HUFF") {
            "HUFF 记录头不对"
        }
        val off1 = readU32(huffRecord, 8) ?: error("HUFF 缺少 dict1 偏移")
        val off2 = readU32(huffRecord, 12) ?: error("HUFF 缺少 dict2 偏移")
        for (i in 0 until 256) {
            val v = readU32(huffRecord, off1 + i * 4) ?: error("dict1 越界")
            val length = v and 0x1F
            val term = (v and 0x80) != 0
            require(length != 0) { "dict1 出现码长 0" }
            require(length > 8 || term) { "短码必须是终结码" }
            codeLength[i] = length
            terminal[i] = term
            upperBound[i] = ((v ushr 8).toLong() + 1 shl (32 - length)) - 1
        }
        for (i in 0 until 64 step 2) {
            val min = readU32(huffRecord, off2 + i * 4) ?: 0
            val max = readU32(huffRecord, off2 + (i + 1) * 4) ?: 0
            val length = i / 2 + 1
            lowerBound[length] = min.toLong() shl (32 - length)
            boundByLength[length] = ((max.toLong() + 1) shl (32 - length)) - 1
        }
        for (cdic in cdicRecords) addCdic(cdic)
        require(dictionary.isNotEmpty()) { "CDIC 词典是空的" }
    }

    private fun addCdic(cdic: ByteArray) {
        if (cdic.size < 16 || readAscii(cdic, 0, 4) != "CDIC") return
        val phrases = readU32(cdic, 8) ?: return
        val bits = readU32(cdic, 12) ?: return
        val count = minOf(1 shl bits.coerceIn(0, 16), phrases - dictionary.size)
        for (i in 0 until count) {
            val offset = readU16(cdic, 16 + i * 2)
            val lengthField = offset?.let { readU16(cdic, 16 + it) }
            val begin = 18 + (offset ?: 0)
            val length = (lengthField ?: 0) and 0x7FFF
            // 切不出来的项也要占一个位，否则后面所有词典索引都会错位。
            val slice = if (offset == null || begin + length > cdic.size || length <= 0) {
                ByteArray(0)
            } else {
                cdic.copyOfRange(begin, begin + length)
            }
            // 长度字段最高位 = 1 表示这一段本身就是明文，不必再解一遍。
            dictionary.add(Entry(slice, (lengthField ?: 0) and 0x8000 != 0))
        }
    }

    fun decode(record: ByteArray): ByteArray = decode(record, 0, HashSet())

    private fun decode(record: ByteArray, depth: Int, active: MutableSet<Int>): ByteArray {
        if (record.isEmpty()) return ByteArray(0)
        // 尾部留 8 个 0，读满 64 位窗口时不必反复判边界。
        val data = record.copyOf(record.size + 8)
        val out = java.io.ByteArrayOutputStream(record.size * 4)
        var bitsLeft = record.size * 8
        var pos = 0
        var window = readU64(data, pos)
        var available = 32
        while (true) {
            if (available <= 0) {
                pos += 4
                window = readU64(data, pos)
                available += 32
            }
            var code = (window ushr available) and 0xFFFFFFFFL
            var index = (code ushr 24).toInt()
            var length = codeLength[index]
            var maxCode = upperBound[index]
            if (!terminal[index]) {
                while (length <= 32 && code < lowerBound[length]) length++
                if (length > 32) break
                maxCode = boundByLength[length]
            }
            available -= length
            bitsLeft -= length
            if (bitsLeft < 0) break
            val slot = ((maxCode - code) ushr (32 - length)).toInt()
            if (slot !in dictionary.indices) break
            out.write(expand(slot, depth, active))
        }
        return out.toByteArray()
    }

    private fun expand(slot: Int, depth: Int, active: MutableSet<Int>): ByteArray {
        val entry = dictionary[slot]
        if (entry.expanded) return entry.slice
        // 循环引用（自己正在展开中）或嵌套超过深度上限：返回空，不再向下递归，避免栈溢出 / 死循环。
        if (depth >= maxExpandDepth || slot in active) return ByteArray(0)
        active.add(slot)
        // 词典项本身是压缩的：解开后替换掉原切片，免得同一个词反复解。
        val plain = decode(entry.slice, depth + 1, active)
        active.remove(slot)
        dictionary[slot] = Entry(plain, true)
        return plain
    }

    private fun readAscii(data: ByteArray, offset: Int, length: Int): String {
        if (offset < 0 || offset + length > data.size) return ""
        return String(data, offset, length, Charsets.US_ASCII)
    }

    private fun readU16(data: ByteArray, offset: Int): Int? {
        if (offset < 0 || offset + 2 > data.size) return null
        return ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
    }

    private fun readU32(data: ByteArray, offset: Int): Int? {
        if (offset < 0 || offset + 4 > data.size) return null
        var value = 0
        for (i in 0 until 4) value = (value shl 8) or (data[offset + i].toInt() and 0xFF)
        return if (value < 0) null else value
    }

    private fun readU64(data: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 8) {
            val b = if (offset + i < data.size) data[offset + i].toInt() and 0xFF else 0
            value = (value shl 8) or b.toLong()
        }
        return value
    }
}
