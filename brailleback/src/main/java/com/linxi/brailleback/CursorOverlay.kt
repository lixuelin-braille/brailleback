/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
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

/**
 * 光标/选区落在盲文格上时的覆盖点规则。
 *
 * 原实现只有一种写法：把该格与 `0xC0`（第 7、8 点）做或。八点显示器上这两点会真的
 * 凸起来，看得见；但**六点设备物理上没有第 7、8 点**，或完等于没改，用户把「显示
 * 光标点」打开也看不到任何变化（docs/182 §2.2 的实测）。
 *
 * 六点没有多余的点可用，这里的办法是把该格**清空**（0x00，一点不升），配合已有的
 * 闪烁（[BlinkPolicy]）在「原字 / 空格」之间来回，用户就能靠闪灭感知位置。不额外占格，
 * 不改变行宽，也不碰翻译与位置换算。
 *
 * 八点分支必须与旧行为逐位一致：`cell or 0xC0`。
 */
internal object CursorOverlay {

    /** 八点方案沿用的标记点：第 7、8 点。 */
    const val EIGHT_DOT_MARK: Int = 0xC0

    /** 六点方案没有第 7、8 点，用「该格无点」当标记，靠闪烁显形。 */
    const val SIX_DOT_BLANK: Int = 0x00

    /**
     * @param cell 该格原有内容（点位字节）
     * @param eightDot 当前方案是否八点
     * @return 叠加后的点位；六点固定返回 [SIX_DOT_BLANK]
     */
    fun cell(cell: Byte, eightDot: Boolean): Byte =
        if (eightDot) (cell.toInt() or EIGHT_DOT_MARK).toByte() else SIX_DOT_BLANK.toByte()
}
