package skobkin.bankrobber.ui.finance.rules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import skobkin.bankrobber.R
import skobkin.bankrobber.ui.finance.currencies.SystemBarIcons
import skobkin.bankrobber.ui.finance.errorText
import skobkin.bankrobber.ui.finance.fieldError
import skobkin.bankrobber.ui.finance.refusal
import skobkin.bankrobber.ui.finance.transactions.choiceShape
import skobkin.bankrobber.ui.selectedMark

@Composable
internal fun say(words: Words): String {
    val args = words.args.map { if (it is Words) say(it) else it }
    return stringResource(words.id, *args.toTypedArray())
}

/** The messages of the errors that [at] picks. */
@Composable
internal fun messages(errors: List<DraftError>, at: (DraftError) -> Boolean): String? =
    messages(errors, null, at)

@Composable
internal fun messages(errors: List<DraftError>, draft: RuleDraft?, at: (DraftError) -> Boolean): String? {
    val found = errors.filter(at).map { say(errorWords(it, draft)) }.distinct()
    return found.joinToString("\n").ifEmpty { null }
}

/** For an error that belongs to no field. */
@Composable
internal fun Problem(message: String?) {
    if (message != null) Text(message, Modifier.refusal(message), color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Text that is matched as it is written must not be changed by the keyboard. */
internal val exactKeyboard =
    KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false)

@Composable
internal fun RuleField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    error: String?,
    supporting: String? = null,
    keyboard: KeyboardOptions = exactKeyboard,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        isError = error != null,
        supportingText = errorText(error ?: supporting),
        keyboardOptions = keyboard,
        modifier = Modifier.fillMaxWidth().fieldError(error).staysInView(error),
    )
}

private const val SETTLED = 500L

/** Not as the keyboard closes: whoever closes it may be scrolling elsewhere already. */
internal fun comesBack(focused: Boolean, keyboard: Int, before: Int): Boolean = focused && keyboard >= before

/**
 * Later messages of a refused save scroll on from the field that took the focus. This brings it back,
 * again as the keyboard takes more of the screen.
 */
@Composable
internal fun Modifier.staysInView(error: String?): Modifier {
    val requester = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current)
    if (error != null) {
        val before = remember { intArrayOf(0) }
        LaunchedEffect(focused, keyboard) {
            val wanted = comesBack(focused, keyboard, before[0])
            before[0] = keyboard
            if (!wanted) return@LaunchedEffect
            // After the keyboard has settled and the scrolls to the other messages have ended.
            delay(SETTLED)
            requester.bringIntoView()
        }
    }
    return bringIntoViewRequester(requester).onFocusChanged { focused = it.hasFocus }
}

/** A chosen value as a button, with what is wrong with it below. */
@Composable
internal fun PickButton(label: String, value: String, error: String? = null, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().refusal(error)) {
        OutlinedButton(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .semantics { if (error != null) error(error) },
            shape = choiceShape,
        ) {
            Text(stringResource(R.string.rules_line, label, value), Modifier.fillMaxWidth())
        }
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
internal fun <T> Chips(
    label: String?,
    options: List<T>,
    selected: (T) -> Boolean,
    text: @Composable (T) -> String,
    onClick: (T) -> Unit,
) {
    Column {
        if (label != null) Text(label, style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (option in options) {
                val on = selected(option)
                FilterChip(
                    selected = on,
                    onClick = { onClick(option) },
                    label = { Text(text(option)) },
                    leadingIcon = selectedMark(on),
                )
            }
        }
    }
}

/** One of a few values, chosen from a menu. */
@Composable
internal fun <T> Menu(
    label: String,
    chosen: T,
    options: List<T>,
    text: @Composable (T) -> String,
    onPick: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        PickButton(label, text(chosen)) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (option in options) {
                DropdownMenuItem(
                    text = { Text(text(option)) },
                    leadingIcon = selectedMark(option == chosen),
                    onClick = {
                        open = false
                        onPick(option)
                    },
                )
            }
        }
    }
}

@Composable
internal fun CheckRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange)
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onCheckedChange = null)
        Text(text, Modifier.weight(1f))
    }
}

@Composable
internal fun SwitchRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
internal fun RadioRow(title: String, explanation: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(title)
            if (explanation != null) Hint(explanation)
        }
    }
}

/** A numbered entry of a list, with its title as a heading. */
@Composable
internal fun Entry(title: String, content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
            content()
        }
    }
}

/** A button whose label alone would not say what it acts on. */
@Composable
internal fun NamedButton(text: String, description: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick, enabled = enabled, modifier = Modifier.semantics { contentDescription = description }) {
        Text(text)
    }
}

/** The heading of a part that can be folded away; [summary] says what it holds. */
@Composable
internal fun FoldHeader(title: String, summary: String, expanded: Boolean, onToggle: () -> Unit) {
    val state = stringResource(if (expanded) R.string.institutions_expanded else R.string.institutions_collapsed)
    Row(
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClick = onToggle)
            .heightIn(min = 48.dp)
            .padding(vertical = 4.dp)
            .semantics {
                heading()
                stateDescription = state
            },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Hint(summary)
        }
        Text(
            stringResource(if (expanded) R.string.rules_fold_hide else R.string.rules_fold_show),
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

/** A screen over the editor. It fills the window like the other pickers, and for the same reason. */
@Composable
internal fun FullDialog(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        SystemBarIcons()
        Surface(Modifier.fillMaxSize().semantics { paneTitle = title }) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                    Text(
                        title,
                        Modifier.weight(1f).padding(horizontal = 8.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
                content()
            }
        }
    }
}

class PickOption(val text: String, val selected: Boolean, val pick: () -> Unit)

/** A choice that is open over the editor; [empty] is said if there is nothing to choose. */
class Pick(
    val title: String,
    val options: List<PickOption>,
    val empty: String? = null,
    val notes: List<String> = emptyList(),
)

@Composable
internal fun PickDialog(pick: Pick, onDismiss: () -> Unit) {
    FullDialog(pick.title, onDismiss) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            for (note in pick.notes) Text(note)
            if (pick.options.isEmpty() && pick.empty != null) Text(pick.empty)
            for (option in pick.options) {
                RadioRow(option.text, null, option.selected) {
                    onDismiss()
                    option.pick()
                }
            }
        }
    }
}
