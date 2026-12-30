package io.github.artemiuss.notes.ui

import android.graphics.Paint
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.Mark
import io.github.artemiuss.notes.sync.Note
import io.github.artemiuss.notes.ui.TextDiff.Kind
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable

/**
 * Two notes, or a saved text and the note it belongs to. The IDs are fixed here, so that the comparison goes on when a
 * note gets another name.
 */
@Serializable
internal data class CompareRoute(val firstId: String, val secondId: String, val saved: Boolean = false)

/** For a note that had more than one conflict. */
@Serializable
internal data class ChooseVersionRoute(val noteId: String)

/** The original comes first: what the copy has in addition is shown as added. */
private fun compareRoute(note: Note, partner: Note) =
    if (note.isConflictCopyOf(partner)) CompareRoute(partner.id, note.id) else CompareRoute(note.id, partner.id)

/** Opens the comparison of the note with the other version from a conflict. Null if there is none. */
@Composable
internal fun compareAction(model: AppModel, noteId: String?, open: (route: Any) -> Unit): (() -> Unit)? {
    val notes by model.notes.collectAsStateWithLifecycle()
    val route = remember(notes, noteId) {
        val note = notes?.find { it.id == noteId } ?: return@remember null
        val partners = conflictPartners(notes.orEmpty(), note)
        if (partners.size > 1) ChooseVersionRoute(note.id) else partners.firstOrNull()?.let { compareRoute(note, it) }
    } ?: return null
    return { open(route) }
}

@Composable
internal fun ChooseVersionScreen(
    model: AppModel,
    noteId: String,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onCompare: (CompareRoute) -> Unit,
) = BackScreen(stringResource(R.string.compare), onBack, snackbar) { padding ->
    val notes = model.notes.collectAsStateWithLifecycle().value ?: return@BackScreen
    val note = notes.find { it.id == noteId }
    val partners = remember(notes, note) { if (note == null) emptyList() else conflictPartners(notes, note) }
    if (note == null || partners.isEmpty()) {
        val text = if (note == null) R.string.note_missing else R.string.compare_nothing
        return@BackScreen CenteredHint(stringResource(text), Modifier.padding(padding))
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = padding) {
        item {
            Text(
                stringResource(R.string.compare_choose, note.name),
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        items(partners, { it.id }) { partner ->
            Column(
                Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.compare)) { onCompare(compareRoute(note, partner)) }
                    .heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                Arrangement.Center,
            ) {
                val label = if (partner.isConflictCopyOf(note)) copyLabel(partner) else originalLabel(partner, note)
                Text(partner.name, style = MaterialTheme.typography.titleMedium.ofUser())
                Secondary(stringResource(R.string.reason_and_time, label, formatWhen(partner.editedAt)))
            }
            HorizontalDivider()
        }
    }
}

/**
 * The marks are only on the phone that had the conflict, and only until "Got it". Later and elsewhere, "this phone"
 * would be a guess, but the name of the copy still says which phone it was.
 */
@Composable
private fun originalLabel(original: Note, copy: Note?): String = stringResource(
    if (original.mark == Mark.CONFLICT_DRIVE || copy?.mark == Mark.CONFLICT_PHONE) R.string.compare_from_drive
    else R.string.compare_original,
)

@Composable
private fun copyLabel(copy: Note): String {
    val device = conflictName(copy.name)?.device
    return when {
        copy.mark == Mark.CONFLICT_PHONE -> stringResource(R.string.compare_from_phone)
        device != null -> stringResource(R.string.compare_from_device, device)
        else -> stringResource(R.string.compare_copy)
    }
}

/** Both texts in one column, because half of a phone is too narrow for a text. */
@Composable
internal fun CompareScreen(
    compare: CompareViewModel,
    settings: Settings,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onOpen: (noteId: String) -> Unit,
    onKept: (noteId: String) -> Unit,
) = BackScreen(stringResource(R.string.compare), onBack, snackbar) { padding ->
    val state by compare.state.collectAsStateWithLifecycle()
    when (val shown = state) {
        CompareState.Loading -> WaitingIfSlow()
        is CompareState.Gone -> {
            val text = when {
                shown.saved -> stringResource(R.string.saved_missing)
                shown.name == null -> stringResource(R.string.note_missing)
                else -> stringResource(R.string.compare_gone, shown.name)
            }
            CenteredHint(text, Modifier.padding(padding)) { OpenButtons(listOfNotNull(shown.left), onOpen) }
        }
        is CompareState.Damaged -> {
            val text = if (shown.saved) stringResource(R.string.saved_damaged) else stringResource(R.string.compare_damaged, shown.name)
            CenteredHint(text, Modifier.padding(padding)) { OpenButtons(shown.notes, onOpen) }
        }
        is CompareState.Compared -> Compared(
            shown, settings, padding, onOpen,
            onUnfold = { compare.unfold(shown.comparison, it) },
            onKeep = { kept, removed -> compare.keep(kept, removed, onKept) },
        )
    }
}

/** Most comparisons are there at once, and a circle would only flash. */
@Composable
private fun WaitingIfSlow() {
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(300)
        slow = true
    }
    if (slow) Waiting()
}

@Composable
private fun OpenButtons(notes: List<Note>, onOpen: (String) -> Unit) = notes.forEach { note ->
    TextButton({ onOpen(note.id) }) { Text(stringResource(R.string.compare_open, note.name), textAlign = TextAlign.Center) }
}

@Composable
private fun Compared(
    state: CompareState.Compared,
    settings: Settings,
    padding: PaddingValues,
    onOpen: (String) -> Unit,
    onUnfold: (line: Int) -> Unit,
    onKeep: (kept: Version, removed: Version) -> Unit,
) {
    val (first, second) = state.first to state.second
    val diff = state.comparison.diff
    val rows = state.comparison.rows
    // A new text closes the question, because the user has not seen that text yet.
    var firstGoes by rememberSaveable(first.hash, second.hash) { mutableStateOf<Boolean?>(null) }
    val colors = DiffColors.current()
    val look = rememberTextLook(settings)

    BoxWithConstraints(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
        val numbers = numberWidth(look, diff.lines).takeIf { settings.lineNumbers && it <= maxWidth / 8 }
        SelectionContainer {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = padding.calculateBottomPadding() + 16.dp)) {
                item(contentType = "head") {
                    DisableSelection {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
                            val copy = second.note
                            VersionCard(
                                first, colors.removed, diff.removed, state, onOpen,
                                if (first.note == null) stringResource(R.string.compare_previous) else originalLabel(first.note, copy),
                            ) { firstGoes = false }
                            VersionCard(
                                second, colors.added, diff.added, state, onOpen,
                                if (first.note == null || copy == null) stringResource(R.string.compare_current) else copyLabel(copy),
                            ) { firstGoes = true }
                        }
                        Notices(state)
                        Spacer(Modifier.height(8.dp))
                    }
                }
                items(rows.size, key = { rows[it] }, contentType = { TextDiff.Row(rows[it]).kind }) { index ->
                    val row = TextDiff.Row(rows[index])
                    if (row.kind == Kind.FOLDED) {
                        DisableSelection { FoldedRow(row.part) { onUnfold(row.line) } }
                    } else {
                        DiffRow(diff, row, numbers, look, colors)
                    }
                }
            }
        }
    }

    firstGoes?.let {
        val (kept, removed) = if (it) second to first else first to second
        AlertDialog(
            onDismissRequest = { firstGoes = null },
            title = { Text(stringResource(R.string.compare_keep_title)) },
            text = { Text(stringResource(R.string.compare_keep_text, removed.name, kept.name)) },
            confirmButton = {
                Button({
                    firstGoes = null
                    onKeep(kept, removed)
                }) { Text(stringResource(R.string.compare_move_to_trash)) }
            },
            dismissButton = { TextButton({ firstGoes = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** Which version this is, and what can be done with it. The sign is the one of its lines below. */
@Composable
private fun VersionCard(
    version: Version,
    colors: DiffColors.Side,
    lines: Int,
    state: CompareState.Compared,
    onOpen: (String) -> Unit,
    label: String,
    onKeep: () -> Unit,
) = Surface(Modifier.fillMaxWidth(), RoundedCornerShape(12.dp), MaterialTheme.colorScheme.surfaceContainer) {
    val note = version.note
    // The buttons have enough space around them.
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = if (note == null) 12.dp else 4.dp)) {
        Which(version, colors, lines.takeIf { state.same == null }, label)
        if (note != null) Actions {
            BannerButton(R.string.open) { onOpen(note.id) }
            if (state.first.note != null) TextButton(onKeep, enabled = state.saved) {
                Text(stringResource(R.string.compare_keep), textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun Which(version: Version, colors: DiffColors.Side, lines: Int?, label: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        val description = stringResource(colors.lines)
        Box(
            Modifier.background(colors.mark, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp).widthIn(min = 12.dp)
                .clearAndSetSemantics { contentDescription = description },
            Alignment.Center,
        ) { Text(colors.sign, color = colors.text, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium) }
        Text(label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    }
    val at = version.note?.editedAt ?: version.saved?.savedAt ?: 0
    Secondary(stringResource(R.string.reason_and_time, version.name, formatWhen(at)), Modifier.padding(top = 4.dp))
    if (lines != null) Secondary(pluralStringResource(R.plurals.compare_only_here, lines, lines))
    if (version.notUtf8) Secondary(stringResource(R.string.compare_not_utf8))
    if (version.hash == null) Secondary(stringResource(R.string.compare_unsaved))
}

@Composable
private fun Notices(state: CompareState.Compared) {
    val same = when (state.same) {
        Same.TEXTS -> R.string.compare_same
        Same.LINE_BREAKS -> R.string.compare_same_line_breaks
        Same.LINE_BREAKS_OR_MARK -> R.string.compare_same_mark
        Same.UNREADABLE -> R.string.compare_same_unreadable
        null -> null
    }
    if (same != null) Banner(R.drawable.ic_info, stringResource(same))
    if (state.comparison.diff.rough) Banner(R.drawable.ic_info, stringResource(R.string.compare_rough))
}

@Composable
private fun Secondary(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.bodyMedium,
)

@Composable
private fun FoldedRow(lines: Int, onClick: () -> Unit) = Box(
    Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.compare_unfold), onClick = onClick)
        .background(MaterialTheme.colorScheme.surfaceContainerLow).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
    Alignment.Center,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        PlainIcon(R.drawable.ic_down, tint = MaterialTheme.colorScheme.primary)
        Text(
            pluralStringResource(R.plurals.compare_unchanged, lines, lines),
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

/** How the text of the note looks, as in the editor. */
private class TextLook(style: TextStyle, val paint: Paint, val density: Density) {
    /** Here each line is a text of its own, which normally loses the space above and below it. */
    val style = style.copy(
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        textDirection = TextDirection.Ltr,
    )
    val fromRight = this.style.copy(textDirection = TextDirection.Rtl)
    val number = this.style.copy(fontSize = style.fontSize * NUMBER_SIZE)
}

@Composable
private fun rememberTextLook(settings: Settings): TextLook {
    val (style, paint, density) = Triple(settings.noteTextStyle(), rememberNotePaint(settings), LocalDensity.current)
    return remember(style, paint, density) { TextLook(style, paint, density) }
}

private const val NUMBER_SIZE = 0.75f

private fun numberWidth(look: TextLook, lines: Int): Dp =
    with(look.density) { (look.paint.measureText("0") * NUMBER_SIZE * lines.toString().length).toDp() + 4.dp }

/**
 * Always wrapped, whatever the editor does: two versions of a line can only be compared if both are on the screen from
 * the beginning to the end.
 */
@Composable
private fun DiffRow(diff: TextDiff, row: TextDiff.Row, numbers: Dp?, look: TextLook, colors: DiffColors) {
    val side = when (row.kind) {
        Kind.REMOVED -> colors.removed
        Kind.ADDED -> colors.added
        else -> null
    }
    val text = remember(diff, row) { diff.text(row) }
    val (shown, tabs) = remember(diff, row, look, side) { marked(text, diff.marks(row), side, look) }
    // A colour and a sign say nothing to a screen reader.
    val spoken = if (side == null) Modifier else {
        val description = stringResource(side.spoken, text.ifBlank { stringResource(R.string.compare_empty_line) })
        Modifier.clearAndSetSemantics { contentDescription = description }
    }
    // As in the editor, the numbers are always on the left. A note can have lines in both directions.
    InDirection(LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth().background(side?.line ?: Color.Transparent).then(spoken).padding(start = 8.dp, end = 16.dp)) {
            DisableSelection {
                if (numbers != null) Text(
                    if (row.part == 0) (row.line + 1).toString() else "",
                    Modifier.width(numbers).alignByBaseline().clearAndSetSemantics {},
                    color = side?.text ?: MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End,
                    softWrap = false,
                    style = look.number,
                )
                val width = with(look.density) { look.paint.measureText("0").toDp() }
                Text(
                    side?.sign.orEmpty(),
                    Modifier.padding(start = 6.dp, end = 10.dp).widthIn(min = width).alignByBaseline(),
                    color = side?.text ?: Color.Unspecified,
                    fontWeight = FontWeight.Bold,
                    style = look.style,
                )
            }
            val style = if (remember(text) { isRightToLeft(text) } == true) look.fromRight else look.style
            Text(shown, Modifier.weight(1f).alignByBaseline(), inlineContent = tabs, style = style)
        }
    }
}

private fun marked(
    text: String,
    marks: List<IntRange>,
    side: DiffColors.Side?,
    look: TextLook,
): Pair<AnnotatedString, Map<String, InlineTextContent>> {
    val (plain, tabs) = if ('\t' in text) withTabs(text, look.paint, look.density) else AnnotatedString(text) to emptyMap()
    if (side == null || marks.isEmpty()) return plain to tabs
    // A tab has the same length in both, so the places fit.
    return buildAnnotatedString {
        append(plain)
        for (mark in marks) addStyle(SpanStyle(background = side.mark), mark.first, mark.last + 1)
    } to tabs
}

/** The scheme of the app has no pair of colours for this. The usual red and green, in its tones. */
private class DiffColors(val removed: Side, val added: Side) {
    /** [line] is behind the whole line and [mark] behind what changed in it. */
    class Side(val sign: String, val line: Color, val mark: Color, val text: Color, @param:StringRes val lines: Int, @param:StringRes val spoken: Int)

    companion object {
        private fun of(removed: List<Long>, added: List<Long>): DiffColors {
            fun side(sign: String, colors: List<Long>, lines: Int, spoken: Int): Side {
                val (line, mark, text) = colors.map { Color(it) }
                return Side(sign, line, mark, text, lines, spoken)
            }
            return DiffColors(
                side("−", removed, R.string.compare_removed_lines, R.string.compare_removed_line),
                side("+", added, R.string.compare_added_lines, R.string.compare_added_line),
            )
        }

        private val LIGHT = of(listOf(0xFFFFE9E6, 0xFFFFB4AB, 0xFF93000A), listOf(0xFFD3F5EA, 0xFF84D6C2, 0xFF005144))
        private val DARK = of(listOf(0xFF3B1412, 0xFF8C1D18, 0xFFFFDAD6), listOf(0xFF0A2F28, 0xFF00594A, 0xFFA0F2DD))

        @Composable
        fun current() = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) DARK else LIGHT
    }
}
