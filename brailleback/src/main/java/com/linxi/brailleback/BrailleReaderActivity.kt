/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 盲文阅读器：用系统文件选择器打开 BRF / BDO / 文本文件，
 * 自动识别编码（BOM / UTF-8 / GBK）与格式（Bword 二进制 / ASCII 盲文），
 * 按点显器一屏推进阅读，屏幕同步显示上下文，并记忆阅读进度。
 *
 * 阅读位置以**字符偏移**表示，而非「屏幕页」：点显器是单行的，
 * 常见 20/30/40 方不等，若按屏幕页（可达数百方）步进，
 * 20 方点显器每页只能读到开头一小段，其余内容永远读不到。
 *
 * 2026-11-23：界面从 XML 搬到 Compose（BrailleReaderScreen）；解码/翻译/分页/
 * 书签/进度/点显同步等逻辑一行未动。另加「导出为盲文」：编码在纯 JVM 的
 * BrailleExporter，本类只留 SAF 接线、后台写盘与播报。
 */

package com.linxi.brailleback

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.googlecode.eyesfree.braille.display.BrailleInputEvent
import com.googlecode.eyesfree.braille.display.Display
import com.googlecode.eyesfree.braille.display.DisplayClient
import com.googlecode.eyesfree.braille.translate.BrailleTranslator
import com.googlecode.eyesfree.utils.LogUtils
import com.googlecode.eyesfree.utils.SettingsStore
import com.linxi.brailleback.compose.BrailleReaderScreen
import com.linxi.brailleback.compose.ReaderActionBundle
import com.linxi.brailleback.compose.ReaderBookmarkActions
import com.linxi.brailleback.compose.ReaderDialogActions
import com.linxi.brailleback.compose.ReaderFindActions
import com.linxi.brailleback.compose.ReaderLineSeek
import com.linxi.brailleback.compose.ReaderMenuActions
import com.linxi.brailleback.compose.ReaderMoreActions
import com.linxi.brailleback.compose.ReaderPageSeek
import com.linxi.brailleback.compose.ReaderScrollActions
import com.linxi.brailleback.compose.ReaderTocActions
import com.linxi.brailleback.export.ExportFormatCatalog
import com.linxi.brailleback.compose.ExportGeometryCatalog
import com.linxi.brailleback.compose.GeometryChoice
import com.linxi.brailleback.compose.ReaderDialog
import com.linxi.brailleback.compose.ReaderLabels
import com.linxi.brailleback.compose.ReaderScrollState
import com.linxi.brailleback.compose.ReaderUiState
import com.linxi.brailleback.compose.MoreAction
import com.linxi.brailleback.compose.TranslateAction
import com.linxi.brailleback.reader.OpenWithFormats
import com.linxi.brailleback.reader.ReaderChapters
import com.linxi.brailleback.reader.ReaderDisplayAction
import com.linxi.brailleback.reader.ReaderDisplayKey
import com.linxi.brailleback.reader.ReaderParagraphIndex
import com.linxi.brailleback.search.FindIndexCache
import com.linxi.brailleback.utils.LogFileWriter
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.nio.charset.StandardCharsets
import kotlin.math.min
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class BrailleReaderActivity : ComponentActivity(), Display.OnConnectionStateChangeListener {

    internal var mDisplay: DisplayClient? = null

    /**
     * 是否已向无障碍服务申请独占点显器。
     *
     * 正文页有两个写入方：本页 [sendToDisplay] 直接下发点位，无障碍服务又把本页的无障碍
     * 文本（页码行、首行摘要、播报）翻成盲文下发。两个都写同一块屏，用户摸到的就是
     * 「一会儿点位、一会儿文字」。正文在屏期间冻结服务输出，只留点位；
     * 没有正文（提示语 / 刚进页）时交还，让服务的常规文字照常显示。
     */
    internal var holdingDisplay = false

    /**
     * 正文页的点显器按键入口。
     *
     * 输入事件由服务向所有客户端广播，所以本页自带监听即可（同 81 号视口的做法）。
     * 回调在 DisplayClient 的 handler（主线程）上到，仍统一 post 一次再改状态，避免
     * 以后换成别的线程时静默出错。
     */
    internal val displayKeyListener = object : Display.OnInputEventListener {
        override fun onInputEvent(inputEvent: BrailleInputEvent) {
            // 定位键要带 argument（第几方），不能只传 command。
            runOnUiThread { onDisplayKey(inputEvent.command, inputEvent.argument) }
        }
    }

    /** 阅读流：段落以 '\n' 分隔，空行已折叠。小书是 String，千万格级切到 [BrailleCellStream]。 */
    internal var mStream: CharSequence = ""

    /**
     * 当前书是否按「原样保留原书排版」模式构建：保留原书行首空方、换行与空行，
     * 不按屏幕/点显器方数重排、不补回行缩进。由阅读器偏好持久化，默认关闭。
     */
    internal var mPreserveLayout = false

    /** 当前阅读位置（字符偏移）。 */
    internal var mOffset = 0

    /** 原文 K1/K3 逐屏来回的起点历史：原路返回时严格回到刚才那一屏。 */
    internal val mRawScreenHistory = RawScreenHistory()

    /**
     * 定位光标：只在阅读器里生效，别处仍按作者原样。
     * [mCursorCell] 是光标在本屏第几方（0 基），[mCursorBlinkOn] 控制 7、8 点这半拍亮不亮。
     */
    internal var mCursorEnabled = false
    internal var mCursorCell = 0
    /**
     * 定位光标落在的阅读流偏移（-1 表示没单独定位，按 [mOffset] 记进度）。
     * 定位不立刻改 mOffset、不滚屏，但退出/保存时按这一方续读，下次从这里起屏。
     */
    internal var mRoutedCursorOffset = -1
    internal var mCursorBlinkOn = true
    /** 去抖用：上一次定位键的时间。 */
    internal var mCursorLastRouteAt = 0L
    /** 查找跳转后临时钉住的光标：不受「显示光标点」开关影响。 */
    internal var mCursorPinned = false
    /**
     * 查找结果列表刚弹出来的时刻。确认查找的那一下回车常会连发/重发，
     * 落到新弹窗上就等于「什么都没干自己跳了」，所以开头这一小段不认跳转。
     */
    internal var mFindHitsOpenedAt = 0L
    /**
     * 查找结果列表浏览时，点显器临时铺在这个流偏移上（不动正文 [mOffset]）。
     * -1 表示照常铺正文。
     */
    internal var mFindPreviewAt = -1
    /** 光标闪烁的协程：跟着 Activity 生命周期走，销毁/暂停自动停，不留裸 Handler。 */
    internal var cursorBlinkJob: Job? = null
    internal var mConnected = false
    internal var mFileUri: Uri? = null

    /**
     * 本次打开是否来自外部应用（微信/QQ/文件管理器）的「用其他应用打开」。
     * 这类书先以暂存副本阅读，不立刻进书架；退出时问是否保存，保存才移入长期目录。
     */
    internal var mPendingExternalSave = false

    /** 取消保存后不再回写进度，避免已删掉的暂存 URI 又被记录成「最近一本」。 */
    internal var mSkipProgressSave = false

    /**
     * 加载代际号：每次打开/换书/重读递增，旧后台线程回到主线程发现代际已变就丢弃回调，
     * 避免慢旧线程覆盖新书的正文、书名与进度。活动级字段，多实例互不串号。
     */
    internal val loadGeneration = AtomicInteger(0)

    /** 上一次已推送到点显器的页号（unit）；同页重复重铺不重复推屏。 */
    internal var lastPushedUnit = -1

    /** 上一次真正写到点显器的内容指纹：同一屏不重复重画，避免闪跳。 */
    internal var lastSentOffset = -1
    internal var lastSentCells: String? = null
    internal var lastSentCursor = -1

    /** 报时闪现：屏上暂时显示时间，约 3 秒后自动恢复原正文。 */
    internal var timeFlashActive = false
    internal var timeFlashJob: Job? = null

    /** Compose 界面状态与弹窗。 */
    internal var uiState by mutableStateOf(ReaderUiState())
    internal var scrollState by mutableStateOf(ReaderScrollState())
    internal var readerDialog by mutableStateOf<ReaderDialog?>(null)

    /**
     * 两级目录（卷 → 章）用：章节源数据、按卷分好的组、以及每个章节起点映射到的流偏移。
     * 平铺目录或按页分组目录时保持为空，选中回调只认当次弹窗里的数据。
     */
    internal var mTocChapters: List<ReaderChapters.Chapter> = emptyList()
    internal var mTocGroups: List<ReaderChapters.TocGroup> = emptyList()
    internal var mTocTargets: List<Int> = emptyList()
    /** 大目录分块：几千章网文在块列表里一次只铺 200 条。 */
    internal var mTocBlocks: List<ReaderChapters.TocGroup> = emptyList()
    /** 章列表 / 块列表的上一级弹窗；返回时原样恢复，焦点不丢。 */
    internal var mTocBackDialog: ReaderDialog? = null
    /** 打开“跳到第几章”输入框前的目录弹窗；取消时恢复它。 */
    internal var mTocJumpBackDialog: ReaderDialog? = null

    /** 进度写盘去抖任务；离开页面时由 flushProgress() 立即落盘。 */
    internal var progressSaveJob: Job? = null

    /** 翻译服务（明眼 txt 电子书 → 盲文）。懒初始化：绑定 service 模块的翻译服务。 */
    internal val mTranslatorManager by lazy { TranslatorManager(this) }

    /** 正在翻译标志，防止重复触发。 */
    internal var mTranslating = false

    /**
     * 本轮翻译写缓存用的排版宽度：结构化文档取开始翻译时的 mDisplayCells，
     * 纯文本 / 扫描件为 0（译文与宽度无关）。开始后固定，避免中途连设备改宽度写串键。
     */
    internal var mTranslationLayoutWidth = 0

    /** 内嵌图 OCR 用户取消标记；OCR 线程每张图边界检查，取消后停止后续图片。 */
    @Volatile
    internal var mEmbeddedOcrCancelled = false

    /** 正在跑内嵌图 OCR 的加载线程；取消时 interrupt，让识别循环尽快收尾。 */
    internal var mEmbeddedOcrThread: Thread? = null

    /** 用户在翻译未完成时点了导出：翻完自动把导出弹窗接着打开。 */
    internal var mPendingExport = false

    /** 翻译服务超时未就绪只播报一次，避免每本书都重复吵。 */
    internal var mWarnedTranslatorUnavailable = false

    /** 盲文服务转来的读屏焦点：有 testTag 直接用下标；没有就退回用段文字匹配。 */
    private val mReaderFocusListener: (Int, CharSequence?, Int) -> Unit = listener@{ index, text, type ->
        // 输入焦点（TYPE_VIEW_FOCUSED）只是我们请求首项给盲文服务送显用的，
        // 不拿它改阅读位置；只有读屏自己的无障碍焦点/悬停才同步位置。
        if (type == android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED) return@listener
        // 查找结果条目：读屏滑到第几条，就让点显器预览第几处命中。
        if (index <= -2) {
            val which = -index - 2
            runOnUiThread {
                if (!isFinishing && !isDestroyed && readerDialog is com.linxi.brailleback.compose.ReaderDialog.FindHits) {
                    onFindFocusChanged(which)
                }
            }
            return@listener
        }
            val resolved = if (index in mWindowSegments.indices) {
                index
            } else {
                val raw = text?.toString()?.removePrefix("  ")?.trimEnd()
                if (raw.isNullOrEmpty()) -1 else mWindowSegments.indexOfFirst { it.text.trimEnd() == raw }
            }
            if (resolved >= 0) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) onAccessibilitySegment(resolved)
                }
            }
    }

    /** 当前流是否来自明眼 txt 翻译。翻译流与屏幕尺寸无关，重排时无需重翻。 */
    internal var mIsTranslated = false

    /** 逐格源区间（仅翻译流有）；目录、翻译对齐与屏幕取字共用。 */
    internal var mCellSpans: List<CellSource>? = null

    /**
     * 书内查找的「原文下标 → 盲文格」反查缓存。
     *
     * 懒建（第一次查找才分配），换表（重新翻译/换书）自动重建；后台翻译续块
     * 只往尾部追加格，索引按格数感知后会自己重建，不必在这里手动失效。
     */
    internal val findIndexCache = FindIndexCache()

    /** TEXT 源原始明文；盲文源为空。屏幕回显原文用，不参与点显/导出。 */
    internal var mSourceText = ""
    /** 普通结构化文档的标题 / 列表版面元数据；扫描 PDF、纯文本等为 null。 */
    internal var mDocumentLayout: DocumentLayout? = null
    /** 当前屏显来源类型：TEXT 回显原文，其余回显点字。 */
    internal var mSourceKind = ReaderSourceKind.BRAILLE

    /**
     * 这本是题目文档（虚拟书）：目录按题号分（`1.`、`一、`），不按「第X章」。
     * 普通书里的 `1.` 多半是步骤或图注，不能当章节。
     */
    internal var mMathBook = false

    /** 最近一屏视图模型结果，供页码行与无障碍播报取用。 */
    internal var mLastView: ReaderPageView? = null

    /**
     * 正文列表当前加载的段落窗口（本页 + 后面几页）。
     *
     * 读屏焦点滑到页末最后一段时必须有「下一段」可去，否则焦点就停在页末不动。
     * 窗口里接着后面页的段，焦点于是能一路滑下去，滚过页边界时页号跟着前进。
     */
    internal var mWindowSegments: List<ReaderSegment> = emptyList()

    /** 窗口里已经装到第几页（含），滚到窗口尾部时按页续装。 */
    internal var mWindowEndUnit = 0

    /** 原文流窗口已经铺到的字符下标（不含）；续装从这里接着往下排，避免与当前窗口重叠。 */
    internal var mWindowEndOffset = 0

    /** 已播报过的屏序号，避免逐行移动重复播报。 */
    internal var mAnnouncedUnit = -1

    /** 文末到头播报是否已给过；离开末页后复位，避免贴着末尾反复刷同一句。 */
    internal var mAnnouncedEnd = false

    /** 扫描件续读断点：读到文末再往下就接着认下一批（见 ReaderPdfFeed.kt）。 */
    internal var mPdfFeed: PdfFeed? = null

    /** 扫描 PDF 每页正文在 mSourceText 里的字符起点（0 起页序）；不再写进正文。 */
    internal var mPdfPageStarts: IntArray = IntArray(0)

    /** 上回提示「后面还没识别/还没翻译」的时间，滑块连续经过未识别页时用来节流。 */
    internal var mLastPdfPageBlockedAt: Long = 0L

    /**
     * 这本书「逻辑身份」的 uri（扫描件是 PDF 自己的 uri）。
     *
     * 分批识别时正文落在临时 txt 上，每批一个新 uri；按 txt 存进度等于每批重来，
     * 书架上的百分比也永远是 0。带上这个键就按原书存/取。
     */
    internal var mProgressKeyUri: String? = null

    /**
     * 扫描件的翻译缓存 key（原 PDF uri）。
     *
     * 正文落在每批都变的临时 txt 上，按临时 uri 存翻译缓存永远命中不了；
     * 普通书为 null，仍按当前文件 uri 存取。
     */
    internal var mTranslationCacheUri: Uri? = null

    /** 扫描件默认一路认到最后一页（见 ReaderPdfFeed.kt）；出错或读完自动关掉。 */
    internal var mPdfFeedAuto = false

    /** 上一批的翻译还没落完，不能再开下一批（流尾会交错）。 */
    internal var mPdfFeedTranslating = false

    /** 正在认下一批：这期间别再触发，否则并发开两个 PdfRenderer 抢同一个 fd。 */
    internal var mPdfFeedBusy = false

    /** 续认识别线程句柄：销毁 / 停止时 interrupt，循环内查中断标记收尾。 */
    internal var mPdfFeedThread: Thread? = null

    /** 续认翻译线程句柄：销毁时一并 interrupt。 */
    internal var mPdfFeedTranslateThread: Thread? = null

    /** 翻译服务未就绪时挂起的翻译请求。 */
    internal var mPendingTranslation: PendingTranslation? = null

    /**
     * 用户点了「停止翻译」。
     *
     * 翻译跑在独立线程里，只能靠这个标志在段边界收尾；已经翻好的部分
     * 照常上屏、照常留在落盘文件里，只是不再写完成标记。
     */
    @Volatile
    internal var mCancelTranslate = false

    /** 当前书的文件名，重新翻译时重建阅读流要用（mFileUri 可能是 content:// 的编码串）。 */
    internal var mFileName: String? = null

    internal val mTranslationReadyListener: TranslatorManager.OnTablesChangedListener =
        object : TranslatorManager.OnTablesChangedListener {
            override fun onTablesChanged() {
                val pending = mPendingTranslation
                // 排查「进书后像翻译了好几次」：清单/表变化会重复通知，这里记一条，
                // 有没有挂起的翻译请求一眼就能看出来。
                Log.d(LOG_TAG, "tables changed: pending=${pending != null}, " +
                    "translator=${mTranslatorManager.getTranslator() != null}")
                if (pending == null) return
                // 表清单就绪 ≠ 翻译器造好：这一步可能先到。此时若照原逻辑重跑
                // startTranslation，会再铺一遍原文流（用户听到两次「先按原文读」、
                // 点显器也被重推一次），看起来就像「翻译了好几次」。继续挂起等下一次通知。
                if (mTranslatorManager.getTranslator() == null) return
                mPendingTranslation = null
                mTranslatorManager.removeOnTablesChangedListener(mTranslationReadyListener)
                startTranslation(pending.text, pending.name, pending.uri,
                    pending.resetPosition, pending.targetOffset)
            }
        }

    /**
     * 屏幕每行显示的方数，由屏幕宽度实测得出。
     * 必须按屏幕算：若按固定值折行，超出屏宽时文本会自动换行，
     * 一页 20 行会被撑成 40 行，得滚动才能看完。
     */
    internal var mCellsPerLine = DEFAULT_CELLS
    /** 屏幕每页显示的行数，由屏幕高度实测得出。 */
    internal var mLinesPerPage = LINES_PER_PAGE
    /** Compose 排版实测的「一行几个汉字、能排几行」，原文/翻译切换时按它重算格数。 */
    internal var mMeasuredCharsPerLine = 0
    internal var mMeasuredLinesPerPage = 0
    /** 当前流缓存的真实段落索引；流内容变了由调用处清空，长度变化也会自动重建。 */
    internal var mParagraphIndex: ReaderParagraphIndex? = null
    /** 点显器每行方数，连接后由 getDisplayProperties() 更新；未连接用默认值。 */
    internal var mDisplayCells = DEFAULT_CELLS
    /**
     * 回到本页（onResume / 重新连上点显器）时，先把屏清成空方再铺本页。
     *
     * 从别的界面切回来时，点显器上常常还留着那边的字（服务/输入法的文字输出），
     * 不先清一次就会和这一页的点位混在一起，摸到的既不像书也不像刚离开的界面。
     */
    internal var mClearDisplayOnEnter = true
    /** 当前页内每一行的起点偏移，行进度条与「跳到第 N 行」都按它走。 */
    internal var mPageLineStarts: IntArray = intArrayOf(0)
    /** 上次读到、但因后台翻译还没翻到而暂时落不了地的位置。 */
    internal var mPendingRestoreOffset: Int? = null

    /**
     * 每一屏的起始偏移。
     *
     * 采用边界对齐步进（[BrailleFileDecoder.nextOffset]）后步进长度不再固定，
     * 页码无法再用「偏移 / 单元」换算，故预先算好页表（见 [rebuildPageOffsets]）。
     */
    internal var mPageOffsets: IntArray = intArrayOf()

    /**
     * 建表时的阅读单元（[readingUnit]）。增量续算只在 unit 没变时进行；
     * 转屏、换字号、点显器方数变化导致 unit 变化后，回落整表重建并刷新这个值。
     */
    internal var mPageUnit: Int = -1


    // ------------------------------------------------------------------
    // 导出（SAF + 后台写盘）
    // ------------------------------------------------------------------

    /** 导出防重入；编码与写盘都在后台线程，主线程只做弹窗/按钮态/播报。 */
    internal var mExporting = false
    internal var pendingFormat: BrailleExportFormat? = null

    /**
     * 导出协作式取消标记：后台编码 / 写盘在段落、分页边界复查，置真即中止。
     * 新一次导出开始时复位；页面销毁（[isFinishing]）由检查 lambda 一并兜底。
     */
    @Volatile
    internal var mExportCancelled = false

    /**
     * 点显器上报的原始方数（未连接或上报异常时为 null）。
     * 和 [mDisplayCells] 的区别：mDisplayCells 会在异常时兜底成默认值，
     * 导出排版不能把「兜底的 40」当成设备真方数，所以这里单独留一份可空的原值。
     */
    internal var mReportedCells: Int? = null

    /**
     * 仅当前连接的是 Metec 40+2 三键机型（42 格、bd1_3s）时为 true。
     * 打开期间才放宽显示/导出到 42；其它设备和断开状态都保持原来的 40 上限。
     */
    internal var mSupports42Cells: Boolean = false

    /** 版面预设：4 档方数 × 3 档行数，顺序与版面菜单项一致。 */
    internal val geometryPresets: List<PageGeometry> =
        PageGeometry.PRESET_COLUMNS.flatMap { columns ->
            PageGeometry.PRESET_LINES.map { lines -> PageGeometry(columns, lines) }
        }

    /** BRF 按 octet-stream 落盘；BRL / 文本按 text/plain。 */
    internal val brfExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        onExportUri(uri)
    }
    internal val textExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        onExportUri(uri)
    }

    /** 汉字版导出：反译后写 UTF-8 纯文本，与盲文导出不共用回调。 */
    internal val hanziExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        onHanziExportUri(uri)
    }

    /** 原文件另存：字节不动，扩展名由源文件名带出，MIME 统一按 octet-stream。 */
    internal val originalExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        onOriginalExportUri(uri)
    }

    /** 目录页：独立 BRF，页码引用正文页码；与按格式导出的 SAF 流程分开。 */
    internal val tocExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        onTocExportUri(uri)
    }

    /**
     * 摘录导出（书签处原文成 md）：与盲文导出共用同一套 SAF + 后台写盘流程，
     * 但取书签、算原文坐标要回主线程，所以发起时先把偏移存在这里。
     */
    internal var pendingExcerptOffsets: List<Int>? = null
    internal val excerptExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        onExcerptUri(uri)
    }

    /**
     * 授权失效后的「重新选一次这本书」。
     *
     * 升级、清理、换机都可能让系统收回 content:// 授权，此时书架里那条地址永久读不了。
     * 让用户回文件管理器翻一遍太费劲（盲人用户尤其），直接弹系统文件选择器，
     * 选中即重新拿到授权，并且接着上次的位置读。
     */
    internal var pendingRecoverOffset: Int? = null
    private var recoveringFile = false
    internal val reopenLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        recoveringFile = false
        if (uri == null) return@registerForActivityResult
        takeReadGrant(uri)
        val offset = pendingRecoverOffset
        pendingRecoverOffset = null
        loadFile(uri, offset)
    }

    /** 读不到文件内容（授权失效）时，请用户重新选一次这本书。 */
    internal fun askForFileAgain() {
        if (recoveringFile) return
        recoveringFile = true
        announce(getString(R.string.braille_reader_err_pick_again))
        reopenLauncher.launch(arrayOf("*/*"))
    }

    /**
     * 打开/识别失败兜底弹窗：原因常驻在屏上，给「重试 / 返回书架」两条路。
     * 失败只弹转瞬即逝的 Toast 时，盲人用户听不到、也没有下一步可点。
     */
    internal fun openOpenFailedDialog(message: String) {
        readerDialog = ReaderDialog.OpenFailed(
            title = getString(R.string.braille_reader_open_failed_title),
            message = message,
            retryLabel = getString(R.string.braille_reader_open_failed_retry),
            backLabel = getString(R.string.braille_reader_open_failed_back_shelf),
        )
    }

    /** 失败弹窗「重试」：按当前 uri 再加载一次，续读上次保存的位置。 */
    internal fun onRetryOpen() {
        readerDialog = null
        val uri = mFileUri ?: return
        loadFile(uri, pendingRecoverOffset)
    }

    /** 失败弹窗「返回书架」：放弃本次打开，退出阅读器。 */
    internal fun onBackToShelf() {
        readerDialog = null
        // 外部打开进来的：主屏只是转交文件的中间页，一起收掉回到来源应用（微信/QQ）。
        if (mPendingExternalSave) finishAffinity() else finish()
    }

    /** 外部打开的书退出前询问：保存才进书架。 */
    private fun pendingExternalSaveDialog(): ReaderDialog.OpenWithSave =
        ReaderDialog.OpenWithSave(
            title = getString(R.string.open_with_save_title),
            message = getString(R.string.open_with_save_message),
            saveLabel = getString(R.string.open_with_save_confirm),
            cancelLabel = getString(R.string.open_with_save_cancel),
        )

    /**
     * 外部打开的书点「保存」：把暂存副本移进长期目录、迁移进度并记入书架，然后退出。
     * 移动失败就留在当前弹窗改显示错误原因，用户可再点保存重试或取消。
     */
    internal fun onPendingExternalSave() {
        if (!mPendingExternalSave) return
        val pendingUri = mFileUri ?: run {
            onPendingExternalDiscard()
            return
        }
        readerDialog = null
        flushProgress()
        val name = mFileName ?: pendingUri.lastPathSegment ?: "book"
        val ext = OpenWithFormats.extOfName(name)
        val permanentUri = try {
            ExternalFileStore.promotePending(this, pendingUri, name, ext)
        } catch (e: Exception) {
            LogUtils.logWithTag(Log.ERROR, LOG_TAG, "保存外部文件失败：%s", e.toString())
            readerDialog = ReaderDialog.OpenWithSave(
                title = getString(R.string.open_with_save_title),
                message = getString(R.string.open_with_save_failed, e.message ?: ""),
                saveLabel = getString(R.string.open_with_save_confirm),
                cancelLabel = getString(R.string.open_with_save_cancel),
            )
            return
        }
        migrateProgressKeys(pendingUri, permanentUri)
        if (mProgressKeyUri == pendingUri.toString()) {
            mProgressKeyUri = permanentUri.toString()
        }
        if (mTranslationCacheUri == pendingUri) {
            mTranslationCacheUri = permanentUri
        }
        mSkipProgressSave = true
        mPendingExternalSave = false
        mFileUri = permanentUri
        takeReadGrant(permanentUri)
        BookshelfActivity.recordRecent(this, permanentUri.toString(), name)
        notifyUser(R.string.open_with_saved, Toast.LENGTH_SHORT)
        // 外部打开时主屏留在阅读器下面：一起收掉整个自家任务栈，回到微信/QQ 等来源应用。
        finishAffinity()
    }

    /**
     * 外部打开的书点「取消」（或按返回）：删掉暂存副本、清掉对应进度，不写书架，然后退出。
     */
    internal fun onPendingExternalDiscard() {
        if (!mPendingExternalSave) {
            finish()
            return
        }
        readerDialog = null
        mPendingExternalSave = false
        mSkipProgressSave = true
        progressSaveJob?.cancel()
        progressSaveJob = null
        mFileUri?.let { uri ->
            clearProgressKeys(uri)
            ExternalFileStore.discardPending(this, uri)
        }
        finishAffinity()
    }

    private fun showExportMenu() {
        if (mStream.isEmpty()) {
            notifyUser(R.string.braille_reader_export_empty, Toast.LENGTH_SHORT)
            return
        }
        // 翻译没完成时导出的会把明眼汉字当盲文丢光，全是问号。
        // 原文件另存直接复制源文件字节，不读阅读流，翻译没完也能导；
        // 其余格式按需要把整本翻一遍，翻完再弹导出格式选择，用户不用提前等翻译。
        val exportFmt = exportPlan().format
        if (exportFmt != BrailleExportFormat.ORIGINAL &&
            mSourceKind == ReaderSourceKind.TEXT && !mIsTranslated) {
            if (!mTranslating) {
                val uri = mFileUri
                if (uri != null) {
                    startTranslation(mSourceText, mFileName ?: uri.lastPathSegment, uri,
                        resetPosition = false, targetOffset = null)
                }
            }
            if (mIsTranslated) {
                // 上次翻译已缓存，立即可用，直接继续弹格式选择。
            } else {
                mPendingExport = true
                val msg = if (mFileUri == null) {
                    getString(R.string.braille_reader_export_need_translate)
                } else {
                    getString(R.string.braille_reader_export_wait_translate)
                }
                notifyUser(msg, Toast.LENGTH_SHORT)
                return
            }
        }
        // 格式与版面都进了「盲文导出设置」：这里只读展示当期取值 + 两条路
        // （开始导出 / 回设置页），页内不再自带默认值，也不再留页内临时选择。
        showExportSetup()
    }

    internal fun announce(msg: CharSequence) {
        window.decorView.announceForAccessibility(msg)
    }

    /**
     * 结果反馈统一入口：读屏走 announce，Toast 只作无读屏时的可视兜底。
     *
     * TalkBack 开启时会自己朗读 Toast，同文再 Toast 一次就是双份播报甚至互相打断；
     * 因此检测到读屏/触摸探索开启时只 announce，不弹 Toast。
     */
    internal fun notifyUser(message: CharSequence, length: Int = Toast.LENGTH_LONG) {
        announce(message)
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val screenReaderOn = am?.isEnabled == true && am.isTouchExplorationEnabled
        if (!screenReaderOn) Toast.makeText(this, message, length).show()
    }

    internal fun notifyUser(resId: Int, length: Int = Toast.LENGTH_LONG) {
        notifyUser(getString(resId), length)
    }

    /** 常驻状态条：加载中 / 原文模式 / 翻译中 / 部分失败都留一行可见文字。 */
    internal fun setReaderStatus(text: String) {
        if (uiState.statusText != text) uiState = uiState.copy(statusText = text)
    }

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mPendingExternalSave = intent.getBooleanExtra(EXTRA_PENDING_EXTERNAL_SAVE, false)
        // 阅读器可独立于无障碍服务使用，单独初始化文件日志
        LogFileWriter.init(this)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    readerDialog is ReaderDialog.OpenWithSave -> onPendingExternalDiscard()
                    readerDialog != null -> readerDialog = null
                    mPendingExternalSave && mStream.isNotEmpty() -> {
                        readerDialog = pendingExternalSaveDialog()
                    }
                    mPendingExternalSave -> onPendingExternalDiscard()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        setContent {
            BrailleReaderScreen(
                uiState = uiState,
                scrollState = scrollState,
                labels = ReaderLabels(
                    prev = getString(R.string.braille_reader_prev),
                    next = getString(R.string.braille_reader_next),
                    toc = getString(R.string.braille_reader_toc),
                    bookmark = getString(R.string.braille_reader_bookmark),
                    find = getString(R.string.braille_reader_find_menu),
                    goto = getString(R.string.braille_reader_goto),
                    export = getString(R.string.braille_reader_export),
                    translate = getString(R.string.braille_reader_translate_menu),
                    more = getString(R.string.braille_reader_more),
                    fontSize = getString(R.string.braille_reader_font_size),
                    ok = getString(android.R.string.ok),
                    cancel = getString(android.R.string.cancel),
                    delete = getString(R.string.braille_reader_bm_delete),
                    clearAll = getString(R.string.braille_reader_bm_clear_all),
                    pageLine = { line, total ->
                        getString(R.string.braille_reader_page_line, line, total)
                    },
                    pageScrubber = { page, total ->
                        getString(R.string.braille_reader_page_scrubber, page, total)
                    },
                    pageScrubberAction = getString(R.string.braille_reader_page_scrubber_action),
                    pageLineAction = getString(R.string.braille_reader_page_line_action),
                    nextPage = getString(R.string.braille_reader_next_page),
                    findPrev = getString(R.string.braille_reader_find_prev),
                    findNext = getString(R.string.braille_reader_find_next),
                    tocJump = getString(R.string.braille_reader_toc_jump),
                ),
                dialog = readerDialog,
                scroll = readerScrollActions(),
                actions = readerActionBundle(),
            )
        }

        // 书架/最近打开跳转而来：直接加载指定文件
        // 题目文档：按「虚拟书」打开，翻页/目录/进度/书签全用阅读器这一套
        val mathDoc = intent.getStringExtra(EXTRA_MATH_DOC)
        if (!mathDoc.isNullOrBlank()) {
            try {
                openMathDocument(Uri.parse(mathDoc))
            } catch (e: Exception) {
                val msg = loadFailureText(e)
                notifyUser(msg, Toast.LENGTH_LONG)
                openOpenFailedDialog(msg)
            }
        } else if (!intent.getStringExtra(EXTRA_MUSIC_DOC).isNullOrBlank()) {
            // 乐谱：同样按「虚拟书」打开，翻页/目录/进度/书签全用阅读器这一套
            try {
                openMusicDocument(Uri.parse(intent.getStringExtra(EXTRA_MUSIC_DOC)))
            } catch (e: Exception) {
                val msg = loadFailureText(e)
                notifyUser(msg, Toast.LENGTH_LONG)
                openOpenFailedDialog(msg)
            }
        } else intent.getStringExtra(EXTRA_URI)?.let { uriStr ->
            try {
                val uri = Uri.parse(uriStr)
                mFileUri = uri
                // 同一本书续读上次进度；换了一本书从第 1 页开始。
                // 否则盲人用户从书架重开书永远回到第 1 页，长书重新定位成本高。
                // 按书各存一份位置：以前只存「最近读的那一本」一个槽，
                // 读过 B 书再回 A 书，A 的进度就被覆盖没了。
                val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                // 扫描件分批转场进来：先接住续认断点与「原书 uri」，再按原书取进度。
                attachPdfFeedFromIntent()
                val offsetKey = progressKeyUri(uriStr, mProgressKeyUri)
                val savedOffset = prefs.getInt(perBookOffsetKey(offsetKey), 0)
                takeReadGrant(uri)
                loadFile(uri, savedOffset)
            } catch (e: Exception) {
                val msg = loadFailureText(e)
                notifyUser(msg, Toast.LENGTH_LONG)
                openOpenFailedDialog(msg)
            }
        }
        updateUiState()
    }

    /**
     * 已在阅读页时又被递进一份题目文档（数学页「导入题目文档」）：就地换内容。
     * 不处理的话会停在旧书上，用户以为导入没生效。
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_MATH_DOC)?.takeIf { it.isNotBlank() }?.let { doc ->
            openMathDocument(Uri.parse(doc))
        } ?: intent.getStringExtra(EXTRA_MUSIC_DOC)?.takeIf { it.isNotBlank() }?.let { doc ->
            openMusicDocument(Uri.parse(doc))
        }
    }

    override fun onResume() {
        super.onResume()
        ReaderFocusBridge.listener = mReaderFocusListener
        BrailleBackService.setReaderForeground(true)
        // 「显示光标点」是全局开关：K1+第1主定位键改的也是同一个偏好，所有页面一致。
        mCursorEnabled = SettingsStore.get(this)
            .getBoolean(getString(R.string.pref_cursor_dots_key), false)
        if (!mCursorEnabled) mCursorPinned = false
        startCursorBlink()
        val display = DisplayClient(this)
        mDisplay = display
        display.setOnConnectionStateChangeListener(this)
        display.setOnInputEventListener(displayKeyListener)
        // 每次回到本页都先清屏：屏上可能还是刚才那个界面的字。
        mClearDisplayOnEnter = true
        onConnectionStateChanged(Display.STATE_NOT_CONNECTED)
        // 首次进入且尚无内容时，尝试恢复上次阅读进度。
        // mFileUri != null 说明本次是书架/最近打开明确指定的书（onCreate 已同步
        // 设置并触发加载），绝不能再用 last_uri 恢复上一本——否则挂起的
        // 加载请求会被旧书覆盖，用户要开 B 书实际打开的却是 A 书。
        if (mStream.isEmpty() && mFileUri == null) {
            restoreProgress()
        }
    }

    override fun onPause() {
        super.onPause()
        if (ReaderFocusBridge.listener === mReaderFocusListener) {
            ReaderFocusBridge.listener = null
        }
        BrailleBackService.setReaderForeground(false)
        BrailleBackService.setReaderRawMode(false)
        // 先停闪再清屏，否则那半拍 7、8 点会把刚擦干净的空屏又点亮。
        stopCursorBlink()
        flushProgress()
        // 退出正文先擦屏：设备上留着上一页点位，回到书架或别的应用后摸到的
        // 还是半页盲文，会以为书没关干净。清成空方后再交还点显器。
        if (mConnected && mDisplay != null) clearDisplay()
        // 离开正文页就交还点显器，否则服务一直冻着，别的界面摸不到字。
        releaseDisplay()
        mDisplay?.shutdown()
        mDisplay = null
        mConnected = false
        mSupports42Cells = false
    }

    override fun onDestroy() {
        super.onDestroy()
        // 续认后台线程收尾：interrupt 后循环 / 回调查中断标记退出，不再追加正文。
        mPdfFeedThread?.interrupt()
        mPdfFeedTranslateThread?.interrupt()
        mPdfFeedThread = null
        mPdfFeedTranslateThread = null
        stopCursorBlink()
        // 兜底：万一没走 onPause（异常销毁），也要把"阅读器在前台"的标记清掉，
        // 否则服务会一直以为阅读器还占着屏，别的应用就摸不到字了。
        BrailleBackService.setReaderForeground(false)
        BrailleBackService.setReaderRawMode(false)
        progressSaveJob?.cancel()
        progressSaveJob = null
        // 用户直接退出/加载失败退出的暂存书：删掉暂存副本，不留在书架里。
        if (isFinishing && mPendingExternalSave) {
            mPendingExternalSave = false
            mSkipProgressSave = true
            mFileUri?.let { uri ->
                clearProgressKeys(uri)
                ExternalFileStore.discardPending(this, uri)
            }
        }
        mTranslatorManager.removeOnTablesChangedListener(mTranslationReadyListener)
        mTranslatorManager.shutdown()
    }

    override fun onConnectionStateChanged(state: Int) {
        val wasConnected = mConnected
        val oldDisplayCells = mDisplayCells
        mConnected = state == Display.STATE_CONNECTED
        Log.d(LOG_TAG, "display state=$state connected=$mConnected " +
            "cells=${mDisplay?.displayProperties?.numTextCells ?: -1}")
        LogUtils.event(LOG_TAG, "reader-state state=%d cells=%d",
            state, mDisplay?.displayProperties?.numTextCells ?: -1)
        val properties = mDisplay?.displayProperties
        val supports42 = mConnected && properties?.isMetec40Plus2ThreeKey == true
        mSupports42Cells = supports42
        if (mConnected) {
            lastPushedUnit = -1
            // 重连后屏上是什么不知道，下一次必须实打实推一遍。
            lastSentCells = null
            lastSentOffset = -1
            lastSentCursor = -1
            // 完全采用系统/驱动上报的方数（numTextCells），不做推测。
            // 仅对明显异常的值兜底：0 表示尚未就绪，过大则是驱动误报，
            // 若照单全收会让「一屏」变成整本书、步进失控。
            val cells = properties?.numTextCells ?: 0
            val resolved = DisplayCellPolicy.resolve(cells, DEFAULT_CELLS)
            mDisplayCells = resolved.cells
            when (resolved.reason) {
                DisplayCellPolicy.Reason.NOT_REPORTED ->
                    Log.w(LOG_TAG, "点显器方数未上报($cells)，暂用默认 $DEFAULT_CELLS")
                DisplayCellPolicy.Reason.IMPLAUSIBLE ->
                    Log.w(LOG_TAG, "点显器方数上报异常($cells)，回退默认 $DEFAULT_CELLS")
                DisplayCellPolicy.Reason.CLAMPED ->
Log.i(LOG_TAG, "点显器方数 $cells 超过单行最宽" +
                        " ${DisplayCellPolicy.MAX_READING_CELLS}，按 ${resolved.cells} 方排版")
                DisplayCellPolicy.Reason.DEVICE -> Unit
            }
            // 只有驱动真正上报的有效方数才留给导出排版（兜底出来的默认值不算设备方数）。
            mReportedCells = DisplayCellPolicy.reportedForExport(cells)
        } else {
            mReportedCells = null
            // 独占标记不在这里清。onResume 会先灌一次 NOT_CONNECTED 做初始化，
            // 若在此清标志，等服务侧那份 hold 已经发出去了，两边就失去配对：
            // 退出正文时 release 被 `if (!holdingDisplay) return` 拦掉，
            // 服务侧 hostOwned 一直留着，压输出又吞按键，表现为阅读器一退
            // 无障碍就彻底不动。真正的交还点只有 onPause 的 releaseDisplay()。
        }
        // 阅读单元随连接状态/方数变化：连接后按点显器一屏步进、断开后回屏幕一屏。
        // 页表步进单位变了必须重建，但只换「翻页的格子」，不移动当前阅读位置。
        if ((mConnected != wasConnected || mDisplayCells != oldDisplayCells)
                && mStream.isNotEmpty()) {
            mRawScreenHistory.clear()
            rebuildPageOffsets(keepPosition = true)
        }
        runOnUiThread {
            updateUiState()
            // 刚回到本页：先把屏清空，再把本页点位铺上去，
            // 免得上一处界面留下的字和这一页混在一起。
            if (mConnected && mClearDisplayOnEnter) {
                mClearDisplayOnEnter = false
                clearDisplay()
            }
            // 连上点显器/回到本页立即推送当前屏
            if (mConnected && mStream.isNotEmpty()) {
                sendToDisplay()
            }
        }
    }

    // ------------------------------------------------------------------
    // 翻译模式：明眼 txt 电子书 -> 盲文
    // ------------------------------------------------------------------

    /**
     * 缓存键里的盲文表标识。
     *
     * 换表之后点位完全不同，缓存必须跟着表走；翻译服务还没起来时给个
     * 稳定占位，等服务就绪再查同一份缓存也不冲突（那时表名已确定，
     * 命中与否自然分开）。
     */
    internal fun translationTableName(): String {
        val info = mTranslatorManager.getTranslator()?.tableInfo ?: return "unknown"
        return "${info.id ?: ""}|${info.locale}|${info.grade}|${info.isEightDot}"
    }

    /** 本轮译文依赖的排版宽度：只有带标题版面的文档才随宽度变化，其余传 0。 */
    internal fun translationLayoutWidth(): Int =
        if (mDocumentLayout != null) mDisplayCells else 0

    /**
     * 「更多」菜单：翻译、查找、摘录导出、字号、导出。
     *
     * 正文上方只留 目录 / 书签 / 更多 三个入口。按钮一多，读屏滑过按钮区
     * 要多走好几步，正文区也被挤短；字号、导出这些低频操作收进来更划算。
     */
    internal fun showMoreMenu() {
        val labels = ArrayList<String>(6)
        val descriptions = ArrayList<String>(6)
        val actions = ArrayList<MoreAction>(6)
        // 只有明眼文字书才有翻译这回事；盲文文件连这一项都不列，省得白点。
        if (mSourceKind == ReaderSourceKind.TEXT) {
            labels.add(getString(R.string.braille_reader_translate_menu))
            descriptions.add(getString(R.string.braille_reader_more_translate_desc))
            actions.add(MoreAction.TRANSLATE)
            // 摘录导出的也是原文，与翻译同一口径：盲文文件压根没有原文，不列。
            // 书签为空时不藏这一项，点了一句「还没有书签」比菜单里找不到更好懂。
            labels.add(getString(R.string.braille_reader_excerpt_menu))
            descriptions.add(getString(R.string.braille_reader_excerpt_menu_desc))
            actions.add(MoreAction.EXCERPT)
        }
        labels.add(getString(R.string.braille_reader_bm_folder))
        descriptions.add(getString(R.string.braille_reader_bm_folder_desc))
        actions.add(MoreAction.BOOKMARKS)
        labels.add(getString(R.string.braille_reader_font_size))
        descriptions.add(getString(R.string.braille_reader_more_font_desc, uiState.fontSizeSp))
        actions.add(MoreAction.FONT)
        labels.add(getString(R.string.braille_reader_layout_preserve_title))
        descriptions.add(getString(
            if (isPreserveLayoutEnabled()) R.string.braille_reader_layout_preserve_desc_on
            else R.string.braille_reader_layout_preserve_desc_off
        ))
        actions.add(MoreAction.LAYOUT)
        if (mStream.isNotEmpty()) {
            labels.add(getString(R.string.braille_reader_export))
            descriptions.add(getString(R.string.braille_reader_more_export_desc))
            actions.add(MoreAction.EXPORT)
        }
        readerDialog = ReaderDialog.More(
            getString(R.string.braille_reader_more_title), labels, descriptions, actions)
    }

    internal fun onMorePick(which: Int) {
        val dialog = readerDialog as? ReaderDialog.More ?: return
        val action = dialog.actions.getOrNull(which) ?: return
        readerDialog = null
        when (action) {
            MoreAction.TRANSLATE -> showTranslateMenu()
            MoreAction.EXCERPT -> startExcerptExport()
            MoreAction.BOOKMARKS -> showBookmarks()
            MoreAction.FONT -> showFontSizeDialog()
            MoreAction.LAYOUT -> togglePreserveLayout()
            MoreAction.EXPORT -> showExportMenu()
        }
    }

    /**
     * 「翻译」菜单：重新翻译 / 停止翻译 / 清除本书缓存。
     *
     * 盲文文件本来不翻译，入口置灰并且点了一句说明，免得用户以为坏了。
     */
    internal fun showTranslateMenu() {
        if (mSourceKind != ReaderSourceKind.TEXT) {
            announce(getString(R.string.braille_reader_translate_no_text))
            return
        }
        val uri = mFileUri ?: return
        val cacheUri = translationCacheUri() ?: return
        val labels = ArrayList<String>(3)
        val descriptions = ArrayList<String>(3)
        val actions = ArrayList<TranslateAction>(3)
        if (mTranslating) {
            labels.add(getString(R.string.braille_reader_translate_stop))
            descriptions.add(getString(R.string.braille_reader_translate_stop_desc))
            actions.add(TranslateAction.STOP)
        } else {
            labels.add(getString(R.string.braille_reader_translate_retry))
            descriptions.add(getString(R.string.braille_reader_translate_retry_desc))
            actions.add(TranslateAction.RETRY)
        }
        if (ReaderTranslationCache.isComplete(
                this, cacheUri, translationTableName(), translationLayoutWidth())) {
            labels.add(getString(R.string.braille_reader_translate_clear))
            descriptions.add(getString(R.string.braille_reader_translate_clear_desc))
            actions.add(TranslateAction.CLEAR_CACHE)
        }
        readerDialog = ReaderDialog.Translate(
            getString(R.string.braille_reader_translate_menu_title),
            labels, descriptions, actions)
    }

    internal fun onTranslatePick(which: Int) {
        val dialog = readerDialog as? ReaderDialog.Translate ?: return
        val action = dialog.actions.getOrNull(which) ?: return
        readerDialog = null
        val uri = mFileUri ?: return
        val cacheUri = translationCacheUri() ?: return
        when (action) {
            TranslateAction.STOP -> {
                // 不收流、不清屏：已经翻好的部分正在读，停下来就该原地不动。
                mCancelTranslate = true
                Log.d(LOG_TAG, "translate stop requested")
            }
            TranslateAction.RETRY -> {
                // 重翻：丢掉缓存与当前译流，位置记住，靠 mPendingRestoreOffset
                // 等新流翻到那个位置再自动落回去（与首次打开同一套机制）。
ReaderTranslationCache.clear(this, cacheUri, translationTableName())
                val keep = currentProgressOffset()
                mStream = ""
                mCellSpans = null
                mIsTranslated = false
                mPageOffsets = intArrayOf()
                mRawScreenHistory.clear()
                mOffset = 0
                rebuildPageOffsets()
                showPage()
                startTranslation(mSourceText, mFileName ?: mFileUri?.lastPathSegment, uri,
                    resetPosition = true, targetOffset = keep, force = true)
            }
            TranslateAction.CLEAR_CACHE -> {
                ReaderTranslationCache.clear(this, cacheUri, translationTableName())
                notifyUser(R.string.braille_reader_translate_cache_cleared, Toast.LENGTH_SHORT)
            }
        }
    }

    /**
     * 启动翻译。翻译服务（TranslatorService）是异步绑定的，首次打开 txt
     * 时可能尚未就绪；未就绪则挂起请求，服务就绪后由 [mTranslationReadyListener]
     * 自动继续。
     */
    internal fun startTranslation(
        text: String,
        name: String?,
        uri: Uri,
        resetPosition: Boolean,
        targetOffset: Int? = null,
        force: Boolean = false,
    ) {
        if (mTranslating) return
        val table = translationTableName()
        val cacheUri = translationCacheUri() ?: uri
        val layoutWidth = translationLayoutWidth()
        mTranslationLayoutWidth = layoutWidth
        // 这本书翻过：直接用上次落盘的点位，不重翻、不播报、不碰翻译服务。
        // 翻译服务没起来也能靠这份缓存读，所以这一步放在取 translator 之前。
        if (!force) {
            if (mTranslationCacheUri != null) {
                if (resumeScannedTranslation(text, name, uri, resetPosition, targetOffset)) return
            } else {
                val stored = ReaderTranslationCache.read(this, cacheUri, table, layoutWidth)
                if (stored != null) {
                    mSourceText = text
                    mSourceKind = ReaderSourceKind.TEXT
                    setBrailleStream(stored.text, name, uri, resetPosition, targetOffset,
                        isTranslated = true,
                        cellSpans = CellSourceTable(text, stored.cells),
                        notifyLoaded = false)
                    Log.d(LOG_TAG, "translate cache hit: chars=${stored.text.length}")
                    // 扫描件：这批正文已经能读，剩下的页默认在后台一路认完。
                    enablePdfFeedAuto()
                    // 翻译服务就绪前点过「导出」并挂了待办：缓存命中同样要接着弹导出设置。
                    if (mPendingExport) {
                        mPendingExport = false
                        showExportMenu()
                    }
                    return
                }
            }
        }
        val translator = mTranslatorManager.getTranslator()
        if (translator == null) {
            mPendingTranslation = PendingTranslation(text, name, uri, resetPosition, targetOffset)
            mTranslatorManager.addOnTablesChangedListener(mTranslationReadyListener)
            // 翻译服务没就绪也不能让用户对着空屏干等：先把原文铺进阅读流，
            // 至少能听到正文、能翻页、能进目录；服务就绪后自动切成盲文流。
            // 翻译没起来时也别报「已加载共 N 页」：这一屏只是临时铺的原文，
            // 读屏一进书就连着报两句，正文还没开始就先吵了一轮。
            setBrailleStream(text, name, uri, resetPosition, targetOffset,
                isTranslated = false, notifyLoaded = false)
            // 立刻说一句并挂常驻状态：不让用户先盲等；8 秒后仍没起来再补一句明确的不可用。
            setReaderStatus(getString(R.string.braille_reader_translator_pending_status))
            notifyUser(R.string.braille_reader_translator_pending, Toast.LENGTH_LONG)
            lifecycleScope.launch {
                delay(TRANSLATOR_WARN_DELAY_MS)
                if (!mIsTranslated && mSourceKind == ReaderSourceKind.TEXT
                        && !mWarnedTranslatorUnavailable) {
                    mWarnedTranslatorUnavailable = true
                    setReaderStatus(getString(R.string.braille_reader_translator_unavailable))
                    notifyUser(R.string.braille_reader_translator_unavailable, Toast.LENGTH_LONG)
                }
            }
            return
        }
        mTranslating = true
        mCancelTranslate = false
        Log.d(LOG_TAG, "translate start: chars=${text.length}")
        setReaderStatus(getString(R.string.braille_reader_translating_status))
        uiState = uiState.copy(
            readerText = getString(R.string.braille_reader_translating))
        warnIfTableMismatch(text, translator)
        // 后台翻译要「边翻边能读」：进度挂在字段里，翻出第一块就先上屏，
        // 之后按间隔续块，用户不用干等整本（3MB 书整本约一分钟）。
        mPendingRestoreOffset = targetOffset
        // 边翻边落盘：下次打开这本书直接读点位，不用再翻一遍。
        val layout = mDocumentLayout
        Thread {
            // 清旧缓存/建新文件也是磁盘 I/O，放到翻译线程，别在启动瞬间占主线程。
            ReaderTranslationCache.begin(this, cacheUri, table, layoutWidth)
            translateParagraphs(text, translator,
                onPersist = { deltaText, deltaCells ->
                    ReaderTranslationCache.append(this, cacheUri, table, deltaText, deltaCells, layoutWidth)
                },
                onChunk = { chunk ->
                    runOnUiThread {
                        applyTranslatedChunk(chunk, name, uri, resetPosition, targetOffset)
                    }
                },
                documentLayout = layout,
                layoutWidth = layoutWidth)
        }.start()
    }

    /**
     * 应用一块翻译结果。第一块整块铺流（分配位置、记最近打开），之后只往末尾追：
     * 追加不改变已有偏移，所以用户正读的那一屏不会被拽走。
     */
    internal fun applyTranslatedChunk(
        chunk: TranslatedChunk,
        name: String?,
        uri: Uri,
        resetPosition: Boolean,
        targetOffset: Int?
    ) {
        if (isFinishing || isDestroyed) {
            mTranslating = false
            return
        }
        val keepPlace = mSourceKind == ReaderSourceKind.TEXT &&
            !mIsTranslated && mStream.isNotEmpty()
        if (!mIsTranslated) {
            if (chunk.text.isEmpty()) {
                // 第一段就失败：没有可读内容，退回原文流并明说翻译失败。
                mTranslating = false
                mPendingExport = false
                setBrailleStream(mSourceText, name, uri,
                    if (keepPlace) false else resetPosition,
                    if (keepPlace) null else targetOffset)
                val msg = getString(R.string.braille_reader_translate_fail)
                setReaderStatus(msg)
                notifyUser(msg, Toast.LENGTH_LONG)
                return
            }
            setBrailleStream(chunk.text, name, uri,
                if (keepPlace) false else resetPosition,
                if (keepPlace) null else targetOffset,
                isTranslated = true,
                cellSpans = CellSourceTable(mSourceText, chunk.cellPositions),
                // 翻译只播「开始翻译」和「翻译结束」两句：中间每次切块都报
                // 「已翻出前 N 页」「已加载共 N 页」，读屏会一直打断正文。
                notifyLoaded = false,
                preferCompact = true)
        } else if (chunk.text.isNotEmpty()) {
            appendBrailleStream(chunk.text, chunk.cellPositions)
        }
        // 翻译还在继续时把常驻状态挂回来（setBrailleStream 清空了它）。
        if (!chunk.done) setReaderStatus(getString(R.string.braille_reader_translating_status))
        restorePendingOffsetIfReached()
        if (chunk.done) onTranslatedChunkDone(chunk, uri)
    }

    /** 翻完一轮（或中途停止/失败）后的收尾：写缓存标记、续认、播报与待办导出。 */
    private fun onTranslatedChunkDone(chunk: TranslatedChunk, uri: Uri) {
        mTranslating = false
        val stopped = mCancelTranslate
        mCancelTranslate = false
        // 完整翻完才写完成标记：停止或失败留下的半本不能当缓存复用，
        // 否则下次打开会以为整本都在，读到后面直接断掉。
        val cacheUri = translationCacheUri() ?: uri
        val cacheTable = translationTableName()
        if (!stopped && chunk.failedAtParagraph == 0) {
            if (mTranslationCacheUri != null) {
                ReaderTranslationCache.markScannedPrefix(
                    this, cacheUri, cacheTable, mSourceText, mTranslationLayoutWidth)
            } else {
                ReaderTranslationCache.complete(this, cacheUri, cacheTable, mTranslationLayoutWidth)
            }
        }
        // 扫描件：第一屏已经落地，剩下的页默认在后台接着认，不等用户翻到底。
        enablePdfFeedAuto()
        val msg = when {
            stopped -> getString(R.string.braille_reader_translate_stopped)
            chunk.overflowed -> getString(
                R.string.braille_reader_translate_overflow, totalUnits())
            chunk.failedAtParagraph > 0 -> getString(
                R.string.braille_reader_translate_partial_stop,
                chunk.failedAtParagraph, totalUnits())
            else -> getString(R.string.braille_reader_translate_done)
        }
        val hasProblem = stopped || chunk.overflowed || chunk.failedAtParagraph > 0
        // 正常翻完撤掉状态；停止/部分失败把结果留在常驻状态条上，忙完一眼还能复盘。
        setReaderStatus(if (hasProblem) msg else "")
        notifyUser(msg, Toast.LENGTH_LONG)
        Log.d(LOG_TAG, "translate done: paragraphs=${chunk.paragraphs} " +
            "failedAt=${chunk.failedAtParagraph} units=${totalUnits()}")
        // 用户是在“翻译没完”的时候点的导出，这里接着把导出弹窗打开。
        if (mPendingExport) {
            mPendingExport = false
            showExportMenu()
        }
    }

    companion object {
        internal const val LOG_TAG = "BrailleReader"

        /** CJK 字符（汉字扩展 A 区+基本区/假名/谚文），用于内容语言检测。 */
        internal val CJK_CONTENT = Regex("[\\u3400-\\u4DBF\\u4E00-\\u9FFF\\u3040-\\u30FF\\uAC00-\\uD7AF]")

        /** 以 CJK 为主要书写语言的表 locale.language 集合。 */
        internal val CJK_TABLE_LANGUAGES = setOf("zh", "ja", "ko")

        /** 书架/最近打开跳转时携带待打开文件 uri（见 BookshelfActivity）。 */
        const val EXTRA_URI = "com.linxi.brailleback.extra.OPEN_URI"
        /** 外部应用打开、尚未确认保存的暂存书：退出前问「保存 / 取消」。 */
        const val EXTRA_PENDING_EXTERNAL_SAVE = "com.linxi.brailleback.extra.PENDING_EXTERNAL_SAVE"

        /**
         * 题目文档按「虚拟书」打开：uri 指向 .docx/.epub/.txt 等，进来后整篇出盲文，
         * 屏幕显示原文、点显器只吃盲文（见 [openMathDocument]）。
         */
        const val EXTRA_MATH_DOC = "com.linxi.brailleback.extra.MATH_DOC"

        /**
         * 乐谱按「虚拟书」打开：uri 指向 .musicxml/.xml（MusicXML）或简谱 .txt，
         * 进来后整篇出点位，屏幕显示正文、点显器只吃盲文（见 [openMusicDocument]）。
         */
        const val EXTRA_MUSIC_DOC = "com.linxi.brailleback.extra.MUSIC_DOC"

        internal const val DEFAULT_CELLS = 40
        internal const val LINES_PER_PAGE = 20

        /** 翻译服务超过这个时长仍未就绪，就播报一次“先按原文读”。 */
        internal const val TRANSLATOR_WARN_DELAY_MS = 8000L

        /** 单段翻译失败后的原地重试次数与间隔（桥抖动多为瞬时）。 */
        internal const val TRANSLATE_ATTEMPTS = 3
        internal const val TRANSLATE_RETRY_DELAY_MS = 300L

        /**
         * 边翻边读：第一块攒够这么多字就先上屏（约 1–2 秒），之后每
         * [PUBLISH_INTERVAL_MS] 毫秒续一块，免得用户对着「正在翻译」干等一分钟。
         */
        internal const val FIRST_PUBLISH_CHARS = 12_000
        internal const val PUBLISH_INTERVAL_MS = 2_000L
        /** 单块最少这么多字；不到就先攒着，免得先推上去半页空屏。约 1.5 页正文。 */
        internal const val MIN_PUBLISH_CHARS = 1_200
        /**
         * 点显器方数上限，仅用于兜住驱动误报。
         * 常见单行点显器为 12–80 方，多行显示器最多数百方；
         * 超过此值基本可判定为上报异常（照单全收会让「一屏」变成整本书）。
         *
         * 注意这不是排版上限：阅读按设备实宽（最宽
         * [DisplayCellPolicy.MAX_READING_CELLS] 方），超宽的由 [DisplayCellPolicy] 钳制，
         * 导出的 40 方上限（[PageGeometry.MAX_COLUMNS]）是另一回事。
         */
        internal const val MAX_DISPLAY_CELLS = DisplayCellPolicy.MAX_REPORTED_CELLS
        /**
         * 低于此值视为布局未完成或极端小屏，不据此重排。
         * 横屏时分屏只剩几行可显示，一页 3 行会把页码撑到一两万页，
         * 这里兜到 5 行：屏幕可能少显示几行，但盲文流是齐的、页码也还说得通。
         */
        internal const val MIN_LINES_PER_PAGE = 5
        internal const val MIN_CELLS_PER_LINE = 8
        /** 屏幕一行最多按这么多方算（400 字 × 2.5 方），兜住横屏/分屏误测。 */
        internal const val MAX_CELLS_PER_LINE = 1000
        internal const val MAX_LINES_PER_PAGE = 80
        /** 明眼原文屏显是汉字：通用盲文一个汉字平均占约 2.5 方，用来把「一行几个字」换成「一行几方」。 */
        internal const val CELLS_PER_SOURCE_CHAR = 2.5
        /**
         * 正文列表一次装几页的段落。
         *
         * 读屏焦点滑到页末最后一段时，后面必须有段可去；装 3 页够滑一阵，
         * 又不会一次重建太多文本（每次换页都要按页重建一遍）。
         */
        internal const val WINDOW_PAGES = 3
        /** 满方盲文，用于测量单个盲文字符的实际宽度。 */
        internal const val CELL_SAMPLE = "\u283F"
        internal const val PREFS_NAME = "braille_reader"
        internal const val KEY_URI = "last_uri"
        internal const val KEY_OFFSET = "last_offset"
        internal const val KEY_BM_PREFIX = "bm_"
        // 导出格式/版面/折行/页码统一存于 export/ExportSettingsStore（含旧键迁移），
        // 这里不再保留第二份旧导出偏好键常量。
        internal const val EXPORT_MIN_COLUMNS = 20
        /** 导出自定义方数上限，与规范上限同源（每行不超过 40 方）。 */
        internal const val EXPORT_MAX_COLUMNS = PageGeometry.MAX_COLUMNS
        internal const val EXPORT_MIN_LINES = 20
        internal const val EXPORT_MAX_LINES = 28
        internal const val KEY_READER_FONT_SP = "reader_font_sp"
        internal const val DEFAULT_READER_FONT_SP = 18
        internal val FONT_SIZES = listOf(18, 22, 26)
        /** 目录每 N 页一条。 */
        internal const val TOC_PAGE_STEP = 10
        /** 兜底（按页分组）目录最多这么多条，超了就把每组页数加大。 */
        internal const val TOC_MAX_ENTRIES = 150
        /** 目录/书签列表里预览用到的方数。 */
        internal const val PREVIEW_CELLS = 40
        /** 目录预览取多少个原文字。 */
        internal const val PREVIEW_CHARS = 14
        /** 翻译服务未就绪时挂起的翻译请求。 */
        internal data class PendingTranslation(
            val text: String,
            val name: String?,
            val uri: Uri,
            val resetPosition: Boolean,
            val targetOffset: Int?
        )

        /**
         * 明确不支持的二进制/排版格式。盲文阅读器本身只处理盲文与文字：
         * .bdo/.bdoc（Bword 二进制盲文）、.brf/.brl/.txt（文本类）、
         * .epub/.html/.md/.docx/.docm（由 [EbookTextExtractor] 取出文字后翻译）、
         * .pdf（由 [PdfTextExtractor] 取文字层，扫描件取不出来）、
         * .doc/.odt/.rtf（由 [LegacyTextExtractor] 取出文字后翻译）。
         * MOBI/AZW3 没有可用的 JVM 解析库，需先转成 EPUB；.wps 是金山私有格式。
         */
        internal val UNSUPPORTED_EXT = setOf(
            "wps",
            "rar", "zip", "7z",
            "jpg", "jpeg", "png", "gif", "bmp", "webp"
        )
    }

    /** 正文与滑块的滚动动作；集中一处，onCreate 里只留一行。 */
    private fun readerScrollActions(): ReaderScrollActions = ReaderScrollActions(
        page = ReaderPageSeek(onSeek = ::onPageScrubberSeek, onEdit = ::showGotoDialog),
        line = ReaderLineSeek(
            onSeek = ::moveToPageLine,
            onEdit = ::showPageLineDialog,
            onOverflow = ::onLineOverflow,
            onConfirm = ::onPageLineConfirmed,
        ),
        // 滚屏即分页：首可见段落在哪一页，页号就跟到哪一页。
        onTopSegment = ::onTopSegment,
        onNeedMoreSegments = ::onNeedMoreSegments,
        onTextMetrics = ::onScreenTextMetrics,
    )

    /** 菜单与弹窗动作总包。 */
    private fun readerActionBundle(): ReaderActionBundle = ReaderActionBundle(
        menu = ReaderMenuActions(
            onToc = ::showToc,
            onBookmark = ::addBookmarkHere,
            onFind = ::showFindInput,
            onMore = ::showMoreMenu,
        ),
        toc = ReaderTocActions(
            onTocPick = ::onTocPicked,
            onTocJump = ::showTocJumpDialog,
            onTocJumpConfirm = ::onTocJumpConfirmed,
            onTocJumpCancel = ::onTocJumpCancel,
        ),
        dialogs = ReaderDialogActions(
            bookmarks = ReaderBookmarkActions(
                onPick = ::onBookmarkPicked,
                onDelete = ::onBookmarkDeleteRequested,
                onClear = ::onBookmarkClearRequested,
                onClearConfirm = ::onBookmarkClearAllConfirmed,
                onClearCancel = ::onBookmarkClearAllCancelled,
                onActionPick = ::onBookmarkActionPicked,
                onNoteConfirm = ::onBookmarkNoteConfirmed,
            ),
            onDeletePick = ::onDeletePicked,
            onGotoConfirm = ::onGotoConfirmed,
            onExportPick = ::onExportPicked,
            onExportFormatPick = ::onExportFormatPicked,
            onExportFormatBack = ::showExportSetup,
            onExportCellsPick = ::onExportCellsPicked,
            onExportCellsBack = ::showExportSetup,
            onExportCustomConfirm = ::onExportCustomLayoutConfirmed,
            onExportCustomCancel = ::showExportSetup,
            onExportCancel = ::cancelExport,
            onShowExportFolder = ::openExportFolder,
            onRetryOpen = ::onRetryOpen,
            onBackToShelf = ::onBackToShelf,
            onOcrCancel = ::cancelEmbeddedOcr,
            onPendingExternalSave = ::onPendingExternalSave,
            onPendingExternalDiscard = ::onPendingExternalDiscard,
            onDismissDialog = {
                // 目录识别占位被关闭 = 取消后台检测，旧结果不再弹回来。
                if (readerDialog is ReaderDialog.Loading) cancelTocDetect()
                if (readerDialog is ReaderDialog.OcrProgress) cancelEmbeddedOcr()
                readerDialog = null
            },
        ),
        find = ReaderFindActions(
            onFindConfirm = ::onFindConfirmed,
            onFindPick = ::onFindHitPicked,
            onFindStep = ::onFindStep,
            onFindGo = ::onFindGoPicked,
            onFindFocus = ::onFindFocusChanged,
            onFindTextChange = ::onFindTextChanged,
        ),
        more = ReaderMoreActions(
            onFontSizePick = ::onFontSizePicked,
            onTranslatePick = ::onTranslatePick,
            onMorePick = ::onMorePick,
        ),
    )
}
