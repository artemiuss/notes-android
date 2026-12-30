package io.github.artemiuss.notes.ui

import android.content.ClipboardManager
import android.content.Intent
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import io.github.artemiuss.notes.R
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class MarkdownTextTest : AppTest() {
    private val problems = mutableListOf<Int>()
    private var look by mutableStateOf(Settings())
    private var visible by mutableStateOf(true)
    private lateinit var list: LazyListState

    private fun read(text: String) {
        scenario = ActivityScenario.launch(ComponentActivity::class.java)
        setText(text)
    }

    private fun setText(text: String) {
        scenario.onActivity { activity ->
            activity.setContent {
                NotesTheme(dark = false) {
                    list = rememberLazyListState()
                    if (visible) MarkdownText(text, look, { problems += it }, state = list)
                }
            }
        }
        waitUntil { compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun scrollTo(index: Int) {
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
        compose.waitForIdle()
    }

    /** Also a part of a merged entry, which is how the parts of a table and of a list item can be seen one by one. */
    private fun part(text: String): SemanticsNodeInteraction = compose.onNode(hasText(text), useUnmergedTree = true)

    private fun opened(): Intent? {
        var intent: Intent? = null
        scenario.onActivity { intent = shadowOf(it).nextStartedActivity }
        return intent
    }

    private fun links(text: String): List<LinkAnnotation> {
        val shown = part(text).fetchSemanticsNode().config[SemanticsProperties.Text].single()
        return shown.getLinkAnnotations(0, shown.length).map { it.item }
    }

    /** Taps a character, as a finger does. */
    private fun tapAt(text: String, index: Int) {
        val layouts = mutableListOf<TextLayoutResult>()
        val node = part(text)
        assertTrue(node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts))
        val place = layouts.single().getBoundingBox(index).center
        node.performTouchInput {
            down(place)
            up()
        }
        compose.waitForIdle()
    }

    @Test
    fun `the note is shown without its marks`() {
        read("# Plan\n\nBuy **milk**\nand bread\n\n1. first\n2. second\n\n> said\n\n```\nval a = 1\n```\n\n| Tea | 25 |\n|---|---|\n| Rice | 90 |")
        for (text in listOf("Plan", "Buy milk\nand bread", "first", "2.", "said", "val a = 1", "Tea", "90")) part(text).assertExists()
        assertTrue(compose.onAllNodes(hasText("*", substring = true) or hasText("#", substring = true) or hasText("|", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `links to the web and to mail are opened by a tap`() {
        read("Go [there](Https://example.com/a?b=c) or [write](mailto:a@b.cd)")
        val text = "Go there or write"
        tapAt(text, 0)
        assertNull(opened())
        tapAt(text, 4)
        val web = assertNotNull(opened())
        assertEquals(Intent.ACTION_VIEW, web.action)
        assertEquals("https://example.com/a?b=c", web.dataString)
        assertNull(web.component)
        tapAt(text, 13)
        assertEquals("mailto:a@b.cd", opened()?.dataString)
        assertEquals(emptyList(), problems)
    }

    @Test
    fun `other addresses are shown but cannot be opened`() {
        val addresses = listOf("javascript:alert(1)", "file:///sdcard/a", "intent://a#Intent;end", "content://a", "tel:112", "Other.md")
        read(addresses.joinToString("\n\n") { "[link]($it)" })
        for (address in addresses) {
            val text = "link ($address)"
            assertEquals(emptyList(), links(text), address)
            for (index in listOf(0, 8)) tapAt(text, index)
            assertNull(opened(), address)
        }
    }

    @Test
    fun `a link that no app can open is reported`() {
        read("[there](http://example.com)")
        shadowOf(RuntimeEnvironment.getApplication()).checkActivities(true)
        part("there").performFirstLinkClick()
        compose.waitForIdle()
        assertEquals(listOf(R.string.message_failed), problems)
    }

    @Test
    fun `links in lists and tables can be tapped too`() {
        read("- [ ] see [this](http://a.b)\n\n| Place |\n|---|\n| [map](http://c.d) |")
        tapAt("see this", 5)
        assertEquals("http://a.b", opened()?.dataString)
        tapAt("map", 1)
        assertEquals("http://c.d", opened()?.dataString)
    }

    @Test
    fun `an image is its text and address`() {
        read("![A cat](https://example.com/cat.png)")
        part("A cat (https://example.com/cat.png)").assertExists()
        assertNull(opened())
    }

    @Test
    fun `a screen reader hears headings, boxes and whole table rows`() {
        read("# Plan\n\ntext\n\n- [ ] milk\n- [x] bread\n- plain\n\n| Tea | 25 |\n|---|---|\n| Rice | 90 |")
        compose.onNode(isHeading() and hasText("Plan")).assertExists()
        assertEquals(1, compose.onAllNodes(isHeading()).fetchSemanticsNodes().size)
        fun state(text: String) = compose.onNode(hasText(text)).assertHasNoClickAction().fetchSemanticsNode().config.run {
            getOrElseNullable(SemanticsProperties.Role) { null } to getOrElseNullable(SemanticsProperties.ToggleableState) { null }
        }
        assertEquals(Role.Checkbox to ToggleableState.Off, state("milk"))
        assertEquals(Role.Checkbox to ToggleableState.On, state("bread"))
        assertEquals(null to null, state("plain"))
        for (box in listOf("milk", "bread")) compose.onNode(hasText(box)).assertIsNotEnabled()
        compose.onNode(hasText("plain")).assertIsEnabled()
        val cells = compose.onNode(hasText("Rice")).fetchSemanticsNode().config[SemanticsProperties.Text]
        assertEquals(listOf("Rice", "90"), cells.map { it.text })
        assertTrue(compose.onAllNodes(hasText("•")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `only what is on the screen is laid out`() {
        val note = listOf(
            List(2_000) { "- item $it" }.joinToString("\n"),
            List(17_000) { "word$it" }.joinToString(" "),
            "```\n" + List(10_000) { "code $it" }.joinToString("\n") + "\n```",
            "|a|b|\n|-|-|\n" + List(1_000) { "|cell $it|x|" }.joinToString("\n"),
            "the end",
        ).joinToString("\n\n")
        read(note)
        val end = markdownRows(note).lastIndex
        for (index in listOf(0, 1_990, 2_050, 2_300, end - 500, end)) {
            scrollTo(index)
            val rows = list.layoutInfo.visibleItemsInfo
            assertTrue(rows.size in 1..80 && rows.any { it.index == index }, "$index: ${rows.size}")
            // Three screens at most, so that no single row takes long.
            assertTrue(rows.all { it.size < 3 * list.layoutInfo.viewportSize.height }, "$index: ${rows.maxOf { it.size }}")
        }
        part("the end").assertExists()
    }

    @Test
    fun `the place stays when the activity is created again and while something else is shown`() {
        val text = List(500) { "Paragraph $it" }.joinToString("\n\n")
        read(text)
        scrollTo(300)
        fun place() = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
        val before = place()
        assertTrue(before.first > 200)

        visible = false
        compose.waitForIdle()
        assertTrue(!isShown("Paragraph"))
        visible = true
        waitFor("Paragraph 300")
        assertEquals(before, place())

        scenario.recreate()
        setText(text)
        waitFor("Paragraph 300")
        assertEquals(before, place())
    }

    @Test
    fun `another text or font size is shown at once`() {
        read("one\n\n```\ncode\n```\n\n|a|b|\n|-|-|\n|c|d|")
        fun height(text: String) = part(text).fetchSemanticsNode().size.height
        val before = height("one")
        look = Settings(fontSize = 28)
        waitUntil { height("one") >= 2 * before - 1 }
        part("code").assertExists()
        setText("two")
        waitFor("two")
        assertTrue(!isShown("one"))
    }

    @Test
    fun `deep nesting leaves space for the text`() {
        RuntimeEnvironment.setFontScale(2f)
        look = Settings(fontSize = 28)
        val screen = 411.dp
        for ((note, text) in listOf(">".repeat(100) + "end" to ">".repeat(50) + "end", "- ".repeat(20) + "[ ] last" to "last")) {
            if (::list.isInitialized) setText(note) else read(note)
            waitFor(text)
            val node = part(text).fetchSemanticsNode()
            assertTrue(node.size.width >= with(node.layoutInfo.density) { screen.toPx() } / 3, "${node.size}")
        }
    }

    @Test
    fun `wide code and tables scroll sideways as a whole`() {
        val code = List(200) { if (it == 0) "x".repeat(200) else "line $it" }.joinToString("\n")
        look = Settings(fontSize = 10, lineSpacing = LineSpacing.TIGHT)
        read("```\n$code\n```\n\nafter")
        fun left(start: String) = compose.onNode(hasText(start, substring = true), useUnmergedTree = true).fetchSemanticsNode().positionInRoot.x
        val (first, second) = (markdownRows("```\n$code\n```")).take(2).map { (it.content as MarkdownRow.Code).text }
        val before = left(first)
        assertEquals(before, left(second))
        compose.onNode(hasText(first), useUnmergedTree = true).performTouchInput {
            down(Offset(800f, 300f))
            repeat(10) { moveBy(Offset(-50f, 0f)) }
            up()
        }
        compose.waitForIdle()
        assertTrue(left(first) < before - 300, "from $before to ${left(first)}")   // it failed once on GitHub
        assertEquals(left(first), left(second))
    }

    @Test
    fun `selected text can be copied`() {
        read("First line\nand **second**\n\n- item one\n- item two\n\n```\n\tcode\n```\n\n|a|b|\n|-|-|\n|c|d|\n\nlast")
        val start = part("First line\nand second").fetchSemanticsNode().boundsInRoot
        val end = part("last").fetchSemanticsNode().boundsInRoot
        // With a mouse, because Robolectric cannot show the magnifier that follows a finger.
        part("First line\nand second").performMouseInput {
            moveTo(Offset(0f, 20f))
            press()
            moveTo(Offset(end.right - start.left, end.center.y - start.top), delayMillis = 200)
            release()
        }
        compose.waitForIdle()
        scenario.onActivity {
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                it.dispatchKeyEvent(KeyEvent(0, 0, action, KeyEvent.KEYCODE_C, 0, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON))
            }
        }
        val clipboard = RuntimeEnvironment.getApplication().getSystemService(ClipboardManager::class.java)
        waitUntil { clipboard.primaryClip != null }
        assertEquals("First line\nand second\nitem one\nitem two\n\tcode\na\nb\nc\nd\nlast", clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test
    fun `hostile texts do not break the screen`() {
        val texts = listOf(
            "",
            "- ".repeat(1_000) + "x",
            (0 until 100).joinToString("\n") { " ".repeat(2 * it) + "- x" },
            "```\n" + "x".repeat(100_000) + "\n```",
            "|" + "a|".repeat(500) + "\n|" + "-|".repeat(500),
            "|" + "w".repeat(1_000) + "|".repeat(1) + "\n|-|",
            "[a](http://b)".repeat(3_000),
            "999999999. a\n1. b",
            "\u0000\u202E\uD800\uFFFE",
            "a\r\nb\rc",
            "é".repeat(5_000) + "\u0301".repeat(5_000),
        )
        read("start")
        look = Settings(fontSize = 28)
        for (text in texts) {
            setText(text)
            waitUntil { list.layoutInfo.totalItemsCount == markdownRows(text).size }
            compose.waitForIdle()
            val last = list.layoutInfo.totalItemsCount - 1
            if (last > 0) scrollTo(last)
        }
    }

    @Test
    fun `the licenses of the libraries can be read`() {
        start()
        tapIcon(R.string.more_options)
        tap(R.string.settings)
        node(text(R.string.licenses)).performScrollTo()
        tap(R.string.licenses)
        val licenses = compose.onNode(hasScrollToIndexAction())
        for (part in listOf("SIL OPEN FONT LICENSE", "Atlassian Pty Ltd", "THIS SOFTWARE IS PROVIDED BY", "Robin Stocker")) {
            licenses.performScrollToNode(hasText(part, substring = true))
        }
    }
}
