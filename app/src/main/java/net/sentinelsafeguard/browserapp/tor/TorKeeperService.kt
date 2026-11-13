package net.sentinelsafeguard.browserapp.tor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import net.sentinelsafeguard.browserapp.R
import org.torproject.jni.TorService

// ---------------------------------------------------------------------------
// Our foreground service keeping Tor alive while Tor tabs are
// open (main process). Android requires a foreground service for
// this — that is its entire justification (recorded in the
// program record's SECURITY section). It starts the library's
// TorService with ACTION_START, mirrors its status broadcasts,
// and stops itself when Tor reaches OFF or errors out.
//
// POST_NOTIFICATIONS: requested at first Tor start from the UI
// with a rationale. If the user denies it, Tor still runs — the
// foreground notification is then not user-visible on API 33+
// (the system still shows the FGS indicator in Settings); that
// truth is recorded, not worked around.
// ---------------------------------------------------------------------------

class TorKeeperService : Service() {

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == TorService.ACTION_STATUS) {
                when (intent.getStringExtra(TorService.EXTRA_STATUS)) {
                    TorService.STATUS_OFF -> stopSelf()
                }
            }
            if (intent?.action == TorService.ACTION_ERROR) {
                // The manager owns the FAILED state; the keeper
                // does not keep a dead Tor process "alive".
                stopSelf()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter().apply {
            addAction(TorService.ACTION_STATUS)
            addAction(TorService.ACTION_ERROR)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, filter)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promoteToForeground()
        runCatching {
            startService(
                Intent(this, TorService::class.java).setAction(TorService.ACTION_START),
            )
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(receiver) }
        super.onDestroy()
    }

    private fun promoteToForeground() {
        val channelId = "sentinel_tor"
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager?.createNotificationChannel(
                NotificationChannel(
                    channelId,
                    getString(R.string.tor_notification_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        val notification: Notification = Notification.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_stat_tor)
            .setContentTitle(getString(R.string.tor_notification_title))
            .setContentText(getString(R.string.tor_notification_text))
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val NOTIFICATION_ID = 4201
    }
}
