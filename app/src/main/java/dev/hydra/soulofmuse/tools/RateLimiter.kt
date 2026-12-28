package dev.hydra.soulofmuse.tools

/**
 * Per-tool sliding-window rate limiter preventing runaway agents from
 * spamming screenshots, UI reads, or actions (Hard Rule 9 + battery honesty).
 */
class RateLimiter(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    data class Quota(val maxCalls: Int, val windowMs: Long)

    private val history = HashMap<String, ArrayDeque<Long>>()

    @Synchronized
    fun allow(toolName: String): Boolean {
        val quota = QUOTAS[toolName] ?: Quota(maxCalls = 20, windowMs = 60_000L)
        if (quota.maxCalls == Int.MAX_VALUE) return true

        val now = clockMs()
        val windowStart = now - quota.windowMs
        val q = history.getOrPut(toolName) { ArrayDeque() }
        while (q.isNotEmpty() && q.first() <= windowStart) {
            q.removeFirst()
        }
        if (q.size >= quota.maxCalls) return false
        q.addLast(now)
        return true
    }

    @Synchronized
    fun reset() {
        history.clear()
    }

    companion object {
        val QUOTAS: Map<String, Quota> = mapOf(
            "screen_shot" to Quota(maxCalls = 1, windowMs = 1_000L),      // max 1 fps
            "screen_read" to Quota(maxCalls = 30, windowMs = 60_000L),
            "tap" to Quota(maxCalls = 20, windowMs = 60_000L),
            "long_press" to Quota(maxCalls = 15, windowMs = 60_000L),
            "swipe" to Quota(maxCalls = 20, windowMs = 60_000L),
            "scroll" to Quota(maxCalls = 30, windowMs = 60_000L),
            "type_text" to Quota(maxCalls = 20, windowMs = 60_000L),
            "key" to Quota(maxCalls = 30, windowMs = 60_000L),
            "open_app" to Quota(maxCalls = 10, windowMs = 60_000L),
            "list_apps" to Quota(maxCalls = 10, windowMs = 60_000L),
            "notifications_read" to Quota(maxCalls = 10, windowMs = 60_000L),
            "clipboard_read" to Quota(maxCalls = 10, windowMs = 60_000L),
            "session_status" to Quota(maxCalls = Int.MAX_VALUE, windowMs = 1_000L),
            "kill" to Quota(maxCalls = Int.MAX_VALUE, windowMs = 1_000L),
        )
    }
}
