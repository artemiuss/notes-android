package io.github.artemiuss.notes.ui

import android.text.NoCopySpan
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import android.widget.EditText

/**
 * Shows the Markdown of the visible lines in the text itself. The backgrounds of code are drawn by [NoteBackdrop].
 *
 * The spans change only how the letters are drawn and not their size, so Android does not lay out the text again, and
 * neither the cursor nor the scroll position can move.
 */
internal class NoteHighlight(private val view: EditText) {
    data class Look(val headingColor: Int, val markColor: Int)

    /** A line near the visible ones. [start] is its place in the text. [spans] is null as long as it has none. */
    private class Styled(var start: Int, val length: Int, val before: Fence?, val syntax: LineSyntax) {
        var spans: List<Any>? = null
        val size = syntax.parts.count { it.syntax != Syntax.CODE }
    }

    private val fences = Fences()
    private var text = ""

    /** Lines in a row, of which the first has the number [first]. */
    private var styled = ArrayList<Styled>()
    private var first = 0

    /** The visible lines at the last [update], if some lines around them had to stay without spans. */
    private var limited: IntRange? = null

    /** True after a change of the text, until the next [update]. */
    private var changed = false

    /** Null if nothing is highlighted. */
    var look: Look? = null
        private set

    fun show(look: Look?, text: String) {
        fontChanged()
        this.look = look
        replaced(text)
    }

    /** The field has another font now. */
    fun fontChanged() {
        styled.forEach(::clear)
        styled.clear()
    }

    /** The field has another text now, without the spans. */
    fun replaced(text: String) {
        styled.clear()
        this.text = text
        if (look != null) fences.read(text)
    }

    /** At [start], [removed] characters became [added] others, and the result is [text]. */
    fun changed(text: String, start: Int, removed: Int, added: Int) {
        if (look == null) return
        this.text = text
        fences.changed(text, start, removed, added)
        changed = true
        val old = styled
        styled = ArrayList(old.size)
        for (line in old) {
            if (line.start <= start + removed && line.start + line.length >= start) {
                clear(line)
                continue
            }
            if (line.start > start) line.start += added - removed
            styled += line
        }
    }

    /** Called before every drawing. Only [height] pixels from [top] are visible. */
    fun update(lines: TextLines, top: Int, height: Int) {
        if (look == null) return
        val layout = view.layout ?: return
        if (layout.text.length != text.length) return
        fun lineAt(y: Int) = lines.at(layout.getLineStart(layout.getLineForVertical(y - view.totalPaddingTop)))
        val visible = lineAt(top)..lineAt(top + height)
        val known = visible.first >= first && visible.last < first + styled.size
        if (!changed && known && (limited == null || limited == visible)) return
        // As much more as the field prepares for drawing.
        val from = lineAt(top - height)
        val to = lineAt(top + 2 * height)
        val old = styled
        styled = ArrayList(to - from + 1)
        first = from
        changed = false
        var next = 0
        for (line in from..to) {
            val start = lines.start(line)
            val before = fences.before(start)
            while (next < old.size && old[next].start < start) clear(old[next++])
            val same = old.getOrNull(next)?.takeIf { it.start == start && it.before == before }
            if (same != null) next++
            styled += same ?: parse(start, lines.end(line), before)
        }
        while (next < old.size) clear(old[next++])
        style(visible)
    }

    /** The visible lines come first. Every span makes the next one slower, and a wide table has thousands of them. */
    private fun style(visible: IntRange) {
        var left = MOST_SPANS
        val order = visible + (visible.last + 1 until first + styled.size) + (first until visible.first).reversed()
        val (chosen, others) = order.map { styled[it - first] }.partition { line -> (line.size <= left).also { if (it) left -= line.size } }
        others.forEach(::clear)
        for (line in chosen) if (line.spans == null) line.spans = spans(line)
        limited = visible.takeIf { others.isNotEmpty() }
    }

    /** Null for a line that is not near the visible ones. */
    fun syntax(line: Int): LineSyntax? = if (changed) null else styled.getOrNull(line - first)?.syntax

    private fun parse(start: Int, end: Int, before: Fence?) =
        Styled(start, end - start, before, syntaxOf(text.substring(start, minOf(end, start + LONGEST_LINE + 1)), before))

    private fun spans(line: Styled): List<Any> = line.syntax.parts.filter { it.syntax != Syntax.CODE }.map { part ->
        val (from, to) = line.start + part.start to line.start + part.end
        Span(part.syntax, if (part.syntax == Syntax.ITALIC) slantedScale(from, to) else 1f)
            .also { view.text.setSpan(it, from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
    }

    /**
     * Android rounds the width of upright letters to whole pixels, but not the one of slanted letters. So these are
     * stretched by one or two percent, to be as wide as they were when the text was laid out. Never narrower: a tab
     * after them would end at an earlier stop.
     */
    private fun slantedScale(start: Int, end: Int): Float {
        val paint = TextPaint(view.paint)
        fun width() = paint.getRunAdvance(text, start, end, start, end, false, end)
        val upright = width()
        paint.textSkewX = SLANT
        return if (upright > 0) upright / width() * 1.0005f else 1f
    }

    private fun clear(line: Styled) {
        line.spans?.forEach(view.text::removeSpan)
        line.spans = null
    }

    /**
     * A NoCopySpan, so that it is not in a copied text. Android can also embolden and slant a font by itself. The bold
     * letters of a font that has them would be wider.
     */
    private inner class Span(private val syntax: Syntax, private val scale: Float) : CharacterStyle(), UpdateAppearance, NoCopySpan {
        override fun updateDrawState(paint: TextPaint) {
            val look = look ?: return
            when (syntax) {
                Syntax.HEADING -> {
                    paint.color = look.headingColor
                    paint.isFakeBoldText = true
                }
                Syntax.BOLD -> paint.isFakeBoldText = true
                Syntax.ITALIC -> {
                    paint.textSkewX = SLANT
                    paint.textScaleX = scale
                }
                Syntax.STRIKE -> paint.isStrikeThruText = true
                Syntax.MARK -> paint.color = look.markColor
                Syntax.CODE -> {}
            }
        }
    }

    private companion object {
        /** The same as what Android does for a font without italics. */
        const val SLANT = -0.25f

        /** Three screens of ordinary Markdown have a few hundred. */
        const val MOST_SPANS = 1_000
    }
}
