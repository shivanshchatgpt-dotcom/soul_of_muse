package dev.hydra.soulofmuse.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * Hardware-backed Android Keystore EC P-256 identity key (Hard Rule 4).
 *
 * The private key never leaves TEE / StrongBox hardware and is never exported.
 * Re-pairing can keep the device key while revoking the old agent's pinned
 * public key and rotating the mailbox ID + pairing epoch.
 */
class AndroidKeystoreIdentity(
    private val alias: String = DEFAULT_ALIAS,
) : IdentityKeyPair {

    private fun ensureKeyEntry(): KeyStore.PrivateKeyEntry {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
        if (existing != null) return existing

        return try {
            generateKey(useStrongBox = true)
            ks.getEntry(alias, null) as KeyStore.PrivateKeyEntry
        } catch (_: StrongBoxUnavailableException) {
            generateKey(useStrongBox = false)
            ks.getEntry(alias, null) as KeyStore.PrivateKeyEntry
        }
    }

    private fun generateKey(useStrongBox: Boolean) {
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(false)
        if (useStrongBox) {
            builder.setIsStrongBoxBacked(true)
        }
        generator.initialize(builder.build())
        generator.generateKeyPair()
    }

    override fun publicKeyX509(): ByteArray = ensureKeyEntry().certificate.publicKey.encoded

    override fun sign(data: ByteArray): ByteArray {
        val privateKey: PrivateKey = ensureKeyEntry().privateKey
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(privateKey)
        signer.update(data)
        return signer.sign()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val DEFAULT_ALIAS = "soul_of_muse_device_identity_p256"
    }
}
