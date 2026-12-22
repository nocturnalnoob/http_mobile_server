package com.example.http_server.server

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A single line of the log. */
data class LogEntry(
    val timestamp: Long,
    val message: String,
) {
    val time: String
        get() = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(timestamp))
}

/** Why the server could not start. */
sealed interface Problem {
    data object NoAccess : Problem
    data class FolderMissing(val path: String) : Problem
    data class PortTaken(val port: Int) : Problem
    data class Other(val message: String) : Problem
}

data class ServerStatus(
    val isRunning: Boolean = false,
    val problem: Problem? = null,
    /** Whether the bundled ffmpeg works on this phone; null until it has been tried. */
    val canConvert: Boolean? = null,
)

/** The film a TV is reading. [sound] is the codec being converted, or null if it plays as it is. */
data class Playing(
    val file: File,
    val sound: String?,
    val lastRead: Long,
)

/**
 * What the server is doing, for the screens and the notification. A singleton, so
 * it survives the screen being closed while the service keeps running.
 */
object ServerState {

    const val DEFAULT_PORT = 8080
    private const val MAX_LOG_ENTRIES = 300
    private const val LOG_TAG = "HttpFileServer"

    private val _status = MutableStateFlow(ServerStatus())
    val status: StateFlow<ServerStatus> = _status.asStateFlow()

    private val _playing = MutableStateFlow<Playing?>(null)
    val playing: StateFlow<Playing?> = _playing.asStateFlow()

    private val _log = MutableStateFlow<List<LogEntry>>(emptyList())
    val log: StateFlow<List<LogEntry>> = _log.asStateFlow()

    fun running() = _status.update { it.copy(isRunning = true, problem = null) }

    fun stopped(problem: Problem? = null) {
        _status.update { it.copy(isRunning = false, problem = problem) }
        _playing.value = null
    }

    fun canConvert(works: Boolean) = _status.update { it.copy(canConvert = works) }

    /** Called again and again while a film is read, so it only passes on what is new. */
    fun playing(file: File, sound: String?) {
        val now = System.currentTimeMillis()
        _playing.update {
            val same = it?.file == file
            when {
                it != null && same && it.sound == sound && now - it.lastRead < 2_000 -> it
                // a TV also reads bits of the original while it plays the converted film
                it != null && same && sound == null && now - it.lastRead < 60_000 -> it
                else -> Playing(file, sound, now)
            }
        }
    }

    fun log(message: String) {
        Log.d(LOG_TAG, message)
        _log.update { (it + LogEntry(System.currentTimeMillis(), message)).takeLast(MAX_LOG_ENTRIES) }
    }

    fun clearLog() {
        _log.value = emptyList()
    }
}
