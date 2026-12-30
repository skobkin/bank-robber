package skobkin.bankrobber.ui.finance.rules

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.rules.Outcome
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.HistorySnapshot
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.ui.MessageDialog
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.finance.institutions.SectionTitle
import skobkin.bankrobber.ui.finance.problemTitle
import skobkin.bankrobber.ui.history.EventSummary
import java.text.NumberFormat

/** A list with no more entries than this is open from the start. */
private const val OPEN_UP_TO = 5

/** What is said of an entry whose notification [history] does not hold. */
internal fun missingEntryText(history: HistorySnapshot): Int = when {
    history.stopped -> R.string.rules_comparison_entry_unavailable
    history.loading -> R.string.loading
    history.unreadableCount > 0 -> R.string.rules_comparison_entry_unavailable
    else -> R.string.rules_comparison_entry_deleted
}

/** What is said where no difference was found. */
internal fun unchangedText(compared: Int, unchecked: Int): Int? = when {
    unchecked == 0 -> R.string.rules_comparison_nothing
    unchecked < compared -> R.string.rules_comparison_nothing_others
    else -> null
}

/** The way from the editor to the comparison. */
@Composable
internal fun CompareSection(onCompare: () -> Unit) {
    Column {
        OutlinedButton(onClick = dropUnlessStarted(block = onCompare)) {
            Text(stringResource(R.string.rules_compare))
        }
        Hint(stringResource(R.string.rules_compare_hint))
    }
}

/** What the draft of the editor would change for the recorded notifications of its app. */
@Composable
fun ComparisonScreen(model: RuleEditorViewModel, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val finance by model.state.collectAsStateWithLifecycle()
    val rules by model.rulesState.collectAsStateWithLifecycle()
    val state by model.comparison.state.collectAsStateWithLifecycle()
    val history by model.history.collectAsStateWithLifecycle(HistorySnapshot())

    Screen(stringResource(R.string.rules_comparison_title), onBack) { padding ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val ready = finance as? FinanceState.Ready
            val draft = model.editing?.draft
            val unavailable = (finance as? FinanceState.Unavailable)?.problem
            when {
                model.gone -> block { Text(stringResource(R.string.rules_editor_gone)) }
                rules is RulesState.Unavailable -> block {
                    Text(stringResource(R.string.rules_unavailable_body))
                    TextButton(onClick = model::retryRules) { Text(stringResource(R.string.retry)) }
                }
                unavailable != null -> block { Text(stringResource(problemTitle(unavailable))) }
                ready == null || draft == null || rules !is RulesState.Ready ->
                    block { Text(stringResource(R.string.finance_loading)) }
                else -> {
                    block {
                        Hint(stringResource(R.string.rules_comparison_basis))
                        if (!draft.enabled) Text(stringResource(R.string.rules_comparison_disabled))
                        val institution = draft.institutionId?.let(ready.catalog.institutions::get)
                        if (institution?.archived == true) {
                            Text(stringResource(R.string.rules_institution_archived))
                        } else if (institution != null && draft.packageName.isNotBlank() &&
                            draft.packageName.trim() !in institution.packages
                        ) {
                            Text(stringResource(R.string.rules_not_linked))
                        }
                    }
                    when (val current = state) {
                        is ComparisonState.Done -> done(model, current, history, onOpen)
                        else -> block { Unfinished(model, current) }
                    }
                }
            }
        }
    }
    MessageDialog(model.error, model::clearError)
}

/** One item of the list, as wide as the screen but for its margins. */
private fun LazyListScope.block(content: @Composable () -> Unit) = item {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
    }
}

/** What is said while there is no result. */
@Composable
private fun Unfinished(model: RuleEditorViewModel, state: ComparisonState) {
    val comparison = model.comparison
    @Composable
    fun said(@StringRes text: Int) {
        Text(stringResource(text), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    @Composable
    fun startButton(@StringRes label: Int) {
        Button(onClick = comparison::start) { Text(stringResource(label)) }
    }
    @Composable
    fun cancelButton() {
        OutlinedButton(onClick = comparison::cancel) { Text(stringResource(R.string.cancel)) }
    }
    when (state) {
        is ComparisonState.Idle -> {
            said(
                when (state.why) {
                    Idle.NONE -> R.string.rules_comparison_none
                    Idle.CANCELLED -> R.string.rules_comparison_cancelled
                    Idle.DISCARDED -> R.string.rules_comparison_discarded
                    Idle.LOST -> R.string.rules_comparison_lost
                    Idle.FAILED -> R.string.rules_comparison_failed
                },
            )
            startButton(if (state.why == Idle.NONE) R.string.rules_comparison_start else R.string.rules_comparison_again)
        }
        is ComparisonState.Waiting -> {
            val read by state.read.collectAsStateWithLifecycle()
            said(R.string.history_loading)
            if (read > 0) Text(counted(R.plurals.rules_comparison_read, read))
            LinearProgressIndicator(Modifier.fillMaxWidth())
            cancelButton()
        }
        ComparisonState.Stopped -> {
            said(R.string.rules_comparison_stopped)
            Button(onClick = model::retryHistory, enabled = !model.busy) { Text(stringResource(R.string.retry)) }
        }
        is ComparisonState.Running -> {
            val done by state.done.collectAsStateWithLifecycle()
            said(R.string.rules_comparison_running)
            Text(stringResource(R.string.rules_comparison_progress, number(done), number(state.total)))
            LinearProgressIndicator(
                progress = { if (state.total == 0) 0f else done.toFloat() / state.total },
                Modifier.fillMaxWidth(),
            )
            cancelButton()
        }
        is ComparisonState.Refused -> said(
            when (state.why) {
                Refusal.NO_APP -> R.string.rules_comparison_no_app
                Refusal.NO_INSTITUTION -> R.string.rules_comparison_no_institution
                Refusal.MISTAKES -> R.string.rules_comparison_mistakes
            },
        )
        is ComparisonState.Done -> Unit
    }
}

private fun number(value: Int): String = NumberFormat.getIntegerInstance().format(value)

@Composable
private fun counted(@PluralsRes id: Int, count: Int): String = pluralStringResource(id, count, number(count))

private fun LazyListScope.done(
    model: RuleEditorViewModel,
    done: ComparisonState.Done,
    history: HistorySnapshot,
    onOpen: (String) -> Unit,
) {
    val result = done.result
    block {
        Text(
            when {
                result.compared > 0 -> counted(R.plurals.rules_comparison_compared, result.compared)
                result.unreadable > 0 -> stringResource(R.string.rules_comparison_none_readable)
                else -> stringResource(R.string.rules_comparison_none_recorded)
            },
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyLarge,
        )
        if (result.savedForOtherApp) Text(stringResource(R.string.rules_comparison_other_app))
        if (result.unreadable > 0) Text(counted(R.plurals.rules_comparison_unreadable, result.unreadable))
        if (result.stopped) Text(stringResource(R.string.rules_comparison_incomplete))
        val arrived = result.arrivedSince(history)
        if (arrived > 0) Text(counted(R.plurals.rules_comparison_arrived, arrived))
        // Otherwise the same notifications would be compared again.
        if (arrived > 0 || result.stopped) {
            OutlinedButton(onClick = model.comparison::start) {
                Text(stringResource(R.string.rules_comparison_again))
            }
        }
    }
    if (result.compared == 0) return
    block {
        SectionTitle(stringResource(R.string.rules_comparison_counts))
        for (outcome in Outcome.entries) {
            val before = result.before[outcome] ?: 0
            val after = result.after[outcome] ?: 0
            if (before == 0 && after == 0) continue
            Column(Modifier.semantics(mergeDescendants = true) {}) {
                Text(stringResource(outcomeTitle(outcome)), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.rules_comparison_both, counted(before), counted(after)))
            }
        }
        if (result.errors.isNotEmpty()) {
            for (error in result.errors.sorted()) Text(stringResource(errorReasonText(error)))
        }
    }
    block {
        SectionTitle(stringResource(R.string.rules_comparison_changes))
        if (result.unchecked > 0) {
            Text(counted(R.plurals.rules_comparison_unchecked, result.unchecked))
        }
        if (result.differences.isEmpty()) {
            unchangedText(result.compared, result.unchecked)?.let { Text(stringResource(it)) }
        }
    }
    val stored = history.events.associateBy { it.event.id }
    for (change in Change.entries) {
        val entries = result.differences[change] ?: continue
        val open = (change in done.toggled) != (entries.size <= OPEN_UP_TO)
        block {
            FoldHeader(
                stringResource(changeTitle(change)),
                counted(R.plurals.rules_comparison_entries, entries.size),
                open,
            ) { model.comparison.toggle(change) }
            if (change == Change.OTHER) Hint(stringResource(R.string.rules_comparison_other_hint))
        }
        if (open) {
            items(entries, key = { "$change ${it.eventId}" }) { difference ->
                Entry(difference, stored[difference.eventId], history, onOpen)
            }
        }
    }
}

/** A count in the table, where zero is said in a word. */
@Composable
private fun counted(count: Int): String =
    if (count == 0) stringResource(R.string.rules_comparison_no_one) else number(count)

/** The notification is shown from the history, as the result holds nothing of it. */
@Composable
private fun Entry(difference: Difference, stored: StoredEvent?, history: HistorySnapshot, onOpen: (String) -> Unit) {
    val open = dropUnlessStarted { onOpen(difference.eventId) }
    Column(
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClick = open)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (stored != null) {
            EventSummary(stored)
        } else {
            Text(stringResource(missingEntryText(history)))
        }
        if (difference.before != difference.after) {
            Text(
                stringResource(
                    R.string.rules_comparison_both,
                    stringResource(statusText(difference.before)),
                    stringResource(statusText(difference.after)),
                ),
                color = MaterialTheme.colorScheme.primary,
            )
        }
        val values = difference.values.sorted().map { stringResource(valueText(it, difference.transfer)) }
        if (values.isNotEmpty()) {
            Text(
                stringResource(R.string.rules_comparison_different, values.joinToString(", ")),
                color = MaterialTheme.colorScheme.primary,
            )
        } else if (difference.before == difference.after) {
            Text(
                stringResource(R.string.rules_comparison_different_open),
                color = MaterialTheme.colorScheme.primary,
            )
        }
        difference.error?.let { Text(stringResource(errorReasonText(it))) }
    }
    HorizontalDivider()
}

@StringRes
private fun outcomeTitle(outcome: Outcome): Int = when (outcome) {
    Outcome.COMPLETE -> R.string.rules_comparison_complete
    Outcome.REVIEW -> R.string.rules_comparison_review
    Outcome.EXCLUDED -> R.string.rules_comparison_excluded
    Outcome.UNMATCHED -> R.string.rules_comparison_unmatched
    Outcome.SKIPPED -> R.string.rules_comparison_skipped
    Outcome.ERROR -> R.string.rules_comparison_error
}

@StringRes
private fun changeTitle(change: Change): Int = when (change) {
    Change.ERROR -> R.string.rules_comparison_new_errors
    Change.EXCLUDED -> R.string.rules_comparison_newly_excluded
    Change.LOST -> R.string.rules_comparison_lost_matches
    Change.NEW -> R.string.rules_comparison_new_matches
    Change.CHANGED -> R.string.rules_comparison_changed_values
    Change.OTHER -> R.string.rules_comparison_other
}
