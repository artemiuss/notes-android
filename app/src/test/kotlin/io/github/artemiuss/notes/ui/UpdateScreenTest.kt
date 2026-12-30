package io.github.artemiuss.notes.ui

import android.content.Intent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.ui.Samples.connected
import io.github.artemiuss.notes.ui.Samples.fill
import io.github.artemiuss.notes.updates.Check
import io.github.artemiuss.notes.updates.Release
import io.github.artemiuss.notes.updates.UpdateSource
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val PAGE = "https://github.com/artemiuss/notes-android/releases/tag/v0.4.0"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class UpdateScreenTest : AppTest() {
    private val newer = Check.Newer(assertNotNull(Release.of("v0.4.0")))
    private val banner by lazy { text(R.string.updates_found, "0.4.0") }

    private fun openSettings() {
        tapIcon(R.string.more_options)
        tap(R.string.settings)
    }

    private fun tapFar(id: Int) {
        node(text(id)).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun startedPage(): String? {
        val intent = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity ?: return null
        assertEquals(Intent.ACTION_VIEW, intent.action)
        return intent.dataString
    }

    private fun daily(on: Boolean) = runBlocking { settings.update { it.copy(dailyCheck = on) } }

    @Test
    fun `every answer to the button has its own text, and only a new version has a link`() {
        start()
        openSettings()
        node(text(R.string.updates_check_explanation)).performScrollTo()
        assertEquals(0, services.checks)
        val answers = mapOf(
            Check.UpToDate to R.string.updates_none,
            Check.Unreachable to R.string.updates_unreachable,
            Check.Limited to R.string.updates_limited,
            Check.Unreadable to R.string.updates_unreadable,
        )
        for ((answer, expected) in answers) {
            services.latest = answer
            tapFar(R.string.updates_check)
            waitFor(text(expected))
            assertFalse(isShown(text(R.string.updates_open)))
        }
        services.latest = newer
        tapFar(R.string.updates_check)
        waitFor(banner)
        assertNull(startedPage())
        tapFar(R.string.updates_open)
        assertEquals(PAGE, startedPage())
        assertEquals(5, services.checks)
        tapIcon(R.string.back)
        daily(true)
        compose.waitForIdle()
        assertFalse(isShown(banner), "the user knows already")
    }

    @Test
    fun `the switch is off, and turning it on is kept`() {
        start()
        openSettings()
        assertFalse(runBlocking { settings.settings.first() }.dailyCheck)
        tapFar(R.string.updates_daily)
        waitUntil { runBlocking { settings.settings.first() }.dailyCheck }
    }

    @Test
    fun `the daily check is announced in the list once`() {
        services.fill()
        services.connected()
        services.latest = newer
        daily(true)
        start()
        waitFor("Serves 4")
        assertFalse(isShown(banner))
        services.updates.appOpened()
        waitFor(banner)
        scenario.recreate()
        show()
        waitFor(banner)
        tap(R.string.got_it)
        waitUntil { !isShown(banner) }
        assertNull(startedPage())
        services.storage.now += 2 * 24L * 60 * 60 * 1000
        services.updates.appOpened()
        pause(1_000)
        assertFalse(isShown(banner))
    }

    @Test
    fun `somebody without Drive sees it too, and the link counts as an answer`() {
        services.latest = newer
        daily(true)
        start()
        waitFor(text(R.string.banner_not_connected))
        services.updates.appOpened()
        tap(R.string.updates_open)
        assertEquals(PAGE, startedPage())
        waitFor(text(R.string.banner_not_connected))
    }

    @Test
    fun `without the switch there is no notice`() {
        services.latest = newer
        daily(true)
        start()
        services.updates.appOpened()
        waitFor(banner)
        daily(false)
        waitUntil { !isShown(banner) }
    }
}

@RunWith(RobolectricTestRunner::class)
class OwnBuildTest : AppTest() {
    override val source = UpdateSource.OWNER

    @Test
    fun `a build of its own says who updates it and has no button`() {
        start()
        tapIcon(R.string.more_options)
        tap(R.string.settings)
        node(text(R.string.updates_own_build)).performScrollTo()
        assertFalse(isShown(text(R.string.updates_check)))
        assertFalse(isShown(text(R.string.updates_daily)))
        assertEquals(0, services.checks)
    }
}

@RunWith(RobolectricTestRunner::class)
class StoreBuildTest : AppTest() {
    override val source = UpdateSource.STORE

    @Test
    fun `a build for a store says nothing about new versions`() {
        start()
        tapIcon(R.string.more_options)
        tap(R.string.settings)
        node(text(R.string.licenses)).performScrollTo()
        for (text in listOf(R.string.updates, R.string.updates_check, R.string.updates_daily)) assertFalse(isShown(text(text)))
        assertEquals(0, services.checks)
    }
}
