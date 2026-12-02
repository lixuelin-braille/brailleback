/*
 * This file is auto-generated.  DO NOT MODIFY.
 *
 * 2026-12 Kotlin 化：与 AIDL 生成的 Java 版逐行对应，Parcel 读写顺序、transaction code、
 * oneway 标志、DESCRIPTOR 字符串均未改动。
 */
package com.googlecode.eyesfree.braille.selfbraille

import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.Parcelable
import android.os.RemoteException

/** Interface for a client to control braille output for a part of the accessibility node tree. */
interface ISelfBrailleService : IInterface {

  /** Default implementation for ISelfBrailleService. */
  class Default : ISelfBrailleService {
    override fun write(clientToken: IBinder?, writeData: WriteData?) {}

    override fun disconnect(clientToken: IBinder?) {}

    override fun asBinder(): IBinder? = null
  }

  /** Local-side IPC implementation stub class. */
  abstract class Stub : Binder(), ISelfBrailleService {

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
        TRANSACTION_write -> {
          val arg0: IBinder? = data.readStrongBinder()
          val arg1: WriteData? = _Parcel.readTypedObject(data, WriteData.CREATOR)
          this.write(arg0, arg1)
          reply?.writeNoException()
        }
        TRANSACTION_disconnect -> {
          val arg0: IBinder? = data.readStrongBinder()
          this.disconnect(arg0)
        }
        else -> return super.onTransact(code, data, reply, flags)
      }
      return true
    }

    private class Proxy(private val mRemote: IBinder) : ISelfBrailleService {

      override fun asBinder(): IBinder = mRemote

      fun getInterfaceDescriptor(): String = DESCRIPTOR

      override fun write(clientToken: IBinder?, writeData: WriteData?) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          data.writeStrongBinder(clientToken)
          _Parcel.writeTypedObject(data, writeData, 0)
          mRemote.transact(TRANSACTION_write, data, reply, 0)
          reply.readException()
        } finally {
          reply.recycle()
          data.recycle()
        }
      }

      override fun disconnect(clientToken: IBinder?) {
        val data = Parcel.obtain()
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          data.writeStrongBinder(clientToken)
          mRemote.transact(TRANSACTION_disconnect, data, null, IBinder.FLAG_ONEWAY)
        } finally {
          data.recycle()
        }
      }
    }

    companion object {
      /**
       * Cast an IBinder object into an
       * com.googlecode.eyesfree.braille.selfbraille.ISelfBrailleService interface,
       * generating a proxy if needed.
       */
      @JvmStatic
      fun asInterface(obj: IBinder?): ISelfBrailleService? {
        if (obj == null) {
          return null
        }
        val iin: IInterface? = obj.queryLocalInterface(DESCRIPTOR)
        if (iin != null && iin is ISelfBrailleService) {
          return iin
        }
        return Proxy(obj)
      }

      const val TRANSACTION_write: Int = IBinder.FIRST_CALL_TRANSACTION + 0
      const val TRANSACTION_disconnect: Int = IBinder.FIRST_CALL_TRANSACTION + 1
    }
  }

  companion object {
    const val DESCRIPTOR: String = "com.googlecode.eyesfree.braille.selfbraille.ISelfBrailleService"
  }

  @Throws(RemoteException::class)
  fun write(clientToken: IBinder?, writeData: WriteData?)

  @Throws(RemoteException::class)
  fun disconnect(clientToken: IBinder?)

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
