package com.ronie.app.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import com.ronie.app.MainActivity
import com.ronie.app.RonieApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Keeps Ronie going with the screen off or the app in the background.
 *
 * Two ways to run: a conversation the user started with Talk, or "ready" mode, where the service waits in the
 * background and starts listening for "Friday" on its own whenever the glasses connect (and lets go of the mic and the
 * glasses' call link when they disconnect). Android only lets a background service use the mic if it was started
 * while the app was open, so ready mode is switched on from the app.
 */
class VoiceService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watcher: Job? = null
    private var statusWatcher: Job? = null
    private var readyMode = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as RonieApplication
        val voice = app.voice
        when (intent?.action) {
            ACTION_STOP -> {
                statusWatcher?.cancel() // no status update may bring the notification back after this
                watcher?.cancel()
                voice.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_END -> {
                voice.endConversation()
                return START_NOT_STICKY
            }
            ACTION_READY -> {
                readyMode = true
                startForeground(NOTIFICATION_ID, notification(voice.status.value, voice.detail.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                watchGlasses(app)
            }
            else -> {
                startForeground(NOTIFICATION_ID, notification(voice.status.value, voice.detail.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                voice.start()
            }
        }
        watchStatus(app)
        return START_NOT_STICKY
    }

    /** Glasses on: listen for the name. Glasses off: stop listening (a conversation started with Talk is left alone). */
    private fun watchGlasses(app: RonieApplication) {
        if (watcher?.isActive == true) return
        if (app.glasses.name.value != null) app.voice.start()
        watcher = scope.launch {
            app.glasses.name.drop(1).collect { glasses -> // a StateFlow only emits changes
                if (glasses != null) app.voice.start() else app.voice.stop()
            }
        }
    }

    /** The notification shows what Friday is doing right now, and "Gespräch beenden" while it talks or listens. */
    private fun watchStatus(app: RonieApplication) {
        if (statusWatcher?.isActive == true) return
        val nm = getSystemService(NotificationManager::class.java)
        statusWatcher = scope.launch {
            app.voice.status.combine(app.voice.detail) { status, detail -> status to detail }
                .distinctUntilChanged()
                .collect { (status, detail) -> nm.notify(NOTIFICATION_ID, notification(status, detail)) }
        }
    }

    override fun onDestroy() {
        statusWatcher?.cancel()
        watcher?.cancel()
        (application as RonieApplication).voice.stop()
        super.onDestroy()
    }

    private fun notification(status: VoiceStatus, detail: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Friday-Gespräch", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, VoiceService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val end = PendingIntent.getService(
            this, 2, Intent(this, VoiceService::class.java).setAction(ACTION_END), PendingIntent.FLAG_IMMUTABLE,
        )
        val inConversation = status == VoiceStatus.Listening || status == VoiceStatus.Speaking
        val (title, text) = when (status) {
            VoiceStatus.Speaking -> "Friday spricht" to "Tippe auf Beenden, um Friday zu unterbrechen."
            VoiceStatus.Listening -> "Friday hört zu" to "Sprich jederzeit. Beenden schliesst das Gespräch."
            VoiceStatus.Waiting -> "Friday ist bereit" to "Sag \"Friday\", um ein Gespräch zu beginnen."
            VoiceStatus.Starting -> "Friday startet" to detail.ifBlank { "Verbinde…" }
            VoiceStatus.Error -> "Friday hat ein Problem" to detail.ifBlank { "Öffne die App für Details." }
            VoiceStatus.Off -> (if (readyMode) "Friday ist bereit" else "Friday") to
                "Setz die Brille auf und sag \"Friday\". Ausschalten beendet Friday ganz."
        }
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        if (inConversation) builder.addAction(Notification.Action.Builder(null, "Gespräch beenden", end).build())
        builder.addAction(Notification.Action.Builder(null, "Ausschalten", stop).build())
        return builder.build()
    }

    companion object {
        private const val CHANNEL = "conversation"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "com.ronie.app.STOP"
        private const val ACTION_READY = "com.ronie.app.READY"
        private const val ACTION_END = "com.ronie.app.END_CONVERSATION"

        fun start(context: Context) = context.startForegroundService(Intent(context, VoiceService::class.java))
        fun ready(context: Context) = context.startForegroundService(Intent(context, VoiceService::class.java).setAction(ACTION_READY))
        fun stop(context: Context) = context.startService(Intent(context, VoiceService::class.java).setAction(ACTION_STOP))
    }
}
