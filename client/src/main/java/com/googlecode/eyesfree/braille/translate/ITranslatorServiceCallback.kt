/*
 * This file is auto-generated.  DO NOT MODIFY.
 *
 * 2026-12 Kotlin 化：内容逐行对应原 AIDL 生成的 Java 版本，线格式（Parcel 读写顺序、
 * transaction code、DESCRIPTOR 字符串、oneway 标志）一个字都没有改，只换了语言。
 * 改这里之前先确认 `ITranslatorService.aidl` 里同名方法的签名没有变。
 */
package com.googlecode.eyesfree.braille.translate

import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.RemoteException

interface ITranslatorServiceCallback : IInterface {

  /** Default implementation for ITranslatorServiceCallback. */
  class Default : ITranslatorServiceCallback {
    override fun onInit(status: Int) {}

    override fun asBinder(): IBinder? = null
  }

  /** Local-side IPC implementation stub class. */
  abstract class Stub : Binder(), ITranslatorServiceCallback {

    init {
      // Construct the stub at attach it to the interface.
      attachInterface(this, DESCRIPTOR)
    }

    override fun asBinder(): IBinder = this

    /**
     * 原 AIDL 生成的是 `public boolean onTransact`。Kotlin 覆写默认继承 `Binder` 的 protected，
     * 这里显式写成 `public`，保持与 Java 版一致的可见性（框架走虚分派，但 ABI 别悄悄变）。
     */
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
        TRANSACTION_onInit -> {
          val arg0: Int = data.readInt()
          this.onInit(arg0)
        }
        else -> return super.onTransact(code, data, reply, flags)
      }
      return true
    }

    private class Proxy(private val mRemote: IBinder) : ITranslatorServiceCallback {

      override fun asBinder(): IBinder = mRemote

      fun getInterfaceDescriptor(): String = DESCRIPTOR

      override fun onInit(status: Int) {
        val data = Parcel.obtain()
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          data.writeInt(status)
          mRemote.transact(TRANSACTION_onInit, data, null, IBinder.FLAG_ONEWAY)
        } finally {
          data.recycle()
        }
      }
    }

    companion object {
      /**
       * Cast an IBinder object into an
       * com.googlecode.eyesfree.braille.translate.ITranslatorServiceCallback interface,
       * generating a proxy if needed.
       */
      @JvmStatic
      fun asInterface(obj: IBinder?): ITranslatorServiceCallback? {
        if (obj == null) {
          return null
        }
        val iin: IInterface? = obj.queryLocalInterface(DESCRIPTOR)
        if (iin != null && iin is ITranslatorServiceCallback) {
          return iin
        }
        return Proxy(obj)
      }

      const val TRANSACTION_onInit: Int = IBinder.FIRST_CALL_TRANSACTION + 0
    }
  }

  companion object {
    const val DESCRIPTOR: String = "com.googlecode.eyesfree.braille.translate.ITranslatorServiceCallback"
  }

  @Throws(RemoteException::class)
  fun onInit(status: Int)
}
