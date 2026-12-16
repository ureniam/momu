package com.momu.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ModelMonitorService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null
    private lateinit var prefs: PrefsStore
    private lateinit var api: BrokerApi

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsStore(this)
        api = BrokerApi(prefs)
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val targetModel = intent?.getStringExtra(EXTRA_MODEL_ID) ?: "HuggingFace Model"
        val initialNotif = buildProgressNotification(
            title = "MoMu: Loading $targetModel",
            text = "Waiting for Colab GPU download progress...",
            percent = 0,
            indeterminate = true
        )
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else 0
        ServiceCompat.startForeground(this, NOTIF_PROGRESS_ID, initialNotif, fgType)

        pollJob?.cancel()
        pollJob = scope.launch {
            var errorStreak = 0
            while (isActive) {
                try {
                    val st = api.getStatus()
                    errorStreak = 0
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

                    when (st.modelStatus) {
                        "downloading", "loading" -> {
                            val pct = st.progress.percent.toInt().coerceIn(0, 100)
                            val etaText = st.progress.formatEta()
                            val speedPart = if (st.progress.speedMbps > 0) " (${st.progress.speedMbps} MB/s)" else ""
                            val line = "${st.progress.phase.uppercase()} $pct%$speedPart - $etaText"
                            nm.notify(
                                NOTIF_PROGRESS_ID,
                                buildProgressNotification(
                                    title = "MoMu: ${st.modelId ?: targetModel}",
                                    text = line,
                                    percent = pct,
                                    indeterminate = pct <= 2
                                )
                            )
                        }
                        "ready" -> {
                            if (st.readyEventId > prefs.lastNotifiedReadySeq || st.modelId == targetModel) {
                                prefs.lastNotifiedReadySeq = maxOf(prefs.lastNotifiedReadySeq, st.readyEventId)
                                fireReadyAlert(
                                    modelId = st.modelId ?: targetModel,
                                    gpuName = st.gpuName
                                )
                            }
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                            return@launch
                        }
                        "error" -> {
                            fireErrorAlert(
                                modelId = st.modelId ?: targetModel,
                                reason = st.modelError ?: "Model load failed on Colab"
                            )
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                            return@launch
                        }
                        "offline", "idle" -> {
                            // Keep waiting briefly in case status hasn't flipped yet
                            errorStreak++
                            if (errorStreak > 12) {
                                stopForeground(STOP_FOREGROUND_REMOVE)
                                stopSelf()
                                return@launch
                            }
                        }
                    }
                } catch (_: Exception) {
                    errorStreak++
                    if (errorStreak > 20) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        return@launch
                    }
                }
                delay(2500)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        pollJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun openAppPendingIntent(openStudio: Boolean): PendingIntent {
        val i = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("open_tab", if (openStudio) "studio" else "models")
        }
        return PendingIntent.getActivity(
            this,
            if (openStudio) 202 else 201,
            i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildProgressNotification(
        title: String,
        text: String,
        percent: Int,
        indeterminate: Boolean
    ): Notification {
        return NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, percent, indeterminate)
            .setContentIntent(openAppPendingIntent(openStudio = false))
            .build()
    }

    private fun fireReadyAlert(modelId: String, gpuName: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notif = NotificationCompat.Builder(this, CHANNEL_READY)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("MoMu: Model Ready on GPU!")
            .setContentText("$modelId is now running on $gpuName. Tap to open Studio!")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("$modelId finished loading on $gpuName. Open Studio to chat/generate or call your API key now.")
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openAppPendingIntent(openStudio = true))
            .build()
        nm.notify(NOTIF_READY_ID, notif)
    }

    private fun fireErrorAlert(modelId: String, reason: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notif = NotificationCompat.Builder(this, CHANNEL_READY)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("MoMu: Load Failed")
            .setContentText("$modelId failed: $reason")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openAppPendingIntent(openStudio = false))
            .build()
        nm.notify(NOTIF_READY_ID, notif)
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val prog = NotificationChannel(
                CHANNEL_PROGRESS,
                "Model Download & ETA Progress",
                NotificationManager.IMPORTANCE_LOW
            )
            val ready = NotificationChannel(
                CHANNEL_READY,
                "Model Ready Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                enableVibration(true)
            }
            nm.createNotificationChannel(prog)
            nm.createNotificationChannel(ready)
        }
    }

    companion object {
        const val CHANNEL_PROGRESS = "momu_download_progress"
        const val CHANNEL_READY = "momu_model_ready"
        const val NOTIF_PROGRESS_ID = 7001
        const val NOTIF_READY_ID = 7002
        const val EXTRA_MODEL_ID = "extra_model_id"

        fun start(context: Context, modelId: String) {
            val i = Intent(context, ModelMonitorService::class.java).apply {
                putExtra(EXTRA_MODEL_ID, modelId)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i)
            } else {
                context.startService(i)
            }
        }
    }
}
