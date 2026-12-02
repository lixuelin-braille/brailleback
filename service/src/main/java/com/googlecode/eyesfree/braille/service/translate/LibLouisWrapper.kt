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

package com.googlecode.eyesfree.braille.service.translate

import android.util.Log
import com.googlecode.eyesfree.braille.translate.TranslationResult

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
 * `LibLouisWrapper.c` 里导出的符号是
 * `Java_com_googlecode_eyesfree_braille_service_translate_LibLouisWrapper_<方法名>`，
 * 包名 + 类名 + 方法名就是运行时的查找键，编译期不校验。所以：
 *
 * - 类名必须是 `LibLouisWrapper`、包名必须是 `com.googlecode.eyesfree.braille.service.translate`；
 * - 五个 native 方法都放在 companion 里、用 `@JvmStatic` 落成外层类的方法（与
 *   `BrlttyWrapper` 同一模式），名字一个字母都不能改；
 * - `System.loadLibrary("louiswrap")` 与 `classInitNative()` 必须在同一个 `init` 里。
 *
 * 原先 Java 版把所有 native 调用都包在 `synchronized (LibLouisWrapper.class)` 里，因为
 * liblouis 既不可重入也不线程安全。Kotlin 版保留同样的串行化语义：四个入口方法都加
 * `@Synchronized`，锁的是同一个 companion 实例，任一时刻只有一个 native 调用在跑。
 */
class LibLouisWrapper private constructor() {

  companion object {

    private const val LOG_TAG = "LibLouisWrapper"

    init {
      System.loadLibrary("louiswrap")
      classInitNative()
    }

    /**
     * This method should be called before any other method is called. [path] should point to a
     * location in the file system under which the liblouis translation tables can be found.
     */
    @JvmStatic
    @Synchronized
    fun setTablesDir(path: String) {
      setTablesDirNative(path)
    }

    /** Compiles the given table and makes sure it is valid. */
    @JvmStatic
    @Synchronized
    fun checkTable(tableName: String): Boolean {
      if (!checkTableNative(tableName)) {
        Log.w(LOG_TAG, "Table not found or invalid: " + tableName)
        return false
      }
      return true
    }

    /**
     * Translates a string into the corresponding dot patterns and returns the resulting byte array.
     *
     * 可能返回 null（native 侧构造 TranslationResult 失败时），调用方需要自己兜底。
     */
    @JvmStatic
    @Synchronized
    fun translate(
      text: String,
      tableName: String,
      cursorPosition: Int,
      computerBrailleAtCursor: Boolean,
    ): TranslationResult? =
      translateNative(text, tableName, cursorPosition, computerBrailleAtCursor)

    /** 可能返回 null，同 [translate]。 */
    @JvmStatic
    @Synchronized
    fun backTranslate(cells: ByteArray, tableName: String): String? =
      backTranslateNative(cells, tableName)

    // Native methods.  Since liblouis is neither reentrant, nor thread-safe, all native methods
    // are called inside synchronized blocks, allowing multiple translators to exist.

    @Suppress("unused")
    @JvmStatic
    private external fun translateNative(
      text: String,
      tableName: String,
      cursorPosition: Int,
      computerBrailleAtCursor: Boolean,
    ): TranslationResult?

    @Suppress("unused")
    @JvmStatic
    private external fun backTranslateNative(dotPatterns: ByteArray, tableName: String): String?

    @Suppress("unused")
    @JvmStatic
    private external fun checkTableNative(tableName: String): Boolean

    @Suppress("unused")
    @JvmStatic
    private external fun setTablesDirNative(path: String)

    @Suppress("unused")
    @JvmStatic
    private external fun classInitNative()
  }
}
