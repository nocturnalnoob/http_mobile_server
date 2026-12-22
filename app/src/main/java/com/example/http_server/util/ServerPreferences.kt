package com.example.http_server.util

import android.content.Context
import android.os.Environment
import com.example.http_server.server.ServerState

/** The settings the user can change. */
class ServerPreferences(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("server_prefs", Context.MODE_PRIVATE)

    var port: Int
        get() = prefs.getInt(KEY_PORT, ServerState.DEFAULT_PORT)
        set(value) = prefs.edit().putInt(KEY_PORT, value).apply()

    var rootPath: String
        get() = prefs.getString(KEY_ROOT, null) ?: defaultRoot()
        set(value) = prefs.edit().putString(KEY_ROOT, value).apply()

    /** The user's own OpenSubtitles key; empty to use the built-in one. */
    var subtitlesKey: String
        get() = prefs.getString(KEY_SUBTITLES, null).orEmpty()
        set(value) = prefs.edit().putString(KEY_SUBTITLES, value).apply()

    private fun defaultRoot(): String =
        Environment.getExternalStorageDirectory()?.absolutePath ?: "/storage/emulated/0"

    private companion object {
        const val KEY_PORT = "port"
        const val KEY_ROOT = "root_path"
        const val KEY_SUBTITLES = "subtitles_key"
    }
}
