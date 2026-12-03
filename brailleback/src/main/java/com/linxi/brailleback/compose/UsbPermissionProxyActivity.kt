/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package com.linxi.brailleback.compose

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.googlecode.eyesfree.braille.service.display.UsbDisplayConnection
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 透明的 USB 权限请求代理 Activity。
 *
 * <p>背景：Android 12+ 上由后台 Service 直接调 [UsbManager.requestPermission]，
 * 宿主没有可见窗口时，系统（尤其 MIUI / HyperOS）会自行关掉授权对话框，表现为
 * 「弹窗几秒后消失、应用始终没连上」。本 Activity 是一个不可见的可见窗口：
 * 服务端把设备交给它，由它持有前台窗口再发起请求；授权结果仍走应用内
 * [UsbDisplayConnection.ACTION_USB_PERMISSION] 广播，回灌服务端连接流程。
 *
 * <p>本类不做连接判断、不改驱动状态：成功 / 失败的处理全部留在 UsbDisplayConnection。
 */
class UsbPermissionProxyActivity : AppCompatActivity() {

    private var resultReceiver: BroadcastReceiver? = null

    /** 本实例是否持有当前的权限请求（见 [requestInFlight]）。 */
    private var ownsRequest = false

    // 本进程内广播，33+ 必须显式带 NOT_EXPORTED；旧重载只在 SDK < 33 生效。
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(android.R.style.Theme_Translucent_NoTitleBar)
        super.onCreate(savedInstanceState)

        val device = intent?.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
        val usbManager = getSystemService(Context.USB_SERVICE) as UsbManager?
        if (device == null || usbManager == null) {
            Log.w(LOG_TAG, "missing device or UsbManager, finishing")
            finish()
            return
        }

        // 系统因 device_filter 拉起（插入设备）：该设备能不能用，已经由系统那个
        // 确认框决定了。这里再 requestPermission 就是第二个一模一样的框。
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            Log.i(LOG_TAG, "launched by USB attach; leaving the prompt to the system")
            finish()
            return
        }

        // 已通过 device_filter 的「始终」授过权：系统这次只是替我们启动，
        // 不再弹一次请求框，直接退场，别在用户面前闪一下。
        if (usbManager.hasPermission(device)) {
            Log.i(LOG_TAG, "USB permission already granted, finishing")
            finish()
            return
        }

        // 同一次插拔有两条路径会走到这里（应用内代理、device_filter 的系统拉起），
        // 两条都调 requestPermission 的话系统会叠出两个一模一样的框。
        // 进程内只放行一次请求，后到者直接退场，让先到者那个框负责到底。
        if (!requestInFlight.compareAndSet(false, true)) {
            Log.i(LOG_TAG, "another permission request is in flight, finishing")
            finish()
            return
        }
        ownsRequest = true
        // 只压掉几乎同时到达的那一次请求；窗口过后自动放行，
        // 免得用户这次没点框，把后面重新插拔的授权也一起吞掉。
        lifecycleScope.launch {
            delay(DEDUP_WINDOW_MILLIS)
            if (ownsRequest) {
                ownsRequest = false
                requestInFlight.set(false)
            }
        }

        resultReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, received: Intent?) {
                Log.i(LOG_TAG, "USB permission result received by proxy, finishing")
                finish()
            }
        }
        val filter = IntentFilter(UsbDisplayConnection.ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(resultReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(resultReceiver, filter)
        }

        val permissionIntent = Intent(UsbDisplayConnection.ACTION_USB_PERMISSION)
            .setPackage(packageName)
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // 系统要往 PendingIntent 里填 EXTRA_PERMISSION_GRANTED，不可变会被静默丢掉。
            flags = flags or PendingIntent.FLAG_MUTABLE
        }
        val pending = PendingIntent.getBroadcast(this, 0, permissionIntent, flags)
        Log.i(LOG_TAG, "Proxy requesting USB permission for device id=${device.deviceId}")
        usbManager.requestPermission(device, pending)
    }

    override fun onDestroy() {
        resultReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (t: Throwable) {
                Log.w(LOG_TAG, "Unregister proxy permission receiver failed", t)
            }
        }
        resultReceiver = null
        if (ownsRequest) {
            ownsRequest = false
            requestInFlight.set(false)
        }
        super.onDestroy()
    }

    companion object {
        private const val LOG_TAG = "UsbPermissionProxy"

        /** 本进程内是否有一次 USB 权限请求正在等用户点。 */
        private val requestInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

        /** 去重窗口：同一次插拔的两条请求路径几乎同时到达。 */
        private const val DEDUP_WINDOW_MILLIS = 3_000L
    }
}
