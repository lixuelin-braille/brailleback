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

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

/**
 * [BrailleLanguages] 结构拆分的源码文本契约。
 *
 * 预算账目：拆前 BrailleLanguages.kt 共 1135 行（非空 1120）；拆后门面文件非空行数必须 ≤ 600。
 * 清单基线：枚举条目 92 个、语言标签常量 58 个、带独立 EditBuffer 装配体的条目 34 个，
 * 与拆分前逐字对账一致；本测试锚定条目计数、关键语言 id 与关键显示名资源，防止清单回潮或漂移。
 */
@RunWith(JUnit4::class)
class BrailleLanguagesSplitContractTest {

  private fun projectFile(path: String): File {
    val candidates = listOf(File(path), File("..", path), File("../..", path))
    for (candidate in candidates) {
      if (candidate.isFile) {
        return candidate
      }
    }
    throw IllegalStateException("找不到 $path（cwd=${System.getProperty("user.dir")}）")
  }

  private fun readText(relativePath: String): String =
    try {
      String(java.nio.file.Files.readAllBytes(projectFile(relativePath).toPath()))
    } catch (e: Exception) {
      throw IllegalStateException(e)
    }

  private fun nonEmptyLines(text: String): Int {
    var count = 0
    for (line in text.split("\r?\n".toRegex())) {
      if (line.trim().isNotEmpty()) {
        count++
      }
    }
    return count
  }

  private fun entryNames(text: String): List<String> {
    val names = ArrayList<String>()
    val matcher = Regex("(?m)^\\s{8}([A-Z0-9_]+)\\(").toPattern().matcher(text)
    while (matcher.find()) {
      names.add(matcher.group(1))
    }
    return names
  }

  @Test
  fun splitFiles_exist() {
    assertTrue(projectFile(TRANSLATE_DIR + "BrailleLanguages.kt").isFile)
    assertTrue(projectFile(TRANSLATE_DIR + "BrailleLanguagesLocales.kt").isFile)
    assertTrue(projectFile(TRANSLATE_DIR + "BrailleLanguageEditBuffers.kt").isFile)
  }

  @Test
  fun facade_isUnderLineBudget() {
    val facade = readText(TRANSLATE_DIR + "BrailleLanguages.kt")
    // 预算：门面文件非空 ≤ 600 行；拆前为 1120 非空行，条目装配体已外拆到派发文件。
    assertTrue("门面文件非空行数超预算：${nonEmptyLines(facade)}", nonEmptyLines(facade) <= 600)
  }

  @Test
  fun catalog_hasNinetyTwoCodesAndKeyIds() {
    val facade = readText(TRANSLATE_DIR + "BrailleLanguages.kt")
    val names = entryNames(facade)
    assertEquals("枚举条目总数不能变", 92, names.size)

    // 关键语言 id 必须完整出现在归属文件（门面嵌套枚举）里。
    for (id in
      listOf(
        "UEB",
        "ARABIC",
        "ARABIC_COMP8",
        "CANTONESE",
        "CHINESE_CHINA_CURRENT_WITH_TONES",
        "CHINESE_CHINA_CURRENT_WITHOUT_TONES",
        "CHINESE_CHINA_TWO_CELLS",
        "CHINESE_CHINA_COMMON",
        "CHINESE_TAIWAN",
        "EN_US_EBAE",
        "EN_NABCC",
        "EN_COMP6",
        "KOREAN_2006",
        "KURDISH",
        "NORWEGIAN_8_6FALLBACK",
        "RUSSIAN_DETAILED",
        "SPANISH",
        "SWEDISH_COMP8_1996",
        "SWEDISH_COMP8_1989",
        "UKRAINIAN",
        "URDU",
        "VIETNAMESE",
        "WELSH",
        "STUB",
      )) {
      assertTrue("缺少关键语言 id：$id", facade.contains("$id("))
    }

    // 关键显示名资源字面量必须随条目一起保留。
    for (stringId in
      listOf(
        "R.string.code_user_facing_name_ueb1",
        "R.string.code_user_facing_name_arabic",
        "R.string.code_user_facing_name_chinese_china_current_with_tones",
        "R.string.code_user_facing_name_korean_2006",
      )) {
      assertTrue("缺少关键显示名资源：$stringId", facade.contains(stringId))
    }
  }

  @Test
  fun localesFile_holdsFiftyEightTags() {
    val locales = readText(TRANSLATE_DIR + "BrailleLanguagesLocales.kt")
    val matcher = Regex("@JvmField val LOCALE_").toPattern().matcher(locales)
    var count = 0
    while (matcher.find()) {
      count++
    }
    assertEquals("语言标签常量总数不能变", 58, count)

    // 关键语言标签字面量逐字保留。
    for (tag in
      listOf(
        "Locale.forLanguageTag(\"ar\")",
        "Locale.forLanguageTag(\"en-IN\")",
        "Locale.forLanguageTag(\"yue\")",
        "Locale.forLanguageTag(\"sd-IN\")",
        "Locale.forLanguageTag(\"ne-IN\")",
      )) {
      assertTrue("缺少关键语言标签：$tag", locales.contains(tag))
    }
  }

  @Test
  fun dispatcherFile_coversOverrideCodesAndDefaultFallback() {
    val dispatcher = readText(TRANSLATE_DIR + "BrailleLanguageEditBuffers.kt")

    // 原 34 个带独立装配体的条目，分支必须齐全。
    for (id in
      listOf(
        "ARABIC",
        "BULGARIAN",
        "CATALAN",
        "CHINESE_CHINA_CURRENT_WITH_TONES",
        "CROATIAN",
        "DANISH",
        "DANISH_8",
        "DUTCH_NL",
        "UEB",
        "EN_UK",
        "EN_US_EBAE",
        "EN_COMP6",
        "FRENCH",
        "GREEK",
        "GERMAN",
        "HUNGARIAN",
        "ITALIAN_COMP6",
        "KOREAN_2006",
        "LATVIAN",
        "LITHUANIAN",
        "NORWEGIAN",
        "POLISH",
        "PORTUGUESE",
        "RUSSIAN",
        "RUSSIAN_DETAILED",
        "SERBIAN",
        "SPANISH",
        "SWEDEN",
        "TURKISH",
        "UKRAINIAN",
        "URDU",
        "VIETNAMESE",
        "WELSH",
        "STUB",
      )) {
      assertTrue("派发分支缺少：$id", dispatcher.contains("Code.$id ->"))
    }

    // 未覆盖条目回落到默认 UnContracted，与原枚举默认实现一致。
    assertTrue("缺少默认回落分支", dispatcher.contains("else -> EditBufferUnContracted("))
  }

  @Test
  fun overrideBodiesAndTagDefinitions_didNotFlowBackToFacade() {
    val facade = readText(TRANSLATE_DIR + "BrailleLanguages.kt")

    // 反向断言：条目装配体（override 方法体）不许回潮到门面文件，必须留在派发文件。
    assertFalse(
      "门面文件不得再出现枚举条目的 override 装配体",
      facade.contains("override fun createEditBuffer"),
    )
    // 反向断言：语言标签字面量定义不许回潮到门面文件，必须留在 Locales 文件。
    assertFalse(
      "门面文件不得再出现 Locale.forLanguageTag 标签定义",
      facade.contains("Locale.forLanguageTag("),
    )
  }

  private companion object {
    private const val TRANSLATE_DIR =
      "addon/braillecommon/src/main/java/com/google/android/accessibility/braille/common/translate/"
  }
}
