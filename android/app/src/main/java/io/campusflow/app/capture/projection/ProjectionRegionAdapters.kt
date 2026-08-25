package io.campusflow.app.capture.projection

import android.graphics.Bitmap
import kotlin.math.roundToInt

fun campusProjectionRegionAdapterRegistry() = ProjectionRegionAdapterRegistry(
    listOf(
        versionedRegion("com.tencent.mm", "8.0.60"),
        versionedRegion("com.tencent.mobileqq", "fixture-version-1"),
        versionedRegion(
            packageName = "com.alibaba.android.rimet",
            appVersion = "8.3.0",
            topRatio = DINGTALK_83_TOP_RATIO,
            bottomRatio = DINGTALK_83_BOTTOM_RATIO,
        ),
    ),
)

private fun versionedRegion(
    packageName: String,
    appVersion: String,
    topRatio: Float = 0.12f,
    bottomRatio: Float = 0.82f,
) = VersionedProjectionRegionAdapter(
    packageName = packageName,
    supportedVersions = setOf(appVersion),
    cropper = RelativeProjectionRegionAdapter(
        leftRatio = 0.0f,
        topRatio = topRatio,
        rightRatio = 1.0f,
        bottomRatio = bottomRatio,
    ),
)

internal data class ProjectionCropBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

internal fun dingTalk83CropBounds(width: Int, height: Int): ProjectionCropBounds =
    relativeCropBounds(
        width = width,
        height = height,
        leftRatio = 0.0f,
        topRatio = DINGTALK_83_TOP_RATIO,
        rightRatio = 1.0f,
        bottomRatio = DINGTALK_83_BOTTOM_RATIO,
    )

private class RelativeProjectionRegionAdapter(
    private val leftRatio: Float,
    private val topRatio: Float,
    private val rightRatio: Float,
    private val bottomRatio: Float,
) : ProjectionRegionAdapter {
    override fun crop(frame: Bitmap): Bitmap? {
        if (frame.width < 2 || frame.height < 2) return null
        val bounds = relativeCropBounds(
            width = frame.width,
            height = frame.height,
            leftRatio = leftRatio,
            topRatio = topRatio,
            rightRatio = rightRatio,
            bottomRatio = bottomRatio,
        )
        return Bitmap.createBitmap(
            frame,
            bounds.left,
            bounds.top,
            bounds.right - bounds.left,
            bounds.bottom - bounds.top,
        )
    }
}

private fun relativeCropBounds(
    width: Int,
    height: Int,
    leftRatio: Float,
    topRatio: Float,
    rightRatio: Float,
    bottomRatio: Float,
): ProjectionCropBounds {
    require(width >= 2 && height >= 2)
    val left = (width * leftRatio).roundToInt().coerceIn(0, width - 1)
    val top = (height * topRatio).roundToInt().coerceIn(0, height - 1)
    val right = (width * rightRatio).roundToInt().coerceIn(left + 1, width)
    val bottom = (height * bottomRatio).roundToInt().coerceIn(top + 1, height)
    return ProjectionCropBounds(left, top, right, bottom)
}

private const val DINGTALK_83_REFERENCE_HEIGHT = 2712f
private const val DINGTALK_83_TOP_RATIO = 248f / DINGTALK_83_REFERENCE_HEIGHT
private const val DINGTALK_83_BOTTOM_RATIO = 2340f / DINGTALK_83_REFERENCE_HEIGHT
