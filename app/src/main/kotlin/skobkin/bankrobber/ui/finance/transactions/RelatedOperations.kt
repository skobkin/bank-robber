package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.finance.institutions.SectionTitle

/** The relations of the shown entry, with what adds and removes one. */
@Composable
internal fun RelatedOperations(
    related: List<Related>,
    unreadable: Int,
    shown: TransactionId,
    catalog: FinanceCatalog,
    canChange: Boolean,
    onOpen: (String) -> Unit,
    onAdd: (RelationChoice) -> Unit,
    onRemove: (Relation) -> Unit,
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    // The other entry of the relation that removing was asked for.
    var removing by rememberSaveable { mutableStateOf<String?>(null) }

    SectionTitle(stringResource(R.string.transaction_relations_title))
    if (related.isEmpty() && unreadable == 0) Text(stringResource(R.string.transaction_relations_none))
    if (unreadable > 0) UnreadableRelations(unreadable)
    for (entry in related) {
        val other = entry.relation.other(shown)
        Column(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth()
                    .clickable(role = Role.Button, onClick = dropUnlessStarted { onOpen(other.value) })
                    .heightIn(min = 48.dp)
                    .padding(vertical = 4.dp),
            ) {
                Text(relationText(entry, shown, catalog))
                entry.other?.let { Text(stateText(it)) }
            }
            TextButton(onClick = dropUnlessStarted { removing = other.value }, enabled = canChange) {
                Text(stringResource(R.string.transaction_relation_remove))
            }
        }
    }
    OutlinedButton(onClick = dropUnlessStarted { choosing = true }, enabled = canChange) {
        Text(stringResource(R.string.transaction_relation_add))
    }

    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text(stringResource(R.string.transaction_relation_add)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (choice in RelationChoice.entries) {
                        TextButton(
                            onClick = dropUnlessStarted {
                                choosing = false
                                onAdd(choice)
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text(stringResource(choice.label), Modifier.fillMaxWidth()) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    related.find { it.relation.other(shown).value == removing }?.let { entry ->
        ConfirmDialog(
            title = stringResource(R.string.transaction_relation_remove_title),
            text = stringResource(R.string.transaction_relation_remove_body),
            confirm = stringResource(R.string.transaction_relation_remove),
            enabled = canChange,
            onConfirm = {
                removing = null
                onRemove(entry.relation)
            },
            onDismiss = { removing = null },
        )
    }
}

@Composable
internal fun UnreadableRelations(count: Int) = Text(
    pluralStringResource(R.plurals.transaction_relations_unreadable, count, count),
    color = MaterialTheme.colorScheme.error,
)

private fun Relation.other(shown: TransactionId) = if (from == shown) to else from

@Composable
internal fun relationText(related: Related, shown: TransactionId, catalog: FinanceCatalog): String =
    stringResource(RelationChoice.of(related.relation, shown).line, summary(related.other, catalog))

/** Type, amount and day of the other entry. */
@Composable
private fun summary(other: Transaction?, catalog: FinanceCatalog): String {
    if (other == null) return stringResource(R.string.transaction_relation_unreadable)
    return stringResource(
        R.string.transaction_summary,
        stringResource(typeText(other.type)),
        amountsText(other, catalog, R.string.transaction_transfer_summary),
        dayText(other.sortKey.day, currentLocale(), stringResource(R.string.transactions_unknown_date))
            ?: stringResource(R.string.transactions_no_date),
    )
}

@Composable
private fun stateText(other: Transaction): String {
    val review = stringResource(reviewText(other.review))
    if (other.settlement == Settlement.UNKNOWN) return review
    val settlement = stringResource(
        R.string.transaction_settlement_line,
        stringResource(settlementText(other.settlement)),
    )
    return "$review \u00b7 $settlement"
}

/** Says that the two are related already and offers to put the new relation in its place. */
@Composable
internal fun ReplaceRelationDialog(model: RelateViewModel) {
    val clash = model.clash ?: return
    val state by model.state.collectAsStateWithLifecycle()
    val catalog = (state as? FinanceState.Ready)?.catalog ?: return
    // Said above a list of many entries, so the picked one is named.
    val picked = clash.other?.let {
        stringResource(
            R.string.transaction_relation_picked,
            amountsText(it, catalog, R.string.transaction_transfer_summary),
            dayText(it.sortKey.day, currentLocale(), stringResource(R.string.transactions_unknown_date))
                ?: stringResource(R.string.transactions_no_date),
        )
    } ?: stringResource(R.string.transaction_relation_unreadable)
    ConfirmDialog(
        title = stringResource(R.string.transaction_relation_replace_title),
        text = stringResource(
            R.string.transaction_relation_replace_body,
            picked,
            stringResource(RelationChoice.of(clash.existing, model.shown).statement),
            stringResource(model.choice.statement),
        ),
        confirm = stringResource(R.string.transaction_relation_replace),
        enabled = !model.busy,
        onConfirm = model::replace,
        onDismiss = model::keep,
    )
}
