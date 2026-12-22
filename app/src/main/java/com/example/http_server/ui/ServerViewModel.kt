package com.example.http_server.ui

import android.app.Application
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.http_server.server.FileServerService
import com.example.http_server.server.LogEntry
import com.example.http_server.server.Playing
import com.example.http_server.server.ServerState
import com.example.http_server.server.ServerStatus
import com.example.http_server.server.ThumbnailMaker
import com.example.http_server.util.Libraries
import com.example.http_server.util.Library
import com.example.http_server.util.LocalNetwork
import com.example.http_server.util.PermissionUtils
import com.example.http_server.util.ServerPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ServerViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = ServerPreferences(app)
    private val thumbnails by lazy { ThumbnailMaker(app, File(app.applicationInfo.nativeLibraryDir, "libffmpeg.so")) }

    val status: StateFlow<ServerStatus> = ServerState.status
    val playing: StateFlow<Playing?> = ServerState.playing
    val log: StateFlow<List<LogEntry>> = ServerState.log
    val address: StateFlow<String?> = LocalNetwork.address

    private val _port = MutableStateFlow(prefs.port)
    val port: StateFlow<Int> = _port.asStateFlow()

    private val _rootPath = MutableStateFlow(prefs.rootPath)
    val rootPath: StateFlow<String> = _rootPath.asStateFlow()

    private val _subtitlesKey = MutableStateFlow(prefs.subtitlesKey)
    val subtitlesKey: StateFlow<String> = _subtitlesKey.asStateFlow()

    private val _hasStorageAccess = MutableStateFlow(PermissionUtils.hasStorageAccess(app))
    val hasStorageAccess: StateFlow<Boolean> = _hasStorageAccess.asStateFlow()

    private val _runsUnrestricted = MutableStateFlow(PermissionUtils.runsUnrestricted(app))
    val runsUnrestricted: StateFlow<Boolean> = _runsUnrestricted.asStateFlow()

    /** What is in the shared folder; null while it is being counted. */
    private val _library = MutableStateFlow<Library?>(null)
    val library: StateFlow<Library?> = _library.asStateFlow()
    private var scan: Job? = null

    /** Called whenever the app comes to the front: anything may have changed in between. */
    fun refresh() {
        val app = getApplication<Application>()
        LocalNetwork.watch(app)
        _hasStorageAccess.value = PermissionUtils.hasStorageAccess(app)
        _runsUnrestricted.value = PermissionUtils.runsUnrestricted(app)
        countVideos()
    }

    private fun countVideos() {
        if (!_hasStorageAccess.value) return
        // nothing may get in the way of the film on the TV
        val watching = playing.value?.let { System.currentTimeMillis() - it.lastRead < 60_000 } == true
        if (watching && _library.value != null) return
        scan?.cancel()
        val root = File(_rootPath.value)
        scan = viewModelScope.launch { _library.value = withContext(Dispatchers.IO) { Libraries.scan(root) } }
    }

    fun start() = FileServerService.start(getApplication())

    fun stop() = FileServerService.stop(getApplication())

    fun setPort(value: Int) {
        prefs.port = value
        _port.value = value
        apply()
    }

    fun setRootPath(path: String) {
        prefs.rootPath = path
        _rootPath.value = path
        _library.value = null
        countVideos()
        apply()
    }

    fun setSubtitlesKey(key: String) {
        prefs.subtitlesKey = key
        _subtitlesKey.value = key
    }

    /** A running server continues with the new settings; one that failed to start tries again. */
    private fun apply() {
        val now = status.value
        if (now.isRunning) FileServerService.restart(getApplication())
        else if (now.problem != null) start()
    }

    fun clearLog() = ServerState.clearLog()

    /** A picture from the film. A [CARD] is also what the TV asks for, so the TV has it at once. */
    suspend fun artwork(film: File, width: Int): ImageBitmap? = withContext(Dispatchers.IO) {
        thumbnails.thumbnail(film, width)?.let { BitmapFactory.decodeFile(it.path) }?.asImageBitmap()
    }

    companion object {
        const val CARD = 480
        const val WIDE = 960
    }
}
