/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 批量导出的队列状态机（纯 JVM，不碰 Android）。
 *
 * 原来批量是「进来就一把跑完」：所有书都只在内存里排队，进度不落盘，退出即丢，
 * 也没法续跑。这里把「跑什么、跑到哪、哪本失败、成功失败跳过各几本」抽成纯数据，
 * 好处是状态迁移可单测（`BatchQueueTest`），Activity 只负责把它接到界面与线程上。
 *
 * 三条硬规则：
 * 1. 一本一本串行走，单本失败只标自己 FAILED，不牵连后面（失败隔离）；
 * 2. 续跑幂等：重新算队列时 DONE 的不再排队，跑第二遍不会重复导出（幂等）；
 * 3. 停止不回滚：已 DONE 的保持 DONE，只有 PENDING 的留待下次。
 */

package com.linxi.brailleback.batch

/** 单本在队列里的状态。`EXPORTING` 只用于界面显示，落盘一律按 PENDING 处理（断电重来）。 */
internal enum class BatchBookStatus { PENDING, EXPORTING, DONE, FAILED }

/**
 * 队列里的一本。
 *
 * [outputs] 是这本产出的文件名（分卷会有多个）；[failure] 只在 FAILED 时有值。
 */
internal data class BatchBook(
    val uri: String,
    val name: String,
    val status: BatchBookStatus = BatchBookStatus.PENDING,
    val failure: BatchFailure? = null,
    val outputs: List<String> = emptyList(),
) {
    /** 落盘时 `EXPORTING` 退回 `PENDING`：进程被杀后不该以为自己还在做。 */
    val persistedStatus: BatchBookStatus
        get() = if (status == BatchBookStatus.EXPORTING) BatchBookStatus.PENDING else status
}

/** 末尾汇总的三个数字。跳过 = 同名冲突按「跳过」策略没导出的本数。 */
internal data class BatchSummary(val success: Int, val failed: Int, val skipped: Int) {
    val total: Int get() = success + failed + skipped
}

/**
 * 一条队列。不可变：每次状态变化都产出新实例，界面据此重绘，也方便比对。
 */
internal data class BatchQueue(val books: List<BatchBook> = emptyList()) {

    /** 已完成（含之前批次已完成）的本数——续跑提示要用它。 */
    val doneCount: Int get() = books.count { it.status == BatchBookStatus.DONE }

    /**
     * 还剩几本没做完：PENDING + FAILED（失败的下次续跑会重试，所以也算「剩下」）。
     * 用于「已停止：还剩 N 本」与「继续上次（还剩 N 本）」，两个数字口径必须一致。
     */
    val remainingCount: Int
        get() = books.count { it.status == BatchBookStatus.PENDING || it.status == BatchBookStatus.FAILED }

    /** 是否已经没什么可做的了。 */
    val isFinished: Boolean get() = books.none { it.status == BatchBookStatus.PENDING }

    /** 下一本要做的：取第一个 PENDING。失败的本不自动重试，靠用户再点一次续跑。 */
    fun nextPending(): BatchBook? = books.firstOrNull { it.status == BatchBookStatus.PENDING }

    fun indexOf(uri: String): Int = books.indexOfFirst { it.uri == uri }

    /** 改一本的状态；uri 不在队列里时原样返回（幂等，不抛）。 */
    fun update(
        uri: String,
        status: BatchBookStatus,
        failure: BatchFailure? = null,
        outputs: List<String> = emptyList(),
    ): BatchQueue {
        val index = indexOf(uri)
        if (index < 0) return this
        val old = books[index]
        val updated = old.copy(status = status, failure = failure, outputs = outputs)
        if (updated == old) return this
        return copy(books = books.toMutableList().also { it[index] = updated })
    }

    /** 汇总：成功 / 失败 / 跳过。跳过的本按 DONE 记状态，但计入 skipped，不进 success。 */
    fun summary(skippedUris: Set<String> = emptySet()): BatchSummary {
        var success = 0
        var failed = 0
        var skipped = 0
        books.forEach { book ->
            when {
                book.status == BatchBookStatus.DONE && book.uri in skippedUris -> skipped++
                book.status == BatchBookStatus.DONE -> success++
                book.status == BatchBookStatus.FAILED -> failed++
                else -> Unit
            }
        }
        return BatchSummary(success, failed, skipped)
    }

    /**
     * 失败清单，按队列顺序：书名 + 原因。界面逐条朗读用，所以每条自己带全书名，
     * 不依赖用户记住上下文。
     */
    fun failures(): List<Pair<String, BatchFailure>> =
        books.filter { it.status == BatchBookStatus.FAILED }
            .mapNotNull { book -> book.failure?.let { book.name to it } }

    /** 已导出的文件名清单（分卷展开），压测时核对产物用。 */
    fun outputs(): List<String> = books.flatMap { it.outputs }

    companion object {
        /**
         * 把「上次进度 + 本次选中的书」拼成一条可续跑的队列。
         *
         * 规则：[previous] 里能按 uri 对上、且状态是 DONE 的，沿用 DONE（不重做）；
         * 其余一律 PENDING。上次 FAILED 的这次重试——失败往往是一次性的（文件被占用、
         * 翻译服务刚起来），不该让用户自己去挑。
         */
        fun resume(
            selected: List<Pair<String, String>>,
            previous: List<BatchBook> = emptyList(),
        ): BatchQueue {
            val done = previous.filter { it.status == BatchBookStatus.DONE }.associateBy { it.uri }
            val books = selected.map { (uri, name) ->
                val old = done[uri]
                if (old == null) {
                    BatchBook(uri, name)
                } else {
                    BatchBook(uri, name, BatchBookStatus.DONE, outputs = old.outputs)
                }
            }
            return BatchQueue(books)
        }
    }
}
