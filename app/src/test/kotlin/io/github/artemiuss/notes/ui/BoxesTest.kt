package io.github.artemiuss.notes.ui

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import org.commonmark.ext.task.list.items.TaskListItemMarker
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.node.AbstractVisitor
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser

/** In the examples, `|` is the cursor, or two of them are around the selection. */
class BoxesTest {
    private fun apply(text: String, edit: Edit) = text.replaceRange(edit.start, edit.end, edit.text)

    private fun BoxTool.on(marked: String): String {
        val start = marked.indexOf('|')
        val end = marked.lastIndexOf('|').let { if (it == start) start else it - 1 }
        val text = marked.replace("|", "")
        val change = (if (start < 0) rewrite(text) else rewrite(text, start, end)) ?: return marked
        val result = StringBuilder(apply(text, change.edit))
        if (start < 0) return result.toString()
        result.insert(change.move(end), '|')
        if (start != end) result.insert(change.move(start), '|')
        return result.toString()
    }

    private fun move(text: String) = BoxTool.MOVE_DONE.on(text)
    private fun delete(text: String) = BoxTool.DELETE_DONE.on(text)
    private fun uncheck(text: String) = BoxTool.UNCHECK.on(text)

    private fun stays(text: String) = assertEquals(text, move(text))

    // --- move ------------------------------------------------------------------------------------------------------

    @Test
    fun `done entries go to the end in their order`() {
        assertEquals("- [ ] b\n- [ ] d\n- [x] a\n- [X] c", move("- [x] a\n- [ ] b\n- [X] c\n- [ ] d"))
        assertEquals("# To do\n- [ ] b\n- [x] a\nend\n", move("# To do\n- [x] a\n- [ ] b\nend\n"))
        stays("- [ ] a\n- [x] b\n- [x] c")
        stays("- [x] a")
        stays("- [x] a\n- [x] b\n")
        stays("")
    }

    @Test
    fun `an entry without a box counts as not done`() {
        assertEquals("- note\n- [ ] b\n- [x] a", move("- [x] a\n- note\n- [ ] b"))
    }

    @Test
    fun `nested entries and continuation lines go along, and are sorted in their own list`() {
        assertEquals(
            "- [ ] b\n- [x] a\n  more\n\n  a paragraph\n  - [ ] inside\n  - [x] done inside\nend",
            move("- [x] a\n  more\n\n  a paragraph\n  - [x] done inside\n  - [ ] inside\n- [ ] b\nend"),
        )
        assertEquals("- [ ] a\n\t- [ ] c\n\t- [x] b\n- [ ] d", move("- [ ] a\n\t- [x] b\n\t- [ ] c\n- [ ] d"))
        assertEquals("  * [ ] b\n  * [x] a\n    > quote", move("  * [x] a\n    > quote\n  * [ ] b"))
        assertEquals("1. [ ] b\n1. [x] a\n    - [ ] c", move("1. [x] a\n    - [ ] c\n1. [ ] b"))
    }

    @Test
    fun `numbers stay as they are`() {
        assertEquals("2. [ ] b\n1. [x] a", move("1. [x] a\n2. [ ] b"))
    }

    @Test
    fun `other text and other lists between them are the end of a list`() {
        for (between in listOf("text", "> quote", "> - [ ] quoted", " one space", "1. one\n2. two", "* other", "# Title", "---", "```\ncode\n```", "1) [ ] a", " - [ ] shifted")) {
            stays("- [x] a\n$between\n- [ ] b")
        }
        assertEquals("- [ ] b\n- [x] a\n1. one\n- [ ] d\n- [x] c", move("- [x] a\n- [ ] b\n1. one\n- [x] c\n- [ ] d"))
    }

    @Test
    fun `blank lines stay where they are`() {
        assertEquals("- [ ] b\n\n- [ ] c\n\n\n- [x] a\nend", move("- [x] a\n\n- [ ] b\n\n\n- [ ] c\nend"))
        // One between some of the entries makes groups.
        assertEquals("- [ ] b\n- [x] a\n\n- [ ] d\n- [x] c\n", move("- [x] a\n- [ ] b\n\n- [x] c\n- [ ] d\n"))
        stays("- [x] a\n\n- [ ] b\n- [ ] c")
    }

    @Test
    fun `the last line may have no line break, and unusual ones stay with their line`() {
        assertEquals("- [ ] b\n- [x] a", move("- [x] a\n- [ ] b"))
        assertEquals("- [ ] b\n- [x] a\n", move("- [x] a\n- [ ] b\n"))
        assertEquals("- [ ] b\r\n- [x] a\r\n", move("- [x] a\r\n- [ ] b\r\n"))
        assertEquals("- [ ] b\n- [x] a\r\n\r\nend", move("- [x] a\r\n- [ ] b\n\r\nend"))
    }

    @Test
    fun `the cursor goes with its line`() {
        assertEquals("- [ ] b\n- [x] a|", move("- [x] a|\n- [ ] b"))
        assertEquals("- [ ] |b\n- [x] a", move("- [x] a\n- [ ] |b"))
    }

    @Test
    fun `with a selection, only entries that begin in it are moved`() {
        assertEquals("- [ ] b\n- [ ] c\n|- [x] a|\n- [x] d", move("|- [x] a|\n- [ ] b\n- [ ] c\n- [x] d"))
        assertEquals("- [x] a\n- [ ] c\n- [|x|] b", move("- [x] a\n- [|x|] b\n- [ ] c"))
        // The end of the selection is at the beginning of a line that is not selected.
        assertEquals("- [x] a\n|- [ ] b\n|- [x] c\n- [ ] d", move("- [x] a\n|- [ ] b\n|- [x] c\n- [ ] d"))
    }

    // --- code ------------------------------------------------------------------------------------------------------

    @Test
    fun `nothing in a block of code is touched`() {
        val blocks = listOf(
            "```\n- [x] a\n- [ ] b\n```",
            "~~~ md\n- [x] a\n```\n- [ ] b\n~~~",
            "````\n```\n- [x] a\n- [ ] b\n```\n````",
            "```\n- [x] a\n- [ ] b",   // no end
            "- c\n  ```\n  - [x] a\n  - [ ] b\n  ```",
            "> ```\n> - [x] a\n> ```",
            "```md\n> ```\n- [x] a\n- [ ] b\n> ```\n```",   // looks like an end, but is an example of one
            "```\n    ```\n- [x] a\n- [ ] b\n```",
        )
        for (block in blocks) for (tool in BoxTool.entries) {
            assertNull(tool.rewrite(block), block)
            assertNull(tool.rewrite("$block\n"), block)
            assertEquals("text\n$block", tool.on("text\n$block"))
        }
    }

    @Test
    fun `code inside of an entry goes along`() {
        assertEquals("- [ ] b\n- [x] a\n  ```\n  - [x] code\n\n  - [ ] code\n  ```", move("- [x] a\n  ```\n  - [x] code\n\n  - [ ] code\n  ```\n- [ ] b"))
        assertEquals("- [ ] b", delete("- [x] a\n  ```\n  - [ ] code\n  ```\n- [ ] b"))
    }

    @Test
    fun `an entry stays if its block of code goes on behind it`() {
        for (text in listOf(
            "- [x] a\n  ```\ncode\n  ```\n- [ ] b",
            "- [x] a\n- [ ] b\n  ```\n  code",
            "- [x] z\n- [x] a\n  ```\ncode\n```\n- [ ] b",
        )) stays(text)
        assertEquals("- [x] a\n  ```\ncode\n```\n- [ ] b", delete("- [x] a\n  ```\ncode\n```\n- [ ] b"))
        assertEquals("text\n- [x] a\n  ```\n  code", delete("text\n- [x] a\n  ```\n  code"))
    }

    // --- uncheck and delete ----------------------------------------------------------------------------------------

    @Test
    fun `uncheck changes nothing but the boxes`() {
        assertEquals("- [ ] a\n  1. [ ] b\n\n* [ ] c\r\n[x] d\n- [x](link)\ntext - [x]", uncheck("- [x] a\n  1. [X] b\n\n* [ ] c\r\n[x] d\n- [x](link)\ntext - [x]"))
        assertEquals("- [x] a\n- [ |]| b\n- [x] c", uncheck("- [x] a\n- [x|]| b\n- [x] c"))
        assertNull(BoxTool.UNCHECK.rewrite("- [ ] a\n- b"))
        assertEquals(2, BoxTool.UNCHECK.rewrite("- [x] a\n- [ ] b\n  - [x] c")?.count)
    }

    @Test
    fun `delete takes the entry with all that is in it`() {
        assertEquals("- [ ] b\n- c\n", delete("- [x] a\n- [ ] b\n  - [x] d\n    more\n- c\n- [x] e\n\n  a paragraph\n"))
        assertEquals("- [ ] b", delete("- [ ] b\n- [x] a"))
        assertEquals("", delete("- [x] a\n"))
        assertEquals("", delete("- [x] a"))
        assertEquals(3, BoxTool.DELETE_DONE.rewrite("- [x] a\n  - [X] b\n  - [x] c\n  - d\n- [ ] e")?.count, "what is inside counts")
    }

    @Test
    fun `delete never takes an open entry, and keeps what it is in`() {
        assertEquals("- [x] a\n  more\n  - [ ] b\n- [ ] d", delete("- [x] a\n  more\n  - [ ] b\n  - [x] c\n- [ ] d\n- [x] e"))
        assertEquals(2, BoxTool.DELETE_DONE.rewrite("- [x] a\n  - [ ] b\n  - [x] c\n- [ ] d\n- [x] e")?.count)
        // At any depth, also below an entry without a box.
        val deep = "- [x] a\n  - [x] b\n    - c\n      - [ ] d"
        assertEquals(deep, delete("$deep\n      - [x] e\n  - [x] f\n    - [x] g"))
        // Boxes that the tools do not change are still open ones.
        for (kept in listOf(
            "- [x] a\n  - [ ] b", "- [x] a\n  > - [ ] quoted", "- [x] a\n  - - [ ] b", "- [x] a\n\n  - [ ]", "1. [x] a\n   2) [ ] b\r",
            "- [x] a\n  > ```\n  - [ ] only the highlighting takes it for code\n  > ```",
        )) {
            assertNull(BoxTool.DELETE_DONE.rewrite(kept), kept)
            assertTrue(keepsDone(kept, 0, 0), kept)
        }
        assertEquals("", delete("- [x] a [ ]\n  [ ] text\n  - b"), "these are not boxes")
    }

    @Test
    fun `the reason why nothing was deleted`() {
        assertFalse(keepsDone("- [ ] a\n  - [ ] b", 0, 0))
        assertFalse(keepsDone("- [x] a\n- [ ] b", 0, 0))
        val text = "- [ ] a\n  - [x] b\n    - [ ] c\n- [ ] d"
        assertTrue(keepsDone(text, 0, 0))
        assertTrue(keepsDone(text, 10, 12))
        assertFalse(keepsDone(text, text.length - 1, text.length), "only the selected lines")
    }

    @Test
    fun `delete keeps what only seems to belong to an entry`() {
        assertEquals("Call Anna", delete("- [x] a\nCall Anna"))
        assertEquals(" one space", delete("- [x] a\n one space"))
        assertEquals(" - [ ] b", delete("- [x] a\n - [ ] b"))
        assertEquals("  text", delete("  - [x] a\n\n  text"))
        assertEquals("> - [x] quoted", delete("- [x] a\n> - [x] quoted"))
    }

    @Test
    fun `delete leaves no double blank lines`() {
        assertEquals("a\n\nb", delete("a\n\n- [x] c\n\nb"))
        assertEquals("- [ ] a\n\n- [ ] c\n", delete("- [ ] a\n\n- [x] b\n\n- [ ] c\n"))
        assertEquals("a\nb", delete("a\n- [x] c\nb"))
        assertEquals("a\n\n\nb", delete("a\n\n\n- [x] c\nb"), "the ones before stay")
    }

    @Test
    fun `the cursor and the selection after a deletion`() {
        assertEquals("a\n|b", delete("a\n- [x] c|\nb"))
        assertEquals("a|", delete("a\n- [x] c|").replace("\n", ""))
        assertEquals("|- [ ] a\n- [ ] c|\n- [x] d", delete("|- [ ] a\n- [x] b\n- [ ] c|\n- [x] d"))
    }

    @Test
    fun `the menu knows whether there are boxes`() {
        assertNull(tickedBoxes(""))
        assertNull(tickedBoxes("- a\n[ ] b\n> - [ ] c\n- [link](x) [ ]"))
        assertNull(tickedBoxes("```\n- [x] a\n```"))
        assertEquals(false, tickedBoxes("- [ ] a [x]\n```\n- [x] a\n```"))
        assertEquals(true, tickedBoxes("text\n  2) [X] a"))
        assertNull(tickedBoxes("[".repeat(2_000_000)))
    }

    // --- random texts ----------------------------------------------------------------------------------------------

    private val words = listOf(
        "- [x] ", "- [ ] ", "- [x] ", "- [ ] ", "* [x] ", "1. [ ] ", "2. [X] ", "- ", "1) ", "> ", "> - [x] ", "> - [ ] ", "- - [ ] ", "text ", "# ", "---", "- - -",
        "```", "~~~", "````", "```js", "- ```", "> ```", "", "", "-", "- [x]", "- [ ]\r", "\r", "|", "* [x] ```",
    )

    private fun randomText(random: Random): String {
        val tidy = random.nextInt(3) > 0
        val indents = if (tidy) listOf("", "", "", "  ", "  ", "    ") else listOf("", "", " ", "  ", "   ", "    ", "\t", "  \t", "      ")
        val words = if (random.nextBoolean()) words.take(14) else words
        // Every line is another one, so that a doubled one is noticed.
        val lines = List(random.nextInt(1, 14)) { i ->
            val word = words.random(random)
            when {
                word.isBlank() -> word
                word.last() in " #" -> indents.random(random) + word + "n$i"
                else -> indents.random(random) + word
            }
        }
        val once = lines.mapIndexed { i, line -> if ('[' in line && line in lines.subList(0, i)) "${line.removeSuffix("\r")} n$i" else line }
        return once.joinToString("\n") + if (random.nextBoolean()) "\n" else ""
    }

    /** What the reading view takes for code, with the numbers of the lines. */
    private fun codeIn(text: String): Set<Int> = buildSet {
        Parser.builder().includeSourceSpans(IncludeSourceSpans.BLOCKS).build().parse(text.replace('\r', ' ')).accept(object : AbstractVisitor() {
            override fun visit(block: FencedCodeBlock) = block.sourceSpans.drop(1).forEach { add(it.lineIndex) }
        })
    }

    /** Every open box that is not code for the reading view or not for the highlighting. */
    private fun openIn(text: String): List<String> {
        val (parsed, fences) = codeIn(text) to Fences().apply { read(text) }
        val lines = TextLines(text)
        return text.split('\n').filterIndexed { i, line ->
            Regex("""[ \t>]*((\d{1,9}[.)]|[-*+])[ \t]+[ \t>]*)+\[ ](\s.*)?""").matches(line) && (i !in parsed || fences.before(lines.start(i)) == null)
        }
    }

    private fun undone(text: String, change: Rewrite): String {
        val history = TextHistory()
        history.record(change.edit.start, text.substring(change.edit.start, change.edit.end), change.edit.text, alone = true)
        val result = apply(text, change.edit)
        return apply(result, history.undo(result)!!)
    }

    @Test
    fun `random texts lose and double no line, a second move changes nothing, and undo is exact`() {
        val random = Random(1)
        var moved = 0
        repeat(60_000) { round ->
            val text = randomText(random)
            val start = random.nextInt(text.length + 1)
            val end = if (random.nextBoolean()) start else random.nextInt(start, text.length + 1)
            val change = BoxTool.MOVE_DONE.rewrite(text, start, end) ?: return@repeat
            moved++
            val result = apply(text, change.edit)
            fun fail() = "round $round:\n$text\n=>\n$result"
            val (before, after) = text.split('\n') to result.split('\n')
            assertEquals(before.sorted(), after.sorted(), fail())
            assertEquals(text, undone(text, change), fail())
            // Every character is where the cursor would go with it.
            for (i in 0..text.length) assertEquals(text.getOrElse(i) { '\n' }, result.getOrElse(change.move(i)) { '\n' }, fail())
            assertEquals(text.length + 1, (0..text.length).map(change.move).toSet().size, fail())
            // Code stays what it is, and in its order.
            fun code(text: String) = codeIn(text).sorted().map { text.split('\n')[it] }
            if (start == end) assertNull(BoxTool.MOVE_DONE.rewrite(result), fail())
            val codeBefore = code(text)
            assertEquals(codeBefore.sorted(), code(result).sorted(), fail())
        }
        println("$moved texts were changed")
        assertTrue(moved > 3_000)
    }

    @Test
    fun `random deletions take only done entries, a second one nothing, and undo is exact`() {
        val random = Random(2)
        var deleted = 0
        var withOpen = 0
        repeat(60_000) { round ->
            val text = randomText(random)
            val start = random.nextInt(text.length + 1)
            val end = if (random.nextBoolean()) start else random.nextInt(start, text.length + 1)
            val change = BoxTool.DELETE_DONE.rewrite(text, start, end) ?: return@repeat
            deleted++
            val result = apply(text, change.edit)
            fun fail() = "round $round:\n$text\n=>\n$result"
            assertEquals(text, undone(text, change), fail())
            // Not compared with the open boxes of the result: there, what was code before may be none any more.
            val left = result.split('\n').toMutableList()
            for (box in openIn(text)) assertTrue(left.remove(box), "'$box' is gone, ${fail()}")
            withOpen += if (keepsDone(text, start, end)) 1 else 0
            if (start == end) assertNull(BoxTool.DELETE_DONE.rewrite(result), fail())
            // What is left is in the same order.
            val before = text.split('\n')
            val after = result.split('\n').toMutableList()
            val code = codeIn(text)
            val fences = Fences().apply { read(text) }
            var gone = 0
            var entry = -1   // the indentation of the done entry that is being deleted
            for ((i, line) in before.withIndex()) {
                if (after.firstOrNull() == line && (entry < 0 || line.isBlank() || indent(line) <= entry + 1)) {
                    after.removeAt(0)
                    if (line.isNotBlank()) entry = -1
                    continue
                }
                if (line.isBlank()) continue
                val isDone = Regex("""[ \t]*([-*]|\d[.)]) \[[xX]].*""").matches(line.trimEnd('\r')) && i !in code
                if (isDone && fences.before(TextLines(text).start(i)) == null) gone++
                // With one space more than the entry before, it is one of its own.
                if (entry >= 0 && indent(line) > (if (isDone) entry + 1 else entry)) continue
                assertTrue(isDone, "line $i, ${fail()}")
                entry = indent(line)
            }
            assertTrue(after.all { it.isBlank() }, fail())
            assertEquals(gone, change.count, fail())
        }
        println("$deleted texts were changed, $withOpen of them with a done entry that has to stay")
        assertTrue(deleted > 5_000 && withOpen > 500, "$deleted, $withOpen")
    }

    private fun indent(line: String): Int {
        var width = 0
        for (char in line) when (char) {
            ' ' -> width++
            '\t' -> width = width / 4 * 4 + 4
            else -> return width
        }
        return width
    }

    @Test
    fun `random unchecking changes only ticks outside of code`() {
        val random = Random(3)
        repeat(20_000) { round ->
            val text = randomText(random)
            val change = BoxTool.UNCHECK.rewrite(text) ?: return@repeat
            val result = apply(text, change.edit)
            val code = codeIn(text)
            assertEquals(text.length, result.length)
            assertEquals(text, undone(text, change))
            var count = 0
            for ((i, lines) in (text.split('\n') zip result.split('\n')).withIndex()) {
                if (lines.first == lines.second) continue
                count++
                assertEquals(lines.first.replaceFirst(Regex("\\[[xX]]"), "[ ]"), lines.second)
                assertTrue(i !in code, "round $round:\n$text")
            }
            assertEquals(count, change.count)
        }
    }

    /** The boxes of each list as the reading view shows them. */
    private fun listsIn(text: String): List<List<Boolean?>> = buildList {
        fun look(node: Node) {
            val items = generateSequence(node.firstChild) { it.next }.toList()
            if (items.firstOrNull() is ListItem) add(items.map { (it.firstChild as? TaskListItemMarker)?.isChecked })
            items.forEach(::look)
        }
        look(Parser.builder().extensions(listOf(TaskListItemsExtension.create())).build().parse(text))
    }

    @Test
    fun `in tidy lists, the reading view shows the same lists with the done entries last`() {
        val random = Random(4)
        repeat(5_000) {
            fun list(depth: Int): String = (1..random.nextInt(1, 5)).joinToString("\n") { i ->
                val indent = "  ".repeat(depth)
                val entry = "$indent- ${listOf("[x] ", "[ ] ", "").random(random)}entry $i"
                entry + (if (random.nextInt(4) == 0) "\n$indent  more" else "") + if (depth < 3 && random.nextInt(3) == 0) "\n" + list(depth + 1) else ""
            }
            val text = list(0)
            val result = BoxTool.MOVE_DONE.rewrite(text)?.let { apply(text, it.edit) } ?: text
            val expected = listsIn(text).map { boxes -> boxes.sortedBy { it == true } }
            assertEquals(expected.map { it.toString() }.sorted(), listsIn(result).map { it.toString() }.sorted(), "$text\n=>\n$result")
        }
    }

    @Test
    fun `the longest and the deepest notes`() {
        val entry = "- [x] done, with a word or two\n  ```\n  code\n  ```\n- [ ] to do\n"
        val texts = mapOf(
            "long" to entry.repeat(2_000_000 / entry.length),
            "deep" to (0 until 1_990).joinToString("\n") { "\t".repeat(it) + "- [x] a" } + "\n- [ ] b",
            "short lines" to "- [x]\n-\n".repeat(250_000),
            "groups" to "- [x] a\n- [ ] b\n\n".repeat(110_000),
        )
        val open = "- [ ] a\n".repeat(250_000)
        val menu = measureTime { assertEquals(false, tickedBoxes(open)) }
        println("2 MB, looking for a tick: $menu")
        assertTrue(menu < 5.seconds, "$menu")
        for ((name, text) in texts) for (tool in BoxTool.entries) {
            val time = measureTime { checkNotNull(tool.rewrite(text), { "$name $tool" }) }
            println("$name, ${text.length} characters, $tool: $time")
            assertTrue(time < 10.seconds, "$name, $tool: $time")
        }
    }
}
