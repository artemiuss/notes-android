package io.github.artemiuss.notes.updates

import android.content.Intent
import android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.ui.AppTest
import io.github.artemiuss.notes.ui.MemoryPreferences
import io.github.artemiuss.notes.ui.Samples
import io.github.artemiuss.notes.ui.Samples.connected
import io.github.artemiuss.notes.ui.Samples.fill
import io.github.artemiuss.notes.updates.SelfUpdate.Problem
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

abstract class UpdateDialogBase : AppTest() {
    protected val phone = FakePhone()
    protected var downloads = 0
    protected var onDownload: ((Long) -> Unit) -> Unit = {}
    protected val update by lazy {
        SelfUpdate(
            phone, services.updates::look,
            { _, file, onProgress ->
                downloads++
                onDownload(onProgress)
                file.writeText(APK_BYTES)
                Download.DONE
            },
            folder.root.resolve("update"), { true }, MemoryPreferences(), services.appScope, now = { Samples.NOW },
        )
    }

    /** The settings, after a new version was found. */
    protected fun find() {
        services.installer = update
        services.latest = Check.Newer(newRelease())
        start()
        tapIcon(R.string.more_options)
        tap(R.string.settings)
        node(text(R.string.updates_check)).performScrollTo().performClick()
        waitFor(text(R.string.updates_open))
        node(text(R.string.update)).performScrollTo()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class UpdateDialogTest : UpdateDialogBase() {
    private fun started(): Intent? = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity

    @Test
    fun `a tap on Update installs, and nothing happens before it`() {
        find()
        assertEquals(0, downloads)
        tap(R.string.update)
        waitUntil { phone.committed == listOf(1) }
        waitFor(text(R.string.update_installing))
        assertEquals(1, downloads)
    }

    @Test
    fun `the daily notice has the button too, and stays if the update fails`() {
        services.installer = update
        services.latest = Check.Newer(newRelease())
        phone.problem = Problem.WRONG_KEY
        runBlocking { settings.update { it.copy(dailyCheck = true) } }
        start()
        services.updates.appOpened()
        tap(R.string.update)
        waitFor(text(R.string.update_wrong_key))
        tap(R.string.update_close)
        waitFor(text(R.string.updates_found, "0.4.0"))
        assertEquals(emptyList(), phone.staged)
    }

    @Test
    fun `without the permission the settings of the phone are offered, and the update goes on afterwards`() {
        phone.mayInstall = false
        find()
        tap(R.string.update)
        waitFor(text(R.string.update_not_allowed))
        assertNull(started())
        tap(R.string.update_allow)
        val intent = started()!!
        assertEquals(ACTION_MANAGE_UNKNOWN_APP_SOURCES, intent.action)
        assertEquals("package:${RuntimeEnvironment.getApplication().packageName}", intent.dataString)
        scenario.moveToState(Lifecycle.State.STARTED)
        phone.mayInstall = true
        assertEquals(0, downloads)
        scenario.moveToState(Lifecycle.State.RESUMED)
        waitUntil { phone.committed == listOf(1) }
    }

    @Test
    fun `an update that is ready waits until the app is on the screen again, also after a rotation`() {
        val gate = CountDownLatch(1)
        onDownload = { check(gate.await(10, TimeUnit.SECONDS)) }
        find()
        tap(R.string.update)
        waitUntil { downloads == 1 }
        scenario.recreate()
        show()
        waitFor(text(R.string.update_downloading, "0.4.0", "15 B"))
        scenario.moveToState(Lifecycle.State.STARTED)
        gate.countDown()
        waitUntil { update.state.value is SelfUpdate.State.Ready }
        pause(1_000)
        assertEquals(emptyList(), phone.staged)
        scenario.moveToState(Lifecycle.State.RESUMED)
        waitUntil { phone.committed == listOf(1) }
        assertEquals(1, downloads)
    }

    @Test
    fun `a locked app does not install before it is unlocked`() {
        val gate = CountDownLatch(1)
        onDownload = { check(gate.await(10, TimeUnit.SECONDS)) }
        find()
        tap(R.string.update)
        waitUntil { downloads == 1 }
        runBlocking { settings.update { it.copy(appLock = true) } }
        waitFor(text(R.string.unlock))
        gate.countDown()
        waitUntil { update.state.value is SelfUpdate.State.Ready }
        pause(1_000)
        assertEquals(emptyList(), phone.staged)
        waitUntil { screenLock.questions.isNotEmpty() }   // an answer without a question does not count
        scenario.onActivity { lock.answered(true) }
        waitFor(text(R.string.update_installing))   // only this passes the unlocking on to Compose, waitUntil does not
        waitUntil { phone.committed == listOf(1) }
    }

    @Test
    fun `the question of Android is opened once, and again on request`() {
        find()
        tap(R.string.update)
        waitUntil { phone.committed == listOf(1) }
        scenario.onActivity { update.answered(1, null, Intent("confirm")) }
        waitFor(text(R.string.update_confirming))
        waitUntil { started()?.action == "confirm" }
        scenario.recreate()
        show()
        waitFor(text(R.string.update_confirming))
        assertNull(started())
        tap(R.string.update_continue)
        assertEquals("confirm", started()?.action)
        scenario.onActivity { update.answered(1, Problem.DECLINED, null) }
        waitFor(text(R.string.update_declined))
        compose.onNode(hasText(text(R.string.updates_open)) and hasAnyAncestor(isDialog())).performClick()   // not the one below
        assertEquals("https://github.com/artemiuss/notes-android/releases/latest", started()?.dataString)
        tap(R.string.try_again)
        waitUntil { phone.committed == listOf(1, 2) }
    }

    @Test
    fun `a metered network is named with the size, and the user can stop there`() {
        phone.isMetered = true
        find()
        tap(R.string.update)
        waitFor(text(R.string.update_metered, "0.4.0", "15 B"))
        tap(R.string.cancel)
        waitUntil { !isShown(text(R.string.update_metered, "0.4.0", "15 B")) }
        assertEquals(0, downloads)
        tap(R.string.update)
        tap(R.string.update_download)
        waitUntil { phone.committed == listOf(1) }
    }

    @Test
    fun `a release without a file that can be checked has only the page`() {
        services.installer = update
        services.latest = Check.Newer(Release.of("v0.4.0")!!)
        start()
        tapIcon(R.string.more_options)
        tap(R.string.settings)
        node(text(R.string.updates_check)).performScrollTo().performClick()
        waitFor(text(R.string.updates_open))
        assertFalse(isShown(text(R.string.update)))
    }
}

/** `./gradlew :app:recordRoborazziDebug --tests '*UpdateDialogScreenshotTest'`, see ScreenshotTest. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class UpdateDialogScreenshotTest(private val language: String, private val dark: Boolean, private val large: Boolean) : UpdateDialogBase() {
    @OptIn(ExperimentalRoborazziApi::class)
    private fun shoot(screen: String) {
        compose.waitForIdle()
        val look = "$language-${if (dark) "dark" else "light"}${if (large) "-large" else ""}"
        captureScreenRoboImage("build/outputs/roborazzi/$screen-$look.png")
    }

    @Test
    fun update() {
        RuntimeEnvironment.setQualifiers("+$language-${if (dark) "night" else "notnight"}")
        RuntimeEnvironment.setFontScale(if (large) 1.5f else 1f)
        services.fill()
        services.connected()
        phone.mayInstall = false
        find()
        shoot("update-found")
        tap(R.string.update)
        waitFor(text(R.string.update_not_allowed))
        shoot("update-not-allowed")
        tap(R.string.cancel)
        phone.mayInstall = true
        phone.isMetered = true
        tap(R.string.update)
        waitFor(text(R.string.update_download))
        shoot("update-metered")
        val gate = CountDownLatch(1)
        onDownload = {
            it(9)
            check(gate.await(20, TimeUnit.SECONDS))
        }
        phone.problem = Problem.WRONG_KEY
        tap(R.string.update_download)
        waitUntil { (update.state.value as? SelfUpdate.State.Downloading)?.percent == 60 }
        shoot("update-downloading")
        gate.countDown()
        waitFor(text(R.string.update_wrong_key))
        shoot("update-failed")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1} large={2}")
        fun looks(): List<Array<Any>> = listOf("en", "ru").flatMap { language ->
            listOf(false, true).flatMap { dark -> listOf(false, true).map { arrayOf<Any>(language, dark, it) } }
        }
    }
}
