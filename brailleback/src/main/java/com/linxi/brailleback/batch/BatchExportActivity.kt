/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 批量导出页：书架里勾好几本 → 选一次输出目录 → 一本本导完，进度逐本落盘，可续跑。
 *
 * 这个页面只做四件事：等翻译服务（页码页眉和汉字版要用）、按 [BatchQueue] 逐本驱动
 * [BatchExportRunner]、把进度与结果念清楚、把「已完成到第几本」记下来。
 * 编码与写盘一行都不在这里，免得界面上又长出第二套导出逻辑。
 *
 * 为什么不并发：点显器在用户手上，批量吃满 CPU 会让点显与朗读一起卡。
 * 逐本串行 + 每本 64KB 缓冲流式写盘，是「几十本到上百本」这个量级下最稳的取舍。
 *
 * 为什么不留后台服务：进度已经落盘（[BatchProgressStore]），重新进来能接着跑，
 * 但页面销毁就等于这一批停下。退出前会明确问一句，不静默杀掉。
 */

package com.linxi.brailleback.batch

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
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
import androidx.lifecycle.lifecycleScope
import com.googlecode.eyesfree.braille.translate.BrailleTranslator
import com.googlecode.eyesfree.utils.SettingsStore
import com.linxi.brailleback.BrailleExportFormat
import com.linxi.brailleback.BrailleReaderActivity
import com.linxi.brailleback.BrailleWrapMode
import com.linxi.brailleback.R
import com.linxi.brailleback.TranslatorManager
import com.linxi.brailleback.export.DuplicatePolicy
import com.linxi.brailleback.export.ExportPlan
import com.linxi.brailleback.export.ExportRuntime
import com.linxi.brailleback.export.ExportSettingsStore
import com.linxi.brailleback.export.PlannedName

import java.io.File

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 批量的三个阶段：还没开始 / 正在导 / 停下来等用户看结果。 */
private enum class BatchPhase { IDLE, RUNNING, DONE }

/** 一本书的入参：uri 用来读，name 用来拼文件名与播报。 */
internal data class BatchItem(val uri: String, val name: String)

/** 页面状态，全部由 Activity 一次算好交给 Compose，界面层不读偏好。 */
internal data class BatchUiState(
    val status: String,
    val failures: List<String> = emptyList(),
    val done: Boolean = false,
    val running: Boolean = false,
    val summary: String? = null,
    /** 覆盖确认：非空时页面上多一个「继续覆盖」按钮，文案已含将被覆盖的文件名。 */
    val confirmLabel: String? = null,
    /** 有上次进度时给「继续」按钮（点了接着跑剩下的）。 */
    val resumeLabel: String? = null,
    /** 正在跑时给「停止」按钮（点过后当前这本做完就停）。 */
    val stopLabel: String? = null,
)

// 批量页这一版又接了分批让位、预估、前台服务挂载三件小事，函数数到 32；
// 结构上仍是一个页面一个类，拆开反而要多传一堆状态，这里显式压掉计数规则。
@Suppress("TooManyFunctions", "ExplicitGarbageCollectionCall")
class BatchExportActivity : AppCompatActivity() {

    private var phase by mutableStateOf(BatchPhase.IDLE)
    private var status by mutableStateOf("")
    private var failures by mutableStateOf<List<String>>(emptyList())
    private var summary by mutableStateOf<String?>(null)
    private var confirmLabel by mutableStateOf<String?>(null)
    private var resumeLabel by mutableStateOf<String?>(null)

    /** 剩余时间那一句（跑够 5 本才出现），和状态行一起念。 */
    private var etaText by mutableStateOf<String?>(null)

    /** 用户点了停止：当前这本做完就收尾，已完成的绝不回滚。 */
    @Volatile private var stopRequested = false

    private var translatorManager: TranslatorManager? = null
    private var items: List<BatchItem> = emptyList()
    private var format: BrailleExportFormat = BrailleExportFormat.BRF

    /** 队列台账：谁做完了、谁失败、产物叫什么，全部在 [BatchQueue] 里，落盘靠 [store]。 */
    private var queue = BatchQueue()
    private var store: BatchProgressStore? = null

    /** 「跳过」策略跳掉的书（按 uri 记，汇总时算进跳过数而不是成功数）。 */
    private val skippedUris = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 输出目录里已被占用的文件名（含本次刚写出的分卷），跨本共享，防批内撞名。 */
    private val openedNames = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 并发度：1 = 现在的逐本串行；>1 = 书级并行（每本书内部仍串行）。 */
    @Volatile private var parallelism = 1

    /** 队列与台账的互斥：多 worker 同时落状态时必须串行。 */
    private val queueLock = Any()

    /** 页面已经销毁：跑批线程继续跑（前台服务兜着），但不再碰界面/播报。 */
    @Volatile private var destroyed = false

    /** 一批多少本（导出设置里可调，默认 40）：超过就自动分几批，批间不停。 */
    private var batchSize = 40

    private var tree: Uri? = null

    /** 覆盖确认要用的现场：已算好的清单、会被覆盖的文件名、以及等待继续的翻译器。 */
    private var pendingPlanned: List<PlannedName> = emptyList()
    private var pendingConflicts: List<String> = emptyList()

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
        store = BatchProgressStore(File(filesDir, BatchProgressStore.FILE_NAME))
        queue = BatchQueue.resume(
            selected = items.map { it.uri to it.name },
            previous = store?.load().orEmpty(),
        )
        skippedUris.clear()
        restoreTree()

        batchSize = ExportSettingsStore.load(this).batchSize.coerceAtLeast(1)
        status = when {
            // 从通知点回来：这批还在跑，直接把界面挂上去看实时进度
            intent.getBooleanExtra(EXTRA_ATTACH, false) && BatchRunTracker.running ->
                getString(
                    R.string.batch_export_progress,
                    BatchRunTracker.currentIndex.coerceAtLeast(1),
                    BatchRunTracker.total,
                    BatchRunTracker.currentName,
                )
            queue.doneCount > 0 -> getString(R.string.batch_export_resume_hint, queue.doneCount)
            else -> getString(R.string.batch_export_choosing_dir)
        }
        if (BatchRunTracker.running) {
            phase = BatchPhase.RUNNING
            startProgressPolling()
        }
        resumeLabel = if (queue.doneCount > 0 && queue.remainingCount > 0) {
            getString(R.string.batch_export_resume_action, queue.remainingCount)
        } else {
            null
        }
        setContent {
            BatchExportScreen(
                title = getString(R.string.batch_export_title),
                state = uiState(),
                cancelLabel = getString(R.string.batch_export_cancel),
                closeLabel = getString(R.string.batch_export_close),
                onCancel = ::onStopBatch,
                onClose = { finish() },
                onConfirm = ::onConfirmOverwrite,
                onResume = ::onResumeBatch,
            )
        }
        installBackGuard()

        // 没有上次进度就直接选目录；有进度时等用户点「继续」。
        if (savedInstanceState == null && queue.doneCount == 0) treeLauncher.launch(null)
    }

    override fun onDestroy() {
        destroyed = true
        // 有前台服务在跑就让它跑完：页面销毁不再等于任务中止（锁屏、按返回都走这条路）。
        // 真正中止只有两种：用户点停止、或在通知上点取消。
        if (BatchRunTracker.running && pendingConflicts.isNotEmpty()) {
            // 覆盖确认挂起、尚未真正开跑：清单线程已退出，没有在跑的书；
            // 兜底回收状态板与前台服务，避免通知常驻、服务不退出。
            stopRequested = true
            translatorManager?.shutdown()
            BatchRunTracker.stop()
            BatchExportService.stop(this)
        } else if (!BatchRunTracker.running) {
            stopRequested = true
            translatorManager?.shutdown()
        }
        translatorManager = null
        super.onDestroy()
    }

    private fun uiState(): BatchUiState = BatchUiState(
        status = status,
        failures = failures,
        done = phase == BatchPhase.DONE,
        running = phase == BatchPhase.RUNNING,
        summary = summary,
        confirmLabel = confirmLabel,
        resumeLabel = resumeLabel,
        stopLabel = if (phase == BatchPhase.RUNNING) {
            getString(R.string.batch_export_stop)
        } else {
            null
        },
    )

    /**
     * 退出拦截：正在跑时按返回，先问一句再走。
     *
     * 静默退出是最糟的形态——用户以为还在跑，回来发现只导了几本。
     * 问的这一句同时告诉他「已完成的会记下来，下次能接着跑」。
     */
    private fun installBackGuard() {
        onBackPressedDispatcher.addCallback(this) {
            if (phase == BatchPhase.RUNNING) {
                askLeave()
            } else {
                finish()
            }
        }
    }

    private fun askLeave() {
        val text = getString(R.string.batch_export_exit_message, queue.doneCount)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.batch_export_exit_title))
            .setMessage(text)
            .setPositiveButton(getString(R.string.batch_export_exit_stay)) { dialog, _ -> dialog.dismiss() }
            .setNegativeButton(getString(R.string.batch_export_exit_leave)) { dialog, _ ->
                dialog.dismiss()
                stopRequested = true
                finish()
            }
            .show()
    }

    // ------------------------------------------------------------------ 选目录

    /** 上次的导出目录能恢复就直接用，省掉重进批量页还要重新点一次目录。 */
    private fun restoreTree() {
        val saved = ExportSettingsStore.load(this).exportDir
        if (saved.isBlank()) return
        tree = runCatching { Uri.parse(saved) }.getOrNull()
    }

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
        tree = uri
        startRun()
    }

    /** 用户点「继续」：有目录就接着跑，没有就先选目录。 */
    private fun onResumeBatch() {
        resumeLabel = null
        if (tree == null) {
            status = getString(R.string.batch_export_choosing_dir)
            announce(status)
            treeLauncher.launch(null)
        } else {
            startRun()
        }
    }

    // ------------------------------------------------------------------ 跑批

    private fun startRun() {
        val dir = tree ?: return
        stopRequested = false
        phase = BatchPhase.RUNNING
        BatchRunTracker.start(queue.books.size, batchSize)
        BatchExportService.start(this)
        status = getString(R.string.batch_export_preparing)
        announce(status)
        Thread { planAndRun(dir) }.start()
    }

    /** 挂到正在跑的这一批上：每半秒读一次计时板，界面说的就是服务通知说的。 */
    private fun startProgressPolling() {
        lifecycleScope.launch {
            while (!destroyed && BatchRunTracker.running) {
                delay(POLL_MS)
                val index = BatchRunTracker.currentIndex.coerceAtLeast(1)
                status = getString(
                    R.string.batch_export_progress,
                    index,
                    BatchRunTracker.total,
                    BatchRunTracker.currentName,
                )
            }
        }
    }

    /**
     * 第一批：算清单 → 撞名要不要覆盖 → 开跑。
     *
     * 清单必须在写第一个文件之前定死：同名三策略、跳过计数、以及「一次列全将被覆盖的文件」
     * 都靠它。覆盖确认只问一次，不是每本弹一次。
     */
    private fun planAndRun(dir: Uri) {
        val translator = awaitTranslator(TRANSLATOR_WAIT_MS)
        if (BatchFormats.needsTranslator(format) && translator == null) {
            runOnUiThread { finishBatch(getString(R.string.batch_export_no_translator)) }
            return
        }
        val plan = exportPlan()
        if (format == BrailleExportFormat.BRF && plan.pageNumbers && translator == null) {
            runOnUiThread { announce(getString(R.string.batch_export_no_page_numbers)) }
        }
        val runner = BatchExportRunner(this)
        val policy = DuplicatePolicy.of(ExportSettingsStore.load(this).duplicatePolicy)
        val pending = queue.books.filter { it.status == BatchBookStatus.PENDING }
        val desired = pending.map { BatchNames.fileName(it.name, format, it.name) }
        val planned = BatchNames.plan(desired, runner.existingNames(dir), policy)
        val conflicts = planned.filter { it.conflict }.map { it.fileName }.distinct()
        if (policy == DuplicatePolicy.OVERWRITE && conflicts.isNotEmpty()) {
            runOnUiThread { askOverwrite(planned, conflicts) }
            return
        }
        runQueue(dir, planned, translator, policy)
    }

    /**
     * 覆盖前问一次：把将被覆盖的文件名逐个念出来 + 念总数，用户点「继续覆盖」才真写。
     *
     * 为什么不在后台自己决定：覆盖不可逆，念完文件名再点一下，
     * 用户至少有一次机会发现「这本我还没想重导」。批次内也只问这一次。
     */
    private fun askOverwrite(planned: List<PlannedName>, conflicts: List<String>) {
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
        val dir = tree ?: return
        confirmLabel = null
        phase = BatchPhase.RUNNING
        val planned = pendingPlanned
        // 确认已通过：挂起现场清空，pendingConflicts 不再作为「等待确认」的标记。
        pendingPlanned = emptyList()
        pendingConflicts = emptyList()
        Thread {
            val translator = awaitTranslator(TRANSLATOR_WAIT_MS)
            runQueue(dir, planned, translator, DuplicatePolicy.OVERWRITE)
        }.start()
    }

    /**
     * 队列主循环：默认逐本串行；[parallelism] > 1 时书级并行（每本内部仍串行）。
     *
     * 停止不回滚：用户点停止时，当前这本写完就退出循环，已 DONE 的保持 DONE。
     * 退出页面同理（`stopRequested`），下次进来按台账接着跑，不重复导出。
     */
    @Suppress("TooGenericExceptionCaught")
    private fun runQueue(
        dir: Uri,
        planned: List<PlannedName>,
        translator: BrailleTranslator?,
        policy: DuplicatePolicy,
    ) {
        val runner = BatchExportRunner(this)
        val job = buildJob(translator, overwrite = policy == DuplicatePolicy.OVERWRITE, policy = policy)
        openedNames.clear()
        openedNames += runner.existingNames(dir)
        val names = plannedByUri(planned)
        val total = queue.books.size
        val books = queue.books.toList()
        parallelism = BatchParallel.readParallelism(filesDir)
        // 逐本串行（默认）与书级并行共用同一段调度：谁是下一个没做完的由 BatchParallel 决定，
        // 每本内部（翻译 → 逐页折行 → 分卷写盘）仍然是一条线，分页/分卷有先后依赖。
        BatchParallel.run(books, parallelism, stopped = { stopRequested }) { book ->
            runOne(book, dir, names, runner, job, total)
        }
        runOnUiThread {
            val stopped = stopRequested || queue.remainingCount > 0
            if (!stopped) store?.clear()
            finishBatch(if (stopped) stopText() else null)
        }
    }

    /** 跑一本：播报开头 → 导 → 落状态 → 落盘。单本的异常在 runner 里已经收口。 */
    private fun runOne(
        book: BatchBook,
        dir: Uri,
        names: Map<String, PlannedName>,
        runner: BatchExportRunner,
        job: BatchJob,
        total: Int,
    ) {
        val index = queue.indexOf(book.uri) + 1
        enterBatch(index, total)
        BatchRunTracker.beginBook(index, book.name, batchSize)
        val startedAt = System.nanoTime()
        runOnUiThread {
            status = getString(R.string.batch_export_progress, index, total, book.name)
            announce(status)
        }
        synchronized(queueLock) {
            queue = queue.update(book.uri, BatchBookStatus.EXPORTING)
        }
        val entry = names[book.uri] ?: PlannedName(BatchNames.fileName(book.name, format, book.name))
        val result = runner.exportOne(dir, Uri.parse(book.uri), book.name, entry, job, taken = openedNames)
        val seconds = (System.nanoTime() - startedAt) / 1_000_000_000.0
        synchronized(queueLock) {
            settle(book, result, index, total)
            store?.save(queue)
            BatchRunTracker.finishBook(seconds, ok = result.ok, skippedBook = result.skipped)
        }
    }

    /**
     * 进入新的一批：播一句「第 2 批，共 3 批，继续」，然后主动让一下。
     *
     * 让位是刻意做的：连续跑几十本之后系统会盯着「占内存又不在前台」的进程，
     * 这里给一次短睡 + 一次 GC，把这一批的临时对象先还回去，比一口气跑到底更不容易被回收。
     */
    private fun enterBatch(index: Int, total: Int) {
        if (index <= 1 || (index - 1) % batchSize != 0) return
        val batch = BatchRunTracker.batchIndexOf(index, batchSize)
        val count = BatchRunTracker.batchCountOf(total, batchSize)
        val message = getString(R.string.batch_export_batch_progress, batch, count)
        runOnUiThread {
            status = message
            announce(message)
        }
        try {
            Thread.sleep(BATCH_GAP_MS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        System.gc()
    }

    /** 落一本的结果：三种状态 + 一次播报。 */
    private fun settle(book: BatchBook, result: BatchItemResult, index: Int, total: Int) {
        queue = when {
            result.skipped -> {
                skippedUris += book.uri
                queue.update(book.uri, BatchBookStatus.DONE)
            }
            result.ok -> queue.update(book.uri, BatchBookStatus.DONE, outputs = result.outputs)
            else -> queue.update(book.uri, BatchBookStatus.FAILED, failure = result.failure)
        }
        val message = when {
            result.skipped -> getString(
                R.string.batch_export_item_skipped, book.name,
                BatchNames.fileName(book.name, format, book.name))
            result.ok -> getString(R.string.batch_export_item_done, index, book.name)
            else -> getString(
                R.string.batch_export_item_fail, index, book.name, result.failure?.label(this).orEmpty())
        }
        val eta = etaLine()
        val speak = !result.ok || index <= 3 || index % PROGRESS_STEP == 0 || index == total
        runOnUiThread {
            status = message
            if (speak) announce(if (eta == null) message else "$message，$eta")
            etaText = eta
        }
    }

    /**
     * 收尾：给三计数（成功 / 失败 / 跳过）+ 失败清单逐条。
     *
     * [abortMessage] 非空表示这轮提前结束（停止、退出、服务没就绪），
     * 此时先说「已停下，还剩几本」，再给三计数——用户最需要知道的是「还能接着跑」。
     */
    private fun finishBatch(abortMessage: String?) {
        phase = BatchPhase.DONE
        queue = queue.copy(books = queue.books.map {
            if (it.status == BatchBookStatus.EXPORTING) {
                it.copy(status = BatchBookStatus.PENDING)
            } else {
                it
            }
        })
        val counts = queue.summary(skippedUris)
        failures = queue.failures().map {
            getString(R.string.batch_export_fail_row, it.first, it.second.label(this))
        }
        val base = getString(
            R.string.batch_export_counts, counts.success, counts.failed, counts.skipped)
        summary = if (abortMessage != null) "$abortMessage\n$base" else base
        status = summary ?: base
        resumeLabel = if (queue.remainingCount > 0) {
            getString(R.string.batch_export_resume_action, queue.remainingCount)
        } else {
            null
        }
        announce(status)
        BatchRunTracker.stop()
        BatchExportService.notifyDone(
            this,
            getString(R.string.batch_service_done_title),
            getString(R.string.batch_service_done, counts.success, counts.failed, counts.skipped),
        )
        BatchExportService.stop(this)
    }

    /** 剩余时间那一句：样本不足 5 本返回 null（第一本的耗时不代表均值）。 */
    private fun etaLine(): String? {
        val remaining = BatchRunTracker.remainingSeconds() ?: return null
        return getString(
            R.string.batch_export_eta,
            BatchRunTracker.remaining(),
            BatchRunTracker.minutesOf(remaining),
        )
    }

    /** 停止 / 退出时的第一句话：已完成几本、还剩几本、能不能接着跑。 */
    private fun stopText(): String = getString(
        R.string.batch_export_stopped, queue.doneCount, queue.remainingCount)

    private fun onStopBatch() {
        if (phase == BatchPhase.DONE) {
            finish()
            return
        }
        if (phase != BatchPhase.RUNNING) {
            finish()
            return
        }
        stopRequested = true
        BatchRunTracker.stopped = true
        status = getString(R.string.batch_export_cancelling)
        announce(status)
    }

    /** 队列里的书 → 批前算好的文件名。顺序在两处都跟着 `queue.books`，不会串位。 */
    private fun plannedByUri(planned: List<PlannedName>): Map<String, PlannedName> {
        val pending = queue.books.filter { it.status == BatchBookStatus.PENDING }
        return pending.mapIndexedNotNull { index, book ->
            planned.getOrNull(index)?.let { book.uri to it }
        }.toMap()
    }

    // ------------------------------------------------------------------ 参数

    private fun buildJob(
        translator: BrailleTranslator?,
        overwrite: Boolean = false,
        policy: DuplicatePolicy = DuplicatePolicy.RENAME,
    ): BatchJob {
        val plan = exportPlan()
        val header = if (format == BrailleExportFormat.BRF &&
            plan.pageNumbers && translator != null
        ) {
            headerProvider(translator)
        } else {
            null
        }
        val values = ExportSettingsStore.load(this)
        return BatchJob(
            format = format,
            geometry = plan.geometry,
            wrapMode = storedWrapMode(),
            pageHeader = header,
            pageNumbersWanted = plan.pageNumbers,
            tableName = tableNameOf(translator),
            backTranslate = translator?.let { t -> { cells: ByteArray -> t.backTranslate(cells) } },
            translate = translator?.let { t -> { text: String -> translateBook(text, t) } },
            overwriteExisting = overwrite,
            volumePages = volumePagesOf(values.splitMode, values.volumeLimit, plan),
            nameRule = values.nameRule,
            policy = policy,
        )
    }

    /**
     * 单本分卷阈值（页）：按页拆直接用设置值；按方数拆就折成一页容量，
     * 拿「每卷方数 ÷ 每页方数」当页数上限。两者都是「这本书超过多少就出下一卷」。
     */
    private fun volumePagesOf(splitMode: String, limit: Int, plan: ExportPlan): Int {
        if (limit <= 0) return 0
        return if (ExportRuntime.splitUnit(splitMode) == ExportRuntime.SplitUnitKey.CELLS) {
            val perPage = (plan.geometry.columns * plan.geometry.linesPerPage).coerceAtLeast(1)
            (limit / perPage).coerceAtLeast(1)
        } else {
            limit
        }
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

    /**
     * 整本明文 → 盲文阅读流。翻不完就返回 null（这本记 TRANSLATE），绝不导半本书。
     *
     * 停止按钮在翻译阶段也认：每段开翻前问一次 [stopRequested]，
     * 点了停止就把这本书当「这本没做完」，进度里仍是待做，下次接着来。
     */
    private fun translateBook(text: String, translator: BrailleTranslator): String? {
        val result = BatchTranslator.translate(
            text = text,
            translate = { paragraph -> translator.translate(paragraph, -1, false)?.cells },
            cancelled = { stopRequested },
        )
        if (stopRequested) return null
        return if (result.ok) result.stream else null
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
        if (destroyed) return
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

        /** 批与批之间的让位时长：短睡一下给系统回收的时间，用户几乎察觉不到。 */
        const val BATCH_GAP_MS = 500L
        const val POLL_MS = 500L

        /** 从通知点回来时带这个：不重选目录、直接挂到正在跑的那批。 */
        const val EXTRA_ATTACH = "com.linxi.brailleback.extra.BATCH_ATTACH"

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
 * 批量页的全部界面：一行进度、可滚动的失败清单、以及按阶段出现的按钮。
 *
 * 不用 AlertDialog 收尾：失败清单可能有十几行，读屏在弹窗里逐行念不如留在页面上，
 * 用户听完还能用熟悉的滑动顺序回看。按钮顺序固定为「继续覆盖 → 继续上次 → 停止 → 关闭」，
 * 免得同一位置上按钮语义随阶段乱跳。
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
    onResume: () -> Unit = {},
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
            // 有上次进度：接着跑剩下的（已完成的不会重做）。
            state.resumeLabel?.let { label ->
                Button(onClick = onResume, modifier = Modifier.fillMaxWidth()) {
                    Text(label)
                }
            }
            state.failures.forEach { row ->
                Text(text = row, style = MaterialTheme.typography.bodyMedium)
            }
            state.stopLabel?.let { label ->
                Button(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                    Text(label)
                }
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
