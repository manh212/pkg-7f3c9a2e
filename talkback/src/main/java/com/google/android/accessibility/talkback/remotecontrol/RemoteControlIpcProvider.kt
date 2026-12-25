package com.google.android.accessibility.talkback.remotecontrol

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import java.io.File

/**
 * Non-exported, same-app IPC ContentProvider running in Meridian's main AccessibilityService
 * process so isolated plugin processes (such as Meridian File Manager) can synchronously query
 * live Remote Control connection state and trigger bidirectional file/folder transfers.
 */
class RemoteControlIpcProvider : ContentProvider() {

  override fun onCreate(): Boolean = true

  override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
    val result = Bundle()
    val ctx = context ?: return result
    when (method) {
      METHOD_IS_CONNECTED -> {
        result.putBoolean(KEY_CONNECTED, RemoteControlManager.isConnected())
      }
      METHOD_SEND_FILE -> {
        val ok = if (!arg.isNullOrBlank()) {
          RemoteFileTransfer.sendFileOrFolder(ctx, File(arg))
        } else {
          false
        }
        result.putBoolean(KEY_OK, ok)
      }
    }
    return result
  }

  override fun query(
    uri: Uri,
    projection: Array<out String>?,
    selection: String?,
    selectionArgs: Array<out String>?,
    sortOrder: String?,
  ): Cursor? = null

  override fun getType(uri: Uri): String? = null

  override fun insert(uri: Uri, values: ContentValues?): Uri? = null

  override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

  override fun update(
    uri: Uri,
    values: ContentValues?,
    selection: String?,
    selectionArgs: Array<out String>?,
  ): Int = 0

  companion object {
    const val METHOD_IS_CONNECTED = "is_connected"
    const val METHOD_SEND_FILE = "send_file"
    const val KEY_CONNECTED = "connected"
    const val KEY_OK = "ok"

    @JvmStatic
    fun authority(context: Context): String = "${context.packageName}.remote_control_ipc"

    @JvmStatic
    fun queryConnected(context: Context): Boolean {
      if (RemoteControlManager.isConnected()) return true
      return runCatching {
        val uri = Uri.parse("content://${authority(context)}")
        val bundle = context.contentResolver.call(uri, METHOD_IS_CONNECTED, null, null)
        bundle?.getBoolean(KEY_CONNECTED, false) == true
      }.getOrDefault(false)
    }

    @JvmStatic
    fun requestSendFile(context: Context, file: File): Boolean {
      if (!file.exists()) return false
      if (RemoteControlManager.isConnected()) {
        return RemoteFileTransfer.sendFileOrFolder(context, file)
      }
      return runCatching {
        val uri = Uri.parse("content://${authority(context)}")
        val bundle = context.contentResolver.call(uri, METHOD_SEND_FILE, file.absolutePath, null)
        bundle?.getBoolean(KEY_OK, false) == true
      }.getOrDefault(false)
    }
  }
}
