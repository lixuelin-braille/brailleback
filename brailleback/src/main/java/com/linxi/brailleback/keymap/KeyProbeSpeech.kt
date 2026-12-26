/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package com.linxi.brailleback.keymap

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale

/**
 * 帮助页的「按键试听」播报。
 *
 * 读屏只会念界面上的焦点内容，按键本身不会说话；这里用系统 TTS 把
 * 「这是什么键、做什么用」直接念出来，不依赖任何读屏的私有接口。
 *
 * 与输入法那条链路（`ImeSpeech`）分开：那条挂在读屏桥的兜底位上，
 * 这条是纯粹的界面播报，生命周期跟 Activity 走。
 */
internal class KeyProbeSpeech(context: Context) {

    companion object {
        private const val TAG = "KeyProbeSpeech"
        private const val UTTERANCE_ID = "key-probe"
    }

    private val appContext: Context = context.applicationContext

    private var engine: TextToSpeech? = null
    private var initializing = false
    private var ready = false

    /** TTS 冷启动要几百毫秒，初始化完成前的那句不能丢。 */
    private var pendingText: String? = null

    /** 初始化前陆续排队报的键名，例如六键测试时连续按下几个键。 */
    private val pendingQueue = ArrayDeque<String>()
    private var utteranceSeq = 0

    /** 预热：页面打开时调一次，第一次按键就能出声。 */
    fun warmUp() {
        if (engine != null || initializing) {
            return
        }
        initializing = true
        engine = TextToSpeech(appContext) { status ->
            initializing = false
            if (status != TextToSpeech.SUCCESS) {
                Log.w(TAG, "TTS 初始化失败，status=$status")
                engine = null
                return@TextToSpeech
            }
            val localEngine = engine ?: return@TextToSpeech
            // 中文优先；缺语音包时退回系统默认语言，宁可音色不对也不能哑。
            val chinese = localEngine.setLanguage(Locale.SIMPLIFIED_CHINESE)
            if (chinese == TextToSpeech.LANG_MISSING_DATA ||
                chinese == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                localEngine.setLanguage(Locale.getDefault())
            }
            ready = true
            val queued = pendingText
            pendingText = null
            if (queued != null) {
                utter(queued)
            }
            while (pendingQueue.isNotEmpty()) {
                utter(pendingQueue.removeFirst(), TextToSpeech.QUEUE_ADD)
            }
        }
    }

    /** 播报一句；引擎没准备好时先排队，好后补播。 */
    fun speak(text: String) {
        if (text.isEmpty()) {
            return
        }
        if (!ready) {
            pendingText = text
            return
        }
        utter(text)
    }

    /**
     * 排队播报一句，不打断正在念的内容。
     * 用于按键测试里连续按下多个键时逐个报键名；结果播报仍用 [speak] 抢占。
     */
    fun speakQueued(text: String) {
        if (text.isEmpty()) {
            return
        }
        if (!ready) {
            pendingQueue.addLast(text)
            return
        }
        utter(text, TextToSpeech.QUEUE_ADD)
    }

    fun shutdown() {
        pendingText = null
        pendingQueue.clear()
        ready = false
        initializing = false
        engine?.run {
            stop()
            shutdown()
        }
        engine = null
    }

    private fun utter(text: String, queueMode: Int = TextToSpeech.QUEUE_FLUSH) {
        val localEngine = engine ?: return
        localEngine.speak(text, queueMode, null, "$UTTERANCE_ID-${utteranceSeq++}")
    }
}
