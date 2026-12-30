package io.github.artemiuss.notes.ui

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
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

    @Test
    fun changes() {
        val list = "# Shopping\n- [x] Milk\n- [ ] Bread\n  - [x] with seeds\n- [x] Tea\n- [ ] Milk for the cat\n\nThe milk is in the fridge.\n"
        services.note("s", "Shopping.md", list, "2026-12-29T14:18:20Z")
        start()
        tap("Shopping.md")
        field { }
        tapIcon(R.string.more_options)
        shoot("tools-menu")
        tap(R.string.boxes)
        shoot("tools-boxes")
        tap(R.string.boxes_move_done)
        pause(500)
        shoot("tools-boxes-moved")
        field { it.setText("- [x] Milk\n  - [ ] for the cat\n- [ ] Bread\n") }
        tapIcon(R.string.more_options)
        tap(R.string.boxes)
        tap(R.string.boxes_delete_done)
        pause(500)
        shoot("tools-boxes-kept")
        tapIcon(R.string.undo)
        fun replacing() {
            tapIcon(R.string.more_options)
            tap(R.string.replace_in_note)
            compose.onNode(hasSetTextAction() and hasText(text(R.string.find_in_note))).performTextReplacement("milk")
        }
        replacing()
        shoot("tools-replace-empty")
        compose.onNode(hasSetTextAction() and hasText(text(R.string.replace_with))).performTextReplacement("oat milk")
        shoot("tools-replace")
        tapIcon(R.string.replace_all)
        pause(500)
        shoot("tools-replaced")
        scenario.close()

        // The smallest phone with the largest font, and a phone on its side.
        for ((width, height) in if (large) listOf(320 to 640, 800 to 360) else emptyList()) {
            RuntimeEnvironment.setQualifiers("+w${width}dp-h${height}dp-${if (width > height) "land" else "port"}")
            RuntimeEnvironment.setFontScale(if (width > height) 1f else 2f)
            start()
            tap("Shopping.md")
            tapIcon(R.string.more_options)
            tap(R.string.find_in_note)
            compose.onNode(hasSetTextAction()).performTextReplacement("milk")
            shoot("tools-find-$width")
            tapIcon(R.string.close_search)
            replacing()
            compose.onNode(hasSetTextAction() and hasText(text(R.string.replace_with))).performTextReplacement("oat milk")
            shoot("tools-replace-$width")
            showKeyboard(height = (height * (if (width > height) 0.5f else 0.4f) * resources.displayMetrics.density).toInt())
            pause(500)
            shoot("tools-replace-$width-keyboard")
            scenario.close()
        }
    }

    @Test
    fun markdown() {
        services.note("m", "Markdown.md", MARKDOWN, "2026-12-29T14:18:20Z")
        start()
        tap("Markdown.md")
        field { }
        shoot("tools-markdown")
        field {
            it.requestFocus()
            it.setSelection(it.text.indexOf("sudo"))
        }
        pause(500)
        shoot("tools-markdown-block")
        runBlocking { settings.update { it.copy(typeface = NoteTypeface.SANS, wrapLines = false) } }
        pause(500)
        field { it.setSelection(it.text.indexOf("`free`")) }
        pause(500)
        shoot("tools-markdown-sans")
    }

    companion object {
        private val MARKDOWN = """
            # Home server
            Restart it **once a week**, *never* on ~~Friday~~ Sunday. Їжак каже: ***обережно***!

            ## To do
            - [x] update `nginx` and `certbot`
            - [ ] **backup** to https://example.com/a_b_c
              - ask _Olena_ about [the disk](https://example.com)
            1. snake_case and 2 * 3 * 4 stay

            ```sh
            # not a heading
            sudo apt **upgrade**
            ```

            > Quote with `free` memory
            > and a second line

            ---
            ###### The end of `it` all
        """.trimIndent()

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1} large={2}")
        fun looks(): List<Array<Any>> = ScreenshotTest.looks()
    }
}
