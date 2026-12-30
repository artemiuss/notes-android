package io.github.artemiuss.notes.ui

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import io.github.artemiuss.notes.ui.MarkdownRow.Gap
import io.github.artemiuss.notes.ui.RichText.Style
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.commonmark.ext.gfm.tables.TableCell

/**
 * A note of any size as formatted text. It cannot be changed here.
 *
 * [onProblem] gets the message for the user if no app could open a link. To keep the place while something else is
 * shown instead of this, create [state] outside of it.
 */
@Composable
internal fun MarkdownText(
    text: String,
    settings: Settings,
    onProblem: (message: Int) -> Unit,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val rows by produceState<List<MarkdownRow>?>(null, text) {
        value = withContext(Dispatchers.Default) { markdownRows(text) }
    }
    val code = settings.forCode()
    val page by produceState<Page?>(null, rows, settings.fontSize, code.typeface, density, context) {
        val converted = rows ?: return@produceState
        value = withContext(Dispatchers.Default) { Page(converted, RowMeter(context, settings.fontSize, code.typeface, density)) }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        // Without its entries, the list would forget the place that it got from the saved state.
        val shown = page ?: return@BoxWithConstraints
        val look = MarkdownLook(
            body = settings.copy(typeface = NoteTypeface.SANS).noteTextStyle().copy(lineHeightStyle = EVEN_LINES),
            code = code.noteTextStyle().copy(lineHeightStyle = EVEN_LINES, textDirection = TextDirection.Ltr),
            codePaint = rememberNotePaint(code),
            colors = MaterialTheme.colorScheme,
            // Half of the screen stays for the text.
            maxIndent = maxWidth / 2,
            links = settings.links,
        )
        val scrolls = remember(shown) { HashMap<Any, ScrollState>() }
        val report by rememberUpdatedState(onProblem)
        val open = remember(context) {
            { address: String ->
                openAddress(context, address)?.let(report)
                Unit
            }
        }
        SelectionContainer {
            LazyColumn(Modifier.fillMaxSize(), state, PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                itemsIndexed(shown.rows, contentType = { _, it -> it.content::class }) { index, row ->
                    val direction = shown.fromRight[index]?.toLayoutDirection() ?: LocalLayoutDirection.current
                    InDirection(direction) {
                        Nested(row, look) { Content(row.content, shown, look, scrolls, open) }
                    }
                }
            }
        }
    }
}

/** Code always has a typeface with letters of the same width. */
private fun Settings.forCode() =
    if (typeface.monospaced) this else copy(typeface = NoteTypeface.MONOSPACE)

/** Without it, the first and the last line are lower, and the cuts between the parts of a long text can be seen. */
private val EVEN_LINES = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

private data class MarkdownLook(
    val body: TextStyle,
    val code: TextStyle,
    val codePaint: Paint,
    val colors: ColorScheme,
    val maxIndent: Dp,
    /** Whether a tap opens a link. */
    val links: Boolean,
) {
    /** From the first level to the last. */
    private val titleSizes = listOf(1.7f, 1.45f, 1.25f, 1.1f, 1f, 1f)

    fun title(level: Int): TextStyle {
        val size = body.fontSize * titleSizes[level - 1]
        return body.copy(
            color = if (level == titleSizes.size) colors.onSurfaceVariant else body.color,
            fontSize = size,
            // Large lines need less space between them.
            lineHeight = minOf(size.value * 1.35f, body.lineHeight.value * titleSizes[level - 1]).sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** What has to be known about the whole of a block before one of its rows can be laid out. */
private class Page(val rows: List<MarkdownRow>, meter: RowMeter) {
    /** For the tables. */
    val columns = HashMap<MarkdownRow.Table, List<Dp>>()

    /** Whether a row begins on the right. Null if there is no letter in the whole note. */
    val fromRight = directions(rows)

    /** For the code. All parts of a block get the same width, otherwise they would scroll apart. */
    val widths = HashMap<MarkdownRow.CodeBlock, Dp>()

    init {
        for (row in rows) when (val content = row.content) {
            is MarkdownRow.TableRow -> if (content.index == 0) columns[content.table] = meter.columns(content.table)
            is MarkdownRow.Code -> if (content.index == 0) widths[content.block] = meter.width(content.block)
            else -> {}
        }
    }
}

/**
 * The first letter of a paragraph, a table, a quote or an entry of a list with all that is inside it decides, because its
 * marks are all on one side. Without a letter, the row goes with the note. Code does not count.
 */
private fun directions(rows: List<MarkdownRow>): List<Boolean?> {
    val found = HashMap<Any, Boolean>()
    fun block(row: MarkdownRow): Any = row.containers.firstOrNull() ?: (row.content as? MarkdownRow.TableRow)?.table ?: row
    for (row in rows) {
        val block = block(row)
        if (block in found) continue
        val texts = when (val content = row.content) {
            is MarkdownRow.Paragraph -> listOf(content.text)
            is MarkdownRow.Title -> listOf(content.text)
            is MarkdownRow.TableRow -> content.cells
            is MarkdownRow.Code, MarkdownRow.Rule -> emptyList()
        }
        texts.firstNotNullOfOrNull { isRightToLeft(it.text) }?.let { found[block] = it }
    }
    val note = rows.firstNotNullOfOrNull { found[block(it)] }
    return rows.map { found[block(it)] ?: note }
}

/** Measures without Compose, because this can be done on any thread. */
private class RowMeter(context: Context, private val fontSize: Int, codeTypeface: NoteTypeface, private val density: Density) {
    private fun paint(typeface: Typeface) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = typeface
        textSize = with(density) { fontSize.sp.toPx() }
        fontFeatureSettings = NO_LIGATURES
    }

    private val screen = context.resources.displayMetrics.widthPixels
    private val normal = paint(Typeface.SANS_SERIF)
    private val bold = paint(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD))
    private val code = paint(codeTypeface.load(context))

    // Longer lines do not exist (see RichText.pieces), but with a huge font even they can be wider than Compose allows.
    fun width(block: MarkdownRow.CodeBlock): Dp =
        with(density) { longestLine(block.pieces, code).coerceAtMost(MAX_WIDTH).toDp() } + CODE_PADDING * 2

    fun columns(table: MarkdownRow.Table): List<Dp> {
        // With a large font, a line of a cell should still fit the screen.
        val widest = minOf(normal.textSize * 18, screen * 0.7f)
        return table.alignments.indices.map { column ->
            var width = 0f
            table.rows.forEachIndexed { index, row -> width = maxOf(width, measure(row[column], header = index == 0)) }
            with(density) { width.coerceAtMost(widest).toDp() } + CELL_PADDING * 2 + 1.dp
        }
    }

    private fun measure(cell: RichText, header: Boolean): Float {
        val text = cell.text
        val edges = cell.spans.flatMap { listOf(it.start, it.end) }.plus(listOf(0, text.length)).distinct().sorted()
        return edges.zipWithNext { start, end ->
            val styles = cell.spans.filter { it.start <= start && it.end >= end }.map { it.style }
            val paint = if (Style.CODE in styles) code else if (header || Style.BOLD in styles) bold else normal
            paint.measureText(text, start, end)
        }.sum()
    }

    private companion object {
        const val MAX_WIDTH = 200_000f
    }
}

private val CODE_PADDING = 12.dp
private val CELL_PADDING = 8.dp
private val BAR = 3.dp

/** Draws the quotes and list items around the content. */
@Composable
private fun Nested(row: MarkdownRow, look: MarkdownLook, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val em = with(density) { look.body.fontSize.toDp() }
    val line = with(density) { look.body.lineHeight.toDp() }
    val gap = when (row.gap) {
        Gap.NONE -> 0.dp
        Gap.LINE -> em * 0.2f
        Gap.PARAGRAPH -> em * 0.8f
        Gap.SECTION -> em * 1.5f
    }
    val indents = remember(row, em, look.maxIndent) { indents(row.containers, em, look.maxIndent) }
    // The first row of a list item is read together with its number and its box.
    val item = row.containers.drop(row.shared).lastOrNull { it is MarkdownRow.Item } as MarkdownRow.Item?
    val bar = look.colors.outlineVariant
    Row(
        Modifier.fillMaxWidth()
            .drawBehind {
                var x = 0f
                row.containers.forEachIndexed { index, container ->
                    if (container is MarkdownRow.Quote && indents[index] > 0.dp) {
                        // The bar of a quote that goes on has no gaps.
                        val top = if (index < row.shared) 0f else gap.toPx()
                        val left = if (layoutDirection == LayoutDirection.Ltr) x else size.width - x - BAR.toPx()
                        drawRect(bar, Offset(left, top), Size(BAR.toPx(), size.height - top))
                    }
                    x += indents[index].toPx()
                }
            }
            .padding(top = gap)
            .then(
                if (item == null) Modifier
                else Modifier.semantics(mergeDescendants = true) {
                    if (item.done != null) {
                        role = Role.Checkbox
                        toggleableState = ToggleableState(item.done)
                        disabled()   // or TalkBack says that a double tap ticks it, but this view is only for reading
                    }
                },
            ),
    ) {
        row.containers.forEachIndexed { index, container ->
            Box(Modifier.width(indents[index])) {
                if (container is MarkdownRow.Item && index >= row.shared && indents[index] > 0.dp) Marker(container, look, em, line)
            }
        }
        Box(Modifier.weight(1f)) { content() }
    }
}

/** The outer ones give way if there are too many: with all of them, no space would be left for the text. */
private fun indents(containers: List<MarkdownRow.Container>, em: Dp, max: Dp): List<Dp> {
    var left = max
    return containers.asReversed().mapIndexed { index, container ->
        val width = when (container) {
            is MarkdownRow.Quote -> BAR + em * 0.8f
            is MarkdownRow.Item -> container.indent(em)
        }
        left -= width
        if (index == 0 || left >= 0.dp) width else 0.dp
    }.asReversed()
}

/** The size that a checkbox always has. Here it has to go with the text, or the boxes of a list would overlap. */
private val CHECKBOX = 20.dp
private const val BOX = 1.35f

private fun MarkdownRow.Item.indent(em: Dp): Dp {
    val number = if (number == null) 0.dp else em * (0.62f * longestNumber + 0.5f)
    val box = if (done == null) 0.dp else em * (BOX + 0.6f)
    return if (number + box > 0.dp) number + box else em * 1.4f
}

@Composable
private fun Marker(item: MarkdownRow.Item, look: MarkdownLook, em: Dp, line: Dp) = DisableSelection {
    Row(Modifier.fillMaxWidth().height(line), Arrangement.End, Alignment.CenterVertically) {
        if (item.number != null) {
            Text(item.number, Modifier.padding(end = em * 0.5f), softWrap = false, maxLines = 1, style = look.body)
        } else if (item.done == null) {
            // Without the semantics, a screen reader would say "bullet" before each entry.
            Text(
                BULLETS[item.depth % BULLETS.size],
                Modifier.width(em * 1.4f).clearAndSetSemantics {},
                textAlign = TextAlign.Center,
                softWrap = false,
                maxLines = 1,
                style = look.body,
            )
        }
        if (item.done != null) {
            Box(Modifier.padding(end = em * 0.6f).size(em * BOX), Alignment.Center) {
                Checkbox(item.done, onCheckedChange = null, Modifier.scale(em * BOX / CHECKBOX))
            }
        }
    }
}

private val BULLETS = listOf("•", "◦", "▪")

@Composable
private fun Content(
    content: MarkdownRow.Content,
    page: Page,
    look: MarkdownLook,
    scrolls: HashMap<Any, ScrollState>,
    open: (String) -> Unit,
) {
    when (content) {
        is MarkdownRow.Paragraph -> Rich(content.text, look, open, Modifier.fillMaxWidth(), look.body)
        is MarkdownRow.Title ->
            Rich(content.text, look, open, Modifier.fillMaxWidth().semantics { heading() }, look.title(content.level))
        is MarkdownRow.Code -> Code(content, look, page.widths.getValue(content.block), scrolls.getOrPut(content.block) { ScrollState(0) })
        is MarkdownRow.TableRow ->
            TableRow(content, look, page.columns.getValue(content.table), scrolls.getOrPut(content.table) { ScrollState(0) }, open)
        MarkdownRow.Rule -> HorizontalDivider(Modifier.padding(vertical = 8.dp), color = look.colors.outlineVariant)
    }
}

@Composable
private fun Rich(
    text: RichText,
    look: MarkdownLook,
    open: (String) -> Unit,
    modifier: Modifier,
    style: TextStyle,
    align: TextAlign? = null,
) {
    // On the side of the bullets, also if an entry is in another language.
    val aligned = style.ofUser().run { if (align == null) this else copy(textAlign = align) }
    Text(remember(text, look) { text.styled(look, open) }, modifier, style = aligned)
}

private fun RichText.styled(look: MarkdownLook, open: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    append(text)
    for (span in spans) {
        val style = when (span.style) {
            Style.BOLD -> SpanStyle(fontWeight = FontWeight.Bold)
            Style.ITALIC -> SpanStyle(fontStyle = FontStyle.Italic)
            Style.STRIKETHROUGH -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            Style.CODE -> SpanStyle(fontFamily = look.code.fontFamily, background = look.colors.surfaceContainerHighest)
            Style.MUTED -> SpanStyle(color = look.colors.onSurfaceVariant)
            Style.LINK -> {
                val address = span.address ?: continue
                if (!look.links) continue
                val shown = SpanStyle(look.colors.primary, textDecoration = TextDecoration.Underline)
                // Not LinkAnnotation.Url: nothing but this function may open an address.
                addLink(LinkAnnotation.Clickable(address, TextLinkStyles(shown)) { open(address) }, span.start, span.end)
                continue
            }
        }
        addStyle(style, span.start, span.end)
    }
}

@Composable
private fun Code(code: MarkdownRow.Code, look: MarkdownLook, width: Dp, scroll: ScrollState) = InDirection(LayoutDirection.Ltr) {
    val top = if (code.index == 0) 8.dp else 0.dp
    val bottom = if (code.index == code.block.pieces.lastIndex) 8.dp else 0.dp
    Box(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(top, top, bottom, bottom))
            .background(look.colors.surfaceContainer)
            .horizontalScroll(scroll),
    ) {
        Piece(
            code.text,
            look.code,
            look.codePaint,
            LocalDensity.current,
            wrap = false,
            Modifier.width(width).padding(CODE_PADDING, top, CODE_PADDING, bottom),
        )
    }
}

@Composable
private fun TableRow(row: MarkdownRow.TableRow, look: MarkdownLook, columns: List<Dp>, scroll: ScrollState, open: (String) -> Unit) {
    val header = row.index == 0
    val line = look.colors.outlineVariant
    // A screen reader goes from row to row and not from cell to cell.
    Box(Modifier.fillMaxWidth().horizontalScroll(scroll).semantics(mergeDescendants = true) {}) {
        Row(
            Modifier.background(if (header) look.colors.surfaceContainer else look.colors.surface)
                .drawBehind { drawRect(line, Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx())) },
        ) {
            row.cells.forEachIndexed { index, cell ->
                Rich(
                    cell,
                    look,
                    open,
                    Modifier.width(columns[index]).padding(CELL_PADDING, 6.dp),
                    if (header) look.body.copy(fontWeight = FontWeight.Bold) else look.body,
                    when (row.table.alignments[index]) {
                        TableCell.Alignment.CENTER -> TextAlign.Center
                        TableCell.Alignment.RIGHT -> TextAlign.Right
                        TableCell.Alignment.LEFT -> TextAlign.Left
                        null -> null
                    },
                )
            }
        }
    }
}
