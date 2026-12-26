/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 拍照识字（OCR）入口页：图片进、文字出，再交给阅读器按盲文读。
 *
 * 三条进入方式：
 * - 工具箱「拍照识字」：拍照 / 从相册选；
 * - 别的应用「用其他应用打开」或「分享」一张图片（ACTION_VIEW / ACTION_SEND，类型 image 系列）；
 * - 结果页的「用阅读器打开」把识别文本写成缓存 txt，走既有 EXTRA_URI 通道。
 *
 * 边界：
 * - 只做「一张图 → 文本」，不碰 PDF 逐页、不做 epub 图片章节（那是后续阶段）；
 * - 不落盘原图，拍到的照片只留在 cacheDir/ocr/ 下临时用；
 * - 识别在 Dispatchers.Default，界面只收结果，不在主线程摸 ONNX。
 *
 * 无障碍：
 * - 状态行走 liveRegion，识别开始/完成会被读屏主动播报；
 * - 结果文本可聚焦、可选中，读屏能逐行读；
 * - 按钮都是整行大按钮，不画图标。
 */

package com.linxi.brailleback.ocr

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.linxi.brailleback.BrailleReaderActivity
import com.linxi.brailleback.R
import com.linxi.brailleback.compose.ShelfTextStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class OcrCaptureActivity : AppCompatActivity() {

    private sealed interface UiState {
        data object Idle : UiState
        data object Working : UiState
        data object Cancelled : UiState
        data class Done(val result: OcrResult, val text: String, val lowConfidence: Int) : UiState
        data class Failed(val message: String) : UiState
    }

    private var state by mutableStateOf<UiState>(UiState.Idle)
    private var engine: OcrEngine? = null
    private var job: Job? = null

    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) cameraUri?.let { recognize(it) }
    }

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) recognize(uri)
    }

    private var cameraUri: Uri? = null

    /** 本次待识别的相机临时照片；取消 / 退出时删除，转交阅读器后的 txt 不在此列。 */
    private var pendingCameraFile: File? = null

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            Scaffold(
                topBar = {
                    TopAppBar(title = { Text(getString(R.string.ocr_title)) })
                },
            ) { padding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val working = state is UiState.Working
                    Button(
                        onClick = { launchCamera() },
                        enabled = !working,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(getString(R.string.ocr_action_camera)) }
                    Button(
                        onClick = { pickImage.launch("image/*") },
                        enabled = !working,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(getString(R.string.ocr_action_gallery)) }

                    if (working) {
                        OutlinedButton(
                            onClick = { cancelRecognition() },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(getString(R.string.ocr_cancel)) }
                    }

                    val status = statusText(state)
                    if (status.isNotEmpty()) {
                        Text(
                            text = status,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }

                    when (val s = state) {
                        is UiState.Done -> {
                            if (s.lowConfidence > 0) {
                                Text(
                                    text = getString(R.string.ocr_low_confidence, s.lowConfidence),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            Text(
                                text = s.text,
                                modifier = Modifier
                                    .fillMaxWidth(),
                            )
                            Button(
                                onClick = { openInReader(s.text) },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(getString(R.string.ocr_open_reader)) }
                            Button(
                                onClick = { saveToShelf(s.text) },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(getString(R.string.ocr_save_shelf)) }
                            TextButton(
                                onClick = { copyText(s.text) },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(getString(R.string.ocr_copy)) }
                        }
                        else -> Unit
                    }
                }
            }
        }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onDestroy() {
        job?.cancel()
        cleanupPendingCamera()
        engine?.close()
        engine = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // 入口
    // ------------------------------------------------------------------

    private fun handleIntent(intent: Intent?) {
        val uri = imageUriOf(intent) ?: return
        recognize(uri)
    }

    private fun imageUriOf(intent: Intent?): Uri? {
        if (intent == null) return null
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
            else -> null
        } ?: return null
        val type = intent.type ?: contentResolver.getType(uri)
        if (type?.startsWith("image/") == true) return uri
        val ext = uri.lastPathSegment?.substringAfterLast('.')?.lowercase().orEmpty()
        return if (ext in IMAGE_EXT) uri else null
    }

    private fun launchCamera() {
        val dir = File(cacheDir, OCR_DIR).apply { mkdirs() }
        val file = File(dir, "camera-${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        cameraUri = uri
        pendingCameraFile = file
        try {
            takePicture.launch(uri)
        } catch (e: android.content.ActivityNotFoundException) {
            Log.w(TAG, "打不开相机：${e.message}")
            Toast.makeText(this, R.string.ocr_camera_failed, Toast.LENGTH_LONG).show()
        }
    }

    // ------------------------------------------------------------------
    // 识别
    // ------------------------------------------------------------------

    private fun recognize(uri: Uri) {
        job?.cancel()
        state = UiState.Working
        job = lifecycleScope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    val bitmap = decode(uri)
                    val ocr = engine().run(bitmap)
                    bitmap.recycle()
                    ocr
                }
            }
            // 取消后回调不再覆盖界面状态：旧协程收尾时直接退出。
            if (!isActive) return@launch
            result.fold(
                onSuccess = { ocr ->
                    // 识别出结果后相机 jpg 中间件即删；转交阅读器的 txt 不在此列。
                    cleanupPendingCamera()
                    state = if (ocr.isEmpty) {
                        UiState.Failed(getString(R.string.ocr_empty))
                    } else {
                        UiState.Done(ocr, OcrReaderText.of(ocr), OcrReaderText.lowConfidenceCount(ocr))
                    }
                },
                onFailure = { e ->
                    Log.w(TAG, "识别失败 uri=$uri", e)
                    state = UiState.Failed(getString(R.string.ocr_failed, e.message ?: ""))
                },
            )
        }
    }

    /** 取消识别：停掉协程、清掉待识别的相机临时照片，播报已取消。 */
    private fun cancelRecognition() {
        job?.cancel()
        cleanupPendingCamera()
        state = UiState.Cancelled
        announceCancelled()
    }

    /** 删掉本次待识别的相机 jpg；已转交阅读器的 txt 由阅读器读取，不在此处清理。 */
    private fun cleanupPendingCamera() {
        pendingCameraFile?.let { runCatching { it.delete() } }
        pendingCameraFile = null
    }

    private fun announceCancelled() {
        window.decorView.announceForAccessibility(getString(R.string.ocr_cancelled))
    }

    private fun engine(): OcrEngine {
        engine?.let { return it }
        return OcrEngine(applicationContext).also { engine = it }
    }

    /** 解码到最长边 [MAX_SIDE]：原图 4000 像素级只会白烧内存，识别精度靠的是有效像素密度。 */
    private fun decode(uri: Uri): Bitmap {
        val source = ImageDecoder.createSource(contentResolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            val longest = maxOf(w, h)
            if (longest > MAX_SIDE) {
                val scale = MAX_SIDE.toFloat() / longest
                decoder.setTargetSize((w * scale).toInt(), (h * scale).toInt())
            }
        }
    }

    // ------------------------------------------------------------------
    // 结果
    // ------------------------------------------------------------------

    private fun openInReader(text: String) {
        try {
            val dir = File(cacheDir, OCR_DIR).apply { mkdirs() }
            val file = File(dir, "ocr-${System.currentTimeMillis()}.txt")
            file.writeText(text, Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(this, BrailleReaderActivity::class.java).apply {
                putExtra(BrailleReaderActivity.EXTRA_URI, uri.toString())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (e: java.io.IOException) {
            Log.w(TAG, "转交阅读器失败：${e.message}")
            Toast.makeText(this, R.string.ocr_open_reader_failed, Toast.LENGTH_LONG).show()
        } catch (e: IllegalArgumentException) {
            // FileProvider 的 authorities 与 manifest 不一致时抛这个。
            Log.w(TAG, "转交阅读器失败：${e.message}")
            Toast.makeText(this, R.string.ocr_open_reader_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun copyText(text: String) {
        val clipboard = getSystemService(Activity.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText(getString(R.string.ocr_title), text))
        Toast.makeText(this, R.string.ocr_copied, Toast.LENGTH_SHORT).show()
    }

    /** 存进书架：以后从书架点开就是阅读器，不用再拍一次。 */
    private fun saveToShelf(text: String) {
        val saved = ShelfTextStore.save(this, ShelfTextStore.defaultName(this), text)
        Toast.makeText(
            this,
            if (saved != null) R.string.ocr_saved_shelf else R.string.ocr_saved_shelf_failed,
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun statusText(s: UiState): String = when (s) {
        UiState.Idle -> getString(R.string.ocr_hint)
        UiState.Working -> getString(R.string.ocr_working)
        UiState.Cancelled -> getString(R.string.ocr_cancelled)
        is UiState.Done -> getString(R.string.ocr_stats, s.result.lines.size, s.result.elapsedMs / 1000.0)
        is UiState.Failed -> s.message
    }

    private companion object {
        const val TAG = "OcrCapture"

        /** 拍到的照片与识别文本都落在这个 cacheDir 子目录，FileProvider 单独暴露它。 */
        const val OCR_DIR = "ocr"

        /** 长边上限：small 档的检测长边本来就是 960，再大只是多烧内存。 */
        const val MAX_SIDE = 2000

        val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif")
    }
}
