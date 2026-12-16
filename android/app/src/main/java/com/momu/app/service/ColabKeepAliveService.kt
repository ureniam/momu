package com.momu.app.service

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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.momu.app.MainActivity
import com.momu.app.data.BrokerApi
import com.momu.app.data.PrefsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the MoMu app process, embedded Colab WebView, CPU partial wake-lock,
 * and Wi-Fi connection alive in the background so Android does not kill the
 * Colab runtime tab when the user minimizes the app or locks the screen.
 */
class ColabKeepAliveService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var heartbeatJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private lateinit var api: BrokerApi

    override fun onCreate() {
        super.onCreate()
        api = BrokerApi(PrefsStore(this))
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        _isRunning.value = true
        acquireLocks()

        val notif = buildNotification(
            title = "MoMu Keep-Alive Active",
            text = "Keeping in-app Colab GPU session & network awake..."
        )
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else 0
        ServiceCompat.startForeground(this, NOTIF_ID, notif, fgType)

        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            var wasOnline = false
            while (isActive) {
                try {
                    val st = api.getStatus()
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    val title = if (st.workerOnline) {
                        "MoMu Alive: ${st.gpuName}"
                    } else {
                        "MoMu Keep-Alive (Colab Waiting)"
                    }
                    val vramStr = if (st.vramTotalMb > 0) {
                        String.format("%.1f/%.1f GB VRAM", st.vramUsedMb / 1024f, st.vramTotalMb / 1024f)
                    } else {
                        "Open Colab tab & press Play"
                    }
                    val modelStr = st.modelId?.let { " | $it (${st.modelStatus})" } ?: ""
                    nm.notify(NOTIF_ID, buildNotification(title, "$vramStr$modelStr"))

                    if (wasOnline && !st.workerOnline) {
                        fireDisconnectWarning()
                    }
                    wasOnline = st.workerOnline
                } catch (_: Exception) {
                    // Transient network hiccup; keep locks alive and retry
                }
                delay(15_000)
            }
        }

        return START_STICKY
    }

    private fun acquireLocks() {
        runCatching {
            if (wakeLock?.isHeld != true) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "momu:colab_keepalive").apply {
                    setReferenceCounted(false)
                    acquire(12 * 60 * 60 * 1000L) // up to 12 hours max
                }
            }
        }
        runCatching {
            if (wifiLock?.isHeld != true) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "momu:colab_wifi").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wakeLock = null
        wifiLock = null
    }

    private fun stopSelfCleanly() {
        _isRunning.value = false
        heartbeatJob?.cancel()
        releaseLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        _isRunning.value = false
        heartbeatJob?.cancel()
        releaseLocks()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(title: String, text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("open_tab", "colab")
        }
        val openPending = PendingIntent.getActivity(
            this,
            301,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, ColabKeepAliveService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            302,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop Keep-Alive", stopPending)
            .build()
    }

    private fun fireDisconnectWarning() {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("open_tab", "colab")
        }
        val pi = PendingIntent.getActivity(
            this,
            303,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val alert = NotificationCompat.Builder(this, ModelMonitorService.CHANNEL_READY)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("MoMu: Colab GPU Disconnected")
            .setContentText("Tap to check Colab tab (may need reCAPTCHA or Play).")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        nm.notify(NOTIF_DISCONNECT_ID, alert)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Colab GPU Keep-Alive",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
            // Ensure high-priority channel also exists for disconnect alerts
            val ready = NotificationChannel(
                ModelMonitorService.CHANNEL_READY,
                "Model & GPU Alerts",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(ready)
        }
    }

    companion object {
        const val CHANNEL_ID = "momu_colab_keepalive"
        const val NOTIF_ID = 7101
        const val NOTIF_DISCONNECT_ID = 7102
        const val ACTION_STOP = "com.momu.app.ACTION_STOP_KEEPALIVE"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning

        fun start(context: Context) {
            val i = Intent(context, ColabKeepAliveService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }

        fun stop(context: Context) {
            val i = Intent(context, ColabKeepAliveService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(i)
        }
    }
}
