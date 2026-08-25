package io.campusflow.app.capture.projection

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch

fun interface ProjectionRegionAdapter {
    fun crop(frame: Bitmap): Bitmap?
}

data class ProjectionCaptureDependencies(
    val sourceChannelKey: String,
    val reliableRegionAdapter: ProjectionRegionAdapter,
    val ocrEngine: ScreenOcrEngine,
    val targetAppVisible: () -> Boolean,
    val onTextBlocks: suspend (List<String>) -> Unit,
)

object ProjectionCaptureRuntime {
    @Volatile
    private var current: ProjectionCaptureDependencies? = null

    @Synchronized
    fun install(dependencies: ProjectionCaptureDependencies) {
        check(current == null) { "A projection capture is already prepared" }
        current = dependencies
    }

    fun current(): ProjectionCaptureDependencies? = current

    @Synchronized
    fun clear(expected: ProjectionCaptureDependencies? = null): ProjectionCaptureDependencies? {
        val existing = current ?: return null
        if (expected != null && existing !== expected) return null
        current = null
        return existing
    }
}

class ProjectionCaptureService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val session = ProjectionSession { android.os.SystemClock.elapsedRealtime() }
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(serviceJob + Dispatchers.Default)
    private val deliveryGate = ProjectionDeliveryGate()
    private val textDelivery = ProjectionTextDelivery(deliveryGate)
    private val visibilityGate = ProjectionVisibilityGate(
        nowMs = { android.os.SystemClock.elapsedRealtime() },
    )
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var activeDependencies: ProjectionCaptureDependencies? = null
    private var activeGeneration = -1L
    private var frameJob: Job? = null
    private var receiverRegistered = false
    private var stopping = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() = clearSession(stopProjection = false)
    }
    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                session.onScreenLocked()
                clearSession()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            clearSession()
            return START_NOT_STICKY
        }
        if (projection != null) return START_NOT_STICKY
        val dependencies = ProjectionCaptureRuntime.current() ?: return rejectStart()
        if (intent?.getStringExtra(EXTRA_SOURCE_CHANNEL_KEY) != dependencies.sourceChannelKey) {
            return rejectStart()
        }
        val resultData = intent.projectionResultData() ?: return rejectStart()
        if (intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) != Activity.RESULT_OK) {
            return rejectStart()
        }
        startForeground(NOTIFICATION_ID, notification())
        activeDependencies = dependencies
        activeGeneration = deliveryGate.start()
        visibilityGate.start()
        session.start(intent.getStringExtra(EXTRA_CONSENT_TOKEN_ID) ?: UUID.randomUUID().toString())
        val manager = getSystemService(MediaProjectionManager::class.java)
        projection = manager.getMediaProjection(Activity.RESULT_OK, resultData).also {
            it.registerCallback(projectionCallback, mainHandler)
        }
        startDisplay(dependencies, activeGeneration)
        registerScreenOffReceiver()
        scheduleIdleCheck()
        return START_NOT_STICKY
    }

    private fun startDisplay(
        dependencies: ProjectionCaptureDependencies,
        generation: Long,
    ) {
        val metrics = resources.displayMetrics
        imageReader = ImageReader.newInstance(
            metrics.widthPixels,
            metrics.heightPixels,
            PixelFormat.RGBA_8888,
            2,
        ).also { reader ->
            reader.setOnImageAvailableListener({ available ->
                available.acquireLatestImage()?.use { image ->
                    processFrame(image, dependencies, generation)
                }
            }, mainHandler)
        }
        virtualDisplay = projection?.createVirtualDisplay(
            "CampusFlow capture",
            metrics.widthPixels,
            metrics.heightPixels,
            metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            mainHandler,
        )
    }

    private fun processFrame(
        image: Image,
        dependencies: ProjectionCaptureDependencies,
        generation: Long,
    ) {
        if (!deliveryGate.accepts(generation)) return
        val targetVisible = dependencies.targetAppVisible()
        if (visibilityGate.shouldStop(targetVisible)) {
            clearSession()
            return
        }
        if (!targetVisible) return
        val frame = image.toBitmap() ?: return
        if (frameJob?.isActive == true) {
            frame.recycle()
            return
        }
        val cropped = try {
            dependencies.reliableRegionAdapter.crop(frame)
        } catch (throwable: Throwable) {
            if (!frame.isRecycled) frame.recycle()
            throw throwable
        }
        if (cropped == null) {
            if (!frame.isRecycled) frame.recycle()
            return
        }
        if (cropped !== frame && !frame.isRecycled) frame.recycle()
        frameJob = serviceScope.launch(start = CoroutineStart.UNDISPATCHED) {
            when (val result = dependencies.ocrEngine.recognize(cropped)) {
                is ScreenOcrResult.TextBlocks -> {
                    textDelivery.deliver(
                        generation,
                        result.blocks,
                        dependencies.onTextBlocks,
                    )
                    mainHandler.post {
                        if (deliveryGate.accepts(generation)) session.touch()
                    }
                }
                ScreenOcrResult.StopAndDeleteFrames -> mainHandler.post {
                    if (deliveryGate.accepts(generation)) clearSession()
                }
            }
        }.also { job ->
            job.invokeOnCompletion {
                if (!cropped.isRecycled) cropped.recycle()
            }
        }
    }

    private fun Image.toBitmap(): Bitmap? {
        val plane = planes.firstOrNull() ?: return null
        val widthWithPadding = width + (plane.rowStride - plane.pixelStride * width) / plane.pixelStride
        val padded = Bitmap.createBitmap(widthWithPadding, height, Bitmap.Config.ARGB_8888)
        return try {
            padded.copyPixelsFromBuffer(plane.buffer)
            Bitmap.createBitmap(padded, 0, 0, width, height)
        } finally {
            if (!padded.isRecycled) padded.recycle()
        }
    }

    private fun scheduleIdleCheck() {
        mainHandler.postDelayed({
            if (session.onIdle(android.os.SystemClock.elapsedRealtime()) ==
                SessionAction.STOP_AND_DELETE_FRAMES
            ) {
                clearSession()
            } else if (!stopping) {
                scheduleIdleCheck()
            }
        }, IDLE_CHECK_INTERVAL_MS)
    }

    private fun clearSession(stopProjection: Boolean = true) {
        if (stopping) return
        stopping = true
        deliveryGate.stop()
        serviceJob.cancelChildren()
        imageReader?.setOnImageAvailableListener(null, null)
        virtualDisplay?.release()
        imageReader?.close()
        if (stopProjection) projection?.stop()
        projection = null
        virtualDisplay = null
        imageReader = null
        frameJob = null
        session.stop()
        activeDependencies?.let { dependencies ->
            ProjectionCaptureRuntime.clear(dependencies)
            dependencies.ocrEngine.close()
        }
        activeDependencies = null
        mainHandler.removeCallbacksAndMessages(null)
        if (receiverRegistered) {
            unregisterReceiver(screenOffReceiver)
            receiverRegistered = false
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun registerScreenOffReceiver() {
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenOffReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenOffReceiver, filter)
        }
        receiverRegistered = true
    }

    private fun notification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.ic_menu_view)
        .setContentTitle("CampusFlow 正在补采当前群")
        .setContentText("仅在本机识别, 点击停止")
        .setOngoing(true)
        .addAction(0, "停止", stopPendingIntent())
        .build()

    private fun stopPendingIntent(): PendingIntent = PendingIntent.getService(
        this,
        0,
        Intent(this, ProjectionCaptureService::class.java).setAction(ACTION_STOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun createNotificationChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "屏幕补采",
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    private fun rejectStart(): Int {
        ProjectionCaptureRuntime.clear()?.ocrEngine?.close()
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        clearSession()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

@Suppress("DEPRECATION")
private fun Intent?.projectionResultData(): Intent? = if (this == null) {
    null
} else if (Build.VERSION.SDK_INT >= 33) {
    getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
} else {
    getParcelableExtra(EXTRA_RESULT_DATA)
}

const val EXTRA_RESULT_CODE = "projection_result_code"
const val EXTRA_RESULT_DATA = "projection_result_data"
const val EXTRA_SOURCE_CHANNEL_KEY = "projection_source_channel_key"
const val EXTRA_CONSENT_TOKEN_ID = "projection_consent_token_id"
private const val ACTION_STOP = "io.campusflow.app.capture.projection.STOP"
private const val CHANNEL_ID = "campusflow-projection"
private const val NOTIFICATION_ID = 1202
private const val IDLE_CHECK_INTERVAL_MS = 10_000L
