/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * BRF 拆分页：选一份大 BRF → 选输出目录 → 按页（或按行）切成几卷写出去。
 *
 * 为什么要有这一页：整本 BRF 越大，阅读器启动越慢（整个文件读进内存、
 * 解码成阅读流、全流建页表）。切成几卷之后每一卷都能秒开，用户想读哪一卷
 * 就导哪一卷。这是拆分而不是「改成分页惰性读取」：后者要动 mStream、
 * 书签偏移、查找、导出四条契约，风险远大于收益。
 *
 * 页面只做四件事：SAF 选文件、SAF 选目录、逐卷写盘、把过程与结果念清楚。
 * 切法（切点在哪、卷名怎么拼、书签怎么换算）全在 [BrfSplit]，那边是纯逻辑、有单测。
 */

package com.linxi.brailleback.split

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.linxi.brailleback.BrailleFileDecoder
import com.linxi.brailleback.BrailleReaderActivity
import com.linxi.brailleback.batch.SafDocuments
import com.linxi.brailleback.export.DuplicatePolicy
import com.linxi.brailleback.export.ExportNaming
import com.linxi.brailleback.export.ExportRuntime
import com.linxi.brailleback.export.ExportSettingId
import com.linxi.brailleback.export.ExportSettingsStore
import com.linxi.brailleback.R
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** 页面状态：一行状态 + 一行说明 + 按钮的可用性。 */
internal data class BrfSplitUiState(
    val status: String,
    val detail: String = "",
    val canAdjust: Boolean = false,
    val canStart: Boolean = false,
    val done: Boolean = false,
)

/**
 * 四个按钮的文案。
 *
 * 单独包一层不是洁癖：页面函数一旦过 9 个参数就得跟 detekt 打豁免，
 * 而按钮文案本来就是「一组东西」，按组传比逐个传更不容易接错位置。
 */
internal data class BrfSplitLabels(
    val less: String,
    val more: String,
    val start: String,
    val close: String,
)

class BrfSplitActivity : AppCompatActivity() {

    // 属性初始化时 Activity 还没 attach，拿不到 Resources（getString 会 NPE），
    // 所以起点留空，真实文案在 onCreate 里补。
    private var state by mutableStateOf(BrfSplitUiState(status = ""))
    private var perVolume = BrfSplit.DEFAULT_PAGES_PER_VOLUME
    private var unit = BrfSplitUnit.PAGE
    private var plan: BrfSplitPlan? = null

    /** 设置说按页拆、文件却没有分页符时的那句说明（念在拆法后面）。 */
    private var modeNote = ""

    private var sourceUri: Uri? = null
    private var sourceName = ""
    private var sourceBytes: ByteArray? = null

    /** 页面退出 = 取消拆分：后台线程在每卷边界检查，已写出的卷会被清理。 */
    @Volatile
    private var splitCancelled = false

    override fun onDestroy() {
        splitCancelled = true
        super.onDestroy()
    }

    private val fileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri: Uri? -> onFilePicked(uri) }

    private val treeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()) { uri: Uri? -> onTreePicked(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        // 拆分要读整个文件、逐卷写盘，别让屏幕灭掉（灭屏后播报也会停）。
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        state = BrfSplitUiState(getString(R.string.brf_split_picking))
        setContent {
            BrfSplitScreen(
                title = getString(R.string.brf_split_title),
                state = state,
                labels = BrfSplitLabels(
                    less = getString(R.string.brf_split_less),
                    more = getString(R.string.brf_split_more),
                    start = getString(R.string.brf_split_start),
                    close = getString(R.string.brf_split_close),
                ),
                onLess = { adjustSize(-1) },
                onMore = { adjustSize(1) },
                onStart = ::startPickingDir,
                onClose = { finish() },
            )
        }
        if (savedInstanceState == null) {
            announce(getString(R.string.brf_split_picking))
            fileLauncher.launch(arrayOf("*/*"))
        }
    }

    // ------------------------------------------------------------------ 选文件

    private fun onFilePicked(uri: Uri?) {
        if (uri == null) {
            toastAndFinish(getString(R.string.brf_split_file_cancelled))
            return
        }
        announce(getString(R.string.brf_split_reading))
        Thread { loadSource(uri) }.start()
    }

    /**
     * 读源文件：文件名与字节都在后台线程取。provider 可能抛 IllegalStateException /
     * IllegalArgumentException，大文件 `readBytes` 可能 OOM，故整体兜底：任何异常 /
     * Error 都在主线程统一走读取失败播报，不让后台线程崩掉页面。
     */
    @Suppress("TooGenericExceptionCaught")
    private fun loadSource(uri: Uri) {
        var name: String? = null
        var bytes: ByteArray? = null
        var failure: Throwable? = null
        try {
            name = displayName(uri)
            bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (e: Exception) {
            Log.w(TAG, "读文件失败: ${e.message}")
            failure = e
        } catch (e: Throwable) {
            // OutOfMemoryError 及其他 Error：同样兜底成读取失败，不往线程外抛。
            Log.w(TAG, "读文件内存不足: ${e.message}")
            failure = e
        }
        val limit = MAX_BYTES
        runOnUiThread {
            when {
                failure != null ->
                    finishWith(getString(R.string.brf_split_read_fail))
                bytes == null || bytes.isEmpty() ->
                    finishWith(getString(R.string.brf_split_read_fail))
                bytes.size > limit ->
                    finishWith(getString(R.string.brf_split_too_big, limit / (1024 * 1024)))
                else -> acceptSource(uri, name ?: "", bytes)
            }
        }
    }

    private fun acceptSource(uri: Uri, name: String, bytes: ByteArray) {
        sourceUri = uri
        sourceName = name
        sourceBytes = bytes
        // 拆分方式、单文件上限、命名规则、同名处理全部取「盲文导出设置」：
        // 页面上不再有第二套默认值，也没有页内临时值（加减按钮直接改设置）。
        val values = ExportSettingsStore.load(this)
        val wanted = if (ExportRuntime.splitUnit(values.splitMode) ==
            ExportRuntime.SplitUnitKey.CELLS
        ) {
            BrfSplitUnit.LINE
        } else {
            BrfSplitUnit.PAGE
        }
        // 按页拆要有分页符才拆得动：文件里没有就回落按行拆，并当场说明。
        val detected = BrfSplit.unitOf(bytes)
        modeNote = if (wanted == BrfSplitUnit.PAGE && detected != BrfSplitUnit.PAGE) {
            getString(R.string.brf_split_mode_page_missing,
                BrfSplit.clampPerVolume(BrfSplitUnit.LINE, values.volumeLimit))
        } else {
            ""
        }
        unit = if (wanted == BrfSplitUnit.PAGE && detected != BrfSplitUnit.PAGE) {
            BrfSplitUnit.LINE
        } else {
            wanted
        }
        perVolume = BrfSplit.clampPerVolume(unit, values.volumeLimit)
        showPlan()
    }

    // ------------------------------------------------------------------ 算拆法

    private fun adjustSize(direction: Int) {
        val bytes = sourceBytes ?: return
        val next = BrfSplit.clampPerVolume(
            unit, perVolume + direction * BrfSplit.stepOf(unit))
        perVolume = next
        // 页内加减 = 改设置：写回同一份设置，设置页立刻看到同一个数，
        // 不留「这次拆 300、下次进来又是 500」的页内临时值。
        ExportSettingsStore.put(this, ExportSettingId.VOLUME_LIMIT, next.toString())
        showPlan(bytes)
    }

    /** 重算并念一遍拆法：几页、几卷、每卷多少。 */
    private fun showPlan(bytes: ByteArray? = sourceBytes) {
        val data = bytes ?: return
        val computed = BrfSplit.plan(data, perVolume)
        plan = computed
        val size = sizeLabel(computed)
        val detail = when {
            !computed.worthSplitting -> getString(R.string.brf_split_single)
            computed.unit == BrfSplitUnit.PAGE -> getString(
                R.string.brf_split_plan, computed.totalPages, computed.volumes.size, perVolume)
            else -> getString(
                R.string.brf_split_plan_lines, computed.totalLines, computed.volumes.size, perVolume)
        }
        val detailText = if (modeNote.isEmpty()) detail else "$detail，$modeNote"
        val status = "$sourceName\n$size"
        state = BrfSplitUiState(
            status = status,
            detail = detail,
            canAdjust = true,
            canStart = computed.worthSplitting,
            done = false,
        )
        announce("$status，$detailText")
    }

    /** 每卷大小的说法跟着单位走：按页拆说页，按行拆说行。 */
    private fun sizeLabel(computed: BrfSplitPlan): String = when (computed.unit) {
        BrfSplitUnit.PAGE -> getString(R.string.brf_split_size_pages, perVolume)
        BrfSplitUnit.LINE -> getString(R.string.brf_split_size_lines, perVolume)
    }

    // ------------------------------------------------------------------ 选目录并拆

    private fun startPickingDir() {
        if (plan?.worthSplitting != true) return
        announce(getString(R.string.brf_split_choosing_dir))
        treeLauncher.launch(null)
    }

    private fun onTreePicked(uri: Uri?) {
        if (uri == null) {
            toast(getString(R.string.brf_split_dir_cancelled))
            return
        }
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (e: SecurityException) {
            // 少数 provider 不支持持久化：本次仍可写，重进应用后要重选目录。
            Log.w(TAG, "目录权限无法持久化：${e.message}")
        }
        val bytes = sourceBytes ?: return
        val computed = plan ?: return
        splitCancelled = false
        state = state.copy(canAdjust = false, canStart = false)
        Thread { runSplit(uri, bytes, computed) }.start()
    }

    private fun runSplit(tree: Uri, bytes: ByteArray, computed: BrfSplitPlan) {
        val (stem, ext) = BrfSplit.splitName(sourceName)
        val taken = existingNames(tree)
        val values = ExportSettingsStore.load(this)
        val policy = DuplicatePolicy.of(values.duplicatePolicy)
        // 命名规则取设置（书名+序号 → 书名-01.brf；只用书名 → 书名.brf），
        // 撞名按同名三策略办：改名加序号、跳过并计数、覆盖先确认（阅读器侧同一份设置）。
        val names = ExportNaming.splitNames(
            stem = stem,
            extension = ext,
            count = computed.volumes.size,
            rule = values.nameRule,
            taken = taken,
            policy = policy,
        )
        val written = ArrayList<Uri>(computed.volumes.size)
        var skipped = 0
        val overwrite = policy == DuplicatePolicy.OVERWRITE
        computed.volumes.forEachIndexed { index, volume ->
            if (splitCancelled || isFinishing || isDestroyed) {
                val cleaned = cleanupWritten(written)
                val msg = getString(R.string.brf_split_cancelled) +
                    if (cleaned > 0) "；" + getString(R.string.brf_split_cleaned, cleaned) else ""
                finishSplit(msg, 0, 0)
                return
            }
            val entry = names.getOrElse(index) { null } ?: return@forEachIndexed
            if (entry.skip) {
                skipped += 1
                announceProgress(index + 1, computed.volumes.size, entry.fileName)
                return@forEachIndexed
            }
            announceProgress(index + 1, computed.volumes.size, entry.fileName)
            val slice = bytes.copyOfRange(volume.start, volume.end)
            val doc = write(tree, entry.fileName, slice, overwrite)
            if (doc == null) {
                // 失败不能只停在半路：前面已写出的卷全部清掉，避免目录里留下残卷。
                val cleaned = cleanupWritten(written)
                val fail = getString(R.string.brf_split_write_fail, index + 1) +
                    if (cleaned > 0) "；" + getString(R.string.brf_split_cleaned, cleaned) else ""
                finishSplit(fail, 0, 0)
                return
            }
            taken += entry.fileName
            written += doc
        }
        val marked = carryBookmarks(bytes, computed, written)
        finishSplit(null, written.size, marked, skipped)
    }

    private fun cleanupWritten(written: List<Uri>): Int {
        var cleaned = 0
        for (uri in written) {
            try {
                val ok = try {
                    DocumentsContract.deleteDocument(contentResolver, uri)
                } catch (_: IllegalArgumentException) {
                    // 部分 provider 返回的 uri 不是 document uri（例如下载缓存）：退回 resolver.delete。
                    contentResolver.delete(uri, null, null) > 0
                }
                if (ok) cleaned += 1
            } catch (e: SecurityException) {
                Log.w(TAG, "清理已写出的卷无权限", e)
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "清理已写出的卷 uri 不合法", e)
            }
        }
        return cleaned
    }

    private fun finishSplit(failure: String?, count: Int, marked: Int, skipped: Int = 0) {
        runOnUiThread {
            if (failure != null) {
                state = state.copy(status = failure, detail = "", done = true)
                announce(failure)
                return@runOnUiThread
            }
            val text = getString(R.string.brf_split_done, count)
            val withMarks = if (marked > 0) {
                "\n" + getString(R.string.brf_split_done_marks, count, marked)
            } else {
                ""
            }
            // 跳过的一定要说：不说用户会以为整本都拆了。
            val withSkipped = if (skipped > 0) {
                "\n" + getString(R.string.brf_split_done_skipped, skipped)
            } else {
                ""
            }
            state = state.copy(
                status = text + withMarks + withSkipped, detail = "", done = true)
            announce(text + withMarks + withSkipped)
        }
    }

    private fun announceProgress(index: Int, total: Int, fileName: String = "") {
        runOnUiThread {
            val text = if (fileName.isEmpty()) {
                getString(R.string.brf_split_running, index, total)
            } else {
                getString(R.string.brf_split_running_named, index, total, fileName)
            }
            state = state.copy(status = text)
            announce(text)
        }
    }

    // ------------------------------------------------------------------ 书签跟卷

    /**
     * 把原件书签搬到各卷里去。
     *
     * 书签存的是**阅读流字符下标**，阅读流是「空行折叠」重排过的，所以要走
     * [BrfSplit.readingMap] 换算两步：先换成原文字节下标，再换成卷内阅读流下标。
     * 只有纯 ASCII 的 BRF 才能这么换（一个字符 = 一个字节）；别的文件不动书签，
     * 并在收尾时说明白，免得用户以为笔记丢了却没人告诉他为什么。
     */
    private fun carryBookmarks(
        bytes: ByteArray,
        computed: BrfSplitPlan,
        docs: List<Uri>,
    ): Int {
        val srcUri = sourceUri ?: return 0
        val prefs = getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.all[BrailleReaderActivity.KEY_BM_PREFIX + srcUri.toString()] as? String
            ?: return 0
        val marks = parseBookmarks(raw)
        if (marks.isEmpty()) return 0
        if (!BrfSplit.isPlainAscii(bytes)) {
            Log.i(TAG, "非纯 ASCII 文件，书签不跟卷（${marks.size} 条）")
            return 0
        }
        val map = BrfSplit.readingMap(String(bytes, Charsets.ISO_8859_1))
        val perVolume = HashMap<Int, MutableList<Pair<Int, String>>>()
        for ((offset, note) in marks) {
            val rawOffset = BrfSplit.rawOfReading(map, offset)
            val index = volumeIndexOf(computed, docs, rawOffset)
            if (index >= 0) {
                addMark(perVolume, bytes, computed, index, rawOffset, note)
            }
        }
        var carried = 0
        for ((index, list) in perVolume) {
            val uri = docs.getOrNull(index) ?: continue
            saveBookmarks(prefs, uri, list)
            carried++
        }
        return carried
    }

    /** 这条原文下标落在第几卷；落在卷外或卷还没写成时给 -1。 */
    private fun volumeIndexOf(computed: BrfSplitPlan, docs: List<Uri>, rawOffset: Int): Int {
        if (rawOffset < 0) return -1
        val index = computed.volumes.indexOfFirst { rawOffset >= it.start && rawOffset < it.end }
        return if (index in docs.indices) index else -1
    }

    /** 把一条书签换算成某一卷里的阅读流下标，攒进这一卷的待写清单。 */
    private fun addMark(
        perVolume: MutableMap<Int, MutableList<Pair<Int, String>>>,
        bytes: ByteArray,
        computed: BrfSplitPlan,
        index: Int,
        rawOffset: Int,
        note: String,
    ) {
        val volume = computed.volumes.getOrNull(index) ?: return
        val sliceText = String(
            bytes, volume.start, volume.end - volume.start, Charsets.ISO_8859_1)
        val inVolume = BrfSplit.readingOfRaw(sliceText, rawOffset - volume.start)
        val limit = BrailleFileDecoder.toReadingStream(sliceText).length
        val safe = if (limit <= 0) 0 else inVolume.coerceIn(0, limit - 1)
        perVolume.getOrPut(index) { ArrayList() }.add(safe to note)
    }

    private fun parseBookmarks(raw: String): List<Pair<Int, String>> = try {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            o.optInt("o", 0) to o.optString("n", "")
        }
    } catch (e: JSONException) {
        // 老格式（StringSet<Int>）或坏 JSON：这次不跟卷，也不能让拆分失败。
        Log.w(TAG, "书签解析失败: ${e.message}")
        emptyList()
    }

    private fun saveBookmarks(
        prefs: android.content.SharedPreferences,
        doc: Uri,
        list: List<Pair<Int, String>>,
    ) {
        val arr = JSONArray()
        list.sortedBy { it.first }.forEach { (offset, note) ->
            arr.put(JSONObject().put("o", offset).put("n", note))
        }
        prefs.edit()
            .putString(BrailleReaderActivity.KEY_BM_PREFIX + doc.toString(), arr.toString())
            .apply()
    }

    // ------------------------------------------------------------------ IO

    private fun displayName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.getString(0)?.let { return it }
                    }
                }
        } catch (e: SecurityException) {
            Log.w(TAG, "取文件名失败: ${e.message}")
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "book.brf"
    }

    /** 输出目录里已有的文件名：避免这一批覆盖用户的旧文件。 */
    private fun existingNames(tree: Uri): MutableSet<String> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree))
        val names = HashSet<String>()
        try {
            contentResolver.query(
                children, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    cursor.getString(0)?.let { names += it }
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "列目录失败: ${e.message}")
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "目录 uri 不合法: ${e.message}")
        }
        return names
    }

    /**
     * 建文件并写盘，成功时返回新文件的 uri（书签键要用它）。
     *
     * 走批量同一套原子提交：先写 `.part` 临时件，回读校验通过后按备份协议替换旧件；
     * 写后再按字节数回读一次，不一致就清理该卷并记失败（03-02）。
     */
    private fun write(tree: Uri, fileName: String, bytes: ByteArray, overwrite: Boolean): Uri? {
        val sink = SafDocuments.openWriteAtomicTracked(
            this, tree, fileName, MIME_BRF, overwrite,
        ) ?: return null
        return try {
            sink.write(bytes)
            sink.close()
            val target = SafDocuments.findDocument(this, tree, fileName) ?: return null
            // 03-02：每卷写后回读字节数，对不上就清理该卷并记失败。
            if (SafDocuments.countBytes(this, target) != bytes.size.toLong()) {
                SafDocuments.deleteDocumentQuietly(this, target)
                Log.w(TAG, "卷回读字节不一致，已清理: $fileName")
                return null
            }
            sink.committedUri ?: target
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) { // 写盘任何失败都要先 abort 临时件再记失败
            sink.abort()
            Log.w(TAG, "写盘失败（$fileName）", e)
            null
        }
    }

    // ------------------------------------------------------------------ 杂项

    private fun finishWith(message: String) {
        toast(message)
        finish()
    }

    private fun toastAndFinish(message: String) {
        toast(message)
        finish()
    }

    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
    }

    private fun announce(message: String) {
        window.decorView.announceForAccessibility(message)
    }

    private companion object {
        const val TAG = "BrfSplitActivity"

        /** BRF 的 mime 没有标准值，按二进制写；扩展名才是用户和阅读器认的东西。 */
        const val MIME_BRF = "application/octet-stream"

        /** 整份文件都要在内存里排一遍，超过这个体积就明说拆不了。 */
        const val MAX_BYTES = 64 * 1024 * 1024
    }
}

/**
 * 拆分页界面：文件名与卷数一行，说明一行，两个调整键，一个开始键。
 *
 * 调整键始终在、只是拆不了时禁用：读屏用户靠位置记忆找按钮，按钮忽隐忽现
 * 比禁用更难用。收尾后两个键禁用、开始键变成「关闭」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BrfSplitScreen(
    title: String,
    state: BrfSplitUiState,
    labels: BrfSplitLabels,
    onLess: () -> Unit,
    onMore: () -> Unit,
    onStart: () -> Unit,
    onClose: () -> Unit,
) {
    Scaffold(
        topBar = { TopAppBar(title = { Text(title) }) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(text = state.status, style = MaterialTheme.typography.bodyLarge)
            if (state.detail.isNotEmpty()) {
                Text(text = state.detail, style = MaterialTheme.typography.bodyMedium)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onLess,
                    enabled = state.canAdjust,
                    modifier = Modifier.weight(1f),
                ) { Text(labels.less) }
                Button(
                    onClick = onMore,
                    enabled = state.canAdjust,
                    modifier = Modifier.weight(1f),
                ) { Text(labels.more) }
            }
            Button(
                onClick = if (state.done) onClose else onStart,
                enabled = state.done || state.canStart,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (state.done) labels.close else labels.start)
            }
        }
    }
}
