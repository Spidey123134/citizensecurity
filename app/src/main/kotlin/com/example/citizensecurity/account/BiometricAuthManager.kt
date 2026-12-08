package com.example.citizensecurity.account

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

object BiometricAuthManager {

    /**
     * Comprueba si el dispositivo admite autenticación biométrica (desbloqueo facial o huella dactilar).
     * Incluye BIOMETRIC_WEAK para habilitar el reconocimiento facial por cámara (Clase 2).
     */
    fun isBiometricAvailable(context: Context): Boolean {
        val biometricManager = BiometricManager.from(context.applicationContext)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK
        val canAuth = biometricManager.canAuthenticate(authenticators)
        return canAuth == BiometricManager.BIOMETRIC_SUCCESS
    }

    /**
     * Muestra el diálogo nativo de Android habilitando tanto reconocimiento facial (rostro) como huella dactilar.
     */
    fun promptBiometricAuth(
        activity: FragmentActivity,
        title: String = "Desbloqueo Facial / Biométrico",
        subtitle: String = "Mira a la cámara o usa tu biometría para iniciar sesión",
        onSuccess: () -> Unit,
        onError: (String) -> Unit = {},
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    onError(errString.toString())
                }

                override fun onAuthenticationFailed() {
                    super.onAuthenticationFailed()
                    onError("Reconocimiento facial o biométrico no coincidente. Inténtalo de nuevo.")
                }
            },
        )

        // IMPORTANTE: Para activar el Reconocimiento Facial (Clase 2 / BIOMETRIC_WEAK) en la mayoría
        // de teléfonos Android, NO se debe incluir DEVICE_CREDENTIAL y SE DEBE definir setNegativeButtonText.
        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.BIOMETRIC_WEAK,
            )
            .setNegativeButtonText("Cancelar")
            .build()

        prompt.authenticate(promptInfo)
    }
}
