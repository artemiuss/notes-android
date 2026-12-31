package io.github.artemiuss.notes.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.view.View
import android.widget.EditText
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.ui.Samples.connected
import io.github.artemiuss.notes.ui.Samples.fill
import io.github.artemiuss.notes.ui.Samples.removals
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.test.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * What people need who use a screen reader, see badly or have shaky hands, on every main screen:
 *
 * - everything that can be tapped has a name, and every switch says in words whether it is on;
 * - it can be hit on an area of 48 dp by 48 dp, without its neighbour getting the tap;
 * - texts differ enough from what is behind them: 4.5 to 1, and 3 to 1 for large texts (WCAG 2.2, level AA). Disabled
 *   buttons are not included, as in WCAG.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class AccessibilityTest(private val language: String, private val dark: Boolean, private val large: Boolean) : AppTest() {
    private val problems = sortedSetOf<String>()

    @Before
    fun look() {
        RuntimeEnvironment.setQualifiers("+$language-${if (dark) "night" else "notnight"}")
        RuntimeEnvironment.setFontScale(if (large) 1.5f else 1f)
    }

    @Test
    fun `the main screens`() {
        services.fill()
        services.connected()
        start()
        waitFor("Serves 4")
        waitFor("Kitchen 120")
        check("list")
        tapIcon(R.string.more_options)
        check("list menu")
        tap(R.string.trash)
        waitFor("Shopping list.md")
        check("trash")
        tapIcon(R.string.back)
        tapIcon(R.string.search)
        compose.onNode(hasSetTextAction()).performTextInput(if (language == "ru") "ОГОРОД" else "DAYS")
        waitUntil { !isShown("Lentil soup.md") }
        check("search")
        tapIcon(R.string.close_search)

        tap("Lentil soup.md")
        field { it.requestFocus() }
        showKeyboard()
        field { checkField(it) }
        waitUntil { compose.onAllNodes(hasContentDescription(text(R.string.symbol_task))).fetchSemanticsNodes().isNotEmpty() }
        check("editor")
        showKeyboard(false)
        tapIcon(R.string.more_options)
        check("editor menu")
        tap(R.string.rename)
        check("rename")
        tap(R.string.cancel)
        field { it.append("!") }
        tapIcon(R.string.back)
        check("question")
        tap(R.string.save)
        tap(Samples.COPY_NAME)
        waitFor(text(R.string.got_it))
        check("conflict")
        tap(R.string.compare)
        waitFor(text(R.string.compare_from_drive))
        check("comparison")
        tapIcon(R.string.back)
        tapIcon(R.string.back)

        tapIcon(resources.getQuantityString(R.plurals.sync_attention, 2, 2))
        waitFor(text(R.string.upload_again))
        check("sync")
        tapIcon(R.string.back)
        assertProblems()
    }

    @Test
    fun `the formatted view and the settings`() {
        services.fill()
        services.connected()
        start()
        tap("Lentil soup.md")
        field { }
        if (large) {
            tapIcon(R.string.more_options)
            tap(R.string.read_note)
        } else tapIcon(R.string.read_note)
        waitFor("Ingredients")
        check("formatted view")
        tapIcon(R.string.back)
        tapIcon(R.string.more_options)
        tap(R.string.settings)
        waitFor(text(R.string.account))
        check("settings")
        for (row in listOf(R.string.font_sample, R.string.app_lock, R.string.licenses)) {
            node(text(row)).performScrollTo()
            check("settings")
        }
        tap(R.string.licenses)
        check("licenses")
        assertProblems()
    }

    @Test
    fun `without Drive, and with problems`() {
        start()
        waitFor(text(R.string.no_notes))
        check("empty list")
        tap(R.string.connect)
        check("sign-in")
        tapIcon(R.string.back)
        services.fill()
        services.connected()
        services.removals()
        waitFor(text(R.string.decide))
        check("list with a warning")
        tap(R.string.decide)
        waitFor(text(R.string.keep_and_upload))
        check("sync with a question")
        assertProblems()
    }

    private fun assertProblems() = assertEquals("", problems.joinToString("\n"))

    private fun check(screen: String) {
        compose.waitForIdle()
        // A menu or a question lies above the rest and is the only thing that can be used then.
        val top = compose.onAllNodes(isRoot()).fetchSemanticsNodes().last().root
        checkTargets(screen, compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().filter { it.root === top })
        checkContrast(screen, compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().single { it.root === top })
    }

    // --- names and sizes ---

    private fun checkTargets(screen: String, all: List<SemanticsNode>) {
        val nodes = all.filter { SemanticsProperties.Disabled !in it.config }
        for (node in nodes) if (node.label().isEmpty()) problems += "$screen: no name for something at ${node.boundsInRoot}"
        // TalkBack 16.0 is silent when a switch without it is turned.
        for (node in nodes) if (node.config.getOrNull(SemanticsProperties.Role) == Role.Switch &&
            node.config.getOrNull(SemanticsProperties.StateDescription).isNullOrEmpty()) problems += "$screen: no state in words for ${node.label()}"
        // Half of a row at the edge of a list is small, but the list can be scrolled.
        val whole = nodes.filter { node -> node.boundsInRoot.run { width >= node.size.width - 1 && height >= node.size.height - 1 } }
        for (node in whole) {
            val density = node.layoutInfo.density
            var (width, height) = node.touchBoundsInRoot.run { width to height }
            // Compose makes the area of a small button larger than the button, also over the next one.
            // What scrolls can be below something that does not. Then only the upper one is there.
            for (other in whole) if (other !== node && node.scrolling() == other.scrolling() && !(node inside other) && !(other inside node)) {
                val common = node.touchBoundsInRoot.intersect(other.touchBoundsInRoot)
                if (common.width <= 0 || common.height <= 0) continue
                if (common.width < common.height) width -= common.width else height -= common.height
            }
            val smallest = with(density) { min(width, height).toDp().value }
            val needed = if (screen in EDITORS && node.label() in toolbar()) TOOLBAR else TARGET
            if (smallest < needed - 0.5f) problems += "$screen: only ${smallest.toInt()} dp for “${node.label().take(40)}”"
        }
    }

    private infix fun SemanticsNode.inside(other: SemanticsNode): Boolean = generateSequence(parent) { it.parent }.any { it.id == other.id }

    /** The ID of what it scrolls with. */
    private fun SemanticsNode.scrolling(): Int? =
        generateSequence(parent) { it.parent }.firstOrNull { SemanticsProperties.VerticalScrollAxisRange in it.config }?.id

    private fun SemanticsNode.label(): String = listOf(
        config.getOrNull(SemanticsProperties.ContentDescription).orEmpty(),
        config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text },
        listOfNotNull(config.getOrNull(SemanticsProperties.EditableText)?.text),
    ).flatten().filter { it.isNotBlank() }.joinToString(" ")

    /** Closer together than usual, because the name of the note needs the room: see EditorScreen. */
    private fun toolbar() = listOf(R.string.read_note, R.string.edit_note, R.string.undo, R.string.redo, R.string.save, R.string.more_options)
        .map { text(it) }

    // --- colours ---

    private fun checkContrast(screen: String, root: SemanticsNode) {
        val picture = picture((root.root as ViewRootForTest).view)
        for (node in root.withChildren()) checkContrast(screen, node, picture)
    }

    private fun picture(view: View): Bitmap =
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

    private fun checkContrast(screen: String, node: SemanticsNode, picture: Bitmap) {
        val layouts = mutableListOf<TextLayoutResult>()
        if (node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts) != true) return
        val layout = layouts.first()
        val disabled = generateSequence(node) { it.parent }.any { SemanticsProperties.Disabled in it.config }
        val behind = background(picture, node.boundsInRoot)
        if (disabled || layout.layoutInput.text.isBlank() || behind == null) return
        val style = layout.layoutInput.style
        val colors = listOf(style.color) + layout.layoutInput.text.spanStyles.map { it.item.color }
        val size = with(layout.layoutInput.density) { style.fontSize.toDp().value / fontScale }
        val needed = if (size >= 24 || size >= 18.66f && (style.fontWeight ?: FontWeight.Normal) >= FontWeight.Bold) 3f else 4.5f
        for (color in colors.filter { it != Color.Unspecified }.toSet()) {
            val contrast = contrast(color, behind)
            if (contrast < needed) problems += "$screen: contrast %.1f for “${layout.layoutInput.text.take(40)}”".format(Locale.ROOT, contrast)
        }
    }

    private fun checkField(field: EditText) {
        val behind = background(picture(field.rootView), null)!!
        val marks = field.text.getSpans(0, field.length(), CharacterStyle::class.java).mapNotNull { span ->
            TextPaint().apply { color = 0 }.also(span::updateDrawState).color.takeIf { it != 0 }?.let { "Markdown" to it }
        }
        for ((what, color) in listOf("text" to field.currentTextColor, "hint" to field.currentHintTextColor) + marks) {
            val contrast = contrast(Color(color), behind)
            if (contrast < 4.5f) problems += "editor: contrast %.1f for the $what".format(Locale.ROOT, contrast)
        }
    }

    /** The most frequent colour. Letters cover much less than half of their place. */
    private fun background(picture: Bitmap, place: Rect?): Color? {
        val area = place?.intersect(Rect(0f, 0f, picture.width.toFloat(), picture.height.toFloat()))
            ?: Rect(0f, 0f, picture.width.toFloat(), picture.height.toFloat())
        val (width, height) = area.width.toInt() to area.height.toInt()
        if (width <= 0 || height <= 0) return null
        val pixels = IntArray(width * height)
        picture.getPixels(pixels, 0, width, area.left.toInt(), area.top.toInt(), width, height)
        return Color(pixels.toList().groupingBy { it }.eachCount().maxBy { it.value }.key)
    }

    private fun contrast(color: Color, behind: Color): Float {
        val (a, b) = color.compositeOver(behind).luminance() to behind.luminance()
        return (max(a, b) + 0.05f) / (min(a, b) + 0.05f)
    }

    private fun SemanticsNode.withChildren(): Sequence<SemanticsNode> = sequenceOf(this) + children.asSequence().flatMap { it.withChildren() }

    companion object {
        private const val TARGET = 48f
        private const val TOOLBAR = 40f
        private val EDITORS = setOf("editor", "conflict", "formatted view")

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1} large={2}")
        fun looks(): List<Array<Any>> = listOf(arrayOf("en", false, false), arrayOf("en", true, false), arrayOf("ru", false, true))
    }
}
