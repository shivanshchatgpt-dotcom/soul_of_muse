package dev.hydra.soulofmuse.tools

import dev.hydra.soulofmuse.accessibility.ActionResult
import dev.hydra.soulofmuse.accessibility.AppLaunchEntry
import dev.hydra.soulofmuse.model.UiTreeSnapshot

data class NotificationEntry(
    val packageName: String,
    val title: String,
    val text: String,
    val postedAtEpochMs: Long,
)

data class ScreenshotResult(
    val ok: Boolean,
    val errorCode: String = "",
    val errorMessage: String = "",
    val mimeType: String = "image/jpeg",
    val base64Data: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val originalWidth: Int = 0,
    val originalHeight: Int = 0,
    val byteSize: Int = 0,
)

/**
 * Platform abstraction allowing [ToolDispatcher] to run all 14 MCP tools on
 * Android via [AndroidDeviceBridge] and deterministically under JVM unit tests.
 */
interface DeviceBridge {
    fun readUiTree(): UiTreeSnapshot?
    suspend fun takeScreenshot(): ScreenshotResult
    suspend fun tap(x: Float, y: Float): ActionResult
    suspend fun longPress(x: Float, y: Float, durationMs: Long): ActionResult
    suspend fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long): ActionResult
    suspend fun scroll(direction: String): ActionResult
    suspend fun typeText(text: String, targetHint: String?): ActionResult
    suspend fun key(keyName: String): ActionResult
    suspend fun openApp(packageName: String): ActionResult
    fun listApps(): List<AppLaunchEntry>
    fun readNotifications(): List<NotificationEntry>
    fun readClipboard(): String?
    fun connectionStateName(): String
    fun triggerKill(source: String)
}
