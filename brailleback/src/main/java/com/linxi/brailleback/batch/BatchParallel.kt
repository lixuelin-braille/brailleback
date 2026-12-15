/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书级并行的调度器（纯 JVM，可单测）。
 *
 * 只做一件事：N 个 worker 从同一条队列里抢下一本，谁空谁取，每本恰好被取一次；
 * 用户点停止就没人再取新的。每本内部（翻译 → 折行 → 分卷写盘）不在这一层，
 * 那边有先后依赖，必须自己串行。
 *
 * 为什么不直接用协程：协程不产生并行，CPU 密集的活最终还是要落到
 * `Dispatchers.Default` 的线程池上；这里就是那个线程池的最小版本——
 * 固定 N 条线程 + 一个原子游标，比引入协程调度器少一层可观测的抽象。
 */

package com.linxi.brailleback.batch

import java.io.File
import java.util.concurrent.atomic.AtomicInteger

internal object BatchParallel {

    /** 并行度上限：再多也只会跟点显器与读屏抢 CPU。 */
    const val MAX_PARALLELISM = 8

    /** 并行度旋钮文件名（应用私有目录下），压测与排障用，不进用户界面。 */
    const val KNOB_FILE = "batch-parallel.txt"

    /**
     * 跑一轮队列。[parallelism] <= 1 时退化成当前线程里串行跑完。
     *
     * [stopped] 每次取新书前问一次；[runOne] 抛出的异常不会被吞——单本的容错在
     * runner 里已经收口（宽 catch），这里再吞一层只会让失败原因消失。
     */
    fun run(
        books: List<BatchBook>,
        parallelism: Int,
        stopped: () -> Boolean,
        runOne: (BatchBook) -> Unit,
    ) {
        val degree = parallelism.coerceIn(1, MAX_PARALLELISM)
        val cursor = AtomicInteger(0)
        if (degree == 1) {
            while (!stopped()) {
                val index = cursor.getAndIncrement()
                if (index >= books.size) return
                val book = books[index]
                if (book.status == BatchBookStatus.PENDING) runOne(book)
            }
            return
        }
        val workers = (1..degree).map {
            Thread {
                while (!stopped()) {
                    val index = cursor.getAndIncrement()
                    if (index >= books.size) break
                    val book = books[index]
                    if (book.status == BatchBookStatus.PENDING) runOne(book)
                }
            }
        }
        workers.forEach { it.start() }
        workers.forEach { it.join() }
    }

    /**
     * 读并行度旋钮：[dir] 下的 [KNOB_FILE]，没有或读不出来就 1（串行）。
     *
     * 默认串行是为了不改变已有行为：翻译侧 `LibLouisWrapper` 的四个 native 入口都是
     * `@Synchronized`，多 worker 只会排队等那一个锁，白占内存与调度开销。
     */
    fun readParallelism(dir: File): Int {
        val raw = runCatching {
            File(dir, KNOB_FILE).readText().trim().toInt()
        }.getOrNull() ?: return 1
        return raw.coerceIn(1, MAX_PARALLELISM)
    }
}
