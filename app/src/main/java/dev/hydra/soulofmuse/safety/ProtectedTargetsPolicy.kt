package dev.hydra.soulofmuse.safety

/**
 * Immutable guard preventing the agent from ever clicking, typing, scrolling,
 * or swiping inside Soul of Muse itself, system installers, permission
 * grant controllers, or security/accessibility settings screens.
 */
object ProtectedTargetsPolicy {
    const val OWN_PACKAGE = "dev.hydra.soulofmuse"

    private val installerPackages = setOf(
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.samsung.android.packageinstaller",
        "com.miui.packageinstaller",
        "com.oplus.packageinstaller",
        "com.android.vending",
    )

    private val permissionControllerPackages = setOf(
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
    )

    private val settingsPackages = setOf(
        "com.android.settings",
        "com.samsung.android.settings",
        "com.miui.securitycenter",
        "com.coloros.safecenter",
        "com.oplus.safecenter",
        "com.vivo.permissionmanager",
    )

    private val protectedSettingsHints = listOf(
        "accessibility",
        "device admin",
        "device administrators",
        "install unknown apps",
        "restricted settings",
        "security & privacy",
        "screen lock",
        "fingerprint",
        "biometric",
        "uninstall",
        "force stop",
        "soul of muse",
        "developer options",
        "usb debugging",
        "vpn",
        "certificates",
    )

    fun isOwnApp(packageName: String?): Boolean =
        packageName?.trim()?.equals(OWN_PACKAGE, ignoreCase = true) == true

    fun isInstallerApp(packageName: String?): Boolean =
        packageName?.trim()?.lowercase() in installerPackages

    fun isPermissionController(packageName: String?): Boolean =
        packageName?.trim()?.lowercase() in permissionControllerPackages

    fun isSettingsApp(packageName: String?): Boolean =
        packageName?.trim()?.lowercase() in settingsPackages

    fun isSecuritySettingsScreen(
        packageName: String?,
        visibleTexts: Collection<String>,
    ): Boolean {
        if (isPermissionController(packageName)) return true
        if (!isSettingsApp(packageName)) return false
        return visibleTexts.any { text ->
            val lower = text.lowercase()
            protectedSettingsHints.any { hint -> lower.contains(hint) }
        }
    }

    /**
     * Returns a human-readable block reason if the agent MUST NEVER act on
     * this target, or `null` if the immutable target guard allows proceeding
     * to normal approval/mode checks.
     */
    fun checkImmutableActionBlock(
        activePackage: String?,
        visibleWindowPackages: Collection<String>,
        visibleTexts: Collection<String> = emptyList(),
    ): String? {
        if (isOwnApp(activePackage) || visibleWindowPackages.any { isOwnApp(it) }) {
            return "Blocked: agent cannot act on Soul of Muse's own UI or approval dialogs."
        }
        if (isInstallerApp(activePackage) && !activePackage.equals("com.android.vending", ignoreCase = true)) {
            return "Blocked: agent cannot click inside system package installer."
        }
        if (isPermissionController(activePackage)) {
            return "Blocked: agent cannot grant or modify system permissions."
        }
        if (isSecuritySettingsScreen(activePackage, visibleTexts)) {
            return "Blocked: agent cannot modify security, accessibility, or device-admin settings."
        }
        return null
    }
}
