package io.campusflow.app.core.database

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.Index
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "capture_events")
data class CaptureEventEntity(
    @PrimaryKey val idempotencyKey: String,
    val sourceChannelKey: String?,
    val captureMethod: String,
    val occurredAt: String,
    val adapterVersion: String,
    val payloadIv: ByteArray,
    val payloadCiphertext: ByteArray,
    val state: String,
    val candidateId: String? = null,
)

@Serializable
data class EventPayload(
    val senderLabel: String?,
    val normalizedText: String,
)

data class EncryptedPayload(val iv: ByteArray, val ciphertext: ByteArray)

interface PayloadCipher {
    fun encrypt(payload: EventPayload): EncryptedPayload

    fun decrypt(entity: CaptureEventEntity): EventPayload
}

class CapturePayloadCipher(private val json: Json = Json) : PayloadCipher {
    override fun encrypt(payload: EventPayload): EncryptedPayload {
        val plaintext = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            EncryptedPayload(cipher.iv, cipher.doFinal(plaintext))
        } finally {
            plaintext.fill(0)
        }
    }

    override fun decrypt(entity: CaptureEventEntity): EventPayload {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateSecretKey(),
            GCMParameterSpec(GCM_TAG_BITS, entity.payloadIv),
        )
        val plaintext = cipher.doFinal(entity.payloadCiphertext)
        return try {
            json.decodeFromString(plaintext.toString(Charsets.UTF_8))
        } finally {
            plaintext.fill(0)
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setKeySize(KEY_SIZE_BITS)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "campusflow_capture_payload"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_SIZE_BITS = 256
        const val GCM_TAG_BITS = 128
    }
}

@Entity(
    tableName = "channel_candidates",
    indices = [Index(value = ["candidateFingerprint"], unique = true)],
)
data class ChannelCandidateEntity(
    @PrimaryKey val candidateId: String,
    val candidateFingerprint: String,
    val appPackage: String,
    val displayName: String,
    val appVersion: String,
    val adapterVersion: String,
    val reliability: String,
    val stableSignalsJson: String,
    val titleOnly: Boolean,
    val sameNameCount: Int,
    val appVersionChanged: Boolean,
    val firstSeenAt: String,
    val lastSeenAt: String,
)

@Entity(
    tableName = "channel_bindings",
    indices = [Index(value = ["sourceChannelKey"], unique = true)],
)
data class ChannelBindingEntity(
    @PrimaryKey val candidateId: String,
    val sourceChannelKey: String,
    val registrationRequestKey: String,
    val state: String,
    val appPackage: String,
    val displayName: String,
    val reliability: String,
    val adapterVersion: String,
    val sourceAppVersion: String,
    val boundAt: String?,
)

@Entity(tableName = "tasks")
data class TaskEntity(
    @PrimaryKey val id: String,
    val title: String,
    val status: String,
    val deadline: String?,
    val currentVersion: Int,
    val payloadJson: String?,
    val updatedAt: String,
)

@Entity(tableName = "evidence", primaryKeys = ["taskId", "sourceEventUuid"])
data class EvidenceEntity(
    val taskId: String,
    val sourceEventUuid: String,
    val excerpt: String,
    val occurredAt: String,
    val contentSha256: String,
)

@Entity(tableName = "sync_cursors")
data class SyncCursorEntity(
    @PrimaryKey val collection: String,
    val cursor: String?,
)

@Dao
interface CaptureDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(event: CaptureEventEntity): Long

    @Transaction
    suspend fun insertBoundEvent(event: CaptureEventEntity) {
        require(event.state == STATE_READY)
        insert(event)
    }

    @Query(
        "SELECT * FROM capture_events " +
            "WHERE state = 'READY' ORDER BY occurredAt ASC LIMIT :limit",
    )
    suspend fun readyForUpload(limit: Int): List<CaptureEventEntity>

    @Query("SELECT * FROM capture_events WHERE idempotencyKey = :id")
    suspend fun byId(id: String): CaptureEventEntity?

    @Query("SELECT idempotencyKey FROM capture_events WHERE candidateId = :candidateId")
    suspend fun eventIdsForCandidate(candidateId: String): List<String>

    @Query(
        "SELECT capture_events.* FROM capture_events " +
            "LEFT JOIN tasks ON tasks.id = capture_events.idempotencyKey " +
            "WHERE tasks.id IS NULL ORDER BY capture_events.occurredAt ASC LIMIT :limit",
    )
    suspend fun pendingLocalAnalysis(limit: Int): List<CaptureEventEntity>

    @Query(
        "SELECT COUNT(*) FROM capture_events " +
            "LEFT JOIN tasks ON tasks.id = capture_events.idempotencyKey " +
            "WHERE tasks.id IS NULL",
    )
    fun observePendingLocalAnalysisCount(): Flow<Int>

    @Query(
        "UPDATE capture_events SET sourceChannelKey = :sourceKey, state = 'READY' " +
            "WHERE candidateId = :candidateId AND state = 'HELD_UNBOUND'",
    )
    suspend fun activateHeld(candidateId: String, sourceKey: String)

    @Query("DELETE FROM capture_events WHERE idempotencyKey IN (:ids)")
    suspend fun deleteAcknowledged(ids: List<String>)

    @Query("DELETE FROM capture_events WHERE candidateId = :candidateId")
    suspend fun deleteEventsForCandidate(candidateId: String)

    companion object {
        const val STATE_READY = "READY"
        const val STATE_HELD_UNBOUND = "HELD_UNBOUND"
    }
}

@Dao
interface ChannelDao {
    @Upsert
    suspend fun upsertCandidate(candidate: ChannelCandidateEntity)

    @Upsert
    suspend fun upsertBinding(binding: ChannelBindingEntity)

    @Query("SELECT * FROM channel_bindings WHERE sourceChannelKey = :key")
    suspend fun binding(key: String): ChannelBindingEntity?

    @Query("SELECT * FROM channel_candidates WHERE candidateId = :candidateId")
    suspend fun candidate(candidateId: String): ChannelCandidateEntity?

    @Query("SELECT * FROM channel_candidates")
    suspend fun allCandidates(): List<ChannelCandidateEntity>

    @Query("SELECT * FROM channel_bindings WHERE candidateId = :candidateId")
    suspend fun bindingForCandidate(candidateId: String): ChannelBindingEntity?

    @Query("DELETE FROM channel_bindings WHERE candidateId = :candidateId")
    suspend fun deleteBindingForCandidate(candidateId: String)

    @Query("DELETE FROM channel_candidates WHERE candidateId = :candidateId")
    suspend fun deleteCandidate(candidateId: String)

    @Query("SELECT * FROM channel_candidates ORDER BY lastSeenAt DESC")
    fun observeCandidates(): Flow<List<ChannelCandidateEntity>>

    @Query("SELECT * FROM channel_bindings ORDER BY boundAt DESC")
    fun observeBindings(): Flow<List<ChannelBindingEntity>>

    @Query(
        "UPDATE channel_bindings SET state = 'STALE_AFTER_APP_UPGRADE' " +
            "WHERE appPackage = :packageName AND " +
            "(sourceAppVersion != :appVersion OR adapterVersion != :adapterVersion)",
    )
    suspend fun markStaleAfterUpgrade(
        packageName: String,
        appVersion: String,
        adapterVersion: String,
    )
}

@Dao
interface TaskDao {
    @Upsert
    suspend fun upsertTasks(tasks: List<TaskEntity>)

    @Upsert
    suspend fun upsertEvidence(evidence: List<EvidenceEntity>)

    @Upsert
    suspend fun upsertCursor(cursor: SyncCursorEntity)

    @Query("SELECT * FROM tasks ORDER BY updatedAt DESC")
    suspend fun allTasks(): List<TaskEntity>

    @Query("SELECT * FROM tasks ORDER BY updatedAt DESC")
    fun observeAllTasks(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE id = :taskId")
    suspend fun task(taskId: String): TaskEntity?

    @Query(
        "UPDATE tasks SET title = :title, status = :status, " +
            "currentVersion = currentVersion + 1, updatedAt = :updatedAt " +
            "WHERE id = :taskId AND currentVersion = :expectedVersion",
    )
    suspend fun reviewLocalTask(
        taskId: String,
        expectedVersion: Int,
        title: String,
        status: String,
        updatedAt: String,
    ): Int

    @Query("SELECT * FROM evidence WHERE taskId = :taskId ORDER BY occurredAt ASC")
    suspend fun evidenceForTask(taskId: String): List<EvidenceEntity>

    @Query("DELETE FROM evidence WHERE taskId = :taskId")
    suspend fun deleteEvidenceForTask(taskId: String)

    @Query("SELECT DISTINCT taskId FROM evidence WHERE sourceEventUuid IN (:sourceEventIds)")
    suspend fun taskIdsForSourceEvents(sourceEventIds: List<String>): List<String>

    @Query("DELETE FROM evidence WHERE taskId IN (:taskIds)")
    suspend fun deleteEvidenceForTasks(taskIds: List<String>)

    @Query("DELETE FROM tasks WHERE id IN (:taskIds)")
    suspend fun deleteTasks(taskIds: List<String>)

    @Query("SELECT * FROM sync_cursors WHERE collection = :collection")
    suspend fun cursor(collection: String): SyncCursorEntity?
}
