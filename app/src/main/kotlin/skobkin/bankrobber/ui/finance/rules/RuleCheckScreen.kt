package skobkin.bankrobber.ui.finance.rules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.isUuid
import skobkin.bankrobber.finance.rules.ErrorReason
import skobkin.bankrobber.finance.rules.Outcome
import skobkin.bankrobber.finance.rules.Reason
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.SkipReason
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.ui.MessageDialog
import skobkin.bankrobber.ui.finance.FormScreen
import skobkin.bankrobber.ui.finance.institutions.SectionTitle
import skobkin.bankrobber.ui.finance.transactions.amountsText
import skobkin.bankrobber.ui.finance.transactions.id
import skobkin.bankrobber.ui.finance.transactions.reviewText
import skobkin.bankrobber.ui.finance.transactions.sourceText
import skobkin.bankrobber.ui.finance.transactions.typeText
import skobkin.bankrobber.ui.formatTime
import skobkin.bankrobber.ui.history.appName
import java.util.UUID

/** [onEditor] opens the editor of a new transaction, with a token if it is to start with the proposal. */
@Composable
internal fun RuleCheckScreen(
    model: RuleCheckViewModel,
    onBack: () -> Unit,
    onEditor: (token: String?) -> Unit,
    onNewRule: (packageName: String) -> Unit,
    onOpen: (transactionId: String) -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val ready = state as? FinanceState.Ready
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    // Also after the storage was opened again, or its records were read again or erased here.
    LaunchedEffect(model, ready) {
        val shown = (model.check as? CheckState.Ready)?.checked
        if (shown == null || ready != null && shown.catalogComplete == ready.readOnly) model.refresh()
    }
    LaunchedEffect(model, model.token) {
        model.token?.let {
            model.opened()
            onEditor(it)
        }
    }

    FormScreen(
        title = stringResource(R.string.rules_check),
        model = model,
        dirty = false,
        onBack = onBack,
        readOnlyBody = R.string.rules_read_only_body,
    ) { current ->
        when (val check = model.check) {
            CheckState.Loading -> {
                val loading = stringResource(R.string.rules_result_checking)
                CircularProgressIndicator(Modifier.semantics { stateDescription = loading })
            }
            CheckState.Failed -> {
                Text(stringResource(R.string.rules_result_failed))
                TextButton(onClick = model::refresh) { Text(stringResource(R.string.retry)) }
            }
            CheckState.NoRules -> {
                Text(stringResource(R.string.rules_unavailable_body))
                TextButton(onClick = model::retryRules, enabled = !model.busy) { Text(stringResource(R.string.retry)) }
            }
            is CheckState.NoEvent -> {
                Text(stringResource(noEventText(check.lookup)))
                if (check.lookup == EventLookup.Unavailable) {
                    TextButton(onClick = model::retryEvent, enabled = !model.busy) {
                        Text(stringResource(R.string.retry))
                    }
                }
            }
            is CheckState.Ready -> Result(model, check.checked, current.readOnly, onEditor, onNewRule, onOpen)
        }
    }
    // Failures are shown by the form.
    MessageDialog(model.notice, model::clearNotice)
}

@Composable
private fun Result(
    model: RuleCheckViewModel,
    checked: Checked,
    readOnly: Boolean,
    onEditor: (String?) -> Unit,
    onNewRule: (String) -> Unit,
    onOpen: (String) -> Unit,
) {
    val event = checked.event
    Column {
        Text(event.appName(), style = MaterialTheme.typography.titleMedium)
        Text(formatTime(event.capturedAt), style = MaterialTheme.typography.bodySmall)
    }
    NotificationTexts(sourceText(event.text))
    val names = checked.rules.rules.associate { it.rule.id to it.rule.name }
    // One rule that recognizes the notification can be named as the one to change.
    val only = checked.evaluation.matched.singleOrNull()?.let { Words(R.string.rules_named, names[it].orEmpty()) }
    ReportView(checkReport(checked, names), checked.catalog) { missing ->
        if (only == null) {
            stringResource(R.string.rules_check_missing, missing)
        } else {
            stringResource(R.string.rules_check_missing_rule, missing, say(only))
        }
    }

    if (checked.linked.isNotEmpty()) {
        HorizontalDivider()
        SectionTitle(stringResource(R.string.rules_check_linked))
        // Not while a tap is read: the editor would open after coming back.
        for (entry in checked.linked) Linked(entry, checked.catalog, !model.reading, onOpen)
    }

    HorizontalDivider()
    val enabled = !model.reading && !readOnly
    val proposes = checked.evaluation.proposal != null
    if (proposes) {
        Button(onClick = dropUnlessStarted { model.create() }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text(
                stringResource(
                    if (checked.linked.isEmpty()) R.string.rules_check_create else R.string.transaction_add_another,
                ),
            )
        }
    }
    OutlinedButton(
        onClick = dropUnlessStarted { onNewRule(event.packageName) },
        enabled = !model.reading,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.rules_check_new_rule)) }
    OutlinedButton(
        onClick = dropUnlessStarted {
            model.enterByHand()
            onEditor(null)
        },
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.rules_check_by_hand)) }
}

/** The report of the rule editor, in the words for a notification that cannot be exchanged for another. */
internal fun checkReport(checked: Checked, names: Map<RuleId, String>): Report {
    val evaluation = checked.evaluation
    // No rule is being edited here, so none is "this rule".
    val made = report(evaluation, RuleId(UUID(0, 0).toString()), alone = false, names)
    val report = made.copy(
        points = made.points.map { point ->
            val rules = point.about.ifEmpty { evaluation.matched }.map { Words(R.string.rules_named, names[it].orEmpty()) }
            point.copy(hint = advice(point.reason, point.hint, rules.singleOrNull()))
        },
    )
    return when {
        evaluation.outcome == Outcome.SKIPPED -> report.copy(
            headline = Words(
                if (evaluation.skipped == SkipReason.REMOVAL) {
                    R.string.rules_check_removal
                } else {
                    R.string.rules_check_group_summary
                },
            ),
        )
        evaluation.error == ErrorReason.INVALID_RULE ->
            report.copy(detail = Words(R.string.rules_check_invalid_rule))
        else -> report
    }
}

/** Reasons whose text asks to change something of a rule, at least in one of its ways. */
private val ABOUT_THE_RULE = Reason.entries.toSet() - setOf(
    // No change of a rule helps.
    Reason.TRUNCATED_NUMBER,
    Reason.ARCHIVED_NAME,
    // Its advice is the hint on the number format.
    Reason.AMBIGUOUS_NUMBER,
    Reason.ISSUE,
)

/** [hint] on the number format, or the advice of the reason, with the rule that it is about. */
private fun advice(reason: Reason, hint: Words?, rule: Words?): Words? = when {
    hint != null ->
        if (rule == null) Words(R.string.rules_check_number_format_rules) else Words(R.string.rules_check_number_format, rule)
    reason !in ABOUT_THE_RULE -> null
    rule == null -> Words(R.string.rules_check_edit_rules)
    else -> Words(R.string.rules_check_edit_rule, rule)
}

private fun noEventText(lookup: EventLookup): Int = when (lookup) {
    EventLookup.Missing -> R.string.rules_check_event_deleted
    EventLookup.Unreadable -> R.string.rules_check_event_unreadable
    else -> R.string.rules_check_event_unavailable
}

private const val SHORT_TEXT_LINES = 6

/** What the notification says, to compare the result with. It is shown and kept nowhere. */
@Composable
private fun NotificationTexts(text: String) {
    if (text.isEmpty()) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    var foldable by remember(text) { mutableStateOf(expanded) }
    Column {
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
            SelectionContainer {
                Text(
                    text,
                    Modifier.padding(8.dp),
                    maxLines = if (expanded) Int.MAX_VALUE else SHORT_TEXT_LINES,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = {
                        foldable = if (expanded) it.lineCount > SHORT_TEXT_LINES else it.hasVisualOverflow
                    },
                )
            }
        }
        if (foldable) {
            TextButton(onClick = { expanded = !expanded }) {
                Text(stringResource(if (expanded) R.string.institutions_show_less else R.string.institutions_show_more))
            }
        }
    }
}

@Composable
private fun Linked(entry: TransactionEntry, catalog: FinanceCatalog, enabled: Boolean, onOpen: (String) -> Unit) {
    val open = Modifier.clickable(
        // One with a damaged ID cannot be named to anything.
        enabled = enabled && isUuid(entry.id),
        role = Role.Button,
        onClick = dropUnlessStarted { onOpen(entry.id) },
    )
    Column(Modifier.fillMaxWidth().then(open).heightIn(min = 48.dp)) {
        when (entry) {
            is TransactionEntry.Readable -> {
                val transaction = entry.stored.transaction
                Text(stringResource(typeText(transaction.type)), style = MaterialTheme.typography.labelLarge)
                Text(amountsText(transaction, catalog), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(reviewText(transaction.review)))
            }
            is TransactionEntry.Unreadable -> Text(stringResource(R.string.transactions_unreadable_row))
        }
    }
}
