package io.campusflow.app.core.network

import io.campusflow.generated.model.BootstrapRequest
import io.campusflow.generated.model.BootstrapResponse
import io.campusflow.generated.model.DeviceRead
import io.campusflow.generated.model.EventAccepted
import io.campusflow.generated.model.LoginRequest
import io.campusflow.generated.model.LogoutRequest
import io.campusflow.generated.model.ModelConsentIn
import io.campusflow.generated.model.ModelConsentRead
import io.campusflow.generated.model.ModelStatusRead
import io.campusflow.generated.model.NotificationBatchAccepted
import io.campusflow.generated.model.NotificationBatchIn
import io.campusflow.generated.model.NotificationEventIn
import io.campusflow.generated.model.ProfileData
import io.campusflow.generated.model.RecoverRequest
import io.campusflow.generated.model.RecoverResponse
import io.campusflow.generated.model.RecoveryCodesConfirmRequest
import io.campusflow.generated.model.RefreshRequest
import io.campusflow.generated.model.SourceChannelCreate
import io.campusflow.generated.model.SourceChannelRead
import io.campusflow.generated.model.SourceChannelUpdate
import io.campusflow.generated.model.TaskDetail
import io.campusflow.generated.model.TaskPage
import io.campusflow.generated.model.TaskReviewRequest
import io.campusflow.generated.model.TokenPair
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

interface AuthApi {
    @POST("v1/auth/refresh")
    suspend fun refresh(
        @Header("Idempotency-Key") key: String,
        @Body body: RefreshRequest,
    ): TokenPair
}

interface ApiService : AuthApi {
    @POST("v1/auth/bootstrap")
    suspend fun bootstrap(
        @Header("Idempotency-Key") key: String,
        @Body body: BootstrapRequest,
    ): BootstrapResponse

    @POST("v1/auth/recovery-codes/confirm")
    suspend fun confirmRecoveryCodes(
        @Header("Idempotency-Key") key: String,
        @Body body: RecoveryCodesConfirmRequest,
    ): Response<Unit>

    @POST("v1/auth/login")
    suspend fun login(
        @Header("Idempotency-Key") key: String,
        @Body body: LoginRequest,
    ): TokenPair

    @POST("v1/auth/refresh")
    override suspend fun refresh(
        @Header("Idempotency-Key") key: String,
        @Body body: RefreshRequest,
    ): TokenPair

    @POST("v1/auth/logout")
    suspend fun logout(
        @Header("Idempotency-Key") key: String,
        @Body body: LogoutRequest,
    ): Response<Unit>

    @POST("v1/auth/recover")
    suspend fun recover(
        @Header("Idempotency-Key") key: String,
        @Body body: RecoverRequest,
    ): RecoverResponse

    @GET("v1/devices")
    suspend fun devices(): List<DeviceRead>

    @DELETE("v1/devices/{id}")
    suspend fun revokeDevice(
        @Header("Idempotency-Key") key: String,
        @Path("id") id: String,
    ): Response<Unit>

    @GET("v1/profile")
    suspend fun profile(): ProfileData

    @PATCH("v1/profile")
    suspend fun updateProfile(
        @Header("Idempotency-Key") key: String,
        @Body body: ProfileData,
    ): ProfileData

    @POST("v1/consents/model-provider")
    suspend fun consent(
        @Header("Idempotency-Key") key: String,
        @Body body: ModelConsentIn,
    ): ModelConsentRead

    @GET("v1/system/model-status")
    suspend fun modelStatus(): ModelStatusRead

    @GET("v1/source-channels")
    suspend fun sourceChannels(): List<SourceChannelRead>

    @POST("v1/source-channels")
    suspend fun registerSource(
        @Header("Idempotency-Key") key: String,
        @Body body: SourceChannelCreate,
    ): Response<SourceChannelRead>

    @PATCH("v1/source-channels/{id}")
    suspend fun updateSource(
        @Header("Idempotency-Key") key: String,
        @Path("id") id: String,
        @Body body: SourceChannelUpdate,
    ): SourceChannelRead

    @DELETE("v1/source-channels/{id}")
    suspend fun deleteSource(
        @Header("Idempotency-Key") key: String,
        @Path("id") id: String,
    ): Response<Unit>

    @POST("v1/device-events/notifications")
    suspend fun uploadEvent(
        @Header("Idempotency-Key") key: String,
        @Body body: NotificationEventIn,
    ): EventAccepted

    @POST("v1/device-events/batch")
    suspend fun uploadBatch(
        @Header("Idempotency-Key") key: String,
        @Body body: NotificationBatchIn,
    ): NotificationBatchAccepted

    @GET("v1/tasks")
    suspend fun tasks(@Query("cursor") cursor: String?): TaskPage

    @GET("v1/tasks/{id}")
    suspend fun task(@Path("id") id: String): TaskDetail

    @POST("v1/tasks/{id}/review")
    suspend fun reviewTask(
        @Header("Idempotency-Key") key: String,
        @Path("id") id: String,
        @Body body: TaskReviewRequest,
    ): TaskDetail

    @DELETE("v1/tasks/{id}")
    suspend fun deleteTask(
        @Header("Idempotency-Key") key: String,
        @Path("id") id: String,
    ): Response<Unit>
}
