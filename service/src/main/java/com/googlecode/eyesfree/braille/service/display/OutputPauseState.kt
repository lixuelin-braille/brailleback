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

/**
 * K2 暂停/恢复时保存画面的状态机。
 *
 * - 正常输出时记住最后一屏，作为暂停期间的兜底；
 * - 暂停那一刻复制当前屏，随后才允许清屏；
 * - 暂停期间收到的新画面（例如焦点移动后的下一项）覆盖缓存，不写硬件；
 * - 恢复时优先写回暂停期间的最新焦点画面；没有新画面才回到暂停前那一屏；
 * - 断开/重连时清空缓存，避免把上一次连接的旧画面翻出来。
 */
internal class OutputPauseState {
    private var mLastShown: ByteArray? = null
    private var mPausedFrame: ByteArray? = null
    private var mPaused = false

    /** 一次暂停/恢复切换的结果。 */
    class Transition(val pausedNow: Boolean, val resumeFrame: ByteArray?)

    /** 收到一帧输出：暂停中则收进缓存，否则记作最后一屏并交给调用方写硬件。 */
    @Synchronized
    fun display(patterns: ByteArray): Boolean {
        if (mPaused) {
            // 全零帧（如文字焦点短暂落到空白节点）不能覆盖暂停缓存，
            // 否则恢复时写回的是空白；先保持在暂停前/暂停期间最后一帧可读画面。
            if (patterns.isEmpty() || patterns.all { it.toInt() == 0 }) {
                return true
            }
            mPausedFrame = patterns.copyOf()
            return true
        }
        mLastShown = patterns.copyOf()
        return false
    }

    /** 切换暂停/恢复；恢复时返回要写回的画面（先暂停期间最新，再暂停前最后）。 */
    @Synchronized
    fun toggle(): Transition {
        if (!mPaused) {
            mPaused = true
            // 暂停当前这一屏：即使暂停期间没有任何新画面，恢复也不该写回 0 方。
            mPausedFrame = mLastShown?.copyOf()
            return Transition(pausedNow = true, resumeFrame = null)
        }
        mPaused = false
        val frame = mPausedFrame ?: mLastShown
        mPausedFrame = null
        if (frame != null) {
            mLastShown = frame.copyOf()
        }
        return Transition(pausedNow = false, resumeFrame = frame?.copyOf())
    }

    /** 点显器断开或重新连接：暂停状态与缓存全部作废。 */
    @Synchronized
    fun reset() {
        mPaused = false
        mLastShown = null
        mPausedFrame = null
    }
}
