package org.botelle.minos.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keychain equivalent: secrets encrypted with a non-exportable Android
 * Keystore key, ciphertext at rest in SharedPreferences. Accounts mirror the
 * iOS Keychain accounts: "proxy-access-secret", "forgejo-pat", "github-pat".
 */
class TokenStore(context: Context) {

    private val prefs = context.getSharedPreferences("minos-tokens", Context.MODE_PRIVATE)

    companion object {
        const val PROXY_ACCESS_SECRET = "proxy-access-secret"
        const val FORGEJO_PAT = "forgejo-pat"
        const val GITHUB_PAT = "github-pat"

        private const val KEY_ALIAS = "org.botelle.minos.tokens"
        private const val GCM_TAG_BITS = 128
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    fun save(account: String, secret: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val sealed = cipher.iv + cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(account, Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
    }

    fun load(account: String): String? {
        val sealed = prefs.getString(account, null)
            ?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            // 12-byte GCM IV prefixes the ciphertext.
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(GCM_TAG_BITS, sealed, 0, 12))
            String(cipher.doFinal(sealed, 12, sealed.size - 12), Charsets.UTF_8)
        } catch (_: Exception) {
            null   // key rotated or data corrupted — treat as absent
        }
    }

    fun delete(account: String) {
        prefs.edit().remove(account).apply()
    }

    fun has(account: String): Boolean = load(account) != null
}
