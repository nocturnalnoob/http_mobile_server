package com.example.http_server.server

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.example.http_server.MainActivity
import com.example.http_server.R
import com.example.http_server.util.NetworkUtils
import com.example.http_server.util.ServerPreferences
import java.io.File

/**
 * Foreground service that owns the [HttpFileServer] instance so it keeps running while the app is
 * in the background. Shows an ongoing notification with a Stop action and holds a Wi-Fi lock so the
 * radio stays awake while a TV streams from the device.
 */
class FileServerService : Service() {

    private var server: HttpFileServer? = null
    private var audioFixer: AudioFixer? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopServer()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> startServer()
        }
        return START_STICKY
    }

    private fun startServer() {
        if (server != null) return

        val prefs = ServerPreferences(this)
        val port = prefs.port
        val root = File(prefs.rootPath)
        val ip = NetworkUtils.getLocalIpAddress()

        if (!root.exists() || !root.isDirectory) {
            ServerState.log("Cannot start: invalid root folder ${root.absolutePath}")
            ServerState.setStopped()
            stopSelf()
            return
        }

        try {
            val fixer = AudioFixer(this, ServerState::log)
            audioFixer = fixer
            val httpServer = HttpFileServer(port, root, assets, audioFixer = fixer)
            httpServer.start(NanoTimeout, false)
            server = httpServer

            acquireWifiLock()
            ServerState.setRunning(true, port, root.absolutePath, ip)
            ServerState.log("Server started on ${ip ?: "?"}:$port")

            startForegroundWithNotification(ip, port)
        } catch (e: Exception) {
            ServerState.log("Failed to start: ${e.message}")
            ServerState.setStopped()
            stopSelf()
        }
    }

    private fun stopServer() {
        server?.stop()
        server = null
        audioFixer?.stopHls()
        audioFixer = null
        releaseWifiLock()
        ServerState.setStopped()
        ServerState.log("Server stopped")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun startForegroundWithNotification(ip: String?, port: Int) {
        createChannel()

        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, FileServerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val url = if (ip != null) "http://$ip:$port" else "Server running on port $port"

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("File server running")
            .setContentText(url)
            .setSmallIcon(R.drawable.ic_server)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "File Server",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Shows the running HTTP file server"
                setShowBadge(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun acquireWifiLock() {
        val wifiManager = applicationContext
            .getSystemService(Context.WIFI_SERVICE) as WifiManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wifiManager.createWifiLock(mode, "http_server:wifi").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWifiLock() {
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
    }

    override fun onDestroy() {
        stopServer()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "file_server_channel"
        private const val NOTIFICATION_ID = 42
        private const val NanoTimeout = 10_000

        const val ACTION_START = "com.example.http_server.action.START"
        const val ACTION_STOP = "com.example.http_server.action.STOP"

        fun start(context: Context) {
            val intent = Intent(context, FileServerService::class.java)
                .setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, FileServerService::class.java)
                .setAction(ACTION_STOP)
            context.startService(intent)
        }
    }
}
