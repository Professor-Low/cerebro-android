package life.cerebro.android.app

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** The screen-lock gate in front of the credential (iOS: `.deviceOwnerAuthentication`). */
object DeviceAuth {
    data class Availability(val canAuthenticate: Boolean, val hasBiometrics: Boolean) {
        /** What the prompt will accept, for copy: "fingerprint or screen lock" / "screen lock". */
        val label: String get() = if (hasBiometrics) "fingerprint, face or screen lock" else "screen lock"
    }

    sealed interface Result {
        data object Success : Result
        data object Cancelled : Result
        data class Failed(val message: String) : Result
    }

    /** API 30+ allows strong biometrics or the screen lock in one prompt; 28-29 can only pair the lock with WEAK. */
    val authenticators: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) BIOMETRIC_STRONG or DEVICE_CREDENTIAL
        else BIOMETRIC_WEAK or DEVICE_CREDENTIAL

    fun availability(context: Context): Availability {
        // A secure lock screen is what Keystore needs for an auth-bound key; biometrics are optional on top.
        val secure = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
        val bio = BiometricManager.from(context).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
        return Availability(canAuthenticate = secure, hasBiometrics = secure && bio)
    }

    suspend fun authenticate(activity: FragmentActivity, title: String, subtitle: String? = null): Result =
        suspendCancellableCoroutine { cont ->
            val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (cont.isActive) cont.resume(Result.Success)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (!cont.isActive) return
                    val cancelled = errorCode == BiometricPrompt.ERROR_USER_CANCELED || errorCode == BiometricPrompt.ERROR_CANCELED ||
                        errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON
                    cont.resume(if (cancelled) Result.Cancelled else Result.Failed(errString.toString()))
                }
                // onAuthenticationFailed (one bad finger) keeps the prompt up; nothing to do.
            })
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .apply { if (subtitle != null) setSubtitle(subtitle) }
                .setAllowedAuthenticators(authenticators)
                .setConfirmationRequired(false)
                .build()
            prompt.authenticate(info)
            cont.invokeOnCancellation { runCatching { prompt.cancelAuthentication() } }
        }
}
