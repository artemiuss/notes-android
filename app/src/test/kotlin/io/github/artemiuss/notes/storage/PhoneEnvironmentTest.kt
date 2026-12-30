package io.github.artemiuss.notes.storage

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PhoneEnvironmentTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `identifiers are not repeated`() {
        val environment = PhoneEnvironment(context)
        assertEquals(1000, List(1000) { environment.newId() }.toSet().size)
        assertTrue(abs(environment.now() - System.currentTimeMillis()) < 10_000)
    }

    @Test
    fun `the time is local and does not depend on the language`() {
        val environment = PhoneEnvironment(context) { Instant.parse("2026-12-29T23:03:59Z").toEpochMilli() }
        val zone = TimeZone.getDefault()
        val locale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            assertEquals("2026-12-29 23-03", environment.timeForName())
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/Kyiv"))
            assertEquals("2026-12-30 01-03", environment.timeForName())
        } finally {
            TimeZone.setDefault(zone)
            Locale.setDefault(locale)
        }
    }

    @Test
    fun `the device name comes from the settings or is the model`() {
        val environment = PhoneEnvironment(context)
        assertEquals(cleanDeviceName(Build.MODEL), environment.deviceName)
        for ((entered, expected) in listOf("Pixel: 8/9" to "Pixel 8 9", "\u202E\n" to cleanDeviceName(Build.MODEL))) {
            Settings.Global.putString(context.contentResolver, Settings.Global.DEVICE_NAME, entered)
            assertEquals(expected, environment.deviceName)
        }
    }

    @Test
    fun `device names are made short and valid`() {
        assertEquals("Телефон Артёма", cleanDeviceName("  Телефон\t\u0000 Артёма "))
        assertEquals("a b", cleanDeviceName("""\a/:*?"<>|b\"""))
        assertEquals("x".repeat(30), cleanDeviceName("x".repeat(99)))
        assertEquals("x".repeat(29), cleanDeviceName("x".repeat(29) + "🙂🙂"))
        assertEquals("x".repeat(28) + "🙂", cleanDeviceName("x".repeat(28) + "🙂🙂"))
        assertEquals("", cleanDeviceName(" / "))
    }
}
