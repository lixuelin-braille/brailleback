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
 * 自定义键位页「按键学习」捕获到的一次按键。
 *
 * 对照 Google TalkBack 的 `KeyComboDialog` / `KeyComboAssignmentDialog`：
 * 用户按下实体键或组合键后，界面先如实显示「你按了哪个键」，再等他确认才落盘；
 * 这里就是那条待确认的结果。
 *
 * @param commandName 按键命令符号名，写入映射表时作为源（`source`）。
 * @param keyLabel 这个键组合的名字，例如 `LeftCtrlRight + RightCtrlRight`；
 *   设备没上报键位表时可能为空，界面回退显示命令符号名。
 * @param defaultActionLabel 这个键现在的默认动作，例如「导航到下一行」；查不到为 null。
 * @param assignable 是否允许把它当成可改写的源按键。触摸点、盲文点位、
 *   系统保留命令（见 [BrailleKeyMapPolicy.REMAPPABLE_COMMANDS]）都是 false。
 */
internal data class LearnedKey(
    val commandName: String,
    val keyLabel: String,
    val defaultActionLabel: String?,
    val assignable: Boolean,
) {

    /** 界面展示用的键名，绝不返回空串。 */
    val displayLabel: String
        get() = keyLabel.ifBlank { commandName }
}
