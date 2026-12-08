package com.example.citizensecurity.account

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.example.citizensecurity.R
import com.example.citizensecurity.domain.LocalAccount
import javax.crypto.Cipher

internal class BiometricAuthManager(private val activity: FragmentActivity) {
    private val store = AccountBiometricStore(activity)
    private var pending: PendingAuthentication? = null
    private val prompt = BiometricPrompt(
        activity,
        ContextCompat.getMainExecutor(activity),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val authorized = result.cryptoObject?.cipher
                if (authorized != null && authorized === pending?.cipher) finish(authorized)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                finish(null)
            }
        },
    )

    val isAvailable: Boolean
        get() = BiometricManager.from(activity).canAuthenticate(BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS

    val isConfigured: Boolean
        get() = store.isConfigured

    fun activate(account: LocalAccount, isCurrentSession: () -> Boolean, onResult: (Boolean) -> Unit) {
        val cipher = if (isAvailable) runCatching { store.enrollmentCipher() }.getOrNull() else null
        authenticate(cipher, R.string.biometric_activate, android.R.string.cancel) { authorized ->
            onResult(authorized != null && isCurrentSession() &&
                runCatching { store.save(account, authorized) }.getOrDefault(false))
        }
    }

    fun signIn(onResult: (LocalAccount?) -> Unit) {
        val unlock = if (isAvailable) runCatching { store.prepareUnlock() }.getOrNull() else null
        authenticate(unlock?.cipher, R.string.biometric_sign_in, R.string.biometric_use_password) { authorized ->
            onResult(if (unlock == null || authorized == null) null else runCatching { unlock.open(authorized) }.getOrNull())
        }
    }

    fun deactivate(): Boolean = pending == null && runCatching { store.clear() }.getOrDefault(false)

    fun cancel() {
        if (pending == null) return
        finish(null)
        prompt.cancelAuthentication()
    }

    private fun authenticate(
        cipher: Cipher?,
        title: Int,
        negativeButton: Int,
        onResult: (Cipher?) -> Unit,
    ) {
        if (cipher == null || pending != null) {
            onResult(null)
            return
        }
        pending = PendingAuthentication(cipher, onResult)
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(activity.getString(title))
            .setSubtitle(activity.getString(R.string.biometric_prompt_hint))
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .setNegativeButtonText(activity.getString(negativeButton))
            .build()
        try {
            prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
        } catch (_: RuntimeException) {
            finish(null)
        }
    }

    private fun finish(cipher: Cipher?) {
        val callback = pending
        pending = null
        callback?.onResult?.invoke(cipher)
    }

    private class PendingAuthentication(val cipher: Cipher, val onResult: (Cipher?) -> Unit)
}
