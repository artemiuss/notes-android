package io.github.artemiuss.notes

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.hardware.biometrics.BiometricPrompt
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBiometricPrompt
import org.robolectric.shadows.ShadowSystemClock

/** The app lock with the real library and the prompt of the system, as far as Robolectric has one. */
@RunWith(RobolectricTestRunner::class)
class PhoneScreenLockTest : RealAppTest() {
    @Before
    fun lock() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        notes { create("Secret.md", "text".encodeToByteArray()) }
        runBlocking { app.settings.update { it.copy(appLock = true) } }
    }

    private fun isLocked() = isShown(text(R.string.unlock)) && !isShown("Secret.md")

    @Test
    fun `the prompt survives a rotation and opens the app`() {
        val activity = start()
        waitUntil { ShadowBiometricPrompt.getCurrentPrompt() != null }
        assertTrue(isLocked())
        val prompt = ShadowBiometricPrompt.getCurrentPrompt()
        activity.recreate()
        waitUntil { isLocked() }
        assertSame(prompt, ShadowBiometricPrompt.getCurrentPrompt())
        ShadowBiometricPrompt.failCurrentSessionOnce()
        assertTrue(isLocked())
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        waitUntil { isShown("Secret.md") }
    }

    @Test
    fun `after a canceled prompt the button shows a new one`() {
        start()
        waitUntil { ShadowBiometricPrompt.getCurrentPrompt() != null }
        val prompt = ShadowBiometricPrompt.getCurrentPrompt()
        ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "Canceled")
        pause(2_000)
        assertTrue(isLocked())
        tap(text(R.string.unlock))
        waitUntil { ShadowBiometricPrompt.getCurrentPrompt() !in listOf(null, prompt) }
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        waitUntil { isShown("Secret.md") }
    }

    @Test
    fun `the app asks again after more than a minute, by the clock that nobody can set`() {
        val activity = start()
        waitUntil { ShadowBiometricPrompt.getCurrentPrompt() != null }
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        waitUntil { isShown("Secret.md") }
        leave(activity)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(50))
        comeBack(activity)
        assertTrue(isShown("Secret.md"))
        leave(activity)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(70))
        comeBack(activity)
        waitUntil { isLocked() }
    }

    /** Android 8 has no prompt of the system. Without a fingerprint, the PIN is a screen of its own. */
    @Test
    @Config(sdk = [26])
    fun `on an old phone the PIN screen opens the app, and Cancel there is not a loop`() {
        val activity = start()
        fun pinScreen(): Intent? = shadowOf(activity.get()).nextStartedActivityForResult?.intent
        var intent: Intent? = null
        waitUntil { pinScreen()?.also { intent = it } != null }
        assertEquals("android.app.action.CONFIRM_DEVICE_CREDENTIAL", assertNotNull(intent).action)
        fun answer(result: Int) {
            leave(activity)
            ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
            activity.restart().start()
            shadowOf(activity.get()).receiveResult(intent, result, null)
            activity.resume().topActivityResumed(true)
            pause(1_000)
        }
        answer(Activity.RESULT_CANCELED)
        assertTrue(isLocked())
        assertNull(pinScreen())
        tap(text(R.string.unlock))
        waitUntil { pinScreen()?.also { intent = it } != null }
        answer(Activity.RESULT_OK)
        waitUntil { isShown("Secret.md") }
    }
}
