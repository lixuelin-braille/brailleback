/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器弹窗：目录 / 书签 / 删书签 / 跳页 / 跳到本页行 / 导出格式与版面 / 字号。
 * 纯展示层：标题、条目、回调全部由 BrailleReaderScreen 与 Activity 喂进来。
 */

package com.linxi.brailleback.compose

import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

/**
 * 列表弹窗的静态内容。
 *
 * 十一个调用点原先各自摊开 8~11 个参数，改一处口径要改十一遍；
 * 收进这个值对象后，列表内容只在这里拼，点击动作仍由调用点单独传。
 */
internal data class ListDialogSpec(
    val title: String,
    val labels: List<String>,
    val cancelLabel: String,
    val descriptions: List<String> = emptyList(),
    val hint: String = "",
    /** 只读清单（如体检结果）传 false：行不再可点，避免读屏念出按了没反应的按钮。 */
    val rowSelectable: Boolean = true,
    /** 打开时把焦点落到第几条：两级目录返回上级时用，-1 表示不指定。 */
    val focusIndex: Int = -1,
    /** 目录里的附加按钮（例如「跳到第几章」）；为空则不摆按钮。 */
    val confirmLabel: String = "",
)

@Composable
internal fun ListDialog(
    spec: ListDialogSpec,
    onPick: (Int) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (() -> Unit)? = null,
) {
    val title = spec.title
    val labels = spec.labels
    val cancelLabel = spec.cancelLabel
    val descriptions = spec.descriptions
    val hint = spec.hint
    val rowSelectable = spec.rowSelectable
    val focusIndex = spec.focusIndex
    val confirmLabel = spec.confirmLabel

    // 两级目录返回上一级时要把焦点放回刚才那一卷：读屏用户逐条滑着听，
    // 列表重开却落回第一条，就等于每返回一次都要从头再听一遍。
    val requesters = remember(labels) { labels.map { FocusRequester() } }
    LaunchedEffect(labels, focusIndex) {
        if (focusIndex in labels.indices) {
            // 弹窗窗口要等一两帧才挂上去，太早 requestFocus 会抛；
            // 等两帧再要焦点，退回的卷那一条才能被读屏直接念出来。
            withFrameNanos { }
            withFrameNanos { }
            runCatching { requesters[focusIndex].requestFocus() }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            // 必须可滚动且限高：普通目录最多 200 条、体检清单最多 60 余条，
            // 裸 Column 会超出弹窗高度被裁掉，读屏用户划不到被裁的那些条目。
            // 几千章的大目录已经在活动里先分块，一次只铺一块，不在这里全量渲染。
            // 与 FindHitsDialog 保持同一套写法（那里的限高已验证过）。
            // 另注：material3 的 AlertDialog 自身不带滚动容器（反编译 AlertDialogKt
            // 无 verticalScroll 调用），所以这里必须自己给。
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                // 顶部建议：说清“想刻印或上点显器该选哪个”，不让人盲猜。
                if (hint.isNotEmpty()) {
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                    )
                }
                labels.forEachIndexed { index, label ->
                    val description = descriptions.getOrNull(index).orEmpty()
                    // 只读清单不挂点击：不产出「按了没反应」的按钮语义。
                    val click = if (rowSelectable) {
                        Modifier.combinedClickable(onClick = { onPick(index) })
                    } else {
                        Modifier
                    }
                    // 整行合并成一个焦点：TalkBack 一次读出“格式名 + 用途”，
                    // 不拆成两个焦点，避免用户要滑两次才知道这条是干什么的。
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(requesters[index])
                            .semantics(mergeDescendants = true) {}
                            .then(click)
                            .padding(vertical = 12.dp),
                    ) {
                        Text(text = label, style = MaterialTheme.typography.bodyLarge)
                        if (description.isNotEmpty()) {
                            Text(
                                text = description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (onConfirm != null && confirmLabel.isNotEmpty()) {
                Button(onClick = onConfirm) { Text(confirmLabel) }
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text(cancelLabel) }
        },
    )
}

/**
 * 导出进度对话框：确定进度显示百分比进度条，预检 / 体检阶段显示不确定进度。
 * 取消按钮可用时点击触发协作式取消；取消后按钮禁用，避免重复触发。
 */
@Composable
internal fun ExportProgressDialog(
    dialog: ReaderDialog.ExportProgress,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (dialog.cancelEnabled) onCancel() },
        title = { Text(dialog.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val progress = dialog.progress
                if (progress == null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text(text = dialog.message, style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = {
            OutlinedButton(onClick = onCancel, enabled = dialog.cancelEnabled) {
                Text(dialog.cancelLabel)
            }
        },
    )
}

@Composable
internal fun BookmarksDialog(
    dialog: ReaderDialog.Bookmarks,
    labels: ReaderLabels,
    onPick: (Int) -> Unit,
    onDelete: () -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dialog.title) },
        text = {
            Column {
                dialog.labels.forEachIndexed { index, label ->
                    Text(
                        text = label,
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(onClick = { onPick(index) })
                            .padding(vertical = 12.dp),
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onDelete) { Text(labels.delete) }
                OutlinedButton(onClick = onClear) { Text(labels.clearAll) }
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text(labels.cancel) }
        },
    )
}

@Composable
internal fun GotoDialog(
    dialog: ReaderDialog.Goto,
    labels: ReaderLabels,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    ReaderInputDialog(
        title = dialog.title,
        label = "${dialog.title}，${dialog.hint}",
        value = input,
        onValueChange = { input = it },
        okLabel = labels.ok,
        cancelLabel = labels.cancel,
        onConfirm = { input.toIntOrNull()?.let(onConfirm) },
        onDismiss = onDismiss,
        keyboardType = KeyboardType.Number,
    )
}

/**
 * 书签备注输入框。备注可以不写：不写就在列表里显示原文预览。
 * 这里不做「必须填」的校验，盲文用户按两下就退出的情况很常见。
 */
@Composable
internal fun BookmarkNoteDialog(
    dialog: ReaderDialog.BookmarkNote,
    labels: ReaderLabels,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var note by remember { mutableStateOf(dialog.initial) }
    ReaderInputDialog(
        title = dialog.title,
        label = "${dialog.title}，${dialog.hint}",
        value = note,
        onValueChange = { note = it },
        okLabel = labels.ok,
        cancelLabel = labels.cancel,
        onConfirm = { onConfirm(note) },
        onDismiss = onDismiss,
    )
}

/**
 * 书内查找输入框。
 *
 * 用 TextField 的 label 而不是 placeholder 当说明：label 会并进输入框的
 * 无障碍描述，读屏聚焦时能听到「要查找的词」；placeholder 只给眼睛看。
 * 输入过程不额外播报（不逐字 announce），只在确认后由 Activity 报命中数。
 *
 * 文字状态放在 Activity（[ReaderDialog.FindInput.text]）：点显器自带键盘敲的
 * 点位要从外面追加进来，组件自己 remember 一份就接不上。
 */
@Composable
internal fun FindInputDialog(
    dialog: ReaderDialog.FindInput,
    labels: ReaderLabels,
    onInputChange: (String) -> Unit,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ReaderInputDialog(
        title = dialog.title,
        label = "${dialog.title}，${dialog.hint}",
        value = dialog.text,
        onValueChange = onInputChange,
        okLabel = labels.ok,
        cancelLabel = labels.cancel,
        onConfirm = { onConfirm(dialog.text) },
        onDismiss = onDismiss,
    )
}

/**
 * 书内查找结果列表。
 *
 * 与 [ListDialog] 同一种行式布局（整行合并语义、逐条可聚焦），但多两个必须的按钮：
 * 「上一处 / 下一处」让用户不必在长列表里逐条滑，也能连续走命中。
 * 列表加垂直滚动并限高：一本书搜常用字可能几百条，不限高会把按钮挤出屏幕。
 */
@Composable
internal fun FindHitsDialog(
    dialog: ReaderDialog.FindHits,
    labels: ReaderLabels,
    onPick: (Int) -> Unit,
    onStep: (Int) -> Unit,
    onGo: () -> Unit,
    onFocus: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dialog.title) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .semantics { testTagsAsResourceId = true }
                    .verticalScroll(rememberScrollState()),
            ) {
                dialog.labels.forEachIndexed { index, label ->
                    Text(
                        text = label,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(
                                "${com.linxi.brailleback.ReaderFocusBridge.FIND_TAG_PREFIX}$index")
                            .semantics(mergeDescendants = true) {}
                            .onFocusChanged { if (it.isFocused) onFocus(index) }
                            .combinedClickable(onClick = { onPick(index) })
                            .padding(vertical = 12.dp),
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // 先选中、再按这里才真跳：防止误碰一下就进了正文别的页。
                Button(onClick = onGo) { Text(labels.ok) }
                OutlinedButton(onClick = { onStep(-1) }) { Text(labels.findPrev) }
                OutlinedButton(onClick = { onStep(1) }) { Text(labels.findNext) }
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text(labels.cancel) }
        },
    )
}

/**
 * 阅读器所有文本/数字输入弹窗共用的外壳。
 *
 * 无障碍顺序刻意只留「输入框 → 确定 → 取消」：
 * - 标题只给眼睛看（[clearAndSetSemantics]），不再单独占一个读屏焦点；
 * - 弹窗挂上去后等两帧，直接把焦点和软键盘落到输入框，点开就能打字；
 * - 两个按钮放在同一排，滑到输入框后面就是「确定」「取消」。
 * 点显器自带键盘仍通过输入框自己的回调写入，不受软键盘影响。
 */
@Suppress("LongParameterList") // 输入弹窗外壳直接接收文案与回调，参数数量反映共用界面契约。
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ReaderInputDialog(
    title: String,
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    okLabel: String,
    cancelLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        // 弹窗窗口要等一两帧才挂上去，太早 requestFocus 会抛；与 ListDialog 同一套时序。
        withFrameNanos { }
        withFrameNanos { }
        runCatching { focusRequester.requestFocus() }
        runCatching { keyboard?.show() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = null,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clearAndSetSemantics { },
                )
                TextField(
                    value = value,
                    onValueChange = onValueChange,
                    label = { Text(label) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                )
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onConfirm) { Text(okLabel) }
                OutlinedButton(onClick = onDismiss) { Text(cancelLabel) }
            }
        },
    )
}

/**
 * 纯数字输入弹窗（跳到本页第 N 行）。
 *
 * 与 [GotoDialog] 分开：那边文案与「总页数」绑在一起，这里要的是本页行号范围。
 */
@Composable
internal fun NumberInputDialog(
    title: String,
    hint: String,
    okLabel: String,
    cancelLabel: String,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    ReaderInputDialog(
        title = title,
        label = "$title，$hint",
        value = input,
        onValueChange = { input = it },
        okLabel = okLabel,
        cancelLabel = cancelLabel,
        onConfirm = { input.toIntOrNull()?.let(onConfirm) },
        onDismiss = onDismiss,
        keyboardType = KeyboardType.Number,
    )
}

/**
 * 文本输入弹窗（跳到第几章）。
 *
 * 用 label 而不是 placeholder：读屏在输入框里就能听到「跳到第几章」和输入提示；
 * 用户可能输入阿拉伯数字、中文数字或罗马数字，所以这里只回传字符串，
 * 具体解析交给纯 JVM 的 ReaderChapterNumbers。
 */
@Composable
internal fun TextInputDialog(
    title: String,
    hint: String,
    okLabel: String,
    cancelLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    ReaderInputDialog(
        title = title,
        label = "$title，$hint",
        value = input,
        onValueChange = { input = it },
        okLabel = okLabel,
        cancelLabel = cancelLabel,
        onConfirm = { onConfirm(input) },
        onDismiss = onDismiss,
    )
}

/**
 * 单一点击入口的按钮：点击前进/后退，长按逐行。
 *
 * 不用 OutlinedButton 再套 combinedClickable——那样一次点按会从两条路径各走一次，
 * 翻页变成一次跳两页（真机上就像「翻页不对劲」）。这里 enabled 也交给
 * combinedClickable，禁用时 TalkBack 与长按一起失效，语义与视觉一致。
 */
@Composable
private fun ReaderButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderColor = if (enabled) MaterialTheme.colorScheme.outline
    else MaterialTheme.colorScheme.outlineVariant
    val textColor = if (enabled) MaterialTheme.colorScheme.onSurface
    else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
            .combinedClickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = textColor, style = MaterialTheme.typography.labelLarge)
    }
}
