/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 乐谱盲文通道入口页 —— 与「数理化翻译」并列的第二个翻译工具。
 *
 * 边界：
 * - 本页只当入口：选一份乐谱交给阅读器当「虚拟书」打开（[BrailleReaderActivity.EXTRA_MUSIC_DOC]），
 *   排版、翻页、目录、进度全部复用阅读器那一套，这里不留第二套壳；
 * - 类型嗅探是纯 JVM 的 [com.linxi.brailleback.music.MusicFileImport]，接受 .musicxml、
 *   正文是 MusicXML 的 .xml，以及整篇是简谱的 .txt；不认的文件在阅读器侧报错，本页不预判；
 * - 页面上只有两个入口：导入乐谱、符号帮助（帮助内容由 MusicTables 现算，见 SymbolHelpActivity）。
 */

package com.linxi.brailleback.help

import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.linxi.brailleback.R
import com.linxi.brailleback.bookshelf.BookKind
import com.linxi.brailleback.compose.BookshelfController

class MusicTranslateActivity : AppCompatActivity() {

    private var status by mutableStateOf<String?>(null)

    private val openScoreLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            saveAndOpen(uri)
        } else {
            announce(getString(R.string.music_import_hint))
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        setContent {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text(getString(R.string.music_title), maxLines = 1) },
                        navigationIcon = {
                            IconButton(onClick = { finish() }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = getString(R.string.compose_settings_back),
                                )
                            }
                        },
                    )
                },
            ) { padding ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(padding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { openScoreLauncher.launch(SCORE_MIMES) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(getString(R.string.music_import_document)) }

                    OutlinedButton(
                        onClick = { openSymbolHelp(this@MusicTranslateActivity, SymbolHelpActivity.SOURCE_MUSIC) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(getString(R.string.math_help_button)) }

                    Text(
                        text = getString(R.string.music_import_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    status?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
        }
    }

    /** 整份乐谱交给阅读器：先入架（类型记为乐谱），再统一跳书籍阅读页，不在这里排版。 */
    private fun saveAndOpen(uri: Uri) {
        val saved = BookshelfController.saveToolImport(this, uri, BookKind.MUSIC)
        if (saved) {
            val name = BookshelfController.resolveDisplayName(this, uri)
                ?: BookshelfController.fallbackName(uri.toString())
            announce(getString(R.string.bookshelf_import_single_done, name))
        }
        startActivity(BookshelfController.readerIntent(this, uri, BookKind.MUSIC))
        finish()
    }

    private fun announce(message: String) {
        status = message
        window.decorView.announceForAccessibility(message)
    }

    private companion object {
        /** 乐谱文件选择的 MIME：MusicXML 系、XML、纯文本简谱；再多给一个通配兜底。 */
        val SCORE_MIMES = arrayOf(
            "application/vnd.recordare.musicxml+xml",
            "application/vnd.recordare.musicxml",
            "application/xml",
            "text/xml",
            "text/plain",
            "text/*",
        )
    }
}

/** 打开符号帮助页（数理化 / 乐谱同一页，只换表）。 */
internal fun openSymbolHelp(activity: AppCompatActivity, source: String) {
    activity.startActivity(
        android.content.Intent(activity, SymbolHelpActivity::class.java)
            .putExtra(SymbolHelpActivity.EXTRA_SOURCE, source),
    )
}
