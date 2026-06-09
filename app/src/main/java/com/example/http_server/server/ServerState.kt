package com.example.http_server.server

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A single line in the live server log shown in the app UI. */
data class LogEntry(
    val timestamp: Long,
    val message: String,
) {
    val time: String
        get() = TIME_FORMAT.format(Date(timestamp))

    private companion object {
        val TIME_FORMAT = SimpleDateFormat("HH:mm:ss", Locale.US)
    }
}

/** Immutable snapshot of everything the UI needs to render the server. */
data class ServerStatus(
    val isRunning: Boolean = false,
    val port: Int = DEFAULT_PORT,
    val rootPath: String = "",
    val ipAddress: String? = null,
    val log: List<LogEntry> = emptyList(),
) {
    val url: String?
        get() = ipAddress?.let { "http://$it:$port" }

    companion object {
        const val DEFAULT_PORT = 8080
    }
}

/**
 * Process-wide source of truth for the HTTP server. The foreground service updates it and the
 * Compose UI observes it. Kept as a singleton so the UI stays in sync even if the Activity is
 * recreated while the service keeps running in the background.
 */
object ServerState {

    private const val MAX_LOG_ENTRIES = 200

    private val _status = MutableStateFlow(ServerStatus())
    val status: StateFlow<ServerStatus> = _status.asStateFlow()

    fun setRunning(running: Boolean, port: Int, rootPath: String, ipAddress: String?) {
        _status.update {
            it.copy(
                isRunning = running,
                port = port,
                rootPath = rootPath,
                ipAddress = ipAddress,
            )
        }
    }

    fun setStopped() {
        _status.update { it.copy(isRunning = false, ipAddress = null) }
    }

    fun log(message: String) {
        Log.d(LOG_TAG, message)
        val entry = LogEntry(System.currentTimeMillis(), message)
        _status.update {
            val trimmed = (it.log + entry).takeLast(MAX_LOG_ENTRIES)
            it.copy(log = trimmed)
        }
    }

    fun clearLog() {
        _status.update { it.copy(log = emptyList()) }
    }

    private const val LOG_TAG = "HttpFileServer"
}
