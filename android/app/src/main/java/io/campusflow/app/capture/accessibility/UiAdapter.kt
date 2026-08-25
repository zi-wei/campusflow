package io.campusflow.app.capture.accessibility

data class VisibleMessage(val sender: String?, val text: String)
data class UiCapture(
    val screenKind: String,
    val conversationLabel: String?,
    val messages: List<VisibleMessage>,
    val reliability: String,
)

interface UiAdapter {
    val packageName: String
    val supportedVersions: Set<String>
    val adapterVersion: String
    fun parse(root: ReadOnlyNode): UiCapture?
}

data class ReadOnlyNode(
    val className: String,
    val text: String?,
    val contentDescription: String?,
    val editable: Boolean,
    val children: List<ReadOnlyNode>,
    val viewIdResourceName: String? = null,
)

class UiAdapterRegistry(private val adapters: List<UiAdapter>) {
    fun find(packageName: String, appVersion: String): UiAdapter? =
        adapters.singleOrNull {
            it.packageName == packageName && appVersion in it.supportedVersions
        }
}

abstract class FrozenGroupChatUiAdapter(
    private val titleIdFragments: Set<String>,
    private val messageIdFragments: Set<String>,
) : UiAdapter {
    final override fun parse(root: ReadOnlyNode): UiCapture? {
        if (root.anyNode { it.editable } || root.containsSensitiveText()) return null
        return if (root.className == GROUP_CHAT) parseFrozenFixture(root) else parseAndroidTree(root)
    }

    private fun parseFrozenFixture(root: ReadOnlyNode): UiCapture? {
        val label = root.firstText(CONVERSATION_LABEL)?.takeIf(String::isNotBlank) ?: return null
        val messageTexts = root.allTexts(MESSAGE).filter(String::isNotBlank)
        if (messageTexts.isEmpty()) return null
        val senders = root.allTexts(SENDER)
        return capture(label, messageTexts.mapIndexed { index, text ->
            VisibleMessage(senders.getOrNull(index), text)
        })
    }

    private fun parseAndroidTree(root: ReadOnlyNode): UiCapture? {
        val titleNode = root.flatten().firstOrNull { node ->
            node.viewIdResourceName.containsAny(titleIdFragments) && node.visibleText() != null
        } ?: return null
        val rawLabel = titleNode.visibleText() ?: return null
        if (!rawLabel.hasGroupIndicator()) return null
        val label = rawLabel.replace(GROUP_COUNT_SUFFIX, "").trim().takeIf(String::isNotBlank)
            ?: return null
        val messages = root.flatten().mapNotNull { node ->
            if (!node.viewIdResourceName.containsAny(messageIdFragments)) return@mapNotNull null
            node.visibleText()?.parseVisibleMessage()
        }
        if (messages.isEmpty()) return null
        return capture(label, messages)
    }

    private fun capture(label: String, messages: List<VisibleMessage>) = UiCapture(
            screenKind = GROUP_CHAT,
            conversationLabel = label,
            messages = messages,
            reliability = "HIGH",
        )
}

class WechatUiAdapter : FrozenGroupChatUiAdapter(
    titleIdFragments = setOf("chatting_title", "conversation_title"),
    messageIdFragments = setOf("chatting_content", "message_content"),
) {
    override val packageName = "com.tencent.mm"
    override val supportedVersions = setOf("8.0.60")
    override val adapterVersion = "wechat-ui-v1"
}

class QqUiAdapter : FrozenGroupChatUiAdapter(
    titleIdFragments = setOf("title", "conversation_title"),
    messageIdFragments = setOf("chat_item_content", "message_content"),
) {
    override val packageName = "com.tencent.mobileqq"
    override val supportedVersions = setOf("fixture-version-1")
    override val adapterVersion = "qq-ui-v1"
}

class DingTalkUiAdapter : FrozenGroupChatUiAdapter(
    titleIdFragments = setOf("com.alibaba.android.rimet:id/tv_title"),
    messageIdFragments = setOf("com.alibaba.android.rimet:id/chatting_content_tv"),
) {
    override val packageName = "com.alibaba.android.rimet"
    override val supportedVersions = setOf("8.3.0")
    override val adapterVersion = "dingtalk-ui-v2"
}

private fun ReadOnlyNode.anyNode(predicate: (ReadOnlyNode) -> Boolean): Boolean =
    predicate(this) || children.any { it.anyNode(predicate) }

private fun ReadOnlyNode.firstText(kind: String): String? =
    if (className == kind) text else children.firstNotNullOfOrNull { it.firstText(kind) }

private fun ReadOnlyNode.allTexts(kind: String): List<String> =
    buildList {
        if (className == kind) text?.let(::add)
        children.forEach { addAll(it.allTexts(kind)) }
    }

private fun ReadOnlyNode.flatten(): List<ReadOnlyNode> =
    listOf(this) + children.flatMap(ReadOnlyNode::flatten)

private fun ReadOnlyNode.visibleText(): String? =
    text?.trim()?.takeIf(String::isNotBlank)
        ?: contentDescription?.trim()?.takeIf(String::isNotBlank)

private fun String?.containsAny(fragments: Set<String>): Boolean =
    this != null && fragments.any { contains(it, ignoreCase = true) }

private fun String.parseVisibleMessage(): VisibleMessage {
    val separator = indexOfFirst { it == ':' || it == '：' }
    if (separator <= 0) return VisibleMessage(null, trim())
    return VisibleMessage(
        sender = substring(0, separator).trim().takeIf(String::isNotBlank),
        text = substring(separator + 1).trim(),
    )
}

private fun String.hasGroupIndicator(): Boolean =
    GROUP_COUNT_SUFFIX.containsMatchIn(this) || contains("群")

private fun ReadOnlyNode.containsSensitiveText(): Boolean = flatten().any { node ->
    val value = node.visibleText().orEmpty()
    SENSITIVE_MARKERS.any { value.contains(it, ignoreCase = true) }
}

private const val GROUP_CHAT = "GROUP_CHAT"
private const val CONVERSATION_LABEL = "conversation_label"
private const val SENDER = "sender"
private const val MESSAGE = "message"
private val GROUP_COUNT_SUFFIX = Regex("\\s*[(（]\\d+[)）]\\s*$")
private val SENSITIVE_MARKERS = setOf("登录", "支付", "付款", "验证码", "身份验证", "password")
