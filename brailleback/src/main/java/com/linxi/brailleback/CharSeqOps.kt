/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读流从 String 放宽到 CharSequence 之后，各处要用的几个小工具：
 * 定点找字符、切片、盲文格统计。都是 Kotlin 标准库对 String 才有的成员，
 * 换成 CharSequence 后需要自己补一份，语义必须与 String 版本逐条对齐。
 *
 * 目的：让 [BrailleCellStream]（一格一字节）与 String（一格两字节）走同一套
 * 阅读逻辑，小书仍用 String，大书（千万格级）切到紧凑流，代码只写一份。
 */

package com.linxi.brailleback

/** 与 `String.indexOf(c, fromIndex)` 同义。 */
internal fun CharSequence.indexOfChar(c: Char, fromIndex: Int): Int {
    var i = fromIndex.coerceAtLeast(0)
    while (i < length) {
        if (this[i] == c) return i
        i++
    }
    return -1
}

/** 与 `String.lastIndexOf(c, fromIndex)` 同义：从 [fromIndex] 往回找，含该位。 */
internal fun CharSequence.lastIndexOfChar(c: Char, fromIndex: Int): Int {
    var i = fromIndex.coerceAtMost(length - 1)
    while (i >= 0) {
        if (this[i] == c) return i
        i--
    }
    return -1
}

/** 与 `String.substring(from, to)` 同义；越界夹到合法范围，不抛异常。 */
internal fun CharSequence.sliceOf(from: Int, to: Int = length): String {
    val start = from.coerceIn(0, length)
    val end = to.coerceIn(start, length)
    if (start == end) return ""
    if (this is String) return substring(start, end)
    if (this is BrailleCellStream) return (this as BrailleCellStream).slice(start, end)
    val sb = StringBuilder(end - start)
    for (i in start until end) sb.append(this[i])
    return sb.toString()
}

/**
 * 0..length-1 中是否存在盲文点位字符（U+2800–U+28FF）。
 * 大数据下别写成 `any {}`：CharSequence 不是 Iterable，而且逐格装箱太贵。
 */
internal fun CharSequence.hasBrailleCell(): Boolean {
    for (i in 0 until length) {
        if (this[i].code in 0x2800..0x28FF) return true
    }
    return false
}

/** 全文盲文格数（不含段间换行）。 */
internal fun CharSequence.countBrailleCells(): Int {
    if (this is BrailleCellStream) return (this as BrailleCellStream).brailleCells
    var n = 0
    for (i in 0 until length) {
        if (this[i].code in 0x2800..0x28FF) n++
    }
    return n
}

/**
 * 流下标 [index] 之前有多少盲文格。
 *
 * 紧凑流自带二分换行表，O(log 段数)；String 只能从头数——小书可以接受，
 * 千万格级必须走紧凑流，否则每翻一页都要扫全本。
 */
internal fun CharSequence.cellsBefore(index: Int): Int {
    if (this is BrailleCellStream) return (this as BrailleCellStream).cellsBefore(index)
    val end = index.coerceIn(0, length)
    var n = 0
    for (i in 0 until end) {
        if (this[i].code in 0x2800..0x28FF) n++
    }
    return n
}
