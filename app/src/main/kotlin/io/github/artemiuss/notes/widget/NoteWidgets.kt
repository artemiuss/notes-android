package io.github.artemiuss.notes.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import androidx.annotation.StringRes
import io.github.artemiuss.notes.AppServices
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.DamagedTextException
import io.github.artemiuss.notes.sync.TextHash
import io.github.artemiuss.notes.ui.Editors
import io.github.artemiuss.notes.ui.SettingsStore
import io.github.artemiuss.notes.ui.TextFormat
import io.github.artemiuss.notes.ui.Ticked
import java.io.IOException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal sealed interface WidgetContent {
    /** The app lock is on. Nothing in the widget may come from a note. */
    data object Locked : WidgetContent
    data object NotChosen : WidgetContent

    /** The note is in the trash, or it was never on this phone. */
    data object Gone : WidgetContent
    data object Unreadable : WidgetContent

    /** [lines] is null if the text is damaged. [canTick] is false for a file that the app must not write. */
    data class Shown(
        val noteId: String,
        val name: String,
        val text: TextHash,
        val lines: List<WidgetLine>?,
        val canTick: Boolean,
    ) : WidgetContent
}

/**
 * Keeps the widgets up to date and carries out the taps on them. There is one instance per process.
 *
 * Nothing wakes the phone for a widget: a note can only change while the app or its background sync is running, and then
 * the change arrives here through the database.
 */
class NoteWidgets(
    private val context: Context,
    private val services: AppServices,
    private val settings: SettingsStore,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val chosen = WidgetNotes(context)

    /** Null on a device without widgets. */
    private val manager: AppWidgetManager? = context.getSystemService(AppWidgetManager::class.java)

    /** Held from reading the lock until the widget is sent, so that an old text cannot overtake "Locked". */
    private val mutex = Mutex()
    private val shown = HashMap<Int, WidgetContent>()

    @Volatile
    private var hidden = false

    private fun all(): IntArray = manager?.getAppWidgetIds(ComponentName(context, NoteWidget::class.java)) ?: IntArray(0)

    /** Whether Android knows it as a widget with a note. */
    fun exists(widget: Int): Boolean = widget in all()

    /** The first round also repairs what was missed when the process ended too early. */
    fun start() {
        services.appScope.launch {
            // Only signs to look. A sync can repair a damaged text without changing the note.
            merge(
                services.feed.notes.map { notes -> notes.map { Triple(it.id, it.name, it.text) } }.distinctUntilChanged()
                    .catch { if (it is IOException) emit(emptyList()) else throw it },
                services.sync.status.map { it.lastRunAt }.distinctUntilChanged(),
                settings.settings.map { it.appLock }.distinctUntilChanged(),
            ).conflate().collect { refresh() }
        }
    }

    /** Without [force], widgets that already show the right thing are left alone. */
    suspend fun refresh(widgets: IntArray = all(), force: Boolean = false, @StringRes notice: Int? = null) {
        if (widgets.isEmpty()) return
        withContext(io) {
            mutex.withLock {
                for (widget in widgets) {
                    val before = shown[widget]
                    val content = read(widget, before)
                    if (force || content != before) send(widget, content, notice)
                }
            }
        }
    }

    private fun send(widget: Int, content: WidgetContent, @StringRes notice: Int?) {
        shown.remove(widget)
        try {
            manager?.updateAppWidget(widget, widgetViews(context, widget, content, notice))
            @Suppress("DEPRECATION")   // The other way does not exist before Android 12. See setLines.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) manager?.notifyAppWidgetViewDataChanged(widget, R.id.widget_lines)
        } catch (_: RuntimeException) {
            return   // Android does not take it now. The next change is another chance.
        }
        shown[widget] = content
    }

    /** What the widget has to show now. [before] saves reading the text again. */
    internal suspend fun read(widget: Int, before: WidgetContent? = null): WidgetContent = withContext(io) {
        if (isLocked()) return@withContext WidgetContent.Locked
        try {
            val id = chosen.of(widget) ?: return@withContext WidgetContent.NotChosen
            val note = services.notes.list().find { it.id == id } ?: return@withContext WidgetContent.Gone
            if (before is WidgetContent.Shown && before.lines != null && before.noteId == id && before.name == note.name && before.text == note.text) {
                return@withContext before
            }
            val decoded = try {
                TextFormat.decode(services.notes.bytes(note.text))
            } catch (_: DamagedTextException) {
                return@withContext WidgetContent.Shown(id, note.name, note.text, null, canTick = false)
            }
            val text = when (decoded) {
                is TextFormat.Editable -> decoded.text
                is TextFormat.ReadOnly -> decoded.text
            }
            val lines = widgetLines(text, markdown = note.name.endsWith(".md", ignoreCase = true))
            WidgetContent.Shown(id, note.name, note.text, lines, decoded is TextFormat.Editable)
        } catch (_: IOException) {
            WidgetContent.Unreadable
        }
    }

    /** Settings that cannot be read count as locked, see [SettingsStore]. Being unlocked inside the app does not count. */
    private suspend fun isLocked() = hidden || settings.settings.first().appLock

    /**
     * For the change that switches the app lock on: at no moment is the lock on and a text still visible. If the process
     * ends in between, the widgets say "Locked" until it starts again.
     */
    suspend fun whileHidden(change: suspend () -> Unit) {
        hidden = true
        try {
            refresh()
            change()
        } finally {
            hidden = false
        }
        refresh()
    }

    /** Returns false if that cannot be stored. */
    suspend fun choose(widget: Int, noteId: String): Boolean {
        if (!chosen.set(widget, noteId)) return false
        refresh(intArrayOf(widget), force = true)
        return true
    }

    suspend fun removed(widgets: IntArray) {
        chosen.remove(widgets)
        mutex.withLock { widgets.forEach(shown::remove) }
    }

    suspend fun renumbered(old: IntArray, new: IntArray) {
        chosen.renumber(old, new)
        refresh(new, force = true)
    }

    fun follow(oldId: String, newId: String) {
        services.appScope.launch { if (chosen.follow(oldId, newId)) refresh() }
    }

    /**
     * The user has tapped a box. [seen] and [at] say which one: the text that the widget showed, and the place in it. The
     * widget shows the new state only when it is saved.
     */
    fun tick(widget: Int, noteId: String, seen: TextHash, at: Int) {
        services.appScope.launch {
            val chosenId = try {
                chosen.of(widget)
            } catch (_: IOException) {
                null
            }
            // The widget may be older than the lock or the choice of another note. Then it is only brought up to date.
            val result = if (isLocked() || chosenId != noteId) Ticked.DONE
            else withContext(Dispatchers.Main) { Editors.of(services) }.tick(noteId, seen, at)
            val notice = when (result) {
                Ticked.DONE -> null
                Ticked.CHANGED -> R.string.widget_changed
                Ticked.FAILED -> R.string.widget_not_saved
            }
            refresh(intArrayOf(widget), force = true, notice)
            if (notice == null) return@launch
            delay(NOTICE)
            refresh(intArrayOf(widget), force = true)
        }
    }

    private companion object {
        val NOTICE = 10.seconds
    }
}
