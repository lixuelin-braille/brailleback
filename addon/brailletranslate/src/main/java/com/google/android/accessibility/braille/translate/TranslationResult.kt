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

package com.google.android.accessibility.braille.translate

import com.google.android.accessibility.braille.interfaces.BrailleCharacter
import com.google.android.accessibility.braille.interfaces.BrailleWord
import com.google.android.apps.common.proguard.UsedByNative
import com.google.common.collect.ImmutableList
import java.util.Collections

/**
 * The result of translating text to braille, including character to cell mappings in both
 * directions.
 *
 * 原先是 `@AutoValue` 抽象类。JNI 侧（`louis_translation.cc`）只通过
 * `TranslationResult.builder()` 与 `Builder` 的
 * `setText/setCells/setTextToBraillePositions/setBrailleToTextPositions/setCursorBytePosition/build`
 * 六个方法名构造实例，因此这里保留同名的静态入口与方法签名（`@JvmStatic` + 显式返回 Builder），
 * 访问器也保持 `text()` / `cells()` / … 的调用形式。
 *
 * 例："phone|" 在 UEB2 下
 * - text: "phone"
 * - cells: 1234-125-5-135
 * - text to braille positions: [0,1,2,2,2]
 * - braille to text positions: [0,1,2,2]
 */
@UsedByNative("louis_translation.cc")
data class TranslationResult
private constructor(
  private val textValue: CharSequence,
  private val cellsValue: BrailleWord,
  private val textToBraillePositionsValue: ImmutableList<Int>,
  private val brailleToTextPositionsValue: ImmutableList<Int>,
  private val cursorBytePositionValue: Int,
) {

  /** Texts to be translated in braille. */
  fun text(): CharSequence = textValue

  /** Braille characters in byte array. */
  fun cells(): BrailleWord = cellsValue

  /**
   * The mapping of each character of print to its position in braille. an(1-1345) is [0, 1]. a is
   * translated to 1, which is at the position 0 of all braille.
   */
  fun textToBraillePositions(): ImmutableList<Int> = textToBraillePositionsValue

  /**
   * The mapping of each braille character to its position in print. an(1-1345) is [0, 1]. 1 is the
   * translation of a, which is at the position 0 of "an".
   */
  fun brailleToTextPositions(): ImmutableList<Int> = brailleToTextPositionsValue

  /** The text cursor position in braille. */
  fun cursorBytePosition(): Int = cursorBytePositionValue

  /** Builder for translation result. */
  class Builder internal constructor() {

    private var text: CharSequence = ""
    private var cells: BrailleWord = BrailleWord()
    private var textToBraillePositions: ImmutableList<Int> = ImmutableList.of()
    private var brailleToTextPositions: ImmutableList<Int> = ImmutableList.of()
    private var cursorBytePosition: Int = 0

    /** Returns text to be translated. */
    fun setText(text: CharSequence): Builder {
      this.text = text
      return this
    }

    /** Returns the braille cells corresponding to the original text. */
    fun setCells(cells: BrailleWord): Builder {
      this.cells = cells
      return this
    }

    /** Maps a position in the original text to the corresponding position in the braille cells. */
    fun setTextToBraillePositions(textToBraillePositions: List<Int>): Builder {
      this.textToBraillePositions = ImmutableList.copyOf(textToBraillePositions)
      return this
    }

    /** Maps a position in the braille cells to the corresponding position in the original text. */
    fun setBrailleToTextPositions(brailleToTextPositions: List<Int>): Builder {
      this.brailleToTextPositions = ImmutableList.copyOf(brailleToTextPositions)
      return this
    }

    /**
     * Returns the cursor position corresponding to the cursor position specified when translating
     * the text, or -1, if there was no cursor position specified.
     */
    fun setCursorBytePosition(cursorBytePosition: Int): Builder {
      this.cursorBytePosition = cursorBytePosition
      return this
    }

    fun build(): TranslationResult =
      TranslationResult(
        textValue = text,
        cellsValue = cells,
        textToBraillePositionsValue = textToBraillePositions,
        brailleToTextPositionsValue = brailleToTextPositions,
        cursorBytePositionValue = cursorBytePosition,
      )
  }

  companion object {
    @JvmStatic fun builder(): Builder = Builder()

    /** Creates a result where all cells contain the special unknown, not-sure-what-to-render cell. */
    @JvmStatic
    fun createUnknown(text: CharSequence, cursorPosition: Int): TranslationResult {
      val map = ArrayList<Int>(text.length)
      val translation = BrailleWord()
      for (i in 0 until text.length) {
        map.add(i)
        translation.append(BrailleCharacter.FULL_CELL)
      }
      return builder()
        .setText(text)
        .setCells(translation)
        .setTextToBraillePositions(map)
        .setBrailleToTextPositions(map)
        .setCursorBytePosition(cursorPosition)
        .build()
    }

    /** Corrects translation of text starts from [textStart] to [textEnd]. */
    @JvmStatic
    fun correctTranslation(
      incorrectResult: TranslationResult,
      correctBrailleWord: BrailleWord,
      textStart: Int,
      textEnd: Int,
    ): TranslationResult {
      val brailleWord = BrailleWord()
      val textToBraillePositions = ArrayList<Int>()
      val brailleToTextPositions = ArrayList<Int>()

      if (textStart == 0) {
        brailleToTextPositions.addAll(Collections.nCopies(correctBrailleWord.size(), 0))
        textToBraillePositions.addAll(Collections.nCopies(textEnd - textStart, 0))
      } else {
        val byteStart = incorrectResult.textToBraillePositions()[textStart]
        brailleWord.append(incorrectResult.cells().subword(0, byteStart))
        textToBraillePositions.addAll(incorrectResult.textToBraillePositions().subList(0, textStart))
        brailleToTextPositions.addAll(incorrectResult.brailleToTextPositions().subList(0, byteStart))

        textToBraillePositions.addAll(Collections.nCopies(textEnd - textStart, brailleWord.size()))
        for (i in 0 until correctBrailleWord.size()) {
          brailleToTextPositions.add(incorrectResult.text().subSequence(0, textStart).length)
        }
      }
      brailleWord.append(correctBrailleWord)

      if (textEnd != incorrectResult.text().length) {
        val byteEnd = incorrectResult.textToBraillePositions()[textEnd]
        val byteStart = incorrectResult.textToBraillePositions()[textStart]
        brailleWord.append(incorrectResult.cells().subword(byteEnd, incorrectResult.cells().size()))
        for (i in
          incorrectResult.textToBraillePositions().subList(textEnd, incorrectResult.text().length)) {
          textToBraillePositions.add(byteStart + (i - byteEnd) + correctBrailleWord.size())
        }
        brailleToTextPositions.addAll(
          incorrectResult
            .brailleToTextPositions()
            .subList(byteEnd, incorrectResult.brailleToTextPositions().size),
        )
      }

      return builder()
        .setText(incorrectResult.text())
        .setCells(brailleWord)
        .setTextToBraillePositions(textToBraillePositions)
        .setBrailleToTextPositions(brailleToTextPositions)
        .setCursorBytePosition(incorrectResult.cursorBytePosition())
        .build()
    }

    /** Extends translation result by one empty cell. */
    @JvmStatic
    fun appendOneEmptyCell(result: TranslationResult): TranslationResult {
      val brailleToText = ArrayList<Int>(result.textToBraillePositions())
      brailleToText.add(result.cells().size())
      val textToBraille = ArrayList<Int>(result.brailleToTextPositions())
      textToBraille.add(result.text().length)
      result.cells().append(BrailleCharacter.EMPTY_CELL)
      return builder()
        .setCells(result.cells())
        .setText(result.text().toString() + " ")
        .setTextToBraillePositions(brailleToText)
        .setBrailleToTextPositions(textToBraille)
        .setCursorBytePosition(result.cursorBytePosition())
        .build()
    }
  }
}
