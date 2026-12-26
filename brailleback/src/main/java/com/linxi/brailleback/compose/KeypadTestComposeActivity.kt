/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package com.linxi.brailleback.compose

import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.linxi.brailleback.R
import com.linxi.brailleback.keymap.KeyProbeSpeech
import com.linxi.brailleback.keymap.KeypadChordTracker

/**
 * 蓝牙数字小键盘测试页。
 *
 * 用户把普通数字小键盘当盲文点键使用，最关心六键同时按下会不会冲突。
 * 本页直接截获硬件按键事件，不需要输入框或读日志：
 * - 每识别到一个按键按一下震动，屏幕同步显示当前按住的键；
 * - 六个点键凑齐时立刻播报「六个键全部识别，可以松开」；
 * - 全部松开后播报本次最多同时识别到几个点键、缺了哪几个；
 * - 单独按减号、数字 0、回车或 NumLock 时也会报出识别到的键名。
 */
@OptIn(ExperimentalMaterial3Api::class)
class KeypadTestComposeActivity : AppCompatActivity() {

    private data class MappedKey(val label: String, val dot: String?)

    private val tracker = KeypadChordTracker()
    private var speech: KeyProbeSpeech? = null

    private var heldLabels by mutableStateOf(emptyList<String>())
    private var lastResult by mutableStateOf<String?>(null)
    private var bestDotCount by mutableStateOf<Int?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        setContent {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text(getString(R.string.keypad_test_title), maxLines = 1) },
                        navigationIcon = {
                            IconButton(onClick = { finish() }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = getString(R.string.compose_settings_back),
                                )
                            }
                        },
                    )
                },
            ) { padding ->
                KeypadTestScreen(
                    heldLabels = heldLabels,
                    lastResult = lastResult,
                    bestDotCount = bestDotCount,
                    onReset = { resetRecords() },
                    modifier = Modifier.padding(padding),
                )
            }
        }
        speech = KeyProbeSpeech(this).also {
            it.warmUp()
            it.speak(getString(R.string.keypad_test_intro))
        }
    }

    override fun onDestroy() {
        speech?.shutdown()
        speech = null
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = mapKey(event.keyCode) ?: return super.dispatchKeyEvent(event)
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    onKeyPressed(key)
                }
            }
            KeyEvent.ACTION_UP -> onKeyReleased(key)
            else -> Unit
        }
        return true
    }

    private fun onKeyPressed(key: MappedKey) {
        val firstKeyInAttempt = tracker.allReleased
        var allSixRecognized = false
        if (key.dot != null) {
            allSixRecognized = tracker.downDot(key.dot)
        } else {
            tracker.downOther(key.label)
        }
        syncHeldLabels()
        hapticTap()
        if (firstKeyInAttempt) {
            speech?.speak(key.label)
        } else {
            speech?.speakQueued(key.label)
        }
        if (allSixRecognized) {
            lastResult = getString(R.string.keypad_test_pass)
            speech?.speak(getString(R.string.keypad_test_all_recognized))
        }
    }

    private fun onKeyReleased(key: MappedKey) {
        if (key.dot != null) {
            tracker.upDot(key.dot)
        } else {
            tracker.upOther(key.label)
        }
        syncHeldLabels()
        val result = tracker.finishIfAllReleased() ?: return
        handleAttemptFinished(result)
    }

    private fun handleAttemptFinished(result: KeypadChordTracker.AttemptResult) {
        val text = when {
            result.passed -> getString(R.string.keypad_test_pass)
            result.dotCount > 0 -> getString(
                R.string.keypad_test_fail,
                result.dotCount,
                result.missingDots.joinToString("、"),
            )
            else -> getString(
                R.string.keypad_test_single,
                result.otherLabels.joinToString("、"),
            )
        }
        lastResult = text
        if (result.dotCount > 0) {
            bestDotCount = maxOf(bestDotCount ?: 0, result.dotCount)
        }
        speech?.speak(text)
    }

    private fun resetRecords() {
        tracker.resetAttempt()
        heldLabels = emptyList()
        lastResult = null
        bestDotCount = null
        speech?.speak(getString(R.string.keypad_test_reset_done))
    }

    private fun syncHeldLabels() {
        heldLabels = tracker.heldLabels
    }

    private fun hapticTap() {
        window.decorView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    private fun mapKey(keyCode: Int): MappedKey? =
        mapDotKey(keyCode) ?: mapOtherKey(keyCode)

    private fun mapDotKey(keyCode: Int): MappedKey? {
        fun dot(label: String) = MappedKey(label, label)
        return when (keyCode) {
            KeyEvent.KEYCODE_NUMPAD_7, KeyEvent.KEYCODE_7 -> dot("7")
            KeyEvent.KEYCODE_NUMPAD_4, KeyEvent.KEYCODE_4 -> dot("4")
            KeyEvent.KEYCODE_NUMPAD_1, KeyEvent.KEYCODE_1 -> dot("1")
            KeyEvent.KEYCODE_NUMPAD_9, KeyEvent.KEYCODE_9 -> dot("9")
            KeyEvent.KEYCODE_NUMPAD_6, KeyEvent.KEYCODE_6 -> dot("6")
            KeyEvent.KEYCODE_NUMPAD_3, KeyEvent.KEYCODE_3 -> dot("3")
            else -> null
        }
    }

    private fun mapOtherKey(keyCode: Int): MappedKey? {
        fun other(labelRes: Int) = MappedKey(getString(labelRes), null)
        return when (keyCode) {
            KeyEvent.KEYCODE_NUMPAD_SUBTRACT, KeyEvent.KEYCODE_MINUS ->
                other(R.string.keypad_test_key_minus)
            KeyEvent.KEYCODE_NUMPAD_0, KeyEvent.KEYCODE_0 ->
                other(R.string.keypad_test_key_zero)
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_ENTER ->
                other(R.string.keypad_test_key_enter)
            KeyEvent.KEYCODE_NUMPAD_ADD, KeyEvent.KEYCODE_PLUS ->
                other(R.string.keypad_test_key_plus)
            KeyEvent.KEYCODE_NUMPAD_MULTIPLY, KeyEvent.KEYCODE_STAR ->
                other(R.string.keypad_test_key_star)
            KeyEvent.KEYCODE_NUMPAD_DIVIDE, KeyEvent.KEYCODE_SLASH ->
                other(R.string.keypad_test_key_slash)
            KeyEvent.KEYCODE_NUMPAD_DOT, KeyEvent.KEYCODE_PERIOD ->
                other(R.string.keypad_test_key_dot)
            KeyEvent.KEYCODE_NUM_LOCK -> other(R.string.keypad_test_key_numlock)
            KeyEvent.KEYCODE_DPAD_UP -> other(R.string.keypad_test_key_dpad_up)
            KeyEvent.KEYCODE_DPAD_DOWN -> other(R.string.keypad_test_key_dpad_down)
            KeyEvent.KEYCODE_DPAD_LEFT -> other(R.string.keypad_test_key_dpad_left)
            KeyEvent.KEYCODE_DPAD_RIGHT -> other(R.string.keypad_test_key_dpad_right)
            KeyEvent.KEYCODE_MOVE_HOME -> other(R.string.keypad_test_key_home)
            KeyEvent.KEYCODE_MOVE_END -> other(R.string.keypad_test_key_end)
            KeyEvent.KEYCODE_PAGE_UP -> other(R.string.keypad_test_key_page_up)
            KeyEvent.KEYCODE_PAGE_DOWN -> other(R.string.keypad_test_key_page_down)
            KeyEvent.KEYCODE_INSERT -> other(R.string.keypad_test_key_insert)
            KeyEvent.KEYCODE_FORWARD_DEL -> other(R.string.keypad_test_key_delete)
            else -> null
        }
    }
}

@Composable
internal fun KeypadTestScreen(
    heldLabels: List<String>,
    lastResult: String?,
    bestDotCount: Int?,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val none = stringResource(R.string.keypad_test_none)
    val held = if (heldLabels.isEmpty()) none else heldLabels.joinToString("、")
    val dotCount = heldLabels.count { it in KeypadChordTracker.DOT_SET }
    val noRecord = stringResource(R.string.keypad_test_no_record)
    val last = lastResult ?: noRecord
    val best = if (bestDotCount == null) {
        noRecord
    } else {
        stringResource(R.string.keypad_test_best_value, bestDotCount)
    }
    val heldLine = stringResource(R.string.keypad_test_held, held)
    val countLine = stringResource(R.string.keypad_test_count, dotCount)
    val lastLine = stringResource(R.string.keypad_test_last, last)
    val bestLine = stringResource(R.string.keypad_test_best, best)
    val statusDesc = stringResource(
        R.string.keypad_test_status_desc,
        heldLine,
        countLine,
        lastLine,
        bestLine,
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.keypad_test_purpose),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            text = stringResource(R.string.keypad_test_instruction),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = stringResource(R.string.keypad_test_numlock_hint),
            style = MaterialTheme.typography.bodyMedium,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clearAndSetSemantics { contentDescription = statusDesc },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(text = heldLine, style = MaterialTheme.typography.bodyLarge)
            Text(text = countLine, style = MaterialTheme.typography.bodyLarge)
            Text(text = lastLine, style = MaterialTheme.typography.bodyLarge)
            Text(text = bestLine, style = MaterialTheme.typography.bodyLarge)
        }
        OutlinedButton(
            onClick = onReset,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(text = stringResource(R.string.keypad_test_reset))
        }
    }
}
