/*
 * Copyright 2021 Google Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.braille.interfaces

import java.nio.ByteBuffer

/**
 * Allows BrailleIme to signal to BrailleDisplay.
 *
 * 两个嵌套类原先都是 `@AutoValue`。改用 Kotlin data class 保留按值相等语义，同时把访问器保持成
 * `onScreenText()` / `textSelection()` / … 与 `builder()` / `create(...)` 的原调用形式。
 */
interface BrailleDisplayForBrailleIme {
  /** Tells when braille keyboard visibility changed. */
  fun onImeVisibilityChanged(visible: Boolean)

  /** Tells BrailleDisplay to show the result on a braille display. */
  fun showOnDisplay(result: ResultForDisplay)

  /** Whether a physical braille display is connected and not suspended. */
  fun isBrailleDisplayConnectedAndNotSuspended(): Boolean

  /** Suspends braille display so it will not render dots and receive inputs. */
  fun suspendInFavorOfBrailleKeyboard()

  /** Results returns to BrailleDisplay. */
  data class ResultForDisplay
  private constructor(
    private val onScreenTextValue: CharSequence,
    private val textSelectionValue: SelectionRange,
    private val holdingsInfoValue: HoldingsInfo,
    private val isMultiLineValue: Boolean,
    private val hintValue: String,
    private val actionValue: String,
    private val textMaskedValue: Boolean,
    private val retranslateValue: Boolean,
  ) {

    /** Represents the text in the edit field that is currently displayed on the screen. */
    fun onScreenText(): CharSequence = onScreenTextValue

    /** Represents the text selection range in the edit field. */
    fun textSelection(): SelectionRange = textSelectionValue

    /** Represents the holdings that yet to submit. */
    fun holdingsInfo(): HoldingsInfo = holdingsInfoValue

    /** Indicates if the text in the edit field is displayed across multiple lines. */
    fun isMultiLine(): Boolean = isMultiLineValue

    /** Represents the hints of the edit field. */
    fun hint(): String = hintValue

    /** Represents the action of the text in the edit field. */
    fun action(): String = actionValue

    /** Determines if the password should be displayed visibly. */
    fun textMasked(): Boolean = textMaskedValue

    /** Indicates whether the result is a re-translation. */
    fun retranslate(): Boolean = retranslateValue

    /** Builder for result to braille display. */
    class Builder internal constructor() {
      private var onScreenText: CharSequence = ""
      private var textSelection: SelectionRange = SelectionRange(0, 0)
      private var holdingsInfo: HoldingsInfo = HoldingsInfo.create(ByteBuffer.wrap(ByteArray(0)), -1)
      private var isMultiLine: Boolean = false
      private var hint: String = ""
      private var action: String = ""
      private var textMasked: Boolean = false
      private var retranslate: Boolean = false

      fun setOnScreenText(onScreenText: CharSequence): Builder {
        this.onScreenText = onScreenText
        return this
      }

      fun setTextSelection(range: SelectionRange): Builder {
        this.textSelection = range
        return this
      }

      fun setHoldingsInfo(holdingsInfo: HoldingsInfo): Builder {
        this.holdingsInfo = holdingsInfo
        return this
      }

      fun setIsMultiLine(isMultiLine: Boolean): Builder {
        this.isMultiLine = isMultiLine
        return this
      }

      fun setHint(hint: String): Builder {
        this.hint = hint
        return this
      }

      fun setAction(action: String): Builder {
        this.action = action
        return this
      }

      fun setTextMasked(textMasked: Boolean): Builder {
        this.textMasked = textMasked
        return this
      }

      fun setRetranslate(retranslate: Boolean): Builder {
        this.retranslate = retranslate
        return this
      }

      fun build(): ResultForDisplay =
        ResultForDisplay(
          onScreenTextValue = onScreenText,
          textSelectionValue = textSelection,
          holdingsInfoValue = holdingsInfo,
          isMultiLineValue = isMultiLine,
          hintValue = hint,
          actionValue = action,
          textMaskedValue = textMasked,
          retranslateValue = retranslate,
        )
    }

    companion object {
      @JvmStatic
      fun builder(): Builder =
        Builder()
          .setOnScreenText("")
          .setAction("")
          .setHint("")
          .setTextSelection(SelectionRange(0, 0))
          .setHoldingsInfo(HoldingsInfo.create(ByteBuffer.wrap(ByteArray(0)), -1))
          .setIsMultiLine(false)
          .setTextMasked(false)
          .setRetranslate(false)
    }

    /**
     * Information of holdings. 必须写在 `ResultForDisplay` 内部：原 Java 版本里它也是
     * `BrailleDisplayForBrailleIme.ResultForDisplay.HoldingsInfo`，多处调用方直接 import 这个嵌套路径。
     */
    data class HoldingsInfo private constructor(
      private val holdingsValue: ByteBuffer,
      private val positionValue: Int,
    ) {

      fun holdings(): ByteBuffer = holdingsValue

      fun position(): Int = positionValue

      companion object {
        @JvmStatic
        fun create(holdings: ByteBuffer, holdingsPosition: Int): HoldingsInfo =
          HoldingsInfo(holdingsValue = holdings, positionValue = holdingsPosition)
      }
    }
  }
}
