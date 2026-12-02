/*
 * Copyright (C) 2015 Google Inc.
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

package com.google.android.accessibility.braille.translate.liblouis

import android.util.Log
import com.google.android.accessibility.braille.interfaces.BrailleCharacter
import com.google.android.accessibility.braille.interfaces.BrailleWord
import com.google.android.accessibility.braille.translate.TranslationResult
import com.google.android.accessibility.utils.braille.BrailleUnicode

/**
 * Wraps the liblouis functions to translate to and from braille.
 *
 * NOTE: Braille translation involves reading tables from disk and can therefore be blocking. In
 * addition, translation by all instances of this class is serialized because of the underlying
 * implementation, which increases the possibility of translations blocking on I/O if multiple
 * translators are used.
 *
 * ## JNI 契约（别"整理"）
 *
 * `louis_translation.cc` 把符号名字面量拼成
 * `Java_com_google_android_accessibility_braille_translate_liblouis_LouisTranslation_<方法名>`，
 * 也就是说：包名 + 类名 + 方法名的字符串就是运行时的查找键，编译期完全不校验。
 * 因此这里的写法是刻意的：
 *
 * - 类名必须是 `LouisTranslation`，包名必须是 `...translate.liblouis`；
 * - 五个 native 方法必须挂在**这个类上**（写在 companion 里、用 `@JvmStatic` 落成外层类的
 *   方法，与 `BrlttyWrapper` 同一个模式），名字一个字母都不能改；
 * - `System.loadLibrary("louiswrap_tb")` 必须在同一个 `init` 里、在 `classInitNative()` 之前。
 *
 * 移植说明：BrailleBack 的 service 模块已有同名 liblouiswrap.so（JNI 符号指向
 * com.googlecode.eyesfree...LibLouisWrapper），两个同名 .so 无法共存于同一 APK，
 * 因此这里改名为 louiswrap_tb。JNI 符号名由 Java 包名决定，与 .so 文件名无关。
 */
class LouisTranslation private constructor() {

  /** Translation mode passed to liblouis. REFERTO */
  object TranslationMode {

    /**
     * If this bit is set, during forward translation, Liblouis will produce output as dot patterns.
     * During back-translation Liblouis accepts input as dot patterns.
     */
    const val DOTS_IO: Int = 1 shl 2

    /**
     * The default is to output the hexadecimal value (as ’\xhhhh’) of an undefined character when
     * forward-translating and the dot numbers (as \ddd/) of an undefined braille pattern when
     * back-translating. If this bit is set, it disables the output of hexadecimal values or dot
     * numbers when braille patterns that are not matched by any rule).
     */
    const val NO_UNDEFINED_DOTS: Int = 1 shl 7

    /** If this bit is set, back-translation input should be treated as an incomplete word. */
    const val PARTIAL_TRANSLATE: Int = 1 shl 8
  }

  companion object {

    private const val LOG_TAG = "LouisTranslation"

    init {
      System.loadLibrary("louiswrap_tb")
      classInitNative()
    }

    /**
     * This method should be called before any other method is called. [path] should point to a
     * location in the file system under which the liblouis translation tables can be found.
     */
    @JvmStatic
    fun setTablesDir(path: String): Boolean = setTablesDirNative(path)

    /** Compiles the given table and makes sure it is valid. */
    @JvmStatic
    fun checkTable(tableName: String): Boolean {
      if (!checkTableNative(tableName)) {
        Log.w(LOG_TAG, "Table not found or invalid: " + tableName)
        return false
      }
      return true
    }

    /** Translates a string into the corresponding dot patterns. */
    @JvmStatic
    fun translate(text: CharSequence, tableName: String, cursorPosition: Int): TranslationResult {
      var result =
        translateNative(text, tableName, cursorPosition)
          ?: TranslationResult.createUnknown(text, cursorPosition)
      // Force translate braille unicode character to correct translation.
      var i = 0
      while (i < text.length) {
        if (BrailleUnicode.isBraille(text[i])) {
          result =
            TranslationResult.correctTranslation(
              result,
              BrailleWord(BrailleCharacter(BrailleUnicode.toDotNumbers(text[i]))),
              i,
              i + 1,
            )
        }
        i++
      }
      return result
    }

    /** Back-translates a byte array of dot patterns into the corresponding String. */
    @JvmStatic
    fun backTranslate(cells: ByteArray, tableName: String, mode: Int): String =
      backTranslateNative(cells, tableName, mode) ?: ""

    // Native methods. 名字即符号名，见类注释。

    @Suppress("unused")
    @JvmStatic
    private external fun translateNative(
      text: CharSequence,
      tableName: String,
      cursorPosition: Int,
    ): TranslationResult?

    @Suppress("unused")
    @JvmStatic
    private external fun backTranslateNative(
      dotPatterns: ByteArray,
      tableName: String,
      mode: Int,
    ): String?

    @Suppress("unused")
    @JvmStatic
    private external fun checkTableNative(tableName: String): Boolean

    @Suppress("unused")
    @JvmStatic
    private external fun setTablesDirNative(path: String): Boolean

    @Suppress("unused")
    @JvmStatic
    private external fun classInitNative()
  }
}
