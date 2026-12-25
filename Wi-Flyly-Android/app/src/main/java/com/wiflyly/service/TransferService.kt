package com.wiflyly.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import com.wiflyly.Core
import com.wiflyly.MainActivity
import com.wiflyly.R
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class TransferService : Service() {
    private var multicast: WifiManager.MulticastLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private var wake: PowerManager.WakeLock? = null
    private var timer: ScheduledExecutorService? = null
    private val notified = HashSet<String>()
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private val promptListener: () -> Unit = { showPrompts() }

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onCreate() {
        super.onCreate()
        manager.createNotificationChannel(NotificationChannel(STATUS, "Status", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(ASK, "Requests", NotificationManager.IMPORTANCE_HIGH))
        val wifiManager = applicationContext.getSystemService(WifiManager::class.java)
        multicast = wifiManager.createMulticastLock("wiflyly:discovery").apply { setReferenceCounted(false) }
        wifi = wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "wiflyly:transfer")
            .apply { setReferenceCounted(false) }
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wiflyly:transfer").apply { setReferenceCounted(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }
        startForeground(ID, status("Ready to send and receive"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        multicast?.acquire()
        Core.addListener(promptListener)
        if (timer == null) {
            timer = Executors.newSingleThreadScheduledExecutor().also {
                it.scheduleWithFixedDelay({ tick() }, 1, 1, TimeUnit.SECONDS)
            }
        }
        Core.io.execute {
            Core.startNetwork()
            if (intent != null) handleSend(intent)
        }
        return START_NOT_STICKY
    }

    private fun handleSend(intent: Intent) {
        val peer = intent.getStringExtra(EXTRA_PEER) ?: return
        val clip = intent.clipData ?: return
        val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
        if (intent.action == ACTION_SEND_FOLDER) uris.firstOrNull()?.let { Core.engine.sendFolder(peer, it) }
        else if (intent.action == ACTION_SEND_FILES) Core.engine.send(peer, uris)
    }

    private fun tick() {
        runCatching {
            val active = Core.engine.views().filter { it.state == "active" }
            if (active.isEmpty()) {
                release()
                manager.notify(ID, status("Ready to send and receive"))
            } else {
                wake?.acquire(10 * 60_000L)
                wifi?.acquire()
                val done = active.sumOf { it.done }
                val total = active.sumOf { it.total }.coerceAtLeast(1)
                val speed = active.sumOf { it.speed } / 1_048_576.0
                manager.notify(ID, status("%.1f MB/s".format(speed), (done * 100 / total).toInt()))
            }
        }
    }

    private fun openApp() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    private fun status(text: String, percent: Int? = null): Notification {
        val stop = PendingIntent.getService(this, 1,
            Intent(this, TransferService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, STATUS)
            .setSmallIcon(R.drawable.ic_send)
            .setContentTitle("Wi-Flyly")
            .setContentText(text)
            .setContentIntent(openApp())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
        if (percent != null) builder.setProgress(100, percent, false)
        return builder.build()
    }

    private fun showPrompts() {
        val open = Core.prompts.map { it.id }.toSet()
        notified.filter { it !in open }.forEach {
            manager.cancel(it, PROMPT_ID)
            notified.remove(it)
        }
        Core.prompts.filter { notified.add(it.id) }.forEach {
            manager.notify(it.id, PROMPT_ID, Notification.Builder(this, ASK)
                .setSmallIcon(R.drawable.ic_send)
                .setContentTitle(it.peerName)
                .setContentText("Tap to answer a request")
                .setContentIntent(openApp())
                .setAutoCancel(true)
                .build())
        }
    }

    @SuppressLint("Wakelock")
    private fun release() {
        if (wake?.isHeld == true) wake?.release()
        if (wifi?.isHeld == true) wifi?.release()
    }

    private fun shutdown() {
        Core.stopNetwork()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        timer?.shutdownNow()
        timer = null
        Core.removeListener(promptListener)
        Core.stopNetwork()
        release()
        if (multicast?.isHeld == true) multicast?.release()
        super.onDestroy()
    }

    companion object {
        private const val STATUS = "status"
        private const val ASK = "requests"
        private const val ID = 1
        private const val PROMPT_ID = 2
        private const val EXTRA_PEER = "peer"
        private const val ACTION_STOP = "com.wiflyly.STOP"
        private const val ACTION_SEND_FILES = "com.wiflyly.SEND_FILES"
        private const val ACTION_SEND_FOLDER = "com.wiflyly.SEND_FOLDER"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, TransferService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, TransferService::class.java).setAction(ACTION_STOP))
        }

        /** The read grant travels with the intent, so it outlives the activity that received it. */
        fun send(context: Context, peerId: String, uris: List<Uri>, folder: Boolean = false) {
            if (uris.isEmpty()) return
            val clip = ClipData.newRawUri("files", uris[0])
            uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
            val intent = Intent(context, TransferService::class.java)
                .setAction(if (folder) ACTION_SEND_FOLDER else ACTION_SEND_FILES)
                .putExtra(EXTRA_PEER, peerId)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.clipData = clip
            context.startForegroundService(intent)
        }
    }
}
