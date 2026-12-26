package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.ui.finance.describeAccount
import skobkin.bankrobber.ui.selectedMark

/** Which dialog is open: the filters, or one of the choices made from them. */
private enum class FilterDialog { FILTERS, ACCOUNT, FROM, TO }

private const val LARGE_TEXT = 1.15f

/** The search field with the way to the filters, and below them what is set, each removable. */
@Composable
internal fun SearchBar(search: ListSearch, catalog: FinanceCatalog, onSearch: (ListSearch) -> Unit) {
    var dialog by rememberSaveable { mutableStateOf<FilterDialog?>(null) }
    val focus = LocalFocusManager.current
    // A label of two lines is cut off once it has moved into the outline, so large text gets a short one.
    val label = if (LocalDensity.current.fontScale > LARGE_TEXT) {
        R.string.transactions_search_short
    } else {
        R.string.transactions_search
    }

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = search.text,
            onValueChange = { onSearch(search.copy(text = it)) },
            modifier = Modifier.weight(1f),
            label = { Text(stringResource(label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        )
        OutlinedButton(
            onClick = {
                focus.clearFocus()
                dialog = FilterDialog.FILTERS
            },
        ) { Text(stringResource(R.string.transactions_filters)) }
    }
    if (search.active) ActiveFilters(search, catalog, onSearch)

    val back = { dialog = FilterDialog.FILTERS }
    when (dialog) {
        FilterDialog.FILTERS -> FiltersDialog(search, catalog, onSearch, { dialog = it }) { dialog = null }
        FilterDialog.ACCOUNT -> AccountDialog(search, catalog, onSearch, back)
        FilterDialog.FROM -> DayDialog(search.from, { onSearch(search.since(it)) }, back)
        FilterDialog.TO -> DayDialog(search.to, { onSearch(search.until(it)) }, back)
        null -> Unit
    }
}

@Composable
private fun ActiveFilters(search: ListSearch, catalog: FinanceCatalog, onSearch: (ListSearch) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // First, so that it is in reach however many filters follow.
        TextButton(onClick = { onSearch(ListSearch()) }) { Text(stringResource(R.string.transactions_clear_filters)) }
        if (search.text.isNotBlank()) {
            ActiveFilter(stringResource(R.string.transactions_active_text, search.text.trim())) {
                onSearch(search.copy(text = ""))
            }
        }
        search.account?.let {
            ActiveFilter(accountText(it, catalog)) { onSearch(search.copy(account = null)) }
        }
        search.from?.let {
            ActiveFilter(stringResource(R.string.transactions_from, filterDay(it))) { onSearch(search.copy(from = null)) }
        }
        search.to?.let {
            ActiveFilter(stringResource(R.string.transactions_to, filterDay(it))) { onSearch(search.copy(to = null)) }
        }
        search.type?.let {
            ActiveFilter(stringResource(typeText(it))) { onSearch(search.copy(type = null)) }
        }
        search.settlement?.let {
            val name = stringResource(settlementText(it))
            ActiveFilter(stringResource(R.string.transaction_settlement_line, name)) {
                onSearch(search.copy(settlement = null))
            }
        }
    }
}

@Composable
private fun ActiveFilter(text: String, onRemove: () -> Unit) {
    InputChip(
        selected = false,
        onClick = onRemove,
        label = { Text(text) },
        trailingIcon = {
            Icon(
                painterResource(R.drawable.ic_close),
                stringResource(R.string.transactions_remove_filter),
                Modifier.size(18.dp),
            )
        },
    )
}

@Composable
private fun filterDay(day: Long): String =
    dayText(day, currentLocale(), stringResource(R.string.transactions_unknown_date)).orEmpty()

@Composable
private fun FiltersDialog(
    search: ListSearch,
    catalog: FinanceCatalog,
    onSearch: (ListSearch) -> Unit,
    onChoose: (FilterDialog) -> Unit,
    onDone: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(R.string.transactions_filters)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterTitle(R.string.transaction_field_account)
                OutlinedButton(onClick = { onChoose(FilterDialog.ACCOUNT) }) {
                    Text(
                        search.account?.let { accountText(it, catalog) }
                            ?: stringResource(R.string.transactions_any_account),
                    )
                }
                FilterTitle(R.string.transactions_dates)
                val any = stringResource(R.string.transactions_any_day)
                OutlinedButton(onClick = { onChoose(FilterDialog.FROM) }) {
                    Text(stringResource(R.string.transactions_from, search.from?.let { filterDay(it) } ?: any))
                }
                OutlinedButton(onClick = { onChoose(FilterDialog.TO) }) {
                    Text(stringResource(R.string.transactions_to, search.to?.let { filterDay(it) } ?: any))
                }
                FilterTitle(R.string.transaction_field_type)
                Choices(listOf(null) + TransactionType.entries, search.type, { typeText(it) }) {
                    onSearch(search.copy(type = it))
                }
                FilterTitle(R.string.transaction_field_settlement)
                Choices(listOf(null) + Settlement.entries, search.settlement, { it?.let(::settlementText) }) {
                    onSearch(search.copy(settlement = it))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.transactions_filters_done)) } },
        dismissButton = {
            TextButton(onClick = { onSearch(ListSearch(text = search.text)) }) {
                Text(stringResource(R.string.transactions_reset_filters))
            }
        },
    )
}

@Composable
private fun FilterTitle(text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

/** One of [choices], the first of which is no filter at all; [label] is null for that one. */
@Composable
private fun <T> Choices(choices: List<T?>, chosen: T?, label: (T?) -> Int?, onChoose: (T?) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (choice in choices) {
            val selected = choice == chosen
            FilterChip(
                selected = selected,
                leadingIcon = selectedMark(selected),
                onClick = { onChoose(choice) },
                label = {
                    val text = if (choice == null) R.string.transactions_any else label(choice)
                    Text(stringResource(text ?: R.string.transactions_any))
                },
            )
        }
    }
}

/** Every account, archived ones too: their entries are still there. */
@Composable
private fun AccountDialog(
    search: ListSearch,
    catalog: FinanceCatalog,
    onSearch: (ListSearch) -> Unit,
    onClose: () -> Unit,
) {
    val accounts = catalog.accounts.values.map { it.id to describeAccount(it, catalog) }.sortedBy { it.second }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.transaction_pick_account_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val any = null to stringResource(R.string.transactions_any_account)
                for ((id, name) in listOf(any) + accounts) {
                    Row(
                        Modifier.fillMaxWidth()
                            .selectable(selected = id == search.account, role = Role.RadioButton) {
                                onSearch(search.copy(account = id))
                                onClose()
                            }
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = id == search.account, onClick = null)
                        Text(name, Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.cancel)) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayDialog(day: Long?, onPick: (Long) -> Unit, onClose: () -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = day?.times(DAY_MILLIS), yearRange = YEARS)
    DatePickerDialog(
        onDismissRequest = onClose,
        confirmButton = {
            val picked = state.selectedDateMillis
            TextButton(
                onClick = {
                    picked?.let { onPick(Math.floorDiv(it, DAY_MILLIS)) }
                    onClose()
                },
                enabled = picked != null,
            ) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.cancel)) } },
    ) {
        DatePicker(state, Modifier.verticalScroll(rememberScrollState()))
    }
}
