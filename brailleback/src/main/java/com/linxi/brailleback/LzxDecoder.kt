package com.linxi.brailleback

/**
 * LZX 解压，CHM 正文用。
 *
 * 照 chmlib 的 lzx.c（Stuart Caie 版本）逐段移植，宏都展开成函数：
 * 位流按「小端 16 位字、字内高位在前」读，Huffman 表按最大表宽直接查表、
 * 超宽的码再逐位走二级表。
 *
 * 只用得到 CHM 的默认参数：窗口 32K～2M、复位间隔按块计。
 */
internal class LzxDecoder(windowBits: Int) {

    private val window = ByteArray(1 shl windowBits)
    private val windowSize = window.size
    private var windowPosn = 0
    private var r0 = 1
    private var r1 = 1
    private var r2 = 1
    private var mainElements = 0
    private var headerRead = false
    private var blockType = 0
    private var blockLen = 0
    private var blockRemaining = 0
    private var intelFilesize = 0
    private var intelCurpos = 0
    private var intelStarted = false

    private val pretreeTable = IntArray((1 shl PRETREE_TABLEBITS) + PRETREE_MAXSYMBOLS * 2)
    private val pretreeLen = IntArray(PRETREE_MAXSYMBOLS + LENTABLE_SAFETY)
    private val mainTable = IntArray((1 shl MAINTREE_TABLEBITS) + MAINTREE_MAXSYMBOLS * 2)
    private val mainLen = IntArray(MAINTREE_MAXSYMBOLS + LENTABLE_SAFETY)
    private val lengthTable = IntArray((1 shl LENGTH_TABLEBITS) + LENGTH_MAXSYMBOLS * 2)
    private val lengthLen = IntArray(LENGTH_MAXSYMBOLS + LENTABLE_SAFETY)
    private val alignedTable = IntArray((1 shl ALIGNED_TABLEBITS) + ALIGNED_MAXSYMBOLS * 2)
    private val alignedLen = IntArray(ALIGNED_MAXSYMBOLS + LENTABLE_SAFETY)

    private var src = ByteArray(0)
    private var srcPos = 0
    private var srcEnd = 0
    private var bitbuf = 0
    private var bitsleft = 0

    init {
        require(windowBits in 15..21) { "window bits out of range: $windowBits" }
        val posnSlots = when (windowBits) {
            20 -> 42
            21 -> 50
            else -> windowBits shl 1
        }
        mainElements = LZX_NUM_CHARS + (posnSlots shl 3)
    }

    fun reset() {
        r0 = 1; r1 = 1; r2 = 1
        headerRead = false
        blockRemaining = 0
        blockType = BLOCKTYPE_INVALID
        intelCurpos = 0
        intelStarted = false
        windowPosn = 0
        mainLen.fill(0)
        lengthLen.fill(0)
    }

    /**
     * 解一块。输入 [input] 的 [offset, offset+length)，输出写满 [output] 的前 [outLength] 字节。
     * 返回是否成功。
     */
    fun decompress(input: ByteArray, offset: Int, length: Int, output: ByteArray, outLength: Int): Boolean {
        // 位流读取会跨过末尾两个字节，留出零填充，省得每步判越界。
        src = input.copyOfRange(offset, minOf(input.size, offset + length + 4))
        srcPos = 0
        srcEnd = minOf(length, src.size)
        bitbuf = 0
        bitsleft = 0

        var togo = outLength
                var mainElement: Int
        var matchLength: Int
        var matchOffset: Int

        if (!headerRead) {
            var i = 0
            var j = 0
            val k = readBits(1)
            if (k != 0) {
                i = readBits(16)
                j = readBits(16)
            }
            intelFilesize = (i shl 16) or j
            headerRead = true
        }

        while (togo > 0) {
            if (blockRemaining == 0) {
                // 只有上一块是「不压缩」时才需要重新对齐位流；普通块是接着读的。
                if (blockType == BLOCKTYPE_UNCOMPRESSED) {
                    if ((blockLen and 1) != 0) srcPos++ // 按字对齐
                    bitbuf = 0
                    bitsleft = 0
                }
                blockType = readBits(3)
                val hi = readBits(16)
                val lo = readBits(8)
                blockLen = (hi shl 8) or lo
                blockRemaining = blockLen
                when (blockType) {
                    BLOCKTYPE_ALIGNED -> {
                        for (i in 0 until 8) alignedLen[i] = readBits(3)
                        if (!buildTable(ALIGNED_MAXSYMBOLS, ALIGNED_TABLEBITS, alignedLen, alignedTable)) {
                            return false
                        }
                        if (!readMainAndLength()) return false
                    }
                    BLOCKTYPE_VERBATIM -> {
                        if (!readMainAndLength()) return false
                    }
                    BLOCKTYPE_UNCOMPRESSED -> {
                        intelStarted = true
                        ensureBits(16)
                        if (bitsleft > 16) srcPos -= 2
                        val v0 = readLe32() ?: return false
                        val v1 = readLe32() ?: return false
                        val v2 = readLe32() ?: return false
                        r0 = v0
                        r1 = v1
                        r2 = v2
                    }
                    else -> return false
                }
            }
            if (srcPos > srcEnd + 2) return false

            var thisRun = blockRemaining
            if (thisRun > togo) thisRun = togo
            togo -= thisRun
            blockRemaining -= thisRun
            windowPosn = windowPosn and (windowSize - 1)
            if (windowPosn + thisRun > windowSize) return false

            when (blockType) {
                BLOCKTYPE_VERBATIM, BLOCKTYPE_ALIGNED -> {
                    while (thisRun > 0) {
                        mainElement = huffSym(mainTable, mainLen, MAINTREE_MAXSYMBOLS, MAINTREE_TABLEBITS)
                        if (mainElement < 0) return false
                        if (mainElement < LZX_NUM_CHARS) {
                            window[windowPosn++] = mainElement.toByte()
                            thisRun--
                        } else {
                            var elem = mainElement - LZX_NUM_CHARS
                            matchLength = elem and LZX_NUM_PRIMARY_LENGTHS
                            if (matchLength == LZX_NUM_PRIMARY_LENGTHS) {
                                val footer = huffSym(lengthTable, lengthLen, LENGTH_MAXSYMBOLS, LENGTH_TABLEBITS)
                                if (footer < 0) return false
                                matchLength += footer
                            }
                            matchLength += LZX_MIN_MATCH
                            matchOffset = elem shr 3
                            if (matchOffset > 2) {
                                if (blockType == BLOCKTYPE_ALIGNED) {
                                    var extra = EXTRA_BITS[matchOffset]
                                    matchOffset = POSITION_BASE[matchOffset] - 2
                                    if (extra > 3) {
                                        extra -= 3
                                        matchOffset += readBits(extra) shl 3
                                        val aligned = huffSym(alignedTable, alignedLen, ALIGNED_MAXSYMBOLS, ALIGNED_TABLEBITS)
                                        if (aligned < 0) return false
                                        matchOffset += aligned
                                    } else if (extra == 3) {
                                        val aligned = huffSym(alignedTable, alignedLen, ALIGNED_MAXSYMBOLS, ALIGNED_TABLEBITS)
                                        if (aligned < 0) return false
                                        matchOffset += aligned
                                    } else if (extra > 0) {
                                        matchOffset += readBits(extra)
                                    } else {
                                        matchOffset = 1
                                    }
                                } else {
                                    if (matchOffset != 3) {
                                        val extra = EXTRA_BITS[matchOffset]
                                        matchOffset = POSITION_BASE[matchOffset] - 2 + readBits(extra)
                                    } else {
                                        matchOffset = 1
                                    }
                                }
                                r2 = r1; r1 = r0; r0 = matchOffset
                            } else if (matchOffset == 0) {
                                matchOffset = r0
                            } else if (matchOffset == 1) {
                                matchOffset = r1
                                r1 = r0; r0 = matchOffset
                            } else {
                                matchOffset = r2
                                r2 = r0; r0 = matchOffset
                            }
                            var dest = windowPosn
                            var from = dest - matchOffset
                            if (from < 0) return false
                            windowPosn += matchLength
                            if (windowPosn > windowSize) return false
                            thisRun -= matchLength
                            var left = matchLength
                            while (left > 0) {
                                // 源可能落在环形窗口的负半圈，要折到末尾去取。
                                var readAt = from
                                if (readAt < 0) readAt += windowSize
                                window[dest] = window[readAt]
                                dest++
                                from++
                                left--
                            }
                        }
                    }
                }
                BLOCKTYPE_UNCOMPRESSED -> {
                    if (srcPos + thisRun > srcEnd) return false
                    System.arraycopy(src, srcPos, window, windowPosn, thisRun)
                    srcPos += thisRun
                    windowPosn += thisRun
                }
                else -> return false
            }
        }
        if (togo != 0) return false

        val start = (if (windowPosn == 0) windowSize else windowPosn) - outLength
        if (start < 0) return false
        System.arraycopy(window, start, output, 0, outLength)
        applyIntelE8(output, outLength)
        return true
    }

    private fun readMainAndLength(): Boolean {
        if (!readLens(mainLen, 0, 256)) return false
        if (!readLens(mainLen, 256, mainElements)) return false
        if (!buildTable(MAINTREE_MAXSYMBOLS, MAINTREE_TABLEBITS, mainLen, mainTable)) return false
        if (mainLen[0xE8] != 0) intelStarted = true
        if (!readLens(lengthLen, 0, LZX_NUM_SECONDARY_LENGTHS)) return false
        return buildTable(LENGTH_MAXSYMBOLS, LENGTH_TABLEBITS, lengthLen, lengthTable)
    }

    /** 读小端 32 位；源数据不足 4 字节时返回 null，由调用方判失败。 */
    private fun readLe32(): Int? {
        if (srcPos + 4 > src.size) return null
        val v = (src[srcPos].toInt() and 0xFF) or
            ((src[srcPos + 1].toInt() and 0xFF) shl 8) or
            ((src[srcPos + 2].toInt() and 0xFF) shl 16) or
            ((src[srcPos + 3].toInt() and 0xFF) shl 24)
        srcPos += 4
        return v
    }

    private fun applyIntelE8(data: ByteArray, len: Int) {
        if (intelFilesize == 0) {
            intelCurpos += len
            return
        }
        if (len <= 6 || !intelStarted) {
            intelCurpos += len
            return
        }
        var curpos = intelCurpos
        intelCurpos = curpos + len
        var i = 0
        val end = len - 10
        while (i < end) {
            if ((data[i].toInt() and 0xFF) != 0xE8) {
                i++
                curpos++
                continue
            }
            i++
            if (i + 3 >= len) break
            val absOff = (data[i].toInt() and 0xFF) or
                ((data[i + 1].toInt() and 0xFF) shl 8) or
                ((data[i + 2].toInt() and 0xFF) shl 16) or
                ((data[i + 3].toInt() and 0xFF) shl 24)
            if (absOff >= -curpos && absOff < intelFilesize) {
                val rel = if (absOff >= 0) absOff - curpos else absOff + intelFilesize
                data[i] = (rel and 0xFF).toByte()
                data[i + 1] = ((rel shr 8) and 0xFF).toByte()
                data[i + 2] = ((rel shr 16) and 0xFF).toByte()
                data[i + 3] = ((rel shr 24) and 0xFF).toByte()
            }
            i += 4
            curpos += 5
        }
    }

    // ---------------------------------------------------------------- 位流

    private fun ensureBits(n: Int) {
        while (bitsleft < n) {
            // 源已耗尽：不再越界取字节，剩余位按零填充，后续码表 / 长度读不出有效符号时返回失败。
            if (srcPos >= src.size) return
            val lo = src[srcPos].toInt() and 0xFF
            val hi = if (srcPos + 1 < src.size) src[srcPos + 1].toInt() and 0xFF else 0
            srcPos += 2
            val word = (hi shl 8) or lo
            bitbuf = bitbuf or (word shl (32 - 16 - bitsleft))
            bitsleft += 16
        }
    }

    private fun readBits(n: Int): Int {
        if (n == 0) return 0
        ensureBits(n)
        val v = bitbuf ushr (32 - n)
        bitbuf = bitbuf shl n
        bitsleft -= n
        return v
    }

    private fun huffSym(table: IntArray, lens: IntArray, maxSymbols: Int, tableBits: Int): Int {
        ensureBits(16)
        var i = table[bitbuf ushr (32 - tableBits)]
        if (i >= maxSymbols) {
            var j = 1 shl (32 - tableBits)
            while (true) {
                j = j shr 1
                i = i shl 1
                if ((bitbuf and j) != 0) i = i or 1
                if (j == 0) return -1
                i = table[i]
                if (i < maxSymbols) break
            }
        }
        val bits = lens[i]
        bitbuf = bitbuf shl bits
        bitsleft -= bits
        return i
    }

    private fun buildTable(nsyms: Int, nbits: Int, length: IntArray, table: IntArray): Boolean {
        var pos = 0
        var tableMask = 1 shl nbits
        var bitMask = tableMask shr 1
        var nextSymbol = bitMask
        var bitNum = 1
        while (bitNum <= nbits) {
            for (sym in 0 until nsyms) {
                if (length[sym] == bitNum) {
                    var leaf = pos
                    pos += bitMask
                    if (pos > tableMask) return false
                    var fill = bitMask
                    while (fill-- > 0) table[leaf++] = sym
                }
            }
            bitMask = bitMask shr 1
            bitNum++
        }
        if (pos != tableMask) {
            for (sym in pos until tableMask) table[sym] = 0
            pos = pos shl 16
            tableMask = tableMask shl 16
            bitMask = 1 shl 15
            while (bitNum <= 16) {
                for (sym in 0 until nsyms) {
                    if (length[sym] == bitNum) {
                        var leaf = pos shr 16
                        var fill = 0
                        while (fill < bitNum - nbits) {
                            if (table[leaf] == 0) {
                                table[nextSymbol shl 1] = 0
                                table[(nextSymbol shl 1) + 1] = 0
                                table[leaf] = nextSymbol++
                            }
                            leaf = table[leaf] shl 1
                            if (((pos shr (15 - fill)) and 1) != 0) leaf++
                            fill++
                        }
                        table[leaf] = sym
                        pos += bitMask
                        if (pos > tableMask) return false
                    }
                }
                bitMask = bitMask shr 1
                bitNum++
            }
        }
        if (pos == tableMask) return true
        for (sym in 0 until nsyms) if (length[sym] != 0) return false
        return true
    }

    private fun readLens(lens: IntArray, first: Int, last: Int): Boolean {
        for (x in 0 until 20) pretreeLen[x] = readBits(4)
        if (!buildTable(PRETREE_MAXSYMBOLS, PRETREE_TABLEBITS, pretreeLen, pretreeTable)) return false
        var x = first
        while (x < last) {
            var z = huffSym(pretreeTable, pretreeLen, PRETREE_MAXSYMBOLS, PRETREE_TABLEBITS)
            if (z < 0) return false
            when (z) {
                17 -> {
                    var y = readBits(4) + 4
                    while (y-- > 0 && x < last) lens[x++] = 0
                }
                18 -> {
                    var y = readBits(5) + 20
                    while (y-- > 0 && x < last) lens[x++] = 0
                }
                19 -> {
                    var y = readBits(1) + 4
                    var z2 = huffSym(pretreeTable, pretreeLen, PRETREE_MAXSYMBOLS, PRETREE_TABLEBITS)
                    if (z2 < 0) return false
                    var v = lens[x] - z2
                    if (v < 0) v += 17
                    while (y-- > 0 && x < last) lens[x++] = v
                }
                else -> {
                    var v = lens[x] - z
                    if (v < 0) v += 17
                    lens[x++] = v
                }
            }
        }
        return true
    }

    private companion object {
        const val LZX_MIN_MATCH = 2
        const val LZX_NUM_CHARS = 256
        const val LZX_NUM_PRIMARY_LENGTHS = 7
        const val LZX_NUM_SECONDARY_LENGTHS = 249
        const val LENTABLE_SAFETY = 64

        const val BLOCKTYPE_INVALID = 0
        const val BLOCKTYPE_VERBATIM = 1
        const val BLOCKTYPE_ALIGNED = 2
        const val BLOCKTYPE_UNCOMPRESSED = 3

        const val PRETREE_MAXSYMBOLS = 20
        const val PRETREE_TABLEBITS = 6
        const val MAINTREE_MAXSYMBOLS = LZX_NUM_CHARS + 50 * 8
        const val MAINTREE_TABLEBITS = 12
        const val LENGTH_MAXSYMBOLS = LZX_NUM_SECONDARY_LENGTHS + 1
        const val LENGTH_TABLEBITS = 12
        const val ALIGNED_MAXSYMBOLS = 8
        const val ALIGNED_TABLEBITS = 7

        val EXTRA_BITS = intArrayOf(
            0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6,
            7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13, 14, 14,
            15, 15, 16, 16, 17, 17, 17, 17, 17, 17, 17, 17, 17, 17, 17, 17,
            17, 17, 17,
        )

        val POSITION_BASE = intArrayOf(
            0, 1, 2, 3, 4, 6, 8, 12, 16, 24, 32, 48, 64, 96, 128, 192,
            256, 384, 512, 768, 1024, 1536, 2048, 3072, 4096, 6144, 8192, 12288, 16384, 24576, 32768, 49152,
            65536, 98304, 131072, 196608, 262144, 393216, 524288, 655360, 786432, 917504, 1048576, 1179648,
            1310720, 1441792, 1572864, 1703936, 1835008, 1966080, 2097152,
        )
    }
}
