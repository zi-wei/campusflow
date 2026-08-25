package io.campusflow.app.capture

import android.content.Context
import androidx.room.withTransaction
import io.campusflow.app.core.database.AppDatabase
import io.campusflow.app.core.database.ChannelCandidateEntity
import kotlinx.serialization.json.Json

enum class ConversationPlatform(
    val packageName: String,
    val displayName: String,
) {
    QQ("com.tencent.mobileqq", "QQ"),
    WECHAT("com.tencent.mm", "微信"),
    DINGTALK("com.alibaba.android.rimet", "钉钉"),
    ;

    companion object {
        fun fromPackageName(packageName: String): ConversationPlatform? =
            entries.singleOrNull { it.packageName == packageName }
    }
}

class ConversationWhitelist private constructor(
    entries: Map<ConversationPlatform, Set<String>>,
) {
    private val entries = ConversationPlatform.entries.associateWith { platform ->
        entries[platform].orEmpty().mapTo(linkedSetOf(), ::normalizeConversationIdentifier)
    }

    fun identifiers(platform: ConversationPlatform): Set<String> =
        entries.getValue(platform).toSet()

    fun add(platform: ConversationPlatform, identifier: String): ConversationWhitelist {
        val normalized = normalizeConversationIdentifier(identifier)
        require(normalized.isNotEmpty()) { "会话名称或公开 ID 不能为空" }
        return create(entries + (platform to (entries.getValue(platform) + normalized)))
    }

    fun remove(platform: ConversationPlatform, identifier: String): ConversationWhitelist {
        val normalized = normalizeConversationIdentifier(identifier)
        return create(entries + (platform to (entries.getValue(platform) - normalized)))
    }

    fun allows(snapshot: NotificationSnapshot): Boolean {
        val platform = ConversationPlatform.fromPackageName(snapshot.packageName) ?: return false
        val allowed = entries.getValue(platform)
        if (allowed.isEmpty()) return false
        val identifiers = sequenceOf(snapshot.title) + APPROVED_METADATA_KEYS.asSequence()
            .map(snapshot.publicMetadata::get)
        return identifiers.filterNotNull()
            .map(::normalizeConversationIdentifier)
            .any(allowed::contains)
    }

    fun allows(candidate: ChannelCandidateEntity): Boolean {
        val platform = ConversationPlatform.fromPackageName(candidate.appPackage) ?: return false
        val allowed = entries.getValue(platform)
        if (allowed.isEmpty()) return false
        if (normalizeConversationIdentifier(candidate.displayName) in allowed) return true
        val stableSignals = runCatching {
            Json.decodeFromString<List<String>>(candidate.stableSignalsJson)
        }.getOrDefault(emptyList())
        return stableSignals.asSequence()
            .mapNotNull(::approvedStableSignalValue)
            .map(::normalizeConversationIdentifier)
            .any(allowed::contains)
    }

    override fun equals(other: Any?): Boolean =
        other is ConversationWhitelist && entries == other.entries

    override fun hashCode(): Int = entries.hashCode()

    companion object {
        val EMPTY: ConversationWhitelist = create(emptyMap())

        fun create(entries: Map<ConversationPlatform, Set<String>>): ConversationWhitelist =
            ConversationWhitelist(entries)
    }
}

interface ConversationWhitelistStore {
    fun load(): ConversationWhitelist

    fun save(whitelist: ConversationWhitelist)
}

class SharedPreferencesConversationWhitelistStore(context: Context) : ConversationWhitelistStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    override fun load(): ConversationWhitelist = ConversationWhitelist.create(
        ConversationPlatform.entries.associateWith { platform ->
            preferences.getStringSet(platform.preferenceKey(), emptySet()).orEmpty().toSet()
        },
    )

    override fun save(whitelist: ConversationWhitelist) {
        val editor = preferences.edit()
        ConversationPlatform.entries.forEach { platform ->
            editor.putStringSet(platform.preferenceKey(), whitelist.identifiers(platform))
        }
        check(editor.commit()) { "会话白名单保存失败" }
    }

    private fun ConversationPlatform.preferenceKey(): String = "platform_${name.lowercase()}"

    private companion object {
        const val PREFERENCES_NAME = "campusflow_conversation_whitelist"
    }
}

class ConversationWhitelistPruner(private val database: AppDatabase) {
    suspend fun prune(whitelist: ConversationWhitelist) {
        database.withTransaction {
            database.channelDao().allCandidates()
                .filterNot(whitelist::allows)
                .forEach { candidate ->
                    val eventIds = database.captureDao()
                        .eventIdsForCandidate(candidate.candidateId)
                    val taskIds = if (eventIds.isEmpty()) {
                        emptyList()
                    } else {
                        database.taskDao().taskIdsForSourceEvents(eventIds)
                    }
                    if (taskIds.isNotEmpty()) {
                        database.taskDao().deleteEvidenceForTasks(taskIds)
                        database.taskDao().deleteTasks(taskIds)
                    }
                    database.captureDao().deleteEventsForCandidate(candidate.candidateId)
                    database.channelDao().deleteBindingForCandidate(candidate.candidateId)
                    database.channelDao().deleteCandidate(candidate.candidateId)
                }
        }
    }
}

fun normalizeConversationIdentifier(value: String): String = value.normalizeNotificationText()

private fun approvedStableSignalValue(signal: String): String? {
    val separator = signal.indexOf('=')
    if (separator <= 0) return null
    val key = signal.substring(0, separator)
    if (key !in APPROVED_METADATA_KEYS) return null
    return signal.substring(separator + 1)
}

private val APPROVED_METADATA_KEYS = setOf("shortcut_id", "locus_id", "notification_tag")
