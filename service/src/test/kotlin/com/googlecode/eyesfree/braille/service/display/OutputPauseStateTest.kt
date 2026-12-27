/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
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

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputPauseStateTest {

    @Test
    fun `resume restores pre-pause screen even when nothing arrives while paused`() {
        val state = OutputPauseState()
        val shown = byteArrayOf(1, 2, 3, 4)
        assertFalse(state.display(shown))

        val paused = state.toggle()
        assertTrue(paused.pausedNow)
        assertNull(paused.resumeFrame)

        val resumed = state.toggle()
        assertFalse(resumed.pausedNow)
        assertArrayEquals(shown, resumed.resumeFrame)
    }

    @Test
    fun `resume prefers the latest focus frame received while paused`() {
        val state = OutputPauseState()
        state.display(byteArrayOf(1, 1, 1))
        state.toggle()

        // 暂停期间焦点移到下一项：只更新缓存，不写硬件。
        val newer = byteArrayOf(2, 2, 2)
        assertTrue(state.display(newer))
        assertTrue(state.display(byteArrayOf(3, 3, 3)))

        val resumed = state.toggle()
        assertArrayEquals(byteArrayOf(3, 3, 3), resumed.resumeFrame)
    }

    @Test
    fun `second pause uses the frame shown after the first resume`() {
        val state = OutputPauseState()
        state.display(byteArrayOf(1))
        state.toggle()
        state.display(byteArrayOf(2))
        assertArrayEquals(byteArrayOf(2), state.toggle().resumeFrame)

        state.toggle()
        val resumed = state.toggle()
        assertArrayEquals(byteArrayOf(2), resumed.resumeFrame)
    }

    @Test
    fun `all-zero frame while paused does not replace the readable pause frame`() {
        val state = OutputPauseState()
        val shown = byteArrayOf(1, 2, 3, 4)
        state.display(shown)
        state.toggle()

        // 暂停期间微信读书可能下发 3 方全零临时帧，不能覆盖暂停前/期间的可读画面。
        assertTrue(state.display(ByteArray(3)))

        val resumed = state.toggle()
        assertArrayEquals(shown, resumed.resumeFrame)
    }

    @Test
    fun `all-zero frame while paused does not replace a newer frame received while paused`() {
        val state = OutputPauseState()
        state.display(byteArrayOf(1, 1))
        state.toggle()
        val newer = byteArrayOf(2, 2, 2)
        state.display(newer)
        state.display(ByteArray(3))

        val resumed = state.toggle()
        assertArrayEquals(newer, resumed.resumeFrame)
    }

    @Test
    fun `reset drops cached frames so reconnect cannot bring back old content`() {
        val state = OutputPauseState()
        state.display(byteArrayOf(1, 2))
        state.toggle()
        state.display(byteArrayOf(3, 4))
        state.reset()

        val firstToggleAfterReconnect = state.toggle()
        assertTrue(firstToggleAfterReconnect.pausedNow)
        val resumed = state.toggle()
        assertNull(resumed.resumeFrame)
    }
}