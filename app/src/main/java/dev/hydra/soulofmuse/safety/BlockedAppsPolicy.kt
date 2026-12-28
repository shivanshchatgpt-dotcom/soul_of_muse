package dev.hydra.soulofmuse.safety

/**
 * Default blocked apps and multi-window fail-closed check (Hard Rule 6).
 *
 * Blocked apps are:
 * - omitted from `list_apps`
 * - refused in `open_app`
 * - filtered out of `notifications_read`
 * - fail-closed across ALL visible windows (split-screen, PiP, bubbles)
 *
 * Unblocking any default-protected or banking/payment/auth/password-manager app
 * requires device PIN/biometric verification (`BiometricPrompt`) on the phone.
 */
class BlockedAppsPolicy(
    private val extraBlockedPackages: Set<String> = emptySet(),
    private val unblockedDefaultPackages: Set<String> = emptySet(),
) {
    val activeBlockedPackages: Set<String>
        get() = (DEFAULT_BLOCKED_PACKAGES - unblockedDefaultPackages) + extraBlockedPackages

    fun isBlocked(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase().orEmpty()
        if (pkg.isEmpty()) return false
        return activeBlockedPackages.any { it.equals(pkg, ignoreCase = true) }
    }

    /**
     * Multi-window fail-closed: if ANY visible window belongs to a blocked
     * package (active app, split-screen pane, PiP, floating bubble), return it
     * so screen read, screenshot, and actions are ALL refused.
     */
    fun findBlockedVisibleWindow(visibleWindowPackages: Collection<String>): String? {
        for (pkg in visibleWindowPackages) {
            if (isBlocked(pkg)) {
                return pkg
            }
        }
        return null
    }

    fun requiresBiometricToUnblock(packageName: String, appLabel: String = ""): Boolean {
        val pkg = packageName.trim().lowercase()
        if (pkg in DEFAULT_BLOCKED_PACKAGES) return true
        return looksSensitiveApp(pkg, appLabel)
    }

    fun looksSensitiveApp(packageName: String, appLabel: String = ""): Boolean {
        val combined = "${packageName.lowercase()} ${appLabel.lowercase()}"
        return SENSITIVE_APP_KEYWORDS.any { kw -> combined.contains(kw) }
    }

    fun withBlocked(packageName: String): BlockedAppsPolicy {
        val normalized = packageName.trim()
        if (normalized.isEmpty()) return this
        return BlockedAppsPolicy(
            extraBlockedPackages = extraBlockedPackages + normalized,
            unblockedDefaultPackages = unblockedDefaultPackages - normalized,
        )
    }

    /**
     * Removes a package from the active blocklist.
     *
     * Callers handling sensitive/banking apps MUST pass `biometricVerified = true`
     * only after a successful `BiometricPrompt` authentication callback.
     */
    fun withUnblocked(
        packageName: String,
        appLabel: String = "",
        biometricVerified: Boolean = false,
    ): Result<BlockedAppsPolicy> {
        val normalized = packageName.trim()
        if (requiresBiometricToUnblock(normalized, appLabel) && !biometricVerified) {
            return Result.failure(
                SecurityException(
                    "Device PIN or biometric verification is required to unblock $normalized.",
                ),
            )
        }
        val nextUnblocked = if (normalized in DEFAULT_BLOCKED_PACKAGES) {
            unblockedDefaultPackages + normalized
        } else {
            unblockedDefaultPackages
        }
        return Result.success(
            BlockedAppsPolicy(
                extraBlockedPackages = extraBlockedPackages - normalized,
                unblockedDefaultPackages = nextUnblocked,
            ),
        )
    }

    companion object {
        val SENSITIVE_APP_KEYWORDS = listOf(
            "bank",
            "upi",
            "bhim",
            "netbank",
            "yono",
            "imobile",
            "paytm",
            "phonepe",
            "gpay",
            "wallet",
            "razorpay",
            "password",
            "bitwarden",
            "1password",
            "keepass",
            "lastpass",
            "dashlane",
            "authenticator",
            "totp",
            "2fas",
            "authy",
        )

        /**
         * Curated starter blocklist covering Indian UPI/payments, major Indian
         * and global banks, password managers, and 2FA authenticators.
         */
        val DEFAULT_BLOCKED_PACKAGES: Set<String> = setOf(
            // Indian UPI & payments
            "com.google.android.apps.nbu.paisa.user", // Google Pay (India)
            "com.phonepe.app",                        // PhonePe
            "net.one97.paytm",                        // Paytm
            "in.org.npci.upiapp",                     // BHIM UPI
            "in.amazon.mShop.android.shopping",       // Amazon (contains Amazon Pay) — optional note below
            "com.dreamplug.androidapp",               // CRED
            "com.mobikwik_new",                       // MobiKwik
            "com.freecharge.android",                 // Freecharge
            "com.naviapp",                            // Navi UPI
            "com.whatsapp.w4b",                       // Wait: WhatsApp Business shouldn't be hard-blocked? Removed? See comment!
            // Major Indian banks
            "com.sbi.lotusintouch",                   // SBI YONO
            "com.sbi.SBIFreedomPlus",                 // SBI YONO Lite
            "com.snapwork.hdfc",                      // HDFC MobileBanking
            "com.hdfcbank.payzapp",                   // HDFC PayZapp
            "com.csam.icici.bank.imobile",            // ICICI iMobile Pay
            "com.axis.mobile",                        // Axis Mobile
            "com.msf.kbank.mobile",                   // Kotak Mobile Banking
            "com.Version1",                           // PNB ONE
            "com.bankofbaroda.mconnect",              // bob World
            "com.canarabank.mobility",                // Canara ai1
            "com.idfcfirstbank.optimus",              // IDFC FIRST Bank
            "com.indusind.indusmobile",               // IndusMobile
            // Global payments & banks
            "com.paypal.android.p2pmobile",           // PayPal
            "com.revolut.revolut",                    // Revolut
            "co.uk.getmondo",                         // Monzo
            "com.transferwise.android",               // Wise
            "com.chase.sig.android",                  // Chase
            "com.infonow.bofa",                       // Bank of America
            "com.citi.citimobile",                    // Citi Mobile
            // Password managers
            "com.x8bit.bitwarden",                    // Bitwarden
            "com.agilebits.onepassword",              // 1Password
            "com.kunzisoft.keepass.free",             // KeePassDX
            "keepass2android.keepass2android",        // KeePass2Android
            "com.lastpass.lpandroid",                 // LastPass
            "com.dashlane",                           // Dashlane
            "proton.android.pass",                    // Proton Pass
            "com.nordpass.android.app.password.manager", // NordPass
            // Authenticators
            "com.google.android.apps.authenticator2", // Google Authenticator
            "com.beemdevelopment.aegis",              // Aegis
            "com.authy.authy",                        // Authy
            "com.azure.authenticator",                // Microsoft Authenticator
            "com.twofasapp",                          // 2FAS Auth
            "org.fedorahosted.freeotp",               // FreeOTP
        ) - setOf(
            // Keep general shopping/messaging apps usable behind approval gates
            // instead of blanket-blocking Amazon or WhatsApp Business.
            "in.amazon.mShop.android.shopping",
            "com.whatsapp.w4b",
        )
    }
}
