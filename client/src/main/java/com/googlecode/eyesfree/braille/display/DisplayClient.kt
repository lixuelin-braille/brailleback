/*
 * Copyright (C) 2012 Google Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.googlecode.eyesfree.braille.display

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Handler
import android.os.IBinder
import android.os.Message
import android.os.RemoteException
import android.util.Log

/** A client for the braille display service. */
class DisplayClient(context: Context) : Display {
    companion object {
        private const val LOG_TAG = "DisplayClient"

        /** Service name used for connecting to the service. */
        const val ACTION_DISPLAY_SERVICE =
            "com.googlecode.eyesfree.braille.service.ACTION_DISPLAY_SERVICE"

        // 退避节奏统一走 RebindBackoff：快速指数退避封顶后转分钟级低频回连。

        private const val MSG_REPORT_CONNECTION_STATE = 1
        private const val MSG_REPORT_CONNECTION_CHANGE_PROGRESS = 2
        private const val MSG_REPORT_INPUT_EVENT = 3
        private const val MSG_REBIND_SERVICE = 4
        private const val MSG_REPORT_DEVICE_LIST = 5
    }

    /** Holder for the three parallel arrays delivered in one list message. */
    private class DeviceListPayload(
        val addresses: Array<out String>?,
        val names: Array<out String?>?,
        val states: IntArray?
    )

    @Volatile
    private var mConnectionStateChangeListener: Display.OnConnectionStateChangeListener? = null
    @Volatile
    private var mConnectionChangeProgressListener: Display.OnConnectionChangeProgressListener? = null
    @Volatile
    private var mInputEventListener: Display.OnInputEventListener? = null
    @Volatile
    private var mDeviceListListener: Display.OnDeviceListListener? = null
    private val mContext: Context = context
    private val mHandler = DisplayHandler()
    private var mConnection: Connection? = null
    private var mCurrentConnectionState = Display.STATE_UNKNOWN
    private var mDisplayProperties: BrailleDisplayProperties? = null
    private val mServiceCallback = ServiceCallback()

    /** Protected by synchronizing on mHandler. */
    private var mNumFailedBinds = 0
    @Volatile
    private var mShutdown = false

    init {
        doBindService()
    }

    override fun setOnConnectionStateChangeListener(listener: Display.OnConnectionStateChangeListener?) {
        mConnectionStateChangeListener = listener
    }

    override fun setOnConnectionChangeProgressListener(listener: Display.OnConnectionChangeProgressListener?) {
        mConnectionChangeProgressListener = listener
    }

    override fun setOnInputEventListener(listener: Display.OnInputEventListener?) {
        mInputEventListener = listener
    }

    override fun setOnDeviceListListener(listener: Display.OnDeviceListListener?) {
        mDeviceListListener = listener
    }

    override val displayProperties: BrailleDisplayProperties?
        get() = mDisplayProperties

    override fun displayDots(
        patterns: ByteArray?, text: CharSequence?, brailleToTextPositions: IntArray?
    ) {
        val localService = brailleService
        if (localService != null) {
            try {
                localService.displayDots(patterns)
            } catch (ex: RemoteException) {
                Log.e(LOG_TAG, "Error in displayDots", ex)
            }
        } else {
            Log.v(LOG_TAG, "Error in displayDots: service not connected")
        }
    }

    override fun poll() {
        val localService = brailleService
        if (localService != null) {
            try {
                localService.poll()
            } catch (ex: RemoteException) {
                Log.e(LOG_TAG, "Error in poll", ex)
            }
        } else {
            Log.v(LOG_TAG, "Error in poll: service not connected")
        }
    }

    override fun shutdown() {
        mShutdown = true
        doUnbindService()
    }

    override fun disconnect() {
        val localService = brailleService
        if (localService != null) {
            try {
                localService.disconnect()
            } catch (ex: RemoteException) {
                Log.e(LOG_TAG, "Error in disconnect", ex)
            }
        } else {
            Log.v(LOG_TAG, "Error in disconnect: service not connected")
        }
    }

    override fun startUserDiscovery() {
        val localService = brailleService
        if (localService != null) {
            try {
                localService.startUserDiscovery()
            } catch (ex: RemoteException) {
                Log.e(LOG_TAG, "Error in startUserDiscovery", ex)
            }
        } else {
            Log.v(LOG_TAG, "Error in startUserDiscovery: service not connected")
        }
    }

    override fun pairDevice(address: String) {
        val localService = brailleService
        if (localService != null) {
            try {
                localService.pairDevice(address)
            } catch (ex: RemoteException) {
                Log.e(LOG_TAG, "Error in pairDevice", ex)
            }
        } else {
            Log.v(LOG_TAG, "Error in pairDevice: service not connected")
        }
    }

    override val isSimulated: Boolean
        get() = false

    // NOTE: The methods in this class will be executed in the main application
    // thread.
    private inner class Connection : ServiceConnection {
        @Volatile
        var mService: IBrailleService? = null

        override fun onServiceConnected(className: ComponentName, binder: IBinder) {
            Log.i(LOG_TAG, "Connected to braille service")
            val localService = IBrailleService.Stub.asInterface(binder)
            if (localService == null) {
                // binder 非空时 asInterface 只可能返回代理或本地实例；走到这里说明线格式对不上，
                // 记一条日志，交给断连处理器重绑，不要在下面直接解引用。
                Log.e(LOG_TAG, "Braille service binder resolved to null")
                return
            }
            try {
                localService.registerCallback(mServiceCallback)
                mService = localService
                synchronized(mHandler) {
                    mNumFailedBinds = 0
                }
            } catch (e: RemoteException) {
                // In this case the service has crashed before we could even do
                // anything with it.
                Log.e(LOG_TAG, "Failed to register callback on service", e)
                // We should get a disconnected call and the rebind and failure
                // reporting happens in that handler.
            }
        }

        override fun onServiceDisconnected(className: ComponentName) {
            mService = null
            Log.e(LOG_TAG, "Disconnected from braille service")
            // Report display disconnected for now, this will turn into a
            // connected state or error state depending on how the retrying goes.
            mHandler.reportConnectionState(Display.STATE_NOT_CONNECTED, null)
            mHandler.scheduleRebind()
        }
    }

    // NOTE: The methods of this class will be executed in the IPC thread pool
    // and not on the main application thread.
    private inner class ServiceCallback : IBrailleServiceCallback.Stub() {
        override fun onDisplayConnected(displayProperties: BrailleDisplayProperties?) {
            mHandler.reportConnectionState(Display.STATE_CONNECTED, displayProperties)
        }

        override fun onDisplayDisconnected() {
            mHandler.reportConnectionState(Display.STATE_NOT_CONNECTED, null)
        }

        override fun onInput(inputEvent: BrailleInputEvent?) {
            mHandler.reportInputEvent(inputEvent)
        }

        override fun onConnectionChangeProgress(description: String?) {
            mHandler.reportConnectionChangeProgress(description)
        }

        override fun onDeviceListChanged(
            addresses: Array<out String>?,
            names: Array<out String?>?,
            states: IntArray?
        ) {
            mHandler.reportDeviceList(addresses, names, states)
        }
    }

    private fun doBindService() {
        val localConnection = Connection()
        val serviceIntent = Intent(ACTION_DISPLAY_SERVICE)
        val pm = mContext.packageManager
        val resolveInfo = pm.queryIntentServices(serviceIntent, 0)
        if (resolveInfo == null || resolveInfo.isEmpty()) {
            Log.e(LOG_TAG, "Unable to create serviceIntent")
            return
        }
        // 同机可能同时装着声明同一 action 的其它盲文实现（如 Google 原版 BrailleBack），
        // 直接取 [0] 会绑到别人的服务并抛出 SecurityException。本应用自己声明了这个
        // action 时优先绑自己；否则（读屏等外部宿主）退回原来的解析顺序。
        val serviceInfo = resolveInfo.firstOrNull {
            it.serviceInfo.packageName == mContext.packageName
        } ?: resolveInfo[0]
        val packageName = serviceInfo.serviceInfo.packageName
        val className = serviceInfo.serviceInfo.name
        val component = ComponentName(packageName, className)

        // Create a new intent. Use the old one for extras and such reuse
        val explicitIntent = Intent(serviceIntent)
        explicitIntent.setComponent(component)

        if (!mContext.bindService(explicitIntent, localConnection, Context.BIND_AUTO_CREATE)) {
            Log.e(LOG_TAG, "Failed to bind Service")
            mHandler.scheduleRebind()
            return
        }
        mConnection = localConnection
        Log.i(LOG_TAG, "Bound to braille service")
    }

    private fun doUnbindService() {
        val localService = brailleService
        if (localService != null) {
            try {
                localService.unregisterCallback(mServiceCallback)
            } catch (e: RemoteException) {
                // Nothing to do if the service can't be reached.
            }
        }
        val localConnection = mConnection
        if (localConnection != null) {
            try {
                mContext.unbindService(localConnection)
            } catch (e: IllegalArgumentException) {
                // 连接已被系统释放（服务进程重启过一次，或 shutdown 被调了两遍）。
                // 不接住这个异常会直接炸掉宿主进程：无障碍服务每重连一次就崩一次，
                // 现场表现就是「跟几次就停、点显一直吊在最后一屏、进程反复被杀」。
                Log.w(LOG_TAG, "unbindService: connection already released", e)
            }
            mConnection = null
        }
    }

    private val brailleService: IBrailleService?
        get() = mConnection?.mService

    private inner class DisplayHandler : Handler() {
        fun reportConnectionState(newState: Int, displayProperties: BrailleDisplayProperties?) {
            obtainMessage(MSG_REPORT_CONNECTION_STATE, newState, 0, displayProperties)
                .sendToTarget()
        }

        fun reportConnectionChangeProgress(description: String?) {
            obtainMessage(MSG_REPORT_CONNECTION_CHANGE_PROGRESS, description).sendToTarget()
        }

        fun reportInputEvent(event: BrailleInputEvent?) {
            obtainMessage(MSG_REPORT_INPUT_EVENT, event).sendToTarget()
        }

        fun reportDeviceList(
            addresses: Array<out String>?,
            names: Array<out String?>?,
            states: IntArray?
        ) {
            obtainMessage(MSG_REPORT_DEVICE_LIST,
                    DeviceListPayload(addresses, names, states)).sendToTarget()
        }

        fun scheduleRebind() {
            synchronized(this) {
                if (mShutdown) {
                    return
                }
                val wasLowFrequency = RebindBackoff.isLowFrequency(mNumFailedBinds)
                val delay = RebindBackoff.delayFor(mNumFailedBinds)
                sendEmptyMessageDelayed(MSG_REBIND_SERVICE, delay)
                ++mNumFailedBinds
                // 刚从快速退避进入低频档时上报一次错误态；之后靠周期回连，
                // 不再每轮重复报 STATE_ERROR，避免状态/播报抖动。
                if (!wasLowFrequency && RebindBackoff.isLowFrequency(mNumFailedBinds)) {
                    reportConnectionState(Display.STATE_ERROR, null)
                }
                Log.w(LOG_TAG, "Will rebind to braille service in $delay ms.")
            }
        }

        override fun handleMessage(msg: Message) {
            if (mShutdown) {
                return
            }
            when (msg.what) {
                MSG_REPORT_CONNECTION_STATE ->
                    handleReportConnectionState(msg.arg1, msg.obj as BrailleDisplayProperties?)
                MSG_REPORT_CONNECTION_CHANGE_PROGRESS ->
                    handleReportConnectionChangeProgress(msg.obj as String?)
                MSG_REPORT_INPUT_EVENT ->
                    handleReportInputEvent(msg.obj as BrailleInputEvent?)
                MSG_REPORT_DEVICE_LIST ->
                    handleReportDeviceList(msg.obj as DeviceListPayload)
                MSG_REBIND_SERVICE -> handleRebindService()
            }
        }

        private fun handleReportConnectionState(
            newState: Int, displayProperties: BrailleDisplayProperties?
        ) {
            mDisplayProperties = displayProperties
            val localListener = mConnectionStateChangeListener
            if (newState != mCurrentConnectionState && localListener != null) {
                localListener.onConnectionStateChanged(newState)
            }
            mCurrentConnectionState = newState
        }

        private fun handleReportConnectionChangeProgress(description: String?) {
            val localListener = mConnectionChangeProgressListener
            if (localListener != null) {
                localListener.onConnectionChangeProgress(description)
            }
        }

        private fun handleReportInputEvent(event: BrailleInputEvent?) {
            // 事件为空就丢弃：协议允许空上报，以前这里会直接 NPE 掉整个回调线程。
            val localListener = mInputEventListener ?: return
            val input = event ?: return
            localListener.onInputEvent(input)
        }

        private fun handleReportDeviceList(payload: DeviceListPayload) {
            val localListener = mDeviceListListener ?: return
            val addresses = payload.addresses ?: emptyArray()
            val names = payload.names ?: emptyArray()
            val states = payload.states ?: IntArray(0)
            val entries = addresses.indices.map { index ->
                DeviceListEntry(
                    address = addresses[index],
                    name = names.getOrNull(index),
                    state = states.getOrElse(index) { DeviceListEntry.STATE_UNPAIRED }
                )
            }
            localListener.onDeviceListChanged(entries)
        }

        private fun handleRebindService() {
            if (mConnection != null) {
                doUnbindService()
            }
            doBindService()
        }
    }
}
