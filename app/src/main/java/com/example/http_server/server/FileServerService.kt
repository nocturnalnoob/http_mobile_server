package com.example.http_server.server

import android.app.Notification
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
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.http_server.MainActivity
import com.example.http_server.R
import com.example.http_server.util.LocalNetwork
import com.example.http_server.util.PermissionUtils
import com.example.http_server.util.ServerPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.io.File
import java.net.BindException
import kotlin.concurrent.thread

/**
 * Keeps the [HttpFileServer] running while the app is in the background. Shows a
 * notification with a Stop button, and keeps the Wi-Fi awake while films are read.
 */
class FileServerService : Service() {

    private var server: HttpFileServer? = null
    private var audioFixer: AudioFixer? = null
    private var wifiLock: WifiManager.WifiLock? = null
    @Volatile private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var lastAwake = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        LocalNetwork.watch(this)
        scope.launch {
            LocalNetwork.address.drop(1).collect { address ->
                if (server == null) return@collect
                ServerState.log("Address is now ${address ?: "unknown: no Wi-Fi"}")
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) return shutDown(startId)
        // First of all: Android ends the app if the notification is not shown in time,
        // even when it turns out that the server cannot start.
        if (!showNotification()) return shutDown(startId)
        if (intent?.action == ACTION_RESTART) closeServer()
        if (server == null) openServer()?.let { return shutDown(startId, it) }
        return START_STICKY
    }

    /** Starts the server, or returns what is in the way. */
    private fun openServer(): Problem? {
        val prefs = ServerPreferences(this)
        val root = File(prefs.rootPath)
        if (!PermissionUtils.hasStorageAccess(this)) return Problem.NoAccess
        if (!root.isDirectory) return Problem.FolderMissing(root.path)

        val ffmpeg = File(applicationInfo.nativeLibraryDir, "libffmpeg.so")
        val fixer = AudioFixer(ffmpeg, cacheDir, ServerState::log)
        fixer.stopHls()   // removes what a killed app left behind
        val subtitles = OpenSubtitlesProxy(logger = ServerState::log, ownKey = { prefs.subtitlesKey })
        val http = HttpFileServer(
            prefs.port, root, assets, subtitles, fixer,
            ThumbnailMaker(this, ffmpeg, ServerState::log), ::stayAwake,
        )
        try {
            http.start(READ_TIMEOUT, false)
        } catch (e: BindException) {
            return Problem.PortTaken(prefs.port)
        } catch (e: Exception) {
            return Problem.Other(e.message ?: e.javaClass.simpleName)
        }
        server = http
        audioFixer = fixer
        acquireWifiLock()
        ServerState.running()
        ServerState.log("Server started: ${LocalNetwork.address.value ?: "no Wi-Fi"}, port ${prefs.port}, ${root.path}")
        thread(isDaemon = true) { ServerState.canConvert(fixer.available) }
        return null
    }

    private fun closeServer() {
        if (server == null) return
        server?.stop()
        server = null
        audioFixer?.stopHls()
        audioFixer = null
        releaseLocks()
        ServerState.stopped()
        ServerState.log("Server stopped")
    }

    private fun shutDown(startId: Int, problem: Problem? = null): Int {
        closeServer()
        if (problem != null) {
            ServerState.log("Could not start: $problem")
            ServerState.stopped(problem)
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(startId)   // unless it has been started again meanwhile
        return START_NOT_STICKY
    }

    private fun showNotification(): Boolean {
        createChannel()
        return try {
            // "connected device" is the type for a TV on the same network. The type for
            // data transfer is ended by Android after six hours a day.
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
            )
            true
        } catch (e: RuntimeException) {
            // when Android restarts the service by itself it may not allow this
            ServerState.log("Android did not let the server run in the background: ${e.message}")
            false
        }
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, FileServerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val address = LocalNetwork.address.value
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(if (address != null) "Sharing your films" else "Not connected to Wi-Fi")
            .setContentText(
                if (address != null) "Address $address, port ${ServerPreferences(this).port}"
                else "Your TV can't reach this phone until it is.",
            )
            .setSmallIcon(R.drawable.ic_server)
            .setColor(ContextCompat.getColor(this, R.color.accent))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Stop sharing", stop)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(CHANNEL_ID, "Sharing", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown while your films are being shared"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /**
     * Called for every request. With the screen off Android may otherwise put
     * the CPU to sleep in the middle of a film. Released a few minutes after the
     * last request, so an idle server does not drain the battery.
     */
    @Synchronized
    private fun stayAwake() {
        val now = SystemClock.elapsedRealtime()
        if (lastAwake != 0L && now - lastAwake < 30_000) return
        lastAwake = now
        val lock = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "http_server:stream")
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        lock.acquire(5 * 60_000L)
    }

    private fun acquireWifiLock() {
        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        // LOW_LATENCY only works while the screen is on and this app is in front;
        // HIGH_PERF also works with the phone lying dark next to the TV.
        // (Android 14+ turns HIGH_PERF into LOW_LATENCY by itself.)
        @Suppress("DEPRECATION")
        val mode = WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = wifiManager.createWifiLock(mode, "http_server:wifi").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    @Synchronized
    private fun releaseLocks() {
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        lastAwake = 0
    }

    override fun onDestroy() {
        scope.cancel()
        closeServer()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "file_server_channel"
        private const val NOTIFICATION_ID = 42
        private const val READ_TIMEOUT = 10_000

        private const val ACTION_START = "com.example.http_server.action.START"
        private const val ACTION_STOP = "com.example.http_server.action.STOP"
        private const val ACTION_RESTART = "com.example.http_server.action.RESTART"

        fun start(context: Context) = send(context, ACTION_START)

        /** Applies changed settings to a running server. */
        fun restart(context: Context) = send(context, ACTION_RESTART)

        fun stop(context: Context) {
            context.startService(Intent(context, FileServerService::class.java).setAction(ACTION_STOP))
        }

        private fun send(context: Context, action: String) =
            ContextCompat.startForegroundService(context, Intent(context, FileServerService::class.java).setAction(action))
    }
}
