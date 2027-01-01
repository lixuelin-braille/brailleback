/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器 Compose 界面。状态与动作全部由 BrailleReaderActivity 持有，本文件只渲染：
 * 文本区 → 页码行 → 第一行四键（打开/上一页/下一页/发送点显）→
 * 第二行三键 + 导出（目录/书签/跳页/导出为盲文）→ 底部提示行。
 *
 * 焦点顺序即布局顺序；整行合并语义，不拆成多个可聚焦节点。
 */

package com.linxi.brailleback.compose

import com.linxi.brailleback.ReaderSegment
import com.linxi.brailleback.TocTreeRow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import android.net.Uri
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** 阅读器界面静态文案（取自资源，Screen 不碰 Context）。 */
internal data class ReaderLabels(
    val prev: String,
    val next: String,
    val toc: String,
    val bookmark: String,
    /** 底部「查找」：明眼书按汉字找，盲文书按点位串找。 */
    val find: String,
    val goto: String,
    val export: String,
    /** 「翻译」菜单入口：重新翻译 / 停止翻译 / 清除缓存。 */
    val translate: String,
    /** 「更多」菜单入口：翻译、字号、导出都收在里面。 */
    val more: String,
    val fontSize: String,
    val ok: String,
    val cancel: String,
    val delete: String,
    val clearAll: String,
    /** 行进度文案（当前行, 总行数）：滑块改成页码后，只留给「跳到本页第 N 行」这类入口用。 */
    val pageLine: (Int, Int) -> String,
    /** 页码滑块文案（当前页, 总页数），照系统桌面翻页提示：「第 N 页 共 M 页」。 */
    val pageScrubber: (Int, Int) -> String,
    /** 页码滑块的双击动作文案（也是 TalkBack 的动作名）。 */
    val pageScrubberAction: String,
    /** 行进度条的双击动作文案（也是 TalkBack 的动作名）。 */
    val pageLineAction: String,
    /** 正文列表末尾那一行的翻页文案（「下一页」）。 */
    val nextPage: String = "下一页",
    /** 书内查找结果里的「上一处 / 下一处」。 */
    val findPrev: String = "上一处",
    val findNext: String = "下一处",
    /** 目录里的「跳到第几章」按钮。 */
    val tocJump: String = "跳到第几章",
)

/** 阅读器界面状态：正文与按钮使能位由 Activity 的 updateUiState 汇总后喂进来。 */
internal data class ReaderUiState(
    val readerText: String = "",
    val focusSegments: List<ReaderSegment> = emptyList(),
    /** 汉字原文/翻译回显：每段开头补两格空白（点显器由 BrailleBack 翻译这段文字时也带上）。 */
    val indentParagraphs: Boolean = false,
    val fontSizeSp: Int = 18,
    /** 有没有可读内容。没有时不摆一排停用按钮，只留提示与字号。 */
    val hasContent: Boolean = false,
    val tocEnabled: Boolean = false,
    val bookmarkEnabled: Boolean = false,
    /** 「更多」按钮：有正文才摆出来。 */
    val moreEnabled: Boolean = false,
    /** 常驻状态条：加载中 / 当前按原文 / 翻译中 / 部分失败；空串表示不显示。 */
    val statusText: String = "",
)

/**
 * 滚动相关状态：页号/行号/计数/回顶令牌。
 *
 * 与正文、按钮状态分开持有：滚屏时只推这一份，正文列表与按钮区不跟着整份重组。
 */
internal data class ReaderScrollState(
    val pageInfo: String = "",
    /** 本页行进度：当前第几行（0 基）、本页共几行，供进度条与「跳到第 N 行」使用。 */
    val lineIndex: Int = 0,
    val lineCount: Int = 1,
    /** 当前第几页（0 基）与全书共几页：滑块按「第 N 页 共 M 页」朗读。 */
    val pageIndex: Int = 0,
    val pageCount: Int = 1,
    /**
     * 显式换页/跳行的计数器：一变就让正文列表回到顶部。
     *
     * 滚屏时页号是跟着滚动走的，列表位置不能被动；只有用户自己按滑块/跳页/换字号
     * 明确换了位置，才需要回顶。
     */
    val scrollToken: Int = 0,
)

/** 阅读器弹窗：目录 / 书签 / 删书签 / 跳页 / 导出格式。 */
internal sealed interface ReaderDialog {
    /**
     * 平铺目录（无卷或按页分组）。
     *
     * [focusIndex] 是打开目录时要落在哪一条上（-1 = 不指定，从头开始）；
     * 当前章节 / 当前页组会带「（当前）」后缀，读屏一进来就落在这里。
     */
    data class Toc(
        val title: String,
        val labels: List<String>,
        val targets: List<Int>,
        val focusIndex: Int = -1,
    ) : ReaderDialog

    /**
     * 卷目录（两级目录的第一级）：[labels] 每条是「第 2 卷 落难江湖，共 8 章」，
     * [groupIndexes] 与 [labels] 同序，值是这一条在活动里存的分组表的下标。
     *
     * [focusIndex] 是从章列表返回时要落在哪一条上（-1 = 不指定，从头开始）。
     */
    data class TocVolumes(
        val title: String,
        val labels: List<String>,
        val groupIndexes: List<Int>,
        val focusIndex: Int = -1,
    ) : ReaderDialog

    /**
     * 可折叠目录：篇标题默认折叠，双击展开 / 折叠，双击小标题跳正文。
     * [expandedGroups] 记录当前展开的篇；[rows] 是当前实际显示的扁平行。
     */
    data class TocTree(
        val title: String,
        val rows: List<TocTreeRow>,
        val expandedGroups: Set<Int> = emptySet(),
        val focusIndex: Int = -1,
    ) : ReaderDialog

    /**
     * 某一卷的章列表（第二级）。
     *
     * [labels] 第一条固定是「返回卷目录」，其余是章；[targets] 与 [labels] 一一对应，
     * 返回那一条占位用 [TOC_BACK]。带上 [volumeIndex]，返回时才知道该落到哪一个卷上。
     */
    data class TocChapters(
        val title: String,
        val labels: List<String>,
        val targets: List<Int>,
        val volumeIndex: Int,
        val focusIndex: Int = -1,
    ) : ReaderDialog

    /**
     * 大目录分块（几千章网文的第一级）：[labels] 每条是「第1-200章」，
     * [groupIndexes] 与 [labels] 同序，值是这一块在活动里存的块表的下标。
     * [volumeIndex] >= 0 表示这是某一卷下的分块，第一行固定「返回卷目录」；
     * -1 表示全书没有卷，直接按块分组。
     */
    data class TocBlocks(
        val title: String,
        val labels: List<String>,
        val groupIndexes: List<Int>,
        val focusIndex: Int = -1,
        val volumeIndex: Int = -1,
    ) : ReaderDialog

    /** 跳到第几章：文本输入，支持阿拉伯数字、中文数字和罗马数字。 */
    data class TocJump(val title: String, val hint: String) : ReaderDialog

    data class Bookmarks(
        val title: String,
        val labels: List<String>,
        val offsets: List<Int>,
        val notes: List<String> = emptyList(),
    ) : ReaderDialog
    /** 点中一条书签后的操作菜单：改备注 / 跳转 / 删除。 */
    data class BookmarkActions(
        val title: String,
        val labels: List<String>,
        val offset: Int,
        val note: String,
    ) : ReaderDialog
    /** 书签备注输入：新增时 [initial] 为空，编辑时带原备注。 */
    data class BookmarkNote(
        val title: String,
        val hint: String,
        val offset: Int,
        val initial: String = "",
    ) : ReaderDialog
    data class DeleteBookmark(
        val title: String,
        val labels: List<String>,
        val offsets: List<Int>,
    ) : ReaderDialog
    /** 清空全部书签的二次确认：确认后才真正清空，取消什么都不做。 */
    data class ClearAllBookmarks(
        val title: String,
        val message: String,
        val confirmLabel: String,
        val cancelLabel: String,
    ) : ReaderDialog
    /** 打开/识别失败兜底：说明原因，给「重试 / 返回书架」两条路。 */
    data class OpenFailed(
        val title: String,
        val message: String,
        val retryLabel: String,
        val backLabel: String,
    ) : ReaderDialog
    /** 跳页：范围内校验由弹窗做，[invalidMessage] 在输错/越界时显示并播报。 */
    data class Goto(
        val title: String,
        val hint: String,
        val max: Int,
        val invalidMessage: String,
    ) : ReaderDialog
    /** 跳到本页第 N 行：标题 + 可输入范围提示 + 上限与错误文案。 */
    data class PageLine(
        val title: String,
        val hint: String,
        val max: Int,
        val invalidMessage: String,
    ) : ReaderDialog
    /** 后台任务进行中的占位弹窗（如目录识别）；不可选项，只有取消/返回。 */
    data class Loading(val title: String, val message: String) : ReaderDialog
    /** 内嵌图文档逐张 OCR：显示当前识别进度，提供「取消」按钮停止后续图片。 */
    data class OcrProgress(
        val title: String,
        val message: String,
        val cancelLabel: String,
    ) : ReaderDialog
    /** 导出主弹窗：开始导出 / 格式 / 方数 / 设置页，顶部一句「方数从哪来」。 */
    data class ExportFormat(
        val title: String,
        val labels: List<String>,
        val descriptions: List<String>,
        val hint: String,
    ) : ReaderDialog
    /** 导出格式选择：六种格式，每条带用途说明；当前项标签已带「（当前）」。 */
    data class ExportFormatChoices(
        val title: String,
        val labels: List<String>,
        val descriptions: List<String>,
    ) : ReaderDialog
    /** 导出版面方数选择：跟随点显 / 固定档 / 自定义…；当前项标签已带「（当前）」。 */
    data class ExportCells(
        val title: String,
        val labels: List<String>,
        val descriptions: List<String>,
    ) : ReaderDialog
    /**
     * 导出自定义版面：每行方数 16–40、每页行数 1–60，预填当前有效值。
     * 校验失败内联报错且不关窗；取消回到导出主弹窗。
     */
    data class ExportCustomGeometry(
        val title: String,
        val cellsHint: String,
        val linesHint: String,
        val initialCells: String,
        val initialLines: String,
        val cellsInvalid: String,
        val linesInvalid: String,
    ) : ReaderDialog
    /**
     * 导出进度：确定进度给 [progress]（0..1），null 表示不确定进度。
     * 取消按钮触发后 [cancelEnabled] 变 false 并切到「正在取消…」，防止重复触发。
     */
    data class ExportProgress(
        val title: String,
        val message: String,
        val cancelLabel: String,
        val progress: Float? = null,
        val cancelEnabled: Boolean = true,
    ) : ReaderDialog
    /**
     * 导出完成卡：把结果、所在文件夹和「打开所在目录」一起摆在屏上，
     * 不再只弹一句转瞬即逝的 Toast。folderUri 为 null 时只展示位置不摆打开按钮。
     */
    data class ExportDone(
        val title: String,
        val message: String,
        val folderUri: Uri?,
        val openFolderLabel: String,
        val closeLabel: String,
    ) : ReaderDialog
    data class FontSize(val title: String, val labels: List<String>) : ReaderDialog
    /** 翻译菜单：标题、条目、每条的说明、以及每条对应的动作。 */
    data class Translate(
        val title: String,
        val labels: List<String>,
        val descriptions: List<String>,
        val actions: List<TranslateAction>,
    ) : ReaderDialog
    /** 「更多」菜单：标题、条目、说明与对应动作。 */
    data class More(
        val title: String,
        val labels: List<String>,
        val descriptions: List<String>,
        val actions: List<MoreAction>,
    ) : ReaderDialog
    /** 导出体检清单：只读，每行一句话，底部只有一个关闭键。 */
    data class AuditReport(
        val title: String,
        val labels: List<String>,
        val closeLabel: String,
    ) : ReaderDialog

    companion object {
        /** 章列表里「返回卷目录」那一条的占位目标：不是流偏移，选中时回上一级。 */
        const val TOC_BACK = -1
    }

    /**
     * 书内查找输入框：标题 + 输入框的 label（也会被读屏念出来）。
     * [text] 由外部持有，这样点显器自带键盘敲进来的点位也能追加到同一个框里；
     * [dots] = true 表示这次是在盲文流里按点位串找（不是按汉字找）。
     */
    data class FindInput(
        val title: String,
        val hint: String,
        val text: String = "",
        val dots: Boolean = false,
    ) : ReaderDialog
    /**
     * 书内查找结果：每条已经拼好「第 N 处，共 M 处，章节，上下文」，
     * [offsets] 是与 [labels] 等长的阅读流偏移（-1 表示这一处还没翻译到），
     * [current] 是「上一处 / 下一处」当前所在序号。
     */
    data class FindHits(
        val title: String,
        val labels: List<String>,
        val offsets: List<Int>,
        val current: Int = 0,
    ) : ReaderDialog

    /** 外部应用打开、尚未入架的书：退出前询问是否保存到书架。 */
    data class OpenWithSave(
        val title: String,
        val message: String,
        val saveLabel: String,
        val cancelLabel: String,
    ) : ReaderDialog
}

/** 翻译菜单里的动作。条目按当前状态动态生成，序号与这里一一对应。 */
internal enum class TranslateAction { RETRY, STOP, CLEAR_CACHE }

/** 「更多」菜单里的动作：翻译、摘录导出、书签、字号、排版、导出。 */
internal enum class MoreAction { TRANSLATE, EXCERPT, BOOKMARKS, FONT, LAYOUT, EXPORT }

@Composable
internal fun BrailleReaderScreen(
    uiState: ReaderUiState,
    scrollState: ReaderScrollState,
    labels: ReaderLabels,
    dialog: ReaderDialog?,
    scroll: ReaderScrollActions = ReaderScrollActions(),
    actions: ReaderActionBundle = ReaderActionBundle(),
) {
    // 整个阅读页套一层固定浅色主题。此前这里没有任何主题包装，正文取到的是 Compose
    // 默认浅色方案里的黑色，而窗口底色是深色 DeviceDefault，渲染结果是「深底黑字」，
    // 对比度约 1.04:1 —— 视觉通道等于没有。主题只能在全应用一处定义（见 BrailleTheme）。
    BrailleTheme {
        // 正文底色自己画满：阅读页不套 Scaffold，窗口底色不能透上来。
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 16.dp, vertical = 8.dp)
                // 底部提示行会被系统导航栏压住，按导航栏高度让开。
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (uiState.statusText.isNotBlank()) {
                Text(
                    text = uiState.statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            ReaderBodyList(
                modifier = Modifier.weight(1f),
                uiState = uiState,
                scrollState = scrollState,
                onTextMetrics = scroll.onTextMetrics,
                onTopSegment = scroll.onTopSegment,
                onNeedMoreSegments = scroll.onNeedMoreSegments,
            )

            if (uiState.hasContent) {
                ReaderScrubbers(uiState, scrollState, labels, scroll)
                ReaderMenuRow(uiState, labels, actions.menu)
            }

            // 翻页与逐行的手势已经在滑块和硬件键上，底部不再摆一行说明文字，
            // 把纵向空间留给正文。
        }

        ReaderDialogHost(dialog, labels, actions, scroll)
    }
}

/**
 * 两个滑块：上面管页（整本书跨页），下面管本页的行（页内逐行切换）。
 *
 * 每一块都是自绘的部件、各占一个无障碍节点。为什么不用 M3 Slider：
 * 它自带 RangeInfo 语义，与外面声明的描述会各自变成一个节点，读屏念两遍。
 * 所以自己画滑轨，语义各声明一次，子节点为零。
 * 段号小字已去掉：正文区已经够高，底部不再摆只给眼睛看的提示。
 */
@Composable
private fun ReaderScrubbers(
    uiState: ReaderUiState,
    scrollState: ReaderScrollState,
    labels: ReaderLabels,
    scroll: ReaderScrollActions,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ScrubberBar(
            description = labels.pageScrubber(scrollState.pageIndex + 1, scrollState.pageCount),
            index = scrollState.pageIndex,
            count = scrollState.pageCount,
            actionLabel = labels.pageScrubberAction,
            fontSizeSp = uiState.fontSizeSp,
            onSeek = scroll.page.onSeek,
            onEdit = scroll.page.onEdit,
        )
        ScrubberBar(
            description = labels.pageLine(scrollState.lineIndex + 1, scrollState.lineCount),
            index = scrollState.lineIndex,
            count = scrollState.lineCount,
            actionLabel = labels.pageLineAction,
            fontSizeSp = uiState.fontSizeSp,
            onSeek = scroll.line.onSeek,
            onEdit = scroll.line.onEdit,
            overflowEnabled = true,
            onOverflow = scroll.line.onOverflow,
        )
    }
}

/**
 * 第一行：目录 / 查找 / 书签 / 更多。
 *
 * 翻页与逐行都改成滑块了，「上一页 / 下一页」按钮不再需要；
 * 「跳页」按钮也去掉了：页码滑块双击就是「跳到第几页」。
 * 翻译、字号、导出都收进「更多」：正文上方只留四个入口，
 * 免得一排按钮把正文挤没，读屏滑过按钮区也要多走好几步。
 */
@Composable
private fun ReaderMenuRow(uiState: ReaderUiState, labels: ReaderLabels, menu: ReaderMenuActions) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            onClick = menu.onToc,
            enabled = uiState.tocEnabled,
            modifier = Modifier.weight(1f),
        ) {
            Text(labels.toc)
        }
        OutlinedButton(
            onClick = menu.onFind,
            enabled = uiState.hasContent,
            modifier = Modifier.weight(1f),
        ) {
            Text(labels.find)
        }
        OutlinedButton(
            onClick = menu.onBookmark,
            enabled = uiState.bookmarkEnabled,
            modifier = Modifier.weight(1f),
        ) {
            Text(labels.bookmark)
        }
        OutlinedButton(
            onClick = menu.onMore,
            enabled = uiState.moreEnabled,
            modifier = Modifier.weight(1f),
        ) {
            Text(labels.more)
        }
    }
}

/**
 * 弹窗总入口：只按大类分流，具体挂哪个对话框交给下面几个小分流。
 * 这里刻意不再逐个类型铺开——20 个类型挤在一个 when 里，分支数一涨就过
 * detekt 的复杂度阈值，加一个新弹窗反而更难看清挂在哪。
 */
@Composable
private fun ReaderDialogHost(
    dialog: ReaderDialog?,
    labels: ReaderLabels,
    actions: ReaderActionBundle,
    scroll: ReaderScrollActions,
) {
    when (dialog) {
        null -> Unit
        is ReaderDialog.Toc, is ReaderDialog.TocVolumes,
        is ReaderDialog.TocTree,
        is ReaderDialog.TocBlocks, is ReaderDialog.TocChapters,
        is ReaderDialog.Loading -> TocDialogHost(dialog, labels, actions)
        is ReaderDialog.DeleteBookmark, is ReaderDialog.ClearAllBookmarks,
        is ReaderDialog.Goto,
        is ReaderDialog.PageLine -> PageDialogHost(dialog, labels, actions, scroll)
        is ReaderDialog.OpenFailed -> OpenFailedDialog(
            dialog, actions.dialogs.onRetryOpen, actions.dialogs.onBackToShelf)
        is ReaderDialog.OpenWithSave -> OpenWithSaveDialog(
            dialog, actions.dialogs.onPendingExternalSave, actions.dialogs.onPendingExternalDiscard)
        is ReaderDialog.ExportFormat, is ReaderDialog.ExportFormatChoices,
        is ReaderDialog.ExportCells, is ReaderDialog.ExportCustomGeometry,
        is ReaderDialog.ExportProgress, is ReaderDialog.ExportDone ->
            ExportDialogHost(dialog, labels, actions)
        is ReaderDialog.FontSize, is ReaderDialog.Translate,
        is ReaderDialog.More -> MoreDialogHost(dialog, labels, actions)
        is ReaderDialog.FindInput, is ReaderDialog.FindHits -> FindDialogHost(dialog, labels, actions)
        is ReaderDialog.OcrProgress -> OcrProgressDialog(dialog, actions.dialogs.onOcrCancel)
        // 剩下的种类多、每条都短：跳章、书签列表、书签操作、备注、体检清单。
        // 新增弹窗类型时在这条线上补进来，别往上面加。
        else -> MiscDialogHost(dialog, labels, actions)
    }
}

/** 目录层：平铺 / 卷 / 块 / 章 四层列表长得一模一样，只差标题和条目。 */
@Composable
private fun TocDialogHost(
    dialog: ReaderDialog?,
    labels: ReaderLabels,
    actions: ReaderActionBundle,
) {
    // 目录层：平铺 / 卷 / 块 / 章 四层列表长得一模一样，只差标题和条目；
    // 识别中同样挂在这里显示只读占位，防止盲人以为点击没反应。
    val spec = when (dialog) {
        is ReaderDialog.Toc -> tocSpec(dialog.title, dialog.labels, dialog.focusIndex, labels)
        is ReaderDialog.TocVolumes -> tocSpec(dialog.title, dialog.labels, dialog.focusIndex, labels)
        is ReaderDialog.TocTree -> ListDialogSpec(
            dialog.title,
            dialog.rows.map { it.label },
            labels.cancel,
            stateDescriptions = dialog.rows.map { it.state },
            clickLabels = dialog.rows.map { it.clickLabel },
            focusIndex = dialog.focusIndex,
            confirmLabel = labels.tocJump,
        )
        is ReaderDialog.TocChapters -> tocSpec(dialog.title, dialog.labels, dialog.focusIndex, labels)
        is ReaderDialog.TocBlocks -> tocSpec(dialog.title, dialog.labels, dialog.focusIndex, labels)
        is ReaderDialog.Loading -> {
            ListDialog(
                ListDialogSpec(dialog.title, emptyList(), labels.cancel,
                    hint = dialog.message, rowSelectable = false),
                onPick = {}, onDismiss = actions.dialogs.onDismissDialog)
            return
        }
        else -> return
    }
    ListDialog(
        spec,
        onPick = actions.toc.onTocPick,
        onDismiss = actions.dialogs.onDismissDialog,
        onConfirm = actions.toc.onTocJump,
    )
}

/** 目录列表的统一规格：底部那颗键是「跳到第几章」。 */
private fun tocSpec(
    title: String,
    items: List<String>,
    focusIndex: Int,
    labels: ReaderLabels,
): ListDialogSpec = ListDialogSpec(
    title, items, labels.cancel, focusIndex = focusIndex, confirmLabel = labels.tocJump,
)

/** 跳到别处类：删书签确认、跳页、跳本页某一行。 */
@Composable
private fun PageDialogHost(
    dialog: ReaderDialog?,
    labels: ReaderLabels,
    actions: ReaderActionBundle,
    scroll: ReaderScrollActions,
) {
    val d = actions.dialogs
    when (dialog) {
        is ReaderDialog.DeleteBookmark -> ListDialog(
            ListDialogSpec(dialog.title, dialog.labels, labels.cancel),
            onPick = d.onDeletePick, onDismiss = d.onDismissDialog)
        is ReaderDialog.ClearAllBookmarks -> ListDialog(
            ListDialogSpec(
                dialog.title, listOf(dialog.message), dialog.cancelLabel,
                confirmLabel = dialog.confirmLabel, rowSelectable = false),
            onPick = {}, onConfirm = d.bookmarks.onClearConfirm,
            onDismiss = d.bookmarks.onClearCancel)
        is ReaderDialog.Goto -> GotoDialog(dialog, labels, d.onGotoConfirm, d.onDismissDialog)
        is ReaderDialog.PageLine -> NumberInputDialog(
            title = dialog.title, hint = dialog.hint, max = dialog.max,
            invalidMessage = dialog.invalidMessage,
            okLabel = labels.ok, cancelLabel = labels.cancel,
            onConfirm = scroll.line.onConfirm, onDismiss = d.onDismissDialog)
        else -> Unit
    }
}

/** 导出：当前设置展示 + 「开始导出 / 格式 / 方数 / 回设置页」四条路。 */
@Composable
private fun ExportDialogHost(
    dialog: ReaderDialog?,
    labels: ReaderLabels,
    actions: ReaderActionBundle,
) {
    val d = actions.dialogs
    when (dialog) {
        is ReaderDialog.ExportFormat -> ListDialog(
            ListDialogSpec(dialog.title, dialog.labels, labels.cancel,
                descriptions = dialog.descriptions, hint = dialog.hint),
            onPick = d.onExportPick, onDismiss = d.onDismissDialog)
        is ReaderDialog.ExportFormatChoices -> ListDialog(
            ListDialogSpec(dialog.title, dialog.labels, labels.cancel,
                descriptions = dialog.descriptions),
            onPick = d.onExportFormatPick, onDismiss = d.onExportFormatBack)
        is ReaderDialog.ExportCells -> ExportCellsDialog(
            dialog, labels, d.onExportCellsPick, d.onExportCellsBack)
        is ReaderDialog.ExportCustomGeometry -> CustomGeometryDialog(
            dialog, labels, d.onExportCustomConfirm, d.onExportCustomCancel)
        is ReaderDialog.ExportProgress -> ExportProgressDialog(
            dialog = dialog,
            onCancel = d.onExportCancel,
        )
        is ReaderDialog.ExportDone -> ExportDoneDialog(
            dialog = dialog,
            onRevealFolder = d.onShowExportFolder,
            onDismiss = d.onDismissDialog,
        )
        else -> Unit
    }
}

/** 「更多」那一路：字号、翻译、菜单条目本身。 */
@Composable
private fun MoreDialogHost(
    dialog: ReaderDialog?,
    labels: ReaderLabels,
    actions: ReaderActionBundle,
) {
    val m = actions.more
    val dismiss = actions.dialogs.onDismissDialog
    when (dialog) {
        is ReaderDialog.FontSize -> ListDialog(
            ListDialogSpec(dialog.title, dialog.labels, labels.cancel),
            onPick = m.onFontSizePick, onDismiss = dismiss)
        is ReaderDialog.Translate -> ListDialog(
            ListDialogSpec(dialog.title, dialog.labels, labels.cancel,
                descriptions = dialog.descriptions),
            onPick = m.onTranslatePick, onDismiss = dismiss)
        is ReaderDialog.More -> ListDialog(
            ListDialogSpec(dialog.title, dialog.labels, labels.cancel,
                descriptions = dialog.descriptions),
            onPick = m.onMorePick, onDismiss = dismiss)
        else -> Unit
    }
}

/** 查找：输入框与结果列表。 */
@Composable
private fun FindDialogHost(
    dialog: ReaderDialog?,
    labels: ReaderLabels,
    actions: ReaderActionBundle,
) {
    val f = actions.find
    val dismiss = actions.dialogs.onDismissDialog
    when (dialog) {
        is ReaderDialog.FindInput -> FindInputDialog(
            dialog, labels, f.onFindTextChange, f.onFindConfirm, dismiss)
        is ReaderDialog.FindHits -> FindHitsDialog(
            dialog, labels, f.onFindPick, f.onFindStep, f.onFindGo, f.onFindFocus, dismiss)
        else -> Unit
    }
}

/** 剩下的短弹窗：跳章、书签列表、书签操作、备注、只读体检清单。 */
@Composable
private fun MiscDialogHost(
    dialog: ReaderDialog?,
    labels: ReaderLabels,
    actions: ReaderActionBundle,
) {
    val d = actions.dialogs
    val t = actions.toc
    when (dialog) {
        is ReaderDialog.TocJump -> TextInputDialog(
            title = dialog.title, hint = dialog.hint, okLabel = labels.ok,
            cancelLabel = labels.cancel, onConfirm = t.onTocJumpConfirm,
            onDismiss = t.onTocJumpCancel)
        is ReaderDialog.Bookmarks -> BookmarksDialog(
            dialog, labels, d.bookmarks.onPick, d.bookmarks.onDelete, d.bookmarks.onClear,
            d.onDismissDialog)
        is ReaderDialog.BookmarkActions -> ListDialog(
            ListDialogSpec(dialog.title, dialog.labels, labels.cancel),
            onPick = d.bookmarks.onActionPick, onDismiss = d.onDismissDialog)
        is ReaderDialog.BookmarkNote -> BookmarkNoteDialog(
            dialog, labels,
            onConfirm = { note -> d.bookmarks.onNoteConfirm(dialog.offset, note) },
            onDismiss = d.onDismissDialog)
        // 体检清单只读：行不可点，免得读屏把每行念成按了没反应的按钮。
        is ReaderDialog.AuditReport -> ListDialog(
            ListDialogSpec(dialog.title, dialog.labels, dialog.closeLabel,
                rowSelectable = false),
            onPick = {}, onDismiss = d.onDismissDialog)
        else -> Unit
    }
}
