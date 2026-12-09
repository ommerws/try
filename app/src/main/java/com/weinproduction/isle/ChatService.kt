package com.weinproduction.isle

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import org.json.JSONObject

/**
 * Keeps the server and the hotspot alive while the screen is off or another app is open,
 * and shows incoming chat messages as notifications that can be answered in place.
 */
class ChatService : Service() {
    companion object {
        private const val CH_RUN = "running"
        private const val CH_MSG = "messages"
        private const val ID_RUN = 1
        private const val ID_MSG = 2
        const val ACTION_REPLY = "reply"
        const val ACTION_STOP = "stop"
        const val KEY_TEXT = "text"
        private val lines = ArrayList<String>()   // unread lines shown in the message notification

        fun start(ctx: Context) {
            val i = Intent(ctx, ChatService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            } catch (_: Exception) { }
        }

        /** the chat is on screen: clear the message notification */
        fun clearMessages(ctx: Context) {
            synchronized(lines) { lines.clear() }
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(ID_MSG)
        }
    }

    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private val nm by lazy { getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CH_RUN, "הצ'ט פועל ברקע", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CH_MSG, "הודעות צ'ט", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true); vibrationPattern = longArrayOf(0, 80, 60, 80)
            })
        }
        val running = runningNotification()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID_RUN, running, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        else startForeground(ID_RUN, running)

        // keep the processor and the Wi‑Fi radio awake so the other phone can still reach us
        try {
            wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "isle:chat").apply { setReferenceCounted(false); acquire() }
        } catch (_: Exception) { }
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifi = wm.createWifiLock(mode, "isle:chat").apply { setReferenceCounted(false); acquire() }
        } catch (_: Exception) { }

        Host.ensureServer(this)
        Host.onChat = { msg, local -> if (!local && !Host.visible) showMessage(msg) }
        Host.onHotspotStopped = {
            if (!Host.visible) nm.notify(ID_MSG, base(CH_MSG)
                .setContentTitle("הרשת של הצ'ט נסגרה")
                .setContentText("פתחו את האפליקציה ולחצו \"צור רשת\"")
                .build())
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_TEXT)?.toString()?.trim()
                if (!text.isNullOrEmpty()) {
                    Host.server?.postFromHost(text)
                    synchronized(lines) { lines.add("אני: $text"); while (lines.size > 6) lines.removeAt(0) }
                    postMessages(alert = false)
                }
            }
            ACTION_STOP -> {
                Host.shutdown()
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    @Suppress("DEPRECATION")
    private fun base(channel: String): Notification.Builder =
        (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel) else Notification.Builder(this))
            .setSmallIcon(R.drawable.ic_launcher)
            .setColor(Color.parseColor("#0E6A7E"))
            .setContentIntent(openApp())

    private fun runningNotification(): Notification {
        val stop = PendingIntent.getService(this, 2, Intent(this, ChatService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return base(CH_RUN)
            .setContentTitle("הצ'ט פועל ברקע")
            .setContentText("הטלפון השני יכול לשלוח הודעות גם כשהמסך כבוי")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "כיבוי הצ'ט והרשת", stop).build())
            .build()
    }

    private fun showMessage(msg: JSONObject) {
        synchronized(lines) {
            lines.add(msg.optString("name") + ": " + msg.optString("text"))
            while (lines.size > 6) lines.removeAt(0)
        }
        postMessages(alert = true)
    }

    private fun postMessages(alert: Boolean) {
        val snapshot = synchronized(lines) { ArrayList(lines) }
        if (snapshot.isEmpty()) return
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val replyPi = PendingIntent.getService(this, 1, Intent(this, ChatService::class.java).setAction(ACTION_REPLY), flags)
        val reply = Notification.Action.Builder(null, "תשובה", replyPi)
            .addRemoteInput(RemoteInput.Builder(KEY_TEXT).setLabel("הודעה…").build())
            .build()
        val style = Notification.InboxStyle()
        snapshot.forEach { style.addLine(it) }
        nm.notify(ID_MSG, base(CH_MSG)
            .setContentTitle("צ'ט")
            .setContentText(snapshot.last())
            .setStyle(style)
            .setAutoCancel(true)
            .setOnlyAlertOnce(!alert)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .addAction(reply)
            .build())
    }

    override fun onDestroy() {
        Host.onChat = null
        Host.onHotspotStopped = null
        try { wake?.release() } catch (_: Exception) { }
        try { wifi?.release() } catch (_: Exception) { }
        stopForeground(true)
        nm.cancel(ID_MSG)
        super.onDestroy()
    }
}
