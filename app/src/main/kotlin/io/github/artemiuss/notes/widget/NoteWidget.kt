package io.github.artemiuss.notes.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import io.github.artemiuss.notes.App
import io.github.artemiuss.notes.PhoneScreenLock
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.openNotes
import io.github.artemiuss.notes.sync.TextHash
import io.github.artemiuss.notes.ui.ChooseNote
import io.github.artemiuss.notes.ui.Editors
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

// Home screens and pending intents remember the names of these classes, so they must not be renamed or moved.

private val Context.app get() = applicationContext as App

/** A widget with the text of one note. Android calls it after a start of the phone and after an update of the app. */
class NoteWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        work(context) { refresh(ids, force = true) }

    override fun onDeleted(context: Context, ids: IntArray) = work(context) { removed(ids) }

    /**
     * The home screen came from a backup. On a new phone, the app does not know the old numbers, because its data is not
     * in the backup, and the widgets ask for a note.
     */
    override fun onRestored(context: Context, old: IntArray, new: IntArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val manager = AppWidgetManager.getInstance(context)
            val restored = Bundle().apply { putBoolean(AppWidgetManager.OPTION_APPWIDGET_RESTORE_COMPLETED, true) }
            for (id in new) manager.updateAppWidgetOptions(id, restored)
        }
        work(context) { renumbered(old, new) }
    }

    private fun work(context: Context, block: suspend NoteWidgets.() -> Unit) {
        val app = context.app
        val pending: PendingResult? = goAsync()
        app.appScope.launch {
            try {
                app.widgets.block()
            } finally {
                pending?.finish()
            }
        }
    }
}

/**
 * A tap on the note in a widget. The lines of a list can only start one kind of component, and only an activity may
 * open another one, so this one is for both: it ticks a box without showing anything, or opens the note.
 */
class NoteWidgetTap : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finish()
        val fromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState != null || fromRecents) return
        val address = intent.data?.schemeSpecificPart.orEmpty()
        val widget = address.substringBefore('/').toIntOrNull() ?: return
        val noteId = address.substringAfter('/', "").ifEmpty { return }
        val seen = intent.getStringExtra(SEEN)
        val at = intent.getIntExtra(AT, -1)
        if (seen != null && at >= 0) return app.widgets.tick(widget, noteId, seen, at)
        Editors.of(app).request(noteId)
        startActivity(openNotes(this))
    }

    internal companion object {
        private const val SEEN = "seen"
        private const val AT = "at"

        /** The address keeps the intents of two notes apart, and nothing that a line adds can change it. */
        fun intent(context: Context, widget: Int, noteId: String): Intent =
            Intent(context, NoteWidgetTap::class.java).setData("widget:$widget/$noteId".toUri())
                // A task for each tap, because Android would take the second of two quick ones for the first.
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)

        /** What a box adds to the intent of its widget. */
        fun box(seen: TextHash, at: Int): Intent = Intent().putExtra(SEEN, seen).putExtra(AT, at)
    }
}

/** The lines of a widget before Android 12. Only the system may use it. */
class NoteWidgetLines : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        Lines(applicationContext, intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID))

    private class Lines(private val context: Context, private val widget: Int) : RemoteViewsFactory {
        private var content: WidgetContent.Shown? = null

        override fun onCreate() {}

        /** Runs in the background. It reads everything again, also whether the app is locked. */
        override fun onDataSetChanged() {
            content = runBlocking { context.app.widgets.read(widget) } as? WidgetContent.Shown
        }

        override fun onDestroy() {}

        override fun getCount(): Int = content?.lines?.size ?: 0

        override fun getViewAt(position: Int): RemoteViews {
            val content = content
            val line = content?.lines?.getOrNull(position) ?: return loadingView
            return lineViews(context, content, line)
        }

        override fun getLoadingView() = RemoteViews(context.packageName, R.layout.note_widget_gap)

        override fun getViewTypeCount(): Int = WidgetLine.Kind.entries.size

        override fun getItemId(position: Int): Long = position.toLong()

        override fun hasStableIds(): Boolean = false
    }
}

/** Asks which note a widget shows, when it is added and whenever the user wants another one. */
class ChooseNoteActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val widget = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget)
        setResult(RESULT_CANCELED, result)   // unless a note is chosen, a new widget disappears again
        val screenLock = PhoneScreenLock(this, app.lock::answered)
        if (!app.widgets.exists(widget)) return finish()
        setContent {
            ChooseNote(app, app.settings, app.lock, screenLock, onClose = ::finish) { note, onFailure ->
                lifecycleScope.launch {
                    if (!app.widgets.choose(widget, note.id)) return@launch onFailure()
                    setResult(RESULT_OK, result)
                    finish()
                }
            }
        }
    }
}
