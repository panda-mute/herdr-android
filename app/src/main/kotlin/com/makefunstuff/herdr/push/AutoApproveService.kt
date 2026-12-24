package com.makefunstuff.herdr.push

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.makefunstuff.herdr.HerdrApp
import com.makefunstuff.herdr.R
import com.makefunstuff.herdr.data.AutoGrant
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Keeps auto-approve going while the app is off the screen, and says so: its notification stays while it is on
 * for any agent, counts down, and stops it with one tap.
 */
class AutoApproveService : Service() {
    private var following: Job? = null
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = (application as HerdrApp).container
        val auto = container.autoApprove
        if (intent?.action == STOP) auto.stopAll()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, ID, notification(auto.grants.value.values), type)
        if (following == null) following = container.scope.launch {
            auto.grants.collect { grants ->
                if (grants.isEmpty()) {
                    // Ends only when nothing started it again meanwhile.
                    ContextCompat.getMainExecutor(this@AutoApproveService).execute { if (auto.grants.value.isEmpty()) stopSelf() }
                } else {
                    stayAwake(grants.values.maxOf { it.until } - System.currentTimeMillis())
                    getSystemService(NotificationManager::class.java).notify(ID, notification(grants.values))
                }
            }
        }
        return START_NOT_STICKY
    }

    /** With the screen off the phone would sleep between reading a question and answering it. */
    @SuppressLint("WakelockTimeout")
    private fun stayAwake(ms: Long) {
        val lock = awake ?: getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "herdr:auto-approve")
            .apply { setReferenceCounted(false) }.also { awake = it }
        lock.acquire(ms.coerceAtLeast(1_000))
    }

    override fun onDestroy() {
        following?.cancel()
        awake?.release()
        super.onDestroy()
    }

    private fun notification(grants: Collection<AutoGrant>): Notification {
        val approved = grants.sumOf { it.approved }
        val who = grants.joinToString(", ") { it.name }
        val waits = grants.filter { it.leaves != null }.joinToString("\n") { "${it.name} waits for you: ${it.leaves}" }
        val open = packageManager.getLaunchIntentForPackage(packageName)
            ?.let { PendingIntent.getActivity(this, 60, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        val stop = PendingIntent.getService(
            this, 61, Intent(this, AutoApproveService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = listOf(who, "$approved approved").filter { it.isNotEmpty() }.joinToString(" · ")
        return NotificationCompat.Builder(this, AndroidAlerts.WORKING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Auto-approve is on")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(listOf(text, waits).filter { it.isNotEmpty() }.joinToString("\n")))
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "Stop", stop)
            .apply { grants.maxOfOrNull { it.until }?.let { setWhen(it).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true) } }
            .build()
    }

    companion object {
        private const val STOP = "com.makefunstuff.herdr.AUTO_STOP"
        private const val ID = 7

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, AutoApproveService::class.java))
    }
}
