/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器的动作容器。原先 BrailleReaderScreen 一个函数吃 40 多个回调参数，
 * 逐个照抄容易漏、也读不出「哪一组属于哪一块」。这里按界面分区拆成几个小容器：
 * 页码滑块、行滑块、正文滚动、三个按钮、目录弹窗、书签、其余弹窗、查找。
 *
 * 容器都是不可变的值对象，只做「打包」用，不带任何逻辑。
 */

package com.linxi.brailleback.compose

/** 页码滑块：拖动按页定位，点页码文字弹「跳到第几页」。 */
internal class ReaderPageSeek(
    val onSeek: (Int) -> Unit = {},
    val onEdit: () -> Unit = {},
)

/** 行滑块：拖动按本页行号定位，点行文字弹「跳到本页第 N 行」，到头溢出翻页。 */
internal class ReaderLineSeek(
    val onSeek: (Int) -> Unit = {},
    val onEdit: () -> Unit = {},
    /** 行滑块到头还继续往前：+1 下一页、-1 上一页。 */
    val onOverflow: (Int) -> Unit = {},
    /** 行号数字输入确认（从 1 开始）。 */
    val onConfirm: (Int) -> Unit = {},
)

/** 正文区与两条滑块的动作：滚动定位、段落补页、实测排版尺寸。 */
internal class ReaderScrollActions(
    val page: ReaderPageSeek = ReaderPageSeek(),
    val line: ReaderLineSeek = ReaderLineSeek(),
    /** 正文列表滚到某一项成为「首可见项」：用于滚屏时更新页号。 */
    val onTopSegment: (Int) -> Unit = {},
    /** 快滚到已加载末尾：请求再补一页段落。 */
    val onNeedMoreSegments: () -> Unit = {},
    /** 实测正文区一行几个等宽字符、共几行。 */
    val onTextMetrics: (Int, Int) -> Unit = { _, _ -> },
)

/** 正文上方那排按钮：目录 / 书签 / 查找 / 更多。 */
internal class ReaderMenuActions(
    val onToc: () -> Unit = {},
    val onBookmark: () -> Unit = {},
    val onFind: () -> Unit = {},
    val onMore: () -> Unit = {},
)

/** 目录弹窗：两级目录选条目、底部「跳到第几章」及其确认/取消。 */
internal class ReaderTocActions(
    val onTocPick: (Int) -> Unit = {},
    val onTocJump: () -> Unit = {},
    val onTocJumpConfirm: (String) -> Unit = {},
    val onTocJumpCancel: () -> Unit = {},
)

/** 书签列表与清空：选一条、删一条、删全部；选中后再问改备注/跳转/删除。 */
internal class ReaderBookmarkActions(
    val onPick: (Int) -> Unit = {},
    val onDelete: () -> Unit = {},
    val onClear: () -> Unit = {},
    /** 清空全部书签的二次确认：确认后真正清空。 */
    val onClearConfirm: () -> Unit = {},
    /** 清空确认弹窗取消：什么都不做，只回一句播报。 */
    val onClearCancel: () -> Unit = {},
    /** 三选一菜单：0 改备注、1 跳过去、2 删掉。 */
    val onActionPick: (Int) -> Unit = {},
    /** 备注输入框确认：偏移 + 备注文本。 */
    val onNoteConfirm: (Int, String) -> Unit = { _, _ -> },
)

/**
 * 其余弹窗（删除确认、跳页、导出、字号、翻译、更多、体检清单）。
 *
 * 导出顶层四条：0 开始导出、1 进格式选择、2 进方数选择、3 回设置页；格式与方数列表
 * 选一条直接写设置并回主弹窗，方数选「自定义…」还进双输入弹窗，读写同一个导出设置 store。
 */
@Suppress("LongParameterList") // UI 回调集合，拆包反而让调用方更啰嗦
internal class ReaderDialogActions(
    val bookmarks: ReaderBookmarkActions = ReaderBookmarkActions(),
    val onDeletePick: (Int) -> Unit = {},
    val onGotoConfirm: (Int) -> Unit = {},
    val onExportPick: (Int) -> Unit = {},
    /** 导出格式列表选一条：直接写设置并回导出主弹窗。 */
    val onExportFormatPick: (Int) -> Unit = {},
    /** 格式列表返回导出主弹窗（不关闭整条导出链路）。 */
    val onExportFormatBack: () -> Unit = {},
    /** 导出方数列表选一条：固定档直接写设置，「自定义…」进双输入弹窗。 */
    val onExportCellsPick: (Int) -> Unit = {},
    /** 方数列表返回导出主弹窗（不关闭整条导出链路）。 */
    val onExportCellsBack: () -> Unit = {},
    /** 导出自定义版面确认：同时写每行方数与每页行数（同一 store）。 */
    val onExportCustomConfirm: (Int, Int) -> Unit = { _, _ -> },
    /** 自定义版面取消：返回导出主弹窗。 */
    val onExportCustomCancel: () -> Unit = {},
    /** 导出进行中的「取消导出」按钮：设协作式取消标记并切到正在取消提示。 */
    val onExportCancel: () -> Unit = {},
    /** 完成卡上的「打开所在目录」：传入导出文件父目录的 document uri。 */
    val onShowExportFolder: (android.net.Uri) -> Unit = {},
    /** 打开失败弹窗：重试当前书。 */
    val onRetryOpen: () -> Unit = {},
    /** 打开失败弹窗：放弃本次打开，返回书架。 */
    val onBackToShelf: () -> Unit = {},
    /** 内嵌图 OCR 进度弹窗的取消按钮：停止后续图片识别并关闭弹窗。 */
    val onOcrCancel: () -> Unit = {},
    /** 外部打开的书退出前确认保存：移入长期目录并写书架后退出。 */
    val onPendingExternalSave: () -> Unit = {},
    /** 外部打开的书退出前取消保存：删掉暂存副本、不进书架并退出。 */
    val onPendingExternalDiscard: () -> Unit = {},
    val onDismissDialog: () -> Unit = {},
)

/** 查找本身：输入确认、点结果、上一处/下一处。 */
internal class ReaderFindActions(
    val onFindConfirm: (String) -> Unit = {},
    val onFindPick: (Int) -> Unit = {},
    val onFindStep: (Int) -> Unit = {},
    /** 结果列表里「双击/确定进正文」：当前选中那一处。 */
    val onFindGo: () -> Unit = {},
    /** 点显器在结果列表里上下移动，焦点第几处。 */
    val onFindFocus: (Int) -> Unit = {},
    /** 查找输入框文字变化（含点显器键盘敲进来的点位）。 */
    val onFindTextChange: (String) -> Unit = {},
)

/** 「更多」菜单里那几项：字号、翻译、以及菜单条目本身。 */
internal class ReaderMoreActions(
    val onFontSizePick: (Int) -> Unit = {},
    val onTranslatePick: (Int) -> Unit = {},
    val onMorePick: (Int) -> Unit = {},
)

/** 弹窗/菜单动作的总包；Screen 只收这一个，再加滚动那一组。 */
internal class ReaderActionBundle(
    val menu: ReaderMenuActions = ReaderMenuActions(),
    val toc: ReaderTocActions = ReaderTocActions(),
    val dialogs: ReaderDialogActions = ReaderDialogActions(),
    val find: ReaderFindActions = ReaderFindActions(),
    val more: ReaderMoreActions = ReaderMoreActions(),
)
