package xo.android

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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import xo.core.DeviceStatus
import xo.core.transfer.TransferEvent
import xo.core.transfer.TransferState
import xo.core.transfer.formatBytes
import xo.core.messages.MessageEvent
import xo.core.messages.TextMessage

/**
 * Keeps X Omnicron reachable while the app is in the background. The persistent
 * notification shows, at all times, how many devices are connected.
 */
class NodeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var multicastLock: WifiManager.MulticastLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, buildNotification(0),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
        )
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        multicastLock = wifi.createMulticastLock("xomnicron-discovery").apply {
            setReferenceCounted(false)
            acquire()
        }
        val app = application as XoApp
        val node = app.startNode()
        scope.launch {
            app.transfers.events.collect { e ->
                notifyTransfer(e)
                // Shared-file copies are no longer needed once a transfer ends for good (a failed one may resume).
                if (e is TransferEvent.Finished && e.state != TransferState.FAILED) app.outboxDirs.remove(e.id)?.deleteRecursively()
            }
        }
        scope.launch {
            app.messages.events.collect { e -> if (e is MessageEvent.Received && !MainActivity.visible) notifyMessage(e.message) }
        }
        scope.launch {
            node.devices.collect { list ->
                val count = list.count { it.status == DeviceStatus.CONNECTED }
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(count))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        (application as XoApp).stopNode()
        multicastLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Connection status", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows while X Omnicron is reachable by your devices"
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(TRANSFER_CHANNEL_ID, "Files", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Incoming files waiting for your answer, and finished transfers"
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(MESSAGE_CHANNEL_ID, "Messages", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Text and links sent from your other devices"
            },
        )
    }

    private fun notifyMessage(m: TextMessage) {
        val open = PendingIntent.getActivity(
            this, 3, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_MESSAGES, m.peerId)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(this, MESSAGE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Message from ${m.peerName}")
            .setContentText(m.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(m.text))
            .setContentIntent(open)
            .setAutoCancel(true)
        m.link?.let { url ->
            val view = PendingIntent.getActivity(this, 4, Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(0, "Open link", view)
        }
        runCatching { getSystemService(NotificationManager::class.java).notify(m.id.hashCode(), b.build()) }
    }

    private fun buildNotification(connected: Int): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, NodeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("X Omnicron is active")
            .setContentText(
                when (connected) {
                    0 -> "Reachable on the local network · no devices connected"
                    1 -> "1 device connected"
                    else -> "$connected devices connected"
                },
            )
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
    }

    private fun notifyTransfer(e: TransferEvent) {
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val (id, title, text) = when (e) {
            is TransferEvent.Incoming -> Triple(e.id, "${e.peerName} wants to send files", "${e.title} · ${formatBytes(e.totalBytes)} · open X Omnicron to accept or decline")
            is TransferEvent.Finished -> Triple(
                e.id,
                when (e.state) {
                    TransferState.COMPLETED -> if (e.direction == xo.core.transfer.Direction.RECEIVE) "Received from ${e.peerName}" else "Sent to ${e.peerName}"
                    TransferState.CANCELLED -> "Transfer cancelled"
                    TransferState.DECLINED -> "Transfer declined"
                    else -> "Transfer failed"
                },
                e.title + (e.error?.let { " · $it" } ?: ""),
            )
        }
        val n = NotificationCompat.Builder(this, TRANSFER_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(id.hashCode(), n) }
    }

    companion object {
        private const val TRANSFER_CHANNEL_ID = "xo_transfers"
        private const val MESSAGE_CHANNEL_ID = "xo_messages"
        private const val CHANNEL_ID = "xo_status"
        private const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "xo.android.STOP"
    }
}
