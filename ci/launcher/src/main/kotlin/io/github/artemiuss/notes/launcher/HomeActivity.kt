package io.github.artemiuss.notes.launcher

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Bundle
import android.os.Process
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Does the two things that Android allows only a home screen to do, and that adb cannot do: it starts an entry of the menu
 * of an app icon, and it shows a widget.
 *
 *     am start -n io.github.artemiuss.notes.launcher/.HomeActivity --es app <app ID> --es shortcut <ID of the entry>
 *     am start -n io.github.artemiuss.notes.launcher/.HomeActivity --es app <app ID> --es widget <end of its class name>
 *     am start -n io.github.artemiuss.notes.launcher/.HomeActivity
 *
 * The last one only comes back to the widget. The home button would not do that: Android then opens a second, empty
 * launcher, because the first one was not started as a home screen.
 *
 * The text at the top says what happened. The test reads it from the screen.
 */
class HomeActivity : Activity() {
    private val host by lazy { AppWidgetHost(applicationContext, 1) }
    private lateinit var status: TextView
    private lateinit var content: LinearLayout

    /** What to do as soon as this activity is in front: Android lets only a visible app start others. */
    private var task: Intent? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply { text = "Test launcher" }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(status)
        }
        setContentView(content)
        if (savedInstanceState == null) task = intent
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        task = intent
    }

    override fun onResume() {
        super.onResume()
        task?.let(::follow)
        task = null
    }

    override fun onStart() {
        super.onStart()
        host.startListening()
    }

    override fun onStop() {
        super.onStop()
        host.stopListening()
    }

    private fun follow(intent: Intent) {
        val app = intent.getStringExtra("app") ?: return
        val shortcut = intent.getStringExtra("shortcut")
        val widget = intent.getStringExtra("widget")
        status.text = try {
            if (shortcut != null) startShortcut(app, shortcut) else showWidget(app, widget!!)
        } catch (e: Exception) {   // the test shows it, whatever it is
            "Failed: $e"
        }
    }

    private fun startShortcut(app: String, id: String): String {
        val launcher = getSystemService(LauncherApps::class.java)
        check(launcher.hasShortcutHostPermission()) { "This is not the default home app" }
        launcher.startShortcut(app, id, null, null, Process.myUserHandle())
        return "Started $id"
    }

    private fun showWidget(app: String, name: String): String {
        val manager = AppWidgetManager.getInstance(this)
        val provider = manager.installedProviders.single { it.provider.packageName == app && it.provider.className.endsWith(name) }
        val id = host.allocateAppWidgetId()
        check(manager.bindAppWidgetIdIfAllowed(id, provider.provider)) { "No permission for widgets" }
        while (content.childCount > 1) content.removeViewAt(1)
        val height = ((if (provider.configure == null) 72 else 300) * resources.displayMetrics.density).toInt()
        content.addView(host.createView(applicationContext, id, provider), LinearLayout.LayoutParams(MATCH_PARENT, height))
        if (provider.configure == null) return "Widget shown"
        // Only the widget service can start the screen, because it is not exported.
        host.startAppWidgetConfigureActivityForResult(this, id, 0, 1, null)
        return "Widget asks"
    }

    @Deprecated("The widget host knows only this way")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        status.text = if (resultCode == RESULT_OK) "Widget shown" else "Failed: nothing was chosen"
    }
}
