package io.campusflow.app.capture

import java.text.Normalizer

class NotificationNormalizer(private val registry: AdapterRegistry) {
    fun normalize(snapshot: NotificationSnapshot): NormalizedNotification {
        val adapter = registry.find(snapshot.packageName, snapshot.appVersion)
        return adapter?.normalize(snapshot) ?: generic(snapshot)
    }

    private fun generic(snapshot: NotificationSnapshot): NormalizedNotification =
        NormalizedNotification(
            conversationLabel = snapshot.title?.normalizeNotificationText(),
            senderLabel = null,
            text = snapshot.text?.normalizeNotificationText().orEmpty(),
            reliability = Reliability.LOW,
            adapterVersion = GENERIC_ADAPTER_VERSION,
            candidateFingerprint = "",
            uploadAllowed = false,
        )
}

internal fun String.normalizeNotificationText(): String =
    Normalizer.normalize(this, Normalizer.Form.NFKC)
        .replace(Regex("\\s+"), " ")
        .trim()

private const val GENERIC_ADAPTER_VERSION = "generic-notification-v1"
