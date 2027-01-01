package io.github.artemiuss.notes.ui

import androidx.compose.ui.test.performScrollTo
import io.github.artemiuss.notes.R
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppLockStorageTest : AppTest() {
    @After
    fun writable() {
        folder.root.setWritable(true)
    }

    private fun settingsWithFullDisk() {
        start()
        tapIcon(R.string.more_options)
        tap(R.string.settings)
        runBlocking { assertTrue(settings.update { it.copy(fontSize = 15) }) }
        assertTrue(folder.root.setWritable(false))   // DataStore writes a new file and renames it
        runBlocking { check(!settings.update { it.copy(fontSize = 16) }) { "the store still writes" } }
    }

    /** The reference: every other switch says so. */
    @Test
    fun `another switch that cannot be stored says so`() {
        settingsWithFullDisk()
        node(text(R.string.open_last)).performScrollTo()
        tap(R.string.open_last)
        waitFor(text(R.string.message_setting_failed))
    }

    @Test
    fun `an app lock that cannot be stored says so`() {
        settingsWithFullDisk()
        node(text(R.string.app_lock)).performScrollTo()
        tap(R.string.app_lock)
        assertEquals(listOf(R.string.lock_on_title), screenLock.questions)
        scenario.onActivity { lock.answered(true) }
        pause(1_000)
        assertEquals(false, runBlocking { settings.settings.first() }.appLock)
        waitFor(text(R.string.message_setting_failed))
    }
}
