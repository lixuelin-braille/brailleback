/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

/**
 * 路由键（routing key）目标位置归一化。
 *
 * 硬件键表把「激活当前项」绑成 `ROUTE + 127`
 * （`service/tables/keytables/sk/ntk-upstream.ktb.txt:151` 等），127 是就地取的
 * 哨兵值，不是真的第 127 个字符。旧实现拿 127 直接去
 * `DisplaySpans.getAccessibilityNodeFromPosition()` 找节点，文本短于 127 字时
 * 必然取不到，于是落到 `TYPE_COMMAND_FAILED`——摇杆中心 / 回车那个键按下去
 * 只听到一句「命令失败」，比没反应更糟。
 *
 * 这里把「越界」定成明确语义而不是错误：
 * - 位置落在 `[0, textLength)` 内 → 就按该位置找节点（正常路由）；
 * - 其余（负数、超出文本长度、空屏）→ 视为「不指向任何字」，回到当前焦点项。
 *
 * 不把「界内但取不到 span」也算越界：用户确实点了某个具体位置，那里没有
 * 可激活节点就该老实说失败，不能悄悄换成别的东西。
 *
 * 纯逻辑、零 Android 依赖，便于在 JVM 单测里锁死边界。
 */
internal object RoutePositionPolicy {

    /** 键表里「激活当前项」用的哨兵位置；超出任何实际屏幕宽度。 */
    const val CURRENT_ITEM = 127

    /**
     * @param argument 事件里的位置参数（0 起的字符下标，或哨兵 [CURRENT_ITEM]）
     * @param textLength 当前上屏文本长度
     * @return 用于定位节点的字符下标；`-1` 表示「不指向具体字符，应回到当前焦点」
     */
    fun resolve(argument: Int, textLength: Int): Int =
        if (argument < 0 || argument >= textLength) -1 else argument

    /** 该位置是否等价于「激活当前项」。 */
    fun meansCurrentItem(argument: Int, textLength: Int): Boolean =
        resolve(argument, textLength) < 0
}
