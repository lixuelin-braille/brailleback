/*
 * This file is auto-generated.  DO NOT MODIFY.
 *
 * 2026-12 Kotlin 化：与 AIDL 生成的 Java 版逐行对应，Parcel 读写顺序、transaction code
 * 编号、oneway 标志、DESCRIPTOR 字符串均未改动；参数可空性与现有 override 保持一致。
 */
package com.googlecode.eyesfree.braille.display

import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.RemoteException

/** Interface for clients to talk to the braille display service. */
interface IBrailleService : IInterface {

  /** Default implementation for IBrailleService. */
  class Default : IBrailleService {

    /**
     * Register a callback for the [callingApp] which will receive certain braille display related
     * events.
     */
    override fun registerCallback(callback: IBrailleServiceCallback?): Boolean = false

    /** Unregister a previously registered callback for the [callingApp]. */
    override fun unregisterCallback(callback: IBrailleServiceCallback?) {}

    /**
     * Updates the main cells of the connected braille display with a given dot [pattern].
     *
     * @return `true` on success and `false` otherwise.
     */
    override fun displayDots(patterns: ByteArray?) {}

    /**
     * Asks the service to try to connect to a display. Normally, the service deals with connecting
     * and disconnecting based on whether the screen is on and whether there are connected clients.
     * This is intended to be used in response to an explicit user action.
     */
    override fun poll() {}

    /**
     * Asks the service to disconnect the currently connected braille display. Intended for an explicit
     * user action (e.g. a volume-key gesture that toggles the Bluetooth connection). The service stays
     * bound, so a later [poll] will reconnect.
     */
    override fun disconnect() {}

    override fun startUserDiscovery() {}

    override fun pairDevice(address: String?) {}

    override fun asBinder(): IBinder? = null
  }

  /** Local-side IPC implementation stub class. */
  abstract class Stub : Binder(), IBrailleService {

    init {
      attachInterface(this, DESCRIPTOR)
    }

    override fun asBinder(): IBinder = this

    public override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
      val descriptor: String = DESCRIPTOR
      if (code >= IBinder.FIRST_CALL_TRANSACTION && code <= IBinder.LAST_CALL_TRANSACTION) {
        data.enforceInterface(descriptor)
      }
      when (code) {
        INTERFACE_TRANSACTION -> {
          reply?.writeString(descriptor)
          return true
        }
      }
      when (code) {
        TRANSACTION_registerCallback -> {
          val arg0: IBrailleServiceCallback? =
            IBrailleServiceCallback.Stub.asInterface(data.readStrongBinder())
          val result: Boolean = this.registerCallback(arg0)
          reply?.writeNoException()
          reply?.writeInt(if (result) 1 else 0)
        }
        TRANSACTION_unregisterCallback -> {
          val arg0: IBrailleServiceCallback? =
            IBrailleServiceCallback.Stub.asInterface(data.readStrongBinder())
          this.unregisterCallback(arg0)
        }
        TRANSACTION_displayDots -> {
          val arg0: ByteArray? = data.createByteArray()
          this.displayDots(arg0)
          reply?.writeNoException()
        }
        TRANSACTION_poll -> {
          this.poll()
        }
        TRANSACTION_disconnect -> {
          this.disconnect()
        }
        TRANSACTION_startUserDiscovery -> {
          this.startUserDiscovery()
        }
        TRANSACTION_pairDevice -> {
          val arg0: String? = data.readString()
          this.pairDevice(arg0)
        }
        else -> return super.onTransact(code, data, reply, flags)
      }
      return true
    }

    private class Proxy(private val mRemote: IBinder) : IBrailleService {

      override fun asBinder(): IBinder = mRemote

      fun getInterfaceDescriptor(): String = DESCRIPTOR

      override fun registerCallback(callback: IBrailleServiceCallback?): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        val result: Boolean
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          data.writeStrongInterface(callback)
          mRemote.transact(TRANSACTION_registerCallback, data, reply, 0)
          reply.readException()
          result = 0 != reply.readInt()
        } finally {
          reply.recycle()
          data.recycle()
        }
        return result
      }

      override fun unregisterCallback(callback: IBrailleServiceCallback?) {
        val data = Parcel.obtain()
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          data.writeStrongInterface(callback)
          mRemote.transact(TRANSACTION_unregisterCallback, data, null, IBinder.FLAG_ONEWAY)
        } finally {
          data.recycle()
        }
      }

      override fun displayDots(patterns: ByteArray?) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          data.writeByteArray(patterns)
          mRemote.transact(TRANSACTION_displayDots, data, reply, 0)
          reply.readException()
        } finally {
          reply.recycle()
          data.recycle()
        }
      }

      override fun poll() {
        val data = Parcel.obtain()
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          mRemote.transact(TRANSACTION_poll, data, null, IBinder.FLAG_ONEWAY)
        } finally {
          data.recycle()
        }
      }

      override fun disconnect() {
        val data = Parcel.obtain()
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          mRemote.transact(TRANSACTION_disconnect, data, null, IBinder.FLAG_ONEWAY)
        } finally {
          data.recycle()
        }
      }

      override fun startUserDiscovery() {
        val data = Parcel.obtain()
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          mRemote.transact(TRANSACTION_startUserDiscovery, data, null, IBinder.FLAG_ONEWAY)
        } finally {
          data.recycle()
        }
      }

      override fun pairDevice(address: String?) {
        val data = Parcel.obtain()
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          data.writeString(address)
          mRemote.transact(TRANSACTION_pairDevice, data, null, IBinder.FLAG_ONEWAY)
        } finally {
          data.recycle()
        }
      }
    }

    companion object {
      /**
       * Cast an IBinder object into an
       * com.googlecode.eyesfree.braille.display.IBrailleService interface, generating a proxy if
       * needed.
       */
      @JvmStatic
      fun asInterface(obj: IBinder?): IBrailleService? {
        if (obj == null) {
          return null
        }
        val iin: IInterface? = obj.queryLocalInterface(DESCRIPTOR)
        if (iin != null && iin is IBrailleService) {
          return iin
        }
        return Proxy(obj)
      }

      const val TRANSACTION_registerCallback: Int = IBinder.FIRST_CALL_TRANSACTION + 0
      const val TRANSACTION_unregisterCallback: Int = IBinder.FIRST_CALL_TRANSACTION + 1
      const val TRANSACTION_displayDots: Int = IBinder.FIRST_CALL_TRANSACTION + 2
      const val TRANSACTION_poll: Int = IBinder.FIRST_CALL_TRANSACTION + 3
      const val TRANSACTION_disconnect: Int = IBinder.FIRST_CALL_TRANSACTION + 4
      const val TRANSACTION_startUserDiscovery: Int = IBinder.FIRST_CALL_TRANSACTION + 5
      const val TRANSACTION_pairDevice: Int = IBinder.FIRST_CALL_TRANSACTION + 6
    }
  }

  companion object {
    const val DESCRIPTOR: String = "com.googlecode.eyesfree.braille.display.IBrailleService"
  }

  /**
   * Register a callback for the [callingApp] which will receive certain braille display related
   * events.
   */
  @Throws(RemoteException::class)
  fun registerCallback(callback: IBrailleServiceCallback?): Boolean

  /** Unregister a previously registered callback for the [callingApp]. */
  @Throws(RemoteException::class)
  fun unregisterCallback(callback: IBrailleServiceCallback?)

  /**
   * Updates the main cells of the connected braille display with a given dot [pattern].
   *
   * @return `true` on success and `false` otherwise.
   */
  @Throws(RemoteException::class)
  fun displayDots(patterns: ByteArray?)

  /**
   * Asks the service to try to connect to a display. Normally, the service deals with connecting
   * and disconnecting based on whether the screen is on and whether there are connected clients.
   * This is intended to be used in response to an explicit user action.
   */
  @Throws(RemoteException::class)
  fun poll()

  /**
   * Asks the service to disconnect the currently connected braille display. Intended for an explicit
   * user action (e.g. a volume-key gesture that toggles the Bluetooth connection). The service stays
   * bound, so a later [poll] will reconnect.
   */
  @Throws(RemoteException::class)
  fun disconnect()

  @Throws(RemoteException::class)
  fun startUserDiscovery()

  @Throws(RemoteException::class)
  fun pairDevice(address: String?)
}
