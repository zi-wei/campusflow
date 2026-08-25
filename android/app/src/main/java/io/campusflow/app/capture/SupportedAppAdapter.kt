package io.campusflow.app.capture

enum class Reliability { HIGH, MEDIUM, LOW }

data class NotificationSnapshot(
    val packageName: String,
    val appVersion: String,
    val title: String?,
    val text: String?,
    val publicMetadata: Map<String, String>,
)

data class NormalizedNotification(
    val conversationLabel: String?,
    val senderLabel: String?,
    val text: String,
    val reliability: Reliability,
    val adapterVersion: String,
    val candidateFingerprint: String,
    val uploadAllowed: Boolean,
)

interface SupportedAppAdapter {
    val packageName: String
    val supportedVersions: Set<String>
    val adapterVersion: String

    fun normalize(snapshot: NotificationSnapshot): NormalizedNotification?
}

class AdapterRegistry(private val adapters: List<SupportedAppAdapter>) {
    fun find(packageName: String, appVersion: String): SupportedAppAdapter? =
        adapters.singleOrNull {
            it.packageName == packageName && appVersion in it.supportedVersions
        }
}

abstract class FrozenColonNotificationAdapter : SupportedAppAdapter {
    final override fun normalize(snapshot: NotificationSnapshot): NormalizedNotification? {
        if (snapshot.packageName != packageName || snapshot.appVersion !in supportedVersions) {
            return null
        }
        val conversation = snapshot.title?.normalizeNotificationText()?.takeIf(String::isNotBlank)
            ?: return null
        val rawText = snapshot.text
            ?.normalizeNotificationText()
            ?.let(::normalizeRawText)
            ?.takeIf(String::isNotBlank)
            ?: return null
        val separator = rawText.indexOfFirst { it == ':' || it == '：' }
        val sender = rawText.takeIf { separator > 0 }
            ?.substring(0, separator)
            ?.trim()
            ?.takeIf(String::isNotBlank)
        val body = if (separator > 0) rawText.substring(separator + 1).trim() else rawText
        if (body.isBlank()) return null
        return NormalizedNotification(
            conversationLabel = conversation,
            senderLabel = sender,
            text = body,
            reliability = Reliability.MEDIUM,
            adapterVersion = adapterVersion,
            candidateFingerprint = "",
            uploadAllowed = true,
        )
    }

    protected open fun normalizeRawText(value: String): String = value
}

class WechatAdapter : FrozenColonNotificationAdapter() {
    override val packageName = "com.tencent.mm"
    override val supportedVersions = setOf("8.0.60")
    override val adapterVersion = "wechat-notification-v1"
}

class QqAdapter : FrozenColonNotificationAdapter() {
    override val packageName = "com.tencent.mobileqq"
    override val supportedVersions = setOf("fixture-version-1")
    override val adapterVersion = "qq-notification-v1"
}

class DingTalkAdapter : FrozenColonNotificationAdapter() {
    override val packageName = "com.alibaba.android.rimet"
    override val supportedVersions = setOf("8.3.0")
    override val adapterVersion = "dingtalk-notification-v2"

    override fun normalizeRawText(value: String): String =
        value.replaceFirst(DINGTALK_UNREAD_PREFIX, "").trim()
}

private val DINGTALK_UNREAD_PREFIX = Regex("""^\[\d+条]\s*""")
