package io.campusflow.app.capture

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.campusflow.app.core.database.AppDatabase
import io.campusflow.app.core.database.CaptureDao
import io.campusflow.app.core.database.CaptureEventEntity
import io.campusflow.app.core.database.ChannelBindingEntity
import io.campusflow.app.core.database.ChannelCandidateEntity
import io.campusflow.app.core.database.EvidenceEntity
import io.campusflow.app.core.database.TaskEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ConversationWhitelistTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPreferences() {
        context.getSharedPreferences("campusflow_conversation_whitelist", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun emptyWhitelistDeniesAllSupportedPackages() {
        val whitelist = ConversationWhitelist.EMPTY

        assertThat(whitelist.allows(snapshot("com.tencent.mm", title = "学院通知"))).isFalse()
        assertThat(whitelist.allows(snapshot("com.tencent.mobileqq", title = "学院通知"))).isFalse()
        assertThat(whitelist.allows(snapshot("com.alibaba.android.rimet", title = "学院通知")))
            .isFalse()
    }

    @Test
    fun exactNormalizedTitleAllowsPrivateConversationWithoutSenderStructure() {
        val whitelist = ConversationWhitelist.EMPTY.add(
            ConversationPlatform.DINGTALK,
            "Ａlice   Zhang",
        )

        assertThat(
            whitelist.allows(
                snapshot(
                    packageName = "com.alibaba.android.rimet",
                    title = "Alice Zhang",
                    text = "没有发送者分隔符的私聊消息",
                ),
            ),
        ).isTrue()
    }

    @Test
    fun publicConversationMetadataCanMatchWithoutTitleMatch() {
        val whitelist = ConversationWhitelist.EMPTY.add(
            ConversationPlatform.QQ,
            "group-public-42",
        )

        assertThat(
            whitelist.allows(
                snapshot(
                    packageName = "com.tencent.mobileqq",
                    title = "另一个显示名称",
                    metadata = mapOf("shortcut_id" to " group-public-42 "),
                ),
            ),
        ).isTrue()
    }

    @Test
    fun matchingIsPackageIsolatedAndNeverUsesSubstringOrOtherMetadata() {
        val whitelist = ConversationWhitelist.EMPTY.add(
            ConversationPlatform.WECHAT,
            "学院通知",
        )

        assertThat(whitelist.allows(snapshot("com.tencent.mobileqq", title = "学院通知")))
            .isFalse()
        assertThat(whitelist.allows(snapshot("com.tencent.mm", title = "学院通知群")))
            .isFalse()
        assertThat(
            whitelist.allows(
                snapshot(
                    "com.tencent.mm",
                    title = "其他会话",
                    metadata = mapOf("notification_id" to "学院通知"),
                ),
            ),
        ).isFalse()
    }

    @Test
    fun storedCandidateMatchesByDisplayNameOrApprovedStableSignal() {
        val byName = ConversationWhitelist.EMPTY.add(
            ConversationPlatform.WECHAT,
            "2023级通知群",
        )
        val bySignal = ConversationWhitelist.EMPTY.add(
            ConversationPlatform.WECHAT,
            "stable-group-id",
        )

        assertThat(byName.allows(candidate(displayName = "2023级通知群"))).isTrue()
        assertThat(
            bySignal.allows(
                candidate(
                    displayName = "已改名",
                    stableSignals = listOf("shortcut_id=stable-group-id"),
                ),
            ),
        ).isTrue()
        assertThat(
            bySignal.allows(
                candidate(
                    displayName = "已改名",
                    stableSignals = listOf("unknown_id=stable-group-id"),
                ),
            ),
        ).isFalse()
    }

    @Test
    fun sharedPreferencesStorePersistsNormalizedImmutableSets() {
        val store = SharedPreferencesConversationWhitelistStore(context)
        val saved = ConversationWhitelist.EMPTY
            .add(ConversationPlatform.DINGTALK, "  教务处   老师  ")
            .add(ConversationPlatform.DINGTALK, "教务处 老师")
            .add(ConversationPlatform.QQ, "课程群")

        store.save(saved)

        assertThat(store.load().identifiers(ConversationPlatform.DINGTALK))
            .containsExactly("教务处 老师")
        assertThat(store.load().identifiers(ConversationPlatform.QQ))
            .containsExactly("课程群")
        assertThat(store.load().identifiers(ConversationPlatform.WECHAT)).isEmpty()
    }

    @Test
    fun prunerDeletesDeniedGraphAndPreservesAllowedGraph() = runTest {
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            insertGraph(database, "allowed", "学院通知", "allowed-event", "allowed-task")
            insertGraph(database, "denied", "闲聊群", "denied-event", "denied-task")
            val whitelist = ConversationWhitelist.EMPTY.add(
                ConversationPlatform.WECHAT,
                "学院通知",
            )

            ConversationWhitelistPruner(database).prune(whitelist)

            assertThat(database.channelDao().candidate("allowed")).isNotNull()
            assertThat(database.channelDao().bindingForCandidate("allowed")).isNotNull()
            assertThat(database.captureDao().byId("allowed-event")).isNotNull()
            assertThat(database.taskDao().task("allowed-task")).isNotNull()
            assertThat(database.taskDao().evidenceForTask("allowed-task")).hasSize(1)
            assertThat(database.channelDao().candidate("denied")).isNull()
            assertThat(database.channelDao().bindingForCandidate("denied")).isNull()
            assertThat(database.captureDao().byId("denied-event")).isNull()
            assertThat(database.taskDao().task("denied-task")).isNull()
            assertThat(database.taskDao().evidenceForTask("denied-task")).isEmpty()
            assertThat(database.channelDao().observeCandidates().first()).hasSize(1)
        } finally {
            database.close()
        }
    }

    @Test
    fun notificationGateRejectsUnlistedConversationBeforeIngestion() {
        val ingestedTitles = mutableListOf<String?>()
        val whitelist = ConversationWhitelist.EMPTY.add(
            ConversationPlatform.DINGTALK,
            "允许的私聊",
        )
        val gate = NotificationCaptureGate(
            whitelist = PackageWhitelist(setOf("com.alibaba.android.rimet")),
            ingestor = DeviceCaptureIngestor { ingestedTitles += it.title },
            snapshotAllowed = whitelist::allows,
        )

        gate.handoff("com.alibaba.android.rimet") {
            snapshot("com.alibaba.android.rimet", title = "未允许的私聊")
        }
        gate.handoff("com.alibaba.android.rimet") {
            snapshot("com.alibaba.android.rimet", title = "允许的私聊")
        }

        assertThat(ingestedTitles).containsExactly("允许的私聊")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun queuedNotificationRechecksWhitelistBeforeAsyncConsumption() = runTest {
        val snapshot = snapshot("com.alibaba.android.rimet", title = "稍后撤销的私聊")
        var currentWhitelist = ConversationWhitelist.EMPTY.add(
            ConversationPlatform.DINGTALK,
            "稍后撤销的私聊",
        )
        val consumed = mutableListOf<NotificationSnapshot>()
        val ingestor = CoroutineDeviceCaptureIngestor(
            scope = this,
            shouldConsume = { currentWhitelist.allows(it) },
            consume = consumed::add,
        )

        ingestor.enqueue(snapshot)
        currentWhitelist = ConversationWhitelist.EMPTY
        runCurrent()

        assertThat(consumed).isEmpty()
    }

    private suspend fun insertGraph(
        database: AppDatabase,
        candidateId: String,
        displayName: String,
        eventId: String,
        taskId: String,
    ) {
        database.channelDao().upsertCandidate(
            candidate(
                candidateId = candidateId,
                displayName = displayName,
                fingerprint = "fingerprint-$candidateId",
            ),
        )
        database.channelDao().upsertBinding(
            ChannelBindingEntity(
                candidateId = candidateId,
                sourceChannelKey = "source-$candidateId",
                registrationRequestKey = "request-$candidateId",
                state = BindingState.ACTIVE.name,
                appPackage = "com.tencent.mm",
                displayName = displayName,
                reliability = Reliability.MEDIUM.name,
                adapterVersion = "wechat-notification-v1",
                sourceAppVersion = "8.0.60",
                boundAt = "2026-08-25T10:00:00+08:00",
            ),
        )
        database.captureDao().insert(
            CaptureEventEntity(
                idempotencyKey = eventId,
                sourceChannelKey = "source-$candidateId",
                captureMethod = "NOTIFICATION",
                occurredAt = "2026-08-25T10:00:00+08:00",
                adapterVersion = "wechat-notification-v1",
                payloadIv = byteArrayOf(1),
                payloadCiphertext = byteArrayOf(2),
                state = CaptureDao.STATE_READY,
                candidateId = candidateId,
            ),
        )
        database.taskDao().upsertTasks(
            listOf(
                TaskEntity(
                    id = taskId,
                    title = displayName,
                    status = "NEEDS_REVIEW",
                    deadline = null,
                    currentVersion = 1,
                    payloadJson = null,
                    updatedAt = "2026-08-25T10:00:00+08:00",
                ),
            ),
        )
        database.taskDao().upsertEvidence(
            listOf(
                EvidenceEntity(
                    taskId = taskId,
                    sourceEventUuid = eventId,
                    excerpt = "证据",
                    occurredAt = "2026-08-25T10:00:00+08:00",
                    contentSha256 = "hash-$candidateId",
                ),
            ),
        )
    }

    private fun snapshot(
        packageName: String,
        title: String?,
        text: String = "通知正文",
        metadata: Map<String, String> = emptyMap(),
    ) = NotificationSnapshot(
        packageName = packageName,
        appVersion = "test-version",
        title = title,
        text = text,
        publicMetadata = metadata,
    )

    private fun candidate(
        candidateId: String = "candidate-1",
        displayName: String,
        fingerprint: String = "fingerprint-1",
        stableSignals: List<String> = emptyList(),
    ) = ChannelCandidateEntity(
        candidateId = candidateId,
        candidateFingerprint = fingerprint,
        appPackage = "com.tencent.mm",
        displayName = displayName,
        appVersion = "8.0.60",
        adapterVersion = "wechat-notification-v1",
        reliability = Reliability.MEDIUM.name,
        stableSignalsJson = Json.encodeToString(stableSignals),
        titleOnly = false,
        sameNameCount = 1,
        appVersionChanged = false,
        firstSeenAt = "2026-08-25T10:00:00+08:00",
        lastSeenAt = "2026-08-25T10:00:00+08:00",
    )
}
