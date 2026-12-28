package dev.hydra.soulofmuse.util

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Forces device PIN / pattern / password or strong biometric authentication
 * before unblocking any banking, payment, UPI, authenticator, or password
 * manager app (owner decision #5).
 */
object BiometricUnblockHelper {

    private const val ALLOWED_AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

    fun canAuthenticate(activity: FragmentActivity): Boolean {
        val status = BiometricManager.from(activity).canAuthenticate(ALLOWED_AUTHENTICATORS)
        return status == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun authenticateToUnblock(
        activity: FragmentActivity,
        appLabel: String,
        onSuccess: () -> Unit,
        onFailure: (String) -> Unit,
    ) {
        if (!canAuthenticate(activity)) {
            // Fail closed: never allow unblocking a banking app without a device lock set.
            onFailure("Set a phone PIN, pattern, password, or fingerprint first. Unblock refused (fail-closed).")
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onFailure("Verification cancelled: $errString")
                }

                override fun onAuthenticationFailed() {
                    // System prompt stays open allowing retry.
                }
            },
        )

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unblock $appLabel?")
            .setSubtitle("Verify with PIN or biometric")
            .setDescription(
                "Unblocking this sensitive app lets your AI agent see and interact with it during active sessions.",
            )
            .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
            .build()

        prompt.authenticate(info)
    }
}
