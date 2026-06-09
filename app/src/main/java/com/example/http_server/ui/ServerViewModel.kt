package com.example.http_server.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.example.http_server.server.FileServerService
import com.example.http_server.server.ServerState
import com.example.http_server.util.NetworkUtils
import com.example.http_server.util.ServerPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class ServerViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = ServerPreferences(app)

    val status: StateFlow<com.example.http_server.server.ServerStatus> = ServerState.status

    private val _port = MutableStateFlow(prefs.port)
    val port: StateFlow<Int> = _port.asStateFlow()

    private val _rootPath = MutableStateFlow(prefs.rootPath)
    val rootPath: StateFlow<String> = _rootPath.asStateFlow()

    init {
        // Reflect persisted config in the shared state so the UI shows it before the first start.
        ServerState.setRunning(
            running = ServerState.status.value.isRunning,
            port = prefs.port,
            rootPath = prefs.rootPath,
            ipAddress = ServerState.status.value.ipAddress,
        )
    }

    fun startServer() {
        FileServerService.start(getApplication())
    }

    fun stopServer() {
        FileServerService.stop(getApplication())
    }

    fun toggleServer() {
        if (status.value.isRunning) stopServer() else startServer()
    }

    fun setPort(value: Int) {
        val sanitized = value.coerceIn(1024, 65535)
        prefs.port = sanitized
        _port.value = sanitized
        syncStateConfig()
    }

    fun setRootPath(path: String) {
        prefs.rootPath = path
        _rootPath.value = path
        syncStateConfig()
    }

    private fun syncStateConfig() {
        val current = ServerState.status.value
        if (!current.isRunning) {
            ServerState.setRunning(
                running = false,
                port = prefs.port,
                rootPath = prefs.rootPath,
                ipAddress = NetworkUtils.getLocalIpAddress(),
            )
        }
    }

    fun clearLog() = ServerState.clearLog()
}
