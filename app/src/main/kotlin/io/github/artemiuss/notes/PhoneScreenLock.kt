package io.github.artemiuss.notes

import android.app.KeyguardManager
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.biometric.AuthenticationRequest
import androidx.biometric.AuthenticationRequest.Biometric
import androidx.biometric.AuthenticationResult
import androidx.biometric.registerForAuthenticationResult
import io.github.artemiuss.notes.ui.ScreenLock

/** Must be created in onCreate, because a question asked before a rotation is answered to the new activity. */
class PhoneScreenLock(private val activity: ComponentActivity, onAnswer: (agreed: Boolean) -> Unit) : ScreenLock {
    // A wrong finger is not an answer yet: the system lets the user try again.
    private val prompt = activity.registerForAuthenticationResult { onAnswer(it is AuthenticationResult.Success) }

    override val isSet: Boolean
        get() = activity.getSystemService(KeyguardManager::class.java).isDeviceSecure

    /**
     * Any fingerprint or face that the phone accepts, or else the PIN, pattern or password. Only this combination
     * works on every Android version: the library shows the PIN screen itself where the system prompt cannot.
     */
    override fun ask(@StringRes title: Int) {
        prompt.launch(
            AuthenticationRequest.biometricRequest(activity.getString(title), Biometric.Fallback.DeviceCredential) {
                setMinStrength(Biometric.Strength.Class2)
                setIsConfirmationRequired(false)
            },
        )
    }
}
