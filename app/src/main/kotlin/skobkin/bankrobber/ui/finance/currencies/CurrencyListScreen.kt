package skobkin.bankrobber.ui.finance.currencies

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.Currency
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.finance.BlockedDialog
import skobkin.bankrobber.ui.finance.FinanceContent
import skobkin.bankrobber.ui.finance.accountLabel
import skobkin.bankrobber.ui.finance.describeAccount
import skobkin.bankrobber.ui.finance.institutions.sortedByName
import skobkin.bankrobber.ui.finance.rules.RuleTargetEntry
import skobkin.bankrobber.ui.finance.rules.withRuleUse
import skobkin.bankrobber.ui.finance.violationText

@Composable
fun CurrencyListScreen(
    model: CurrencyListViewModel,
    onBack: () -> Unit,
    onOpen: (CurrencyId) -> Unit,
    onAdd: () -> Unit,
    rules: RulesState,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val ready = state as? FinanceState.Ready

    Screen(
        title = stringResource(R.string.currencies_title),
        onBack = onBack,
        actions = {
            IconButton(onClick = onAdd, enabled = ready != null && model.canChange(ready)) {
                Icon(painterResource(R.drawable.ic_add), stringResource(R.string.currencies_add))
            }
        },
    ) { padding ->
        FinanceContent(model, padding) { content ->
            val currencies = remember(content.catalog) { content.catalog.currencies.values.sortedBy { it.code } }
            if (currencies.isEmpty()) {
                Text(
                    stringResource(
                        if (content.readOnly) R.string.currencies_none_readable else R.string.currencies_empty,
                    ),
                    Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                )
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(currencies, key = { it.id.value }) { currency ->
                        CurrencyRow(
                            currency,
                            onOpen = { onOpen(currency.id) },
                            onDelete = { model.askDelete(currency.id) },
                            deleteEnabled = model.canChange(content),
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    if (ready != null) DeletionDialog(model, ready, rules)
}

@Composable
private fun CurrencyRow(currency: Currency, onOpen: () -> Unit, onDelete: () -> Unit, deleteEnabled: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier
                .weight(1f)
                .clickable(onClick = onOpen)
                .heightIn(min = 48.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                listOfNotNull(currency.code, currency.symbol).joinToString(" \u00b7 "),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(currency.name)
            Text(
                pluralStringResource(R.plurals.currencies_precision, currency.precision, currency.precision),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        IconButton(onClick = onDelete, enabled = deleteEnabled) {
            Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.currencies_delete, currency.code))
        }
    }
}

@Composable
private fun DeletionDialog(model: CurrencyListViewModel, ready: FinanceState.Ready, rules: RulesState) {
    val catalog = ready.catalog
    when (val deletion = model.deletion) {
        null -> Unit
        is CurrencyDeletion.Confirm -> catalog.currencies[deletion.id]?.let {
            ConfirmDialog(
                title = stringResource(R.string.currencies_delete_title),
                text = withRuleUse(
                    stringResource(R.string.currencies_delete_body, it.name, it.code),
                    rules,
                    catalog,
                    RuleTargetEntry.OfCurrency(it.id),
                ),
                confirm = stringResource(R.string.currencies_delete_confirm),
                onConfirm = model::confirmDelete,
                onDismiss = model::dismiss,
                enabled = model.canChange(ready),
            )
        }
        is CurrencyDeletion.Blocked -> catalog.currencies[deletion.id]?.let {
            BlockedDialog(
                title = stringResource(R.string.currencies_blocked_title, it.code),
                reason = stringResource(R.string.finance_currency_in_use),
                names = catalog.accountsIn(deletion.id)
                    .sortedByName({ account -> accountLabel(account, catalog) }, { account -> account.id.value })
                    .map { account -> describeAccount(account, catalog) },
                onDismiss = model::dismiss,
            )
        }
        is CurrencyDeletion.Used -> catalog.currencies[deletion.id]?.let {
            BlockedDialog(
                title = stringResource(R.string.currencies_blocked_title, it.code),
                reason = violationText(deletion.violation),
                names = emptyList(),
                onDismiss = model::dismiss,
            )
        }
    }
}
