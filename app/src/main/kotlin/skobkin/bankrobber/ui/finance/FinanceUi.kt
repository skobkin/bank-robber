package skobkin.bankrobber.ui.finance

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.Limits
import skobkin.bankrobber.finance.TextField
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.finance.showsNothing
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.StorageProblem
import skobkin.bankrobber.ui.AcknowledgementRow
import skobkin.bankrobber.ui.AttentionCard
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.MessageDialog
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.clearingNeedsTick

/** Erasing is offered for these, and while records are unreadable. */
internal fun canErase(state: FinanceState): Boolean = when (state) {
    FinanceState.Loading -> false
    is FinanceState.Unavailable ->
        state.problem != StorageProblem.NOT_WRITABLE
    is FinanceState.Ready -> state.readOnly
}

/** As [clearingNeedsTick]. [problem] is null for unreadable records, next to which there may be readable ones. */
internal fun eraseNeedsTick(problem: StorageProblem?, sdk: Int): Boolean =
    problem == null || clearingNeedsTick(problem, sdk)

/**
 * The body of a finance screen: progress, the storage problem, or [content] below a warning while the
 * catalog is read-only. Also shows [FinanceViewModel.error], so screens must not show it again.
 */
@Composable
fun FinanceContent(
    model: FinanceViewModel,
    padding: PaddingValues,
    /** What the read-only warning says of this screen. */
    readOnlyBody: Int = R.string.finance_read_only_body,
    content: @Composable (FinanceState.Ready) -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    var confirmErase by rememberSaveable { mutableStateOf(false) }
    val erasable = canErase(state)
    LaunchedEffect(state) {
        if (state != FinanceState.Loading && !erasable) confirmErase = false
    }

    BoxWithConstraints(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
        val halfHeight = maxHeight / 2
        when (val current = state) {
            FinanceState.Loading -> {
                val loading = stringResource(R.string.finance_loading)
                CircularProgressIndicator(
                    Modifier.align(Alignment.Center).semantics { contentDescription = loading },
                )
            }
            is FinanceState.Unavailable -> Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                ProblemCard(current.problem, model, onErase = { confirmErase = true }.takeIf { erasable })
            }
            is FinanceState.Ready -> Column(Modifier.fillMaxSize()) {
                if (current.readOnly) {
                    // Scrolls by itself, so that a large font cannot push the content off the screen.
                    Box(Modifier.heightIn(max = halfHeight).verticalScroll(rememberScrollState())) {
                        ReadOnlyCard(current.unreadable, readOnlyBody, model, onErase = { confirmErase = true })
                    }
                }
                // For what the screen says of things the catalog does not have.
                CompositionLocalProvider(LocalReadOnly provides current.readOnly) { content(current) }
            }
        }
    }

    if (confirmErase && erasable) {
        val problem = (state as? FinanceState.Unavailable)?.problem
        EraseDialog(
            needsTick = eraseNeedsTick(problem, Build.VERSION.SDK_INT),
            busy = model.busy,
            onConfirm = {
                confirmErase = false
                model.reset()
            },
            onDismiss = { confirmErase = false },
        )
    }
    MessageDialog(model.error, model::clearError)
}

@Composable
private fun ProblemCard(problem: StorageProblem, model: FinanceViewModel, onErase: (() -> Unit)?) {
    val body = when (problem) {
        StorageProblem.KEY_LOST -> R.string.finance_key_lost_body
        StorageProblem.KEYSTORE_UNAVAILABLE -> R.string.finance_keystore_body
        StorageProblem.DATABASE_UNAVAILABLE -> R.string.finance_database_body
        StorageProblem.NOT_WRITABLE -> R.string.finance_not_writable_body
    }
    AttentionCard(problemTitle(problem), body) { ProblemActions(model, onErase) }
}

/** What the finance screens call each failure of the storage. */
internal fun problemTitle(problem: StorageProblem): Int = when (problem) {
    StorageProblem.KEY_LOST -> R.string.finance_key_lost_title
    StorageProblem.KEYSTORE_UNAVAILABLE -> R.string.finance_keystore_title
    StorageProblem.DATABASE_UNAVAILABLE -> R.string.finance_database_title
    StorageProblem.NOT_WRITABLE -> R.string.finance_not_writable_title
}

@Composable
private fun ReadOnlyCard(unreadable: Int, body: Int, model: FinanceViewModel, onErase: () -> Unit) {
    AttentionCard(
        R.string.finance_read_only_title,
        body,
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        extra = pluralStringResource(R.plurals.finance_unreadable, unreadable, unreadable),
    ) { ProblemActions(model, onErase) }
}

@Composable
private fun ProblemActions(model: FinanceViewModel, onErase: (() -> Unit)?) {
    FlowRow {
        TextButton(onClick = model::retry, enabled = !model.busy) { Text(stringResource(R.string.retry)) }
        if (onErase != null) {
            TextButton(onClick = onErase, enabled = !model.busy) { Text(stringResource(R.string.finance_erase)) }
        }
    }
}

@Composable
private fun EraseDialog(needsTick: Boolean, busy: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    var acknowledged by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.finance_erase_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(if (needsTick) R.string.finance_erase_intact_body else R.string.finance_erase_body))
                if (needsTick) {
                    AcknowledgementRow(stringResource(R.string.finance_erase_ack), acknowledged) { acknowledged = it }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !busy && (!needsTick || acknowledged)) {
                Text(stringResource(R.string.finance_erase_confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * A form with a save action. Leaving it asks first while [dirty], and is not possible during a save.
 * [content] is laid out in a scrolling column. A form with several ways to save passes a [bottomBar]
 * instead of [onSave].
 */
@Composable
fun FormScreen(
    title: String,
    model: FinanceViewModel,
    dirty: Boolean,
    onSave: (() -> Unit)? = null,
    onBack: () -> Unit,
    bottomBar: @Composable () -> Unit = {},
    readOnlyBody: Int = R.string.finance_read_only_body,
    content: @Composable ColumnScope.(FinanceState.Ready) -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val leave = {
        // During a save it is too late to discard and too early to know that the text is safe.
        if (!model.busy) {
            if (dirty) {
                // Or the keyboard comes back with the form, and what is below it moves.
                focusManager.clearFocus()
                confirmDiscard = true
            } else {
                onBack()
            }
        }
    }
    BackHandler(enabled = dirty || model.busy, onBack = leave)
    val refusalFocus = remember { RefusalFocus(model.refusals) }

    // The form still takes taps while it fades out, when what was typed may have been discarded.
    Screen(
        title = title,
        onBack = dropUnlessStarted(block = leave),
        actions = {
            val ready = state as? FinanceState.Ready
            if (onSave != null) {
                TextButton(
                    onClick = dropUnlessStarted(block = onSave),
                    enabled = ready != null && model.canChange(ready),
                ) {
                    Text(stringResource(R.string.finance_save))
                }
            }
        },
        bottomBar = bottomBar,
    ) { padding ->
        FinanceContent(model, padding, readOnlyBody) { ready ->
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Ahead of the fields, so that its effect starts before theirs.
                LaunchedEffect(model.refusals) {
                    refusalFocus.composed = true
                    if (model.refusals == refusalFocus.handled) return@LaunchedEffect
                    refusalFocus.handled = model.refusals
                    refusalFocus.due = true
                    // The field at fault takes the focus in the first frame.
                    repeat(2) { withFrameNanos {} }
                    // There is none. A focused field would be scrolled back into view as the keyboard opens.
                    if (refusalFocus.due) focusManager.clearFocus()
                    refusalFocus.due = false
                }
                CompositionLocalProvider(
                    LocalRefusals provides model.refusals,
                    LocalRefusalFocus provides refusalFocus,
                    LocalReadOnly provides ready.readOnly,
                ) { content(ready) }
            }
        }
    }

    if (confirmDiscard) {
        DiscardDialog(
            onConfirm = {
                confirmDiscard = false
                onBack()
            },
            onDismiss = { confirmDiscard = false },
        )
    }
}

@Composable
fun DiscardDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ConfirmDialog(
        title = stringResource(R.string.finance_discard_title),
        text = stringResource(R.string.finance_discard_body),
        confirm = stringResource(R.string.finance_discard_confirm),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

/** Why something cannot be deleted, with the entities that block it. */
@Composable
fun BlockedDialog(title: String, reason: String, names: List<String>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(reason)
                for (name in names) Text(name)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}

/** The supporting text of a field with an [error], null without one. */
fun errorText(error: String?): (@Composable () -> Unit)? = error?.let { { Text(it) } }

/**
 * Whether the surrounding form shows a read-only catalog. Its text fields then stay enabled but cannot
 * be edited: the text of a disabled field is faint and cannot be scrolled.
 */
internal val LocalReadOnly = compositionLocalOf { false }

/** [FinanceViewModel.refusals] of the surrounding form. */
private val LocalRefusals = compositionLocalOf { 0 }

/** Who gets the focus after a refused save. [handled] counts the refusals that were acted on. */
private class RefusalFocus(var handled: Int) {
    /** Set until a field at fault has taken the focus. */
    var due = false

    /** False during the first composition. A message that is there by then is an old one of a restored form. */
    var composed = false
}

private val LocalRefusalFocus = compositionLocalOf<RefusalFocus?> { null }

/**
 * For what shows the [message] of a refusal: brings it into view when it appears and at every further
 * refused save, but not when the form is restored with it, and has screen readers announce it.
 */
fun Modifier.refusal(message: String?): Modifier = refusal(message, ofSave = true, focus = false)

/**
 * [ofSave] is false for a message that later refused saves are not about. [focus] is true for a text
 * field, which then takes the focus at a refused save.
 */
private fun Modifier.refusal(message: String?, ofSave: Boolean, focus: Boolean): Modifier = if (message == null) {
    this
} else {
    composed {
        val requester = remember { BringIntoViewRequester() }
        val focusRequester = remember { FocusRequester() }
        val refusalFocus = LocalRefusalFocus.current
        val refused = message to if (ofSave) LocalRefusals.current else 0
        // A restored form keeps its scroll position, as after a rotation or on the way back from a new currency.
        val restored = remember(refused) { refusalFocus?.composed == false }
        LaunchedEffect(refused) {
            if (restored) return@LaunchedEffect
            // It may only just have appeared, as in details opened for it, and is not laid out yet.
            withFrameNanos {}
            // Only the first field at fault, and not when the message moves while something is edited.
            if (focus && refusalFocus?.due == true) {
                refusalFocus.due = false
                focusRequester.requestFocus()
            }
            requester.bringIntoView()
        }
        val shown = bringIntoViewRequester(requester).semantics { liveRegion = LiveRegionMode.Polite }
        if (focus) shown.focusRequester(focusRequester) else shown
    }
}

/**
 * For a text field: lets screen readers say what is wrong with it, brings it into view and, at a
 * refused save, focuses it, so that it stays in view when the keyboard opens. An error [ofInput] is
 * about something typed that was not taken over; refused saves are not about it.
 */
fun Modifier.fieldError(error: String?, ofInput: Boolean = false): Modifier =
    if (error == null) this else refusal(error, ofSave = !ofInput, focus = !ofInput).semantics { error(error) }

internal fun canAddAlias(aliases: List<String>): Boolean = aliases.size < Limits.ALIASES

/**
 * Cuts a huge paste, which would not fit into saved state. What is left is still over [limit], so
 * saving reports it.
 */
internal fun capInput(new: String, old: String, limit: Int): String {
    val cap = limit * 2
    if (new.length <= maxOf(cap, old.length)) return new
    return new.take(if (new[cap - 1].isHighSurrogate()) cap - 1 else cap)
}

private val LINE_BREAK = Regex("\r\n|[\n\u000B\u000C\r\u0085\u2028\u2029]")

/**
 * [capInput] for a field of one line. It would show only the first line of a pasted text but hand on
 * all of it, so line breaks inside become spaces and those at the ends are dropped: what is stored
 * is what is shown. The cut comes last, so that what it leaves is still over [limit].
 */
internal fun lineInput(new: String, old: String, limit: Int): String {
    val lines = new.split(LINE_BREAK).dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }
    return capInput(lines.joinToString(" "), old, limit)
}

@Composable
fun NameField(
    value: String,
    onValueChange: (String) -> Unit,
    error: String?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: String = stringResource(R.string.finance_name),
) {
    val readOnly = LocalReadOnly.current
    OutlinedTextField(
        value = value,
        onValueChange = { onValueChange(lineInput(it, value, Limits.NAME)) },
        label = { Text(label) },
        singleLine = true,
        enabled = enabled || readOnly,
        readOnly = readOnly,
        isError = error != null,
        supportingText = errorText(error),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
        modifier = modifier.fillMaxWidth().fieldError(error),
    )
}

@Composable
fun NotesField(
    value: String,
    onValueChange: (String) -> Unit,
    error: String?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val readOnly = LocalReadOnly.current
    OutlinedTextField(
        value = value,
        onValueChange = { onValueChange(capInput(it, value, Limits.NOTES)) },
        label = { Text(stringResource(R.string.finance_notes)) },
        minLines = 3,
        maxLines = 10,
        enabled = enabled || readOnly,
        readOnly = readOnly,
        isError = error != null,
        supportingText = errorText(error),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = modifier.fillMaxWidth().fieldError(error),
    )
}

/** Whether [violation] is about one alias, and not about the list as a whole. */
internal fun isAboutOneAlias(violation: Violation): Boolean = violation == Violation.AliasBlank ||
    violation is Violation.AliasRepeated ||
    violation is Violation.TooLong && violation.field == TextField.ALIAS

/** The field at fault, or null if no field (any longer) matches [violation]. */
internal fun faultyAlias(aliases: List<String>, violation: Violation?): Int? = when (violation) {
    Violation.AliasBlank -> aliases.indexOfFirst(::showsNothing)
    is Violation.AliasRepeated ->
        if (aliases.count { it == violation.alias } > 1) aliases.lastIndexOf(violation.alias) else -1
    is Violation.TooLong ->
        if (violation.field == TextField.ALIAS) aliases.indexOfFirst { it.length > violation.limit } else -1
    else -> -1
}.takeIf { it >= 0 }

/**
 * One field per alias, kept exactly as typed. [error] is the violation that concerns the aliases, if
 * any. One about a single alias shows at that field, and no longer once no field matches it.
 */
@Composable
fun AliasEditor(
    aliases: List<String>,
    onChange: (List<String>) -> Unit,
    error: Violation?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val message = error?.let { violationText(it) }
    val readOnly = LocalReadOnly.current
    val faulty = faultyAlias(aliases, error)
    val focusManager = LocalFocusManager.current
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.finance_aliases_hint))
        aliases.forEachIndexed { index, alias ->
            val fieldMessage = message.takeIf { index == faulty }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = alias,
                    onValueChange = { typed ->
                        onChange(aliases.toMutableList().also { it[index] = lineInput(typed, alias, Limits.ALIAS) })
                    },
                    label = { Text(stringResource(R.string.finance_alias, index + 1)) },
                    singleLine = true,
                    enabled = enabled || readOnly,
                    readOnly = readOnly,
                    isError = fieldMessage != null,
                    supportingText = errorText(fieldMessage),
                    // The keyboard must not change what is typed.
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                    ),
                    modifier = Modifier.weight(1f).fieldError(fieldMessage),
                )
                IconButton(
                    onClick = {
                        // The cursor would stay in this place, where another alias moves up.
                        focusManager.clearFocus()
                        onChange(aliases.filterIndexed { other, _ -> other != index })
                    },
                    enabled = enabled,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_delete),
                        stringResource(R.string.finance_alias_remove, index + 1),
                    )
                }
            }
        }
        if (message != null && !isAboutOneAlias(error)) {
            Text(message, Modifier.refusal(message), color = MaterialTheme.colorScheme.error)
        }
        TextButton(onClick = { onChange(aliases + "") }, enabled = enabled && canAddAlias(aliases)) {
            Text(stringResource(R.string.finance_alias_add))
        }
    }
}
