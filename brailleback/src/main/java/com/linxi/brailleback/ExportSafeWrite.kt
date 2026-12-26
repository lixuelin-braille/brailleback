/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * docs/254 分区 03 修复的纯 JVM 辅助：写盘片段采集、回读内容级比对、文字工具输入上限。
 *
 * 这些逻辑不碰 Android 框架（ContentResolver / SAF / Activity），可直接在 JVM 单测里钉住：
 * - [FragmentCapture] 写流过程中只留头/尾各一段字节，避免为回读校验整本进内存；
 * - [ReadbackVerify] 字节数 + 首末片段比对，替代只比字节数的弱校验；
 * - [TextLimits] 三个文字工具共用的输入长度守卫阈值。
 */

package com.linxi.brailleback

import java.io.InputStream

/** 回读片段默认保留的字节数（头/尾各这么多）。 */
internal const val READBACK_FRAGMENT_LIMIT = 256

/**
 * 写流过程中采集首/尾字节片段：头取前 N 字节，尾用定长环形缓冲保留最近 N 字节。
 *
 * 大书只占两个片段缓冲，不攒整份输出；回读时拿首末片段与写出内容比对，
 * 比「只比字节数」多兜住 provider 截断、尾部补零、中段写花这几类问题。
 */
internal class FragmentCapture(
    private val limit: Int = READBACK_FRAGMENT_LIMIT,
) {
    private val head = ByteArray(limit)
    private var headLen = 0
    private val tailRing = ByteArray(limit)
    private var tailLen = 0
    private var ringStart = 0

    /** 已写出的字节总数。 */
    var size: Long = 0
        private set

    /** 写入一段字节；[buffer] 从 [off] 起读 [len] 个。 */
    fun write(buffer: ByteArray, off: Int, len: Int) {
        if (len <= 0) return
        for (i in 0 until len) {
            val b = buffer[off + i]
            if (headLen < limit) head[headLen++] = b
            tailRing[ringStart] = b
            ringStart = (ringStart + 1) % limit
            if (tailLen < limit) tailLen++
        }
        size += len
    }

    /** 头部片段（最长 [limit] 字节）。 */
    fun headBytes(): ByteArray = head.copyOf(headLen)

    /** 尾部片段（最长 [limit] 字节，按旧→新顺序）。 */
    fun tailBytes(): ByteArray {
        if (tailLen == 0) return ByteArray(0)
        val out = ByteArray(tailLen)
        // 旧→新：未写满一圈时起点是 0，写满后起点才是 ringStart。
        val start = (ringStart - tailLen + limit) % limit
        repeat(tailLen) { k -> out[k] = tailRing[(start + k) % limit] }
        return out
    }
}

/** 回读校验的纯比对逻辑：字节数一致且首末片段一致才算通过。 */
internal object ReadbackVerify {

    /**
     * 比对写出与回读的两份内容。
     *
     * 长度不一致直接判失败；长度一致时再比头片段与尾片段。内容短于片段上限时
     * 头片段即全文，尾片段与之重合，两边都会比到，不会漏。
     */
    fun fragmentsMatch(
        expectedSize: Long,
        expectedHead: ByteArray,
        expectedTail: ByteArray,
        actualSize: Long,
        actualHead: ByteArray,
        actualTail: ByteArray,
    ): Boolean {
        if (expectedSize != actualSize) return false
        if (!expectedHead.contentEquals(actualHead)) return false
        return expectedTail.contentEquals(actualTail)
    }
}

/**
 * 从输入流读完后取首/尾片段：流式扫一遍，环形缓冲只留尾 N 字节。
 *
 * 供回读校验使用：重新打开目标文件后扫一遍流，不把整本读进内存。
 */
internal fun readHeadTailFragments(
    input: InputStream,
    limit: Int = READBACK_FRAGMENT_LIMIT,
): Pair<ByteArray, ByteArray> {
    val head = ByteArray(limit)
    var headLen = 0
    val tailRing = ByteArray(limit)
    var tailLen = 0
    var ringStart = 0
    val buf = ByteArray(4096)
    while (true) {
        val n = input.read(buf)
        if (n <= 0) break
        for (i in 0 until n) {
            val b = buf[i]
            if (headLen < limit) head[headLen++] = b
            tailRing[ringStart] = b
            ringStart = (ringStart + 1) % limit
            if (tailLen < limit) tailLen++
        }
    }
    val tail = ByteArray(tailLen)
    val start = (ringStart - tailLen + limit) % limit
    repeat(tailLen) { k -> tail[k] = tailRing[(start + k) % limit] }
    return head.copyOf(headLen) to tail
}

/** 三个文字工具（格式转换 / 盲汉翻译 / 点位查字）共用的输入长度守卫。 */
internal object TextLimits {

    /** 单次输入允许的最大字符数：超过即明确提示，不进转换/翻译链路。 */
    const val MAX_TOOL_INPUT_CHARS = 20_000

    fun withinLimit(text: CharSequence): Boolean = text.length <= MAX_TOOL_INPUT_CHARS
}
