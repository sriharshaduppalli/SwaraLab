package com.swaralab.app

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
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Sticky mic session while a take is live so lock-screen and brief app switches
 * do not kill dry capture. Does not own the audio engine — Studio starts/stops it.
 */
class TakeRecordingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A null intent is an OS restart after the process died. The engine
        // died with it, so there is no take to protect; Android 14+ also
        // forbids starting a microphone service from the background.
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel()
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), serviceType)
        } catch (error: RuntimeException) {
            // ForegroundServiceStartNotAllowedException (API 31+) and the API 34+
            // SecurityException when the mic permission or foreground state is
            // gone. Recording continues while the app is visible; only the
            // lock-screen protection is lost, which must not crash the app.
            Log.w(TAG, "Could not promote take service to foreground", error)
            started = false
            stopSelf()
            return START_NOT_STICKY
        }
        // startForegroundService() requires startForeground() first, even for a stop request.
        when (intent.action) {
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            // The stage stops the take, which in turn stops this service. With no
            // stage listening the take is already gone, so only the service remains.
            ACTION_FINISH_TAKE -> if (finishRequests.subscriptionCount.value == 0) {
                started = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            } else {
                finishRequests.tryEmit(Unit)
            }
        }
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.recording_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.recording_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val launch = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val finish = PendingIntent.getService(
            this,
            1,
            Intent(this, TakeRecordingService::class.java).setAction(ACTION_FINISH_TAKE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.recording_notification_title))
            .setContentText(getString(R.string.recording_notification_body))
            .setSmallIcon(R.drawable.ic_stat_record)
            .setContentIntent(launch)
            .addAction(R.drawable.ic_stat_record, getString(R.string.recording_notification_stop), finish)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val TAG = "TakeRecordingService"
        private const val CHANNEL_ID = "swaralab.take"
        private const val NOTIFICATION_ID = 48
        const val ACTION_START = "com.swaralab.app.action.TAKE_RECORDING_START"
        const val ACTION_STOP = "com.swaralab.app.action.TAKE_RECORDING_STOP"
        private const val ACTION_FINISH_TAKE = "com.swaralab.app.action.TAKE_RECORDING_FINISH"
        @Volatile
        private var started = false

        private val finishRequests = MutableSharedFlow<Unit>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

        /** Emits when the singer taps Stop in the recording notification. */
        val stopTakeRequests: SharedFlow<Unit> = finishRequests.asSharedFlow()

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, TakeRecordingService::class.java).setAction(ACTION_START)
            try {
                context.applicationContext.startForegroundService(intent)
                started = true
            } catch (error: RuntimeException) {
                // Background-start restrictions (API 31+); the take still records in the foreground.
                Log.w(TAG, "Could not start take service", error)
            }
        }

        fun stop(context: Context) {
            if (!started) return
            started = false
            context.applicationContext.stopService(Intent(context.applicationContext, TakeRecordingService::class.java))
        }
    }
}
