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

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * [SegmenterReadyGate] 条件门测试：就绪 / 失败 / 超时 / 中断四条路径，
 * 以及后台线程置位后等待方被 notify 及时唤醒（不再 sleep 轮询）。
 */
class SegmenterReadyGateTest {

    @Test
    fun `ready signaled before await returns true immediately`() {
        val gate = SegmenterReadyGate()
        gate.signalReady()
        assertTrue(gate.isReady)
        assertTrue(gate.await(1_000))
    }

    @Test
    fun `failed signaled before await returns false immediately`() {
        val gate = SegmenterReadyGate()
        gate.signalFailed()
        assertTrue(gate.isFailed)
        assertFalse(gate.await(1_000))
    }

    @Test
    fun `ready signaled from background thread wakes waiter promptly`() {
        val gate = SegmenterReadyGate()
        val started = CountDownLatch(1)
        Thread {
            started.countDown()
            Thread.sleep(40L)
            gate.signalReady()
        }.start()
        started.await(1, TimeUnit.SECONDS)
        val start = System.currentTimeMillis()
        assertTrue(gate.await(2_000))
        // 被 notify 唤醒，而不是等满超时窗；留出调度余量。
        assertTrue("waited too long: ${System.currentTimeMillis() - start}ms",
                System.currentTimeMillis() - start < 1_000L)
    }

    @Test
    fun `failed signaled from background thread returns false`() {
        val gate = SegmenterReadyGate()
        val started = CountDownLatch(1)
        Thread {
            started.countDown()
            Thread.sleep(40L)
            gate.signalFailed()
        }.start()
        started.await(1, TimeUnit.SECONDS)
        assertFalse(gate.await(2_000))
    }

    @Test
    fun `neither signaled times out and returns false`() {
        val gate = SegmenterReadyGate()
        val start = System.currentTimeMillis()
        assertFalse(gate.await(60L))
        assertTrue("returned too early: ${System.currentTimeMillis() - start}ms",
                System.currentTimeMillis() - start >= 40L)
    }

    @Test
    fun `interrupted waiter restores interrupt flag and returns false`() {
        val gate = SegmenterReadyGate()
        val latch = CountDownLatch(1)
        val waiter = Thread {
            latch.countDown()
            assertFalse(gate.await(5_000))
        }
        waiter.start()
        latch.await(1, TimeUnit.SECONDS)
        waiter.interrupt()
        waiter.join(1_000)
        assertFalse("waiter should have finished", waiter.isAlive)
        assertTrue("interrupt flag should be restored", waiter.isInterrupted)
    }
}
