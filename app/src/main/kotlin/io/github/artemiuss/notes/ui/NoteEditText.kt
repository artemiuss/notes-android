package io.github.artemiuss.notes.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.Layout
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextDirectionHeuristic
import android.text.TextWatcher
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SoundEffectConstants
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.TextAttribute
import android.widget.EditText
import android.widget.OverScroller
import android.widget.ScrollView
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.withClip
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.doOnNextLayout
import androidx.core.view.doOnPreDraw
import io.github.artemiuss.notes.R
import java.nio.CharBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * The text field of the editor. A platform EditText, because it lays out only the paragraph that changed. The text
 * field of Compose lays out the whole text after every keystroke, which is too slow for the longest notes.
 */
@Composable
internal fun NoteTextField(
    session: EditorSession,
    settings: Settings,
    markdown: Boolean,
    focus: Boolean,
    tools: NoteTools,
    typing: Boolean,
    onSave: () -> Unit,
    onLink: (address: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val open by rememberUpdatedState(onLink)
    val save by rememberUpdatedState(onSave)
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    key(session, dark) {
        AndroidView(
            factory = { NoteEditText(it, dark, session, tools.find, focus).also { view ->
                tools.field = view
                view.onLink = { address -> open(address) }
                view.onSave = { save() }
            } },
            // Compose does not clip a view, and the scrolled text would be drawn over what is above the field.
            modifier = modifier.fillMaxSize().clipToBounds(),
            update = {
                it.typing = typing
                it.look = NoteEditText.Look(
                    settings.fontSize, settings.typeface, settings.wrapLines,
                    colors.onSurface.toArgb(), colors.onSurfaceVariant.toArgb(),
                    settings.lineSpacing, settings.autoIndent, inputType(settings.autoCapitals, settings.suggestions),
                    NoteBackdrop.Look(
                        settings.lineNumbers, settings.currentLine, colors.outline.toArgb(), colors.surfaceContainer.toArgb(),
                        colors.tertiaryContainer.toArgb(), colors.primary.copy(alpha = 0.35f).toArgb(), colors.primary.toArgb(),
                        settings.links, colors.primary.toArgb(),
                        colors.surfaceContainerHighest.toArgb(), colors.surfaceContainer.toArgb(),
                    ),
                )
                it.highlight = if (markdown && settings.highlight) NoteHighlight.Look(colors.primary.toArgb(), colors.mark.toArgb()) else null
            },
            onRelease = {
                it.release()
                if (tools.field === it) tools.field = null
            },
        )
    }
}

@SuppressLint("ViewConstructor")   // never inflated
internal class NoteEditText(
    context: Context,
    dark: Boolean,
    private val session: EditorSession,
    private val find: NoteFind,
    isNew: Boolean,
) : ScrollView(ContextThemeWrapper(context, if (dark) R.style.Theme_Notes_Editor_Dark else R.style.Theme_Notes_Editor_Light)),
    EditorSession.Screen, NoteScroll {

    data class Look(
        val fontSize: Int, val typeface: NoteTypeface, val wrap: Boolean, val color: Int, val hintColor: Int,
        val spacing: LineSpacing, val indent: Boolean, val inputType: Int, val backdrop: NoteBackdrop.Look,
    )

    /** True while the text on the screen is replaced by the app and not by the user. */
    private var showing = false

    /** True while a step of the undo history is taken back or made again. */
    private var replaying = false

    /** True while the app changes something for the user, which is a step of its own in the undo history. */
    private var helping = false

    /** The field gets the focus if it had it before the activity was recreated, for example by a rotation. */
    private val focusAtStart = isNew || session.focused
    private var keyboardAtStart = isNew || session.focused && session.keyboard

    /** False while the constructor of the superclass runs, which already reports a direction. */
    private val ready = true

    /** Whether the note begins on the right. Null without letters: then the language of the app decides. */
    private var fromRight: Boolean? = null

    /** Whether the note has letters that are written from right to left. */
    private var mixed = false

    /** The sideways position at which the lines begin. Not 0 if they begin on the right side of the wide layout. */
    private var beginning = 0

    val field = Field(this.context)
    private val highlighter = NoteHighlight(field)
    internal val backdrop = NoteBackdrop(field, find, highlighter)

    val text: String get() = session.text

    fun fits(edit: Edit) = session.fits(edit)

    /** True while the soft keyboard is open. */
    var typing = false

    /** For a tap on a link. */
    var onLink: (address: String) -> Unit = {}

    /** For Ctrl+S. */
    var onSave: () -> Unit = {}

    /** Where the user is: at the cursor, or without one at the top of the screen. */
    fun place(): Int = if (field.isFocused) field.selectionStart else session.top

    /** None of this touches the text, so nothing counts as typed. */
    var look: Look? = null
        set(value) {
            if (value == null || value == field) return
            field = value
            apply(value)
        }

    /** How Markdown looks, or null if the note has none. Like [look], this does not touch the text. */
    var highlight: NoteHighlight.Look?
        get() = highlighter.look
        set(value) {
            if (value == highlight) return
            highlighter.show(value, session.text)
            invalidate()
        }

    /** Not while drawing, because the spans say that the field has to be drawn again. */
    private val beforeDrawing = ViewTreeObserver.OnPreDrawListener {
        if (highlight != null) highlighter.update(backdrop.lines, scrollY, height)
        true
    }

    init {
        isFillViewport = true
        isVerticalScrollBarEnabled = false   // The editor and the reading views share a draggable one.
        // Without this, the field would get the focus, and with it the keyboard, as soon as the note is opened.
        isFocusableInTouchMode = true
        descendantFocusability = FOCUS_BEFORE_DESCENDANTS
        // The view must not write the text into the saved state, whose size is limited.
        isSaveFromParentEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        addView(field, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        session.attach(this)
        field.addTextChangedListener(object : TextWatcher {
            private var removed = ""
            private var change = Triple(0, 0, 0)

            override fun beforeTextChanged(text: CharSequence, start: Int, count: Int, after: Int) {
                removed = if (showing || replaying) "" else text.substring(start, start + count)
            }

            override fun onTextChanged(text: CharSequence, start: Int, before: Int, count: Int) {
                change = Triple(start, before, count)
                if (showing || replaying) return
                session.history.record(start, removed, text.substring(start, start + count), alone = helping)
            }

            override fun afterTextChanged(text: Editable) {
                if (showing) return
                session.typed(text.toString(), this@NoteEditText)
                val (start, before, count) = change
                highlighter.changed(session.text, start, before, count)
                textChanged()
            }
        })
        val top = session.top
        doOnLayout {
            if (focusAtStart) focusField()
            // After the first drawing, which moves a focused cursor into view.
            session.top = top
            post {
                session.top = top
                scrollToTop()
            }
        }
    }

    private fun focusField() {
        val (start, end) = session.selectionStart to session.selectionEnd
        field.requestFocus()
        field.setSelection(start, end)   // taking the focus can move the cursor
    }

    private fun textChanged() {
        field.pressed = -1   // the place may belong to another box now
        backdrop.text = session.text
        turn()
        find.textChanged(session.text)
        invalidate()
    }

    /** The undo history belongs to the session, which clears it when a sync has changed the text. */
    override fun show(text: String, selectionStart: Int, selectionEnd: Int) {
        showing = true
        // Before the text is laid out, and not once more after it.
        backdrop.text = text
        turn()
        field.setText(SpannableString(text).also(::addTabStops))
        field.setSelection(selectionStart.coerceIn(0, text.length), selectionEnd.coerceIn(0, text.length))
        showing = false
        highlighter.replaced(text)
        textChanged()
        if (isLaidOut) keepTop()
    }

    /**
     * The first letter of the note decides for all lines without letters. Android decides for every other line by its own
     * first letter. That is enough if lines are wrapped. Otherwise the layout is as wide as a street, lines in another
     * direction would be at its far end, and the note would look as if they were empty. So all lines begin on one side then.
     */
    @SuppressLint("RtlHardcoded")   // START would again be another side for each line
    private fun turn() {
        val right = isRightToLeft(backdrop.text)
        if (right != fromRight || mixed != backdrop.bothDirections) {
            fromRight = right
            mixed = backdrop.bothDirections
            field.textDirection = when (right) {
                null -> TEXT_DIRECTION_FIRST_STRONG
                true -> TEXT_DIRECTION_FIRST_STRONG_RTL
                false -> TEXT_DIRECTION_FIRST_STRONG_LTR
            }
            field.onRtlPropertiesChanged(field.layoutDirection)   // reads the rules again
        }
        val side = if (look?.wrap != false) Gravity.START else if (beginsRight()) Gravity.RIGHT else Gravity.LEFT
        if (field.gravity == Gravity.TOP or side) return
        field.gravity = Gravity.TOP or side
        field.scrollTo(0, 0)
        beginning = 0
        field.requestLayout()
    }

    private fun beginsRight() = fromRight ?: (field.layoutDirection == LAYOUT_DIRECTION_RTL)

    private fun beginning(): Int {
        if (look?.wrap != false || !beginsRight()) return 0
        return maxOf(0, (field.layout ?: return beginning).width - visibleWidth())
    }

    private fun visibleWidth() = field.width - field.totalPaddingLeft - field.totalPaddingRight

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        scrollRange = (field.height - height).coerceAtLeast(0)
        updateFraction()
        val before = beginning
        beginning = beginning()
        if (beginning != before) field.scrollTo(field.scrollX + beginning - before, 0)
    }

    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        if (ready) turn()
    }

    private fun apply(look: Look) {
        field.setTextColor(look.color)
        field.setHintTextColor(look.hintColor)
        field.setTextSize(TypedValue.COMPLEX_UNIT_SP, look.fontSize.toFloat())
        field.typeface = look.typeface.load(context)
        highlighter.fontChanged()
        field.setLineSpacing(field.textSize * look.spacing.factor - field.paint.getFontMetricsInt(null), 1f)
        // Restarts the keyboard, so only when it is needed.
        if (field.inputType != look.inputType) field.inputType = look.inputType
        backdrop.look = look.backdrop
        fitGutter()
        invalidate()
        addTabStops(field.text)
        // Not a HorizontalScrollView: with it, the whole text would be laid out again after every keystroke. This way
        // the field has one very wide layout, of which only the changed line is updated.
        field.setHorizontallyScrolling(!look.wrap)
        turn()
        if (isLaidOut) keepTop()
    }

    private fun addTabStops(text: Spannable) {
        text.getSpans(0, text.length, TabStop::class.java).forEach(text::removeSpan)
        val width = tabWidth(field.paint)
        for (i in 1..TAB_STOPS) {
            text.setSpan(TabStop(ceil(width * i).toInt()), 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
    }

    /** Returns true if the line numbers need another width than before. */
    private fun fitGutter(): Boolean {
        val width = backdrop.gutter()
        if (width == field.paddingLeft) return false
        field.setPadding(width, field.paddingTop, field.paddingRight, field.paddingBottom)
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (fitGutter() && isLaidOut) {
            keepTop()
            revealing?.let { (start, end) -> reveal(start, end) }   // once more, after that
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun dispatchDraw(canvas: Canvas) {
        backdrop.draw(canvas, scrollY, height)
        super.dispatchDraw(canvas)
    }

    // --- changes for the user ------------------------------------------------------------------------------------

    fun undo() = replay(session.history.undo(field.text))

    fun redo() = replay(session.history.redo(field.text))

    private fun replay(edit: Edit?) {
        if (edit == null) return
        val end = edit.start + edit.text.length
        withoutKeyboard {
            replaying = true
            change(edit)
            replaying = false
            field.setSelection(end)
        }
        reveal(end, end)
    }

    private fun help(edit: Edit) {
        helping = true
        change(edit)
        helping = false
    }

    /** The text watcher reports this like something typed, so it is saved. */
    private fun change(edit: Edit) {
        field.text.replace(edit.start, edit.end, edit.text)
    }

    /** The keyboard must not go on with a word that the app has changed. */
    private inline fun withoutKeyboard(change: () -> Unit) {
        field.clearComposingText()
        change()
        context.getSystemService(InputMethodManager::class.java).restartInput(field)
    }

    /** For the buttons above the keyboard. */
    fun use(symbol: Symbol) {
        val (start, end) = field.selectionStart to field.selectionEnd
        if (start < 0) return
        val change = symbol.edit(session.text, minOf(start, end), maxOf(start, end)) ?: return
        withoutKeyboard {
            help(change.edit)
            field.setSelection(change.selectionStart, change.selectionEnd)
        }
    }

    /** One match of the search. */
    fun replace(edit: Edit) = withoutKeyboard { help(edit) }

    /** The selection and the position at the top of the screen. */
    class Place(val start: Int, val end: Int, val top: Int)

    /** The selected lines, or nothing if the user does not see that something is selected. */
    fun selection(): Pair<Int, Int> =
        if (field.isFocused) field.run { minOf(selectionStart, selectionEnd) to maxOf(selectionStart, selectionEnd) } else 0 to 0

    /** Returns how to take the change back. */
    fun rewrite(change: Rewrite): TakeBack {
        val before = Place(maxOf(field.selectionStart, 0), maxOf(field.selectionEnd, 0), session.top)
        val (start, end) = change.move(before.start) to change.move(before.end)
        // Lines that only got another order. The selected ones may not be together any more, and then something else would
        // be selected. The screen stays at its place and does not follow a line.
        val sameLength = change.edit.run { text.length == this.end - this.start }
        val torn = sameLength && end - start != before.end - before.start
        inPlace(Place(if (torn) end else start, end, if (sameLength) before.top else change.move(before.top))) { help(change.edit) }
        return TakeBack(before)
    }

    /** Takes back the last change, with the cursor and the screen as they were [before]. */
    inner class TakeBack(private val before: Place) {
        private val step = session.history.last

        /** False after any other change of the text. */
        val possible: Boolean get() = session.history.last === step

        operator fun invoke() {
            if (!possible) return
            val edit = session.history.undo(field.text) ?: return
            inPlace(before) {
                replaying = true
                change(edit)
                replaying = false
            }
        }
    }

    /** Android would scroll to the cursor. */
    private fun inPlace(place: Place, change: () -> Unit) = withoutKeyboard {
        val top = session.top
        field.still = true
        change()
        if (place.start >= 0) field.setSelection(place.start, place.end)
        field.still = true
        doOnPreDraw { field.still = false }
        invalidate()
        if (place.top != top) doOnLayout {
            session.top = place.top
            scrollToTop()
        }
    }

    /** After the user has typed a line break. */
    private fun continueLine() {
        val cursor = field.selectionStart
        if (cursor != field.selectionEnd) return
        val edit = continueLine(field.text, cursor, look?.indent == true) ?: return
        help(edit)
        field.setSelection(edit.start + edit.text.length)
    }

    // --- search --------------------------------------------------------------------------------------------------

    fun showMatch() {
        invalidate()
        val start = find.matches.getOrNull(find.current) ?: return
        reveal(start, start + find.length)
    }

    fun stopFinding(cursor: Int?, focus: Boolean) {
        invalidate()
        if (focus) field.requestFocus()
        if (cursor != null) field.setSelection(cursor)
    }

    /** The part of the text that comes into view with the next layout. */
    private var revealing: Pair<Int, Int>? = null

    /** Unlike the scrolling of Android, this also works while something else has the focus. */
    private fun reveal(start: Int, end: Int) {
        revealing = start to end
        doOnLayout {
            revealing = null
            showPart(start, end)
        }
    }

    private fun showPart(start: Int, end: Int) {
        val layout = field.layout ?: return
        val last = layout.text.length
        val row = layout.getLineForOffset(start.coerceAtMost(last))
        val (top, bottom) = layout.getLineTop(row) + field.totalPaddingTop to layout.getLineBottom(row) + field.totalPaddingTop
        if (top < scrollY || bottom > scrollY + height) scrollTo(0, top - height / 3)
        if (look?.wrap != false) return
        val visible = visibleWidth()
        val a = layout.getPrimaryHorizontal(start.coerceAtMost(last))
        val b = layout.getPrimaryHorizontal(end.coerceAtMost(last))
        val (x, x1) = minOf(a, b) to maxOf(a, b)
        if (x < field.scrollX || x1 > field.scrollX + visible) {
            val place = if (beginning > 0) x1.roundToInt() - visible + visible / 3 else x.roundToInt() - visible / 3
            field.scrollTo(place.coerceIn(sideways(layout, row..row)), 0)
        }
    }

    /** From where to where these rows can be scrolled. */
    private fun sideways(layout: Layout, rows: IntRange): IntRange =
        if (beginning > 0) minOf(floor(rows.minOf { layout.getLineLeft(it) }).toInt(), beginning)..beginning
        else 0..maxOf(ceil(rows.maxOf { layout.getLineRight(it) }).toInt() - visibleWidth(), 0)

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        field.scrolled()
        // The keyboard has come up and may hide the match.
        if (find.open && !field.isFocused && oldHeight > height) post { showMatch() }
    }

    // --- scrolling -----------------------------------------------------------------------------------------------

    private var scrollRange by mutableIntStateOf(0)
    override val canScroll get() = scrollRange > 0
    override var fraction by mutableFloatStateOf(0f)
        private set

    private fun updateFraction() {
        fraction = if (canScroll) (scrollY.toFloat() / scrollRange).coerceIn(0f, 1f) else 0f
    }

    override fun seek(fraction: Float) {
        scrollTo(0, (fraction * scrollRange).roundToInt())
        fling(0)   // Stop any previous fling here, even if the thumb was grabbed in mid-flight.
    }

    /** Shows the same part of the text after the next layout, which may have other lines. */
    private fun keepTop() {
        val top = session.top
        doOnNextLayout {
            session.top = top
            scrollToTop()
        }
    }

    private fun scrollToTop() {
        val layout = field.layout ?: return
        val line = layout.getLineForOffset(session.top.coerceIn(0, layout.text.length))
        scrollTo(0, if (line == 0) 0 else layout.getLineTop(line) + field.totalPaddingTop)
    }

    override fun onScrollChanged(left: Int, top: Int, oldLeft: Int, oldTop: Int) {
        super.onScrollChanged(left, top, oldLeft, oldTop)
        updateFraction()
        field.scrolled()
        val layout = field.layout ?: return
        session.top = layout.getLineStart(layout.getLineForVertical(top - field.totalPaddingTop))
    }

    // Without wrapping, sideways drags are handled here. The field itself would measure all lines of the text at every
    // move, and it cannot fling.
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val scroller = OverScroller(context)
    private var tracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var sideways = false

    /** Only the visible lines count, but the text never jumps back because shorter ones have come into view. */
    private fun sideways(): IntRange {
        val layout = field.layout ?: return 0..0
        val first = layout.getLineForVertical(scrollY - field.totalPaddingTop)
        val last = layout.getLineForVertical(scrollY + height - field.totalPaddingTop)
        return sideways(layout, first..last).let { minOf(it.first, startX)..maxOf(it.last, startX) }
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (look?.wrap == false) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    scroller.forceFinished(true)
                    sideways = false
                    downX = event.x
                    downY = event.y
                    startX = field.scrollX
                    tracker?.recycle()
                    tracker = VelocityTracker.obtain()
                }
                MotionEvent.ACTION_MOVE -> {
                    val x = abs(event.x - downX)
                    if (x > slop && x > abs(event.y - downY)) {
                        sideways = true
                        downX = event.x
                    }
                }
            }
            tracker?.addMovement(event)
            if (sideways) {
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
        }
        return super.onInterceptTouchEvent(event)
    }

    @SuppressLint("ClickableViewAccessibility")   // clicks go to the field
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!sideways) return super.onTouchEvent(event)
        tracker?.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE ->
                field.scrollTo((startX + downX - event.x).roundToInt().coerceIn(sideways()), 0)
            MotionEvent.ACTION_UP -> {
                val configuration = ViewConfiguration.get(context)
                tracker?.computeCurrentVelocity(1000, configuration.scaledMaximumFlingVelocity.toFloat())
                val velocity = tracker?.xVelocity ?: 0f
                if (abs(velocity) > configuration.scaledMinimumFlingVelocity) {
                    val limits = sideways()
                    scroller.fling(field.scrollX, 0, -velocity.roundToInt(), 0, limits.first, limits.last, 0, 0)
                    postInvalidateOnAnimation()
                }
                sideways = false
            }
            MotionEvent.ACTION_CANCEL -> sideways = false
        }
        return true
    }

    override fun computeScroll() {
        super.computeScroll()
        if (scroller.computeScrollOffset()) {
            field.scrollTo(scroller.currX, 0)
            postInvalidateOnAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(beforeDrawing)
        super.onDetachedFromWindow()
        keepFocusAway()
        tracker?.recycle()
        tracker = null
    }

    /**
     * If this view has the focus, Android looks for another place for it as soon as this method ends: Android 8 always,
     * newer ones while a hardware keyboard is in use. But Compose removes this view while it changes the screen, and the
     * search may need a line of a list that is not ready yet, which would stop the app.
     */
    private fun keepFocusAway() {
        val root = rootView as? ViewGroup ?: return
        val before = root.descendantFocusability
        if (before == FOCUS_BLOCK_DESCENDANTS) return
        root.descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        Handler(Looper.getMainLooper()).postAtFrontOfQueue { root.descendantFocusability = before }
    }

    // --- keyboard ------------------------------------------------------------------------------------------------

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) showKeyboard()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(beforeDrawing)
        if (hasWindowFocus()) post { showKeyboard() }
    }

    private fun showKeyboard() {
        if (!keyboardAtStart) return
        keyboardAtStart = false
        if (!field.isFocused) focusField()
        val window = context.activity()?.window ?: return
        WindowCompat.getInsetsController(window, field).show(WindowInsetsCompat.Type.ime())
    }

    fun hideKeyboard() {
        session.keyboard = false
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
    }

    fun release() = session.detach(this)

    @SuppressLint("AppCompatCustomView")   // nothing of AppCompat is used
    inner class Field(context: Context) : EditText(context) {
        /** False while the constructor of the superclass runs, which already reports a selection. */
        private val ready = true

        /** The place of the pressed box, or -1. */
        var pressed = -1

        /** The address of the pressed link. */
        private var pressedLink: String? = null
        private var pressedX = 0f
        private var pressedY = 0f

        /** Android scrolls to the cursor after every change of the text. True while it must not, until the cursor moves. */
        var still = false

        init {
            id = R.id.note_text
            isSaveEnabled = false
            background = null
            gravity = Gravity.TOP or Gravity.START
            setPadding(16.dp, 12.dp, 16.dp, 12.dp)
            setHint(R.string.note_text)
            // Kerning ends where a span begins, so the drawn text would be longer than the one that was laid out.
            fontFeatureSettings = "$NO_LIGATURES, 'kern' 0"
            inputType = inputType(capitals = false, suggestions = false)
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            // The editor works with LF. Another filter result than null would disturb the keyboard, so only a paste
            // gets one. A text with such line breaks in it, from a file with CR CR LF, has to stay as it is.
            filters = arrayOf(
                InputFilter { source, start, end, _, _, _ ->
                    val added = source.subSequence(start, end).toString()
                    if ("\r\n" in added && !showing && !replaying && !helping) added.replace("\r\n", "\n") else null
                },
            )
        }

        /** For lines with a ticked box, see [isRightToLeft]. Before Android 10, they begin on the left. */
        @RequiresApi(Build.VERSION_CODES.Q)
        override fun getTextDirectionHeuristic(): TextDirectionHeuristic {
            val usual = super.getTextDirectionHeuristic()
            // The usual ones are faster.
            return if (!ready || !mixed) usual else if (usual.isRtl("", 0, 0)) FirstLetter.OR_RIGHT else FirstLetter.OR_LEFT
        }

        private val Int.dp get() = (this * resources.displayMetrics.density).roundToInt()

        override fun onSelectionChanged(start: Int, end: Int) {
            super.onSelectionChanged(start, end)
            if (!ready || showing) return
            session.selectionStart = start
            session.selectionEnd = end
            still = false
            this@NoteEditText.invalidate()
        }

        override fun onFocusChanged(focused: Boolean, direction: Int, previous: Rect?) {
            super.onFocusChanged(focused, direction, previous)
            // A view also loses the focus when it is taken off the screen. That must not count.
            this@NoteEditText.invalidate()
            if (focused) session.focused = true else post { if (isAttachedToWindow && !isFocused) session.focused = false }
        }

        override fun onTextContextMenuItem(id: Int): Boolean {
            when (id) {
                android.R.id.undo -> undo()
                android.R.id.redo -> redo()
                // Fonts and colours of a pasted text would be visible but never saved.
                android.R.id.paste -> return super.onTextContextMenuItem(android.R.id.pasteAsPlainText)
                else -> return super.onTextContextMenuItem(id)
            }
            return true
        }

        /** Android would first ask its own undo history, which is switched off. */
        override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
            val control = event.hasModifiers(KeyEvent.META_CTRL_ON)
            val shift = event.hasModifiers(KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)
            return when {
                keyCode == KeyEvent.KEYCODE_S && control -> true.also { onSave() }
                keyCode == KeyEvent.KEYCODE_Z && control -> onTextContextMenuItem(android.R.id.undo)
                keyCode == KeyEvent.KEYCODE_Z && shift || keyCode == KeyEvent.KEYCODE_Y && control ->
                    onTextContextMenuItem(android.R.id.redo)
                else -> super.onKeyShortcut(keyCode, event)
            }
        }

        // A line break is looked for where the keyboard delivers it. Seen from the text, a pasted one is the same.
        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
            if (keyCode != KeyEvent.KEYCODE_ENTER && keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER) return super.onKeyDown(keyCode, event)
            val before = session.text
            val handled = super.onKeyDown(keyCode, event)
            if (session.text != before) continueLine()
            return handled
        }

        override fun onCreateInputConnection(info: EditorInfo): InputConnection? =
            super.onCreateInputConnection(info)?.let(::Keyboard)

        private inner class Keyboard(connection: InputConnection) : InputConnectionWrapper(connection, false) {
            override fun commitText(text: CharSequence, cursor: Int): Boolean =
                commit(text) { super.commitText(text, cursor) }

            @RequiresApi(Build.VERSION_CODES.TIRAMISU)
            override fun commitText(text: CharSequence, cursor: Int, attribute: TextAttribute?): Boolean =
                commit(text) { super.commitText(text, cursor, attribute) }

            private inline fun commit(text: CharSequence, commit: () -> Boolean): Boolean {
                // The line break can come together with the word before it, which was not finished yet.
                val composing = BaseInputConnection.getComposingSpanStart(field.text) >= 0
                val lineBreak = text.isNotEmpty() && text.indexOf('\n') == text.lastIndex && (text.length == 1 || composing)
                if (!lineBreak) return commit()
                beginBatchEdit()
                val done = commit()
                if (done) continueLine()
                endBatchEdit()
                return done
            }
        }

        // --- boxes and links -----------------------------------------------------------------------------------------------

        /**
         * A tap on a box or a link ends as a cancelled touch for the text field, which would otherwise take the focus, open the
         * keyboard and move the cursor.
         */
        @SuppressLint("ClickableViewAccessibility")   // all other clicks go to the superclass
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pressed = if (hasSelection()) -1 else boxAt(event.x, event.y)
                    pressedLink = if (hasSelection() || pressed >= 0) null else linkAt(event.x, event.y)
                    pressedX = event.x
                    pressedY = event.y
                }
                MotionEvent.ACTION_MOVE ->
                    if (abs(event.x - pressedX) > slop || abs(event.y - pressedY) > slop) {
                        pressed = -1
                        pressedLink = null
                    }
                MotionEvent.ACTION_UP -> {
                    val edit = if (pressed < 0) null else toggleTask(text, pressed)
                    val link = pressedLink
                    pressed = -1
                    pressedLink = null
                    val short = event.eventTime - event.downTime < ViewConfiguration.getLongPressTimeout()
                    if (short && (edit != null || link != null)) {
                        val cancel = MotionEvent.obtain(event).also { it.action = MotionEvent.ACTION_CANCEL }
                        super.onTouchEvent(cancel)
                        cancel.recycle()
                        if (edit != null) toggle(edit) else if (link != null) onLink(link)
                        return true
                    }
                }
                else -> {
                    pressed = -1
                    pressedLink = null
                }
            }
            return super.onTouchEvent(event)
        }

        /** Where the box at this point of the view begins, or -1. The marker and the space around it belong to it. */
        private fun boxAt(x: Float, y: Float): Int {
            val layout = layout ?: return -1
            val textY = y - totalPaddingTop
            if (textY < 0 || textY >= layout.height) return -1
            val row = layout.getLineForVertical(textY.toInt())
            val line = backdrop.lines.run { at(layout.getLineStart(row)).let { start(it) until end(it) } }
            val box = line.firstOrNull { text[it] == '[' } ?: return -1
            if (layout.getLineForOffset(box) != row || toggleTask(text, box) == null) return -1
            val edge = layout.getPrimaryHorizontal(box)
            val width = paint.measureText(text, box, box + 3) + paint.measureText(" ")
            // How far the finger is from the edge towards the text, which is on the left if the line begins on the right.
            val distance = (x - totalPaddingLeft + scrollX - edge) * if (layout.isRtlCharAt(box)) -1 else 1
            return if (distance >= minOf(0f, width - 48.dp) && distance < width) box else -1
        }

        /** The address of the link at this point. While the user types, a tap has to move the cursor, also in a link. */
        private fun linkAt(x: Float, y: Float): String? {
            if (typing || look?.backdrop?.links != true) return null
            val layout = layout ?: return null
            val textY = y - totalPaddingTop
            if (textY < 0 || textY >= layout.height) return null
            val row = layout.getLineForVertical(textY.toInt())
            val textX = x - totalPaddingLeft + scrollX
            val line = backdrop.lines.at(layout.getLineStart(row))
            return backdrop.links(line).firstOrNull {
                val (start, end) = backdrop.lines.start(line) + it.start to backdrop.lines.start(line) + it.end
                if (start >= layout.getLineEnd(row) || end <= layout.getLineStart(row)) return@firstOrNull false
                backdrop.parts(layout, row, start, end).any { (left, right) -> textX >= left && textX < right }
            }?.address
        }

        /** The cursor and the visible part of the text stay as they are. */
        private fun toggle(edit: Edit) {
            inPlace(Place(selectionStart, selectionEnd, session.top)) { help(edit) }
            playSoundEffect(SoundEffectConstants.CLICK)
        }

        /** The part of the field that was drawn last, from top to bottom. */
        private var drawn = 0..-1

        private fun visible() = this@NoteEditText.run { scrollY..scrollY + height }

        /**
         * The field is as high as the whole text, and Android would prepare all of it for drawing after every letter.
         * One screen more on both sides is enough for a while of scrolling.
         */
        override fun onDraw(canvas: Canvas) {
            val visible = visible()
            val more = visible.last - visible.first
            drawn = visible.first - more..visible.last + more
            canvas.withClip(scrollX, drawn.first, scrollX + width, drawn.last) { super.onDraw(canvas) }
        }

        fun scrolled() {
            val visible = visible()
            if (visible.first < drawn.first || visible.last > drawn.last) invalidate()
        }

        /** Android also calls this after every new layout, for example when the search bar gets higher. The match has to stay then. */
        override fun bringPointIntoView(offset: Int): Boolean =
            !still && !(find.open && !isFocused) && super.bringPointIntoView(offset)
    }

    private companion object {
        /** Enough for 400 columns. After that, Android uses its own stops. */
        const val TAB_STOPS = 50
    }
}

/** The first letter of a line decides, and without a letter [right]. */
private enum class FirstLetter(private val right: Boolean) : TextDirectionHeuristic {
    OR_LEFT(false), OR_RIGHT(true);

    override fun isRtl(text: CharSequence, start: Int, count: Int) = isRightToLeft(text, start, start + count) ?: right
    override fun isRtl(text: CharArray, start: Int, count: Int) = isRtl(CharBuffer.wrap(text), start, count)
}

private fun inputType(capitals: Boolean, suggestions: Boolean): Int =
    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
        (if (capitals) InputType.TYPE_TEXT_FLAG_CAP_SENTENCES else 0) or
        if (suggestions) InputType.TYPE_TEXT_FLAG_AUTO_CORRECT else InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
