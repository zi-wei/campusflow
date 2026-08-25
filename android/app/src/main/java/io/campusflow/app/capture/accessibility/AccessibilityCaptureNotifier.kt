package io.campusflow.app.capture.accessibility

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.campusflow.app.MainActivity

class AccessibilityCaptureNotifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun start(target: AccessibilityCaptureTarget) {
        requireVisibleNotification()
        manager.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("CampusFlow 正在只读补采")
                .setContentText(target.conversationLabel)
                .setContentIntent(openAppPendingIntent())
                .setOngoing(true)
                .addAction(0, "停止", stopPendingIntent())
                .build(),
        )
    }

    fun requireVisibleNotification() {
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "只读补采",
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        val channelImportance = manager.getNotificationChannel(CHANNEL_ID)?.importance
            ?: NotificationManager.IMPORTANCE_NONE
        check(
            notificationCanStayVisible(
                NotificationManagerCompat.from(context).areNotificationsEnabled(),
                channelImportance,
            ),
        ) { "请启用 CampusFlow 的只读补采通知" }
    }

    fun stop() {
        manager.cancel(NOTIFICATION_ID)
    }

    private fun openAppPendingIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun stopPendingIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        1,
        Intent(context, MainActivity::class.java)
            .setAction(ACTION_STOP_ACCESSIBILITY_CAPTURE)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

fun notificationCanStayVisible(
    appNotificationsEnabled: Boolean,
    channelImportance: Int,
): Boolean = appNotificationsEnabled && channelImportance != NotificationManager.IMPORTANCE_NONE

const val ACTION_STOP_ACCESSIBILITY_CAPTURE =
    "io.campusflow.app.capture.accessibility.STOP"
private const val CHANNEL_ID = "campusflow-accessibility-capture"
private const val NOTIFICATION_ID = 1201
