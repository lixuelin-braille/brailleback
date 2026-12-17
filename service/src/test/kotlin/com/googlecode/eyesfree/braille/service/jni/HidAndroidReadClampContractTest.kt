/*
 * Copyright (C) 2026 The BrailleBack Project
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

package com.googlecode.eyesfree.braille.service.jni

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SVC-02 原生拷贝边界契约。
 *
 * C 层不在 JVM 单测内编译运行，这里从源码层面守住 [hidAndroidReadData] 的
 * 安全拷贝约定：拷贝长度取 min(inputSize, bufferSize)，返回值用截断后的
 * copySize，而不是未裁剪的 inputSize；JNI 异常被检查并清理。
 */
class HidAndroidReadClampContractTest {

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    private val source = projectFile(
        "service/jni/brlttywrapper/hid_android.c",
    ).readText()

    @Test
    fun `copy length is clamped to buffer capacity before region copy`() {
        assertTrue(
            "拷贝前必须按 bufferSize 裁剪 copySize",
            source.contains("if (bufferSize < (size_t)copySize)"),
        )
        assertTrue(
            "裁剪后必须回写 copySize = bufferSize",
            source.contains("copySize = (jsize)bufferSize"),
        )
    }

    @Test
    fun `region copy and return use clamped copySize`() {
        assertTrue(
            "GetByteArrayRegion 必须传 copySize",
            source.contains("GetByteArrayRegion(env, bytes, 0, copySize, buffer)"),
        )
        assertTrue(
            "返回值必须是裁剪后的 copySize",
            source.contains("return copySize;"),
        )
        assertFalse(
            "不允许再用未裁剪的 inputSize 拷贝进 buffer",
            source.contains("GetByteArrayRegion(env, bytes, 0, inputSize, buffer)"),
        )
    }

    @Test
    fun `jni exception after copy is checked and cleared`() {
        assertTrue(source.contains("ExceptionCheck(env)"))
        assertTrue(source.contains("ExceptionClear(env)"))
    }
}
