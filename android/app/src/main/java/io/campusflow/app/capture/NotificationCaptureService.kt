package io.campusflow.app.capture

import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class PackageWhitelist(private val packages: Set<String>) {
    fun contains(packageName: String): Boolean = packageName in packages

    companion object {
        fun campusMessagingApps() = PackageWhitelist(
            setOf(
                "com.tencent.mm",
                "com.tencent.mobileqq",
                "com.alibaba.android.rimet",
            ),
        )
    }
}

fun interface DeviceCaptureIngestor {
    fun enqueue(snapshot: NotificationSnapshot)
}

class CoroutineDeviceCaptureIngestor(
    private val scope: CoroutineScope,
    private val shouldConsume: (NotificationSnapshot) -> Boolean = { true },
    private val consume: suspend (NotificationSnapshot) -> Unit,
) : DeviceCaptureIngestor {
    override fun enqueue(snapshot: NotificationSnapshot) {
        scope.launch {
            if (shouldConsume(snapshot)) consume(snapshot)
        }
    }
}

class NotificationCaptureGate(
    private val whitelist: PackageWhitelist,
    private val ingestor: DeviceCaptureIngestor,
    private val snapshotAllowed: (NotificationSnapshot) -> Boolean = { true },
) {
    fun handoff(packageName: String, snapshotFactory: () -> NotificationSnapshot?) {
        if (!whitelist.contains(packageName)) return
        snapshotFactory()?.takeIf(snapshotAllowed)?.let(ingestor::enqueue)
    }
}

object NotificationSnapshotFactory {
    fun from(context: Context, sbn: StatusBarNotification): NotificationSnapshot? {
        val packageName = sbn.packageName
        val appVersion = try {
            context.packageManager.getPackageInfo(packageName, 0).versionName
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } ?: return null
        val extras = sbn.notification.extras
        return NotificationSnapshot(
            packageName = packageName,
            appVersion = appVersion,
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            publicMetadata = buildMap {
                put("notification_id", sbn.id.toString())
                put("posted_at_ms", sbn.postTime.toString())
                sbn.notification.shortcutId?.let { put("shortcut_id", it) }
                sbn.notification.locusId?.id?.let { put("locus_id", it) }
                sbn.tag?.takeIf(String::isNotBlank)?.let { put("notification_tag", it) }
            },
        )
    }
}

object NotificationCaptureRuntime {
    @Volatile
    var gate: NotificationCaptureGate? = null
}

class NotificationCaptureService : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        handoff(sbn)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeNotifications?.forEach(::handoff)
    }

    private fun handoff(sbn: StatusBarNotification) {
        val gate = NotificationCaptureRuntime.gate ?: return
        gate.handoff(sbn.packageName) { NotificationSnapshotFactory.from(this, sbn) }
    }
}
