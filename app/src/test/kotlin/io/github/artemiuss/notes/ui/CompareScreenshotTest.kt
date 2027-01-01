package io.github.artemiuss.notes.ui

import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.Mark
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.delete
import io.github.artemiuss.notes.ui.Samples.connected
import io.github.artemiuss.notes.ui.Samples.fill
import io.github.artemiuss.notes.ui.Samples.note
import io.github.artemiuss.notes.ui.Samples.saved
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The comparison in every look. See [ScreenshotTest]. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class CompareScreenshotTest(private val language: String, private val dark: Boolean, private val large: Boolean) : AppTest() {
    @Before
    fun look() {
        RuntimeEnvironment.setQualifiers("+$language-${if (dark) "night" else "notnight"}")
        RuntimeEnvironment.setFontScale(if (large) 1.5f else 1f)
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun shoot(screen: String) {
        compose.waitForIdle()
        val look = "$language-${if (dark) "dark" else "light"}${if (large) "-large" else ""}"
        captureScreenRoboImage("build/outputs/roborazzi/$screen-$look.png")
    }

    private fun compare(name: String) {
        tap(name)
        tapIcon(R.string.more_options)
        tap(R.string.compare_with_other)
    }

    @Test
    fun comparison() {
        services.fill()
        services.connected()
        val phone = Samples.SOUP_TEXT.replace("250 g red", "300 g green").replace("- 2 carrots\n", "- 2 carrots\n- 1 clove of garlic\n")
            .replace("25 minutes", "35 minutes, green lentils need more time").replace("- **Lemon**, to serve\n", "")
        services.note("soup-copy", "Lentil soup (conflict, Pixel 8, 2026-12-29 14-03).md", phone, "2026-12-29T14:03:00Z", Mark.CONFLICT_PHONE)
        services.note("soup-old", "Lentil soup (conflict, Tablet, 2026-12-20 09-15).md", "Serves 4", "2026-12-20T09:15:00Z")
        services.saved("table", Saved.Kind.PREVIOUS_VERSION, "Table.md", "яблоко\t12\tшт\nїжак\t3\tшт\n\nif (a != b) return", 0, "t")
        services.note("t", "Table.md", "яблоко\t15\tшт\nїжак\t3\tшт\n\tкавун\t1\nif (a == b) return\n", "2026-12-29T14:03:00Z")
        start()
        tap("Lentil soup (conflict, Pixel 8, 2026-12-29 14-03).md")
        waitFor(text(R.string.compare))
        shoot("compare-banner")
        tapIcon(R.string.more_options)
        shoot("compare-menu")
        tap(R.string.compare_with_other)
        waitFor(text(R.string.compare_from_phone))
        shoot("compare")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(6)
        shoot("compare-below")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.onAllNodes(hasText(text(R.string.compare_keep))).onFirst().performClick()
        shoot("compare-keep")
        tap(R.string.cancel)
        tapIcon(R.string.back)
        tapIcon(R.string.back)

        compare("Lentil soup.md")
        waitFor("Tablet")
        shoot("compare-choose")
        tapIcon(R.string.back)
        tapIcon(R.string.back)

        runBlocking { settings.update { it.copy(typeface = NoteTypeface.JETBRAINS_MONO) } }
        tap("Table.md")
        tapIcon(R.string.more_options)
        tap(R.string.previous_versions)
        tap(R.string.reason_previous_version)
        waitFor(text(R.string.compare_with_current))
        shoot("compare-saved-text")
        tap(R.string.compare_with_current)
        waitFor(text(R.string.compare_current))
        shoot("compare-previous")
    }

    @Test
    fun folded() {
        val lines = List(1_200) { if (it % 7 == 0) "" else "Line $it of a longer note" }
        val changed = lines.toMutableList().apply {
            this[700] = "A new line, and one that is long enough to be wrapped"
            this[900] += " with something at the end"
            removeAt(100)
        }
        services.note("a", "Plan.md", lines.joinToString("\n"), "2026-12-29T10:00:00Z")
        services.note("b", "Plan (conflict, Pixel 8, 2026-12-29 14-03).md", changed.joinToString("\n"), "2026-12-29T14:03:00Z")
        start()
        compare("Plan.md")
        waitFor(text(R.string.compare_original))
        shoot("compare-folded")
    }

    @Test
    fun messages() {
        services.connected()
        services.note("a", "Plan.md", "Milk\nBread", "2026-12-29T10:00:00Z")
        services.note("b", "Plan (conflict, Pixel 8, 2026-12-29 14-03).md", "Milk\r\nBread", "2026-12-29T14:03:00Z")
        start()
        compare("Plan.md")
        waitFor(text(R.string.compare_same_line_breaks))
        shoot("compare-same")
        services.notes.delete("b")
        waitUntil { !isShown(text(R.string.compare_same_line_breaks)) }
        shoot("compare-gone")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1} large={2}")
        fun looks(): List<Array<Any>> = ScreenshotTest.looks()
    }
}
