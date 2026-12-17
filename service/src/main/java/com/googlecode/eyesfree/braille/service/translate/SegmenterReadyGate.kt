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

package com.googlecode.eyesfree.braille.service.translate

/**
 * 分词器就绪状态的条件门。
 *
 * 初始化线程把终态（就绪 / 失败）写进门后 [signalReady] / [signalFailed]
 * 唤醒等待方；等待方在条件锁上 [Object.wait]，被 notify 或超时唤醒，不再在
 * 调用线程上 sleep 轮询。纯 JVM 逻辑，便于单测。
 */
internal class SegmenterReadyGate(
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    @Volatile
    private var ready = false

    @Volatile
    private var failed = false

    private val lock = Object()

    /** 分词器初始化成功，唤醒所有等待方。 */
    fun signalReady() = synchronized(lock) {
        ready = true
        lock.notifyAll()
    }

    /** 分词器初始化彻底失败，唤醒所有等待方。 */
    fun signalFailed() = synchronized(lock) {
        failed = true
        lock.notifyAll()
    }

    val isReady: Boolean get() = ready

    val isFailed: Boolean get() = failed

    /**
     * 等待直到就绪、失败或超时。
     *
     * @return 就绪返回 true；失败、超时或被中断返回 false。被中断时会恢复
     * 当前线程的中断标记。
     */
    fun await(timeoutMillis: Long): Boolean {
        val deadline = clock() + timeoutMillis
        synchronized(lock) {
            while (!ready && !failed) {
                val remaining = deadline - clock()
                if (remaining <= 0L) {
                    return false
                }
                try {
                    lock.wait(remaining)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
            return ready
        }
    }
}
