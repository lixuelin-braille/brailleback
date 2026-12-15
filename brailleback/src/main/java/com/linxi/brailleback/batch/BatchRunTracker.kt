package com.linxi.brailleback.batch

/**
 * 批量跑批的共享进度板：页面、前台服务、通知三处都读这一份。
 *
 * 为什么单独抽出来：批量现在可能在页面销毁之后继续跑（前台服务兜着进程），
 * 通知要显示「12/40、当前书名、约 5 分钟」，页面回来也要立刻显示同一个进度。
 * 状态放在页面里就会两头对不上，所以统一放这里，谁都不持有谁的引用。
 *
 * 线程口径：写的是跑批线程，读的是主线程/服务线程，字段全部 @Volatile；
 * 耗时样本用 [sampleLock] 保护。
 */
internal object BatchRunTracker {

    /** 少于这么多本，不给预估（第一本的耗时不代表均值，容易把「约 1 分钟」说成 20 分钟）。 */
    const val MIN_SAMPLES_FOR_ETA = 5

    @Volatile var running: Boolean = false
    @Volatile var total: Int = 0
    @Volatile var finished: Int = 0
    @Volatile var failed: Int = 0
    @Volatile var skipped: Int = 0
    @Volatile var currentName: String = ""
    @Volatile var currentIndex: Int = 0
    @Volatile var batchIndex: Int = 1
    @Volatile var batchCount: Int = 1
    @Volatile var stopped: Boolean = false

    private val sampleLock = Any()
    private val samples = ArrayList<Double>()

    /** 一批开跑：清掉上一批的样本，进度从 0 计。跨批不重新估的是均值，样本仍连着算。 */
    fun start(total: Int, batchSize: Int, keepSamples: Boolean = false) {
        this.total = total
        finished = 0
        failed = 0
        skipped = 0
        currentName = ""
        currentIndex = 0
        stopped = false
        running = true
        batchCount = batchCountOf(total, batchSize)
        batchIndex = 1
        if (!keepSamples) {
            synchronized(sampleLock) { samples.clear() }
        }
    }

    fun stop() {
        running = false
        currentName = ""
    }

    fun beginBook(index: Int, name: String, batchSize: Int) {
        currentIndex = index
        currentName = name
        batchIndex = batchIndexOf(index, batchSize)
    }

    /** 一本结束：记一个耗时样本，计数按结果分开加。 */
    fun finishBook(seconds: Double, ok: Boolean, skippedBook: Boolean = false) {
        if (ok) finished++ else failed++
        if (skippedBook) skipped++
        if (seconds > 0) {
            synchronized(sampleLock) { samples.add(seconds) }
        }
    }

    /** 已完成书的平均耗秒；不足 [MIN_SAMPLES_FOR_ETA] 本返回 null（不给预估）。 */
    fun averageSeconds(): Double? {
        val copy = synchronized(sampleLock) { samples.toList() }
        if (copy.size < MIN_SAMPLES_FOR_ETA) return null
        return copy.sum() / copy.size
    }

    /** 还剩几本（含本批与后面各批）：总数减掉已落地、已失败；正在跑的那本不算已还。 */
    fun remaining(): Int = (total - finished - failed).coerceAtLeast(0)

    /** 预估剩余秒数；没有足够样本返回 null。 */
    fun remainingSeconds(): Long? {
        val avg = averageSeconds() ?: return null
        return (avg * remaining()).toLong()
    }

    /** 向上取整的分批数：100 本 / 40 = 3 批。 */
    fun batchCountOf(total: Int, batchSize: Int): Int {
        if (total <= 0) return 0
        val size = if (batchSize <= 0) total else batchSize
        return (total + size - 1) / size
    }

    /** 第 index 本（1 起）落在第几批。 */
    fun batchIndexOf(index: Int, batchSize: Int): Int {
        val size = if (batchSize <= 0) 1 else batchSize
        return ((index - 1) / size) + 1
    }

    /** 秒 → 「约 N 分钟」（不足 1 分钟按 1 分钟说，别让用户看到「0 分钟」）。 */
    fun minutesOf(seconds: Long): Int = ((seconds + 59) / 60).toInt().coerceAtLeast(1)
}
