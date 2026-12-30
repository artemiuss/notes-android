package io.github.artemiuss.notes.ui

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.ui.Samples.connected
import io.github.artemiuss.notes.ui.Samples.fill
import io.github.artemiuss.notes.ui.Samples.note
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The tools of the editor in every look. See [ScreenshotTest]. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class EditorScreenshotTest(private val language: String, private val dark: Boolean, private val large: Boolean) : AppTest() {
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

    @Test
    fun tools() {
        services.fill()
        services.connected()
        val lines = List(120) { "$it, a line that is long enough to be wrapped on a phone" }.joinToString("\n")
        services.note("long", "Long.md", lines, "2026-12-29T14:18:20Z")
        start()
        tap("Lentil soup.md")
        field {
            it.requestFocus()
            it.setSelection(it.text.indexOf("Stir"))
        }
        pause(500)
        shoot("tools-current-line")
        showKeyboard()
        shoot("tools-symbols")
        showKeyboard(false)
        tapIcon(R.string.more_options)
        tap(R.string.full_screen)
        shoot("tools-full-screen")
        tapIcon(R.string.leave_full_screen)
        field { it.text.insert(it.selectionStart, "2 ") }
        tapIcon(R.string.more_options)
        tap(R.string.find_in_note)
        compose.onNode(hasSetTextAction()).performTextReplacement("the")
        waitFor(text(R.string.find_position, 1, 1).substringBefore("1"))
        tapIcon(R.string.find_next)
        shoot("tools-find")
        compose.onNode(hasSetTextAction()).performTextReplacement("nowhere")
        shoot("tools-find-nothing")
        tapIcon(R.string.close_search)
        tapIcon(R.string.back)
        tap(R.string.save)

        for (spacing in listOf(LineSpacing.TIGHT, LineSpacing.WIDE)) {
            runBlocking { settings.update { it.copy(lineSpacing = spacing, wrapLines = spacing == LineSpacing.TIGHT) } }
            tap("Long.md")
            field { (it.parent as NoteEditText).scrollTo(0, 95 * it.lineHeight) }
            field {
                it.requestFocus()
                it.setSelection(it.length())
            }
            pause(500)
            shoot("tools-${spacing.name.lowercase()}")
            tapIcon(R.string.back)
        }

        tapIcon(R.string.more_options)
        tap(R.string.settings)
        node(text(R.string.line_spacing_wide)).performScrollTo()
        shoot("tools-settings")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1} large={2}")
        fun looks(): List<Array<Any>> = ScreenshotTest.looks()
    }
}
