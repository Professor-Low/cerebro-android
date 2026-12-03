package life.cerebro.android.app

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import android.util.Base64
import kotlinx.serialization.Serializable
import life.cerebro.android.core.ContractJson
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

/** Non-secret half of a pairing, readable without an unlock prompt (Settings, launch routing). */
@Serializable
data class PairingRecord(
    val serverUrl: String,
    val serverName: String,
    val deviceId: String,
    val deviceName: String,
    /** Epoch milliseconds. */
    val pairedAt: Long,
    /** When true the credential is sealed with a Keystore key that needs the screen lock or a strong biometric. */
    val requiresDeviceOwnerAuth: Boolean,
)

sealed class CredentialError(message: String) : Exception(message) {
    /** The prompt hasn't been passed recently enough for the Keystore to release the key. */
    class AuthenticationRequired : CredentialError("authentication required")
    /** The screen lock was removed (or reset), which destroys auth-bound Keystore keys for good. */
    class KeyInvalidated : CredentialError("key permanently invalidated")
    class Corrupt : CredentialError("corrupt item")
}

/**
 * The pairing in app-private SharedPreferences, sealed by Android Keystore keys that never leave this device
 * (backup and device transfer are excluded in the manifest):
 *  - `record` (JSON [PairingRecord]) and an unprotected credential: AES-256-GCM, no user auth.
 *  - a protected credential: RSA-OAEP with an auth-bound private key. Sealing uses only the public key, so it
 *    needs no prompt (pairing never fails on a passcode); opening it needs the screen lock or a strong biometric
 *    within the last [AUTH_VALIDITY_SECONDS].
 */
class CredentialStore(context: Context, prefsName: String = "pairing", private val aliasPrefix: String = "life.cerebro.android.pairing") {
    private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    private val keyStore: KeyStore by lazy { KeyStore.getInstance(KEYSTORE).apply { load(null) } }
    private val aesAlias get() = "$aliasPrefix.aes"
    private val rsaAlias get() = "$aliasPrefix.rsa"

    fun loadRecord(): PairingRecord? {
        val sealed = prefs.getString(RECORD, null) ?: return null
        return try {
            ContractJson.decodeFromString(PairingRecord.serializer(), openAes(sealed))
        } catch (e: Exception) {
            throw CredentialError.Corrupt()
        }
    }

    val hasProtectedCredential: Boolean get() = prefs.getString(MODE, null) == MODE_PROTECTED

    fun save(record: PairingRecord, credential: String) {
        val json = ContractJson.encodeToString(PairingRecord.serializer(), record)
        val sealedCredential: String
        val mode: String
        if (record.requiresDeviceOwnerAuth) {
            sealedCredential = sealRsa(credential)
            mode = MODE_PROTECTED
        } else {
            sealedCredential = sealAes(credential)
            mode = MODE_PLAIN
            if (keyStore.containsAlias(rsaAlias)) keyStore.deleteEntry(rsaAlias)
        }
        prefs.edit().putString(RECORD, sealAes(json)).putString(CREDENTIAL, sealedCredential).putString(MODE, mode).commit()
    }

    /** Throws [CredentialError.AuthenticationRequired] for a protected credential without a recent unlock. */
    fun loadCredential(): String {
        val sealed = prefs.getString(CREDENTIAL, null) ?: throw CredentialError.Corrupt()
        return try {
            if (hasProtectedCredential) openRsa(sealed) else openAes(sealed)
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw CredentialError.KeyInvalidated()
        } catch (e: UserNotAuthenticatedException) {
            throw CredentialError.AuthenticationRequired()
        } catch (e: CredentialError) {
            throw e
        } catch (e: Exception) {
            // Some Keymaster versions wrap the two exceptions above.
            when (e.cause) {
                is KeyPermanentlyInvalidatedException -> throw CredentialError.KeyInvalidated()
                is UserNotAuthenticatedException -> throw CredentialError.AuthenticationRequired()
                else -> throw CredentialError.Corrupt()
            }
        }
    }

    fun wipe() {
        prefs.edit().clear().commit()
        listOf(aesAlias, rsaAlias).forEach { runCatching { if (keyStore.containsAlias(it)) keyStore.deleteEntry(it) } }
    }

    // ---- AES-GCM (no user auth)

    private fun aesKey(): SecretKey {
        (keyStore.getKey(aesAlias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(aesAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun sealAes(plain: String): String {
        val cipher = Cipher.getInstance(AES_MODE)
        cipher.init(Cipher.ENCRYPT_MODE, aesKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return "a1." + b64(iv) + "." + b64(ct)
    }

    private fun openAes(sealed: String): String {
        val parts = sealed.split('.')
        if (parts.size != 3 || parts[0] != "a1") throw CredentialError.Corrupt()
        val key = keyStore.getKey(aesAlias, null) as? SecretKey ?: throw CredentialError.Corrupt()
        val cipher = Cipher.getInstance(AES_MODE)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, unb64(parts[1])))
        return String(cipher.doFinal(unb64(parts[2])), Charsets.UTF_8)
    }

    // ---- RSA-OAEP (auth-bound private key)

    private fun sealRsa(plain: String): String {
        // A fresh key pair on every protected save, so a key invalidated by an earlier lock-screen change is replaced.
        if (keyStore.containsAlias(rsaAlias)) keyStore.deleteEntry(rsaAlias)
        val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(rsaAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(2048)
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
            .setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            spec.setUserAuthenticationParameters(
                AUTH_VALIDITY_SECONDS,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
            )
        } else {
            @Suppress("DEPRECATION")
            spec.setUserAuthenticationValidityDurationSeconds(AUTH_VALIDITY_SECONDS)
        }
        val pair = gen.apply { initialize(spec.build()) }.generateKeyPair()
        // Encrypt in software with the public half: Keystore public-key operations would still ask for auth.
        val publicKey = KeyFactory.getInstance(pair.public.algorithm).generatePublic(X509EncodedKeySpec(pair.public.encoded))
        val cipher = Cipher.getInstance(RSA_MODE)
        cipher.init(Cipher.ENCRYPT_MODE, publicKey, OAEP)
        return "r1." + b64(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    private fun openRsa(sealed: String): String {
        if (!sealed.startsWith("r1.")) throw CredentialError.Corrupt()
        val key = keyStore.getKey(rsaAlias, null) as? PrivateKey ?: throw CredentialError.KeyInvalidated()
        val cipher = Cipher.getInstance(RSA_MODE)
        cipher.init(Cipher.DECRYPT_MODE, key, OAEP)
        return String(cipher.doFinal(unb64(sealed.removePrefix("r1."))), Charsets.UTF_8)
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)
    private fun unb64(s: String): ByteArray = Base64.decode(s, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)

    companion object {
        const val AUTH_VALIDITY_SECONDS = 30
        private const val KEYSTORE = "AndroidKeyStore"
        private const val AES_MODE = "AES/GCM/NoPadding"
        private const val RSA_MODE = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
        private val OAEP = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
        private const val RECORD = "record"
        private const val CREDENTIAL = "credential"
        private const val MODE = "credential_mode"
        private const val MODE_PLAIN = "plain"
        private const val MODE_PROTECTED = "protected"
    }
}
