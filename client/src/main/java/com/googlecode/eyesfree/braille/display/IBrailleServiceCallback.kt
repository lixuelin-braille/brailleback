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
import android.os.Parcelable
import android.os.RemoteException

/**
 * Callback interface that a braille display client can expose to get information about various
 * braille display events.
 */
interface IBrailleServiceCallback : IInterface {

  /** Default implementation for IBrailleServiceCallback. */
  class Default : IBrailleServiceCallback {
    override fun onDisplayConnected(displayProperties: BrailleDisplayProperties?) {}

    override fun onDisplayDisconnected() {}

    override fun onInput(inputEvent: BrailleInputEvent?) {}

    override fun onConnectionChangeProgress(descroption: String?) {}

    override fun onDeviceListChanged(
      addresses: Array<out String>?,
      names: Array<out String?>?,
      states: IntArray?,
    ) {}

    override fun asBinder(): IBinder? = null
  }

  /** Local-side IPC implementation stub class. */
  abstract class Stub : Binder(), IBrailleServiceCallback {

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
        TRANSACTION_onDisplayConnected -> {
          val arg0: BrailleDisplayProperties? =
            _Parcel.readTypedObject(data, BrailleDisplayProperties.CREATOR)
          this.onDisplayConnected(arg0)
          reply?.writeNoException()
        }
        TRANSACTION_onDisplayDisconnected -> {
          this.onDisplayDisconnected()
          reply?.writeNoException()
        }
        TRANSACTION_onInput -> {
          val arg0: BrailleInputEvent? = _Parcel.readTypedObject(data, BrailleInputEvent.CREATOR)
          this.onInput(arg0)
          reply?.writeNoException()
        }
        TRANSACTION_onConnectionChangeProgress -> {
          val arg0: String? = data.readString()
          this.onConnectionChangeProgress(arg0)
        }
        TRANSACTION_onDeviceListChanged -> {
          val arg0: Array<String>? = data.createStringArray()
          val arg1: Array<String>? = data.createStringArray()
          val arg2: IntArray? = data.createIntArray()
          this.onDeviceListChanged(arg0, arg1, arg2)
        }
        else -> return super.onTransact(code, data, reply, flags)
      }
      return true
    }

    private class Proxy(private val mRemote: IBinder) : IBrailleServiceCallback {

      override fun asBinder(): IBinder = mRemote

      fun getInterfaceDescriptor(): String = DESCRIPTOR

      override fun onDisplayConnected(displayProperties: BrailleDisplayProperties?) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          _Parcel.writeTypedObject(data, displayProperties, 0)
          mRemote.transact(TRANSACTION_onDisplayConnected, data, reply, 0)
          reply.readException()
        } finally {
          reply.recycle()
          data.recycle()
        }
      }

      override fun onDisplayDisconnected() {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          mRemote.transact(TRANSACTION_onDisplayDisconnected, data, reply, 0)
          reply.readException()
        } finally {
          reply.recycle()
          data.recycle()
        }
      }

      override fun onInput(inputEvent: BrailleInputEvent?) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          _Parcel.writeTypedObject(data, inputEvent, 0)
          mRemote.transact(TRANSACTION_onInput, data, reply, 0)
          reply.readException()
        } finally {
          reply.recycle()
          data.recycle()
        }
      }

      override fun onConnectionChangeProgress(descroption: String?) {
        val data = Parcel.obtain()
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          data.writeString(descroption)
          mRemote.transact(TRANSACTION_onConnectionChangeProgress, data, null, IBinder.FLAG_ONEWAY)
        } finally {
          data.recycle()
        }
      }

      override fun onDeviceListChanged(
        addresses: Array<out String>?,
        names: Array<out String?>?,
        states: IntArray?,
      ) {
        val data = Parcel.obtain()
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          data.writeStringArray(addresses)
          data.writeStringArray(names)
          data.writeIntArray(states)
          mRemote.transact(TRANSACTION_onDeviceListChanged, data, null, IBinder.FLAG_ONEWAY)
        } finally {
          data.recycle()
        }
      }
    }

    companion object {
      /**
       * Cast an IBinder object into an
       * com.googlecode.eyesfree.braille.display.IBrailleServiceCallback interface, generating a
       * proxy if needed.
       */
      @JvmStatic
      fun asInterface(obj: IBinder?): IBrailleServiceCallback? {
        if (obj == null) {
          return null
        }
        val iin: IInterface? = obj.queryLocalInterface(DESCRIPTOR)
        if (iin != null && iin is IBrailleServiceCallback) {
          return iin
        }
        return Proxy(obj)
      }

      const val TRANSACTION_onDisplayConnected: Int = IBinder.FIRST_CALL_TRANSACTION + 0
      const val TRANSACTION_onDisplayDisconnected: Int = IBinder.FIRST_CALL_TRANSACTION + 1
      const val TRANSACTION_onInput: Int = IBinder.FIRST_CALL_TRANSACTION + 2
      const val TRANSACTION_onConnectionChangeProgress: Int = IBinder.FIRST_CALL_TRANSACTION + 3
      const val TRANSACTION_onDeviceListChanged: Int = IBinder.FIRST_CALL_TRANSACTION + 4
    }
  }

  companion object {
    const val DESCRIPTOR: String = "com.googlecode.eyesfree.braille.display.IBrailleServiceCallback"
  }

  @Throws(RemoteException::class)
  fun onDisplayConnected(displayProperties: BrailleDisplayProperties?)

  @Throws(RemoteException::class)
  fun onDisplayDisconnected()

  @Throws(RemoteException::class)
  fun onInput(inputEvent: BrailleInputEvent?)

  @Throws(RemoteException::class)
  fun onConnectionChangeProgress(descroption: String?)

  @Throws(RemoteException::class)
  fun onDeviceListChanged(
    addresses: Array<out String>?,
    names: Array<out String?>?,
    states: IntArray?,
  )

  /** @hide */
  object _Parcel {
    fun <T> readTypedObject(parcel: Parcel, c: Parcelable.Creator<T>): T? =
      if (parcel.readInt() != 0) c.createFromParcel(parcel) else null

    fun <T : Parcelable> writeTypedObject(parcel: Parcel, value: T?, parcelableFlags: Int) {
      if (value != null) {
        parcel.writeInt(1)
        value.writeToParcel(parcel, parcelableFlags)
      } else {
        parcel.writeInt(0)
      }
    }
  }
}
