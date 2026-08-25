package io.campusflow.app.capture.projection

import android.graphics.Bitmap
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.text.Normalizer
import java.util.Arrays
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

sealed interface ScreenOcrResult {
    data class TextBlocks(val blocks: List<String>) : ScreenOcrResult
    data object StopAndDeleteFrames : ScreenOcrResult
}

class ScreenOcrEngine(
    private val guard: ProtectedContentGuard = ProtectedContentGuard(),
) {
    private val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    private var previousFrameHash: Int? = null

    suspend fun recognize(croppedBitmap: Bitmap): ScreenOcrResult {
        val pixels = IntArray(croppedBitmap.width * croppedBitmap.height)
        return try {
            croppedBitmap.getPixels(
                pixels,
                0,
                croppedBitmap.width,
                0,
                0,
                croppedBitmap.width,
                croppedBitmap.height,
            )
            val signal = classifyFrame(pixels)
            if (guard.observe(signal) == SessionAction.STOP_AND_DELETE_FRAMES) {
                ScreenOcrResult.StopAndDeleteFrames
            } else if (signal != FrameSignal.USABLE) {
                ScreenOcrResult.TextBlocks(emptyList())
            } else {
                val result = recognizer.process(InputImage.fromBitmap(croppedBitmap, 0)).awaitResult()
                ScreenOcrResult.TextBlocks(
                    result.textBlocks.map { it.text.normalizeOcrText() }.filter(String::isNotBlank),
                )
            }
        } finally {
            pixels.fill(0)
            if (!croppedBitmap.isRecycled) croppedBitmap.recycle()
        }
    }

    fun close() {
        recognizer.close()
    }

    private fun classifyFrame(pixels: IntArray): FrameSignal {
        val dark = pixels.count { pixel ->
            val red = pixel shr 16 and 0xff
            val green = pixel shr 8 and 0xff
            val blue = pixel and 0xff
            red < BLACK_CHANNEL_LIMIT && green < BLACK_CHANNEL_LIMIT && blue < BLACK_CHANNEL_LIMIT
        }
        val hash = Arrays.hashCode(pixels)
        val signal = when {
            pixels.isNotEmpty() && dark.toDouble() / pixels.size >= BLACK_FRAME_RATIO -> FrameSignal.BLACK
            previousFrameHash == hash -> FrameSignal.STATIC
            else -> FrameSignal.USABLE
        }
        previousFrameHash = hash
        return signal
    }
}

internal fun String.normalizeOcrText(): String =
    Normalizer.normalize(this, Normalizer.Form.NFKC).replace(Regex("\\s+"), " ").trim()

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { continuation.resume(it) }
    addOnFailureListener { continuation.resumeWithException(it) }
    addOnCanceledListener { continuation.cancel() }
}

private const val BLACK_CHANNEL_LIMIT = 12
private const val BLACK_FRAME_RATIO = 0.98
