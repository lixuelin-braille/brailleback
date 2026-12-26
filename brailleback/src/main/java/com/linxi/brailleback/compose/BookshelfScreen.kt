/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 盲文书架的 Compose 实现。
 *
 * 这屏对读屏用户的核心不是「长什么样」，而是「一本书念什么」：
 * 条目必须把书名、格式、上次打开时间合成一条朗读（旧实现靠 contentDescription）。
 * 「清空书架」按用户要求已去掉：一次抹掉全部记录不可逆。
 *
 * 2026-12-12：加「批量导出」。选中模式刻意做成分离的一层状态：
 * 选中时点条目是勾选/取消，不是打开书——批量期间误点一下就把用户踢进阅读器，
 * 后面勾的全丢；长按在选中模式下也只切换勾选。
 *
 * 2026-12-12 同日：长按条目曾改成「进多选并选上这一本」（用户要求），
 * 原来的单本菜单（打开/重命名/重识别/删除）挪到多选工具栏的「更多操作」。
 * 2026-12-26：改回像手机文件管理器那样，长按书目直接在该条目旁弹出操作卡片；
 * 打开/重命名/删除排在上方三个快捷项，重新识别/取消列在下面。
 * 批量导出仍从「批量导出」按钮进入多选。
 */

package com.linxi.brailleback.compose

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.linxi.brailleback.bookshelf.BookKind
import com.linxi.brailleback.bookshelf.BookInfo

/**
 * 一本书在列表里的展示数据。
 *
 * 2026-12-13 起，卡片上每个字都来自 [book]（`BookInfo`）一张表：
 * [name] 是归一后的书名，[meta] 是「类型 · 进度 · 时间」的视觉副行，
 * [description] 是读屏念的那一条，顺序固定「书名 → 类型 → 进度 → 时间」。
 * Screen 只负责显示，不再自己判断类型或拼时间——那些口径只有 Controller 一处。
 */
internal data class BookshelfEntry(
    val uri: String,
    val name: String,
    val description: String,
    /** 视觉副行：类型标签 · 进度 · 时间；空串表示没有可显示的第二行。 */
    val meta: String = "",
    val info: BookInfo? = null,
)

/**
 * 批量导出相关文案。
 *
 * 单独一组而不是平铺进 [BookshelfLabels]：那一组已经贴着 detekt 的构造参数上限，
 * 再往里塞八条批量文案只会逼着以后把两者一起拆开。
 */
internal data class BatchLabels(
    val enter: String,
    val selectAll: String,
    val start: String,
    val exit: String,
    /** 「已选 %1$d 本」：标题栏念的总数。 */
    val titleTemplate: String,
    val selected: String,
    val unselected: String,
    val formatTitle: String,
    /** 格式项一行念完：「名称 + 一句干什么」，分隔符由资源给。 */
    val formatItem: String,
    /** 多选里的「更多操作」入口。 */
    val more: String,
    val empty: String,
)

/** 一次性收集好的文案，让 Screen 不依赖 Context。 */
internal data class BookshelfLabels(
    val title: String,
    val importBook: String,
    /** 导入按钮的朗读文案：顺带告诉用户能一次选多本。 */
    val importHint: String,
    val empty: String,
    val open: String,
    val rename: String,
    val reocr: String,
    val delete: String,
    val confirm: String,
    val cancel: String,
    val batch: BatchLabels,
)

/** 一个筛选项：kind 为 null 是「全部」，label 已带本数（「全部 12 本」「乐谱 3 本」）。 */
internal data class FilterOption(val kind: BookKind?, val label: String)

/** 当前要弹的对话框；null 表示没有。状态放在 Activity，因为文案要现算。 */
internal sealed interface BookshelfDialog {
    /** 单本菜单：打开 / 重命名 / 重新识别 / 删除。长按书目时贴在该条目旁弹出；批量工具栏的更多操作仍用居中对话框。 */
    data class Menu(
        val entry: BookshelfEntry,
        val title: String,
        val anchored: Boolean = true,
        val anchorIndex: Int = -1,
    ) : BookshelfDialog

    data class DeleteConfirm(val uri: String, val title: String, val message: String) : BookshelfDialog

    data class Rename(val uri: String, val initialName: String) : BookshelfDialog

    /** 批量导出的格式选择：labels 与 descriptions 一一对应，序号即格式下标。 */
    data class BatchFormat(
        val labels: List<String>,
        val descriptions: List<String>,
    ) : BookshelfDialog

    /** 类型筛选：五项（全部 + 四类），每项文案已带本数。 */
    data class Filter(val title: String, val options: List<FilterOption>) : BookshelfDialog
}

/** 屏幕要回调给 Activity 的动作。收进接口是刻意的：11 个 lambda 参数会撞 detekt 的参数上限，
 *  而且这些动作都作用在同一份书架状态上，本来就是一组的。 */
internal interface BookshelfActions {
    fun onImport()
    fun onOpen(entry: BookshelfEntry)

    /** 长按条目：像文件管理器一样，在该条目旁弹出单本操作菜单。 */
    fun onShowBookMenu(entry: BookshelfEntry)
    fun onDismissDialog()
    fun onMenuOpen(entry: BookshelfEntry)
    fun onMenuRename(entry: BookshelfEntry)
    fun onMenuReocr(entry: BookshelfEntry)
    fun onMenuDelete(entry: BookshelfEntry)
    fun onConfirmDelete()
    fun onConfirmRename(newName: String)
    fun onBatchEnter()
    fun onBatchToggle(entry: BookshelfEntry)
    fun onBatchSelectAll()

    /** 多选里的「更多操作」：只对唯一选中那本开放重命名/重识别/删除。 */
    fun onBatchMore()
    fun onBatchStart()
    fun onBatchExit()
    fun onBatchFormatPicked(index: Int)

    /** 打开类型筛选（单一入口，对话框里给五项带本数的选项）。 */
    fun onFilterOpen()

    /** 选中某一项：null = 全部。 */
    fun onFilterPick(kind: BookKind?)
}

/**
 * 筛选入口的三个值打成一包：按钮上「筛选：乐谱」、空态「没有乐谱」、以及每切换一次 +1
 * 的代数（用来把焦点送回列表第一本）。合起来传是为了别把主屏参数表撑爆。
 */
internal data class ShelfFilterUi(
    val label: String = "",
    val emptyText: String = "",
    val generation: Int = 0,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookshelfScreen(
    labels: BookshelfLabels,
    entries: List<BookshelfEntry>,
    dialog: BookshelfDialog?,
    actions: BookshelfActions,
    selecting: Boolean = false,
    selected: Set<String> = emptySet(),
    filter: ShelfFilterUi = ShelfFilterUi(),
) {
    val listState = rememberLazyListState()
    val firstFocus = remember { FocusRequester() }
    // 换筛选后回到列表顶部并把焦点交给第一本：读屏用户不用自己摸回列表头，
    // 一进来就听到「第一本是谁」。为空时列表里只有那一句「没有乐谱」，也在这里被念到。
    LaunchedEffect(filter.generation) {
        if (filter.generation == 0) return@LaunchedEffect
        listState.scrollToItem(0)
        withFrameNanos { }
        runCatching { firstFocus.requestFocus() }
    }
    Scaffold(
        topBar = {
            // 「清空书架」按钮已按用户要求去掉：一次抹掉全部记录不可逆，
            // 逐本删除（长按进多选 → 更多操作）足够用，也避免误触。
            val title = if (selecting) {
                labels.batch.titleTemplate.format(selected.size)
            } else {
                labels.title
            }
            TopAppBar(
                title = { Text(title, maxLines = 1) },
                actions = {
                    // 筛选只有这一个入口：按钮自带当前值（「筛选：乐谱」），
                    // 读屏用户听到入口就知道现在筛的是什么，不用先猜。
                    TextButton(
                        onClick = actions::onFilterOpen,
                        modifier = Modifier.semantics {
                            contentDescription = filter.label.ifEmpty { labels.title }
                        },
                    ) {
                        Text(filter.label, maxLines = 1)
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            state = listState,
            contentPadding = padding,
        ) {
            shelfItems(
                labels = labels,
                entries = entries,
                selecting = selecting,
                selected = selected,
                actions = actions,
                emptyText = filter.emptyText.ifEmpty { labels.empty },
                firstFocus = firstFocus,
                menuIndex = (dialog as? BookshelfDialog.Menu)
                    ?.takeIf { it.anchored }
                    ?.anchorIndex,
            )
        }
    }

    ShelfDialogs(labels, dialog, actions)
}

/**
 * 列表内容：空态、操作按钮、书目条目。
 *
 * 单独提出来只为一件事：主函数里再套一层 when(dialog) 就会撞 100 行上限，
 * 而长函数正是那种「下一处改动必出错」的地方。
 */
private fun LazyListScope.shelfItems(
    labels: BookshelfLabels,
    entries: List<BookshelfEntry>,
    selecting: Boolean,
    selected: Set<String>,
    actions: BookshelfActions,
    emptyText: String,
    firstFocus: FocusRequester,
    menuIndex: Int?,
) {
    if (entries.isEmpty()) {
        item(key = "empty") {
            // 筛了某一类却一本都没有：念「没有乐谱」，不是默认的「书架是空的」。
            Text(
                text = emptyText,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 24.dp)
                    .semantics { contentDescription = emptyText },
            )
        }
    }
    if (selecting) {
        item(key = "batch-all") {
            OutlinedButton(
                onClick = actions::onBatchSelectAll,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(labels.batch.selectAll)
            }
        }
        item(key = "batch-start") {
            Button(
                onClick = actions::onBatchStart,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Text(labels.batch.start.format(selected.size))
            }
        }
        // 「更多操作」常驻，不按选中数显隐：读屏用户靠位置记忆找按钮，
        // 选第二本时按钮突然消失比点进去听到「只选一本」更难受。
        item(key = "batch-more") {
            OutlinedButton(
                onClick = actions::onBatchMore,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Text(labels.batch.more)
            }
        }
        item(key = "batch-exit") {
            OutlinedButton(
                onClick = actions::onBatchExit,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Text(labels.batch.exit)
            }
        }
    } else {
        item(key = "import") {
            Button(
                onClick = actions::onImport,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .semantics { contentDescription = labels.importHint },
            ) {
                Text(labels.importBook)
            }
        }
        item(key = "batch-enter") {
            OutlinedButton(
                onClick = actions::onBatchEnter,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Text(labels.batch.enter)
            }
        }
    }
    // key 里带下标：同一本书可能被导入两次（同一 URI 出现两行），
    // 只用 URI 作 key 会撞车，Compose 对重复 key 直接抛异常崩屏。
    itemsIndexed(entries, key = { index, entry -> "book:$index:${entry.uri}" }) { index, entry ->
        BookRow(
            entry = entry,
            selecting = selecting,
            checked = entry.uri in selected,
            selectedLabel = labels.batch.selected,
            unselectedLabel = labels.batch.unselected,
            focusRequester = if (index == 0) firstFocus else null,
            menuOpen = !selecting && menuIndex == index,
            labels = labels,
            actions = actions,
            onClick = {
                if (selecting) actions.onBatchToggle(entry) else actions.onOpen(entry)
            },
            onLongClick = {
                // 多选模式下长按仍切换勾选；平时长按在该书目旁弹出操作卡片。
                if (selecting) actions.onBatchToggle(entry) else actions.onShowBookMenu(entry)
            },
        )
    }
}

@Composable
private fun ShelfDialogs(
    labels: BookshelfLabels,
    dialog: BookshelfDialog?,
    actions: BookshelfActions,
) {
    when (dialog) {
        is BookshelfDialog.Menu -> if (!dialog.anchored) AlertDialog(
            onDismissRequest = actions::onDismissDialog,
            title = { Text(dialog.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { actions.onMenuOpen(dialog.entry) }) { Text(labels.open) }
                    TextButton(onClick = { actions.onMenuRename(dialog.entry) }) { Text(labels.rename) }
                    // 认错字、换引擎档、图片拍糊了：清缓存重认一次，不用删了重导入。
                    TextButton(onClick = { actions.onMenuReocr(dialog.entry) }) { Text(labels.reocr) }
                    TextButton(onClick = { actions.onMenuDelete(dialog.entry) }) { Text(labels.delete) }
                }
            },
            // 菜单项已在正文里，确认/取消按钮不再重复，只留一个「取消」出口。
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = actions::onDismissDialog) { Text(labels.cancel) }
            },
        )

        is BookshelfDialog.DeleteConfirm -> AlertDialog(
            onDismissRequest = actions::onDismissDialog,
            title = { Text(dialog.title) },
            text = { Text(dialog.message) },
            confirmButton = { TextButton(onClick = actions::onConfirmDelete) { Text(labels.confirm) } },
            dismissButton = { TextButton(onClick = actions::onDismissDialog) { Text(labels.cancel) } },
        )

        is BookshelfDialog.Rename -> {
            var name by remember(dialog.uri) { mutableStateOf(dialog.initialName) }
            AlertDialog(
                onDismissRequest = actions::onDismissDialog,
                title = { Text(labels.rename) },
                text = {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        singleLine = true,
                        label = { Text(labels.rename) },
                    )
                },
                confirmButton = { TextButton(onClick = { actions.onConfirmRename(name) }) { Text(labels.confirm) } },
                dismissButton = { TextButton(onClick = actions::onDismissDialog) { Text(labels.cancel) } },
            )
        }

        is BookshelfDialog.BatchFormat -> AlertDialog(
            onDismissRequest = actions::onDismissDialog,
            title = { Text(labels.batch.formatTitle) },
            text = {
                // 格式列表就用菜单式的文字按钮，不用单选控件：读屏念「第几项、共几项」
                // 靠列表本身，单选控件在这里只是多一层要摸。
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    dialog.labels.forEachIndexed { index, label ->
                        TextButton(onClick = { actions.onBatchFormatPicked(index) }) {
                            Text(labels.batch.formatItem.format(label, dialog.descriptions.getOrElse(index) { "" }))
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = actions::onDismissDialog) { Text(labels.cancel) }
            },
        )

        is BookshelfDialog.Filter -> AlertDialog(
            onDismissRequest = actions::onDismissDialog,
            title = { Text(dialog.title) },
            text = {
                // 五项做成竖排文字按钮：读屏会念「全部 12 本」「乐谱 3 本」，
                // 本数就在选项里，用户不必先切一遍才知道那一类有没有书。
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    dialog.options.forEach { option ->
                        TextButton(onClick = { actions.onFilterPick(option.kind) }) {
                            Text(option.label)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = actions::onDismissDialog) { Text(labels.cancel) }
            },
        )

        null -> Unit
    }
}

/**
 * 条目：整行可点、可长按。
 *
 * 视觉两行：书名 + 副行（类型 · 进度 · 时间）；读屏只念 [BookshelfEntry.description]
 * 一条，顺序固定「书名 → 类型 → 进度 → 时间」——盲人用户不靠图标，
 * 进度必须进朗读文案，不能只挂在视觉元素上。
 *
 * 选中模式下额外的「已选 / 未选」放在 stateDescription：读屏念完条目信息会补一句状态，
 * 而不是把状态拼进书名里（那会让用户以为书名改了）。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookRow(
    entry: BookshelfEntry,
    selecting: Boolean,
    checked: Boolean,
    selectedLabel: String,
    unselectedLabel: String,
    menuOpen: Boolean,
    labels: BookshelfLabels,
    actions: BookshelfActions,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    focusRequester: FocusRequester? = null,
) {
    Box(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .then(
                    // 第一行挂焦点请求器：切换筛选后把无障碍/键盘焦点直接放到这一行，
                    // 读屏随即念出「书名，类型，进度，时间」，不用用户自己摸回列表头。
                    if (focusRequester != null) {
                        Modifier.focusRequester(focusRequester).focusable()
                    } else {
                        Modifier
                    },
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = entry.description
                    if (selecting) stateDescription = if (checked) selectedLabel else unselectedLabel
                }
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.bodyLarge,
            )
            if (entry.meta.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = entry.meta,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // 和手机文件管理器一致：长按哪本书，就在那本书旁边弹出操作卡片，不再把焦点/按钮放到列表顶部。
        if (menuOpen) {
            DropdownMenu(
                expanded = true,
                onDismissRequest = actions::onDismissDialog,
                modifier = Modifier.width(260.dp),
                offset = DpOffset(12.dp, 0.dp),
            ) {
                BookActionMenu(entry, labels, actions)
            }
        }
    }
}

/** 文件管理器式长按卡片：上面三个带图标的快捷项，下面两行文字操作。 */
@Composable
private fun BookActionMenu(
    entry: BookshelfEntry,
    labels: BookshelfLabels,
    actions: BookshelfActions,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            BookMenuQuickAction(Icons.Filled.PlayArrow, labels.open) {
                actions.onMenuOpen(entry)
            }
            BookMenuQuickAction(Icons.Filled.Edit, labels.rename) {
                actions.onMenuRename(entry)
            }
            BookMenuQuickAction(Icons.Filled.Delete, labels.delete, destructive = true) {
                actions.onMenuDelete(entry)
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 8.dp))
        BookMenuListAction(Icons.Filled.Refresh, labels.reocr) {
            actions.onMenuReocr(entry)
        }
        BookMenuListAction(Icons.Filled.Close, labels.cancel) {
            actions.onDismissDialog()
        }
    }
}

@Composable
private fun RowScope.BookMenuQuickAction(
    icon: ImageVector,
    label: String,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Column(
        modifier = Modifier
            .weight(1f)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = label }
            .padding(horizontal = 2.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = color,
            maxLines = 1,
        )
    }
}

@Composable
private fun BookMenuListAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val color = MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = label }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = color,
        )
    }
}
