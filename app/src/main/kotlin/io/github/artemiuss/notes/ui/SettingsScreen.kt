package io.github.artemiuss.notes.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.artemiuss.notes.R
import kotlin.math.roundToInt

@Composable
internal fun SettingsScreen(
    model: AppModel,
    settings: Settings,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onConnect: (onlySignIn: Boolean) -> Unit,
    onSignOut: () -> Unit,
    onLicenses: () -> Unit,
    onAppLock: (Boolean) -> Unit,
) = BackScreen(stringResource(R.string.settings), onBack, snackbar) { padding ->
    val connection by model.services.connection.state.collectAsStateWithLifecycle()
    val section = Modifier.padding(horizontal = 16.dp)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(bottom = 16.dp)) {
        SectionTitle(R.string.google_drive, section)
        val account = connection.account
        val folder = connection.folder
        if (account == null) {
            ActionRow(stringResource(R.string.connect), stringResource(R.string.connect_explanation)) { onConnect(false) }
        } else {
            ActionRow(stringResource(R.string.account), account) { onConnect(true) }
            ActionRow(
                stringResource(R.string.folder),
                folder?.name ?: stringResource(R.string.no_folder),
            ) { onConnect(false) }
            ActionRow(stringResource(R.string.sign_out), stringResource(R.string.sign_out_explanation), onSignOut)
        }

        SectionTitle(R.string.theme, section)
        Choice(
            listOf(Theme.SYSTEM to R.string.theme_system, Theme.LIGHT to R.string.theme_light, Theme.DARK to R.string.theme_dark),
            settings.theme,
        ) { theme -> model.changeSettings { it.copy(theme = theme) } }

        SectionTitle(R.string.note_text, section)
        FontRow(R.string.font, settings.typeface) { typeface -> model.changeSettings { it.copy(typeface = typeface) } }
        SwitchRow(R.string.wrap_lines, settings.wrapLines) { on -> model.changeSettings { it.copy(wrapLines = on) } }
        SwitchRow(R.string.line_numbers, settings.lineNumbers) { on -> model.changeSettings { it.copy(lineNumbers = on) } }
        SwitchRow(R.string.current_line, settings.currentLine) { on -> model.changeSettings { it.copy(currentLine = on) } }
        SwitchRow(R.string.highlight, settings.highlight) { on -> model.changeSettings { it.copy(highlight = on) } }
        SwitchRow(R.string.symbol_row, settings.symbolRow) { on -> model.changeSettings { it.copy(symbolRow = on) } }
        SwitchRow(R.string.open_links, settings.links) { on -> model.changeSettings { it.copy(links = on) } }
        SwitchRow(R.string.auto_indent, settings.autoIndent) { on -> model.changeSettings { it.copy(autoIndent = on) } }
        SwitchRow(R.string.auto_capitals, settings.autoCapitals) { on -> model.changeSettings { it.copy(autoCapitals = on) } }
        SwitchRow(R.string.suggestions, settings.suggestions) { on -> model.changeSettings { it.copy(suggestions = on) } }
        Text(
            stringResource(R.string.line_spacing),
            section.padding(top = 12.dp, bottom = 4.dp),
            style = MaterialTheme.typography.bodyLarge,
        )
        Choice(
            listOf(
                LineSpacing.TIGHT to R.string.line_spacing_tight,
                LineSpacing.NORMAL to R.string.line_spacing_normal,
                LineSpacing.WIDE to R.string.line_spacing_wide,
            ),
            settings.lineSpacing,
        ) { spacing -> model.changeSettings { it.copy(lineSpacing = spacing) } }
        FontSize(settings) { size -> model.changeSettings { it.copy(fontSize = size) } }

        SectionTitle(R.string.lists, section)
        Choice(
            listOf(ListDensity.COMFORTABLE to R.string.density_comfortable, ListDensity.COMPACT to R.string.density_compact),
            settings.density,
        ) { density -> model.changeSettings { it.copy(density = density) } }
        FontRow(R.string.list_font, settings.listTypeface) { typeface -> model.changeSettings { it.copy(listTypeface = typeface) } }
        SwitchRow(R.string.show_previews, settings.previews) { on -> model.changeSettings { it.copy(previews = on) } }
        SwitchRow(R.string.show_sizes, settings.sizes) { on -> model.changeSettings { it.copy(sizes = on) } }
        SwitchRow(R.string.separators, settings.separators) { on -> model.changeSettings { it.copy(separators = on) } }

        SectionTitle(R.string.behaviour, section)
        BehaviourSettings(model, settings, onAppLock)

        SectionTitle(R.string.about, section)
        AboutApp(model)
        UpdateSettings(model, settings)
        ActionRow(stringResource(R.string.licenses), stringResource(R.string.licenses_explanation), onLicenses)
    }
}

@Composable
private fun SwitchRow(@StringRes label: Int, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange)
        .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
    Arrangement.spacedBy(16.dp),
    Alignment.CenterVertically,
) {
    Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    Switch(on, onCheckedChange = null)
}

/** The licenses of the fonts have lines of 80 characters, which fit no phone. Those after headings and rulers stay. */
private val LINE_BREAK = Regex("(?<![A-Z\\n-])\n(?![\\n-])")

private val LICENSES = listOf(
    "JetBrains Mono, SIL Open Font License 1.1" to R.raw.jetbrains_mono_license,
    "Cascadia Mono, SIL Open Font License 1.1" to R.raw.cascadia_mono_license,
    "Anonymous Pro, SIL Open Font License 1.1" to R.raw.anonymous_pro_license,
    "Cousine, SIL Open Font License 1.1" to R.raw.cousine_license,
    "Fantasque Sans Mono, SIL Open Font License 1.1" to R.raw.fantasque_sans_mono_license,
    "Fira Code, SIL Open Font License 1.1" to R.raw.fira_code_license,
    "Geist Mono, SIL Open Font License 1.1" to R.raw.geist_mono_license,
    "Go Mono, BSD 3-Clause License" to R.raw.go_mono_license,
    "Hack, MIT License and others" to R.raw.hack_license,
    "Iosevka Fixed (only a part of its letters), SIL Open Font License 1.1" to R.raw.iosevka_license,
    "Maple Mono, SIL Open Font License 1.1" to R.raw.maple_mono_license,
    "Martian Mono, SIL Open Font License 1.1" to R.raw.martian_mono_license,
    "Victor Mono, SIL Open Font License 1.1" to R.raw.victor_mono_license,
    "IBM Plex Mono, SIL Open Font License 1.1" to R.raw.ibm_plex_mono_license,
    "PT Mono, SIL Open Font License 1.1" to R.raw.pt_mono_license,
    "PT Sans, SIL Open Font License 1.1" to R.raw.pt_sans_license,
    "PT Serif, SIL Open Font License 1.1" to R.raw.pt_serif_license,
    "Roboto Mono, SIL Open Font License 1.1" to R.raw.roboto_mono_license,
    "Source Code Pro, SIL Open Font License 1.1" to R.raw.source_code_pro_license,
    "Ubuntu Mono, Ubuntu Font Licence 1.0" to R.raw.ubuntu_mono_license,
    "commonmark-java, BSD 2-Clause License" to R.raw.commonmark_license,
    "autolink-java, MIT License" to R.raw.autolink_license,
    "AndroidX, Kotlin, kotlinx, OkHttp and Okio, Apache License 2.0" to R.raw.apache_license,
)

/** The licenses ask to be distributed together with what they are for. */
@Composable
internal fun LicensesScreen(settings: Settings, snackbar: SnackbarHostState, onBack: () -> Unit) =
    BackScreen(stringResource(R.string.licenses), onBack, snackbar) { padding ->
        val resources = LocalResources.current
        val texts = remember(resources) {
            LICENSES.map { (_, file) ->
                resources.openRawResource(file).use { it.readBytes().decodeToString() }.trim().replace(LINE_BREAK, " ")
            }
        }
        val style = settings.copy(typeface = NoteTypeface.SANS, fontSize = 14).noteTextStyle()
        SelectionContainer(Modifier.padding(padding)) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 16.dp)) {
                LICENSES.forEachIndexed { index, (title, _) ->
                    item {
                        Text(
                            title,
                            Modifier.fillMaxWidth().padding(top = if (index == 0) 0.dp else 32.dp, bottom = 12.dp).semantics { heading() },
                            style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
                        )
                    }
                    items(pieces(texts[index])) { Text(it, Modifier.fillMaxWidth(), style = style) }
                }
            }
        }
    }

@Composable
internal fun ActionRow(title: String, text: String, onClick: () -> Unit) = Column(
    Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
    Arrangement.Center,
) {
    Text(title, style = MaterialTheme.typography.bodyLarge)
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun <T> Choice(options: List<Pair<T, Int>>, selected: T, onSelect: (T) -> Unit) = Column(Modifier.selectableGroup()) {
    for ((option, label) in options) RadioRow(stringResource(label), option == selected) { onSelect(option) }
}

@Composable
private fun NoteTypeface.name(): String = title ?: stringResource(
    when (this) {
        NoteTypeface.SANS -> R.string.typeface_sans
        NoteTypeface.SERIF -> R.string.typeface_serif
        else -> R.string.typeface_monospace
    },
)

/** Shows the chosen font. A tap opens the list of all fonts, each with its name in the font itself. */
@Composable
private fun FontRow(@StringRes label: Int, selected: NoteTypeface, onSelect: (NoteTypeface) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clickable { open = true }.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.Center,
    ) {
        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
        Text(
            selected.name(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontFamily = selected.family,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(label)) },
        text = {
            // Lazy, so that only the fonts of visible rows are loaded. The selected one is not the first row, so that it is
            // clear that there are others above it.
            LazyColumn(Modifier.selectableGroup(), rememberLazyListState(maxOf(0, selected.ordinal - 1))) {
                items(NoteTypeface.entries) { typeface ->
                    RadioRow(typeface.name(), typeface == selected, 0.dp, typeface.family) {
                        open = false
                        onSelect(typeface)
                    }
                }
            }
        },
        confirmButton = { TextButton({ open = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun RadioRow(
    label: String,
    selected: Boolean,
    inset: Dp = 16.dp,
    family: FontFamily? = null,
    onSelect: () -> Unit,
) = Row(
    Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onSelect)
        .heightIn(min = 48.dp).padding(horizontal = inset, vertical = 4.dp),
    Arrangement.spacedBy(16.dp),
    Alignment.CenterVertically,
) {
    RadioButton(selected, onClick = null)
    Text(label, fontFamily = family, style = MaterialTheme.typography.bodyLarge)
}

@Composable
private fun FontSize(settings: Settings, onChange: (Int) -> Unit) = Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
    val sizes = Settings.FONT_SIZES
    val slider = rememberSliderState(
        settings.fontSize.toFloat(),
        steps = sizes.count() - 2,
        trackRange = sizes.first.toFloat()..sizes.last.toFloat(),
    )
    // Shown at once, stored when the finger is lifted.
    val size = slider.value.roundToInt()
    val label = stringResource(R.string.font_size)
    val value = stringResource(R.string.font_size_value, size)
    Text("$label: $value", style = MaterialTheme.typography.bodyLarge)
    Slider(
        slider,
        { slider.value = it },
        Modifier.semantics {
            contentDescription = label
            stateDescription = value
        },
        onValueChangeFinished = { onChange(slider.value.roundToInt()) },
    )
    Text(stringResource(R.string.font_sample), style = settings.copy(fontSize = size).noteTextStyle())
}
