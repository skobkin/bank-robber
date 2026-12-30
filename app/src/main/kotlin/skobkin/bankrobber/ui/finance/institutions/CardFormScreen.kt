package skobkin.bankrobber.ui.finance.institutions

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.finance.AliasEditor
import skobkin.bankrobber.ui.finance.FormScreen
import skobkin.bankrobber.ui.finance.LocalReadOnly
import skobkin.bankrobber.ui.finance.NameField
import skobkin.bankrobber.ui.finance.NotesField
import skobkin.bankrobber.ui.finance.distinction
import skobkin.bankrobber.ui.finance.distinctionText
import skobkin.bankrobber.ui.finance.fieldError
import skobkin.bankrobber.ui.finance.rules.RuleTargetEntry
import skobkin.bankrobber.ui.finance.rules.withRuleUse
import skobkin.bankrobber.ui.finance.violationText

@Composable
fun CardFormScreen(model: CardFormViewModel, onBack: () -> Unit, onDone: () -> Unit, rules: RulesState) {
    val state by model.state.collectAsStateWithLifecycle()
    val ready = state as? FinanceState.Ready
    LeaveEffect(model) { onDone() }

    FormScreen(
        title = stringResource(if (model.isNew) R.string.institutions_new_card else R.string.institutions_card),
        model = model,
        dirty = ready?.let { model.isDirty(it.catalog) } ?: model.hasDraft(),
        onSave = model::save,
        onBack = onBack,
    ) { current ->
        CardFields(model, current)
    }

    val card = ready?.let { model.card(it.catalog) }
    if (ready != null && model.deleteAsked && card != null) {
        ConfirmDialog(
            title = stringResource(R.string.institutions_delete_card_title),
            text = withRuleUse(
                stringResource(R.string.institutions_delete_card_body),
                rules,
                ready.catalog,
                RuleTargetEntry.OfCard(card.id),
            ),
            confirm = stringResource(R.string.institutions_delete),
            onConfirm = model::delete,
            onDismiss = { model.askDelete(false) },
            enabled = model.canChange(ready),
        )
    }
}

@Composable
private fun CardFields(model: CardFormViewModel, ready: FinanceState.Ready) {
    val catalog = ready.catalog
    val form = model.form(catalog)
    val enabled = model.canChange(ready)
    val violation = model.violation
    val archivedAccount = (violation as? Violation.AccountArchived)?.let { catalog.accounts[it.account] }
    val offered = model.offeredAccounts(catalog)
    val message = if (archivedAccount != null) {
        stringResource(R.string.institutions_account_archived_named, accountName(archivedAccount, catalog))
    } else {
        violation?.let { violationText(it) }
    }
    val field = violation?.let(::fieldOf)
    val institution = model.institutionId(catalog)?.let { catalog.institutions[it] }

    FormMessage(message.takeIf { field == FormField.FORM })
    if (institution != null) Text(institution.name, style = MaterialTheme.typography.titleMedium)
    NameField(
        value = form.name,
        onValueChange = model::setName,
        error = message.takeIf { field == FormField.NAME },
        enabled = enabled,
    )
    LastFourField(
        value = form.lastFour,
        onValueChange = model::setLastFour,
        error = if (model.lastFourRefused) {
            stringResource(R.string.institutions_last_four_refused)
        } else {
            message.takeIf { field == FormField.LAST_FOUR }
        },
        ofInput = model.lastFourRefused,
        enabled = enabled,
    )

    SectionTitle(stringResource(R.string.institutions_linked_accounts))
    val institutionId = model.institutionId(catalog)
    if (offered.isEmpty() && institutionId != null) {
        Text(stringResource(noAccountToLinkText(catalog, institutionId, ready.readOnly)))
    }
    for (account in offered) {
        AccountCheckRow(
            label = accountChoiceLabel(account, catalog),
            hint = distinctionText(distinction(account, catalog)),
            checked = account.id in form.accountIds,
            enabled = enabled,
            onChange = { model.setLinked(account.id, it) },
        )
    }
    FormMessage(message.takeIf { field == FormField.ACCOUNTS })

    OptionalDetails(model.detailsExpanded, model::expandDetails) {
        AliasEditor(
            aliases = form.aliases,
            onChange = model::setAliases,
            error = violation.takeIf { field == FormField.ALIASES },
            enabled = enabled,
        )
        NotesField(
            value = form.notes,
            onValueChange = model::setNotes,
            error = message.takeIf { field == FormField.NOTES },
            enabled = enabled,
        )
    }

    val card = model.card(catalog) ?: return
    if (model.isNew) return
    val institutionArchived = institution?.archived == true
    if (institutionArchived) Text(stringResource(R.string.institutions_institution_is_archived))
    if (card.archived) Text(stringResource(R.string.institutions_card_is_archived))
    EntityActions(
        archived = card.archived,
        canArchive = model.canChange(ready) && !institutionArchived,
        canDelete = model.canChange(ready),
        onArchive = { model.setArchived(!card.archived) },
        onDelete = { model.askDelete(true) },
    )
}

/** The account within a sentence: name, currency and what tells it apart. */
@Composable
private fun accountName(account: Account, catalog: FinanceCatalog): String = listOfNotNull(
    account.name,
    catalog.currencies[account.currencyId]?.code,
    distinctionText(distinction(account, catalog)),
).joinToString(" \u00b7 ")

@Composable
private fun accountChoiceLabel(account: Account, catalog: FinanceCatalog): String {
    val label = listOfNotNull(account.name, catalog.currencies[account.currencyId]?.code).joinToString(" \u00b7 ")
    return if (catalog.isArchived(account)) stringResource(R.string.finance_archived_mark, label) else label
}

@Composable
private fun LastFourField(
    value: String,
    onValueChange: (String) -> Unit,
    error: String?,
    ofInput: Boolean,
    enabled: Boolean,
) {
    val locked = LocalReadOnly.current
    OutlinedTextField(
        value = value,
        // No length limit here: the view model has to see a longer paste to refuse all of it.
        onValueChange = onValueChange,
        label = { Text(stringResource(R.string.institutions_last_four)) },
        singleLine = true,
        enabled = enabled || locked,
        readOnly = locked,
        isError = error != null,
        supportingText = { Text(error ?: stringResource(R.string.institutions_last_four_hint)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().fieldError(error, ofInput),
    )
}

@Composable
private fun AccountCheckRow(
    label: String,
    hint: String?,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .heightIn(min = 48.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(label)
            if (hint != null) {
                Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
