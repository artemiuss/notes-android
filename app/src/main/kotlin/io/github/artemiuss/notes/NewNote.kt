package io.github.artemiuss.notes

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.RemoteViews
import io.github.artemiuss.notes.ui.Editors

/**
 * Opens an empty note from the home screen: from the widget or from the menu of the app icon. Shows nothing by itself,
 * for the same reasons as [ShareActivity]. While the app is locked, the note opens after the unlock.
 */
class NewNoteActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finish()
        val fromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !fromRecents) {
            Editors.of(application as App).begin(getString(R.string.new_note_name))
        }
        startActivity(openNotes(this))
    }
}

/** The same intent as from the launcher, so that Android recognises the task. */
internal fun openNotes(context: Context): Intent = Intent.makeMainActivity(ComponentName(context, MainActivity::class.java))
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

/** Two buttons and no notes: a widget is visible to everybody who sees the phone, whether the app is locked or not. */
class NewNoteWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = RemoteViews(context.packageName, R.layout.widget)
        fun start(intent: Intent) = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        views.setOnClickPendingIntent(R.id.widget_notes, start(openNotes(context)))
        views.setOnClickPendingIntent(
            R.id.widget_new,
            start(Intent(context, NewNoteActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)),
        )
        manager.updateAppWidget(ids, views)
    }
}
