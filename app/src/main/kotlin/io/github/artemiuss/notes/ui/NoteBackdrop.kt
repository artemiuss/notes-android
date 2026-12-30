package io.github.artemiuss.notes.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.Layout
import android.widget.EditText
import androidx.core.graphics.withClip
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Where the lines of the file begin. Wrapping has no influence on them. */
internal class TextLines(text: String) {
    private val starts: IntArray
    private val length = text.length

    init {
        var found = IntArray(64)
        var count = 1
        var at = text.indexOf('\n')
        while (at >= 0) {
            if (count == found.size) found = found.copyOf(2 * count)
            found[count++] = at + 1
            at = text.indexOf('\n', at + 1)
        }
        starts = found.copyOf(count)
    }

    val count: Int get() = starts.size

    fun start(line: Int): Int = starts[line]

    /** Without the line break. */
    fun end(line: Int): Int = if (line == starts.lastIndex) length else starts[line + 1] - 1

    /** The line that has the character or the cursor at [position]. */
    fun at(position: Int): Int = starts.binarySearch(position).let { if (it >= 0) it else -it - 2 }
}

/**
 * What is drawn behind the text: line numbers, the current line, code and the matches of a search. Nothing here is a
 * span or a part of the text, so it cannot get into the note, the clipboard or the undo history.
 */
internal class NoteBackdrop(private val field: EditText, private val find: NoteFind, private val highlight: NoteHighlight) {
    data class Look(
        val numbers: Boolean, val currentLine: Boolean, val numberColor: Int, val currentLineColor: Int,
        val matchColor: Int, val currentMatchColor: Int, val currentMatchEdge: Int, val links: Boolean, val linkColor: Int,
        val codeColor: Int, val blockColor: Int,
    )

    var look: Look? = null
        set(value) {
            field = value
            if (value != null) numberPaint.color = value.numberColor
        }

    /** The text of the field. The lines are counted when they are needed. */
    var text: String = ""
        set(value) {
            if (field === value) return
            field = value
            counted = null
            bothDirections = hasRightToLeft(value)
            links.clear()
        }
    private var counted: TextLines? = null

    /** False for most notes, which can be drawn faster. */
    var bothDirections = false
        private set

    /** By line. Only those that were visible since the last change of the text. */
    private val links = HashMap<Int, List<NoteLink>>()
    val lines: TextLines get() = counted ?: TextLines(text).also { counted = it }

    /** The links of a line, with places in the line. */
    fun links(line: Int): List<NoteLink> =
        links.getOrPut(line) { linksIn(text.substring(lines.start(line), minOf(lines.end(line), lines.start(line) + LONGEST_LINE + 1))) }

    private val density = field.resources.displayMetrics.density
    private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.RIGHT }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }

    /** The space that the field has to leave free on its left side. */
    fun gutter(): Int {
        if (look?.numbers != true) return (16 * density).roundToInt()
        numberPaint.typeface = field.typeface
        numberPaint.textSize = field.textSize * NUMBER_SIZE
        val digits = maxOf(2, lines.count.toString().length)
        return ceil(digits * numberPaint.measureText("0") + (NUMBER_START + NUMBER_END) * density).toInt()
    }

    /** Draws only what is visible: [height] pixels from [top]. */
    fun draw(canvas: Canvas, top: Int, height: Int) {
        val look = look ?: return
        val layout = field.layout ?: return
        if (layout.text.length != text.length) return
        val rows = Rows(layout)
        val first = layout.getLineForVertical(top - rows.offset)
        val last = layout.getLineForVertical(top + height - rows.offset)
        if (highlight.look != null) drawBlocks(canvas, rows, first, last, look)
        if (look.currentLine) drawCurrentLine(canvas, rows, first, last, look)
        if (highlight.look != null) drawCode(canvas, rows, first, last, look)
        if (find.matches.isNotEmpty()) drawMatches(canvas, rows, first, last, look)
        if (look.links) drawLinks(canvas, rows, first, last, look)
        if (look.numbers) drawNumbers(canvas, rows, first, last)
    }

    /** Rows are lines of the layout. The space between them is below the letters, but looks better around them. */
    private inner class Rows(val layout: Layout) {
        val offset = field.totalPaddingTop
        private val metrics = field.paint.fontMetrics
        private val margin = maxOf(0f, field.lineHeight - (metrics.descent - metrics.ascent)) / 2

        fun textTop(row: Int) = offset + layout.getLineBaseline(row) + metrics.ascent
        fun textBottom(row: Int) = offset + layout.getLineBaseline(row) + metrics.descent
        fun top(row: Int) = textTop(row) - margin
        fun bottom(row: Int) = textBottom(row) + margin
    }

    private fun drawCurrentLine(canvas: Canvas, rows: Rows, first: Int, last: Int, look: Look) {
        val cursor = field.selectionStart
        if (!field.isFocused || cursor < 0 || cursor != field.selectionEnd) return
        val line = lines.at(cursor)
        val from = rows.layout.getLineForOffset(lines.start(line))
        val to = rows.layout.getLineForOffset(lines.end(line))
        if (to < first || from > last) return
        // A block has the colour of the current line, which must be visible in it, too.
        fill.color = if (highlight.syntax(line)?.inBlock == true) look.codeColor else look.currentLineColor
        canvas.drawRect(0f, rows.top(from), field.width.toFloat(), rows.bottom(to), fill)
    }

    private fun visibleLines(layout: Layout, first: Int, last: Int) =
        lines.at(layout.getLineStart(first))..lines.at(layout.getLineStart(last))

    /** The background of the blocks of code. */
    private fun drawBlocks(canvas: Canvas, rows: Rows, first: Int, last: Int, look: Look) {
        fill.color = look.blockColor
        val visible = visibleLines(rows.layout, first, last)
        var from = -1
        for (line in visible.first..visible.last + 1) {
            val inBlock = line <= visible.last && highlight.syntax(line)?.inBlock == true
            if (inBlock && from < 0) from = line
            if (inBlock || from < 0) continue
            // All lines in one piece, because there would be fine gaps between several.
            val top = rows.top(rows.layout.getLineForOffset(lines.start(from)))
            val bottom = rows.bottom(rows.layout.getLineForOffset(lines.end(line - 1)))
            canvas.drawRect(field.totalPaddingLeft - CODE_EDGE * density, top, field.width.toFloat(), bottom, fill)
            from = -1
        }
    }

    /** The background of code in a line. */
    private fun drawCode(canvas: Canvas, rows: Rows, first: Int, last: Int, look: Look) {
        val layout = rows.layout
        val left = field.totalPaddingLeft
        val right = field.width - field.totalPaddingRight
        val shift = left - field.scrollX
        val round = 2 * density
        fill.color = look.codeColor
        val shown = Shown(layout, right - left)
        canvas.withClip(left - round, 0f, right + round, Float.MAX_VALUE) {
            for (line in visibleLines(layout, first, last)) for (code in highlight.syntax(line)?.parts.orEmpty()) {
                if (code.syntax != Syntax.CODE) continue
                val (start, end) = lines.start(line) + code.start to lines.start(line) + code.end
                for (row in layout.getLineForOffset(start)..layout.getLineForOffset(end - 1)) {
                    if (row !in first..last || !shown(row, start, end)) continue
                    for ((a, b) in parts(layout, row, start, end)) {
                        canvas.drawRoundRect(shift + a, rows.textTop(row), shift + b, rows.textBottom(row), round, round, fill)
                    }
                }
            }
        }
    }

    /** A line below every link, so that the user knows what a tap opens. */
    private fun drawLinks(canvas: Canvas, rows: Rows, first: Int, last: Int, look: Look) {
        val layout = rows.layout
        val left = field.totalPaddingLeft
        val right = field.width - field.totalPaddingRight
        fill.color = look.linkColor
        val shown = Shown(layout, right - left)
        val thickness = density   // inside of withClip, "density" is the one of the canvas
        canvas.withClip(left.toFloat(), 0f, right.toFloat(), Float.MAX_VALUE) {
            for (line in visibleLines(layout, first, last)) for (link in links(line)) {
                val (start, end) = lines.start(line) + link.start to lines.start(line) + link.end
                for (row in layout.getLineForOffset(start)..layout.getLineForOffset(end - 1)) {
                    if (row !in first..last || !shown(row, start, end)) continue
                    val y = rows.offset + layout.getLineBaseline(row) + 3 * thickness
                    for ((a, b) in parts(layout, row, start, end)) {
                        canvas.drawRect(left - field.scrollX + a, y, left - field.scrollX + b, y + thickness, fill)
                    }
                }
            }
        }
    }

    /** Without wrapping, most of a long line is beside the screen, and measuring what nobody sees takes time. */
    private inner class Shown(private val layout: Layout, private val width: Int) {
        private val edges = HashMap<Int, IntRange>()

        operator fun invoke(row: Int, start: Int, end: Int): Boolean {
            if (layout.getLineEnd(row) - layout.getLineStart(row) <= LONG_ROW) return true
            val visible = edges.getOrPut(row) {
                val a = layout.getOffsetForHorizontal(row, field.scrollX.toFloat())
                val b = layout.getOffsetForHorizontal(row, (field.scrollX + width).toFloat())
                minOf(a, b)..maxOf(a, b)
            }
            return end >= visible.first && start <= visible.last
        }
    }

    /** Where the text of a row ends: on the left side if it is written from right to left. */
    private fun rowEnd(layout: Layout, row: Int): Float =
        if (layout.getParagraphDirection(row) == Layout.DIR_RIGHT_TO_LEFT) layout.getLineLeft(row) else layout.getLineRight(row)

    private val selection = Path()

    /**
     * Where the characters from [start] until [end] are in a row, in pixels of the layout. If the row has text in both
     * directions, they can be in several places, with other characters between them.
     */
    fun parts(layout: Layout, row: Int, start: Int, end: Int): List<Pair<Float, Float>> {
        if (!bothDirections && layout.getParagraphDirection(row) == Layout.DIR_LEFT_TO_RIGHT) return listOf(part(layout, row, start, end))
        layout.getSelectionPath(maxOf(start, layout.getLineStart(row)), minOf(end, layout.getLineEnd(row)), selection)
        // One rectangle for each piece, as 5 corners with 3 numbers each: the way until there, x and y.
        val corners = selection.approximate(0.5f)
        if (corners.size % 15 != 0) return listOf(part(layout, row, start, end))
        val (left, right) = layout.getLineLeft(row) to layout.getLineRight(row)
        val pieces = (corners.indices step 15).map { minOf(corners[it + 1], corners[it + 4]) to maxOf(corners[it + 1], corners[it + 4]) }
            // At the end of a wrapped row, a selection goes on to the edge and to the beginning of the next row.
            .filter { (a, b) -> b - a > 0 && a < right - 0.5f && b > left + 0.5f }.sortedBy { it.first }
        val joined = ArrayList<Pair<Float, Float>>()
        for (piece in pieces) {
            val last = joined.lastOrNull()
            if (last != null && piece.first <= last.second + 0.5f) joined[joined.lastIndex] = last.first to maxOf(last.second, piece.second)
            else joined += piece
        }
        return joined
    }

    /** The same if the row has only one direction. */
    private fun part(layout: Layout, row: Int, start: Int, end: Int): Pair<Float, Float> {
        val a = layout.getPrimaryHorizontal(maxOf(start, layout.getLineStart(row)))
        // The position at the end of a row belongs to the next one.
        val b = if (end < layout.getLineEnd(row)) layout.getPrimaryHorizontal(end) else rowEnd(layout, row)
        return minOf(a, b) to maxOf(a, b)
    }

    private fun drawNumbers(canvas: Canvas, rows: Rows, first: Int, last: Int) {
        val x = field.totalPaddingLeft - NUMBER_END * density
        for (line in lines.at(rows.layout.getLineStart(first)) until lines.count) {
            val row = rows.layout.getLineForOffset(lines.start(line))
            if (row > last) break
            if (row < first) continue   // the rest of a wrapped line
            canvas.drawText((line + 1).toString(), x, (rows.offset + rows.layout.getLineBaseline(row)).toFloat(), numberPaint)
        }
    }

    private fun drawMatches(canvas: Canvas, rows: Rows, first: Int, last: Int, look: Look) {
        val layout = rows.layout
        val left = field.totalPaddingLeft
        val right = field.width - field.totalPaddingRight
        val shift = left - field.scrollX
        val round = 2 * density
        canvas.withClip(left - round, 0f, right + round, Float.MAX_VALUE) {
            for (row in first..last) {
                var from = layout.getLineStart(row)
                var to = layout.getLineVisibleEnd(row)
                val end = to
                if (to - from > LONG_ROW) {   // without wrapping
                    val a = layout.getOffsetForHorizontal(row, field.scrollX.toFloat())
                    val b = layout.getOffsetForHorizontal(row, (field.scrollX + right - left).toFloat())
                    from = minOf(a, b)
                    to = maxOf(a, b)
                }
                for (match in find.firstEndingAfter(from) until find.matches.size) {
                    val start = find.matches[match]
                    if (start > to) break
                    val matchStart = maxOf(start, layout.getLineStart(row))
                    val matchEnd = minOf(start + find.length, end)
                    if (matchStart >= matchEnd) continue
                    val current = match == find.current
                    fill.color = if (current) look.currentMatchColor else look.matchColor
                    edge.color = look.currentMatchEdge
                    for ((a, b) in parts(layout, row, matchStart, matchEnd)) {
                        canvas.drawRoundRect(shift + a, rows.textTop(row), shift + b, rows.textBottom(row), round, round, fill)
                        if (current) canvas.drawRoundRect(shift + a, rows.textTop(row), shift + b, rows.textBottom(row), round, round, edge)
                    }
                }
            }
        }
    }

    private companion object {
        const val NUMBER_SIZE = 0.8f

        // In dp, before and after the numbers.
        const val NUMBER_START = 6
        const val NUMBER_END = 10

        /** In dp, how far the background of a block goes beyond the letters. */
        const val CODE_EDGE = 4

        const val LONG_ROW = 1_000
    }
}
