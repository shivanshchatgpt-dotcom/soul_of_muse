package dev.hydra.soulofmuse.safety

/**
 * Operating mode chosen by the owner for the current session only.
 *
 * Always starts at [OFF] on launch/reboot and resets back to [VIEW_ONLY] or
 * [OFF] whenever a session ends, disconnects, or is killed.
 */
enum class SessionMode {
    OFF,
    VIEW_ONLY,
    APPROVAL,
    TRUSTED,
}

/**
 * Snapshot of session-scoped safety preferences.
 *
 * Per-session relaxations (like `TRUSTED` mode or `clipboardOptIn`) are never
 * persisted across sessions.
 */
data class SessionPolicyState(
    val mode: SessionMode = SessionMode.OFF,
    val clipboardOptIn: Boolean = false,
    val killed: Boolean = false,
    val pairingEpoch: Long = 0L,
) {
    fun resetForSessionEnd(): SessionPolicyState = copy(
        mode = SessionMode.OFF,
        clipboardOptIn = false,
    )

    fun markKilled(): SessionPolicyState = copy(
        mode = SessionMode.OFF,
        clipboardOptIn = false,
        killed = true,
    )
}
