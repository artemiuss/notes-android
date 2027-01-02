package io.github.artemiuss.notes.ui

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.text.style.TabStopSpan
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.artemiuss.notes.R

// How the text of a note looks: the same in the editor, which is a platform view, and in the read-only views.

/** Every character of the file must be visible as it is, so `->` or `fi` must not become one sign. */
internal const val NO_LIGATURES = "'liga' 0, 'clig' 0, 'calt' 0"

/** As in Notepad and in a terminal. Android itself has tab stops that do not depend on the font. */
private const val TAB_SIZE = 8

/** Null for the fonts of the system. JetBrains Mono is the edition without ligatures (NL). */
private val NoteTypeface.file: Int?
    get() = when (this) {
        NoteTypeface.MONOSPACE, NoteTypeface.SANS, NoteTypeface.SERIF -> null
        NoteTypeface.JETBRAINS_MONO -> R.font.jetbrains_mono
        NoteTypeface.ANONYMOUS_PRO -> R.font.anonymous_pro
        NoteTypeface.CASCADIA_MONO -> R.font.cascadia_mono
        NoteTypeface.COUSINE -> R.font.cousine
        NoteTypeface.FANTASQUE_SANS_MONO -> R.font.fantasque_sans_mono
        NoteTypeface.FIRA_CODE -> R.font.fira_code
        NoteTypeface.GEIST_MONO -> R.font.geist_mono
        NoteTypeface.GO_MONO -> R.font.go_mono
        NoteTypeface.HACK -> R.font.hack
        NoteTypeface.IOSEVKA -> R.font.iosevka
        NoteTypeface.MAPLE_MONO -> R.font.maple_mono
        NoteTypeface.MARTIAN_MONO -> R.font.martian_mono
        NoteTypeface.VICTOR_MONO -> R.font.victor_mono
        NoteTypeface.IBM_PLEX_MONO -> R.font.ibm_plex_mono
        NoteTypeface.PT_MONO -> R.font.pt_mono
        NoteTypeface.ROBOTO_MONO -> R.font.roboto_mono
        NoteTypeface.SOURCE_CODE_PRO -> R.font.source_code_pro
        NoteTypeface.UBUNTU_MONO -> R.font.ubuntu_mono
        NoteTypeface.PT_SANS -> R.font.pt_sans
        NoteTypeface.PT_SERIF -> R.font.pt_serif
    }

private val families = NoteTypeface.entries.associateWith { typeface ->
    when (typeface) {
        NoteTypeface.MONOSPACE -> FontFamily.Monospace
        NoteTypeface.SANS -> FontFamily.Default
        NoteTypeface.SERIF -> FontFamily.Serif
        else -> FontFamily(Font(checkNotNull(typeface.file)))
    }
}

internal val NoteTypeface.family: FontFamily get() = families.getValue(this)

internal fun NoteTypeface.load(context: Context): Typeface = when (this) {
    NoteTypeface.MONOSPACE -> Typeface.MONOSPACE
    NoteTypeface.SANS -> Typeface.SANS_SERIF
    NoteTypeface.SERIF -> Typeface.SERIF
    else -> context.resources.getFont(checkNotNull(file))
}

/** The distance between tab stops, in pixels. */
internal fun tabWidth(paint: Paint): Float = TAB_SIZE * paint.measureText("0")

/** One tab stop. Not parcelable on purpose: the stops must not get into the clipboard together with the text. */
internal class TabStop(private val position: Int) : TabStopSpan {
    override fun getTabStop(): Int = position
}

@Composable
internal fun Settings.noteTextStyle() = TextStyle(
    color = MaterialTheme.colorScheme.onSurface,
    fontSize = fontSize.sp,
    lineHeight = (fontSize * lineSpacing.factor).sp,
    fontFamily = typeface.family,
    fontFeatureSettings = NO_LIGATURES,
    // The first letter decides, not the language of the app.
    textDirection = TextDirection.Content,
)

/**
 * Like a page of the note: it begins on the right if the first letter of the note is written from right to left, whatever
 * the language of the app is.
 */
@Composable
internal fun InDirectionOf(text: String, content: @Composable () -> Unit) {
    InDirection(remember(text) { isRightToLeft(text) }?.toLayoutDirection() ?: LocalLayoutDirection.current, content)
}

@Composable
internal fun InDirection(direction: LayoutDirection, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalLayoutDirection provides direction, content = content)

internal fun Boolean.toLayoutDirection() = if (this) LayoutDirection.Rtl else LayoutDirection.Ltr

@Composable
internal fun rememberNotePaint(settings: Settings): Paint {
    val context = LocalContext.current
    val density = LocalDensity.current
    return remember(settings.typeface, settings.fontSize, density, context) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = settings.typeface.load(context)
            textSize = with(density) { settings.fontSize.sp.toPx() }
            fontFeatureSettings = NO_LIGATURES
        }
    }
}

/** A text of any size that cannot be changed. Only the visible pieces are laid out. */
@Composable
internal fun ReadOnlyText(
    text: String,
    settings: Settings,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
) = InDirectionOf(text) {
    val pieces = remember(text) { pieces(text) }
    val style = settings.noteTextStyle()
    val paint = rememberNotePaint(settings)
    val density = LocalDensity.current
    val padding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
    if (settings.wrapLines) {
        SelectionContainer(modifier) {
            LazyColumn(Modifier.fillMaxSize(), state, contentPadding = padding) {
                items(pieces) { Piece(it, style, paint, density, wrap = true, Modifier.fillMaxWidth()) }
            }
        }
        return@InDirectionOf
    }
    // All lines begin on the same side, because the other one can be far away.
    val aligned = style.ofUser()
    // All pieces get the width of the longest line. With their own widths, the sideways position would jump while
    // scrolling down.
    val longest = remember(pieces, paint) { with(density) { longestLine(pieces, paint).toDp() } }
    BoxWithConstraints(modifier) {
        val width = longest.coerceAtLeast(maxWidth - 32.dp)
        SelectionContainer {
            LazyColumn(Modifier.fillMaxSize().horizontalScroll(rememberScrollState()), state, contentPadding = padding) {
                items(pieces) { Piece(it, aligned, paint, density, wrap = false, Modifier.width(width)) }
            }
        }
    }
}

@Composable
internal fun Piece(text: String, style: TextStyle, paint: Paint, density: Density, wrap: Boolean, modifier: Modifier) {
    if ('\t' !in text) return Text(text, modifier, softWrap = wrap, style = style)
    val (shown, tabs) = remember(text, paint) { withTabs(text, paint, density) }
    Text(shown, modifier, softWrap = wrap, inlineContent = tabs, style = style)
}

/**
 * Compose knows nothing about tab stops, so each tab becomes an empty box that ends at the next one. A selection still
 * has the tab.
 */
internal fun withTabs(text: String, paint: Paint, density: Density): Pair<AnnotatedString, Map<String, InlineTextContent>> {
    val contents = HashMap<String, InlineTextContent>()
    val shown = buildAnnotatedString {
        text.split('\n').forEachIndexed { index, line ->
            if (index > 0) append('\n')
            forEachCell(line, paint) { cell, gap ->
                append(cell)
                if (gap == null) return@forEachCell
                val id = gap.toString()
                val size = Placeholder(with(density) { gap.toSp() }, 1.em, PlaceholderVerticalAlign.TextCenter)
                if (id !in contents) contents[id] = InlineTextContent(size) {}
                appendInlineContent(id, "\t")
            }
        }
    }
    return shown to contents
}

/** Splits a line at its tabs. The gap is the width of the tab after a cell; the last cell has none. */
private inline fun forEachCell(line: String, paint: Paint, action: (cell: String, gap: Float?) -> Unit) {
    val stop = tabWidth(paint)
    var x = 0f
    val cells = line.split('\t')
    cells.forEachIndexed { index, cell ->
        if (index == cells.lastIndex) return action(cell, null)
        x += paint.measureText(cell)
        val next = ((x / stop + 0.001f).toInt() + 1) * stop
        action(cell, next - x)
        x = next
    }
}

internal fun longestLine(pieces: List<String>, paint: Paint): Float {
    var longest = 0f
    for (piece in pieces) for (line in piece.lineSequence()) {
        var width = 0f
        forEachCell(line, paint) { cell, gap -> width += paint.measureText(cell) + (gap ?: 0f) }
        longest = maxOf(longest, width)
    }
    return longest + 1
}

/** Whole lines, a few at a time. A very long line is cut. */
internal fun pieces(text: String, size: Int = 2_000): List<String> = buildList {
    var start = 0
    while (start < text.length) {
        val limit = minOf(start + size, text.length)
        val newline = if (limit == text.length) -1 else text.lastIndexOf('\n', limit).takeIf { it >= start } ?: -1
        var end = if (newline >= 0) newline else limit
        if (newline < 0) end = letterStart(text, end).takeIf { it > start } ?: end
        add(text.substring(start, end))
        start = if (newline >= 0) newline + 1 else end
    }
}
