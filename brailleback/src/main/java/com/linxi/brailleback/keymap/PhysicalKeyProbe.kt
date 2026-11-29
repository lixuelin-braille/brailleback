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
 * 判断一台点显器到底有没有实体按键。
 *
 * brltty 给每台设备配的键位表里几乎总有「触摸点」这一类虚拟键
 * （RoutingKey）。真正没有实体键的设备，表里最后只剩触摸点，界面若照单
 * 列出，用户会以为设备上有键、按了却没反应，所以键位页需要能区分
 * 「有键」和「只有触摸点」。
 *
 * 注意：这里的输入是 **服务端过滤后** 的键位表。若某台设备的键名没登记
 * 在 `DeviceFinder` 的 friendlyKeyNames 里，它的实体键会被
 * `BrlttyWrapper.getKeyMap()` 全部丢弃，看起来和「只有触摸点」一样。
 * 那种情况要补登记键名，而不是在本探针里放宽判据。
 */
internal object PhysicalKeyProbe {

    /** 只代表「摸到某一方」的虚拟键，不算实体按键。 */
    private val ROUTING_COMMANDS = setOf(
        BrailleInputEvent.CMD_ACTIVATE_CURRENT,
        BrailleInputEvent.CMD_LONG_PRESS_CURRENT,
        BrailleInputEvent.CMD_ROUTE,
        BrailleInputEvent.CMD_LONG_PRESS_ROUTE,
    )

    /**
     * @param bindings 设备上报的键位表，可能为 null（未连接）。
     * @return true 表示除触摸点之外还有实体键；false 表示只有触摸点，
     *         或者键位表本来就是空的。
     */
    fun hasPhysicalKeys(bindings: Array<BrailleKeyBinding>?): Boolean {
        if (bindings == null) {
            return false
        }
        for (binding in bindings) {
            // 没有键名的条目是驱动占位，按不出东西来。
            if (binding.keyNames.isEmpty()) {
                continue
            }
            if (!ROUTING_COMMANDS.contains(binding.command)) {
                return true
            }
        }
        return false
    }
}
