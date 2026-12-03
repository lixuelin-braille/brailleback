/*
 * Copyright 2026 The BrailleBack Authors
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

package com.google.android.accessibility.braille.common.translate

import com.google.android.accessibility.braille.interfaces.BrailleWord
import com.google.android.accessibility.braille.translate.BrailleTranslator
import com.google.android.accessibility.braille.translate.TranslationResult
import java.io.BufferedReader
import java.io.StringReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/**
 * [SyllableSplitter] 的单元测试。
 *
 * 重点覆盖两阶段模型里最容易出错、且用户会立刻察觉的三件事：
 *
 * - **吞字**：待确认的字没进 composing，确认时又没并进去，按空格就直接丢了
 * - **前缀被改写**：追加新格后前面已定的字变了
 * - **选择丢失**：用户换过候选，重算一遍又跳回字频最高的那个
 */
@RunWith(JUnit4::class)
class SyllableSplitterTest {

  private lateinit var index: ChineseBrailleTableIndex
  private lateinit var cursor: CandidateCursor

  @Before
  fun setUp() {
    index = ChineseBrailleTableIndex.parse(BufferedReader(StringReader(TABLE)))
    cursor = CandidateCursor()
  }

  @Test
  fun emptyWord_returnsEmptyResult() {
    val result = SyllableSplitter.split(BrailleWord(), index, STUB_TRANSLATOR, cursor, -1, true)

    assertEquals("", result.confirmedText)
    assertFalse(result.hasPending())
    assertEquals(0, result.pendingCells)
    assertFalse(result.invalidTail)
  }

  @Test
  fun unconfirmedSyllable_staysOutOfComposing() {
    val result =
      SyllableSplitter.split(BrailleWord("145-26"), index, STUB_TRANSLATOR, cursor, -1, true)

    // 关键：字不进 composing。盲人看不见下划线，字提前出现就分不清"还没上屏"和"已上屏"。
    assertEquals("", result.confirmedText)
    assertTrue(result.hasPending())
    assertEquals(0, result.pendingStart)
    assertEquals(3, result.pendingCandidates.size)
    assertNotNull(result.pendingCandidates[result.pendingChoice])
  }

  @Test
  fun confirmedSyllable_entersComposing() {
    val result =
      SyllableSplitter.split(
        BrailleWord("145-26"),
        index,
        STUB_TRANSLATOR,
        cursor,
        /* lastConfirmedStart= */ 0,
        true,
      )

    assertEquals(index.getCandidates("145-26")[0], result.confirmedText)
    assertFalse(result.hasPending())
  }

  @Test
  fun secondSyllable_autoConfirmsTheFirstOne() {
    val result =
      SyllableSplitter.split(
        BrailleWord("145-26-156-23"),
        index,
        STUB_TRANSLATOR,
        cursor,
        -1,
        true,
      )

    // 打完第二个音节，第一个不再"最后一个"，自动确认进 composing；第二个等用户选。
    assertEquals(index.getCandidates("145-26")[0], result.confirmedText)
    assertTrue(result.hasPending())
    assertEquals(2, result.pendingStart)
    assertEquals(2, result.pendingCandidates.size)
  }

  @Test
  fun uniqueCandidate_settlesWithoutWaitingForConfirmation() {
    val single = ChineseBrailleTableIndex.parse(BufferedReader(StringReader(SINGLE_TABLE)))

    val result =
      SyllableSplitter.split(BrailleWord("125-35-1"), single, STUB_TRANSLATOR, cursor, -1, true)

    // 只有一个候选就没有选择可做，直接落定，省掉一次没有意义的"上屏"。
    assertEquals("哈", result.confirmedText)
    assertFalse(result.hasPending())
  }

  @Test
  fun allowPendingFalse_settlesImmediately() {
    val result =
      SyllableSplitter.split(
        BrailleWord("145-26"),
        index,
        STUB_TRANSLATOR,
        cursor,
        -1,
        /* allowPending= */ false,
      )

    // 密码框/非文本框没有 composing 可用，挂起等于吞字，必须直接落定。
    assertEquals(index.getCandidates("145-26")[0], result.confirmedText)
    assertFalse(result.hasPending())
  }

  @Test
  fun halfSyllable_reportsPendingCellsAndProducesNothing() {
    val result = SyllableSplitter.split(BrailleWord("145"), index, STUB_TRANSLATOR, cursor, -1, true)

    // 145 是音节首格但不是完整音节：挂起等后续格，且必须让上层知道有半截会被丢掉。
    assertEquals("", result.confirmedText)
    assertFalse(result.hasPending())
    assertEquals(1, result.pendingCells)
  }

  @Test
  fun shiftedChoice_survivesResplit() {
    val word = BrailleWord("145-26")
    val candidates = index.getCandidates("145-26")

    val first = SyllableSplitter.split(word, index, STUB_TRANSLATOR, cursor, -1, true)
    assertEquals(candidates[0], first.pendingCandidates[first.pendingChoice])

    // 用户左滑一次。
    val next =
      cursor.shift(first.pendingStart, first.pendingChoice, first.pendingCandidates.size, 1)
    assertTrue("三个候选应该真的换了一个字", next != first.pendingChoice)

    // 重算（追加下一格、删字都会触发）之后选择必须还在，否则用户刚换的字会当场跳回去。
    val again = SyllableSplitter.split(word, index, STUB_TRANSLATOR, cursor, -1, true)
    assertEquals(next, again.pendingChoice)
    assertEquals(candidates[next], again.pendingCandidates[again.pendingChoice])

    // 确认之后，落进 composing 的是用户选的那个，不是字频最高的那个。
    val confirmed =
      SyllableSplitter.split(word, index, STUB_TRANSLATOR, cursor, again.pendingStart, true)
    assertEquals(candidates[next], confirmed.confirmedText)
  }

  @Test
  fun numberSign_switchesToDigitMode() {
    val word = BrailleWord("3456-1")

    val result = SyllableSplitter.split(word, index, STUB_TRANSLATOR, cursor, -1, true)

    // 3456 只切状态不产字符，后面的单格翻成数字。
    assertEquals("9", result.confirmedText)
    assertFalse(result.hasPending())
  }

  @Test
  fun punctuation_producesItsOwnCharacter() {
    val result = SyllableSplitter.split(BrailleWord("256"), index, STUB_TRANSLATOR, cursor, -1, true)

    assertEquals("。", result.confirmedText)
    assertFalse(result.hasPending())
  }

  @Test
  fun syllableThenHalfCell_keepsSyllableConfirmed() {
    // 打完一个完整音节，又开始打下一个音节的第一格。
    val result =
      SyllableSplitter.split(
        BrailleWord("145-26-156"),
        index,
        STUB_TRANSLATOR,
        cursor,
        -1,
        true,
      )

    // 前一个字要落定（不然它会随下一个音节一起消失），尾部半截要如实报告。
    assertEquals(index.getCandidates("145-26")[0], result.confirmedText)
    assertFalse(result.hasPending())
    assertEquals(1, result.pendingCells)
  }

  @Test
  fun singleCellLetter_isHeldInsteadOfOutput() {
    // 点 13 在中文表里不是汉字，而是 lowercase 的 k。用户把一格的点分开按、某一格提前结算时
    // 就会落下这种单格；照原样输出的话输入框里会出现一个全角字母，读屏念"全角 k"，
    // 而他按的是一个汉字的头几个点——这是最难自查的一类错误。
    val result = SyllableSplitter.split(BrailleWord("13"), index, STUB_TRANSLATOR, cursor, -1, true)

    assertEquals("", result.confirmedText)
    assertEquals(1, result.pendingCells)
  }

  @Test
  fun singleCellCapsLetter_isHeldInsteadOfOutput() {
    // 点 6 是 capsletter（大写符），反译产物是私用区内部字符。写进输入框会被读成"大写"或乱码，
    // 这正是用户报的"按到 6 点以后直接读大写"。
    val result = SyllableSplitter.split(BrailleWord("6"), index, STUB_TRANSLATOR, cursor, -1, true)

    assertEquals("", result.confirmedText)
    assertEquals(1, result.pendingCells)
  }

  @Test
  fun singleCellWithNoTranslation_isHeld() {
    // 表里既没有汉字也没有符号定义的单格返回空译文。输出空串等于用户按了完全没反应，
    // 必须挂起让上层播报点位。
    val result = SyllableSplitter.split(BrailleWord("36"), index, STUB_TRANSLATOR, cursor, -1, true)

    assertEquals("", result.confirmedText)
    assertEquals(1, result.pendingCells)
  }

  @Test
  fun singleCellPunctuation_isStillOutput() {
    // 但单格标点必须保留：中文表里引号、间隔号是单格定义，一律挡掉就打不出标点了。
    val result = SyllableSplitter.split(BrailleWord("45"), index, STUB_TRANSLATOR, cursor, -1, true)

    assertEquals("\u201C", result.confirmedText)
    assertFalse(result.hasPending())
  }

  @Test
  fun singleCellHanzi_isOutput() {
    // 防御性用例：如果某个中文表确实定义了单格汉字，那是正常内容，不能被"挡字母"的规则误伤。
    val result = SyllableSplitter.split(BrailleWord("24"), index, STUB_TRANSLATOR, cursor, -1, true)

    assertEquals("\u4E2D", result.confirmedText)
  }

  // -------------------------------------------------------------------------------------------
  // 尾部状态诊断
  //
  // 实测："合法首格 + 任意第二格"的 1092 种组合里有 79.4% 在表内不存在，所以笼统的"盲文组合
  // 无效"是最高频的一句播报，却等于什么都没说。下面每个用例锁死一种结构，保证上层能给出
  // 不同的、可执行的提示。

  @Test
  fun emptyWord_tailStateIsNone() {
    val result = SyllableSplitter.split(BrailleWord(), index, STUB_TRANSLATOR, cursor, -1, true)

    assertEquals(SyllableSplitter.TailState.NONE, result.tailState)
  }

  @Test
  fun completeSyllable_tailStateIsNone() {
    val result =
      SyllableSplitter.split(BrailleWord("145-26"), index, STUB_TRANSLATOR, cursor, -1, true)

    assertEquals(SyllableSplitter.TailState.NONE, result.tailState)
  }

  @Test
  fun firstCellOnly_tailStateIsIncomplete() {
    // 145 能作音节首格但还凑不成音节：这是正常中间态，上层只播点位，不要报警。
    val result = SyllableSplitter.split(BrailleWord("145"), index, STUB_TRANSLATOR, cursor, -1, true)

    assertEquals(SyllableSplitter.TailState.INCOMPLETE, result.tailState)
    assertFalse(result.invalidTail)
  }

  @Test
  fun stemWithoutTone_tailStateIsAwaitTone() {
    // 125-35 是 125-35-1（哈）的声母韵母部分：只差一个声调格。
    // 这不是错误，必须让上层说"还差声调"，否则用户不知道自己停在半路上。
    val result =
      SyllableSplitter.split(BrailleWord("125-35"), index, STUB_TRANSLATOR, cursor, -1, true)

    assertEquals(SyllableSplitter.TailState.AWAIT_TONE, result.tailState)
    assertEquals("", result.confirmedText)
    assertEquals(2, result.pendingCells)
    assertFalse("只差声调不是错误，不该报无效", result.invalidTail)
  }

  @Test
  fun wrongTone_tailStateIsWrongTone() {
    // 125-35 是合法音节干，但表里只有 125-35-1，打 125-35-2 就是声调打错了。
    // 这跟"两格本来接不上"要分开：前者退一格就能救回来。
    val result =
      SyllableSplitter.split(BrailleWord("125-35-2"), index, STUB_TRANSLATOR, cursor, -1, true)

    assertEquals(SyllableSplitter.TailState.WRONG_TONE, result.tailState)
    assertTrue(result.invalidTail)
  }

  @Test
  fun unconnectableCells_tailStateIsNoSuchSyllable() {
    // 145 是合法首格，但 145-3 既不是音节，也不是任何三格音节的前缀。
    val result = SyllableSplitter.split(BrailleWord("145-3"), index, STUB_TRANSLATOR, cursor, -1, true)

    assertEquals(SyllableSplitter.TailState.NO_SUCH_SYLLABLE, result.tailState)
    assertTrue(result.invalidTail)
  }

  @Test
  fun cellThatCannotStart_tailStateIsInvalidStart() {
    // 点 6 既不能作音节首格，也不是可以单独输出的符号（表里它是 capsletter）。
    // 这种情况几乎总是"一格的几个点没同时按、被拆成了多格"。
    val result = SyllableSplitter.split(BrailleWord("6"), index, STUB_TRANSLATOR, cursor, -1, true)

    assertEquals(SyllableSplitter.TailState.INVALID_START, result.tailState)
    assertTrue(result.invalidTail)
  }

  @Test
  fun twoCellSyllableFollowedByWrongCell_reportsTailStateNotNone() {
    // 先切出一个完整音节，尾部又落了一格不能打头的单点：状态必须描述"尾部"，
    // 不能因为前面成功就报 NONE——否则上层会以为一切正常，把那半截静默丢掉。
    val result =
      SyllableSplitter.split(BrailleWord("145-26-3"), index, STUB_TRANSLATOR, cursor, -1, true)

    assertEquals(SyllableSplitter.TailState.INVALID_START, result.tailState)
    assertEquals(index.getCandidates("145-26")[0], result.confirmedText)
  }

  @Test
  fun pendingUnit_reportsCellRangeAndDots() {
    // 确认时要按格区间把选定文本绑住，所以尾部的"终点格下标"和点位串必须一起报出来，
    // 少一个都会让绑定对不上位置或被误用到别的格上。
    val result =
      SyllableSplitter.split(BrailleWord("145-26"), index, STUB_TRANSLATOR, cursor, -1, true)

    assertEquals(0, result.pendingStart)
    assertEquals(2, result.pendingEnd)
    assertEquals("145-26", result.pendingDots)
  }

  @Test
  fun boundWord_isEmittedVerbatimAndNotResplit() {
    // 用户把这一格选成了"地"（第三个候选）之后又继续打字：重新切分时这段格不能再按候选重算，
    // 否则会跳回字频最高的"的"，或者把选过的序号套到别的音节上。
    cursor.bindWord(0, 2, "145-26", "地")

    val result =
      SyllableSplitter.split(
        BrailleWord("145-26-156-23"),
        index,
        STUB_TRANSLATOR,
        cursor,
        -1,
        true,
      )

    assertTrue(result.confirmedText.startsWith("地"))
  }

  @Test
  fun boundWord_isIgnoredWhenCellsWereEdited() {
    // 绑定靠点位签名辨认。用户删掉重打成别的格时，签名不符就必须作废，
    // 否则会在新内容上贴一个旧的字。
    cursor.bindWord(0, 2, "145-26", "地")

    val result =
      SyllableSplitter.split(
        BrailleWord("156-23-145-26"),
        index,
        STUB_TRANSLATOR,
        cursor,
        -1,
        true,
      )

    assertFalse(result.confirmedText.startsWith("地"))
  }

  @Test
  fun trimTo_dropsBindingsBeyondHoldings() {
    cursor.bindWord(0, 2, "145-26", "地")
    assertEquals(1, cursor.wordCount())

    cursor.trimTo(1)

    assertEquals(0, cursor.wordCount())
  }

  private companion object {
    /** 最小中文表：三个同音字（的/得/地）、一个两候选音节（是/事）、一个三格音节（哈）。 */
    private const val TABLE =
      "sign \\x7684 145-26\n" +
        "sign \\x5F97 145-26\n" +
        "sign \\x5730 145-26\n" +
        "sign \\x662F 156-23\n" +
        "sign \\x4E8B 156-23\n" +
        "sign \\x54C8 125-35-1\n"

    /** 唯一候选音节，用来验证"没有第二种选择时直接落定"。 */
    private const val SINGLE_TABLE = "sign \\x54C8 125-35-1\n"

    /** 索引里和翻译器都不产出字符时会怎样，所以只要翻译器能区分数字/标点就够了。 */
    private val STUB_TRANSLATOR: BrailleTranslator =
      object : BrailleTranslator {
        override fun translateToPrint(brailleWord: BrailleWord): String {
          val dots = brailleWord.toString()
          if (dots == "256") {
            return "。"
          }
          // 单格标点：中文表里引号类是单格定义，必须能打出来。
          if (dots == "45") {
            return "\u201C"
          }
          // 中文表里的 lowercase 定义：点 13 是 k，反译出来是全角字母。
          if (dots == "13") {
            return "\uFF4B"
          }
          // 防御：万一某个表里真有单格汉字（当前中文表 0 条），它属于正常内容，不能挡。
          if (dots == "24") {
            return "\u4E2D"
          }
          // 点 6 是 capsletter（大写符），反译产物是私用区内部字符。
          if (dots == "6") {
            return "\uE253"
          }
          // 模拟中文表里无条件数字定义：单格会被反译成数字。
          if (dots.matches(Regex("[1-6]"))) {
            return "9"
          }
          return ""
        }

        override fun translateToPrintPartial(brailleWord: BrailleWord): String =
          translateToPrint(brailleWord)

        override fun translate(text: CharSequence, cursorPosition: Int): TranslationResult =
          throw UnsupportedOperationException()
      }
  }
}
