package dev.hydra.soulofmuse.model

/**
 * Pure Kotlin representation of a UI node bounds rectangle.
 */
data class UiBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    override fun toString(): String = "[$left,$top][$right,$bottom]"
}

/**
 * Pure Kotlin snapshot of a single accessibility node.
 *
 * Kept free of Android framework types so safety checks and formatters can be
 * thoroughly unit-tested on the JVM without an emulator.
 */
data class UiNodeSnapshot(
    val className: String,
    val text: String? = null,
    val contentDescription: String? = null,
    val viewIdResourceName: String? = null,
    val hintText: String? = null,
    val bounds: UiBounds = UiBounds(0, 0, 0, 0),
    val isClickable: Boolean = false,
    val isLongClickable: Boolean = false,
    val isScrollable: Boolean = false,
    val isEditable: Boolean = false,
    val isPassword: Boolean = false,
    val isEnabled: Boolean = true,
    val isFocused: Boolean = false,
    val isVisibleToUser: Boolean = true,
    val inputType: Int = 0,
    val wasRedacted: Boolean = false,
    val children: List<UiNodeSnapshot> = emptyList(),
)

/**
 * Pure Kotlin snapshot of the currently visible UI tree.
 *
 * `windowPackages` records every interactive window package currently visible
 * so Phase 2 can enforce multi-window fail-closed blocked-app rules.
 */
data class UiTreeSnapshot(
    val capturedAtEpochMs: Long,
    val activePackageName: String,
    val windowPackages: List<String>,
    val root: UiNodeSnapshot?,
    val totalNodes: Int,
    val redactedCount: Int,
    val truncated: Boolean,
    val windowsInspected: Int,
)
