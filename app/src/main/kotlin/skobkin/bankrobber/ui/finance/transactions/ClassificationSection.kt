package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.TransactionLimits
import skobkin.bankrobber.finance.transactions.snapshot

/** A pill at one line; a longer value would run into the ends of a taller one. */
internal val choiceShape = RoundedCornerShape(28.dp)

/**
 * Category, payee, budget tag and labels of an expense or income. Without lists there is nothing to
 * choose, but what an entry has stays visible and removable.
 */
@Composable
internal fun ClassificationSection(model: TransactionEditorViewModel, editing: Editing, enabled: Boolean) {
    val shown = stringResource(if (editing.classified) R.string.institutions_expanded else R.string.institutions_collapsed)
    TextButton(
        onClick = { model.showClassifications(!editing.classified) },
        modifier = Modifier.semantics { stateDescription = shown },
    ) {
        Text(stringResource(if (editing.classified) R.string.classification_hide else R.string.classification_show))
    }
    if (!editing.classified) return

    val state = LocalLookups.current
    val notice = when {
        state == LookupState.NotConfigured -> R.string.classification_not_configured
        state is LookupState.Unavailable && state.last != null -> R.string.classification_outdated
        state is LookupState.Unavailable -> R.string.classification_unavailable
        else -> null
    }
    if (notice != null) Text(stringResource(notice), color = MaterialTheme.colorScheme.onSurfaceVariant)

    val values = editing.form.values
    @Composable
    fun opener(kind: LookupKind) = dropUnlessStarted { model.openReference(kind) }
    val lists = state.snapshot != null

    Choice(model, R.string.transaction_field_category, R.string.classification_remove_category, values.category,
        lists, enabled, opener(LookupKind.CATEGORY))
    Choice(model, R.string.transaction_field_payee, R.string.classification_remove_payee, values.payee,
        lists, enabled, opener(LookupKind.PAYEE))
    Choice(model, R.string.transaction_field_budget_tag, R.string.classification_remove_budget_tag, values.budgetTag,
        lists, enabled, opener(LookupKind.BUDGET_TAG))
    Labels(model, values.labels, lists, enabled, opener(LookupKind.LABEL))
}

@Composable
private fun Choice(
    model: TransactionEditorViewModel,
    label: Int,
    remove: Int,
    ref: LookupRef?,
    lists: Boolean,
    enabled: Boolean,
    onChoose: () -> Unit,
) {
    if (!lists && ref == null) return
    val line = stringResource(
        R.string.classification_line,
        stringResource(label),
        ref?.let { referenceText(it) } ?: stringResource(R.string.transaction_no_choice),
    )
    Column(Modifier.fillMaxWidth()) {
        if (lists) {
            OutlinedButton(
                onClick = onChoose,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                shape = choiceShape,
            ) {
                Text(line, Modifier.fillMaxWidth())
            }
        } else {
            Text(line)
        }
        if (ref != null) {
            TextButton(onClick = dropUnlessStarted { model.removeReference(ref) }, enabled = enabled) {
                Text(stringResource(remove))
            }
        }
    }
}

@Composable
private fun Labels(
    model: TransactionEditorViewModel,
    labels: List<LookupRef>,
    lists: Boolean,
    enabled: Boolean,
    onAdd: () -> Unit,
) {
    if (!lists && labels.isEmpty()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.transaction_field_labels), style = MaterialTheme.typography.labelMedium)
        for (label in labels) {
            val name = referenceText(label)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f))
                IconButton(onClick = dropUnlessStarted { model.removeReference(label) }, enabled = enabled) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.classification_remove_label, name))
                }
            }
        }
        val full = labels.size >= TransactionLimits.LABELS
        if (lists) {
            OutlinedButton(onClick = onAdd, enabled = enabled && !full) {
                Text(stringResource(R.string.classification_add_label))
            }
        }
        // Only where it explains the button that is off.
        if (lists && full) {
            Text(pluralStringResource(R.plurals.classification_label_limit, TransactionLimits.LABELS, TransactionLimits.LABELS))
        }
    }
}
