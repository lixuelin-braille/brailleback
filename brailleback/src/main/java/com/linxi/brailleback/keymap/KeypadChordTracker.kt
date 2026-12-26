/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package com.linxi.brailleback.keymap

/**
 * 蓝牙数字小键盘六键测试的状态机。
 *
 * 只记录当前按住的键和每一次「全部松开」后的本次成绩，不依赖 Android 类，
 * 方便单元测试。六个点键按键盘上的两列记作 7、4、1 和 9、6、3：
 * 左列 7/4/1 对应盲文 1/2/3 点，右列 9/6/3 对应 4/5/6 点。
 */
internal class KeypadChordTracker {

    data class AttemptResult(
        val dotCount: Int,
        val missingDots: List<String>,
        val otherLabels: List<String>,
    ) {
        val passed: Boolean get() = dotCount == DOT_ORDER.size
    }

    companion object {
        val DOT_ORDER: List<String> = listOf("7", "4", "1", "9", "6", "3")
        val DOT_SET: Set<String> = DOT_ORDER.toSet()
    }

    private val heldDots = LinkedHashSet<String>()
    private val heldOthers = LinkedHashSet<String>()
    private val attemptOthers = LinkedHashSet<String>()
    private var maxDots: Set<String> = emptySet()
    private var allSixAnnounced = false

    val heldDotCount: Int get() = heldDots.size

    /** 当前按住的键，点键按 7、4、1、9、6、3 的顺序排在前面。 */
    val heldLabels: List<String>
        get() = DOT_ORDER.filter { it in heldDots } + heldOthers

    val allReleased: Boolean get() = heldDots.isEmpty() && heldOthers.isEmpty()

    /**
     * 记录一个点键按下。返回 true 表示六个点键第一次凑齐，调用方应立刻播报成功。
     */
    fun downDot(dot: String): Boolean {
        require(dot in DOT_SET) { "未知点键：$dot" }
        val added = heldDots.add(dot)
        if (added) {
            if (heldDots.size > maxDots.size) {
                maxDots = heldDots.toSet()
            }
            if (heldDots.size == DOT_ORDER.size && !allSixAnnounced) {
                allSixAnnounced = true
                return true
            }
        }
        return false
    }

    fun upDot(dot: String) {
        heldDots.remove(dot)
    }

    /** 记录一个非点键按下，例如减号、数字 0、回车或 NumLock。 */
    fun downOther(label: String) {
        heldOthers.add(label)
        attemptOthers.add(label)
    }

    fun upOther(label: String) {
        heldOthers.remove(label)
    }

    /**
     * 所有键都已松开时结算本次尝试；如果本次什么都没按，返回 null。
     * 结算后自动清空本次记录，准备下一次测试。
     */
    fun finishIfAllReleased(): AttemptResult? {
        if (!allReleased) {
            return null
        }
        if (maxDots.isEmpty() && attemptOthers.isEmpty()) {
            return null
        }
        val result = AttemptResult(
            dotCount = maxDots.size,
            missingDots = DOT_ORDER.filter { it !in maxDots },
            otherLabels = attemptOthers.toList(),
        )
        resetAttempt()
        return result
    }

    fun resetAttempt() {
        heldDots.clear()
        heldOthers.clear()
        attemptOthers.clear()
        maxDots = emptySet()
        allSixAnnounced = false
    }
}
