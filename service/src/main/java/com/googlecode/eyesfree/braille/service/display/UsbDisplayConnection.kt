/*
 * Copyright (C) 2026 BrailleBack contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package com.googlecode.eyesfree.braille.service.display

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.googlecode.eyesfree.braille.display.BrailleDisplayProperties
import com.googlecode.eyesfree.braille.display.UsbDeviceEntry
import com.googlecode.eyesfree.utils.LogUtils
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Wired USB connection path (P1).
 *
 * <p>Unlike the RFCOMM path, brltty's Android USB backend in
 * {@code usb_android.c} owns the whole I/O: it enumerates devices through
 * {@link UsbHelper} and performs control/bulk transfers over an
 * {@code UsbDeviceConnection}. The Java layer therefore only has to
 * <ol>
 *   <li>find a plugged device whose VID/PID is in the native USB driver table,
 *   <li>make sure {@link UsbManager} permission has been granted,
 *   <li>start {@link DriverThread} with the {@code usb:...} parameter, and
 *   <li>keep waking the driver so key presses are polled (there is no Java-side
 *       input callback on this path, unlike HID / BLE).
 * </ol>
 *
 * <p>Mirrors the existing {@link HidDisplayConnection}: a {@link NoOpOutputStream}
 * is passed to {@link DriverThread} because the native backend writes directly.
 */
class UsbDisplayConnection : DriverThread.OnInitListener {

    companion object {
        private const val LOG_TAG = "UsbDisplayConnection"

        /**
         * 应用内权限结果广播。系统把 EXTRA_DEVICE / EXTRA_PERMISSION_GRANTED
         * 填进这个 PendingIntent；服务端接收器与权限代理 Activity 都监听它。
         */
        @JvmField
        val ACTION_USB_PERMISSION =
            "com.linxi.brailleback.USB_PERMISSION"

        /**
         * 由可见代理 Activity 承载的权限请求动作。后台 Service 直接调
         * UsbManager.requestPermission 在 Android 12+（尤其 MIUI / HyperOS）
         * 宿主无可见窗口时会被系统自行关掉对话框；因此请求动作交给 brailleback
         * 模块的透明代理 Activity 持有，服务端只排队 + 轮询兜底。
         */
        @JvmField
        val ACTION_USB_PERMISSION_PROXY =
            "com.linxi.brailleback.action.USB_PERMISSION_PROXY"

        /**
         * brltty has no Java-side input callback on USB, so poll the driver.
         * 5ms 与电脑端一致：每 5ms 叫醒驱动线程读一次状态，快速连按不丢键。
         */
        private const val INPUT_POLL_MILLIS = 5L
        /** Fallback in case the permission broadcast is not delivered. */
        private const val PERMISSION_POLL_MILLIS = 500L
        private const val PERMISSION_POLL_MAX = 60
        /**
         * Poll interval used once the system prompt has already been shown
         * for a device. Asking again from a background service cannot show
         * a dialog, it only makes the reconnect loop re-show it forever.
         */
        private const val SILENT_PERMISSION_POLL_MILLIS = 2000L

/**
 * 插入设备后系统自己的 USB 确认框要占用的时间。device_filter 命中时，
 * 系统会先弹一次确认；这段时间里我们再 requestPermission 就是第二个框。
 */
private const val ATTACH_PROMPT_GRACE_MILLIS = 6000L
        /** Let the failed driver finish its native teardown before retrying. */
        private const val DRIVER_FALLBACK_DELAY_MILLIS = 300L

        /**
         * 旧驱动线程尚未退出时，推迟创建新驱动的间隔。
         *
         * brltty 的原生状态是整个进程一份：初始化会覆盖全局驱动、销毁设备表。
         * 两个实例同时读或销毁，会在原生里踩空（SIGSEGV）。所以创建前必须确认
         * 前面那个已经真的结束，宁可慢一点也不能并跑。
         */
        private const val START_DRIVER_RETRY_MILLIS = 250L

        /** 最多等这么久（6 × 250ms）；再等不到就放弃并报失败，交给上层退避重试。 */
        private const val START_DRIVER_MAX_RETRIES = 6

        /**
         * Device name of the last device the system prompt was shown for.
         * The prompt is only shown again after the device is re-attached or
         * the user opens the app, which proves somebody can answer it.
         */
        @Volatile
        private var sPromptedDeviceName: String? = null

        /** Called when the user returns to the app or plugs the device in. */
        @JvmStatic
        fun allowPermissionPromptAgain() {
            sPromptedDeviceName = null
        }

        /** 系统确认框的截止时刻；在此之前本端不主动弹框。 */
        private val sSystemPromptGraceUntil = java.util.concurrent.atomic.AtomicLong(0L)

        /**
         * 记下「插入设备、系统确认框已经出现」。宽限期内 [requestPermission]
         * 只等待而不发起请求，避免同一台设备弹出两个一模一样的框。
         */
        @JvmStatic
        fun noteSystemPromptShown() {
            sSystemPromptGraceUntil.set(
                    android.os.SystemClock.uptimeMillis() + ATTACH_PROMPT_GRACE_MILLIS)
        }

        /** 系统确认框是否还在宽限期内。 */
        @JvmStatic
        fun isSystemPromptGrace(): Boolean =
                android.os.SystemClock.uptimeMillis() < sSystemPromptGraceUntil.get()
    }

    /** Callbacks are always delivered on the main thread. */
    interface Listener {
        fun onUsbConnected(source: UsbDisplayConnection?,
                properties: BrailleDisplayProperties?)

        fun onUsbDisconnected(source: UsbDisplayConnection?)

        fun onUsbConnectFailed(source: UsbDisplayConnection?, reason: String?)
    }

    private val mContext: Context
    private val mTablesDir: File
    private val mListener: Listener
    private val mInputEventListener: DriverThread.OnInputEventListener
    private val mUsbManager: UsbManager?
    private val mHandler = Handler(Looper.getMainLooper())
    private val mScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var mDriverThread: DriverThread? = null
    @Volatile private var mDisconnecting = false
    @Volatile private var mPermissionSettled = false
    @Volatile private var mFailed = false
    @Volatile private var mSilentPermissionWait = false
    private var mDevice: UsbDevice? = null
    private var mDriverCode: String? = null
    private var mDriverCandidates: List<String>? = null
    private var mDriverIndex = 0
    private var mPermissionPollCount = 0

    /** 因旧驱动线程未退出而推迟创建新驱动的次数。 */
    private var mStartDriverWaits = 0
    /** 宽限期内被压住的请求，宽限结束后补一次。 */
    private var mPromptAfterGrace = false
    private var mPermissionReceiver: BroadcastReceiver? = null

    private val mInputPollRunnable = object : Runnable {
        override fun run() {
            if (mDisconnecting) {
                return
            }
            val dt = mDriverThread
            if (dt != null) {
                dt.wakeReadOperation()
                mHandler.postDelayed(this, INPUT_POLL_MILLIS)
            }
        }
    }

    private val mPermissionPollRunnable = object : Runnable {
        override fun run() {
            // 设备与管理器各取一次局部：属性中途可能被清空，非空断言会直接崩。
            val device = mDevice
            if (mDisconnecting || mPermissionSettled || mFailed || device == null) {
                return
            }
            val usbManager = mUsbManager ?: return
            if (usbManager.hasPermission(device)) {
                LogUtils.i(this, "USB permission detected by fallback poll")
                onPermissionGranted()
                return
            }
            if (mSilentPermissionWait) {
                // 宽限期过了系统框仍没给权限，才轮到我们自己请求一次。
                if (mPromptAfterGrace && !isSystemPromptGrace()) {
                    LogUtils.i(this, "System USB prompt closed without a grant; prompting")
                    mPromptAfterGrace = false
                    mSilentPermissionWait = false
                    mPermissionPollCount = 0
                    requestPermission()
                    return
                }
                // The prompt was already shown for this device. Ask again
                // only once the user has signalled that they are present.
                if (sPromptedDeviceName != device.getDeviceName()) {
                    LogUtils.i(this,
                            "App is in the foreground; asking for USB permission again")
                    mSilentPermissionWait = false
                    mPermissionPollCount = 0
                    requestPermission()
                } else {
                    mHandler.postDelayed(this, SILENT_PERMISSION_POLL_MILLIS)
                }
                return
            }
            if (++mPermissionPollCount >= PERMISSION_POLL_MAX) {
                fail("USB permission was not granted (timed out)")
                return
            }
            mHandler.postDelayed(this, PERMISSION_POLL_MILLIS)
        }
    }

    private val mPermissionBroadcastReceiver =
            object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!ACTION_USB_PERMISSION.equals(intent?.action)) {
                return
            }
            val granted = intent?.getBooleanExtra(
                    UsbManager.EXTRA_PERMISSION_GRANTED, false) ?: false
            val device = intent?.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
            LogUtils.i(this, "USB permission broadcast: granted=" + granted)
            // hasPermission() is authoritative: some OEMs deliver the
            // broadcast without the system's extras.
            val localDevice = mDevice
            val usbManager = mUsbManager
            if (!granted && localDevice != null && usbManager != null
                    && !usbManager.hasPermission(localDevice)) {
                fail("USB permission denied by the user")
                return
            }
            if (device != null && localDevice != null
                    && device.getDeviceId() != localDevice.getDeviceId()) {
                LogUtils.w(this, "Ignoring permission for a different USB device")
                return
            }
            onPermissionGranted()
        }
    }

    constructor(context: Context, tablesDir: File,
            listener: Listener,
            inputEventListener: DriverThread.OnInputEventListener) {
        mContext = context.getApplicationContext()
        mTablesDir = tablesDir
        mListener = listener
        mInputEventListener = inputEventListener
        mUsbManager = mContext.getSystemService(Context.USB_SERVICE) as UsbManager?
    }

    /** Starts the wired connection attempt. Safe to call once per instance. */
    fun connect() {
        if (mDisconnecting) {
            return
        }
        if (mUsbManager == null) {
            fail("USB host is not available on this device")
            return
        }

        val plugged = mUsbManager?.getDeviceList() ?: return
        LogUtils.i(this, "USB devices currently attached: " + plugged.size)
        for (device in plugged.values) {
            LogUtils.i(this, "  device id=" + device.getDeviceId()
                    + " vid=" + device.getVendorId()
                    + " pid=" + device.getProductId()
                    + " name=" + device.getDeviceName())
        }

        if (plugged.isEmpty()) {
            fail("未检测到 USB 设备（检查线 / OTG / 供电）")
            return
        }

        val table = BrlttyWrapper.getUsbDriverTable()
        LogUtils.i(this, "native USB driver table entries: " + table.size)
        if (table.isEmpty()) {
            fail("native USB driver table is empty (stale libbrlttywrap.so?)")
            return
        }

        var selected: UsbDevice? = null
        var candidates: List<String>? = null
        for (device in plugged.values) {
            val drivers = UsbBrailleDevice.candidateDrivers(
                    table, device.getVendorId(), device.getProductId())
            LogUtils.i(this, "  driver candidates for vid="
                    + device.getVendorId() + " pid=" + device.getProductId()
                    + ": " + drivers)
            if (!drivers.isEmpty()) {
                selected = device
                candidates = drivers
                break
            }
        }
        if (selected == null || candidates == null) {
            val unmatched = plugged.values.joinToString(";") {
                "VID:%04X PID:%04X".format(it.vendorId, it.productId)
            }
            fail("设备不匹配任何驱动条目（$unmatched）")
            return
        }

        // 选中项落局部，后面不再反复读属性（属性随时可能被 disconnect 清空）。
        val chosenDevice = selected
        val chosenCandidates = candidates
        mDevice = chosenDevice
        // 同一 VID:PID 上次成功的驱动排首位：CP210x / FTDI 这类通用串口芯片会被
        // 多个驱动同时命中，从表头试起每次都要白等一次初始化失败。
        val ordered = UsbDriverPreference.prioritize(chosenCandidates, rememberedDriver(chosenDevice))
        mDriverCandidates = ordered
        mDriverIndex = 0
        mDriverCode = ordered[0]
        if (ordered.size > 1) {
            LogUtils.w(this, "Multiple drivers match; trying " + mDriverCode
                    + " first. Fallback order: " + ordered)
        }

        val usbManager = mUsbManager
        val deviceName = chosenDevice.getDeviceName()
        if (usbManager == null || !usbManager.hasPermission(chosenDevice)) {
            ConnectionDiagnosticsState.appendFailureReason(
                "usb-permission", "需要授权：$deviceName")
            if (sPromptedDeviceName == deviceName) {
                startSilentPermissionWait()
            } else {
                sPromptedDeviceName = deviceName
                requestPermission()
            }
            return
        }
        startDriver()
    }

    // 33+ 已带 RECEIVER_NOT_EXPORTED，旧重载分支只在 SDK < 33 生效，
    // 那里没有「必须指定 flag」的要求，属 lint 误报。
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun requestPermission() {
        val device = mDevice ?: return
        // 刚插入设备时系统自己会先弹确认框（device_filter 的作用）。宽限期内
        // 再请求就是第二个一模一样的框，所以这里先只等，宽限过了再补。
        if (isSystemPromptGrace()) {
            LogUtils.i(this, "System USB prompt window is open; waiting")
            mPromptAfterGrace = true
            startSilentPermissionWait()
            return
        }
        mPromptAfterGrace = false
        LogUtils.i(this, "Requesting USB permission for device id="
                + device.getDeviceId())
        // A receiver from an earlier request may still be registered when
        // the prompt is asked again; keep exactly one at a time.
        unregisterPermissionReceiver()
        val filter = IntentFilter(ACTION_USB_PERMISSION)
        mPermissionReceiver = mPermissionBroadcastReceiver
        val receiver = mPermissionReceiver ?: return
        if (Build.VERSION.SDK_INT >= 33) {
            mContext.registerReceiver(receiver, filter,
                    Context.RECEIVER_NOT_EXPORTED)
        } else {
            mContext.registerReceiver(receiver, filter)
        }

        val intent = Intent(ACTION_USB_PERMISSION)
                .setPackage(mContext.getPackageName())
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // The system fills EXTRA_DEVICE and EXTRA_PERMISSION_GRANTED into
            // this PendingIntent when the dialog is answered. An immutable
            // PendingIntent silently drops that fill-in, so the receiver sees
            // granted=false even after the user allowed the device.
            flags = flags or PendingIntent.FLAG_MUTABLE
        }
        val permissionIntent = PendingIntent.getBroadcast(
                mContext, 0, intent, flags)
        val usbManager = mUsbManager
        if (usbManager == null) {
            fail("USB host is not available on this device")
            return
        }
        // 权限弹窗由可见代理 Activity 发起；后台 Service 直接 requestPermission
        // 在 Android 12+ 无可见窗口时会被宿主（MIUI / HyperOS）自行关闭。
        // 代理起不来（例如后台启动受限）才回退到后台直请，轮询兜底保留不变。
        if (!launchPermissionProxy(device)) {
            LogUtils.w(this, "Permission proxy unavailable; background fallback request")
            usbManager.requestPermission(device, permissionIntent)
        }
        // The broadcast is the primary signal; the poll protects against
        // OEMs that swallow it (and against a screen reader missing the dialog).
        mHandler.postDelayed(mPermissionPollRunnable, PERMISSION_POLL_MILLIS)
    }

    /**
     * 拉起 brailleback 模块的透明代理 Activity，由它持有可见窗口再调
     * [UsbManager.requestPermission]。PendingIntent 仍指向本进程已注册的
     * [mPermissionBroadcastReceiver]，结果回灌链路不变。
     *
     * @return true 表示代理 Activity 已启动；false 表示应回退后台直请。
     */
    private fun launchPermissionProxy(device: UsbDevice): Boolean {
        return try {
            val proxy = Intent(ACTION_USB_PERMISSION_PROXY)
                .setPackage(mContext.getPackageName())
                .setClassName(
                    mContext.getPackageName(),
                    "com.linxi.brailleback.compose.UsbPermissionProxyActivity",
                )
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(UsbManager.EXTRA_DEVICE, device)
            mContext.startActivity(proxy)
            LogUtils.i(this, "USB permission proxy activity started for device id="
                    + device.getDeviceId())
            true
        } catch (t: Throwable) {
            LogUtils.w(this, t, "Cannot start USB permission proxy activity")
            false
        }
    }

    /**
     * Waits for the permission state without calling requestPermission().
     * Used when the prompt has already been shown for this device, so a
     * background reconnect cannot keep re-showing the system dialog.
     */
    private fun startSilentPermissionWait() {
        if (mDisconnecting || mFailed || mPermissionSettled) {
            return
        }
        if (!mSilentPermissionWait) {
            LogUtils.i(this, "USB permission still pending; waiting without prompting")
            mSilentPermissionWait = true
        }
        mPermissionPollCount = 0
        mHandler.removeCallbacks(mPermissionPollRunnable)
        mHandler.postDelayed(mPermissionPollRunnable, SILENT_PERMISSION_POLL_MILLIS)
    }

    private fun onPermissionGranted() {
        if (mPermissionSettled || mDisconnecting || mFailed) {
            return
        }
        mPermissionSettled = true
        mSilentPermissionWait = false
        sPromptedDeviceName = null
        mHandler.removeCallbacks(mPermissionPollRunnable)
        unregisterPermissionReceiver()
        startDriver()
    }

    private fun startDriver() {
        val device = mDevice ?: return
        if (mDisconnecting || mFailed) {
            return
        }
        // 原生驱动状态是进程级单份：旧线程还活着时再初始化，会覆盖全局结构，
        // 旧线程随后的读或销毁就会踩空。这里先确认没有残留实例，再往下走。
        val alive = DriverThread.aliveInstanceCount()
        if (alive > 0) {
            mStartDriverWaits += 1
            if (mStartDriverWaits <= START_DRIVER_MAX_RETRIES) {
                LogUtils.event(LOG_TAG,
                        "Driver start deferred: %d old thread(s) alive (wait %d/%d)",
                        alive, mStartDriverWaits, START_DRIVER_MAX_RETRIES)
                mHandler.postDelayed({ startDriver() }, START_DRIVER_RETRY_MILLIS)
                return
            }
            LogUtils.e(this,
                    "Giving up: %d old driver thread(s) still alive after %d waits",
                    alive, START_DRIVER_MAX_RETRIES)
            fail("previous braille driver did not stop")
            return
        }
        mStartDriverWaits = 0
        val serial = safeSerialNumber(device)
        val parameter = UsbBrailleDevice.buildParameter(
                serial, device.getVendorId(), device.getProductId())
        LogUtils.i(this, "Starting brltty USB driver=" + mDriverCode
                + " parameter=" + parameter)
        // 诊断：重建驱动前必须看到 0。大于 0 说明旧线程尚未退出，新的 startNative
        // 会覆盖原生全局状态，旧线程下一次读就会踩空（findItem 空指针）。
        LogUtils.event(LOG_TAG, "Starting driver; alive driver threads=%d",
                DriverThread.aliveInstanceCount())
        LogUtils.event(LOG_TAG, "usb-open-driver driver=%s device=%04X:%04X",
                mDriverCode, device.getVendorId(), device.getProductId())
        try {
            mDriverThread = DriverThread(NoOpOutputStream(),
                    DeviceFinder.DeviceInfo.forUsb(mDriverCode, parameter),
                    mContext.getResources(), mTablesDir, mContext,
                    this, mInputEventListener)
        } catch (t: Throwable) {
            LogUtils.e(this, t, "Could not create the USB driver thread")
            fail("Could not start the brltty USB driver: " + t)
        }
    }

    private fun safeSerialNumber(device: UsbDevice): String? {
        try {
            return device.getSerialNumber()
        } catch (t: Throwable) {
            LogUtils.w(this, t, "USB serial number unavailable; matching by VID/PID")
        }
        // Empty is safe: usbVerifyString() skips verification for an empty value.
        return ""
    }

    override fun onInit(properties: BrailleDisplayProperties?) {
        // Called on the DriverThread's handler thread.
        if (mDisconnecting || mFailed) {
            return
        }
        if (properties == null) {
            LogUtils.w(this, "brltty USB driver failed to initialize")
            val failedDriver = mDriverCode
            mHandler.postDelayed(object : Runnable {
                override fun run() {
                    tryNextDriver(failedDriver)
                }
            }, DRIVER_FALLBACK_DELAY_MILLIS)
            return
        }
        LogUtils.i(this, "USB braille display ready, text cells="
                + properties.numTextCells)
        LogUtils.event(LOG_TAG, "USB display ready: driver=%s textCells=%d bindings=%d",
                mDriverCode, properties.numTextCells, properties.keyBindings.size)
        rememberDriver()
        mHandler.post(object : Runnable {
            override fun run() {
                if (mDisconnecting || mFailed) {
                    return
                }
                mListener.onUsbConnected(this@UsbDisplayConnection, properties)
                mHandler.post(mInputPollRunnable)
            }
        })
    }

    override fun onDriverFailed() {
        // Called on the driver thread; fail() hands the notification back to
        // this connection's handler.
        fail("brltty USB driver stopped unexpectedly")
    }

    /** Sends a braille window to the display. */
    fun writeWindow(patterns: ByteArray) {
        val dt = mDriverThread
        if (dt != null) {
            dt.writeWindow(patterns)
        }
    }

    /** True while this connection is live and still owns a driver thread. */
    fun isDriverActive(): Boolean {
        return mDriverThread != null && !mDisconnecting && !mFailed
    }

    /** Tears the connection down. The listener is notified after native stop. */
    fun disconnect() {
        if (mDisconnecting) {
            return
        }
        mDisconnecting = true
        mSilentPermissionWait = false
        // 这一轮连接结束了，等待计数归零；否则下次连线的重试预算会被上次耗尽。
        mStartDriverWaits = 0
        LogUtils.i(this, "Disconnecting USB braille display")
        mHandler.removeCallbacks(mInputPollRunnable)
        mHandler.removeCallbacks(mPermissionPollRunnable)
        unregisterPermissionReceiver()

        val dt = mDriverThread
        mDriverThread = null
        if (dt == null) {
            notifyDisconnected()
            return
        }
        // DriverThread.stop() joins up to 1s; never block the main thread.
        mScope.launch {
            dt.stop()
            // 诊断：stop 返回后线程仍存活，说明 join 超时放行了，紧接着的重连
            // 就是「双实例」的现场。
            LogUtils.event(LOG_TAG, "Driver stop returned; alive threads=%d",
                    DriverThread.aliveInstanceCount())
            notifyDisconnected()
        }
    }

    private fun notifyDisconnected() {
        mHandler.post(object : Runnable {
            override fun run() {
                mListener.onUsbDisconnected(this@UsbDisplayConnection)
            }
        })
    }

    private fun fail(reason: String?) {
        if (mFailed || mDisconnecting) {
            return
        }
        mFailed = true
        mSilentPermissionWait = false
        LogUtils.w(this, "USB connection failed: " + reason)
        // 通道被关掉再重开时点显器会先灭一下，这是“闪一下”的另一条候选来源。
        LogUtils.event(LOG_TAG, "usb-fail reason=%s", reason)
        mHandler.removeCallbacks(mInputPollRunnable)
        mHandler.removeCallbacks(mPermissionPollRunnable)
        unregisterPermissionReceiver()
        // 失败时也要把死掉的串口句柄收掉：留着它再重开，下一次连接
        // 只会拿到同一个已经 shutdown 的端点（error 108）。
        val dt = mDriverThread
        mDriverThread = null
        if (dt != null) {
            mScope.launch {
                dt.stop()
            }
        }
        mHandler.post(object : Runnable {
            override fun run() {
                mListener.onUsbConnectFailed(this@UsbDisplayConnection, reason)
            }
        })
    }

    /** 读这块设备上次成功的驱动；没有记录/读取失败都返回 null，走默认顺序。 */
    private fun rememberedDriver(device: UsbDevice): String? = try {
        prefs().getString(
                UsbDriverPreference.keyOf(device.vendorId, device.productId), null)
    } catch (t: Throwable) {
        LogUtils.w(this, t, "Could not read the remembered USB driver")
        null
    }

    /** 记下点亮成功的驱动，供下次同 VID:PID 直接用。 */
    private fun rememberDriver() {
        val device = mDevice ?: return
        val driver = mDriverCode ?: return
        try {
            prefs().edit()
                    .putString(UsbDriverPreference.keyOf(
                            device.vendorId, device.productId), driver)
                    .apply()
        } catch (t: Throwable) {
            LogUtils.w(this, t, "Could not remember the USB driver for this display")
        }
    }

    private fun prefs() = mContext.getSharedPreferences(
            UsbDriverPreference.PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Some USB chips are shared by several drivers (CP2102 is used by both
     * BrailleMemo and Seika). Try the next candidate when the current driver
     * cannot initialize this particular device, fall back to the next one.
     */
    private fun tryNextDriver(failedDriver: String?) {
        if (mDisconnecting || mFailed) {
            return
        }
        val candidates = mDriverCandidates
        if (candidates == null || mDriverIndex + 1 >= candidates.size) {
            fail("brltty USB driver failed to initialize (" + failedDriver + ")")
            return
        }
        mDriverThread = null
        mDriverIndex += 1
        mDriverCode = candidates.get(mDriverIndex)
        LogUtils.i(this, "Trying fallback driver " + mDriverCode
                + " after " + failedDriver + " failed")
        startDriver()
    }

    private fun unregisterPermissionReceiver() {
        val receiver = mPermissionReceiver
        mPermissionReceiver = null
        if (receiver != null) {
            try {
                mContext.unregisterReceiver(receiver)
            } catch (e: IllegalArgumentException) {
                LogUtils.d(this, "Permission receiver was already unregistered")
            }
        }
    }

    /** The native USB backend does its own writes; this stream is never used. */
    private class NoOpOutputStream : OutputStream() {
        override fun write(b: Int) {
        }

        override fun write(b: ByteArray?, off: Int, len: Int) {
        }
    }
}
