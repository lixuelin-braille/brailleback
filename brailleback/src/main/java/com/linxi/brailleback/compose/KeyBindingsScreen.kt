/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「键盘帮助」屏的 Compose 实现。
 *
 * 这屏只读：列出当前点显器每个键默认对应的动作，用来回答「这个键是干什么的」。
 * 数据由 Activity 里的 DisplayClient 回调喂进来，屏幕本身不碰系统资源。
 */

package com.linxi.brailleback.compose

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** 一行「动作 → 键位」。label 是动作（例如「下一行」），binding 是键位（例如「space + 1」）。 */
internal data class DisplayBinding(val label: String, val binding: String)

@Composable
internal fun KeyBindingsScreen(
    title: String,
    backLabel: String,
    instructions: String,
    bindings: List<DisplayBinding>,
    notice: String? = null,
    probeHint: String? = null,
    probeKeyLabel: String? = null,
    probeActionLabel: String? = null,
    probeUnknown: String? = null,
    onBack: () -> Unit,
) {
    SettingsScreenScaffold(title = title, backLabel = backLabel, onBack = onBack) {
        keyBindingInstructions(instructions)
        if (probeHint != null) {
            keyProbeBlock(probeHint, probeKeyLabel, probeActionLabel, probeUnknown)
        }
        // 只有触摸点、没有实体键的设备，先说清楚，免得用户在空列表上找键。
        if (notice != null) {
            keyBindingNotice(notice)
        }
        // key 里带下标：同一个动作名可能出现在多行（不同分组各有一条），
        // 只用 label 作 key 会撞车，Compose 对重复 key 直接抛异常崩屏。
        itemsIndexed(bindings, key = { index, row -> "binding:$index:${row.label}" }) { _, row ->
            KeyBindingRow(row)
        }
    }
}

/**
 * 「按一下键，我告诉你这是什么」的试听区。
 *
 * 没按过键时只有一行提示；按过之后把「键名 / 动作」写出来，
 * 语音同时会念一遍（见 `KeyBindingsActivity.onInputEvent`）。
 */
private fun LazyListScope.keyProbeBlock(
    hint: String,
    keyLabel: String?,
    actionLabel: String?,
    unknown: String?,
) {
    item(key = "key-probe") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .semantics(mergeDescendants = true) {},
        ) {
            Text(
                text = hint,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val label = if (keyLabel != null) keyLabel else unknown
            if (label != null) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (actionLabel != null) {
                Text(text = actionLabel, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

private fun LazyListScope.keyBindingInstructions(text: String) {
    item(key = "instructions") {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

/**
 * 「这台设备没有实体键」的说明。用主色单独一行，读屏会把它当作独立条目念。
 */
private fun LazyListScope.keyBindingNotice(text: String) {
    item(key = "no-physical-keys") {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

/**
 * 两行文字当成一条朗读：读屏一次念「动作，键位」，不会拆成两个可聚焦节点。
 */
@Composable
private fun KeyBindingRow(row: DisplayBinding) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Text(text = row.label, style = MaterialTheme.typography.bodyLarge)
        Text(
            text = row.binding,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
