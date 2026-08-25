package io.campusflow.app.capture

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

data class PendingCaptureDraft(
    val candidate: ChannelCandidate,
    val event: CapturedEventDraft,
)

internal fun notificationEventId(snapshot: NotificationSnapshot): String {
    val seed = listOf(
        snapshot.packageName,
        snapshot.appVersion,
        snapshot.publicMetadata["notification_id"].orEmpty(),
        snapshot.publicMetadata["posted_at_ms"].orEmpty(),
        snapshot.title.orEmpty(),
        snapshot.text.orEmpty(),
    ).joinToString("\u001f")
    return UUID.nameUUIDFromBytes(seed.toByteArray(StandardCharsets.UTF_8)).toString()
}

object CaptureDraftFactory {
    fun create(
        snapshot: NotificationSnapshot,
        normalized: NormalizedNotification,
        eventId: String,
    ): PendingCaptureDraft {
        val label = normalized.conversationLabel?.takeIf(String::isNotBlank)
        val stableSignals = listOfNotNull(
            snapshot.publicMetadata["shortcut_id"]?.takeIf(String::isNotBlank)
                ?.let { "shortcut_id=$it" },
            snapshot.publicMetadata["locus_id"]?.takeIf(String::isNotBlank)
                ?.let { "locus_id=$it" },
            snapshot.publicMetadata["notification_tag"]?.takeIf(String::isNotBlank)
                ?.let { "notification_tag=$it" },
        )
        val candidateSeed = listOf(
            snapshot.packageName,
            label.orEmpty(),
            normalized.adapterVersion,
            *stableSignals.toTypedArray(),
        ).joinToString("\u001f")
        val candidateId = UUID.nameUUIDFromBytes(
            candidateSeed.toByteArray(StandardCharsets.UTF_8),
        ).toString()
        val postedAt = snapshot.publicMetadata["posted_at_ms"]
            ?.toLongOrNull()
            ?.let { Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toString() }
            ?: Instant.now().atOffset(ZoneOffset.UTC).toString()
        return PendingCaptureDraft(
            candidate = ChannelCandidate(
                candidateId = candidateId,
                packageName = snapshot.packageName,
                appVersion = snapshot.appVersion,
                adapterVersion = normalized.adapterVersion,
                conversationLabel = label,
                reliability = normalized.reliability,
                stableSignals = stableSignals,
                titleOnly = normalized.senderLabel == null,
                sameNameCount = if (stableSignals.isEmpty()) 2 else 1,
            ),
            event = CapturedEventDraft(
                idempotencyKey = eventId,
                captureMethod = "NOTIFICATION",
                occurredAt = postedAt,
                adapterVersion = normalized.adapterVersion,
                senderLabel = normalized.senderLabel,
                normalizedText = normalized.text,
            ),
        )
    }
}
