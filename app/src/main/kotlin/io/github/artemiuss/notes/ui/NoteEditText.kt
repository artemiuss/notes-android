package io.github.artemiuss.notes.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextWatcher
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.OverScroller
import android.widget.ScrollView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.doOnNextLayout
import io.github.artemiuss.notes.R
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * The text field of the editor. A platform EditText, because it lays out only the paragraph that changed. The text
 * field of Compose lays out the whole text after every keystroke, which is too slow for the longest notes.
 */
@Composable
internal fun NoteTextField(session: EditorSession, settings: Settings, focus: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    key(session, dark) {
        AndroidView(
            factory = { NoteEditText(it, dark, session, focus) },
            modifier = modifier.fillMaxSize(),
            update = {
                it.look = NoteEditText.Look(
                    settings.fontSize, settings.typeface, settings.wrapLines,
                    colors.onSurface.toArgb(), colors.onSurfaceVariant.toArgb(),
                )
            },
            onRelease = { it.release() },
        )
    }
}

@SuppressLint("ViewConstructor")   // never inflated
internal class NoteEditText(
    context: Context,
    dark: Boolean,
    private val session: EditorSession,
    isNew: Boolean,
) : ScrollView(ContextThemeWrapper(context, if (dark) R.style.Theme_Notes_Editor_Dark else R.style.Theme_Notes_Editor_Light)),
    EditorSession.Screen {

    data class Look(val fontSize: Int, val typeface: NoteTypeface, val wrap: Boolean, val color: Int, val hintColor: Int)

    /** True while the text on the screen is replaced by the app and not by the user. */
    private var showing = false

    /** The field gets the focus if it had it before the activity was recreated, for example by a rotation. */
    private val focusAtStart = isNew || session.focused
    private var keyboardAtStart = isNew || session.focused && session.keyboard

    val field = Field(this.context)

    /** None of this touches the text, so nothing counts as typed. */
    var look: Look? = null
        set(value) {
            if (value == null || value == field) return
            field = value
            apply(value)
        }

    init {
        isFillViewport = true
        // Without this, the field would get the focus, and with it the keyboard, as soon as the note is opened.
        isFocusableInTouchMode = true
        descendantFocusability = FOCUS_BEFORE_DESCENDANTS
        // The view must not write the text into the saved state, whose size is limited.
        isSaveFromParentEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        addView(field, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        session.attach(this)
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(text: Editable) {
                if (!showing) session.typed(text.toString())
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

    /** Uses setText, because it also clears the undo history: undoing must not bring back the text before a sync. */
    override fun show(text: String, selectionStart: Int, selectionEnd: Int) {
        showing = true
        field.setText(SpannableString(text).also(::addTabStops))
        field.setSelection(selectionStart.coerceIn(0, text.length), selectionEnd.coerceIn(0, text.length))
        showing = false
        if (isLaidOut) keepTop()
    }

    private fun apply(look: Look) {
        field.setTextColor(look.color)
        field.setHintTextColor(look.hintColor)
        field.setTextSize(TypedValue.COMPLEX_UNIT_SP, look.fontSize.toFloat())
        field.typeface = look.typeface.load(context)
        field.setLineSpacing(field.textSize * LINE_HEIGHT - field.paint.getFontMetricsInt(null), 1f)
        addTabStops(field.text)
        // Not a HorizontalScrollView: with it, the whole text would be laid out again after every keystroke. This way
        // the field has one very wide layout, of which only the changed line is updated.
        field.setHorizontallyScrolling(!look.wrap)
        if (look.wrap) field.scrollTo(0, 0)
        if (isLaidOut) keepTop()
    }

    private fun addTabStops(text: Spannable) {
        text.getSpans(0, text.length, TabStop::class.java).forEach(text::removeSpan)
        val width = tabWidth(field.paint)
        for (i in 1..TAB_STOPS) {
            text.setSpan(TabStop(ceil(width * i).toInt()), 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
    }

    // --- scrolling -----------------------------------------------------------------------------------------------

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
    private fun sidewaysLimit(): Int {
        val layout = field.layout ?: return 0
        val first = layout.getLineForVertical(scrollY - field.totalPaddingTop)
        val last = layout.getLineForVertical(scrollY + height - field.totalPaddingTop)
        val longest = (first..last).maxOf { layout.getLineRight(it) }
        val visible = field.width - field.totalPaddingLeft - field.totalPaddingRight
        return maxOf(ceil(longest).toInt() - visible, startX, 0)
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
                field.scrollTo((startX + downX - event.x).roundToInt().coerceIn(0, sidewaysLimit()), 0)
            MotionEvent.ACTION_UP -> {
                val configuration = ViewConfiguration.get(context)
                tracker?.computeCurrentVelocity(1000, configuration.scaledMaximumFlingVelocity.toFloat())
                val velocity = tracker?.xVelocity ?: 0f
                if (abs(velocity) > configuration.scaledMinimumFlingVelocity) {
                    scroller.fling(field.scrollX, 0, -velocity.roundToInt(), 0, 0, sidewaysLimit(), 0, 0)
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
        super.onDetachedFromWindow()
        tracker?.recycle()
        tracker = null
    }

    // --- keyboard ------------------------------------------------------------------------------------------------

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) showKeyboard()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (hasWindowFocus()) post { showKeyboard() }
    }

    private fun showKeyboard() {
        if (!keyboardAtStart) return
        keyboardAtStart = false
        if (!field.isFocused) focusField()
        val window = context.activity()?.window ?: return
        WindowCompat.getInsetsController(window, field).show(WindowInsetsCompat.Type.ime())
    }

    fun release() = session.detach(this)

    @SuppressLint("AppCompatCustomView")   // nothing of AppCompat is used
    inner class Field(context: Context) : EditText(context) {
        /** False while the constructor of the superclass runs, which already reports a selection. */
        private val ready = true

        init {
            id = R.id.note_text
            isSaveEnabled = false
            background = null
            gravity = Gravity.TOP or Gravity.START
            setPadding(16.dp, 12.dp, 16.dp, 12.dp)
            setHint(R.string.note_text)
            fontFeatureSettings = NO_LIGATURES
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            // The editor works with LF. Another filter result than null would disturb the keyboard, so only a paste
            // gets one.
            filters = arrayOf(
                InputFilter { source, start, end, _, _, _ ->
                    val added = source.subSequence(start, end).toString()
                    if ("\r\n" in added) added.replace("\r\n", "\n") else null
                },
            )
        }

        private val Int.dp get() = (this * resources.displayMetrics.density).roundToInt()

        override fun onSelectionChanged(start: Int, end: Int) {
            super.onSelectionChanged(start, end)
            if (!ready || showing) return
            session.selectionStart = start
            session.selectionEnd = end
        }

        override fun onFocusChanged(focused: Boolean, direction: Int, previous: Rect?) {
            super.onFocusChanged(focused, direction, previous)
            // A view also loses the focus when it is taken off the screen. That must not count.
            if (focused) session.focused = true else post { if (isAttachedToWindow && !isFocused) session.focused = false }
        }

        /** Fonts and colours of a pasted text would be visible but never saved. */
        override fun onTextContextMenuItem(id: Int): Boolean =
            super.onTextContextMenuItem(if (id == android.R.id.paste) android.R.id.pasteAsPlainText else id)
    }

    private companion object {
        /** Enough for 400 columns. After that, Android uses its own stops. */
        const val TAB_STOPS = 50
    }
}
