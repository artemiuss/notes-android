package io.github.artemiuss.notes.ui
import android.app.Application
import android.provider.Settings.System
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import java.io.File
import java.io.IOException
import java.time.ZoneOffset
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ResourcesTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** Name to all its texts: one for a string, several for a plural. */
    private fun read(directory: String): Map<String, List<String>> =
        read(File("src/main/res/$directory/strings.xml")) + read(File("src/selfUpdate/res/$directory/strings.xml"))

    private fun read(file: File): Map<String, List<String>> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
        val children = root.childNodes
        return (0 until children.length).mapNotNull { children.item(it) as? Element }.associate { element ->
            val items = element.getElementsByTagName("item")
            element.getAttribute("name") to
                if (element.tagName == "string") listOf(element.textContent)
                else (0 until items.length).map { items.item(it).textContent }
        }
    }

    @Test
    fun `both languages have the same texts with the same arguments`() {
        val (english, russian) = read("values") to read("values-ru")
        assertEquals(english.keys, russian.keys)
        val argument = Regex("""%\d\$[ds]""")
        for ((name, texts) in english) {
            val arguments = (texts + russian.getValue(name)).map { text -> argument.findAll(text).map { it.value }.toSet() }
            assertEquals(1, arguments.toSet().size, name)
            assertTrue((texts + russian.getValue(name)).none { it.isBlank() }, name)
        }
        assertTrue(russian.filterKeys { read("values").getValue(it).size > 1 }.values.all { it.size == 4 })
    }

    @Test
    @Config(sdk = [26, 36])
    fun `dates can be shown in every language`() {
        val context = RuntimeEnvironment.getApplication()
        val failed = mutableListOf<String>()
        for (clock in listOf("12", "24")) {
            System.putString(context.contentResolver, System.TIME_12_24, clock)
            for (locale in Locale.getAvailableLocales()) for (time in listOf("2026-12-29T14:03:00Z", "2026-12-28T10:00:00Z", "2026-01-03T10:00:00Z", "2025-12-27T00:00:00Z")) {
                try {
                    assertTrue(formatDateAndTime(context, locale, Samples.at(time), ZoneOffset.UTC).isNotBlank())
                    assertTrue(formatWhen(context, locale, Samples.at(time), Samples.NOW, ZoneOffset.UTC).isNotBlank())
                } catch (e: RuntimeException) {
                    failed += "$locale $clock: ${e.message}"
                }
            }
        }
        assertEquals(emptyList(), failed)
    }

    @Test
    @Config(sdk = [26, 36])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `all fonts can be loaded, and monospaced ones are`() {
        val context = RuntimeEnvironment.getApplication()
        for (typeface in NoteTypeface.entries) {
            val paint = android.graphics.Paint().apply { this.typeface = typeface.load(context); textSize = 100f }
            val widths = "iW0.—їЩ".map { paint.measureText(it.toString()) }.toSet()
            if (typeface.monospaced) assertEquals(1, widths.size, "$typeface $widths") else assertTrue(widths.size > 1, "$typeface")
        }
    }

    @Test
    fun `dates depend on the day and the language`() {
        val context = RuntimeEnvironment.getApplication()
        System.putString(context.contentResolver, System.TIME_12_24, "24")
        fun format(locale: String, time: String) =
            formatWhen(context, Locale.forLanguageTag(locale), Samples.at(time), Samples.NOW, ZoneOffset.UTC)
        assertEquals("14:03", format("en-GB", "2026-12-29T14:03:00Z"))
        assertEquals("Yesterday", format("en-GB", "2026-12-28T23:59:00Z"))
        assertEquals("27 Dec", format("en-GB", "2026-12-27T00:00:00Z"))
        assertEquals("27 дек.", format("ru", "2026-12-27T00:00:00Z"))
        assertTrue("2025" in format("ru", "2025-12-27T00:00:00Z"))
        assertEquals("30 Dec", format("en-GB", "2026-12-30T00:00:00Z"), "a wrong clock")
        fun full(locale: String) =
            formatDateAndTime(context, Locale.forLanguageTag(locale), Samples.at("2026-12-03T14:03:00Z"), ZoneOffset.UTC).replace('\u202F', ' ')
        assertEquals("3 дек. 2026, 14:03", full("ru"))
        assertEquals("3 груд. 2026, 14:03", full("uk").replace(" о ", ", "))
        assertEquals("3 Dec 2026, 14:03", full("en-GB"))
    }

    @Test
    fun `settings are kept, and unknown values become the default`() = runTest {
        val file = folder.root.resolve("settings.preferences_pb")
        val store = SettingsStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { file })
        assertEquals(Settings(), store.settings.first())
        assertFalse(Settings().dailyCheck, "the app promises to talk to Google only")
        val changed = Settings(Theme.DARK, 18, NoteTypeface.JETBRAINS_MONO, wrapLines = false, lineNumbers = false, currentLine = false, highlight = false, LineSpacing.WIDE,
            autoIndent = false, autoCapitals = true, suggestions = true, symbolRow = false, links = false, previews = false, sizes = false, separators = true, NoteTypeface.PT_SERIF, ListDensity.COMPACT, SortBy.NAME,
            ascending = true, confirmChanges = false, dailyCheck = true)
        store.update { changed }
        assertEquals(changed, store.settings.first())
        store.update { it.copy(fontSize = 99) }
        assertEquals(28, store.settings.first().fontSize)
    }

    @Test
    fun `settings that cannot be read lock the app, because the lock may have been on`() = runTest {
        val broken = object : DataStore<Preferences> {
            override val data = flow<Preferences> { throw IOException("read error") }
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = throw IOException("read error")
        }
        assertEquals(Settings(appLock = true, lost = true), SettingsStore(broken).settings.first())
        assertFalse(SettingsStore(broken).update { it.copy(wrapLines = false) }, "the user has to know")

        val context = RuntimeEnvironment.getApplication()
        context.preferencesDataStoreFile("settings").apply { parentFile!!.mkdirs() }.writeText("damaged")
        val store = SettingsStore(context)
        assertEquals(Settings(appLock = true, lost = true), store.settings.first())
        store.update { it.copy(appLock = false) }
        assertEquals(Settings(lost = true), store.settings.first())
        store.update { it.copy(lost = false) }
        assertEquals(Settings(), store.settings.first())
    }

    @Test
    fun `pieces of a long text make up the text again`() {
        val lines = "a\n\nbb\n" + "x".repeat(25) + "\n😀😀😀😀😀😀\nend\n"
        assertEquals(lines.replace("\n", ""), pieces(lines, 10).joinToString("").replace("\n", ""))
        assertEquals(listOf("a\n\nbb"), pieces("a\n\nbb", 10))
        assertEquals(emptyList(), pieces("", 10))
        assertTrue(pieces("😀".repeat(20), 5).none { it.first().isLowSurrogate() || it.last().isHighSurrogate() })
    }

    @Test
    fun `excerpts show the match`() {
        fun match(text: String, query: String): String {
            val at = text.indexOf(query, ignoreCase = true)
            return TextCache.excerpt(text, at, at + query.length).run { this.text.substring(start, end) }
        }
        assertEquals("Match", match("Match at the start", "match"))
        assertEquals("a b", match("one two three four five six seven\n\n  a\n\nb  ", "a\n\nb"))
        assertEquals("ё", match("Много слов до нужного места, где стоит ё", "Ё"))
        assertEquals("a # b", TextCache.beginning("\n\n  a\n# b\n"))
        assertEquals("", TextCache.beginning(" \n "))
    }
}
