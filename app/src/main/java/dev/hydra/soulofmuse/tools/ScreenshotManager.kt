package dev.hydra.soulofmuse.tools

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.view.Display
import dev.hydra.soulofmuse.safety.SafetyRuntime
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * RAM-only screenshot capture via `AccessibilityService.takeScreenshot()`
 * (Android 11+ / API 30+).
 *
 * Guarantees:
 * - Never writes screenshots to disk.
 * - Downscales to max width 720 px and steps JPEG quality down to cap output
 *   at <= 384 KB.
 * - Zeroes the encoded byte buffer after Base64 encoding.
 * - Respects `FLAG_SECURE` windows (never attempts bypass).
 * - Checks blocked apps across visible windows before and after capture.
 */
object ScreenshotManager {
    private const val MAX_WIDTH_PX = 720
    private const val MAX_BYTES = 384 * 1024
    private val executor = Executors.newSingleThreadExecutor()

    suspend fun capture(
        service: AccessibilityService,
        visiblePackagesProvider: () -> List<String>,
    ): ScreenshotResult {
        val preBlocked = SafetyRuntime.blockedApps.value.findBlockedVisibleWindow(visiblePackagesProvider())
        if (preBlocked != null) {
            return ScreenshotResult(
                ok = false,
                errorCode = "BLOCKED_APP_VISIBLE",
                errorMessage = "Refused screenshot: blocked app '$preBlocked' is visible.",
            )
        }

        return suspendCancellableCoroutine { cont ->
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                executor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        val buffer = screenshot.hardwareBuffer
                        var hwBitmap: Bitmap? = null
                        var swBitmap: Bitmap? = null
                        var scaled: Bitmap? = null
                        var encodedBytes: ByteArray? = null
                        try {
                            // Re-check multi-window blocked app right after capture (TOCTOU defence).
                            val postBlocked = SafetyRuntime.blockedApps.value
                                .findBlockedVisibleWindow(visiblePackagesProvider())
                            if (postBlocked != null) {
                                cont.resume(
                                    ScreenshotResult(
                                        ok = false,
                                        errorCode = "BLOCKED_APP_VISIBLE",
                                        errorMessage = "Discarded screenshot: blocked app '$postBlocked' appeared.",
                                    ),
                                )
                                return
                            }

                            hwBitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                            if (hwBitmap == null) {
                                cont.resume(
                                    ScreenshotResult(
                                        ok = false,
                                        errorCode = "SECURE_WINDOW_OR_FAILED",
                                        errorMessage = "Screenshot bitmap unavailable (possibly FLAG_SECURE).",
                                    ),
                                )
                                return
                            }
                            val origW = hwBitmap.width
                            val origH = hwBitmap.height
                            val localSw = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                            swBitmap = localSw
                            val outBitmap = if (origW > MAX_WIDTH_PX) {
                                val targetH = ((origH.toLong() * MAX_WIDTH_PX) / origW).toInt().coerceAtLeast(1)
                                Bitmap.createScaledBitmap(localSw, MAX_WIDTH_PX, targetH, true)
                            } else {
                                localSw
                            }
                            scaled = outBitmap

                            val out = ByteArrayOutputStream()
                            var quality = 65
                            while (quality >= 25) {
                                out.reset()
                                outBitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                                if (out.size() <= MAX_BYTES) break
                                quality -= 15
                            }
                            encodedBytes = out.toByteArray()
                            if (encodedBytes.size > MAX_BYTES) {
                                cont.resume(
                                    ScreenshotResult(
                                        ok = false,
                                        errorCode = "SCREENSHOT_TOO_LARGE",
                                        errorMessage = "Compressed screenshot exceeded ${MAX_BYTES}B cap.",
                                    ),
                                )
                                return
                            }
                            val b64 = Base64.getEncoder().encodeToString(encodedBytes)
                            cont.resume(
                                ScreenshotResult(
                                    ok = true,
                                    mimeType = "image/jpeg",
                                    base64Data = b64,
                                    width = outBitmap.width,
                                    height = outBitmap.height,
                                    originalWidth = origW,
                                    originalHeight = origH,
                                    byteSize = encodedBytes.size,
                                ),
                            )
                        } catch (ex: Throwable) {
                            cont.resume(
                                ScreenshotResult(
                                    ok = false,
                                    errorCode = "SCREENSHOT_FAILED",
                                    errorMessage = ex.message ?: "Screenshot failed.",
                                ),
                            )
                        } finally {
                            encodedBytes?.fill(0)
                            if (scaled != null && scaled !== swBitmap) scaled.recycle()
                            swBitmap?.recycle()
                            hwBitmap?.recycle()
                            buffer.close()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        cont.resume(
                            ScreenshotResult(
                                ok = false,
                                errorCode = "SCREENSHOT_ERROR_$errorCode",
                                errorMessage = "AccessibilityService.takeScreenshot failed (code=$errorCode; respect FLAG_SECURE).",
                            ),
                        )
                    }
                },
            )
        }
    }
}
