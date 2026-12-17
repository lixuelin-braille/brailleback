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

package com.googlecode.eyesfree.braille.service.display

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SVC-03 回调注册 / 注销串行化接线契约。
 *
 * 运行时 [MainHandler] 绑主线程 Looper，JVM 单测无法实例化；这里从源码层面守住：
 * 注册与注销都走同一个主线程 Handler 消息队列，IPC 线程不再直接操作
 * `mClients`，避免注销先于待处理的注册消息落地而残留失效客户端。
 */
class DisplayServiceCallbackRoutingContractTest {

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    private val serviceSource = projectFile(
        "service/src/main/java/com/googlecode/eyesfree/braille/service/display/DisplayService.kt",
    ).readText()
    private val handlerSource = projectFile(
        "service/src/main/java/com/googlecode/eyesfree/braille/service/display/DisplayServiceHandler.kt",
    ).readText()
    private val actionsSource = projectFile(
        "service/src/main/java/com/googlecode/eyesfree/braille/service/display/DisplayServiceHandlerActions.kt",
    ).readText()

    @Test
    fun `register and unregister both route through the main handler`() {
        assertTrue(
            "registerCallback 必须投递到 mHandler.registerCallback",
            serviceSource.contains("mHandler.registerCallback(callback)"),
        )
        assertTrue(
            "unregisterCallback 必须投递到 mHandler.unregisterCallback，与注册同一队列",
            serviceSource.contains("mHandler.unregisterCallback(callback)"),
        )
    }

    @Test
    fun `ipc stub does not touch mClients directly anymore`() {
        assertFalse(
            "ServiceImpl 内不许直接调用 mClients.unregister",
            serviceSource.contains("mClients.unregister"),
        )
    }

    @Test
    fun `handler defines and dispatches an unregister message`() {
        assertTrue(
            "MainHandler 必须暴露 unregisterCallback 投递方法",
            handlerSource.contains("fun unregisterCallback(callback: IBrailleServiceCallback?)"),
        )
        assertTrue(
            "注销必须打包成 MSG_UNREGISTER_CALLBACK 消息",
            handlerSource.contains("obtainMessage(MSG_UNREGISTER_CALLBACK, callback)"),
        )
        assertTrue(
            "handleMessage 必须派发 MSG_UNREGISTER_CALLBACK",
            handlerSource.contains("MSG_UNREGISTER_CALLBACK ->"),
        )
        assertTrue(
            "注册消息派发保持不变",
            handlerSource.contains("MSG_REGISTER_CALLBACK ->"),
        )
    }

    @Test
    fun `unregister action runs the real list removal on the handler thread`() {
        assertTrue(
            "handleUnregisterCallback 必须调用 mClients.unregister",
            actionsSource.contains("service.mClients.unregister(callback)"),
        )
    }
}
