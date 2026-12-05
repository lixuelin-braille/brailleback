/*
 * Copyright (C) 2012 Google Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.linxi.brailleback

import com.googlecode.eyesfree.braille.display.BrailleDisplayProperties
import com.googlecode.eyesfree.braille.display.BrailleInputEvent
import com.googlecode.eyesfree.utils.LogUtils

/**
 * K1/K3 要不要在服务侧就地翻屏（Metec 三键机专用判定）。
 *
 * 只对「键表 mt/bd1_3 把 Up→上一行、Down→下一行」的点显器成立。判定看的是
 * 当前点显器真实上报的键位表，不是机型名，所以六键 Metec、Seika、其它点显器
 * 一律不匹配，按键照原样下发给导航模式，不会因为这台机器的定制而改变行为。
 *
 * 不直接下发的原因：DefaultNavigationMode 里「下一行」等于「向右平移一屏直到
 * 溢出」，长正文里按一下就 overflow，跳到下一个可聚焦节点（换到另一条消息），
 * 用户看到的是「按 K3 焦点跑了」。就地翻屏后一按等于整行翻，只有真的翻到头才
 * 回调 overflow，才会换焦点。
 *
 * 输入法编辑态不拦：那时这两个键要用来挪光标、选候选词。
 */
internal class PanLineKeyGate {

    /** 只记一次：这台设备的键表到底走没走进就地翻屏分支，日志里要能一眼看出来。 */
    private var probeLogged = false

    fun shouldPan(properties: BrailleDisplayProperties?, editingWithIme: Boolean): Boolean {
        if (editingWithIme) {
            return false
        }
        val bindings = properties?.keyBindings ?: return false
        var upOnPreviousLine = false
        var downOnNextLine = false
        for (binding in bindings) {
            when (binding.command) {
                BrailleInputEvent.CMD_NAV_LINE_PREVIOUS ->
                    if (binding.keyNames.contains("Up")) upOnPreviousLine = true
                BrailleInputEvent.CMD_NAV_LINE_NEXT ->
                    if (binding.keyNames.contains("Down")) downOnNextLine = true
            }
        }
        if (upOnPreviousLine && downOnNextLine) {
            if (!probeLogged) {
                probeLogged = true
                LogUtils.event("DisplayManager",
                        "K1/K3 就地翻屏：已启用（键表里有 Up/Down 行键）")
            }
            return true
        }
        if (!probeLogged) {
            probeLogged = true
            LogUtils.event("DisplayManager",
                    "K1/K3 就地翻屏：未启用（键表里没有 Up/Down 行键，保持原样下发）")
        }
        return false
    }
}
