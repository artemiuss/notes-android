package io.github.artemiuss.notes.widget

import android.app.Activity
import android.app.KeyguardManager
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Parcel
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.RemoteViews
import android.widget.TextView
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import io.github.artemiuss.notes.App
import io.github.artemiuss.notes.MainActivity
import io.github.artemiuss.notes.NewNoteActivity
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.RealAppTest
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.sync.delete
import io.github.artemiuss.notes.ui.AppModel
import io.github.artemiuss.notes.ui.Editors
import io.github.artemiuss.notes.ui.ScreenLock
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAppWidgetManager
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** Keeps what the app sends, as the system does. The original would build the views on the thread that sends them. */
@Implements(AppWidgetManager::class)
class SentWidgets : ShadowAppWidgetManager() {
    @Implementation
    override fun updateAppWidget(id: Int, views: RemoteViews) {
        synchronized(sent) { sent.getOrPut(id) { mutableListOf() } += views }
    }

    @Implementation
    fun notifyAppWidgetViewDataChanged(id: Int, view: Int) {
    }

    companion object {
        val sent = HashMap<Int, MutableList<RemoteViews>>()
    }
}

/** The widget with the real app and its database, and a home screen as far as Robolectric has one. */
@RunWith(RobolectricTestRunner::class)
@Config(application = App::class, sdk = [26, 36], shadows = [SentWidgets::class])
class NoteWidgetTest : RealAppTest() {
    private val manager get() = app.getSystemService(Context.APPWIDGET_SERVICE) as AppWidgetManager
    private val shadow get() = shadowOf(manager)

    @Before
    fun clear() {
        SentWidgets.sent.clear()
    }

    private fun create(name: String, text: String): Note = notes { create(name, text.encodeToByteArray()) }
    private fun text(note: Note): String = notes { bytes(list().single { it.id == note.id }.text).decodeToString() }

    private fun add(id: Int, note: Note? = null): Int {
        shadow.bindAppWidgetId(id, ComponentName(app, NoteWidget::class.java))
        if (note != null) assertTrue(runBlocking { app.widgets.choose(id, note.id) })
        else NoteWidget().onUpdate(app, manager, intArrayOf(id))
        return id
    }

    /** What the home screen makes of the last thing that was sent. */
    private fun view(id: Int, views: RemoteViews = synchronized(SentWidgets.sent) { SentWidgets.sent.getValue(id).last() }): ViewGroup {
        val host = AppWidgetHostView(app)
        val view = views.apply(app, host)
        host.addView(view)
        val list = view.findViewById<ListView>(R.id.widget_lines)
        // Before Android 12, the home screen asks a service for the lines.
        if (list != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) list.adapter = lines(id)
        host.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(5000, View.MeasureSpec.EXACTLY))
        host.layout(0, 0, 1000, 5000)
        return host
    }

    private fun lines(id: Int): BaseAdapter {
        val service = Robolectric.setupService(NoteWidgetLines::class.java)
        val factory = service.onGetViewFactory(Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        kotlin.concurrent.thread { factory.onDataSetChanged() }.join()
        return object : BaseAdapter() {
            override fun getCount() = factory.count
            override fun getItem(position: Int) = position
            override fun getItemId(position: Int) = factory.getItemId(position)
            override fun getView(position: Int, view: View?, parent: ViewGroup): View {
                val views = factory.getViewAt(position)
                ReflectionHelpers.callInstanceMethod<Unit>(views, "setIsWidgetCollectionChild", ClassParameter.from(Boolean::class.java, true))
                return FrameLayout(app).also { it.addView(views.apply(app, it)) }
            }
        }
    }

    private fun View.all(): Sequence<View> = sequenceOf(this) + if (this is ViewGroup) (0 until childCount).asSequence().flatMap { getChildAt(it).all() } else emptySequence()

    /** All texts that can be read in the widget. */
    private fun read(view: View): List<String> =
        view.all().filter { it.isShownIn(view) }.filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotBlank() }.toList()

    private fun View.isShownIn(root: View): Boolean = visibility == View.VISIBLE && (this === root || (parent as? View)?.isShownIn(root) != false)

    private fun shows(id: Int, vararg texts: String) {
        var last = emptyList<String>()
        try {
            waitUntil {
                if (synchronized(SentWidgets.sent) { id in SentWidgets.sent }) last = read(view(id))
                last == texts.toList()
            }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("The widget shows $last", e)
        }
    }

    private fun click(view: View): Intent {
        shadowOf(app).clearNextStartedActivities()
        view.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return assertNotNull(shadowOf(app).nextStartedActivity)
    }

    /** Taps the box before [entry]. Returns what the home screen starts. */
    private fun box(view: View, entry: String): Intent {
        val line = view.all().first { it.id == R.id.widget_line && entry in read(it) }
        return click(line.findViewById(R.id.widget_box))
    }

    /** What Android does with an intent from the home screen. Returns what the invisible activity starts. */
    private fun tap(intent: Intent): Intent? {
        assertEquals(NoteWidgetTap::class.java.name, intent.component?.className)
        val activity = Robolectric.buildActivity(NoteWidgetTap::class.java, intent).create().get()
        assertTrue(activity.isFinishing)
        return shadowOf(activity).nextStartedActivity
    }

    private fun lock(on: Boolean = true) = runBlocking { app.settings.update { it.copy(appLock = on) } }

    // -------------------------------------------------------------------------------------------------------------

    @Test
    fun `a box is ticked in the note, and the widget follows`() {
        val note = create("Shopping.md", "# Food\n- [ ] Milk\n- [x] Bread\n")
        val id = add(1, note)
        shows(id, "Shopping.md", "Food", "Milk", "Bread")
        val old = view(id)
        assertEquals(null, tap(box(old, "Milk")))
        waitUntil { text(note) == "# Food\n- [x] Milk\n- [x] Bread\n" }
        // The home screen has not got the new text yet.
        tap(box(old, "Bread"))
        tap(box(old, "Milk"))
        waitUntil { text(note) == "# Food\n- [x] Milk\n- [ ] Bread\n" }
        waitUntil { view(id).all().any { it.id == R.id.widget_line && "Bread" in read(it) && it.findViewById<View>(R.id.widget_box)?.contentDescription == text(R.string.widget_box_open) } }
        assertEquals(1, notes { list() }.size)
    }

    @Test
    fun `a tap elsewhere opens the note, and the plus a new one`() {
        val note = create("Shopping.md", "Milk")
        create("Other.md", "Other")
        val id = add(1, note)
        shows(id, "Shopping.md", "Milk")
        val view = view(id)
        val list = view.findViewById<ListView>(R.id.widget_lines)
        shadowOf(app).clearNextStartedActivities()
        assertTrue(list.performItemClick(list.getChildAt(0), 0, 0))
        val line = assertNotNull(shadowOf(app).nextStartedActivity)
        for (intent in listOf(line, click(view.findViewById(R.id.widget_name)), click(view.findViewById(android.R.id.background)))) {
            assertEquals(MainActivity::class.java.name, tap(intent)?.component?.className)
        }
        assertEquals(NewNoteActivity::class.java.name, click(view.findViewById(R.id.widget_new)).component?.className)
        val activity = start()
        waitForText(activity, "Milk")
        // Once more while it is open: there is still one editor, and "Back" leads to the list.
        leave(activity)
        tap(line)
        comeBack(activity)
        waitUntil { Editors.of(app).requested.value == null }
        pause(1_000)
        tapIcon(R.string.back)
        waitUntil { field(activity) == null && isShown("Other.md") }
    }

    @Test
    fun `a tapped note comes before the one that was open last`() {
        val (last, tapped) = create("Last.md", "last") to create("Tapped.md", "tapped")
        runBlocking { app.settings.update { it.copy(openLast = true, lastNote = last.id) } }
        tap(NoteWidgetTap.intent(app, 1, tapped.id))
        val activity = start()
        waitForText(activity, "tapped")
        pause(1_000)
        tapIcon(R.string.back)
        waitUntil { field(activity) == null && isShown("Last.md") }
    }

    @Test
    fun `of two notes tapped before the app is back, the last one opens`() {
        val (first, second) = create("First.md", "first") to create("Second.md", "second")
        val activity = start()
        waitUntil { isShown("First.md") }
        activity.pause()
        Editors.of(app).request(first.id)
        pause(500)
        Editors.of(app).request(second.id)
        pause(500)
        activity.resume()
        waitForText(activity, "second")
        tapIcon(R.string.back)
        waitUntil { field(activity) == null && isShown("First.md") }
    }

    @Test
    fun `an open editor and the widget show the same`() {
        val note = create("Shopping.md", "- [ ] Milk\n- [ ] Bread")
        val id = add(1, note)
        shows(id, "Shopping.md", "Milk", "Bread")
        val old = view(id)
        Editors.of(app).request(note.id)
        val activity = start()
        waitForText(activity, "- [ ] Milk\n- [ ] Bread")
        field(activity)!!.append(" and eggs")
        tap(box(old, "Milk"))
        waitForText(activity, "- [x] Milk\n- [ ] Bread and eggs")
        waitUntil { text(note) == "- [x] Milk\n- [ ] Bread and eggs" }
        shows(id, "Shopping.md", "Milk", "Bread and eggs")
    }

    @Test
    fun `widgets follow their own notes`() {
        val (a, b) = create("A.md", "a") to create("B.md", "b")
        add(1, a)
        add(2, b)
        shows(1, "A.md", "a")
        shows(2, "B.md", "b")
        val before = SentWidgets.sent.getValue(2).size
        notes { save(a.id, a.text, "a2".encodeToByteArray(), a.name); rename(a.id, "C.md") }
        shows(1, "C.md", "a2")
        pause(1_000)
        assertEquals(before, SentWidgets.sent.getValue(2).size, "nothing has changed there")
        assertTrue(runBlocking { app.widgets.choose(2, a.id) })
        shows(2, "C.md", "a2")
        // A tap that is still on its way was meant for the other note.
        assertEquals("b", text(b))
        NoteWidget().onDeleted(app, intArrayOf(2))
        waitUntil { runBlocking { app.widgets.read(2) } == WidgetContent.NotChosen }
    }

    @Test
    fun `a tap for the note that the widget showed before changes nothing`() {
        val (a, b) = create("A.md", "- [ ] a") to create("B.md", "- [ ] a")
        val id = add(1, a)
        shows(id, "A.md", "a")
        val intent = box(view(id), "a")
        runBlocking { app.widgets.choose(id, b.id) }
        tap(intent)
        pause(2_000)
        assertEquals(listOf("- [ ] a", "- [ ] a"), texts())
    }

    @Test
    fun `a deleted note can come back`() {
        val note = create("Shopping.md", "- [ ] Milk")
        val id = add(1, note)
        shows(id, "Shopping.md", "Milk")
        val old = view(id)
        notes { delete(note.id) }
        shows(id, text(R.string.widget_gone))
        val before = SentWidgets.sent.getValue(id).size
        tap(box(old, "Milk"))
        waitUntil { SentWidgets.sent.getValue(id).size > before }   // the answer to the tap
        assertEquals(emptyList(), texts())
        val choose = click(view(id).findViewById(android.R.id.background))
        assertEquals(ChooseNoteActivity::class.java.name, choose.component?.className)
        assertEquals(id, choose.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))

        val saved = notes { saved() }.single { it.kind == Saved.Kind.DELETED_ON_PHONE }
        AppModel(app, app.settings).restore(saved.id)
        shows(id, "Shopping.md", "Milk")
        val new = notes { list() }.single()
        assertNotEquals(note.id, new.id, "without Drive, it is a new note")

        // A previous version comes back as another note, and the widget stays with the one that is still there.
        val previous = notes { discard(new.id, new.text, "- [ ] Eggs".encodeToByteArray(), 0) }!!
        shows(id, "Shopping.md", "Eggs")
        AppModel(app, app.settings).restore(previous)
        waitUntil { notes { list() }.size == 2 }
        pause(1_000)
        assertEquals("Eggs", read(view(id))[1])
        assertEquals(new.id, (runBlocking { app.widgets.read(id) } as WidgetContent.Shown).noteId)
    }

    @Test
    fun `a note that cannot be ticked says so or opens`() {
        val old = notes { create("Old.md", "- [ ] ".encodeToByteArray() + byteArrayOf(0xCC.toByte(), 0xEE.toByte())) }
        val id = add(1, old)
        waitUntil { read(view(id)).size == 2 }
        assertEquals(MainActivity::class.java.name, tap(box(view(id), read(view(id))[1]))?.component?.className)

        shows(add(2, create("Empty.md", "\n")), "Empty.md", text(R.string.widget_empty))
        val damaged = create("Damaged.md", "secret")
        java.io.File(app.filesDir, "").walk().filter { it.name == damaged.text }.forEach { it.writeText("other") }
        shows(add(3, damaged), "Damaged.md", text(R.string.state_damaged))
        shows(add(4), text(R.string.widget_choose))
    }

    @Test
    fun `a changed note is not ticked, and the widget says why for a while`() {
        val note = create("Shopping.md", "- [ ] Milk")
        val id = add(1, note)
        shows(id, "Shopping.md", "Milk")
        val old = view(id)
        notes { save(note.id, note.text, "- [ ] Eggs".encodeToByteArray(), note.name) }
        shows(id, "Shopping.md", "Eggs")
        tap(box(old, "Milk"))
        shows(id, "Shopping.md", text(R.string.widget_changed), "Eggs")
        assertEquals("- [ ] Eggs", text(note))
    }

    // --- app lock ------------------------------------------------------------------------------------------------

    @Test
    fun `a locked widget has nothing of the note, and its old boxes do nothing`() {
        val note = create("Shopping.md", "- [ ] Milk")
        val id = add(1, note)
        add(2)
        shows(id, "Shopping.md", "Milk")
        val old = view(id)
        lock()
        shows(id, text(R.string.widget_locked))
        shows(2, text(R.string.widget_locked))
        assertEquals(MainActivity::class.java.name, click(view(id).findViewById(android.R.id.background)).component?.className)
        assertFalse(contains(SentWidgets.sent.getValue(id).last(), "Milk", "Shopping"))
        tap(box(old, "Milk"))
        pause(2_000)
        assertEquals("- [ ] Milk", text(note))
        notes { save(note.id, note.text, "- [ ] Eggs".encodeToByteArray(), note.name) }
        NoteWidget().onUpdate(app, manager, intArrayOf(id))
        pause(1_000)
        assertEquals(listOf(text(R.string.widget_locked)), read(view(id)))
        assertEquals(0, lines(id).count, "the service of old Android versions")
        lock(on = false)
        shows(id, "Shopping.md", "Eggs")
    }

    private fun contains(views: RemoteViews, vararg texts: String): Boolean {
        val bytes = parcel(views)
        return texts.any { text -> String(bytes, Charsets.UTF_16LE).contains(text) || String(bytes.copyOfRange(2, bytes.size), Charsets.UTF_16LE).contains(text) || String(bytes).contains(text) }
    }

    private fun parcel(views: RemoteViews): ByteArray {
        val parcel = Parcel.obtain()
        views.writeToParcel(parcel, 0)
        return parcel.marshall().also { parcel.recycle() }
    }

    @Test
    fun `the widgets are locked before the lock is stored`() {
        val id = add(1, create("Shopping.md", "Milk"))
        shows(id, "Shopping.md", "Milk")
        assertTrue(contains(SentWidgets.sent.getValue(id).last(), "Shopping"))
        runBlocking {
            app.widgets.whileHidden {
                assertFalse(contains(SentWidgets.sent.getValue(id).last(), "Milk", "Shopping"))
                app.widgets.refresh(force = true)   // a sync at this moment
                assertFalse(contains(SentWidgets.sent.getValue(id).last(), "Milk", "Shopping"))
            }
        }
        shows(id, "Shopping.md", "Milk")   // the lock could not be stored, so it is not on
        app.lock.turn(true, object : ScreenLock {
            override val isSet = true
            override fun ask(title: Int) = app.lock.answered(true)
        })
        shows(id, text(R.string.widget_locked))
        assertTrue(app.lock.unlocked, "being inside the app does not show the widget to others")
    }

    // --- the screen that asks for a note -------------------------------------------------------------------------

    private fun chooser(id: Int): ActivityController<ChooseNoteActivity> =
        Robolectric.buildActivity(ChooseNoteActivity::class.java, Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)).setup()

    @Test
    fun `the user chooses a note by searching`() {
        create("Shopping.md", "- [ ] Milk")
        create("Other.md", "Something else")
        shadow.bindAppWidgetId(1, ComponentName(app, NoteWidget::class.java))
        val activity = chooser(1)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity.get()).resultCode)
        waitUntil { isShown("Shopping.md") && isShown("Something else") }
        tapIcon(R.string.search)
        compose.onNode(hasSetTextAction()).performTextInput("MILK")
        waitUntil { !isShown("Other.md") }
        tap("Shopping.md")
        waitUntil { activity.get().isFinishing }
        assertEquals(Activity.RESULT_OK, shadowOf(activity.get()).resultCode)
        assertEquals(1, shadowOf(activity.get()).resultIntent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))
        activity.close()
        shows(1, "Shopping.md", "Milk")
    }

    @Test
    fun `the app lock also protects the choice`() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        create("Shopping.md", "Milk")
        lock()
        shadow.bindAppWidgetId(1, ComponentName(app, NoteWidget::class.java))
        val activity = chooser(1)
        waitUntil { isShown(text(R.string.locked)) }
        pause(2_000)
        assertFalse(isShown("Shopping.md"))
        activity.close()
    }

    @Test
    fun `the choice is only for widgets of this kind`() {
        shadow.bindAppWidgetId(7, ComponentName(app, io.github.artemiuss.notes.NewNoteWidget::class.java))
        for (id in listOf(0, 7, 99)) Robolectric.buildActivity(ChooseNoteActivity::class.java, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)).use {
            assertTrue(it.create().get().isFinishing)
        }
    }

    // --- Android -------------------------------------------------------------------------------------------------

    @Test
    fun `after a restore the widgets have other numbers`() {
        val (a, b) = create("A.md", "a") to create("B.md", "b")
        add(3, a)
        add(5, b)
        NoteWidget().onRestored(app, intArrayOf(3, 5, 6), intArrayOf(5, 3, 8))
        shows(5, "A.md", "a")
        shows(3, "B.md", "b")
        assertEquals(WidgetContent.NotChosen, runBlocking { app.widgets.read(8) })
    }

    @Test
    fun `nothing new is open to other apps`() {
        val packages = app.packageManager
        assertFalse(packages.getActivityInfo(ComponentName(app, NoteWidgetTap::class.java), 0).exported)
        assertFalse(packages.getActivityInfo(ComponentName(app, ChooseNoteActivity::class.java), 0).exported)
        assertFalse(packages.getReceiverInfo(ComponentName(app, NoteWidget::class.java), 0).exported)
        val service = packages.getServiceInfo(ComponentName(app, NoteWidgetLines::class.java), 0)
        assertFalse(service.exported)
        assertEquals(android.Manifest.permission.BIND_REMOTEVIEWS, service.permission)
    }

    @Test
    fun `the lines cannot change the target of their intent`() {
        val template = NoteWidgetTap.intent(app, 1, "note")
        val filled = Intent(template)
        filled.fillIn(Intent("other", android.net.Uri.parse("widget:2/other")).setClassName("other", "Other").putExtra("seen", "x"), 0)
        assertEquals(template.component, filled.component)
        assertEquals(template.data, filled.data)
    }

    @Test
    @Config(sdk = [36])
    fun `the largest widget fits into one call`() {
        val hash = "0".repeat(32)
        val text = (1..100).joinToString("\n") { "- [ ] **${"ж".repeat(27)}** *${"ж".repeat(27)}* `$it`" }
        val many = WidgetContent.Shown("0".repeat(36), "Name.md", hash, widgetLines(text, true), true)
        val size = parcel(widgetViews(app, 1, many, null)).size
        assertTrue(size < 140_000, "$size")
    }

    @Test
    fun `every look can be shown by a home screen`() {
        val lines = widgetLines("# H\n\n- [ ] a\n- [x] b\n- c\n```\ncode\n```\n" + "d\n".repeat(200), true)
        assertEquals(WidgetLine.Kind.entries.toSet(), lines.map { it.kind }.toSet())
        val content = WidgetContent.Shown("note", "Name.md", "hash", lines, true)
        for (line in lines.distinctBy { it.kind }) {
            val views = lineViews(app, content, line)
            val old = Build.VERSION.SDK_INT < Build.VERSION_CODES.S
            if (old) ReflectionHelpers.callInstanceMethod<Unit>(views, "setIsWidgetCollectionChild", ClassParameter.from(Boolean::class.java, true))
            views.apply(app, AppWidgetHostView(app))
        }
        for (layout in listOf(R.layout.note_widget_loading, R.layout.note_widget_preview)) {
            RemoteViews(app.packageName, layout).apply(app, AppWidgetHostView(app))
        }
    }
}
