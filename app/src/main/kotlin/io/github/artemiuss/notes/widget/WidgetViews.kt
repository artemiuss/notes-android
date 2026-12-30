package io.github.artemiuss.notes.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.StringRes
import androidx.core.net.toUri
import io.github.artemiuss.notes.NewNoteActivity
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.openNotes
import io.github.artemiuss.notes.ui.RichText

// Colours and fixed texts are resources and not values, so that the home screen follows the dark theme, the font size and
// the language of the phone by itself.

internal fun widgetViews(context: Context, widget: Int, content: WidgetContent, @StringRes notice: Int?): RemoteViews =
    when (content) {
        WidgetContent.Locked -> RemoteViews(context.packageName, R.layout.note_widget_locked).apply {
            setOnClickPendingIntent(android.R.id.background, activity(context, 0, openNotes(context)))
        }
        WidgetContent.NotChosen -> message(context, R.string.widget_choose, choose(context, widget))
        WidgetContent.Gone -> message(context, R.string.widget_gone, choose(context, widget))
        WidgetContent.Unreadable -> message(context, R.string.widget_unreadable, activity(context, 0, openNotes(context)))
        is WidgetContent.Shown -> note(context, widget, content, notice)
    }

private fun message(context: Context, @StringRes text: Int, onClick: PendingIntent) =
    RemoteViews(context.packageName, R.layout.note_widget_message).apply {
        setInt(R.id.widget_message, "setText", text)
        setOnClickPendingIntent(android.R.id.background, onClick)
    }

private fun note(context: Context, widget: Int, content: WidgetContent.Shown, @StringRes notice: Int?) =
    RemoteViews(context.packageName, R.layout.note_widget).apply {
        setTextViewText(R.id.widget_name, content.name)
        val open = activity(context, 0, NoteWidgetTap.intent(context, widget, content.noteId))
        setOnClickPendingIntent(android.R.id.background, open)
        setOnClickPendingIntent(R.id.widget_name, open)
        setOnClickPendingIntent(
            R.id.widget_new,
            activity(context, 0, Intent(context, NewNoteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)),
        )
        setViewVisibility(R.id.widget_notice, if (notice == null) View.GONE else View.VISIBLE)
        if (notice != null) setInt(R.id.widget_notice, "setText", notice)
        val instead = when {
            content.lines == null -> R.string.state_damaged
            content.lines.isEmpty() -> R.string.widget_empty
            else -> null
        }
        setViewVisibility(R.id.widget_message, if (instead == null) View.GONE else View.VISIBLE)
        setViewVisibility(R.id.widget_lines, if (instead == null) View.VISIBLE else View.GONE)
        if (instead != null) setInt(R.id.widget_message, "setText", instead)
        setLines(context, widget, content)
        // The entries of a list can only add something to one common intent, so it has to be mutable. It names its
        // target and its note, which cannot be changed by that.
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val tap = NoteWidgetTap.intent(context, widget, content.noteId)
        setPendingIntentTemplate(R.id.widget_lines, PendingIntent.getActivity(context, 1, tap, mutable))
    }

/** Before Android 12, the home screen fetches the lines one by one from [NoteWidgetLines]. */
private fun RemoteViews.setLines(context: Context, widget: Int, content: WidgetContent.Shown) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        // Android compares only the address of the two intents, not the number in it.
        val service = Intent(context, NoteWidgetLines::class.java).setData("widget:$widget".toUri())
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget)
        @Suppress("DEPRECATION")
        return setRemoteAdapter(R.id.widget_lines, service)
    }
    val items = RemoteViews.RemoteCollectionItems.Builder().setViewTypeCount(WidgetLine.Kind.entries.size)
    content.lines.orEmpty().forEachIndexed { index, line -> items.addItem(index.toLong(), lineViews(context, content, line)) }
    setRemoteAdapter(R.id.widget_lines, items.build())
}

/** A view is used again for other lines of the same kind, so everything is set each time. */
internal fun lineViews(context: Context, content: WidgetContent.Shown, line: WidgetLine): RemoteViews {
    val layout = when (line.kind) {
        WidgetLine.Kind.TEXT -> R.layout.note_widget_text
        WidgetLine.Kind.HEADING -> R.layout.note_widget_heading
        WidgetLine.Kind.OPEN -> R.layout.note_widget_box_open
        WidgetLine.Kind.DONE -> R.layout.note_widget_box_done
        WidgetLine.Kind.CODE -> R.layout.note_widget_code
        WidgetLine.Kind.GAP -> R.layout.note_widget_gap
        WidgetLine.Kind.END -> R.layout.note_widget_end
    }
    val views = RemoteViews(context.packageName, layout)
    views.setOnClickFillInIntent(R.id.widget_line, Intent())
    if (line.kind == WidgetLine.Kind.GAP || line.kind == WidgetLine.Kind.END) return views
    views.setTextViewText(R.id.widget_text, spanned(line.text))
    if (line.kind != WidgetLine.Kind.CODE) views.setTextViewText(R.id.widget_marker, line.marker)
    if (line.box >= 0) {
        views.setOnClickFillInIntent(R.id.widget_box, if (content.canTick) NoteWidgetTap.box(content.text, line.box) else Intent())
    }
    return views
}

private fun spanned(text: RichText): CharSequence {
    if (text.spans.isEmpty()) return text.text
    val result = SpannableString(text.text)
    for (span in text.spans) {
        val look: Any = when (span.style) {
            RichText.Style.BOLD -> StyleSpan(Typeface.BOLD)
            RichText.Style.ITALIC -> StyleSpan(Typeface.ITALIC)
            RichText.Style.STRIKETHROUGH -> StrikethroughSpan()
            RichText.Style.CODE -> TypefaceSpan("monospace")
            RichText.Style.LINK, RichText.Style.MUTED -> continue
        }
        result.setSpan(look, span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return result
}

private fun activity(context: Context, request: Int, intent: Intent): PendingIntent =
    PendingIntent.getActivity(context, request, intent, PendingIntent.FLAG_IMMUTABLE)

private fun choose(context: Context, widget: Int): PendingIntent {
    val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).setClass(context, ChooseNoteActivity::class.java)
        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    // Android does not compare the extras, so the number of the widget keeps the intents apart.
    return activity(context, widget, intent)
}
