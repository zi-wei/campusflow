package io.campusflow.app.core.database

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DatabaseTest {
    @Test
    fun heldUnboundEventsAreExcludedFromUploadQueries() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            database.captureDao().insert(event("held", "HELD_UNBOUND"))
            database.captureDao().insert(event("ready", "READY"))

            assertThat(database.captureDao().readyForUpload(100).map { it.idempotencyKey })
                .containsExactly("ready")
        } finally {
            database.close()
        }
    }

    @Test
    fun duplicateNotificationEventIsIgnoredByIdempotencyKey() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val firstInsert = database.captureDao().insert(event("same", "HELD_UNBOUND"))
            val duplicateInsert = database.captureDao().insert(event("same", "READY"))

            assertThat(firstInsert).isNotEqualTo(-1L)
            assertThat(duplicateInsert).isEqualTo(-1L)
            assertThat(database.captureDao().byId("same")!!.state).isEqualTo("HELD_UNBOUND")
        } finally {
            database.close()
        }
    }
}

private fun event(id: String, state: String) = CaptureEventEntity(
    idempotencyKey = id,
    sourceChannelKey = "source",
    captureMethod = "NOTIFICATION",
    occurredAt = "2026-08-24T12:00:00+08:00",
    adapterVersion = "wechat-notification-v1",
    payloadIv = byteArrayOf(1),
    payloadCiphertext = byteArrayOf(2),
    state = state,
)
