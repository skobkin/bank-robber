package skobkin.bankrobber.ui.finance.institutions

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.EntityKind
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.finance.AliasEditor
import skobkin.bankrobber.ui.finance.BlockedDialog
import skobkin.bankrobber.ui.finance.CurrencyChoice
import skobkin.bankrobber.ui.finance.FormScreen
import skobkin.bankrobber.ui.finance.NameField
import skobkin.bankrobber.ui.finance.NotesField
import skobkin.bankrobber.ui.finance.describeCard
import skobkin.bankrobber.ui.finance.refusal
import skobkin.bankrobber.ui.finance.rules.RuleTargetEntry
import skobkin.bankrobber.ui.finance.rules.withRuleUse
import skobkin.bankrobber.ui.finance.violationText

/**
 * [currencyPicker] is shown while a currency is chosen. A currency made by hand, which
 * [onNewCurrency] leads to, is given to [AccountFormViewModel.pickCurrency].
 */
@Composable
fun AccountFormScreen(
    model: AccountFormViewModel,
    onBack: () -> Unit,
    onNewCurrency: () -> Unit,
    onDone: () -> Unit,
    rules: RulesState,
    currencyPicker: @Composable (
        selected: CurrencyChoice?,
        onPick: (CurrencyChoice) -> Unit,
        onNewCurrency: () -> Unit,
        onDismiss: () -> Unit,
    ) -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val ready = state as? FinanceState.Ready
    var picking by rememberSaveable { mutableStateOf(false) }
    LeaveEffect(model) { onDone() }

    FormScreen(
        title = stringResource(
            if (model.isNew) R.string.institutions_new_account else R.string.institutions_account,
        ),
        model = model,
        dirty = ready?.let { model.isDirty(it.catalog) } ?: model.hasDraft(),
        onSave = model::save,
        onBack = onBack,
    ) { current ->
        AccountFields(model, current, onPickCurrency = { picking = true })
    }

    if (ready == null) return
    if (picking && model.canChange(ready)) {
        currencyPicker(
            model.form(ready.catalog).currency,
            { choice ->
                picking = false
                model.pickCurrency(choice)
            },
            {
                picking = false
                onNewCurrency()
            },
            { picking = false },
        )
    }
    val account = model.account(ready.catalog)
    if (model.deleteAsked && account != null) DeleteAccount(model, ready, account.id, rules)
}

@Composable
private fun AccountFields(model: AccountFormViewModel, ready: FinanceState.Ready, onPickCurrency: () -> Unit) {
    val catalog = ready.catalog
    val form = model.form(catalog)
    val enabled = model.canChange(ready)
    val violation = model.violation
    val message = violation?.let { violationText(it) }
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
    CurrencyField(
        label = currencyLabel(form.currency, catalog),
        error = currencyError(model, form.currency, ready) ?: message.takeIf { field == FormField.CURRENCY },
        enabled = enabled,
        onClick = onPickCurrency,
    )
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

    val account = model.account(catalog) ?: return
    if (model.isNew) return
    val institutionArchived = institution?.archived == true
    if (institutionArchived) Text(stringResource(R.string.institutions_institution_is_archived))
    if (account.archived) Text(stringResource(R.string.institutions_account_is_archived))
    EntityActions(
        archived = account.archived,
        canArchive = model.canChange(ready) && !institutionArchived,
        canDelete = model.canChange(ready),
        onArchive = { model.setArchived(!account.archived) },
        onDelete = { model.askDelete(true) },
    )
}

private fun currencyLabel(choice: CurrencyChoice?, catalog: FinanceCatalog): String? = when (choice) {
    null -> null
    is CurrencyChoice.Stored -> catalog.currencies[choice.id]?.let { "${it.code} \u00b7 ${it.name}" }
    is CurrencyChoice.Template -> "${choice.template.code} \u00b7 ${choice.template.name}"
}

/** What is wrong with the chosen currency before saving is tried. If it is only unreadable, it is not gone. */
@Composable
private fun currencyError(model: AccountFormViewModel, choice: CurrencyChoice?, ready: FinanceState.Ready): String? =
    when {
        choice is CurrencyChoice.Stored && !ready.readOnly && choice.id !in ready.catalog.currencies ->
            violationText(Violation.NotFound(EntityKind.CURRENCY))
        model.currencyMissing -> stringResource(R.string.institutions_currency_missing)
        else -> null
    }

@Composable
private fun CurrencyField(label: String?, error: String?, enabled: Boolean, onClick: () -> Unit) {
    // Around both: of two requests next to each other, the later one cancels the earlier.
    Column(Modifier.fillMaxWidth().refusal(error)) {
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .semantics { if (error != null) error(error) },
        ) {
            Text(
                if (label == null) {
                    stringResource(R.string.institutions_choose_currency)
                } else {
                    stringResource(R.string.institutions_currency, label)
                },
                Modifier.fillMaxWidth(),
            )
        }
        FormMessage(error)
    }
}

@Composable
private fun DeleteAccount(model: AccountFormViewModel, ready: FinanceState.Ready, id: AccountId, rules: RulesState) {
    val cards = model.linkedCards(ready.catalog)
    if (cards.isNotEmpty()) {
        BlockedDialog(
            title = stringResource(R.string.institutions_blocked_title),
            reason = stringResource(R.string.finance_has_cards),
            names = cards.map { describeCard(it, ready.catalog) },
            onDismiss = { model.askDelete(false) },
        )
    } else {
        ConfirmDialog(
            title = stringResource(R.string.institutions_delete_account_title),
            text = withRuleUse(
                stringResource(R.string.institutions_delete_account_body),
                rules,
                ready.catalog,
                RuleTargetEntry.OfAccount(id),
            ),
            confirm = stringResource(R.string.institutions_delete),
            onConfirm = model::delete,
            onDismiss = { model.askDelete(false) },
            enabled = model.canChange(ready),
        )
    }
}
