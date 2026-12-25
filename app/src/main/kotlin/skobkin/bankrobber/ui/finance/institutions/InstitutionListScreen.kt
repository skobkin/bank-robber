package skobkin.bankrobber.ui.finance.institutions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.finance.FinanceContent
import skobkin.bankrobber.ui.selectedMark

@Composable
fun InstitutionListScreen(
    model: InstitutionListViewModel,
    onBack: () -> Unit,
    onOpen: (InstitutionId) -> Unit,
    onAdd: () -> Unit,
    onCurrencies: () -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val canAdd = (state as? FinanceState.Ready)?.let(model::canChange) == true

    Screen(
        title = stringResource(R.string.institutions_title),
        onBack = onBack,
        actions = {
            IconButton(onClick = onAdd, enabled = canAdd) {
                Icon(painterResource(R.drawable.ic_add), stringResource(R.string.institutions_add))
            }
        },
    ) { padding ->
        FinanceContent(model, padding) { ready ->
            val rows = model.rows(ready.catalog)
            val none = ready.catalog.institutions.isEmpty()
            val list = rememberLazyListState()
            // The search and the chips are hidden then, and would go on to hide the next institution.
            LaunchedEffect(none) {
                if (none) model.clearFilter()
            }
            Column(Modifier.fillMaxSize()) {
                if (!none) {
                    OutlinedTextField(
                        value = model.query,
                        onValueChange = {
                            val before = model.query
                            model.search(it)
                            // The field may only report its text again, as when another screen opens.
                            if (model.query != before) list.requestScrollToItem(0)
                        },
                        label = { Text(stringResource(R.string.institutions_search)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    )
                }
                // Not in the top bar, where it would leave no room for the title on a narrow screen.
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!none) {
                        fun show(archived: Boolean) {
                            model.showArchived(archived)
                            list.requestScrollToItem(0)
                        }
                        ArchiveChip(R.string.institutions_active, !model.showArchived) { show(archived = false) }
                        ArchiveChip(R.string.institutions_archived, model.showArchived) { show(archived = true) }
                    }
                    TextButton(onClick = onCurrencies) { Text(stringResource(R.string.institutions_currencies)) }
                }
                if (rows.isEmpty()) {
                    val message =
                        emptyInstitutionsText(none, model.query.isNotBlank(), model.showArchived, ready.readOnly)
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(stringResource(message))
                        if (none) {
                            Button(onClick = onAdd, enabled = model.canChange(ready)) {
                                Text(stringResource(R.string.institutions_add))
                            }
                        }
                    }
                } else {
                    LazyColumn(Modifier.fillMaxSize(), state = list) {
                        items(rows, key = { it.institution.id.value }) { row ->
                            val accounts =
                                pluralStringResource(R.plurals.institutions_accounts, row.accounts, row.accounts)
                            val cards = pluralStringResource(R.plurals.institutions_cards, row.cards, row.cards)
                            EntityRow(
                                row.institution.name,
                                stringResource(
                                    if (ready.readOnly) {
                                        R.string.institutions_counts_readable
                                    } else {
                                        R.string.institutions_counts
                                    },
                                    accounts,
                                    cards,
                                ),
                                onClick = { onOpen(row.institution.id) },
                                note = row.note,
                            )
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArchiveChip(label: Int, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(stringResource(label)) },
        leadingIcon = selectedMark(selected),
    )
}
