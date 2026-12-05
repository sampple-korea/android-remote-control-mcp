package com.danielealbano.androidremotecontrolmcp.services.screencapture

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.util.Log
import com.danielealbano.androidremotecontrolmcp.data.model.ScreenshotData
import com.danielealbano.androidremotecontrolmcp.mcp.McpToolException
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityServiceProvider
import com.danielealbano.androidremotecontrolmcp.services.accessibility.McpAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Production implementation of [ScreenCaptureProvider].
 *
 * Capture order:
 * 1. Root path ([RootScreenCapture]) when a working `su` is present — `screencap` asks
 *    SurfaceFlinger for the display directly, so captures are not subject to the accessibility
 *    API's 334 ms pacing, its callback timeouts, or the accessibility service being connected.
 * 2. AccessibilityService.takeScreenshot() — the fallback for non-rooted devices. This does NOT
 *    require user consent or additional permissions beyond the accessibility service being
 *    enabled with canTakeScreenshot="true".
 *
 * This class is Hilt-injectable and stateless.
 */
class ScreenCaptureProviderImpl
    @Inject
    constructor(
        private val screenshotEncoder: ScreenshotEncoder,
        private val apiLevelProvider: ApiLevelProvider,
        private val accessibilityServiceProvider: AccessibilityServiceProvider,
        private val rootScreenCapture: RootScreenCapture,
    ) : ScreenCaptureProvider {
        private sealed class RawCapture {
            data class Captured(
                val bitmap: Bitmap,
            ) : RawCapture()

            data class Failed(
                val error: McpToolException,
            ) : RawCapture()
        }

        private sealed class ServiceValidation {
            data class Valid(
                val service: McpAccessibilityService,
            ) : ServiceValidation()

            data class Invalid(
                val error: McpToolException,
            ) : ServiceValidation()
        }

        @Suppress("ReturnCount")
        override suspend fun captureScreenshot(
            quality: Int,
            maxWidth: Int?,
            maxHeight: Int?,
        ): Result<ScreenshotData> {
            val bitmap =
                when (val raw = captureRawFrame()) {
                    is RawCapture.Captured -> raw.bitmap
                    is RawCapture.Failed -> return Result.failure(raw.error)
                }

            var resizedBitmap: Bitmap? = null
            return try {
                resizedBitmap = screenshotEncoder.resizeBitmapProportional(bitmap, maxWidth, maxHeight)
                val screenshotData = screenshotEncoder.bitmapToScreenshotData(resizedBitmap, quality)
                Result.success(screenshotData)
            } finally {
                // resizeBitmapProportional returns the SAME bitmap if no resize needed,
                // or a NEW bitmap if resized. Recycle the resized one first (if different),
                // then always recycle the original.
                if (resizedBitmap != null && resizedBitmap !== bitmap) {
                    resizedBitmap.recycle()
                }
                bitmap.recycle()
            }
        }

        @SuppressLint("NewApi")
        @Suppress("ReturnCount", "TooGenericExceptionCaught")
        override suspend fun captureScreenshotBitmap(
            maxWidth: Int?,
            maxHeight: Int?,
        ): Result<Bitmap> {
            val bitmap =
                when (val raw = captureRawFrame()) {
                    is RawCapture.Captured -> raw.bitmap
                    is RawCapture.Failed -> return Result.failure(raw.error)
                }

            return try {
                val resizedBitmap = screenshotEncoder.resizeBitmapProportional(bitmap, maxWidth, maxHeight)
                // If resize produced a new bitmap, recycle the original
                if (resizedBitmap !== bitmap) {
                    bitmap.recycle()
                }
                Result.success(resizedBitmap)
            } catch (e: Exception) {
                // Ensure original bitmap is recycled even if resize throws
                bitmap.recycle()
                Log.e(TAG, "Screenshot resize failed", e)
                Result.failure(
                    McpToolException.ActionFailed("Screenshot resize failed"),
                )
            }
        }

        /**
         * Root capture first; the accessibility validation/capture runs only when the root
         * path delivered nothing, so its error messages stay the ones callers see on failure.
         */
        @Suppress("ReturnCount")
        override suspend fun captureRawBitmap(): Result<Bitmap> =
            when (val raw = captureRawFrame()) {
                is RawCapture.Captured -> Result.success(raw.bitmap)
                is RawCapture.Failed -> Result.failure(raw.error)
            }

        private suspend fun captureRawFrame(): RawCapture {
            val indicatorService =
                McpAccessibilityService.instance?.takeIf { it.isToolCallIndicatorActive() } ?: return captureFrame()
            var indicatorHidden = false
            try {
                withContext(Dispatchers.Main.immediate) {
                    indicatorHidden = indicatorService.temporarilyHideToolCallIndicator()
                }
                // Allow the hidden view to reach the compositor; this is best-effort, not a frame fence.
                if (indicatorHidden) delay(INDICATOR_HIDE_FRAME_WAIT_MS)
                return captureFrame()
            } finally {
                if (indicatorHidden) {
                    withContext(NonCancellable + Dispatchers.Main.immediate) {
                        indicatorService.restoreToolCallIndicator()
                    }
                }
            }
        }

        private suspend fun captureFrame(): RawCapture {
            rootScreenCapture.captureBitmap()?.let { return RawCapture.Captured(it) }

            val validation = validateService()
            return when (validation) {
                is ServiceValidation.Invalid -> {
                    RawCapture.Failed(validation.error)
                }

                is ServiceValidation.Valid -> {
                    validation.service.takeScreenshotBitmap()?.let { RawCapture.Captured(it) }
                        ?: RawCapture.Failed(McpToolException.ActionFailed("Screenshot capture failed or timed out"))
                }
            }
        }

        @Suppress("ReturnCount")
        private fun validateService(): ServiceValidation {
            if (apiLevelProvider.getSdkInt() < API_LEVEL_R) {
                return ServiceValidation.Invalid(
                    McpToolException.PermissionDenied(
                        "Screenshot capture requires Android 11 (API 30) or higher",
                    ),
                )
            }
            if (!accessibilityServiceProvider.isReady()) {
                return ServiceValidation.Invalid(
                    McpToolException.PermissionDenied(
                        "Accessibility service not enabled. Please enable it in Android Settings.",
                    ),
                )
            }
            val service =
                accessibilityServiceProvider.getContext() as? McpAccessibilityService
                    ?: return ServiceValidation.Invalid(
                        McpToolException.PermissionDenied(
                            "Accessibility service not enabled. Please enable it in Android Settings.",
                        ),
                    )
            if (!service.canTakeScreenshot()) {
                return ServiceValidation.Invalid(
                    McpToolException.PermissionDenied(
                        "Screenshot capability not available on this device",
                    ),
                )
            }
            return ServiceValidation.Valid(service)
        }

        @Suppress("ReturnCount")
        override fun isScreenCaptureAvailable(): Boolean {
            // A su binary makes capture available through the root path even when the
            // accessibility service is down; the actual root probe runs at capture time.
            if (rootScreenCapture.hasSuBinary()) return true
            if (!accessibilityServiceProvider.isReady()) return false
            val service = accessibilityServiceProvider.getContext() as? McpAccessibilityService ?: return false
            return apiLevelProvider.getSdkInt() >= API_LEVEL_R && service.canTakeScreenshot()
        }

        companion object {
            private const val TAG = "MCP:ScreenCapture"
            private const val INDICATOR_HIDE_FRAME_WAIT_MS = 34L

            /** Android 11 (API 30) — minimum for AccessibilityService.takeScreenshot(). */
            private const val API_LEVEL_R = 30
        }
    }
