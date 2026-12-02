/*
 * Copyright (C) 2023 Google Inc.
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

package com.google.android.accessibility.brailleime

import com.google.android.accessibility.braille.common.Constants.BrailleType

/**
 * The options of braille input.
 *
 * 原先是 `@AutoValue` 抽象类 + 生成类 Builder；这里改成 Kotlin 值类，构造函数签名和访问器
 * 全部保持 `tutorialMode()` / `reverseDots()` / `brailleType()` 的调用形式，调用方无需改动。
 * 用 data class 保留 AutoValue 的按值相等语义。
 */
data class BrailleInputOptions
private constructor(
  private val tutorialModeValue: Boolean,
  private val reverseDotsValue: Boolean,
  private val brailleTypeValue: BrailleType,
) {
  /** Whether braille input is for tutorial mode. */
  fun tutorialMode(): Boolean = tutorialModeValue

  /** Whether dots should reverse. */
  fun reverseDots(): Boolean = reverseDotsValue

  /** The amount of braille dots. Classic braille is 6 while computer braille is 8. */
  fun brailleType(): BrailleType = brailleTypeValue

  /** Builder for [BrailleInputOptions]. */
  class Builder internal constructor() {
    private var tutorialMode = false
    private var reverseDots = false
    private var brailleType: BrailleType = BrailleType.SIX_DOT

    fun setTutorialMode(tutorialMode: Boolean): Builder {
      this.tutorialMode = tutorialMode
      return this
    }

    fun setReverseDots(reverseDots: Boolean): Builder {
      this.reverseDots = reverseDots
      return this
    }

    fun setBrailleType(brailleType: BrailleType): Builder {
      this.brailleType = brailleType
      return this
    }

    fun build(): BrailleInputOptions =
      BrailleInputOptions(
        tutorialModeValue = tutorialMode,
        reverseDotsValue = reverseDots,
        brailleTypeValue = brailleType,
      )
  }

  companion object {
    @JvmStatic
    fun builder(): Builder =
      Builder()
        .setTutorialMode(false)
        .setBrailleType(BrailleType.SIX_DOT)
        .setReverseDots(false)
  }
}
