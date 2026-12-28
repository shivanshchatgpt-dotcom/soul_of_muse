package dev.hydra.soulofmuse

import dev.hydra.soulofmuse.accessibility.PreviewStateHolder
import dev.hydra.soulofmuse.accessibility.UiTreeLimits
import dev.hydra.soulofmuse.accessibility.UiTreeSanitizer
import dev.hydra.soulofmuse.model.UiBounds
import dev.hydra.soulofmuse.model.UiNodeSnapshot
import dev.hydra.soulofmuse.model.UiTreeSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiTreeSanitizerTest {

    @Test
    fun redactsPasswordNodeTextAndMarksRedacted() {
        val snapshot = UiTreeSnapshot(
            capturedAtEpochMs = 1000L,
            activePackageName = "com.example.login",
            windowPackages = listOf("com.example.login"),
            root = UiNodeSnapshot(
                className = "android.widget.EditText",
                text = "super-secret-password",
                contentDescription = "super-secret-password",
                hintText = "Enter password",
                isEditable = true,
                isPassword = true,
            ),
            totalNodes = 1,
            redactedCount = 0,
            truncated = false,
            windowsInspected = 1,
        )

        val clean = UiTreeSanitizer.sanitizeSnapshot(snapshot)
        val root = clean.root!!
        assertEquals(UiTreeSanitizer.REDACTED_SECRET_PLACEHOLDER, root.text)
        assertEquals(UiTreeSanitizer.REDACTED_SECRET_PLACEHOLDER, root.contentDescription)
        assertTrue(root.wasRedacted)
        assertEquals(1, clean.redactedCount)

        val formatted = UiTreeSanitizer.formatTree(clean)
        assertFalse(formatted.contains("super-secret-password"))
        assertTrue(formatted.contains("secret"))
        assertTrue(formatted.contains(UiTreeSanitizer.REDACTED_SECRET_PLACEHOLDER))
    }

    @Test
    fun detectsAllPasswordInputTypeVariations() {
        val textPwd = UiTreeSanitizer.TYPE_CLASS_TEXT or UiTreeSanitizer.TYPE_TEXT_VARIATION_PASSWORD
        val textVisPwd = UiTreeSanitizer.TYPE_CLASS_TEXT or UiTreeSanitizer.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        val textWebPwd = UiTreeSanitizer.TYPE_CLASS_TEXT or UiTreeSanitizer.TYPE_TEXT_VARIATION_WEB_PASSWORD
        val numPwd = UiTreeSanitizer.TYPE_CLASS_NUMBER or UiTreeSanitizer.TYPE_NUMBER_VARIATION_PASSWORD
        val normalText = UiTreeSanitizer.TYPE_CLASS_TEXT

        assertTrue(UiTreeSanitizer.isPasswordInputType(textPwd))
        assertTrue(UiTreeSanitizer.isPasswordInputType(textVisPwd))
        assertTrue(UiTreeSanitizer.isPasswordInputType(textWebPwd))
        assertTrue(UiTreeSanitizer.isPasswordInputType(numPwd))
        assertFalse(UiTreeSanitizer.isPasswordInputType(normalText))
    }

    @Test
    fun redactsEditableOtpAndUpiPinHeuristicsWithoutFalsePositivesOnLabels() {
        val otpNode = UiNodeSnapshot(
            className = "android.widget.EditText",
            text = "482910",
            hintText = "Enter OTP",
            isEditable = true,
        )
        val upiPinNode = UiNodeSnapshot(
            className = "android.widget.EditText",
            text = "1234",
            viewIdResourceName = "com.example:id/upiPinInput",
            isEditable = true,
        )
        val normalHeadline = UiNodeSnapshot(
            className = "android.widget.TextView",
            text = "Pin this article for shopping opinion",
            viewIdResourceName = "com.example:id/pin_banner",
            isEditable = false,
        )
        val normalEdit = UiNodeSnapshot(
            className = "android.widget.EditText",
            text = "Hello world",
            hintText = "Search recipes",
            isEditable = true,
        )

        val snapshot = UiTreeSnapshot(
            capturedAtEpochMs = 1L,
            activePackageName = "com.example.app",
            windowPackages = listOf("com.example.app"),
            root = UiNodeSnapshot(
                className = "android.widget.LinearLayout",
                children = listOf(otpNode, upiPinNode, normalHeadline, normalEdit),
            ),
            totalNodes = 5,
            redactedCount = 0,
            truncated = false,
            windowsInspected = 1,
        )

        val clean = UiTreeSanitizer.sanitizeSnapshot(snapshot)
        val children = clean.root!!.children
        assertEquals(UiTreeSanitizer.REDACTED_SECRET_PLACEHOLDER, children[0].text)
        assertEquals(UiTreeSanitizer.REDACTED_SECRET_PLACEHOLDER, children[1].text)
        assertEquals("Pin this article for shopping opinion", children[2].text)
        assertEquals("Hello world", children[3].text)
        assertEquals(2, clean.redactedCount)
    }

    @Test
    fun enforcesMaxNodeAndDepthAndTextLengthCaps() {
        val deepChild = UiNodeSnapshot(
            className = "android.widget.TextView",
            text = "x".repeat(500),
            children = listOf(
                UiNodeSnapshot(
                    className = "android.widget.TextView",
                    text = "too-deep",
                ),
            ),
        )
        val snapshot = UiTreeSnapshot(
            capturedAtEpochMs = 1L,
            activePackageName = "com.example.deep",
            windowPackages = listOf("com.example.deep", "com.android.systemui"),
            root = UiNodeSnapshot(
                className = "android.widget.FrameLayout",
                children = listOf(
                    deepChild,
                    UiNodeSnapshot(className = "android.widget.Button", text = "extra"),
                ),
            ),
            totalNodes = 4,
            redactedCount = 0,
            truncated = false,
            windowsInspected = 2,
        )

        val clean = UiTreeSanitizer.sanitizeSnapshot(
            snapshot,
            limits = UiTreeLimits(maxDepth = 1, maxNodes = 2, maxTextLength = 10),
        )

        assertTrue(clean.truncated)
        assertEquals(2, clean.totalNodes)
        val firstChild = clean.root!!.children.single()
        assertEquals("xxxxxxxxxx…", firstChild.text)
        assertTrue(firstChild.children.isEmpty())

        val formatted = UiTreeSanitizer.formatTree(clean)
        assertTrue(formatted.contains("TRUNCATED"))
        assertTrue(formatted.contains("Windows (2): com.example.deep, com.android.systemui"))
    }

    @Test
    fun formatsBoundsFlagsAndMissingRootCleanly() {
        val emptySnapshot = UiTreeSnapshot(
            capturedAtEpochMs = 1L,
            activePackageName = "",
            windowPackages = emptyList(),
            root = null,
            totalNodes = 0,
            redactedCount = 0,
            truncated = false,
            windowsInspected = 0,
        )
        assertTrue(UiTreeSanitizer.formatTree(emptySnapshot).contains("No readable UI root"))

        val withButton = emptySnapshot.copy(
            activePackageName = "com.example.ui",
            windowPackages = listOf("com.example.ui"),
            windowsInspected = 1,
            totalNodes = 1,
            root = UiNodeSnapshot(
                className = "android.widget.Button",
                text = "Next\nStep",
                viewIdResourceName = "com.example.ui:id/btn_next",
                bounds = UiBounds(10, 20, 300, 120),
                isClickable = true,
            ),
        )
        val formatted = UiTreeSanitizer.formatTree(withButton)
        assertTrue(formatted.contains("Button [click] [10,20][300,120] text=\"Next\\nStep\" id=btn_next"))
    }

    @Test
    fun previewStateStartsOffAndStopClearsSnapshot() {
        PreviewStateHolder.detachService()
        assertFalse(PreviewStateHolder.isPreviewEnabled.value)
        assertNull(PreviewStateHolder.latestSnapshot.value)

        // Cannot turn preview ON while AccessibilityService is disconnected.
        PreviewStateHolder.setPreviewEnabled(true)
        assertFalse(PreviewStateHolder.isPreviewEnabled.value)

        var lastToggle: Boolean? = null
        PreviewStateHolder.attachService(object : PreviewStateHolder.ServiceActions {
            override fun onPreviewToggled(enabled: Boolean) {
                lastToggle = enabled
            }

            override fun onRefreshRequested() {}
        })
        assertFalse(PreviewStateHolder.isPreviewEnabled.value)

        PreviewStateHolder.setPreviewEnabled(true)
        assertTrue(PreviewStateHolder.isPreviewEnabled.value)
        assertEquals(true, lastToggle)

        PreviewStateHolder.publishSnapshot(
            UiTreeSnapshot(
                capturedAtEpochMs = 1L,
                activePackageName = "com.example.test",
                windowPackages = listOf("com.example.test"),
                root = null,
                totalNodes = 0,
                redactedCount = 0,
                truncated = false,
                windowsInspected = 1,
            ),
        )
        assertEquals("com.example.test", PreviewStateHolder.latestSnapshot.value?.activePackageName)

        PreviewStateHolder.stopImmediately()
        assertFalse(PreviewStateHolder.isPreviewEnabled.value)
        assertNull(PreviewStateHolder.latestSnapshot.value)
        assertEquals(false, lastToggle)

        PreviewStateHolder.detachService()
    }
}
