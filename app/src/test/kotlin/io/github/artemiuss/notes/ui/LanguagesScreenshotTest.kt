package io.github.artemiuss.notes.ui

import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.Saved
import io.github.artemiuss.notes.ui.Samples.connected
import io.github.artemiuss.notes.ui.Samples.fill
import io.github.artemiuss.notes.ui.Samples.note
import io.github.artemiuss.notes.ui.Samples.saved
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The main screens in languages that are written from right to left or with other letters, the large ones dark. See [ScreenshotTest]. */
@RunWith(ParameterizedRobolectricTestRunner::class)
class LanguagesScreenshotTest(private val language: String, private val large: Boolean) : AppTest() {
    private val sample get() = SAMPLES.getValue(language)

    @Before
    fun look() {
        RuntimeEnvironment.setQualifiers("+$language-${if (large) "night" else "notnight"}")
        RuntimeEnvironment.setFontScale(if (large) 1.5f else 1f)
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun shoot(screen: String) {
        compose.waitForIdle()
        captureScreenRoboImage("build/outputs/roborazzi/world-$language${if (large) "-large" else ""}-$screen.png")
    }

    @Test
    fun screens() {
        services.fill()
        services.connected()
        services.note("own", sample.name, sample.text, "2026-12-29T14:17:00Z")
        services.saved("own-old", Saved.Kind.PREVIOUS_VERSION, sample.name, sample.text.replace("2", "3"), 1, "own")
        services.saved("own-trash", Saved.Kind.DELETED_ON_PHONE, sample.name, sample.text, 1)
        start()
        waitFor("Serves 4")
        waitFor("Kitchen 120")
        shoot("list")
        node(sample.name).performTouchInput { longClick() }
        shoot("list-menu")
        tap(R.string.rename)
        shoot("rename")
        tap(R.string.cancel)
        tapIcon(R.string.search)
        compose.onNode(hasSetTextAction()).performTextReplacement(sample.word)
        waitUntil { !isShown("Lentil soup.md") && isShown(sample.name) }
        shoot("search")
        tapIcon(R.string.close_search)

        tap(sample.name)
        field { it.requestFocus(); it.setSelection(it.length()) }
        pause(500)
        shoot("editor")
        showKeyboard()
        shoot("editor-symbols")
        showKeyboard(false)
        tapIcon(R.string.more_options)
        shoot("editor-menu")
        tap(R.string.replace_in_note)
        compose.onNode(hasSetTextAction() and hasText(text(R.string.find_in_note))).performTextReplacement(sample.word)
        shoot("editor-find")
        tapIcon(R.string.close_search)
        field { it.append("!") }
        tapIcon(R.string.back)
        shoot("save-question")
        tap(R.string.cancel)
        tapIcon(R.string.undo)
        tapIcon(R.string.more_options)
        tap(R.string.previous_versions)
        waitFor(text(R.string.versions_hint))
        shoot("versions")
        tap(R.string.reason_previous_version)
        waitFor(text(R.string.compare_with_current))
        shoot("saved-text")
        tap(R.string.compare_with_current)
        waitFor(text(R.string.compare_current))
        shoot("compare")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
        shoot("compare-below")
        repeat(4) { tapIcon(R.string.back) }

        tapIcon(resources.getQuantityString(R.plurals.sync_attention, 2, 2))
        waitFor(text(R.string.upload_again))
        shoot("sync")
        tapIcon(R.string.back)
        tapIcon(R.string.more_options)
        tap(R.string.trash)
        waitFor("Shopping list.md")
        shoot("trash")
        tapIcon(R.string.back)

        tapIcon(R.string.more_options)
        tap(R.string.settings)
        waitFor(text(R.string.account))
        shoot("settings")
        for (row in listOf(R.string.symbol_row, R.string.font_sample, R.string.separators, R.string.licenses)) {
            node(text(row)).performScrollTo()
            shoot("settings-${resources.getResourceEntryName(row)}")
        }
        tap(R.string.licenses)
        shoot("licenses")
    }

    /** The text itself: without wrapping, formatted, and with narrow lines in a font that does not have the letters. */
    @Test
    fun reading() {
        services.fill()
        services.connected()
        services.note("own", sample.name, sample.text, "2026-12-29T14:17:00Z")
        services.saved("own-old", Saved.Kind.PREVIOUS_VERSION, sample.name, sample.text.replace("2", "3"), 1, "own")
        start()
        fun read(name: String) {
            field { }
            val narrow = large
            if (narrow) tapIcon(R.string.more_options)
            if (narrow) tap(R.string.read_note) else tapIcon(R.string.read_note)
            waitUntil { compose.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty() }
            shoot(name)
            tapIcon(R.string.edit_note)
        }
        tap("Lentil soup.md")
        field { }
        shoot("english")
        read("english-reading")
        tapIcon(R.string.more_options)
        tap(R.string.rename)
        shoot("english-rename")
        tap(R.string.cancel)
        tapIcon(R.string.back)
        for (tight in listOf(false, true)) {
            val part = if (tight) "text-tight" else "text"
            if (tight) runBlocking {
                settings.update { it.copy(lineSpacing = LineSpacing.TIGHT, typeface = NoteTypeface.JETBRAINS_MONO, density = ListDensity.COMPACT) }
            }
            tapIcon(R.string.search)
            compose.onNode(hasSetTextAction()).performTextReplacement(sample.word)
            waitUntil { !isShown("Lentil soup.md") && isShown(sample.name) }
            if (tight) shoot("search-compact")
            tapIcon(R.string.close_search)
            tap(sample.name)
            read("$part-reading")
            runBlocking { settings.update { it.copy(wrapLines = false) } }
            waitUntil { field { !(it.parent as NoteEditText).look!!.wrap } }
            pause(300)
            shoot("$part-nowrap")
            tapIcon(R.string.more_options)
            tap(R.string.previous_versions)
            waitFor(text(R.string.reason_previous_version))
            compose.onNode(hasText(text(R.string.reason_previous_version), substring = true)).performClick()
            waitFor(text(R.string.compare_with_current))
            shoot("$part-saved-nowrap")
            tap(R.string.compare_with_current)
            waitFor(text(R.string.compare_current))
            shoot("$part-compare")
            runBlocking { settings.update { it.copy(wrapLines = true) } }
            repeat(3) { tapIcon(R.string.back) }
            field { }
            pause(300)
            shoot("$part-wrap")
            tapIcon(R.string.back)
        }
    }

    private class Sample(val name: String, val text: String, val word: String)

    companion object {
        private val SAMPLES = mapOf(
            // Hebrew and Arabic in the English app, side by side with English.
            "en" to Sample(
                "עברית (mixed).md",
                "# כותרת ראשונה.\n- [x] חלב\n- [ ] לחם (2)\n- [x] milk\n1. אחת\n\nEnglish line, short.\n\nشكرا (جدا).\n\n12:30\n\n" +
                    "עברית abc https://a.b/c שלום `x 12` סוף " + "ארוך ".repeat(20) + "\n\n" +
                    "abc שלום `קוד code עוד` https://a.b/c עולם www.a.com " + "long ".repeat(15) + "\n\n```\nif (a) { // הערה\n}\n```\n> ציטוט (קצר).\n\n| שם | מחיר |\n|---|--:|\n| חלב | 7 |",
                "חלב",
            ),
            "ar-ldrtl" to Sample(
                "قائمة التسوق.md",
                "# التسوق ليوم السبت\n- [x] حليب\n- [ ] خبز\n- [ ] 2 كغ تفاح من https://example.com/a اليوم\n\n1. استخدم `ls -la` ثم **احفظ** الملف README.md الآن.\n\n```sh\nls -la # قائمة\n```\n> اقتباس (قصير).",
                "حليب",
            ),
            "iw-ldrtl" to Sample(
                "רשימת קניות.md",
                "# קניות לשבת\n- [x] חלב\n- [ ] לחם\n- [ ] 2 ק\"ג תפוחים מהאתר https://example.com/a היום\n\n1. להריץ `ls -la` ואז **לשמור** את הקובץ README.md עכשיו.\n\n```sh\nls -la # רשימה\n```\n> ציטוט (קצר).",
                "חלב",
            ),
            "ja" to Sample(
                "買い物リスト.md",
                "# 土曜日の買い物\n- [x] 牛乳\n- [ ] パン\n- [ ] りんご2キロ https://example.com/a で買う\n\n1. `ls -la` を実行して、README.md を**保存**する。\n\n今日は天気がとてもよかったので、駅前の商店街をゆっくり歩いてから、新しくできた喫茶店で珈琲を飲んだ。\n\n```sh\nls -la # 一覧\n```\n> 引用。",
                "珈琲",
            ),
            "hi" to Sample(
                "ख़रीदारी की सूची.md",
                "# शनिवार की ख़रीदारी\n- [x] दूध\n- [ ] रोटी\n- [ ] 2 किलो सेब https://example.com/a से\n\n1. `ls -la` चलाएँ, फिर README.md **सहेजें**।\n\n```sh\nls -la # सूची\n```\n> उद्धरण। क्षत्रिय, स्त्री, हिन्दी, र्कै",
                "दूध",
            ),
        )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} large={1}")
        fun looks(): List<Array<Any>> = SAMPLES.keys.flatMap { language -> listOf(false, true).map { arrayOf<Any>(language, it) } }
    }
}
