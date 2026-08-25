package io.campusflow.app.core.database

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        CaptureEventEntity::class,
        ChannelCandidateEntity::class,
        ChannelBindingEntity::class,
        TaskEntity::class,
        EvidenceEntity::class,
        SyncCursorEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun captureDao(): CaptureDao

    abstract fun channelDao(): ChannelDao

    abstract fun taskDao(): TaskDao
}
