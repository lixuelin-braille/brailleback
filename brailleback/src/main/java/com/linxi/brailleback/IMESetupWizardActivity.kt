/*
 * Copyright (C) 2012 Google Inc.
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

package com.linxi.brailleback

import android.content.Intent
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Setup wizard that helps the user to enable the braille IME and make
 * it the default input method.
 *
 * 2026-12-02 UI 现代化：原先是一个空 [android.widget.LinearLayout] 里塞
 * `android.app.Fragment`（框架 Fragment 自 API 28 起已废弃），现改为单页 Compose。
 * 行为保持一致：
 * 1. IME 未启用 → 提示 + 「去启用」按钮（打开系统输入法设置页）；
 * 2. IME 已启用但不是默认 → 提示 + 「去选择」按钮（弹系统输入法选择器，进页 300ms 后自动弹一次）；
 * 3. 两项都满足 → 直接 finish()；
 * 4. 期间监听 `DEFAULT_INPUT_METHOD`，一旦选中盲文输入法立即 finish()。
 */
class IMESetupWizardActivity : ComponentActivity() {

    private var inputMethodManager: InputMethodManager? = null
    private var imePickerJob: Job? = null
    private var step by mutableStateOf(ImeSetupStep.NeedEnable)
    private var observerRegistered = false

    /**
     * 系统输入法设置页返回后统一重查一次状态。
     * 这页只关心「回来之后 IME 是否已启用」，不关心具体结果码。
     */
    private val imeSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()) {
        refreshStep()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        inputMethodManager = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager

        contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD),
                false,
                contentObserver)
        observerRegistered = true

        setContent {
            MaterialTheme {
                Surface {
                    ImeSetupScreen(
                            step = step,
                            onAction = ::onActionPressed,
                            onCancel = { finish() })
                }
            }
        }

        refreshStep()
    }

    /** 按钮点击：按当前步骤决定是「去系统设置启用」还是「弹输入法选择器」。 */
    private fun onActionPressed() {
        when (step) {
            ImeSetupStep.NeedEnable ->
                imeSettingsLauncher.launch(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))

            ImeSetupStep.NeedDefault -> inputMethodManager?.showInputMethodPicker()
        }
    }

    /**
     * 重算当前该显示哪一步。两项都满足时说明向导已完成，直接关页。
     * 进入「设默认」这一步时排一次自动弹出的选择器（原 Fragment.onResume 的行为）。
     */
    private fun refreshStep() {
        val next = stepFor(
                imeEnabled = IMEHelper.isInputMethodEnabled(this, BrailleIME::class.java),
                imeDefault = IMEHelper.isInputMethodDefault(this, BrailleIME::class.java))
        if (next == null) {
            finish()
            return
        }
        step = next
        if (next == ImeSetupStep.NeedDefault) {
            scheduleImePicker()
        }
    }

    /**
     * 先弹一次系统输入法选择器，省得用户自己找。
     * 必须延迟 300ms：系统要先把本次调用的 UID 认对，否则 showInputMethodPicker() 会被拒。
     * 用 lifecycleScope 而不是自建 Handler：页面在 300ms 内被销毁时这次延迟自动取消。
     */
    private fun scheduleImePicker() {
        imePickerJob?.cancel()
        imePickerJob = lifecycleScope.launch {
            delay(INPUT_METHOD_PICKER_DELAY_MS)
            inputMethodManager?.showInputMethodPicker()
        }
    }

    /**
     * ContentObserver 的构造参数要求一个 Handler（回调要落到某个 Looper 上），
     * 这是 API 硬约束，不能换协程；它的唯一用途就是给下面这个观察者。
     */
    private val handler = Handler()

    private val contentObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            if (IMEHelper.isInputMethodDefault(this@IMESetupWizardActivity, BrailleIME::class.java)) {
                finish()
            }
        }
    }

    override fun finish() {
        imePickerJob?.cancel()
        unregisterObserverIfNeeded()
        super.finish()
    }

    // 07-12：onDestroy 兜底注销观察者，避免未走 finish 的销毁路径泄漏 ContentObserver。
    override fun onDestroy() {
        imePickerJob?.cancel()
        unregisterObserverIfNeeded()
        super.onDestroy()
    }

    private fun unregisterObserverIfNeeded() {
        if (observerRegistered) {
            contentResolver.unregisterContentObserver(contentObserver)
            observerRegistered = false
        }
    }

    companion object {

        /** showInputMethodPicker() 前必须等的这一小段，等系统把 UID 认对。 */
        private const val INPUT_METHOD_PICKER_DELAY_MS = 300L

        /**
         * 纯逻辑：由两项系统状态推出应显示的步骤，null 表示向导已完成。
         * 抽出来是为了能在 JVM 单测里覆盖，不用起 Android 环境。
         */
        internal fun stepFor(imeEnabled: Boolean, imeDefault: Boolean): ImeSetupStep? = when {
            !imeEnabled -> ImeSetupStep.NeedEnable
            !imeDefault -> ImeSetupStep.NeedDefault
            else -> null
        }
    }
}

/** 向导的两个步骤，各自带一句提示文案和一个按钮文案。 */
internal enum class ImeSetupStep(
    @StringRes val messageRes: Int,
    @StringRes val actionRes: Int,
) {
    NeedEnable(R.string.ime_setup_need_enable_message, R.string.ime_setup_need_enable_positive),
    NeedDefault(R.string.ime_setup_need_default_message, R.string.ime_setup_need_default_positive),
}

/** 向导页本身：一段说明 + 一个主按钮 + 一个取消，全部走 Compose 语义。 */
@Composable
private fun ImeSetupScreen(
    step: ImeSetupStep,
    onAction: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(step.messageRes),
            style = MaterialTheme.typography.bodyLarge,
        )
        Button(
            onClick = onAction,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(step.actionRes))
        }
        TextButton(
            onClick = onCancel,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(android.R.string.cancel))
        }
    }
}
