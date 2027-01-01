package io.github.artemiuss.notes.ui
import android.app.Application
import android.content.res.Resources
import android.os.Looper
import android.provider.Settings.System
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ActivityScenario
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.updates.UpdateSource
import java.time.Duration
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The whole app in an activity, with the real Notes in memory and a fake Drive connection. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "w411dp-h914dp-420dpi")
abstract class AppTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    protected open val source = UpdateSource.GITHUB
    val services by lazy { FakeServices(scope, Samples.NOW, source = source) }
    val settings by lazy {
        SettingsStore(PreferenceDataStoreFactory.create(scope = scope) { folder.root.resolve("settings.preferences_pb") })
    }
    val screenLock = FakeScreenLock()

    /** What the app lock takes for the time since the phone was started. */
    var elapsed = 0L
    val lock by lazy { AppLock(settings, scope) { elapsed } }
    lateinit var scenario: ActivityScenario<ComponentActivity>
    val resources: Resources get() = RuntimeEnvironment.getApplication().resources

    @Before
    fun fixTheTime() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        System.putString(RuntimeEnvironment.getApplication().contentResolver, System.TIME_12_24, "24")
    }

    @After
    fun end() {
        if (::scenario.isInitialized) scenario.close()
        scope.cancel()
    }

    fun start() {
        scenario = ActivityScenario.launch(ComponentActivity::class.java)
        show()
    }

    /** What MainActivity.onCreate does. */
    fun show() {
        scenario.onActivity {
            it.enableEdgeToEdge()
            it.setContent { CompositionLocalProvider(LocalNow provides { Samples.NOW }) { NotesApp(services, settings, lock, screenLock) } }
        }
    }

    fun text(@StringRes id: Int, vararg arguments: Any): String = resources.getString(id, *arguments)

    fun waitFor(text: String) = compose.waitUntil(WAIT) {
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    /** Also runs what other threads have posted to the main thread, which only happens by itself on a phone. */
    fun waitUntil(condition: () -> Boolean) = compose.waitUntil(WAIT) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    fun node(text: String): SemanticsNodeInteraction {
        waitFor(text)
        return compose.onNodeWithText(text)
    }

    /** Waits until it can be tapped: some things are disabled until the note has been read, and a tap would do nothing. */
    fun tap(text: String) {
        node(text)
        compose.waitUntil(WAIT) { compose.onAllNodes(hasText(text) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).performClick()
        compose.waitForIdle()
    }

    fun tap(@StringRes id: Int) = tap(text(id))

    fun tapIcon(description: String) {
        compose.waitUntil(WAIT) { compose.onAllNodes(hasContentDescription(description)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(description).performClick()
        compose.waitForIdle()
    }

    fun tapIcon(@StringRes id: Int) = tapIcon(text(id))

    fun isShown(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /** The text field of the editor, which is not a part of Compose. */
    fun <T> field(block: (EditText) -> T): T {
        var result: Result<T>? = null
        compose.waitUntil(WAIT) {
            scenario.onActivity { activity ->
                activity.findViewById<EditText>(R.id.note_text)?.let { result = Result.success(block(it)) }
            }
            result != null
        }
        compose.waitForIdle()
        return result!!.getOrThrow()
    }

    /** What Android says when the soft keyboard opens or closes. Works only on Android 11 and newer. */
    fun showKeyboard(visible: Boolean = true, height: Int = 800) {
        scenario.onActivity {
            val type = WindowInsetsCompat.Type.ime()
            val insets = WindowInsetsCompat.Builder().setVisible(type, visible)
                .setInsets(type, Insets.of(0, 0, 0, if (visible) height else 0)).build()
            ViewCompat.dispatchApplyWindowInsets(it.window.decorView, insets)
        }
        compose.waitForIdle()
    }

    /** For what the app does after a pause: the clock of the main thread stands still in tests. */
    fun pause(millis: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        compose.waitForIdle()
    }

    fun texts(): Map<String, String> =
        services.notes.list().associate { it.name to services.notes.bytes(it.text).decodeToString() }

    private companion object {
        const val WAIT = 10_000L
    }
}

/** Only records the questions. The test answers with [AppLock.answered]. */
class FakeScreenLock : ScreenLock {
    override var isSet = true
    val questions = mutableListOf<Int>()

    override fun ask(title: Int) {
        questions += title
    }
}
