/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 批量导出页：书架里勾好几本 → 选一次输出目录 → 一本本导完。
 *
 * 这个页面只做三件事：等翻译服务（页码页眉和汉字版要用）、逐本跑
 * [BatchExportRunner]、把过程与结果念清楚。编码与写盘一行都不在这里，
 * 免得界面上又长出第二套导出逻辑。
 *
 * 为什么不留后台服务：批量的进度、失败清单、取消都要用户当场听、
 * 当场决定，跑完就结束；起一个前台服务反而多一条要维护的生命周期。
 * 代价是用户中途退出本页就中断——这一点在收尾播报里明说。
 */

package com.linxi.brailleback.batch

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import com.googlecode.eyesfree.braille.translate.BrailleTranslator
import com.googlecode.eyesfree.utils.SettingsStore
import com.linxi.brailleback.BrailleExportFormat
import com.linxi.brailleback.BrailleReaderActivity
import com.linxi.brailleback.BrailleWrapMode
import com.linxi.brailleback.PageGeometry
import com.linxi.brailleback.R
import com.linxi.brailleback.TranslatorManager
import com.linxi.brailleback.export.DuplicatePolicy
import com.linxi.brailleback.export.ExportPlan
import com.linxi.brailleback.export.ExportRuntime
import com.linxi.brailleback.export.ExportSettingsStore
import com.linxi.brailleback.export.PlannedName

/** 批量的三个阶段：还没选目录 / 正在导 / 导完了等用户看完结果。 */
private enum class BatchPhase { CHOOSING, RUNNING, DONE }

/** 一本书的入参：uri 用来读，name 用来拼文件名与播报。 */
internal data class BatchItem(val uri: String, val name: String)

/** 页面状态，全部由 Activity 一次算好交给 Compose，界面层不读偏好。 */
internal data class BatchUiState(
    val status: String,
    val failures: List<String> = emptyList(),
    val done: Boolean = false,
    val summary: String? = null,
    /** 覆盖确认：非空时页面上多一个「继续覆盖」按钮，文案已含将被覆盖的文件名。 */
    val confirmLabel: String? = null,
)

class BatchExportActivity : AppCompatActivity() {

    private var phase by mutableStateOf(BatchPhase.CHOOSING)
    private var status by mutableStateOf("")
    private var failures by mutableStateOf<List<String>>(emptyList())
    private var summary by mutableStateOf<String?>(null)

    /** 覆盖确认的按钮文案（念完将被覆盖的文件名后出现）。 */
    private var confirmLabel by mutableStateOf<String?>(null)

    /** 用户点了取消：当前这本做完就停，不硬中断正在写的那一份。 */
    @Volatile private var cancelled = false

    private var translatorManager: TranslatorManager? = null
    private var items: List<BatchItem> = emptyList()
    private var format: BrailleExportFormat = BrailleExportFormat.BRF

    /** 覆盖确认要用的现场：输出目录、已算好的清单、以及会被覆盖的文件名。 */
    private var pendingTree: Uri? = null
    private var pendingPlanned: List<PlannedName> = emptyList()
    private var pendingConflicts: List<String> = emptyList()

    /** 「跳过」策略跳掉的本数，收尾时并进汇总（「跳过 N 个」）。 */
    @Volatile private var skipped = 0

    private val treeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()) { uri: Uri? -> onTreePicked(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        // 批量可能跑几分钟：屏幕别灭，灭屏后本页的播报也会跟着安静（读屏会停）。
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        items = parseItems(intent) ?: run {
            toastAndFinish(getString(R.string.batch_export_nothing_selected))
            return
        }
        format = parseFormat(intent)
        translatorManager = TranslatorManager(this)

        status = getString(R.string.batch_export_choosing_dir)
        setContent {
            BatchExportScreen(
                title = getString(R.string.batch_export_title),
                state = BatchUiState(
                    status, failures, phase == BatchPhase.DONE, summary, confirmLabel),
                cancelLabel = getString(R.string.batch_export_cancel),
                closeLabel = getString(R.string.batch_export_close),
                onCancel = ::onCancel,
                onClose = { finish() },
                onConfirm = ::onConfirmOverwrite,
            )
        }
        if (savedInstanceState == null) treeLauncher.launch(null)
    }

    override fun onDestroy() {
        translatorManager?.shutdown()
        translatorManager = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 选目录

    private fun onTreePicked(uri: Uri?) {
        if (uri == null) {
            toastAndFinish(getString(R.string.batch_export_dir_cancelled))
            return
        }
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (e: SecurityException) {
            // 少数 provider 不支持持久化：本批仍可写，只是重进应用后要重选目录。
            Log.w(TAG, "目录权限无法持久化：${e.message}")
        }
        startBatch(uri)
    }

    // ------------------------------------------------------------------ 跑批

    private fun startBatch(tree: Uri) {
        phase = BatchPhase.RUNNING
        status = getString(R.string.batch_export_preparing)
        announce(status)
        Thread {
            val translator = awaitTranslator(TRANSLATOR_WAIT_MS)
            if (BatchFormats.needsTranslator(format) && translator == null) {
                runOnUiThread {
                    finishBatch(listOf(), getString(R.string.batch_export_no_translator))
                }
                return@Thread
            }
            val plan = exportPlan()
            if (format == BrailleExportFormat.BRF && plan.pageNumbers && translator == null) {
                runOnUiThread { announce(getString(R.string.batch_export_no_page_numbers)) }
            }
            // 清单必须在写第一个文件之前定死：同名三策略与「跳过 N 个」都靠它。
            val runner = BatchExportRunner(this)
            val policy = DuplicatePolicy.of(ExportSettingsStore.load(this).duplicatePolicy)
            val desired = items.map { BatchNames.fileName(it.name, format, it.name) }
            val planned = BatchNames.plan(desired, runner.existingNames(tree), policy)
            val conflicts = planned.filter { it.conflict }.map { it.fileName }.distinct()
            if (policy == DuplicatePolicy.OVERWRITE && conflicts.isNotEmpty()) {
                runOnUiThread { askOverwrite(tree, planned, conflicts) }
                return@Thread
            }
            val job = buildJob(translator)
            val results = runItems(tree, planned, job)
            runOnUiThread { finishBatch(results, null) }
        }.start()
    }

    /**
     * 覆盖前问一次：把将被覆盖的文件名逐个念出来，用户点「继续覆盖」才真写。
     *
     * 为什么不在后台自己决定：覆盖不可逆，念完文件名再点一下，
     * 用户至少有一次机会发现「这本我还没想重导」。
     */
    private fun askOverwrite(tree: Uri, planned: List<PlannedName>, conflicts: List<String>) {
        pendingTree = tree
        pendingPlanned = planned
        pendingConflicts = conflicts
        val text = getString(
            R.string.batch_export_overwrite_confirm,
            conflicts.size,
            conflicts.joinToString("、"),
        )
        status = text
        confirmLabel = getString(R.string.batch_export_overwrite_do, conflicts.size)
        announce(text)
    }

    /** 用户点了「继续覆盖」：按原清单往下跑，写盘时截断重写同名文件。 */
    private fun onConfirmOverwrite() {
        val tree = pendingTree ?: return
        val planned = pendingPlanned
        confirmLabel = null
        phase = BatchPhase.RUNNING
        Thread {
            val translator = awaitTranslator(TRANSLATOR_WAIT_MS)
            val job = buildJob(translator, overwrite = true)
            val results = runItems(tree, planned, job)
            runOnUiThread { finishBatch(results, null) }
        }.start()
    }

    /**
     * 逐本写盘：清单里 [PlannedName.skip] 为真的那本不写，只计进「跳过 N 个」。
     *
     * [planned] 与 [items] 同序（`ExportNaming.plan` 保证），下标可以互相取用，
     * 播报的序号与书名不会串位。
     */
    private fun runItems(
        tree: Uri,
        planned: List<PlannedName>,
        job: BatchJob,
    ): List<BatchItemResult> {
        val runner = BatchExportRunner(this)
        val results = ArrayList<BatchItemResult>(items.size)
        items.forEachIndexed { index, item ->
            if (cancelled) return@forEachIndexed
            val entry = planned.getOrElse(index) { PlannedName(item.name) }
            runOnUiThread {
                status = getString(
                    R.string.batch_export_progress, index + 1, items.size, item.name)
            }
            if (entry.skip) {
                skipped += 1
                runOnUiThread {
                    val text = getString(
                        R.string.batch_export_item_skipped, item.name, entry.fileName)
                    status = text
                    announce(text)
                }
                return@forEachIndexed
            }
            val result = runner.exportOne(
                tree, Uri.parse(item.uri), item.name, entry.fileName, job)
            results += result
            announceItem(result, index + 1, items.size)
        }
        return results
    }

    /** 逐本播报：前 3 本与最后 1 本每本都念，中间每 5 本念一次；失败一律当场念。 */
    private fun announceItem(result: BatchItemResult, index: Int, total: Int) {
        val message = if (result.ok) {
            getString(R.string.batch_export_item_done, index, result.bookName)
        } else {
            getString(
                R.string.batch_export_item_fail, index, result.bookName,
                failureLabel(result.failure))
        }
        val speak = !result.ok || index <= 3 || index % PROGRESS_STEP == 0 || index == total
        runOnUiThread {
            status = message
            if (speak) announce(message)
        }
    }

    private fun finishBatch(results: List<BatchItemResult>, abortMessage: String?) {
        phase = BatchPhase.DONE
        if (abortMessage != null) {
            summary = abortMessage
            announce(abortMessage)
            return
        }
        val failed = results.filterNot { it.ok }
        failures = failed.map {
            getString(
                R.string.batch_export_fail_row, it.bookName, failureLabel(it.failure))
        }
        val okCount = results.size - failed.size
        val base = when {
            failed.isEmpty() -> getString(R.string.batch_export_summary_clean, okCount)
            else -> getString(R.string.batch_export_summary, okCount, failed.size)
        }
        // 「跳过」策略跳掉的本数必须念出来：不念的话用户以为整批都导了。
        val withSkipped = if (skipped > 0) {
            base + "\n" + getString(R.string.batch_export_summary_skipped, skipped)
        } else {
            base
        }
        // 取消过就要说出来：不说的结果是用户以为整批导完了，实际只导到一半。
        val text = when {
            results.isEmpty() && skipped == 0 -> getString(R.string.batch_export_cancelled)
            cancelled -> getString(R.string.batch_export_cancelled_prefix, withSkipped)
            else -> withSkipped
        }
        summary = text
        status = text
        announce(text)
    }

    private fun onCancel() {
        if (phase == BatchPhase.DONE) {
            finish()
            return
        }
        cancelled = true
        status = getString(R.string.batch_export_cancelling)
        announce(status)
    }

    // ------------------------------------------------------------------ 参数

    private fun buildJob(translator: BrailleTranslator?, overwrite: Boolean = false): BatchJob {
        val plan = exportPlan()
        val header = if (format == BrailleExportFormat.BRF &&
            plan.pageNumbers && translator != null
        ) {
            headerProvider(translator)
        } else {
            null
        }
        return BatchJob(
            format = format,
            geometry = plan.geometry,
            wrapMode = storedWrapMode(),
            pageHeader = header,
            pageNumbersWanted = plan.pageNumbers,
            tableName = tableNameOf(translator),
            backTranslate = translator?.let { t -> { cells: ByteArray -> t.backTranslate(cells) } },
            overwriteExisting = overwrite,
        )
    }

    /**
     * 当期导出方案：与阅读器、拆分页同一份设置（[ExportRuntime.plan]）。
     *
     * 批量没有点显器上下文，`liveCells` 传 null：设成「跟随点显」时按 40 方
     * 排版（[ExportRuntime.FOLLOW_FALLBACK_CELLS]），而不是沿用上次的固定版面。
     */
    internal fun exportPlan(): ExportPlan =
        ExportRuntime.plan(ExportSettingsStore.load(this), liveCells = null)

    /**
     * 页眉生成器：与阅读器单本导出同一口径，只是翻译器从外面传进来。
     *
     * 「第 N 页」必须走当前翻译表正向译成点位：写死点阵等于绕开用户的表，
     * 换表之后页眉就和正文不是同一套点位了。
     */
    private fun headerProvider(translator: BrailleTranslator): (Int) -> String {
        val template = getString(R.string.braille_reader_export_page_label)
        val cache = HashMap<Int, String>()
        return { page ->
            cache.getOrPut(page) {
                val cells = translator.translate(template.format(page), 0)?.cells
                buildString {
                    cells?.forEach { byte ->
                        append((0x2800 + (byte.toInt() and 0x3F)).toChar())
                    }
                }
            }
        }
    }

    /**
     * 翻译表名：与阅读器 `translationTableName()` 同一口径。
     *
     * 缓存键里带着表名，口径一旦不同，明明是翻过的书也会被判「没翻过」。
     * 服务没就绪时给 "unknown"：那一批里明眼文字的书只能落到「未翻译」，
     * 这是实话——此刻确实没法确认缓存是哪个表翻的。
     */
    private fun tableNameOf(translator: BrailleTranslator?): String {
        val info = translator?.tableInfo ?: return "unknown"
        return "${info.id ?: ""}|${info.locale}|${info.grade}|${info.isEightDot}"
    }

    /** 折行方式：读新键，旧版本只有布尔开关时按它折算，与阅读器一致。 */
    private fun storedWrapMode(): BrailleWrapMode {
        val prefs = SettingsStore.get(this)
        val saved = prefs.getString(BrailleReaderActivity.KEY_EXPORT_WRAP_MODE, null)
        if (saved != null) {
            return BrailleWrapMode.entries.firstOrNull { it.name == saved }
                ?: BrailleWrapMode.WORD
        }
        return if (prefs.getBoolean(BrailleReaderActivity.KEY_EXPORT_WORD_WRAP, true)) {
            BrailleWrapMode.WORD
        } else {
            BrailleWrapMode.CELL
        }
    }

    private fun failureLabel(failure: BatchFailure?): String = when (failure) {
        BatchFailure.OPEN -> getString(R.string.batch_export_fail_open)
        BatchFailure.EMPTY -> getString(R.string.batch_export_fail_empty)
        BatchFailure.DECODE -> getString(R.string.batch_export_fail_decode)
        BatchFailure.NOT_TRANSLATED -> getString(R.string.batch_export_fail_not_translated)
        BatchFailure.NO_TRANSLATOR -> getString(R.string.batch_export_fail_no_translator)
        BatchFailure.WRITE -> getString(R.string.batch_export_fail_write)
        null -> ""
    }

    // ------------------------------------------------------------------ 杂项

    /** 等翻译服务绑定：最多等这么久，等不到就当它没就绪，绝不无限等。 */
    private fun awaitTranslator(timeoutMs: Long): BrailleTranslator? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            translatorManager?.getTranslator()?.let { return it }
            try {
                Thread.sleep(WAIT_SLICE_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return translatorManager?.getTranslator()
            }
        }
        return translatorManager?.getTranslator()
    }

    private fun announce(message: String) {
        window.decorView.announceForAccessibility(message)
    }

    private fun toastAndFinish(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
        finish()
    }

    internal companion object {
        const val TAG = "BatchExportActivity"
        const val TRANSLATOR_WAIT_MS = 4000L
        const val WAIT_SLICE_MS = 100L
        const val PROGRESS_STEP = 5

        /** 书架交过来的一批书：uri 与书名两个并行数组，按顺序一一对应。 */
        const val EXTRA_URIS = "com.linxi.brailleback.extra.BATCH_URIS"
        const val EXTRA_NAMES = "com.linxi.brailleback.extra.BATCH_NAMES"
        const val EXTRA_FORMAT = "com.linxi.brailleback.extra.BATCH_FORMAT"

        /** 书架侧唯一的入口：把选中书目与格式装进意图，别处不再拼 extra。 */
        internal fun intentOf(
            context: Context,
            items: List<BatchItem>,
            format: BrailleExportFormat,
        ): Intent = Intent(context, BatchExportActivity::class.java).apply {
            putStringArrayListExtra(EXTRA_URIS, ArrayList(items.map { it.uri }))
            putStringArrayListExtra(EXTRA_NAMES, ArrayList(items.map { it.name }))
            putExtra(EXTRA_FORMAT, format.name)
        }

        private fun parseItems(intent: Intent): List<BatchItem>? {
            val uris = intent.getStringArrayListExtra(EXTRA_URIS) ?: return null
            val names = intent.getStringArrayListExtra(EXTRA_NAMES) ?: return null
            if (uris.isEmpty() || uris.size != names.size) return null
            return uris.indices.map { BatchItem(uris[it], names[it]) }
        }

        private fun parseFormat(intent: Intent): BrailleExportFormat {
            val name = intent.getStringExtra(EXTRA_FORMAT) ?: return BrailleExportFormat.BRF
            return BrailleExportFormat.entries.firstOrNull {
                it.name == name && BatchFormats.supports(it)
            } ?: BrailleExportFormat.BRF
        }
    }
}

/**
 * 批量页的全部界面：一行进度、可滚动的失败清单、一个在「取消」与「关闭」之间切换的按钮。
 *
 * 不用 AlertDialog 收尾：失败清单可能有十几行，读屏在弹窗里逐行念不如留在页面上，
 * 用户听完还能用熟悉的滑动顺序回看。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BatchExportScreen(
    title: String,
    state: BatchUiState,
    cancelLabel: String,
    closeLabel: String,
    onCancel: () -> Unit,
    onClose: () -> Unit,
    onConfirm: () -> Unit = {},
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
            Text(
                text = state.summary ?: state.status,
                style = MaterialTheme.typography.bodyLarge,
            )
            // 覆盖确认：先给「继续覆盖」这一个明确动作，再给取消。
            state.confirmLabel?.let { label ->
                Button(onClick = onConfirm, modifier = Modifier.fillMaxWidth()) {
                    Text(label)
                }
            }
            state.failures.forEach { row ->
                Text(text = row, style = MaterialTheme.typography.bodyMedium)
            }
            Button(
                onClick = if (state.done) onClose else onCancel,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (state.done) closeLabel else cancelLabel)
            }
        }
    }
}
