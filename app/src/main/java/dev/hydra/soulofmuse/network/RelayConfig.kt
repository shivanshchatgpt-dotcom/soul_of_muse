package dev.hydra.soulofmuse.network

import dev.hydra.soulofmuse.BuildConfig

/**
 * Replaceable blind relay endpoint configuration.
 *
 * The owner never enters an IP address or configures a server. Production APK
 * builds supply `SOUL_OF_MUSE_RELAY_URL` at build time (e.g., via Gradle
 * property). When unconfigured (`""`), the app stays strictly fail-closed and
 * displays `AGENT_UNREACHABLE`.
 */
object RelayConfig {
    val defaultRelayUrl: String
        get() = BuildConfig.DEFAULT_RELAY_URL.trim()

    fun isConfigured(url: String = defaultRelayUrl): Boolean = url.isNotBlank()

    /**
     * Validates that a relay URL uses `wss://` (TLS) with a non-empty host.
     * Cleartext `ws://` is rejected everywhere except explicit loopback tests.
     */
    fun isValidRelayUrl(
        url: String,
        allowInsecureLoopbackForTests: Boolean = false,
    ): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase()
        if (lower.startsWith("wss://")) {
            val rest = trimmed.removePrefix(trimmed.substring(0, 6))
            return rest.isNotBlank() && !rest.contains(' ')
        }
        if (allowInsecureLoopbackForTests &&
            (lower.startsWith("ws://127.0.0.1:") || lower.startsWith("ws://localhost:"))
        ) {
            return true
        }
        return false
    }

    fun buildPhoneSocketUrl(baseRelayUrl: String, mailboxId: String): String {
        val clean = baseRelayUrl.trim().trimEnd('/')
        return "$clean/v1/ws/$mailboxId/phone"
    }
}
