/*
 * Copyright (C) 2015 Google Inc.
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

package com.googlecode.eyesfree.braille.service.translate

import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.os.IBinder
import android.os.RemoteException
import android.preference.PreferenceManager
import android.util.Log
import com.googlecode.eyesfree.braille.service.R
import com.googlecode.eyesfree.braille.translate.ITranslatorService
import com.googlecode.eyesfree.braille.translate.ITranslatorServiceCallback
import com.googlecode.eyesfree.braille.translate.TableInfo
import com.googlecode.eyesfree.braille.translate.TranslationResult
import com.googlecode.eyesfree.braille.translate.TranslatorClient
import com.googlecode.eyesfree.braille.utils.ZipResourceExtractor
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.lang.ref.WeakReference
import java.util.Locale
import timber.log.Timber

/** The service for the [TranslatorClient] client. */
class TranslatorService : Service() {

    // 主线程写、binder 线程读。
    private val mServiceImpl = ServiceImpl()
    private val mPendingCallbacks = HashSet<ITranslatorServiceCallback>()

    @Volatile private var mDataFileState = FILES_NOT_EXTRACTED
    private lateinit var mTableList: TableList
    private var mJiebaDict: JiebaDict? = null
    private var mSegmenter: BrailleSegmenter? = null
    @Volatile private var mSegmenterReady = false
    /** 分词器初始化彻底失败（词典缺失等）：此后不再等它，直接走无分词兜底。 */
    @Volatile private var mSegmenterInitFailed = false
    /** 只打前若干段落的分词诊断日志，避免整本书刷屏。 */
    @Volatile private var mSegLogCount = 0
    // Logged once so the log is not flooded by repeated translate() calls
    // while the segmenter is still loading.
    @Volatile private var mWarnedUnsegmented = false
    /** Whether word segmentation is applied for Chinese tables. Controlled by
     * the "chinese_segmentation" preference; defaults to on. */
    @Volatile private var mChineseSegmentationEnabled = true

    private val mSegPrefListener =
        SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if ("chinese_segmentation" == key) {
                mChineseSegmentationEnabled = prefs.getBoolean(key, true)
            }
        }

    override fun onCreate() {
        super.onCreate()
        mTableList = TableList(resources)
        extractDataFiles()
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        mChineseSegmentationEnabled = prefs.getBoolean("chinese_segmentation", true)
        prefs.registerOnSharedPreferenceChangeListener(mSegPrefListener)
        startSegmenterInit()
    }

    override fun onDestroy() {
        super.onDestroy()
        PreferenceManager.getDefaultSharedPreferences(this)
            .unregisterOnSharedPreferenceChangeListener(mSegPrefListener)
        // TODO: Deallocate native data.
    }

    override fun onBind(intent: Intent?): IBinder = mServiceImpl

    private fun startSegmenterInit() {
        Thread(
            {
                try {
                    val dict = JiebaDict()
                    mJiebaDict = dict
                    assets.open("jiebadt.txt").use { input -> dict.init(input) }
                    if (dict.isInitialized()) {
                        // 加载阳光读屏补充词库（主词典缺失的低频词，不覆盖主词典）
                        try {
                            assets.open("sunshine_supplement.txt").use { ss ->
                                val added = dict.loadSupplement(ss)
                                Log.i(LOG_TAG, "Supplement dict loaded, added=$added")
                            }
                        } catch (e: Exception) {
                            Log.w(LOG_TAG, "Supplement dict load failed", e)
                        }
                        // 加载阳光盲文编辑器 8.4 词库补充表（81k 全量词库中主词典仍缺的 2,316 词）
                        try {
                            assets.open("sunshine_editor_supplement.txt").use { es ->
                                val added = dict.loadSupplement(es)
                                Log.i(LOG_TAG, "Editor dict supplement loaded, added=$added")
                            }
                        } catch (e: Exception) {
                            Log.w(LOG_TAG, "Editor dict supplement load failed", e)
                        }
                        // 加载高优先级覆盖词表（专名/领域词 + 主词典词频纠正）
                        try {
                            assets.open("zh_segment_overrides.txt").use { os ->
                                val applied = dict.loadOverrides(os)
                                Log.i(LOG_TAG, "Segment overrides loaded, count=$applied")
                            }
                        } catch (e: Exception) {
                            Log.w(LOG_TAG, "Segment overrides load failed", e)
                        }
                        // 加载 HMM 发射概率表（未登录词识别）。失败只告警，退回纯 DAG。
                        try {
                            assets.open("hmm_emit.txt").use { hs ->
                                val chars = dict.loadHmm(hs)
                                Log.i(LOG_TAG, "HMM emit table loaded, chars=$chars")
                            }
                        } catch (e: Exception) {
                            Log.w(LOG_TAG, "HMM emit table load failed, fallback to DAG", e)
                        }
                        val segmenter = BrailleSegmenter(dict)
                        mSegmenter = segmenter
                        // 加载阳光强制分写词库
                        try {
                            assets.open("sunshine_split.txt").use { si ->
                                segmenter.loadSplitDict(si)
                            }
                            Log.i(LOG_TAG, "Split dict loaded")
                        } catch (e: Exception) {
                            Log.w(LOG_TAG, "Split dict load failed", e)
                        }
                        // 规范连写词表（成语/三音节整体/词典词）：优先级高于阳光分写库。
                        try {
                            assets.open("segment_connect.txt").use { ci ->
                                val added = segmenter.loadConnectExtra(ci)
                                Log.i(LOG_TAG, "Connect dict loaded, added=$added")
                            }
                        } catch (e: Exception) {
                            Log.w(LOG_TAG, "Connect dict load failed", e)
                        }
                        // 四字成语表：成语一律整体连写，压过阳光分写库与四字 2+2。
                        try {
                            assets.open("idioms.txt").use { ii ->
                                val added = segmenter.loadIdioms(ii)
                                Log.i(LOG_TAG, "Idiom dict loaded, added=$added")
                            }
                        } catch (e: Exception) {
                            Log.w(LOG_TAG, "Idiom dict load failed", e)
                        }
                        // liblouis 多音字词组：避免词间空格拆散 always 规则
                        try {
                            assets.open("liblouis_phrases.txt").use { lp ->
                                val added = segmenter.loadProtectedPhrases(lp)
                                Log.i(
                                    LOG_TAG,
                                    "Liblouis phrase protection loaded, added=$added",
                                )
                            }
                        } catch (e: Exception) {
                            Log.w(LOG_TAG, "Liblouis phrase protection load failed", e)
                        }
                        // 用户分词词库（可选）：外部私有目录优先，其次内部私有目录。
                        loadUserSegDict()
                        mSegmenterReady = true
                        Log.i(LOG_TAG, "Braille segmenter ready")
                    } else {
                        // 词典没初始化起来：不会再有 ready，别让每次长文本都白等。
                        mSegmenterInitFailed = true
                        Log.e(LOG_TAG, "Jieba dict not initialised, segmentation unavailable")
                    }
                } catch (e: Exception) {
                    Log.e(LOG_TAG, "Segmenter init failed", e)
                    mSegmenterInitFailed = true
                }
            },
            "BrailleSegmenterInit",
        )
            .start()
    }

    /**
     * 加载可选的用户分词词库。文件不存在时静默跳过；格式为每行
     * "词面\t分片1 分片2"，单字段行表示整体连写。
     */
    private fun loadUserSegDict() {
        val segmenter = mSegmenter ?: return
        val externalDir = getExternalFilesDir(null)
        val external = externalDir?.let { File(it, USER_SEG_FILE) }
        val internal = File(filesDir, USER_SEG_FILE)
        val source =
            when {
                external != null && external.isFile -> external
                internal.isFile -> internal
                else -> null
            } ?: return
        try {
            FileInputStream(source).use { input ->
                val applied = segmenter.loadUserSegDict(input)
                Timber.tag(SEG_TAG)
                    .i("User segment dict loaded: %s (%d entries)", source.absolutePath, applied)
            }
        } catch (e: Exception) {
            Timber.tag(SEG_TAG).w(e, "User segment dict load failed: %s", source.absolutePath)
        }
    }

    private fun isChineseTable(tableName: String?): Boolean {
        if (tableName == null) {
            return false
        }
        return tableName.lowercase(Locale.ROOT).startsWith("zh")
    }

    /** 头 n 个点位的十进制值，逗号分隔；0 = 空方。仅用于分词诊断日志。 */
    private fun cellHead(cells: ByteArray?, n: Int): String {
        if (cells == null) return "null"
        val sb = StringBuilder()
        val end = minOf(cells.size, n)
        for (i in 0 until end) {
            if (i > 0) sb.append(',')
            sb.append(cells[i].toInt())
        }
        return sb.toString()
    }

    private fun translateWithSegment(
        text: String,
        tableName: String,
        cursorPosition: Int,
        computerBrailleAtCursor: Boolean,
    ): TranslationResult? {
        return try {
            val segmenter = mSegmenter
            if (segmenter == null) {
                LibLouisWrapper.translate(text, tableName, cursorPosition, computerBrailleAtCursor)
            } else {
                translateWithSegmented(segmenter, text, tableName, cursorPosition, computerBrailleAtCursor)
            }
        } catch (e: Exception) {
            Log.e(LOG_TAG, "Segment translate failed, fallback", e)
            LibLouisWrapper.translate(text, tableName, cursorPosition, computerBrailleAtCursor)
        }
    }

    private fun translateWithSegmented(
        segmenter: BrailleSegmenter,
        text: String,
        tableName: String,
        cursorPosition: Int,
        computerBrailleAtCursor: Boolean,
    ): TranslationResult? {
        val seg = segmenter.segment(text)
        var segCursor = cursorPosition
        if (cursorPosition >= 0 && cursorPosition < seg.origToSeg.size) {
            segCursor = seg.origToSeg[cursorPosition]
        } else if (cursorPosition >= text.length) {
            segCursor = seg.text.length
        }
        val tr = LibLouisWrapper.translate(seg.text, tableName, segCursor, computerBrailleAtCursor)
            ?: return null
        if (mSegLogCount < 20) {
            // 分词前后的长度、空格数、盲文方数，以及头几个点位的十进制值
            // （0 表示空方，用来确证「分词」真的在输出里留下了词间空格）。
            mSegLogCount++
            Log.d(
                LOG_TAG,
                "segment: in=${text.length} out=${seg.text.length}" +
                    " spaces=${maxOf(0, seg.text.length - text.length)}" +
                    " cells=${tr.cells.size} head=${cellHead(tr.cells, 36)}",
            )
        }
        val ttb = tr.textToBraillePositions
        val btt = tr.brailleToTextPositions
        val length = text.length
        val newTtb = IntArray(length)
        for (i in 0 until length) {
            val sp = if (i < seg.origToSeg.size) seg.origToSeg[i] else -1
            newTtb[i] =
                if (sp >= 0 && sp < ttb.size) {
                    ttb[sp]
                } else {
                    if (ttb.isNotEmpty()) ttb[ttb.size - 1] else 0
                }
        }
        val newBtt = IntArray(btt.size)
        for (c in btt.indices) {
            val sp = btt[c]
            newBtt[c] = if (sp >= 0 && sp < seg.segToOrig.size) seg.segToOrig[sp] else 0
        }
        return TranslationResult(tr.cells, newTtb, newBtt, tr.cursorPosition)
    }

    /**
     * Translates text that may contain Unicode braille pattern characters.
     * Ordinary runs are translated with the configured table (using the
     * segmenter for Chinese tables); runs of braille pattern characters are
     * mapped one-to-one to their dot cells ({@code codepoint & 0xFF}), so a
     * standard electronic braille document displays correctly on the braille
     * display instead of being re-translated and scrambled.
     */
    private fun translateWithBraillePassThrough(
        text: String,
        tableName: String,
        cursorPosition: Int,
        computerBrailleAtCursor: Boolean,
    ): TranslationResult? {
        val len = text.length
        val cellBuf = ByteArrayOutputStream()
        val ttb = IntArray(len) { -1 }
        val btt = ArrayList<Int>()
        var cellOffset = 0
        var i = 0
        while (i < len) {
            val start = i
            val braille = isBrailleCellChar(text[i])
            while (i < len && isBrailleCellChar(text[i]) == braille) {
                i++
            }
            val run = text.substring(start, i)
            if (braille) {
                for (k in run.indices) {
                    val cell = run[k].code and 0xFF
                    cellBuf.write(cell)
                    ttb[start + k] = cellOffset + k
                    btt.add(start + k)
                }
                cellOffset += run.length
            } else {
                val sub =
                    if (mChineseSegmentationEnabled && mSegmenterReady && isChineseTable(tableName)) {
                        translateWithSegment(run, tableName, -1, computerBrailleAtCursor)
                    } else {
                        LibLouisWrapper.translate(run, tableName, -1, computerBrailleAtCursor)
                    } ?: return null
                val subCells = sub.cells
                val subTtb = sub.textToBraillePositions
                val subBtt = sub.brailleToTextPositions
                for (k in subCells.indices) {
                    cellBuf.write(subCells[k].toInt())
                    val st = if (k < subBtt.size && subBtt[k] >= 0) subBtt[k] else k
                    btt.add(start + st)
                }
                for (k in run.indices) {
                    val sc =
                        if (k < subTtb.size && subTtb[k] >= 0) {
                            subTtb[k]
                        } else {
                            if (k < subCells.size) k else subCells.size
                        }
                    ttb[start + k] = cellOffset + sc
                }
                cellOffset += subCells.size
            }
        }
        val cells = cellBuf.toByteArray()
        var cursor = -1
        if (cursorPosition >= 0) {
            if (cursorPosition < len && ttb[cursorPosition] >= 0) {
                cursor = ttb[cursorPosition]
            } else if (cursorPosition >= len) {
                cursor = cellOffset
            }
        }
        return TranslationResult(cells, ttb, btt.toIntArray(), cursor)
    }

    private fun extractDataFiles() {
        val tablesDir = getDir("translator", MODE_PRIVATE)
        LibLouisWrapper.setTablesDir(tablesDir.path)
        TranslatorDataFileExtractor(this, tablesDir).execute()
    }

    private class TranslatorDataFileExtractor(
        service: TranslatorService,
        tablesDir: File,
    ) : ZipResourceExtractor(service.applicationContext, R.raw.translationtables, tablesDir) {
        private val mService = WeakReference(service)

        override fun onPostExecute(result: Int?) {
            val service = mService.get()
            if (service == null) {
                Log.w(LOG_TAG, "onPostExecute: service already gone, result=$result")
                return
            }
            Log.i(LOG_TAG, "onPostExecute: extractor result=$result")
            synchronized(service) {
                if (result == ZipResourceExtractor.RESULT_OK) {
                    service.mDataFileState = FILES_EXTRACTED
                } else {
                    Log.e(LOG_TAG, "Couldn't extract data files")
                    service.mDataFileState = FILES_ERROR
                }
            }
            service.callPendingOnInits()
        }
    }

    @Synchronized
    private fun checkDataFiles(): Boolean = mDataFileState == FILES_EXTRACTED

    private fun callOnInit(callback: ITranslatorServiceCallback, dataFileState: Int) {
        try {
            callback.onInit(
                if (dataFileState == FILES_EXTRACTED) {
                    TranslatorClient.SUCCESS
                } else {
                    TranslatorClient.ERROR
                },
            )
        } catch (ex: RemoteException) {
            // The client died before we initialized.  This is rare and
            // harmless for us.
        }
    }

    private fun setCallback(callback: ITranslatorServiceCallback) {
        val dataFileState: Int
        synchronized(this) {
            dataFileState = mDataFileState
            if (dataFileState == FILES_NOT_EXTRACTED) {
                mPendingCallbacks.add(callback)
                Log.i(
                    LOG_TAG,
                    "setCallback: pending, extraction in flight (pending=${mPendingCallbacks.size})",
                )
                return
            }
        }
        Log.i(LOG_TAG, "setCallback: immediate onInit, state=$dataFileState")
        callOnInit(callback, dataFileState)
    }

    private fun callPendingOnInits() {
        val pendingCallbacks: Collection<ITranslatorServiceCallback>
        val dataFileState: Int
        synchronized(this) {
            pendingCallbacks = ArrayList(mPendingCallbacks)
            dataFileState = mDataFileState
            mPendingCallbacks.clear()
        }
        Log.i(
            LOG_TAG,
            "callPendingOnInits: pending=${pendingCallbacks.size} state=$dataFileState",
        )
        for (callback in pendingCallbacks) {
            callOnInit(callback, dataFileState)
        }
    }

    private inner class ServiceImpl : ITranslatorService.Stub() {

        override fun setCallback(callback: ITranslatorServiceCallback?) {
            if (callback == null) {
                Log.e(LOG_TAG, "Received null callback")
                return
            }
            this@TranslatorService.setCallback(callback)
        }

        override fun getTableInfos(): Array<TableInfo> = mTableList.getTables().toTypedArray()

        override fun checkTable(tableId: String?): Boolean {
            if (tableId == null) {
                Log.e(LOG_TAG, "Received null table id in checkTable")
                return false
            }
            if (!checkDataFiles()) {
                return false
            }
            val tableName = mTableList.getFileName(tableId)
            if (tableName == null) {
                Log.e(LOG_TAG, "Unknown table id in checkTable: $tableId")
                return false
            }
            return LibLouisWrapper.checkTable(tableName)
        }

        override fun translate(
            text: String?,
            tableId: String?,
            cursorPosition: Int,
            computerBrailleAtCursor: Boolean,
        ): TranslationResult? {
            if (text == null) {
                Log.e(LOG_TAG, "Received null text in translate")
                return null
            }
            if (tableId == null) {
                Log.e(LOG_TAG, "Received null table name in translate")
                return null
            }
            if (!checkDataFiles()) {
                return null
            }
            val tableName = mTableList.getFileName(tableId)
            if (tableName == null) {
                Log.e(LOG_TAG, "Unknown table id in translate: $tableId")
                return null
            }
            // Pass Unicode braille pattern characters (U+2800-U+28FF) through
            // verbatim: each such character already encodes the dots of one
            // cell, and re-translating it as ordinary text corrupts the
            // display of standard electronic braille documents.
            if (containsBrailleUnicode(text)) {
                val passThrough =
                    translateWithBraillePassThrough(
                        text,
                        tableName,
                        cursorPosition,
                        computerBrailleAtCursor,
                    )
                if (passThrough != null) {
                    return passThrough
                }
            }
            if (mChineseSegmentationEnabled && mSegmenterReady && isChineseTable(tableName)) {
                return translateWithSegment(text, tableName, cursorPosition, computerBrailleAtCursor)
            }
            // 分词器还在加载（服务刚起来那几秒）：先等它就绪，别把这段文字按
            // 「一字一方」翻出去——阅读器最先上屏、用户最先读到的就是这几页，
            // 一旦漏分词，整本书的开头听起来就是没有分词的。
            // 任何长度的中文文本都等：短段落（小说里很多）同样要分词；
            // 读屏标签在这段时间最多多等几百毫秒到几秒，但结果是对的。
            if (
                mChineseSegmentationEnabled &&
                isChineseTable(tableName) &&
                !mSegmenterReady &&
                !mSegmenterInitFailed
            ) {
                if (awaitSegmenter()) {
                    return translateWithSegment(
                        text,
                        tableName,
                        cursorPosition,
                        computerBrailleAtCursor,
                    )
                }
            }
            if (
                mChineseSegmentationEnabled &&
                isChineseTable(tableName) &&
                !mSegmenterReady &&
                !mWarnedUnsegmented
            ) {
                // Chinese table but the segmenter is not up yet (dictionary
                // still loading, or initialization failed).  Falling back to
                // liblouis means NO word segmentation, so the braille degrades
                // to per-character output.  This used to be completely silent;
                // make it visible so the cause is diagnosable.
                mWarnedUnsegmented = true
                Log.w(
                    LOG_TAG,
                    "Chinese table '$tableName' translated WITHOUT segmentation" +
                        " (segmenter not ready yet)",
                )
            }
            return LibLouisWrapper.translate(text, tableName, cursorPosition, computerBrailleAtCursor)
        }

        /**
         * 等分词器就绪，最多 [SEGMENTER_WAIT_MS]。
         *
         * 只在分词器初始化线程里短暂等待，调用方（阅读器翻译线程）本来就是后台线程；
         * 超时或初始化失败返回 false，调用方继续走无分词兜底，不让调用卡死。
         */
        private fun awaitSegmenter(): Boolean {
            val deadline = System.currentTimeMillis() + SEGMENTER_WAIT_MS
            while (System.currentTimeMillis() < deadline) {
                if (mSegmenterReady) {
                    Log.i(LOG_TAG, "waited for segmenter before translating")
                    return true
                }
                if (mSegmenterInitFailed) return false
                try {
                    Thread.sleep(20L)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
            Log.w(LOG_TAG, "segmenter still not ready after ${SEGMENTER_WAIT_MS}ms")
            return false
        }

        override fun backTranslate(cells: ByteArray?, tableId: String?): String? {
            if (cells == null) {
                Log.e(LOG_TAG, "Received null text in backTranslate")
                return null
            }
            if (tableId == null) {
                Log.e(LOG_TAG, "Received null table name in translate")
                return null
            }
            if (!checkDataFiles()) {
                return null
            }
            val tableName = mTableList.getFileName(tableId)
            if (tableName == null) {
                Log.e(LOG_TAG, "Unknown table id in backTranslate: $tableId")
                return null
            }
            return LibLouisWrapper.backTranslate(cells, tableName)
        }
    }

    private companion object {
        private val LOG_TAG: String = TranslatorService::class.java.simpleName

        private const val FILES_ERROR = -1
        private const val FILES_NOT_EXTRACTED = 0
        private const val FILES_EXTRACTED = 1

        /**
         * 长文本翻译等分词器就绪的上限。冷启动服务第一次翻书时词典还在加载，
         * 早先直接走 liblouis，等于整段整段地「按字出盲文」，用户读到的头几页就是
         * 没有分词的（真机日志：'zhcn-cbs.ctb' translated WITHOUT segmentation）。
         * 长文本宁可等几秒也要出分词结果；短文本（界面标签/播报）不等，免得拖慢读屏。
         */
        private const val SEGMENTER_WAIT_MS = 8000L

        private const val SEG_TAG = "BrailleSegmenter"

        /** 用户分词词库文件名，放在应用私有目录下，重启服务后生效。 */
        private const val USER_SEG_FILE = "user_seg.txt"

        /** 返回 [c] 是否是 Unicode 盲文点阵字符（U+2800-U+28FF）。 */
        private fun isBrailleCellChar(c: Char): Boolean = c.code in 0x2800..0x28FF

        private fun containsBrailleUnicode(text: String): Boolean =
            text.any { isBrailleCellChar(it) }
    }
}
