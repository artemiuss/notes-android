package io.github.artemiuss.notes.widget

import android.app.Application
import android.appwidget.AppWidgetHostView
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.artemiuss.notes.R
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** All looks of the widget on one picture. See ScreenshotTest for how to write the images. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "w800dp-h1000dp-xhdpi")
class NoteWidgetScreenshotTest(private val name: String, private val qualifiers: String, private val scale: Float) {
    @Test
    fun widgets() {
        RuntimeEnvironment.setQualifiers(qualifiers)
        RuntimeEnvironment.setFontScale(scale)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val density = activity.resources.displayMetrics.density
        val russian = name.startsWith("ru")
        val list = when {
            russian -> "## Рынок\n- [ ] Молоко, 2 л\n- [x] Хлеб\n- [ ] **Помидоры**, лучше розовые, если они будут, иначе черри\n  - [ ] и базилик\n\nСпросить про `сыр`"
            name == "rtl" -> "## السوق\n- [ ] حليب\n- [x] خبز\n- [ ] **طماطم**\n  - [ ] Basil\n\n1. واحد\n- Plain"
            else -> "## Market\n- [ ] Milk, 2 l\n- [x] Bread\n- [ ] **Tomatoes**, the pink ones if there are any, otherwise cherry tomatoes\n  - [ ] and basil\n\nAsk about the `cheese`"
        }
        val other = "1. One\n2. Two *or* more\n   - nested\n> Quote\n```\nval code = 1\n```\n---\nhttps://example.com/a_b\n\n" + "more\n".repeat(200)
        val title = if (russian) "Список покупок.md" else "Shopping list with a very long name.md"
        fun shown(text: String) = WidgetContent.Shown("id", title, "hash", widgetLines(text, true), true)
        val looks = listOf(
            widgetViews(activity, 1, shown(list), null),
            widgetViews(activity, 1, shown(other).let { it.copy(lines = it.lines!!.take(8) + it.lines.last()) }, null),
            widgetViews(activity, 1, shown(list), R.string.widget_not_saved),
            RemoteViews(activity.packageName, R.layout.note_widget_preview),
            widgetViews(activity, 1, WidgetContent.Locked, null),
            widgetViews(activity, 1, WidgetContent.Gone, null),
            widgetViews(activity, 1, shown(""), null),
            widgetViews(activity, 1, shown("").copy(lines = null), null),
        )
        val screen = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF7A8FA0.toInt()) }
        for (pair in looks.chunked(2)) {
            val row = LinearLayout(activity)
            for (views in pair) {
                // The theme that a home screen gives a widget.
                val host = AppWidgetHostView(ContextThemeWrapper(activity, android.R.style.Theme_DeviceDefault_DayNight))
                host.addView(views.apply(activity, host))
                val height = if (looks.indexOf(views) < 4) 300 else 130
                row.addView(host, LinearLayout.LayoutParams((300 * density).toInt(), (height * density).toInt()).apply { setMargins(24, 16, 24, 16) })
            }
            screen.addView(row)
        }
        activity.setContentView(FrameLayout(activity).apply { addView(screen, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT) })
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        (screen as View).captureRoboImage("build/outputs/roborazzi/widget-$name.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun looks() = listOf(
            arrayOf<Any>("en-light", "+en-notnight", 1f),
            arrayOf<Any>("en-dark", "+en-night", 1f),
            arrayOf<Any>("en-light-large", "+en-notnight", 1.5f),
            arrayOf<Any>("ru-dark", "+ru-night", 1f),
            arrayOf<Any>("rtl", "+ar-ldrtl-notnight", 1f),
        )
    }
}
