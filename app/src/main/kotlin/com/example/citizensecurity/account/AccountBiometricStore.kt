package com.example.citizensecurity.account

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.citizensecurity.domain.LocalAccount
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Stores one opt-in account identity per installation, encrypted with a per-use biometric key. */
internal class AccountBiometricStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        "account_biometric",
        Context.MODE_PRIVATE,
    )

    val isConfigured: Boolean
        get() = preferences.contains(BINDING)

    fun enrollmentCipher(): Cipher {
        val keyStore = keyStore()
        val key = keyStore.getKey(KEY_ALIAS, null) as? SecretKey ?: generateKey()
        return try {
            newCipher().apply { init(Cipher.ENCRYPT_MODE, key) }
        } catch (_: KeyPermanentlyInvalidatedException) {
            keyStore.deleteEntry(KEY_ALIAS)
            newCipher().apply { init(Cipher.ENCRYPT_MODE, generateKey()) }
        }
    }

    fun save(account: LocalAccount, authorizedCipher: Cipher): Boolean {
        val identity = "${account.id}\n${account.username}".toByteArray(Charsets.UTF_8)
        val encrypted = authorizedCipher.doFinal(identity)
        val binding = encode(authorizedCipher.iv) + "." + encode(encrypted)
        return preferences.edit().putString(BINDING, binding).commit()
    }

    fun prepareUnlock(): Unlock? {
        val binding = preferences.getString(BINDING, null) ?: return null
        val fields = binding.split('.', limit = 2)
        if (fields.size != 2) return null
        val key = keyStore().getKey(KEY_ALIAS, null) as? SecretKey ?: return null
        val cipher = newCipher().apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.decode(fields[0], Base64.NO_WRAP)))
        }
        val encrypted = Base64.decode(fields[1], Base64.NO_WRAP)
        return Unlock(cipher, encrypted)
    }

    fun clear(): Boolean = preferences.edit().remove(BINDING).commit()

    class Unlock(val cipher: Cipher, private val encrypted: ByteArray) {
        fun open(authorizedCipher: Cipher): LocalAccount {
            val (id, username) = authorizedCipher.doFinal(encrypted).toString(Charsets.UTF_8).split('\n', limit = 2)
            return LocalAccount(id, username)
        }
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun generateKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(spec.build())
        return generator.generateKey()
    }

    private fun newCipher(): Cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private companion object {
        const val KEY_ALIAS = "citizen_security_local_biometric"
        const val BINDING = "binding"
    }
}
