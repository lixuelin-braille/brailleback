/*
 * This file is auto-generated.  DO NOT MODIFY.
 *
 * 2026-12 Kotlin 化：与 AIDL 生成的 Java 版逐行对应，Parcel 读写顺序、transaction code
 * 编号、DESCRIPTOR 字符串均未改动；参数可空性与现有调用方的 override 保持一致。
 */
package com.googlecode.eyesfree.braille.translate

import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.Parcelable
import android.os.RemoteException

interface ITranslatorService : IInterface {

  /** Default implementation for ITranslatorService. */
  class Default : ITranslatorService {

    /**
     * Sets a callback to be called when the service is ready to translate. Using any of the other
     * methods in this interface before the callback is called with a successful status will return
     * failure.
     */
    override fun setCallback(callback: ITranslatorServiceCallback?) {}

    /**
     * Returns a list of translation tables that are available on the system.
     *
     * 原 Java 版这里是 `return null`；但这个 Default 类从来没有被实例化过，而接口签名要求非空，
     * 所以改成空清单，语义等价（"没有实现"），也避免调用方解引用时炸。
     */
    override fun getTableInfos(): Array<TableInfo> = emptyArray()

    /** Makes sure that the given table id is valid and that the table compiles. */
    override fun checkTable(tableId: String?): Boolean = false

    /**
     * Translates [text] into braille according to the given [tableId]. [cursorPosition], if
     * non-negative, will be mapped to the corresponding position in the translation result. If
     * [computerBrailleAtCursor] is set, then the word underneath the cursor will be expanded into
     * computer braille (if using a literary braille table). Returns null on fatal translation
     * errors.
     */
    override fun translate(
      text: String?,
      tableId: String?,
      cursorPosition: Int,
      computerBrailleAtCursor: Boolean,
    ): TranslationResult? = null

    /**
     * Translates braille cells into text according to the given table id. Returns null on fatal
     * translation errors.
     */
    override fun backTranslate(cells: ByteArray?, tableId: String?): String? = null

    override fun asBinder(): IBinder? = null
  }

  /** Local-side IPC implementation stub class. */
  abstract class Stub : Binder(), ITranslatorService {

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
        TRANSACTION_setCallback -> {
          val arg0: ITranslatorServiceCallback? =
            ITranslatorServiceCallback.Stub.asInterface(data.readStrongBinder())
          this.setCallback(arg0)
          reply?.writeNoException()
        }
        TRANSACTION_getTableInfos -> {
          val result: Array<TableInfo> = this.getTableInfos()
          reply?.writeNoException()
          reply?.writeTypedArray(result, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
        }
        TRANSACTION_checkTable -> {
          val arg0: String? = data.readString()
          val result: Boolean = this.checkTable(arg0)
          reply?.writeNoException()
          reply?.writeInt(if (result) 1 else 0)
        }
        TRANSACTION_translate -> {
          val arg0: String? = data.readString()
          val arg1: String? = data.readString()
          val arg2: Int = data.readInt()
          val arg3: Boolean = 0 != data.readInt()
          val result: TranslationResult? = this.translate(arg0, arg1, arg2, arg3)
          reply?.writeNoException()
          reply?.let { _Parcel.writeTypedObject(it, result, Parcelable.PARCELABLE_WRITE_RETURN_VALUE) }
        }
        TRANSACTION_backTranslate -> {
          val arg0: ByteArray? = data.createByteArray()
          val arg1: String? = data.readString()
          val result: String? = this.backTranslate(arg0, arg1)
          reply?.writeNoException()
          reply?.writeString(result)
        }
        else -> return super.onTransact(code, data, reply, flags)
      }
      return true
    }

    private class Proxy(private val mRemote: IBinder) : ITranslatorService {

      override fun asBinder(): IBinder = mRemote

      fun getInterfaceDescriptor(): String = DESCRIPTOR

      override fun setCallback(callback: ITranslatorServiceCallback?) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          data.writeStrongInterface(callback)
          mRemote.transact(TRANSACTION_setCallback, data, reply, 0)
          reply.readException()
        } finally {
          reply.recycle()
          data.recycle()
        }
      }

      override fun getTableInfos(): Array<TableInfo> {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        val result: Array<TableInfo>
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          mRemote.transact(TRANSACTION_getTableInfos, data, reply, 0)
          reply.readException()
          result = reply.createTypedArray(TableInfo.CREATOR) ?: emptyArray()
        } finally {
          reply.recycle()
          data.recycle()
        }
        return result
      }

      override fun checkTable(tableId: String?): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        val result: Boolean
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          data.writeString(tableId)
          mRemote.transact(TRANSACTION_checkTable, data, reply, 0)
          reply.readException()
          result = 0 != reply.readInt()
        } finally {
          reply.recycle()
          data.recycle()
        }
        return result
      }

      override fun translate(
        text: String?,
        tableId: String?,
        cursorPosition: Int,
        computerBrailleAtCursor: Boolean,
      ): TranslationResult? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        val result: TranslationResult?
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          data.writeString(text)
          data.writeString(tableId)
          data.writeInt(cursorPosition)
          data.writeInt(if (computerBrailleAtCursor) 1 else 0)
          mRemote.transact(TRANSACTION_translate, data, reply, 0)
          reply.readException()
          result = _Parcel.readTypedObject(reply, TranslationResult.CREATOR)
        } finally {
          reply.recycle()
          data.recycle()
        }
        return result
      }

      override fun backTranslate(cells: ByteArray?, tableId: String?): String? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        val result: String?
        try {
          data.writeInterfaceToken(DESCRIPTOR)
          data.writeByteArray(cells)
          data.writeString(tableId)
          mRemote.transact(TRANSACTION_backTranslate, data, reply, 0)
          reply.readException()
          result = reply.readString()
        } finally {
          reply.recycle()
          data.recycle()
        }
        return result
      }
    }

    companion object {
      /**
       * Cast an IBinder object into an
       * com.googlecode.eyesfree.braille.translate.ITranslatorService interface, generating a proxy
       * if needed.
       */
      @JvmStatic
      fun asInterface(obj: IBinder?): ITranslatorService? {
        if (obj == null) {
          return null
        }
        val iin: IInterface? = obj.queryLocalInterface(DESCRIPTOR)
        if (iin != null && iin is ITranslatorService) {
          return iin
        }
        return Proxy(obj)
      }

      const val TRANSACTION_setCallback: Int = IBinder.FIRST_CALL_TRANSACTION + 0
      const val TRANSACTION_getTableInfos: Int = IBinder.FIRST_CALL_TRANSACTION + 1
      const val TRANSACTION_checkTable: Int = IBinder.FIRST_CALL_TRANSACTION + 2
      const val TRANSACTION_translate: Int = IBinder.FIRST_CALL_TRANSACTION + 3
      const val TRANSACTION_backTranslate: Int = IBinder.FIRST_CALL_TRANSACTION + 4
    }
  }

  companion object {
    const val DESCRIPTOR: String = "com.googlecode.eyesfree.braille.translate.ITranslatorService"
  }

  /**
   * Sets a callback to be called when the service is ready to translate. Using any of the other
   * methods in this interface before the callback is called with a successful status will return
   * failure.
   */
  @Throws(RemoteException::class)
  fun setCallback(callback: ITranslatorServiceCallback?)

  /** Returns a list of translation tables that are available on the system. */
  @Throws(RemoteException::class)
  fun getTableInfos(): Array<TableInfo>

  /** Makes sure that the given table id is valid and that the table compiles. */
  @Throws(RemoteException::class)
  fun checkTable(tableId: String?): Boolean

  /**
   * Translates [text] into braille according to the given [tableId]. [cursorPosition], if
   * non-negative, will be mapped to the corresponding position in the translation result. If
   * [computerBrailleAtCursor] is set, then the word underneath the cursor will be expanded into
   * computer braille (if using a literary braille table).
   *
   * Returns null on fatal translation errors.
   */
  @Throws(RemoteException::class)
  fun translate(
    text: String?,
    tableId: String?,
    cursorPosition: Int,
    computerBrailleAtCursor: Boolean,
  ): TranslationResult?

  /**
   * Translates braille cells into text according to the given table id. Returns null on fatal
   * translation errors.
   */
  @Throws(RemoteException::class)
  fun backTranslate(cells: ByteArray?, tableId: String?): String?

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
