/*
 * Copyright 2019 Google Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.android.accessibility.braille.common.translate

import android.content.Context
import android.view.KeyEvent
import com.google.android.accessibility.braille.common.BrailleCommonUtils
import com.google.android.accessibility.braille.common.ImeConnection
import com.google.android.accessibility.braille.common.TalkBackSpeaker
import com.google.android.accessibility.braille.interfaces.BrailleCharacter
import com.google.android.accessibility.braille.interfaces.BrailleDisplayForBrailleIme.ResultForDisplay.HoldingsInfo
import com.google.android.accessibility.braille.interfaces.BrailleWord
import com.google.android.accessibility.braille.translate.BrailleTranslator
import java.nio.ByteBuffer

/** A stub [EditBuffer]. */
class EditBufferStub(
  @Suppress("UNUSED_PARAMETER") context: Context,
  private val translator: BrailleTranslator,
  @Suppress("UNUSED_PARAMETER") talkBack: TalkBackSpeaker,
) : EditBuffer {

  override fun appendBraille(
    imeConnection: ImeConnection,
    brailleCharacter: BrailleCharacter,
  ): String {
    val currentTranslation = translator.translateToPrint(BrailleWord(brailleCharacter))
    imeConnection.inputConnection.commitText(currentTranslation, 1)
    return currentTranslation
  }

  override fun appendSpace(imeConnection: ImeConnection) {
    imeConnection.inputConnection.finishComposingText()
    imeConnection.inputConnection.commitText(" ", 1)
  }

  override fun appendNewline(imeConnection: ImeConnection) {
    imeConnection.inputConnection.finishComposingText()
    imeConnection.inputConnection.commitText("\n", 1)
  }

  override fun deleteCharacterBackward(imeConnection: ImeConnection) {
    BrailleCommonUtils.performKeyAction(imeConnection.inputConnection, KeyEvent.KEYCODE_DEL)
  }

  override fun deleteCharacterForward(imeConnection: ImeConnection) {
    BrailleCommonUtils.performKeyAction(imeConnection.inputConnection, KeyEvent.KEYCODE_FORWARD_DEL)
  }

  override fun deleteWord(imeConnection: ImeConnection) {
    // getTextBeforeCursor 在没有活动连接时返回 null，与 Java 版一样按“无可删”处理。
    val hunkBeforeCursor =
      imeConnection.inputConnection.getTextBeforeCursor(DELETE_WORD_MAX, 0) ?: return
    val charactersToDeleteCount = BrailleCommonUtils.getLastWordLengthForDeletion(hunkBeforeCursor)
    if (charactersToDeleteCount > 0) {
      imeConnection.inputConnection.deleteSurroundingText(charactersToDeleteCount, 0)
    }
  }

  override fun commit(imeConnection: ImeConnection) {}

  override fun moveCursorForward(imeConnection: ImeConnection): Boolean = true

  override fun moveCursorBackward(imeConnection: ImeConnection): Boolean = true

  override fun moveTextFieldCursor(imeConnection: ImeConnection, index: Int): Boolean = true

  /**
   * 桩实现没有 holdings。Java 版返回 null，但 [EditBuffer.getHoldingsInfo] 的返回类型非空，
   * 调用方直接取 `.holdings()`；这里改为返回“空 holdings”，语义相同（无内容）且不会 NPE。
   */
  override fun getHoldingsInfo(imeConnection: ImeConnection): HoldingsInfo =
    HoldingsInfo.create(ByteBuffer.wrap(ByteArray(0)), -1)

  private companion object {
    const val DELETE_WORD_MAX = 50
  }
}
