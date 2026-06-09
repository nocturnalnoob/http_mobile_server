package com.example.http_server.util

import android.content.Context
import android.os.Environment
import com.example.http_server.server.ServerStatus

/** Persists user-configurable server settings (port and shared root folder). */
class ServerPreferences(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("server_prefs", Context.MODE_PRIVATE)

    var port: Int
        get() = prefs.getInt(KEY_PORT, ServerStatus.DEFAULT_PORT)
        set(value) = prefs.edit().putInt(KEY_PORT, value).apply()

    var rootPath: String
        get() = prefs.getString(KEY_ROOT, null) ?: defaultRoot()
        set(value) = prefs.edit().putString(KEY_ROOT, value).apply()

    private fun defaultRoot(): String =
        Environment.getExternalStorageDirectory()?.absolutePath ?: "/storage/emulated/0"

    private companion object {
        const val KEY_PORT = "port"
        const val KEY_ROOT = "root_path"
    }
}
