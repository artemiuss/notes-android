package io.github.artemiuss.notes.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.artemiuss.notes.R

/**
 * For names and texts of the user among the texts of the app: the letters decide in which direction they are read, but they
 * begin on the same side as everything else on the screen.
 */
@Composable
internal fun TextStyle.ofUser(): TextStyle = copy(
    textDirection = TextDirection.Content,
    textAlign = if (LocalLayoutDirection.current == LayoutDirection.Ltr) TextAlign.Left else TextAlign.Right,
)

/** Beside words that say the same, an icon has no description. */
@Composable
internal fun PlainIcon(@DrawableRes icon: Int, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) =
    Icon(painterResource(icon), contentDescription = null, modifier, tint)

@Composable
internal fun IconAction(@DrawableRes icon: Int, description: String, onClick: () -> Unit) =
    IconButton(onClick) { Icon(painterResource(icon), description) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BackScreen(
    title: String,
    onBack: () -> Unit,
    snackbar: SnackbarHostState,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) = Scaffold(
    topBar = {
        TopAppBar(
            title = {
                // This can be the name of a note.
                Text(title, Modifier.semantics { heading() }, overflow = TextOverflow.Ellipsis, maxLines = 1, style = LocalTextStyle.current.ofUser())
            },
            navigationIcon = { IconAction(R.drawable.ic_back, stringResource(R.string.back), onBack) },
            actions = actions,
        )
    },
    snackbarHost = { SnackbarHost(snackbar) },
    containerColor = MaterialTheme.colorScheme.surface,
    content = content,
)

@Composable
internal fun StateLabel(
    state: NoteState,
    modifier: Modifier = Modifier,
    text: String = stringResource(state.text),
    lines: Int = Int.MAX_VALUE,
) {
    val colors = MaterialTheme.colorScheme
    val (background, foreground) = when (state.style) {
        NoteState.Style.PLAIN -> Color.Transparent to colors.onSurfaceVariant
        NoteState.Style.NOTICE -> colors.tertiaryContainer to colors.onTertiaryContainer
        NoteState.Style.PROBLEM -> colors.errorContainer to colors.onErrorContainer
    }
    val chip = state.style != NoteState.Style.PLAIN
    Row(
        modifier
            .background(background, RoundedCornerShape(8.dp))
            .heightIn(min = 24.dp)
            .padding(start = if (chip) 8.dp else 0.dp, end = if (chip) 10.dp else 0.dp, top = 2.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlainIcon(state.icon, Modifier.size(16.dp), foreground)
        val typography = MaterialTheme.typography
        Text(
            text,
            color = foreground,
            overflow = TextOverflow.Ellipsis,
            maxLines = lines,
            style = if (chip) typography.labelMedium else typography.bodySmall,
        )
    }
}

/** Something the user should know, above the content. */
@Composable
internal fun Banner(
    @DrawableRes icon: Int,
    text: String,
    modifier: Modifier = Modifier,
    problem: Boolean = false,
    actions: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(12.dp),
        color = if (problem) colors.errorContainer else colors.surfaceContainer,
        contentColor = if (problem) colors.onErrorContainer else colors.onSurface,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = if (actions == null) 12.dp else 4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                PlainIcon(icon, tint = if (problem) colors.onErrorContainer else colors.primary)
                Text(text, Modifier.weight(1f).padding(vertical = 2.dp), style = MaterialTheme.typography.bodyMedium)
            }
            if (actions != null) Actions(actions)
        }
    }
}

/** Buttons at the end of a card. They wrap when the font is large. */
@Composable
internal fun Actions(content: @Composable () -> Unit) = FlowRow(
    Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
) { content() }

@Composable
internal fun BannerButton(@StringRes text: Int, problem: Boolean = false, onClick: () -> Unit) {
    // Inside an error banner, the primary colour would be hard to read.
    val color = if (problem) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.primary
    TextButton(onClick) { Text(stringResource(text), color = color, textAlign = TextAlign.Center) }
}

@Composable
internal fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Surface(
    modifier.fillMaxWidth(),
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surfaceContainer,
) { Column(Modifier.padding(16.dp), content = content) }

@Composable
internal fun SectionTitle(@StringRes text: Int, modifier: Modifier = Modifier) = Text(
    stringResource(text),
    modifier.padding(top = 18.dp, bottom = 8.dp).semantics { heading() },
    color = MaterialTheme.colorScheme.primary,
    style = MaterialTheme.typography.titleSmall,
)

/** For an empty list or something that could not be loaded. */
@Composable
internal fun CenteredHint(text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) = Column(
    modifier.fillMaxSize().padding(32.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    Text(
        text,
        Modifier.widthIn(max = 400.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyLarge,
    )
    action?.invoke()
}

@Composable
internal fun Waiting(modifier: Modifier = Modifier) =
    Box(modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }

/** The extension is shown but cannot be changed here. */
@Composable
internal fun RenameDialog(name: String, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    val extension = listOf(".md", ".txt").firstOrNull { name.endsWith(it, ignoreCase = true) }
        ?.let { name.takeLast(it.length) }.orEmpty()
    val stem = name.dropLast(extension.length)
    val entered = rememberTextFieldState(stem, TextRange(0, stem.length))
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val valid = entered.text.isNotBlank()
    fun done() {
        if (!valid) return
        val new = entered.text.toString().trim().removeSuffix(extension)
        if (new != stem) onRename(new + extension)
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename)) },
        text = {
            OutlinedTextField(
                entered,
                Modifier.fillMaxWidth().focusRequester(focus),
                label = { Text(stringResource(R.string.name)) },
                // By itself, Android would put the dot of ".md" behind it in Arabic and Hebrew.
                suffix = { Text(extension, style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr)) },
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                onKeyboardAction = { done() },
            )
        },
        confirmButton = { Button(::done, enabled = valid) { Text(stringResource(R.string.rename)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
