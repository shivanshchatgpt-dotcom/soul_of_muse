package dev.hydra.soulofmuse.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import dev.hydra.soulofmuse.model.UiBounds
import dev.hydra.soulofmuse.model.UiNodeSnapshot
import dev.hydra.soulofmuse.model.UiTreeSnapshot

/**
 * Converts live Android [AccessibilityNodeInfo] trees into pure Kotlin
 * [UiTreeSnapshot] instances while respecting traversal limits and recycling
 * rules on Android 11-12.
 */
object AccessibilityNodeMapper {
    fun captureSnapshot(
        service: AccessibilityService,
        limits: UiTreeLimits = UiTreeLimits(),
    ): UiTreeSnapshot {
        val windowPackages = LinkedHashSet<String>()
        var windowsInspected = 0

        val interactiveWindows = try {
            service.windows
        } catch (_: SecurityException) {
            emptyList()
        }

        for (window in interactiveWindows) {
            windowsInspected++
            val winRoot = try {
                window.root
            } catch (_: RuntimeException) {
                null
            }
            if (winRoot != null) {
                try {
                    val pkg = winRoot.packageName?.toString().orEmpty()
                    if (pkg.isNotBlank()) {
                        windowPackages.add(pkg)
                    }
                } finally {
                    recycleIfLegacy(winRoot)
                }
            }
        }

        val activeRoot = try {
            service.rootInActiveWindow
        } catch (_: RuntimeException) {
            null
        }

        val state = CaptureState()
        val rawTree = if (activeRoot != null) {
            try {
                val activePkg = activeRoot.packageName?.toString().orEmpty()
                if (activePkg.isNotBlank()) {
                    windowPackages.add(activePkg)
                }
                val mappedRoot = mapNode(activeRoot, depth = 0, state = state, limits = limits)
                UiTreeSnapshot(
                    capturedAtEpochMs = System.currentTimeMillis(),
                    activePackageName = activePkg,
                    windowPackages = windowPackages.toList(),
                    root = mappedRoot,
                    totalNodes = state.nodeCount,
                    redactedCount = 0,
                    truncated = state.truncated,
                    windowsInspected = windowsInspected,
                )
            } finally {
                recycleIfLegacy(activeRoot)
            }
        } else {
            UiTreeSnapshot(
                capturedAtEpochMs = System.currentTimeMillis(),
                activePackageName = windowPackages.firstOrNull().orEmpty(),
                windowPackages = windowPackages.toList(),
                root = null,
                totalNodes = 0,
                redactedCount = 0,
                truncated = false,
                windowsInspected = windowsInspected,
            )
        }

        return UiTreeSanitizer.sanitizeSnapshot(rawTree, limits)
    }

    private fun mapNode(
        node: AccessibilityNodeInfo,
        depth: Int,
        state: CaptureState,
        limits: UiTreeLimits,
    ): UiNodeSnapshot? {
        if (state.nodeCount >= limits.maxNodes || depth > limits.maxDepth) {
            state.truncated = true
            return null
        }
        state.nodeCount++

        val rect = Rect()
        node.getBoundsInScreen(rect)

        val children = mutableListOf<UiNodeSnapshot>()
        if (depth < limits.maxDepth) {
            val childCount = node.childCount
            for (i in 0 until childCount) {
                if (state.nodeCount >= limits.maxNodes) {
                    state.truncated = true
                    break
                }
                val child = node.getChild(i) ?: continue
                try {
                    mapNode(child, depth + 1, state, limits)?.let { children.add(it) }
                } finally {
                    recycleIfLegacy(child)
                }
            }
        } else if (node.childCount > 0) {
            state.truncated = true
        }

        return UiNodeSnapshot(
            className = node.className?.toString().orEmpty(),
            text = node.text?.toString(),
            contentDescription = node.contentDescription?.toString(),
            viewIdResourceName = node.viewIdResourceName,
            hintText = node.hintText?.toString(),
            bounds = UiBounds(rect.left, rect.top, rect.right, rect.bottom),
            isClickable = node.isClickable,
            isLongClickable = node.isLongClickable,
            isScrollable = node.isScrollable,
            isEditable = node.isEditable,
            isPassword = node.isPassword,
            isEnabled = node.isEnabled,
            isFocused = node.isFocused,
            isVisibleToUser = node.isVisibleToUser,
            inputType = node.inputType,
            children = children,
        )
    }

    private fun recycleIfLegacy(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            node.recycle()
        }
    }

    private class CaptureState(
        var nodeCount: Int = 0,
        var truncated: Boolean = false,
    )
}
