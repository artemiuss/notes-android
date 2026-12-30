package io.github.artemiuss.notes.ui

import io.github.artemiuss.notes.ui.RichText.Span
import io.github.artemiuss.notes.ui.RichText.Style
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemMarker
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.LinkReferenceDefinition
import org.commonmark.node.ListBlock
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser

// The conversion of a note into what the reading view shows. The result is a flat list, because the screen lays out only
// the visible entries: a quote or a list is not an entry itself, but something that its entries are in.

/** One entry of the reading view. */
internal class MarkdownRow(
    /** The quotes and list items around the content, from the outside to the inside. */
    val containers: List<Container>,
    /** How many of the [containers] also contain the row before. The others begin here. */
    val shared: Int,
    val gap: Gap,
    val content: Content,
) {
    /** The space to the row before. */
    enum class Gap { NONE, LINE, PARAGRAPH, SECTION }

    sealed interface Container

    /** Compared by identity: two quotes in a row are not the same one. */
    class Quote : Container

    /** [number] is null in a bulleted list, and [done] is null if the item is not a task. */
    class Item(val number: String?, val done: Boolean?, val depth: Int, val longestNumber: Int) : Container

    sealed interface Content

    data class Paragraph(val text: RichText) : Content

    data class Title(val level: Int, val text: RichText) : Content

    /** A part of a code block. */
    class Code(val block: CodeBlock, val index: Int) : Content {
        val text get() = block.pieces[index]
    }

    class CodeBlock(val pieces: List<String>)

    /** One row of a table. The first one is the header. */
    class TableRow(val table: Table, val index: Int) : Content {
        val cells get() = table.rows[index]
    }

    class Table(val alignments: List<TableCell.Alignment?>, val rows: List<List<RichText>>)

    data object Rule : Content
}

/** A text with styles that can overlap. */
internal data class RichText(val text: String, val spans: List<Span> = emptyList()) {
    enum class Style { BOLD, ITALIC, STRIKETHROUGH, CODE, LINK, MUTED }

    /** [address] is only there for a link. */
    data class Span(val start: Int, val end: Int, val style: Style, val address: String? = null)
}

/**
 * Whether a tap may open the address. Everything else, such as `file:`, `intent:` or the name of another note, is only
 * shown.
 */
internal fun canOpen(address: String): Boolean {
    val scheme = address.substringBefore(':', "").lowercase()
    return scheme in setOf("http", "https", "mailto") && address.length in scheme.length + 2..MAX_ADDRESS
}

/** Never fails: a text that cannot be converted is shown as it is. Takes too long for the main thread. */
internal fun markdownRows(text: String, convert: (String) -> List<MarkdownRow> = ::convert): List<MarkdownRow> = try {
    convert(text)
} catch (_: RuntimeException) {
    plainRows(text)
} catch (_: StackOverflowError) {
    plainRows(text)
} catch (_: OutOfMemoryError) {
    // Two megabytes of nothing but one-letter lines need a hundred times as much memory.
    plainRows(text)
}

private fun plainRows(text: String) = RowBuilder().apply { paragraph(RichText(text)) }.rows

private fun convert(text: String): List<MarkdownRow> {
    val document = try {
        parser.parse(text)
    } catch (_: IllegalArgumentException) {
        // Every row gets as many cells as the header, so a small text can become a table that fills the memory.
        parserWithoutTables.parse(text)
    }
    return RowBuilder().apply { blocks(document, MarkdownRow.Gap.PARAGRAPH) }.rows
}

/** The nesting that is still understood. What is deeper stays visible as plain text. */
internal const val MAX_DEPTH = 50

private const val MAX_CELLS = 50_000

/** A table with more columns or longer cells is not shown as one, because its rows would take too long to lay out. */
private const val MAX_COLUMNS = 30
private const val MAX_CELL = 1_000

/** What is laid out at once, in characters, lines and links. */
private const val MAX_ROW = 1_000
private const val MAX_LINES = 40
private const val MAX_LINKS = 40

/** Android cannot pass on a text of any length, and no real address is longer. */
private const val MAX_ADDRESS = 10_000

/** An image can be in the address itself. */
private const val SHOWN_ADDRESS = 200

private val parser by lazy { parser(tables = true) }
private val parserWithoutTables by lazy { parser(tables = false) }

private fun parser(tables: Boolean): Parser = Parser.builder()
    .maxOpenBlockParsers(MAX_DEPTH)
    .maxInlineNesting(MAX_DEPTH)
    .extensions(
        listOfNotNull(
            if (tables) TablesExtension.builder().maxCells(MAX_CELLS).build() else null,
            // In a note, a single ~ mostly means "about".
            StrikethroughExtension.builder().requireTwoTildes(true).build(),
            TaskListItemsExtension.create(),
            AutolinkExtension.create(),
        ),
    )
    .build()

private val Node.children: Sequence<Node> get() = generateSequence(firstChild) { it.next }

private class RowBuilder {
    val rows = ArrayList<MarkdownRow>()
    private var containers = emptyList<MarkdownRow.Container>()
    private var gap = MarkdownRow.Gap.NONE

    private fun add(content: MarkdownRow.Content) {
        val before = rows.lastOrNull()?.containers.orEmpty()
        var shared = 0
        while (shared < minOf(before.size, containers.size) && before[shared] === containers[shared]) shared++
        val section = content is MarkdownRow.Title && gap == MarkdownRow.Gap.PARAGRAPH
        rows += MarkdownRow(containers, shared, if (section) MarkdownRow.Gap.SECTION else gap, content)
        gap = MarkdownRow.Gap.NONE
    }

    private fun addPieces(text: RichText, content: (RichText) -> MarkdownRow.Content) {
        for (piece in text.pieces()) add(content(piece))
    }

    fun paragraph(text: RichText) = addPieces(text, MarkdownRow::Paragraph)

    fun blocks(parent: Node, between: MarkdownRow.Gap) {
        var first = true
        for (child in parent.children) {
            if (child is TaskListItemMarker) continue
            if (!first) gap = between
            first = false
            block(child)
        }
    }

    private fun block(node: Node) {
        when (node) {
            is Heading -> addPieces(inline(node)) { MarkdownRow.Title(node.level, it) }
            is BlockQuote -> inside(MarkdownRow.Quote()) { blocks(node, MarkdownRow.Gap.PARAGRAPH) }
            is ListBlock -> list(node)
            is FencedCodeBlock -> code(node.literal)
            is IndentedCodeBlock -> code(node.literal)
            is HtmlBlock -> paragraph(RichText(node.literal.removeSuffix("\n")))
            is ThematicBreak -> add(MarkdownRow.Rule)
            is TableBlock -> table(node)
            // It is not a part of the formatted text, but nothing in a note should seem to be gone.
            is LinkReferenceDefinition -> paragraph(definition(node))
            else -> paragraph(inline(node))
        }
    }

    private fun inside(container: MarkdownRow.Container, content: () -> Unit) {
        val (outside, before) = containers to rows.size
        containers = outside + container
        content()
        if (rows.size == before) add(MarkdownRow.Paragraph(RichText("")))
        containers = outside
    }

    private fun list(list: ListBlock) {
        val between = if (list.isTight) MarkdownRow.Gap.LINE else MarkdownRow.Gap.PARAGRAPH
        val depth = containers.count { it is MarkdownRow.Item }
        val numbered = list as? OrderedList
        val start = numbered?.markerStartNumber ?: 1
        fun number(index: Int) = numbered?.let { "${start + index}${it.markerDelimiter}" }
        val longest = if (numbered == null) 0 else number(list.children.count() - 1).orEmpty().length
        list.children.filterIsInstance<ListItem>().forEachIndexed { index, item ->
            if (index > 0) gap = between
            val done = (item.firstChild as? TaskListItemMarker)?.isChecked
            inside(MarkdownRow.Item(number(index), done, depth, longest)) { blocks(item, between) }
        }
    }

    private fun code(literal: String) {
        val block = MarkdownRow.CodeBlock(RichText(literal.removeSuffix("\n")).pieces().map { it.text })
        for (index in block.pieces.indices) add(MarkdownRow.Code(block, index))
    }

    private fun table(node: TableBlock) {
        // A table has a header and a body, and these have the rows.
        val nodes = node.children.flatMap { it.children }.map { row -> row.children.toList() }.toList()
        val table = MarkdownRow.Table(
            nodes.first().map { (it as? TableCell)?.alignment },
            nodes.map { cells -> cells.map(::inline) },
        )
        if (table.alignments.size <= MAX_COLUMNS && table.rows.all { row -> row.all { it.text.length <= MAX_CELL } }) {
            for (index in table.rows.indices) add(MarkdownRow.TableRow(table, index))
            return
        }
        table.rows.forEachIndexed { index, cells ->
            if (index > 0) gap = MarkdownRow.Gap.LINE
            paragraph(cells.join(" | "))
        }
    }
}

private fun List<RichText>.join(separator: String): RichText {
    val text = StringBuilder()
    val spans = ArrayList<Span>()
    forEachIndexed { index, part ->
        if (index > 0) text.append(separator)
        part.spans.mapTo(spans) { it.copy(start = it.start + text.length, end = it.end + text.length) }
        text.append(part.text)
    }
    return RichText(text.toString(), spans)
}

private fun inline(parent: Node) = InlineBuilder().apply { children(parent) }.build()

private fun definition(node: LinkReferenceDefinition) = InlineBuilder().apply {
    styled(Style.MUTED) {
        text.append("[${node.label}]: ")
        address(node.destination)
        node.title?.let { text.append(" \"$it\"") }
    }
}.build()

private class InlineBuilder {
    val text = StringBuilder()
    private val spans = ArrayList<Span>()
    private var inLink = false

    fun build() = RichText(text.toString(), spans)

    fun children(parent: Node) = parent.children.forEach(::inline)

    fun styled(style: Style, address: String? = null, content: () -> Unit) {
        val start = text.length
        content()
        if (text.length > start) spans += Span(start, text.length, style, address)
    }

    private fun inline(node: Node) {
        when (node) {
            is Text -> text.append(node.literal)
            // Notes are written line by line, so both are what they look like in the editor.
            is SoftLineBreak, is HardLineBreak -> text.append('\n')
            is Code -> styled(Style.CODE) { text.append(node.literal) }
            is HtmlInline -> text.append(node.literal)
            is StrongEmphasis -> styled(Style.BOLD) { children(node) }
            is Emphasis -> styled(Style.ITALIC) { children(node) }
            is Strikethrough -> styled(Style.STRIKETHROUGH) { children(node) }
            is Link -> link(node)
            is Image -> image(node)
            else -> children(node)
        }
    }

    private fun link(node: Link) {
        val start = text.length
        val destination = node.destination
        if (canOpen(destination) && !inLink) {
            styled(Style.LINK, destination) {
                inLink = true
                children(node)
                if (text.length == start) text.append(destination.shortened())
                inLink = false
            }
        } else {
            children(node)
            if (text.substring(start) != destination) addressAfter(start, destination)
        }
    }

    private fun image(node: Image) {
        val start = text.length
        children(node)
        addressAfter(start, node.destination)
    }

    private fun addressAfter(start: Int, destination: String) {
        if (destination.isEmpty()) return
        val alone = text.length == start
        styled(Style.MUTED) {
            if (!alone) text.append(" (")
            address(destination)
            if (!alone) text.append(')')
        }
    }

    fun address(destination: String) {
        if (canOpen(destination) && !inLink) styled(Style.LINK, destination) { text.append(destination.shortened()) }
        else text.append(destination.shortened())
    }
}

private fun String.shortened(): String {
    if (length <= SHOWN_ADDRESS) return this
    return take(if (this[SHOWN_ADDRESS - 1].isHighSurrogate()) SHOWN_ADDRESS - 1 else SHOWN_ADDRESS) + "…"
}

/**
 * Cuts a long text into parts that are laid out quickly: at the end of a line if possible, so that the cut cannot be seen,
 * otherwise after a space. The line breaks at the cuts are left out, because each part begins on a new line.
 */
internal fun RichText.pieces(): List<RichText> {
    val links = spans.filter { it.style == Style.LINK }.map { it.start }.sorted()
    val starts = ArrayList<Int>()
    val ends = ArrayList<Int>()
    var start = 0
    do {
        starts += start
        val limit = limit(start, links)
        if (limit == text.length) {
            ends += limit
            break
        }
        val newline = text.lastIndexOf('\n', limit)
        val space = text.lastIndexOf(' ', limit - 1)
        start = when {
            newline >= start -> newline + 1
            space >= start -> space + 1
            // The limit is at least two characters away unless the next character begins a link.
            text[limit].isLowSurrogate() && text[limit - 1].isHighSurrogate() && limit - 1 > start -> limit - 1
            else -> limit
        }
        ends += if (newline >= starts.last()) newline else start
    } while (true)
    if (starts.size == 1) return listOf(this)

    val parts = List(starts.size) { ArrayList<Span>() }
    for (span in spans) {
        val found = starts.binarySearch(span.start)
        var index = if (found >= 0) found else -found - 2
        while (index < starts.size && starts[index] < span.end) {
            val from = maxOf(span.start, starts[index]) - starts[index]
            val to = minOf(span.end, ends[index]) - starts[index]
            if (from < to) parts[index] += span.copy(start = from, end = to)
            index++
        }
    }
    return List(starts.size) { RichText(text.substring(starts[it], ends[it]), parts[it]) }
}

/** Where the part that begins at [start] has to end at the latest. */
private fun RichText.limit(start: Int, links: List<Int>): Int {
    var limit = minOf(start + MAX_ROW, text.length)
    val found = links.binarySearch(start)
    val next = links.getOrNull((if (found >= 0) found else -found - 1) + MAX_LINKS)
    if (next != null) limit = minOf(limit, next)
    var lines = 0
    for (index in start until limit) if (text[index] == '\n' && ++lines == MAX_LINES) return index
    return limit
}
