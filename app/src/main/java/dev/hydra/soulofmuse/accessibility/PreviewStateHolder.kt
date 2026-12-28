package dev.hydra.soulofmuse.accessibility

import dev.hydra.soulofmuse.model.UiTreeSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-memory state holder for Phase 1 offline UI tree preview.
 *
 * Nothing here is ever written to disk or sent over a network. Reading starts
 * strictly OFF every time the app process starts.
 */
object PreviewStateHolder {
    private val _isServiceConnected = MutableStateFlow(false)
    val isServiceConnected: StateFlow<Boolean> = _isServiceConnected.asStateFlow()

    private val _isPreviewEnabled = MutableStateFlow(false)
    val isPreviewEnabled: StateFlow<Boolean> = _isPreviewEnabled.asStateFlow()

    private val _latestSnapshot = MutableStateFlow<UiTreeSnapshot?>(null)
    val latestSnapshot: StateFlow<UiTreeSnapshot?> = _latestSnapshot.asStateFlow()

    private val _statusMessage = MutableStateFlow("OFF — nothing is being read.")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    @Volatile
    private var serviceActions: ServiceActions? = null

    interface ServiceActions {
        fun onPreviewToggled(enabled: Boolean)
        fun onRefreshRequested()
    }

    fun attachService(actions: ServiceActions) {
        serviceActions = actions
        _isServiceConnected.value = true
        if (!_isPreviewEnabled.value) {
            _statusMessage.value = "Ready (OFF). Toggle preview ON to inspect the UI tree locally."
        }
    }

    fun detachService() {
        serviceActions = null
        _isServiceConnected.value = false
        _isPreviewEnabled.value = false
        _latestSnapshot.value = null
        _statusMessage.value = "Accessibility service disconnected."
    }

    fun setPreviewEnabled(enabled: Boolean) {
        if (!_isServiceConnected.value && enabled) {
            _statusMessage.value = "Turn on Accessibility first in step 1."
            return
        }
        _isPreviewEnabled.value = enabled
        if (enabled) {
            _statusMessage.value = "Local preview ON (offline). Switch apps to inspect their UI tree."
        } else {
            _latestSnapshot.value = null
            _statusMessage.value = "Stopped — screen reading is OFF and memory preview cleared."
        }
        serviceActions?.onPreviewToggled(enabled)
    }

    fun stopImmediately() {
        setPreviewEnabled(false)
    }

    fun refreshSnapshotNow() {
        val actions = serviceActions
        if (actions == null) {
            _statusMessage.value = "Turn on Accessibility first in step 1."
            return
        }
        actions.onRefreshRequested()
    }

    fun publishSnapshot(snapshot: UiTreeSnapshot) {
        _latestSnapshot.value = snapshot
        _statusMessage.value = buildString {
            append("Captured ")
            append(snapshot.totalNodes)
            append(" nodes from ")
            append(snapshot.activePackageName.ifBlank { "current screen" })
            if (snapshot.redactedCount > 0) {
                append(" (")
                append(snapshot.redactedCount)
                append(" secret field(s) redacted)")
            }
        }
    }
}
