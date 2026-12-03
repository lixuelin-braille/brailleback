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

import com.googlecode.eyesfree.braille.display.BrailleInputEvent
import com.googlecode.eyesfree.braille.display.BrailleKeyBinding

/**
 * 一次按键的「这是什么键」结果。
 *
 * @param keyLabel 这个键叫什么，例如 `LeftCtrlRight`、`Space + Dot1`。
 * @param actionLabel 这个键做什么，例如「导航到下一行」；命令不在帮助表里时为 null。
 * @param commandName 命令符号名，用于无法识别的键，例如 `CMD_NAV_WINDOW_NEXT`。
 * @param matched 是否在设备的键位表里找到了这个命令。
 */
internal data class KeyProbeResult(
    val keyLabel: String,
    val actionLabel: String?,
    val commandName: String,
    val matched: Boolean,
)

/**
 * 把一次按键翻译成人能听懂的一句话。
 *
 * 帮助页原来只能「看」键位表，用户想知道某个键是哪个键、干什么，得先按键再回来找行。
 * 这里把「按下的键」翻译成「键名 + 动作」，界面和语音都用这一份结果。
 */
internal object KeyProbeDescriber {

    /**
     * @param command 按键命令，见 [BrailleInputEvent]。
     * @param commandName 命令符号名，无法识别时用它兜底。
     * @param argument 命令参数，触摸点命令里是 0 起的格子位置。
     * @param bindings 设备上报的键位表，未连接时可为 null。
     * @param friendlyKeyNames 键名到友好名的映射。
     * @param actionLabels 命令到动作说明的映射，来自帮助表的命令描述。
     * @param delimiter 组合键之间的分隔符。
     * @param routingLabel 触摸点的说法，例如「触摸点」。
     */
    fun describe(
        command: Int,
        commandName: String,
        argument: Int,
        bindings: Array<BrailleKeyBinding>?,
        friendlyKeyNames: Map<String, String>,
        actionLabels: Map<Int, String>,
        delimiter: String,
        routingLabel: String,
    ): KeyProbeResult {
        val actionLabel = actionLabels[command]
        if (command == BrailleInputEvent.CMD_ROUTE ||
            command == BrailleInputEvent.CMD_LONG_PRESS_ROUTE
        ) {
            // 触摸点不是实体键，按格子位置说话，用户才知道自己摸到了第几格。
            val keyLabel = String.format("%s %d", routingLabel, argument + 1)
            return KeyProbeResult(keyLabel, actionLabel, commandName, true)
        }
        val binding = findBinding(command, bindings)
        if (binding == null) {
            return KeyProbeResult("", actionLabel, commandName, false)
        }
        val keyLabel = binding.keyNames
            .joinToString(delimiter) { friendlyKeyNames[it] ?: it }
        if (keyLabel.isEmpty()) {
            return KeyProbeResult("", actionLabel, commandName, false)
        }
        return KeyProbeResult(keyLabel, actionLabel, commandName, true)
    }

    /**
     * 同一个命令可能有多条绑定（例如「上一行」和「上一行」的长按版本），
     * 取键数最少的一条：它是最短、用户最可能按的组合。
     */
    private fun findBinding(
        command: Int,
        bindings: Array<BrailleKeyBinding>?,
    ): BrailleKeyBinding? {
        if (bindings == null) {
            return null
        }
        var best: BrailleKeyBinding? = null
        for (binding in bindings) {
            if (binding.command != command || binding.keyNames.isEmpty()) {
                continue
            }
            val current = best
            if (current == null || binding.keyNames.size < current.keyNames.size) {
                best = binding
            }
        }
        return best
    }
}
