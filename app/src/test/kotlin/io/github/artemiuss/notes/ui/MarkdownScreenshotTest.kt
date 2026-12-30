package io.github.artemiuss.notes.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ActivityScenario
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The reading view in every look. See [ScreenshotTest]. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class MarkdownScreenshotTest(private val dark: Boolean, private val large: Boolean) : AppTest() {
    @OptIn(ExperimentalRoborazziApi::class)
    private fun shoot(name: String, note: String, settings: Settings = Settings()) {
        scenario.onActivity {
            it.setContent {
                NotesTheme(dark) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        // Otherwise the rows of the last note stay until those of this one are ready.
                        key(name) { MarkdownText(note, settings, {}, Modifier.safeDrawingPadding()) }
                    }
                }
            }
        }
        fun shoot(part: String) {
            compose.waitForIdle()
            val look = "${if (dark) "dark" else "light"}${if (large) "-large" else ""}"
            captureScreenRoboImage("build/outputs/roborazzi/markdown-$name$part-$look.png")
        }
        waitUntil { compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty() }
        shoot("")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(markdownRows(note).lastIndex)
        shoot("-end")
    }

    @Test
    fun markdown() {
        RuntimeEnvironment.setFontScale(if (large) 1.5f else 1f)
        scenario = ActivityScenario.launch(ComponentActivity::class.java)
        shoot("text", TEXT)
        shoot("blocks", BLOCKS, Settings(typeface = NoteTypeface.JETBRAINS_MONO))
        shoot("small", TEXT, Settings(fontSize = 10, lineSpacing = LineSpacing.TIGHT))
    }

    companion object {
        private val TEXT = """
            # План поездки
            Выезжаем **в пятницу**, *если* не будет дождя.
            Билеты: https://example.com/tickets
            Старый план ~~на субботу~~, код брони `AB-1234`.

            ## Packing list
            - [x] Passport and tickets
            - [ ] A long entry that needs more than one line on the screen of a phone, with a [link](https://example.com)
            - [ ] Charger

            1. First
            2. Second
               - nested
                 - deeper
                   - deepest

               More about the second
            3. Third

            ### Notes
            > Остановиться у озера.
            >
            > > Там есть **кафе**.
            >
            > - open until 18:00

            #### Level four
            ##### Level five
            ###### Level six
            Image: ![the map](maps/lake.png), note: [other](Other.md)
            <b>HTML</b> &amp; entities

            ***
            The end 😀
        """.trimIndent()

        private val BLOCKS = """
            ## Code
            ```kotlin
            fun main() {
            	val answer = 42   // a tab, and a line that is too long for the screen
                println("answer != ${'$'}answer -> ok")
            }
            ```
            Text right after it.

            - An entry with code

                  indented code
            - and a table

              | a | b |
              |---|--:|
              | 1 | 2 |

            > ```
            > in a quote
            > ```

            | Товар | Ціна | Note |
            |:------|-----:|:----:|
            | Кавун | 25 ₴ | sweet |
            | Ґрунт | 140 ₴ | **for** `pots` |
            | Їжа, fish | 90 ₴ | |

            | Name | A wide column | Link | More |
            |---|---|---|---|
            | One | A text that is long enough to be wrapped in its cell | [map](https://example.com) | yes |
            | Two | short | https://example.com/address | no |

            98. ninety-eight
            99. ninety-nine
            100. a hundred
        """.trimIndent()

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0} large={1}")
        fun looks(): List<Array<Any>> = listOf(false, true).flatMap { dark -> listOf(false, true).map { arrayOf<Any>(dark, it) } }
    }
}
