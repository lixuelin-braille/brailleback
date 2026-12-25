package com.googlecode.eyesfree.braille.service.display

import android.content.Context
import android.content.res.Resources
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.util.Log
import com.googlecode.eyesfree.braille.display.BrailleDisplayProperties
import com.googlecode.eyesfree.braille.display.BrailleInputEvent
import com.googlecode.eyesfree.utils.LogUtils
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * A thread that manages an instance of a braille driver.
 *
 * Threading model: The methods of this class can be called from any thread.
 * Calls will be forwarded to an internal thread and executed asynchronously.
 * The methods of the nested callback interfaces will be invoked in an internal
 * thread and should therefore finish quickly without blocking.
 */
class DriverThread(
    outputStream: OutputStream,
    deviceInfo: DeviceFinder.DeviceInfo,
    resources: Resources,
    tablesDir: File,
    context: Context,
    private val initListener: OnInitListener,
    private val inputEventListener: OnInputEventListener
) {
    private val LOG_TAG = DriverThread::class.java.simpleName

    companion object {
        /**
         * 当前存活的驱动线程数。
         *
         * 正常任何时候都不应超过 1。大于 1 意味着旧线程还没退出、新驱动
         * 已经起来，此时原生全局状态会被覆盖，旧线程下一次读就会踩空。
         * 连接层在重建驱动前先看这个数，不为 0 就推迟。
         */
        private val ALIVE_INSTANCES = AtomicInteger(0)

        /** 供连接层在重建驱动前打点，确认没有残留的旧线程。 */
        fun aliveInstanceCount(): Int = ALIVE_INSTANCES.get()
    }

    private val STOP_WAIT_MILLIS: Long = 1000
    /** Wake up the handler thread to poll for input from the device. */
    private val MSG_READ = 1
    /** Wake up the thread to call writeWindow of the driver. */
    private val MSG_WRITE = 2
    /** Gracefully stop driver thread. */
    private val MSG_STOP = 3
    /**
     * Upper bound on commands drained by one wake-up. A driver that keeps
     * reporting commands must not monopolise the handler thread.
     */
    private val MAX_COMMANDS_PER_WAKE = 64
    /** Only report a slow read/write operation above this duration. */
    private val SLOW_OPERATION_MILLIS = 200L
    /** Minimum spacing between slow-operation reports. */
    private val SLOW_OPERATION_LOG_INTERVAL_MILLIS = 2000L
    private val COMMAND_CODE_MASK = 0xffff
    private val COMMAND_ARGUMENT_MASK = 0x7fff0000
    private val COMMAND_ARGUMENT_SHIFT = 16
    /**
     * Low-frequency refresh telemetry: 30s 一轮，仅在数值变化时打一行；
     * 空闲时最多一条心跳 / 分钟。256KB 日志窗口按此口径至少覆盖两小时。
     */
    private val TELEMETRY_INTERVAL_MILLIS = 30_000L
    private val TELEMETRY_IDLE_BEAT_MS = 60_000L
    private val STALL_WARN_MILLIS = 2000L

    /**
     * 链路停滞判定：连续写失败 3 次，或有待写内容从进入队列起等了 10 秒仍未写成功，
     * 就认定这条连接已死，报 onDriverFailed 让服务走既有退避重连。11-13 记的「USB 写超时
     * 后只能拔插」就是缺这一步——写不进去时连接状态还挂着，刷新永远停在上一次内容。
     *
     * 计时只看当前这一帧的起等时刻，不能看「上次成功写入」：屏空闲一会儿再翻页时，
     * 上次成功会显得很旧，新帧刚入队几毫秒就会被误判成死链。
     */
    private val stallPolicy = LinkStallPolicy()

    /** 连续失败计数；成功一次清零。只在驱动线程与遥测线程之间用 @Volatile。 */
    @Volatile private var consecutiveWriteFailures = 0

    /** 只报一次 onDriverFailed，避免重连过程中反复触发。 */
    private val driverFailureNotified = AtomicBoolean(false)
    /** 存活计数只允许减一次，避免重复 stop 把计数减成负数。 */
    private val stopAccounted = AtomicBoolean(false)

    /** 最近一次成功写入的时刻（uptime），只用于诊断日志，不再作死链判定的基准。 */
    @Volatile private var lastSuccessAt = SystemClock.uptimeMillis()

    /**
     * 当前这帧待写内容的起等时刻（uptime，0 表示没有待写工作）。
     * 从 writeBuffer 第一次非空时记下，直到缓冲清空且不在写调用中才清零。
     * 同一帧写调用卡住时它一直保留，所以能准确算出「这一帧等了多久」。
     */
    @Volatile private var pendingSinceAt = 0L

    /**
     * 是否正卡在一次原生写调用里。写入口先把 writeBuffer 取空再调底层，
     * 所以单看 writeBuffer 为空分不清「没内容」和「写调用卡住」这两种情况。
     */
    @Volatile private var writeInFlight = false

    private val mHandler: Handler
    private val mHandlerThread: HandlerThread

    private val statRequested = AtomicInteger()
    @Volatile private var statExecuted = 0
    @Volatile private var statEmptyDrops = 0
    @Volatile private var statNativeOk = 0
    @Volatile private var statNativeFail = 0
    @Volatile private var statLastElapsedMs = 0L
    @Volatile private var statLastCells = 0
    @Volatile private var statLastDigest = 0
    @Volatile private var statReads = 0
    @Volatile private var statLastReadMs = 0L
    @Volatile private var lastExecutedAt = SystemClock.uptimeMillis()
    /** 上一轮遥测指纹与最近一次主动上报时刻，用于变化门控与空闲心跳。 */
    @Volatile private var statLastKey = ""
    @Volatile private var statLastBeatUptime = 0L
    /**
     * 独立守护线程上报：handler 线程被长阻塞时仍会输出，req 涨而 exec 不涨
     * 即说明写消息根本没被执行。
     */
    private val telemetryRunning = AtomicBoolean(true)
    private val telemetryThread = Thread {
        while (telemetryRunning.get()) {
            try {
                Thread.sleep(TELEMETRY_INTERVAL_MILLIS)
            } catch (e: InterruptedException) {
                break
            }
            val requested = statRequested.get()
            val now = SystemClock.uptimeMillis()
            // 指纹覆盖内容(digest/cells)、成功失败(ok/fail)、最近写入耗时与输入轮询；
            // 任一变化才打一行，避免空闲时空转刷满 256KB 窗口。
            val telemetryKey = listOf(
                statExecuted, statEmptyDrops, statNativeOk, statNativeFail,
                statLastElapsedMs, statLastCells, statLastDigest,
                statReads, statLastReadMs,
            ).joinToString("|")
            val changed = telemetryKey != statLastKey
            val idleBeat = now - statLastBeatUptime >= TELEMETRY_IDLE_BEAT_MS
            if (changed || idleBeat) {
                // 统计行是诊断用的噪声，放 DEBUG：常规 INFO 口径下不进日志文件，
                // 需要时把“日志详细程度”调到详细再看。
                LogUtils.d(this@DriverThread,
                    "driver stats: req=%d exec=%d empty=%d ok=%d fail=%d " +
                        "lastWrite=%dms cells=%d digest=%08X polls=%d lastPoll=%dms",
                    requested, statExecuted, statEmptyDrops, statNativeOk,
                    statNativeFail, statLastElapsedMs, statLastCells,
                    statLastDigest, statReads, statLastReadMs)
                statLastKey = telemetryKey
                statLastBeatUptime = now
            }
            val idle = now - lastExecutedAt
            // requested - executed 会把被合并掉的帧（只保留最新一帧）永久算成「还在等」，
            // 空闲时这个差值不归零，于是停 10 秒就被误判成死链。真正待写的工作只有
            // 「缓冲里还有一帧」或「写调用正卡在底层没返回」这两类。
            val (hasPendingWork, pendingSince) = synchronized(this) {
                (writeBuffer != null || writeInFlight) to pendingSinceAt
            }
            val pending = if (hasPendingWork) maxOf(1, requested - statExecuted) else 0
            val pendingAge = if (hasPendingWork && pendingSince > 0L) {
                now - pendingSince
            } else {
                0L
            }
            if (pending > 0 && pendingAge > STALL_WARN_MILLIS) {
                LogUtils.w(this@DriverThread,
                    "window refresh stalled: %d request(s) waiting, " +
                        "oldest pending for %dms",
                    pending, pendingAge)
            }
            // 警告之外还要动作：同一帧等太久或连续失败，就判定链路已死，交给服务断链重连。
            if (stallPolicy.shouldEscalate(
                    now, pendingSince,
                    hasPendingWork, consecutiveWriteFailures)) {
                if (driverFailureNotified.compareAndSet(false, true)) {
                    LogUtils.event("DriverThread",
                        "link-dead pending=%d pendingAge=%dms lastSuccessAgo=%dms failures=%d",
                        pending,
                        pendingAge,
                        now - lastSuccessAt,
                        consecutiveWriteFailures)
                    LogUtils.e(this@DriverThread,
                        "link declared dead: %d request(s) waiting, " +
                            "oldest pending %dms, last success %dms ago, " +
                            "%d consecutive failure(s); asking the service to reconnect",
                        pending,
                        pendingAge,
                        now - lastSuccessAt,
                        consecutiveWriteFailures)
                    try {
                        initListener.onDriverFailed()
                    } catch (ex: Throwable) {
                        // 回调异常不能带走守护线程，否则没人再判死链。
                        LogUtils.e(this@DriverThread, ex,
                            "onDriverFailed dispatch failed")
                    }
                }
            }
        }
    }.apply {
        isDaemon = true
        name = "DriverStats"
        start()
    }

    @Volatile
    private var writeBuffer: ByteArray? = null

    private var lastSlowReadLog = 0L
    private var lastSlowWriteLog = 0L

    /** Stream for writing to the device. */
    private val mOutputStream: OutputStream = outputStream

    private val mBrlttyWrapper: BrlttyWrapper =
        BrlttyWrapper(deviceInfo, this, resources, tablesDir, context)

    /**
     * Callback interface for getting notified when the driver initialization
     * has either succeeded or failed.
     */
    interface OnInitListener {
        /**
         * Called when initialization either succeeded or failed. In the former
         * case, [displayProperties] is non-null and contains the properties of
         * the connected display. If initialization failed, [displayProperties]
         * is `null`.
         */
        fun onInit(displayProperties: BrailleDisplayProperties?)

        /**
         * Called when the native driver stopped working after a successful
         * initialization and could not be rebuilt in place.
         */
        fun onDriverFailed() {}
    }

    /**
     * Callback interface for input events from the display.
     */
    interface OnInputEventListener {
        /**
         * Dispatch an input event to interested users. This is called from the
         * driver thread, so any lengthy processing should be deferred to a
         * different thread.
         */
        fun onInputEvent(event: BrailleInputEvent)
    }

    init {
        mHandlerThread = object : HandlerThread("DriverTrhead") {
            override fun onLooperPrepared() {
                // Anything thrown here happens on a plain HandlerThread and
                // would take the whole process down with it. Fail the
                // connection instead so the service can report an error and
                // retry.
                val properties = try {
                    if (mBrlttyWrapper.start()) {
                        mBrlttyWrapper.getDisplayProperties()
                    } else {
                        null
                    }
                } catch (ex: Throwable) {
                    Log.e(LOG_TAG, "Driver initialisation failed", ex)
                    null
                }
                initListener.onInit(properties)
                LogUtils.event(LOG_TAG, "Driver init %s",
                        if (properties == null) "failed" else "ok")
                if (properties == null) {
                    stopInternal()
                }
            }
        }
        mHandlerThread.start()
        mHandler = DriverHandler(mHandlerThread.looper)
        val alive = ALIVE_INSTANCES.incrementAndGet()
        LogUtils.event(LOG_TAG, "Driver thread created; alive instances=%d", alive)
    }

    /**
     * Update the refreshable display with the given dot pattern. This method can
     * be called from any thread.
     */
    fun writeWindow(pattern: ByteArray) {
        statRequested.incrementAndGet()
        synchronized(this) {
            // 只在「从空闲转入待写」时记起等时刻；已有帧在等或正在写调用中，
            // 保留最早的时刻，这样合并帧不会把等待时间重置掉。
            if (writeBuffer == null && !writeInFlight) {
                pendingSinceAt = SystemClock.uptimeMillis()
            }
            writeBuffer = pattern
        }
        // Only the newest window matters. Coalescing keeps a slow driver from
        // building an unbounded refresh backlog.
        mHandler.removeMessages(MSG_WRITE)
        mHandler.sendEmptyMessage(MSG_WRITE)
    }

    /**
     * Wakes up the driver to poll for input. Used by the HID connection path
     * where input bytes are delivered through [android.accessibilityservice.BrailleDisplayController]
     * callbacks (via [BrlttyHidNativeHelper]) rather than through [addReadOperation].
     */
    fun wakeReadOperation() {
        // Input polling is periodic. Keeping at most one wake-up queued means
        // a read that takes longer than the poll interval cannot starve
        // MSG_WRITE messages forever.
        mHandler.removeMessages(MSG_READ)
        mHandler.sendEmptyMessage(MSG_READ)
    }

    /**
     * Add bytes that have been read from the device and wake up the driver to
     * read more input. This can be called from any thread. The first [size]
     * `bytes` are added.
     */
    @Throws(IOException::class)
    fun addReadOperation(bytes: ByteArray, size: Int) {
        mBrlttyWrapper.addBytesFromDevice(bytes, size)
        mHandler.removeMessages(MSG_READ)
        mHandler.sendEmptyMessage(MSG_READ)
    }

    /**
     * Stop communication queue thread and cleanup. Called from any thread.
     */
    fun stop() {
        mHandler.sendEmptyMessage(MSG_STOP)
        Log.d(LOG_TAG, "Waiting for handler thread")
        try {
            mHandlerThread.join(STOP_WAIT_MILLIS)
            if (mHandlerThread.isAlive) {
                Log.e(
                    LOG_TAG,
                    "*** Driver thread takes very long to terminate -- giving up waiting ***"
                )
                // 这一行是崩溃链的关键证据：线程没退出，原生状态也就没销毁，
                // 上层若此刻重建驱动，就会覆盖全局状态并让旧线程踩空。
                LogUtils.event(LOG_TAG,
                        "STOP TIMEOUT: thread still alive, nativeInitialized=%b, alive instances=%d",
                        mBrlttyWrapper.isInitialized(), ALIVE_INSTANCES.get())
            }
        } catch (ex: InterruptedException) {
            Log.e(LOG_TAG, "Joining with queueThread interrupted.")
        }
    }

    private fun writeWindowInternal(): Boolean {
        val buffer: ByteArray?
        synchronized(this) {
            buffer = writeBuffer
            writeBuffer = null
        }
        if (buffer == null) {
            statEmptyDrops += 1
            return false
        }
        val startedAt = SystemClock.uptimeMillis()
        writeInFlight = true
        val ok = try {
            mBrlttyWrapper.writeWindow(buffer)
        } finally {
            synchronized(this) {
                writeInFlight = false
                // 这一帧已经写完；如果等待期间没有新帧进来，待写状态结束。
                // 若已有新帧在缓冲里，则保留它继承的 pendingSinceAt（等待时间不能重算）。
                if (writeBuffer == null) {
                    pendingSinceAt = 0L
                }
            }
        }
        val elapsed = SystemClock.uptimeMillis() - startedAt
        statExecuted += 1
        if (ok) {
            statNativeOk += 1
            consecutiveWriteFailures = 0
            lastSuccessAt = SystemClock.uptimeMillis()
            // 恢复后必须复位「已报过死链」的闸门，否则一次自愈之后就再也升不了级：
            // 后续每次卡死都会被 compareAndSet 挡掉，表现就是「重启一次好一阵，之后永久停住」。
            driverFailureNotified.set(false)
        } else {
            statNativeFail += 1
            consecutiveWriteFailures += 1
        }
        statLastElapsedMs = elapsed
        statLastCells = buffer.size
        statLastDigest = buffer.contentHashCode()
        lastExecutedAt = startedAt
        return true
    }

    private fun stopInternal() {
        telemetryRunning.set(false)
        telemetryThread.interrupt()
        mBrlttyWrapper.stop()
        mHandler.looper.quit()
        // 只在真正走到这里（线程自己执行了销毁）时记账，因此这个数字能区分
        // 「线程已退出」和「只是 stop() 超时返回」两种情况。
        if (stopAccounted.compareAndSet(false, true)) {
            val alive = ALIVE_INSTANCES.decrementAndGet()
            LogUtils.event(LOG_TAG,
                    "Driver thread finished; alive instances=%d nativeInitialized=%b",
                    alive, mBrlttyWrapper.isInitialized())
        }
    }

    /**
     * Called from the driver to send raw bytes to the device.
     */
    fun sendBytesToDevice(bytes: ByteArray): Boolean {
        return try {
            mOutputStream.write(bytes)
            true
        } catch (ex: IOException) {
            Log.e(LOG_TAG, "Writing to braille device failed", ex)
            false
        }
    }

    /**
     * Called from the command logic in the driver to have the driver thread
     * woken up to read another command after [delayMillis] milliseconds.
     */
    fun readDelayed(delayMillis: Long) {
        mHandler.sendEmptyMessageDelayed(MSG_READ, delayMillis)
    }

    private inner class DriverHandler(looper: Looper) : Handler(looper) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                MSG_READ -> {
                    // A pending refresh is more important than polling for
                    // input, so let it run before a possibly slow read.
                    if (mHandler.hasMessages(MSG_WRITE)) {
                        writeWindowInternal()
                    }
                    // Note that there's no one to one mapping between these
                    // messages and actual commands because data comes in
                    // arbitrary chunks from the hardware.
                    val started = SystemClock.uptimeMillis()
                    var count = 0
                    while (count < MAX_COMMANDS_PER_WAKE) {
                        val command = mBrlttyWrapper.readCommand()
                        if (command == BrlttyWrapper.COMMAND_DRIVER_FAILED) {
                            Log.e(LOG_TAG, "Braille driver stopped unexpectedly")
                            initListener.onDriverFailed()
                            return
                        }
                        if (command < 0) {
                            break
                        }
                        count += 1
                        inputEventListener.onInputEvent(
                            BrailleInputEvent(
                                command and COMMAND_CODE_MASK,
                                (command and COMMAND_ARGUMENT_MASK) shr COMMAND_ARGUMENT_SHIFT,
                                SystemClock.uptimeMillis()
                            )
                        )
                    }
                    if (count == MAX_COMMANDS_PER_WAKE) {
                        // Still more input to consume; queue another pass.
                        mHandler.sendEmptyMessage(MSG_READ)
                    }
                    statReads += 1
                    statLastReadMs = SystemClock.uptimeMillis() - started
                    logSlowRead(started, count)
                }
                MSG_WRITE -> {
                    val started = SystemClock.uptimeMillis()
                    if (writeWindowInternal()) {
                        logSlowWrite(started)
                    }
                }
                MSG_STOP -> stopInternal()
                else -> {
                    Log.i(LOG_TAG, "Incorrect type of operation.")
                    return
                }
            }
        }
    }

    private fun logSlowRead(started: Long, count: Int) {
        val elapsed = SystemClock.uptimeMillis() - started
        if (elapsed < SLOW_OPERATION_MILLIS) {
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now - lastSlowReadLog < SLOW_OPERATION_LOG_INTERVAL_MILLIS) {
            return
        }
        lastSlowReadLog = now
        Log.w(LOG_TAG, "Input poll took ${elapsed}ms for $count command(s)")
    }

    private fun logSlowWrite(started: Long) {
        val elapsed = SystemClock.uptimeMillis() - started
        if (elapsed < SLOW_OPERATION_MILLIS) {
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now - lastSlowWriteLog < SLOW_OPERATION_LOG_INTERVAL_MILLIS) {
            return
        }
        lastSlowWriteLog = now
        Log.w(LOG_TAG, "Window refresh took ${elapsed}ms")
    }
}
