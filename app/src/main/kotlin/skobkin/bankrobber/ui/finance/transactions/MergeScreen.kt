package skobkin.bankrobber.ui.finance.transactions

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.transactions.MergeBlock
import skobkin.bankrobber.finance.transactions.MergeField
import skobkin.bankrobber.finance.transactions.MergePlan
import skobkin.bankrobber.finance.transactions.Pick
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.finance.FinanceContent
import skobkin.bankrobber.ui.finance.institutions.LeaveEffect
import skobkin.bankrobber.ui.finance.institutions.Outcome
import skobkin.bankrobber.ui.finance.institutions.SectionTitle
import skobkin.bankrobber.ui.formatTime
import skobkin.bankrobber.ui.history.appName

@Composable
fun MergeScreen(model: MergeViewModel, onBack: () -> Unit, onMerged: () -> Unit) {
    LeaveEffect(model) { if (it == Outcome.SAVED) onMerged() else onBack() }
    // A merge that runs may still happen, and what follows it has to be done from here.
    BackHandler(enabled = model.busy) {}
    Screen(title = stringResource(R.string.merge_title), onBack = dropUnlessStarted(block = model::close)) { padding ->
        FinanceContent(model, padding) { ready ->
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (val preview = model.preview) {
                    MergePreview.Loading -> {
                        val loading = stringResource(R.string.transactions_loading)
                        CircularProgressIndicator(Modifier.semantics { contentDescription = loading })
                    }
                    MergePreview.Failed -> {
                        Text(stringResource(R.string.transactions_failed_load))
                        TextButton(onClick = model::refresh) { Text(stringResource(R.string.retry)) }
                    }
                    // The dialog below says it.
                    is MergePreview.Gone -> Unit
                    is MergePreview.Unreadable -> Text(
                        stringResource(
                            if (preview.started) R.string.merge_unreadable_started
                            else R.string.merge_unreadable_chosen,
                        ),
                    )
                    is MergePreview.Found -> Found(model, preview, ready)
                }
            }
        }
    }
    val gone = model.preview as? MergePreview.Gone
    if (gone != null && model.outcome == null) {
        AlertDialog(
            onDismissRequest = model::close,
            text = {
                Text(stringResource(if (gone.started) R.string.merge_gone_started else R.string.merge_gone_chosen))
            },
            confirmButton = { TextButton(onClick = model::close) { Text(stringResource(R.string.ok)) } },
        )
    }
}

@Composable
private fun Found(model: MergeViewModel, preview: MergePreview.Found, ready: FinanceState.Ready) {
    val catalog = ready.catalog
    val plan = preview.plan
    // Without one expense and one income there is no paying side to name them by.
    val directed = setOf(preview.survivor, preview.absorbed).map { it.linked.transaction.type }.toSet() ==
        setOf(TransactionType.EXPENSE, TransactionType.INCOME)
    val first = if (directed) R.string.transaction_section_from else R.string.merge_side_started
    val second = if (directed) R.string.transaction_section_to else R.string.merge_side_chosen

    if (plan is MergePlan.Preview) Text(stringResource(R.string.merge_warning))
    Sides(
        { modifier -> SideCard(first, preview.paying, catalog, modifier) },
        { modifier -> SideCard(second, preview.receiving, catalog, modifier) },
    )
    when (plan) {
        is MergePlan.Blocked -> Column {
            SectionTitle(stringResource(R.string.merge_blocked))
            for (reason in plan.reasons) {
                Text("\u2022 ${stringResource(blockText(reason))}", color = MaterialTheme.colorScheme.error)
            }
        }
        is MergePlan.Preview -> Answers(model, plan, ready)
    }
}

/** Next to each other where there is room for the words, else one below the other. */
@Composable
private fun Sides(first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    val scale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth / scale >= 320.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                first(Modifier.weight(1f))
                second(Modifier.weight(1f))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                first(Modifier.fillMaxWidth())
                second(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun SideCard(title: Int, entry: MergeEntry, catalog: FinanceCatalog, modifier: Modifier) {
    val transaction = entry.linked.transaction
    val notSet = stringResource(R.string.transaction_not_set)
    Card(modifier) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(stringResource(title))
            Text(stringResource(typeText(transaction.type)), style = MaterialTheme.typography.labelLarge)
            Text(
                moneyText(transaction.primary.money, catalog) ?: stringResource(R.string.transaction_no_amount),
                style = MaterialTheme.typography.titleMedium,
            )
            Value(
                R.string.transaction_field_account,
                transaction.primary.accountId?.let { accountText(it, catalog) } ?: notSet,
            )
            Value(R.string.transaction_field_card, transaction.primary.cardId?.let { cardText(it, catalog) } ?: notSet)
            Value(
                R.string.transaction_field_time,
                transaction.occurrence?.let { occurrenceText(it, currentLocale()) } ?: notSet,
            )
            moneyText(transaction.original, catalog)?.let { Value(R.string.transaction_field_original, it) }
            transaction.merchant?.let { Value(R.string.transaction_field_merchant, it) }
            transaction.description?.let { Value(R.string.transaction_field_description, it) }
            Value(R.string.transaction_field_settlement, stringResource(settlementText(transaction.settlement)))
            Text(
                stringResource(R.string.transaction_evidence_title),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            if (entry.evidence.isEmpty()) Text(stringResource(R.string.transaction_evidence_none))
            for (evidence in entry.evidence) Text(evidenceLine(evidence.lookup))
            if (entry.relations.isNotEmpty()) {
                Text(
                    stringResource(R.string.transaction_relations_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                for (related in entry.relations) Text(relationText(related, transaction.id, catalog))
            }
            val merged = transaction.mergedFrom.size
            Text(
                if (merged == 0) {
                    stringResource(R.string.merge_not_merged_before)
                } else {
                    pluralStringResource(R.plurals.transaction_merged_from, merged, merged)
                },
            )
        }
    }
}

@Composable
private fun evidenceLine(lookup: EventLookup): String = when (lookup) {
    is EventLookup.Found -> lookup.event.event.appName() + "\n" + formatTime(lookup.event.event.capturedAt)
    EventLookup.Missing -> stringResource(R.string.transaction_evidence_deleted)
    EventLookup.Unreadable -> stringResource(R.string.transaction_evidence_unreadable)
    else -> stringResource(R.string.transaction_evidence_unavailable)
}

@Composable
private fun Value(label: Int, value: String) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Text(
            stringResource(label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(value)
    }
}

@Composable
private fun Answers(
    model: MergeViewModel,
    plan: MergePlan.Preview,
    ready: FinanceState.Ready,
) {
    val catalog = ready.catalog
    val (paying, receiving) = plan.paying.transaction to plan.receiving.transaction
    val enabled = model.canChange(ready)

    for (field in plan.conflicts) {
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(stringResource(conflictText(field)))
            for (pick in Pick.entries) {
                val side = if (pick == Pick.FIRST) paying else receiving
                val label = if (pick == Pick.FIRST) R.string.merge_value_from else R.string.merge_value_to
                val selected = model.picks[field] == pick
                Row(
                    Modifier.fillMaxWidth()
                        .selectable(selected, enabled, Role.RadioButton) { model.pick(field, pick) }
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RadioButton(selected = selected, onClick = null, enabled = enabled)
                    Text(stringResource(label, value(field, side, if (pick == Pick.FIRST) receiving else paying, catalog)))
                }
            }
        }
    }
    if (plan.classifications) Classifications(model, paying, receiving, enabled)

    val gaps = model.gaps(catalog)
    if (gaps == null) {
        Text(stringResource(R.string.merge_refused), color = MaterialTheme.colorScheme.error)
        return
    }
    if (gaps.isNotEmpty()) {
        Column {
            SectionTitle(stringResource(R.string.transaction_needed_title))
            for (name in gaps.map { stringResource(issueText(it, true)) }.distinct()) {
                Text("\u2022 $name", color = MaterialTheme.colorScheme.error)
            }
            Text(stringResource(R.string.merge_only_review))
        }
    }
    if (!model.answered) Text(stringResource(R.string.merge_unanswered))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            onClick = dropUnlessStarted { model.merge(approve = false) },
            enabled = enabled && model.answered,
        ) { Text(stringResource(R.string.merge_for_review)) }
        Button(
            onClick = dropUnlessStarted { model.merge(approve = true) },
            enabled = enabled && model.answered && gaps.isEmpty(),
        ) { Text(stringResource(R.string.merge_and_approve)) }
    }
}

@Composable
private fun value(
    field: MergeField,
    transaction: Transaction,
    other: Transaction,
    catalog: FinanceCatalog,
): String = when (field) {
    // A conflict of times has both of them.
    MergeField.OCCURRENCE -> occurrenceChoices(
        checkNotNull(transaction.occurrence),
        checkNotNull(other.occurrence),
        currentLocale(),
    ).first
    MergeField.SETTLEMENT -> stringResource(settlementText(transaction.settlement))
    MergeField.ORIGINAL -> moneyText(transaction.original, catalog)
    MergeField.MERCHANT -> transaction.merchant
    MergeField.DESCRIPTION -> transaction.description
} ?: stringResource(R.string.transaction_not_set)

private fun conflictText(field: MergeField): Int = when (field) {
    MergeField.OCCURRENCE -> R.string.transaction_field_time
    MergeField.SETTLEMENT -> R.string.transaction_field_settlement
    MergeField.ORIGINAL -> R.string.transaction_field_original
    MergeField.MERCHANT -> R.string.transaction_field_merchant
    MergeField.DESCRIPTION -> R.string.transaction_field_description
}

/** A transfer has none, so their loss is confirmed on its own, with every one of them named. */
@Composable
private fun Classifications(model: MergeViewModel, paying: Transaction, receiving: Transaction, enabled: Boolean) {
    val names = classificationLines(R.string.merge_value_from, paying) +
        classificationLines(R.string.merge_value_to, receiving)
    // What was on screen when it was asked for.
    var asked by rememberSaveable { mutableStateOf<String?>(null) }
    Column {
        SectionTitle(stringResource(R.string.merge_classifications))
        for (name in names) Text("\u2022 $name")
        if (model.dropConfirmed) {
            Text(stringResource(R.string.merge_classifications_confirmed))
        } else {
            OutlinedButton(onClick = dropUnlessStarted { asked = model.basis }, enabled = enabled) {
                Text(stringResource(R.string.merge_classifications_confirm))
            }
        }
    }
    if (asked != null && asked == model.basis && !model.dropConfirmed) {
        ConfirmDialog(
            title = stringResource(R.string.merge_classifications_title),
            text = (listOf(stringResource(R.string.transaction_change_type_body)) + names).joinToString("\n\u2022 "),
            confirm = stringResource(R.string.merge_classifications_remove),
            enabled = enabled,
            onConfirm = {
                asked = null
                model.confirmDrop()
            },
            onDismiss = { asked = null },
        )
    }
}

@Composable
private fun classificationLines(side: Int, transaction: Transaction): List<String> = listOfNotNull(
    transaction.category?.let { R.string.transaction_field_category to referenceText(it) },
    transaction.payee?.let { R.string.transaction_field_payee to referenceText(it) },
    transaction.budgetTag?.let { R.string.transaction_field_budget_tag to referenceText(it) },
    transaction.labels.map { referenceText(it) }.takeIf { it.isNotEmpty() }
        ?.let { labels -> R.string.transaction_field_labels to labels.joinToString() },
).map { (label, name) -> stringResource(side, stringResource(label) + ": " + name) }

private fun blockText(reason: MergeBlock): Int = when (reason) {
    MergeBlock.SAME_TRANSACTION -> R.string.merge_blocked_same
    MergeBlock.WRONG_TYPES -> R.string.merge_blocked_types
    MergeBlock.IGNORED -> R.string.merge_blocked_ignored
    MergeBlock.SAME_ACCOUNT -> R.string.merge_blocked_account
    MergeBlock.RELATED_TO_EACH_OTHER -> R.string.merge_blocked_related
    MergeBlock.CONTRADICTING_RELATIONS -> R.string.merge_blocked_relations
    MergeBlock.NOTES_TOO_LONG -> R.string.merge_blocked_notes
}
