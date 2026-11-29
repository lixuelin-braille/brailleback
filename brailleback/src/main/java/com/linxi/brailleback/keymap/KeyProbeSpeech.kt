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

    fun shutdown() {
        pendingText = null
        ready = false
        initializing = false
        engine?.run {
            stop()
            shutdown()
        }
        engine = null
    }

    private fun utter(text: String) {
        val localEngine = engine ?: return
        // 连按几下时只念最后一句，否则越排越滞后、听不出当前按的是哪个键。
        localEngine.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE_ID)
    }
}
