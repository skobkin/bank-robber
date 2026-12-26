package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.Limits
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.snapshot
import skobkin.bankrobber.ui.finance.currencies.SystemBarIcons
import skobkin.bankrobber.ui.finance.lineInput

/** Chooses one item of a list. Fills the screen like the currency picker, and for the same reason. */
@Composable
internal fun LookupPickerDialog(model: TransactionEditorViewModel, kind: LookupKind, values: Transaction) {
    val state = LocalLookups.current
    val snapshot = state.snapshot
    val chosen = when (kind) {
        LookupKind.CATEGORY -> listOfNotNull(values.category)
        LookupKind.PAYEE -> listOfNotNull(values.payee)
        LookupKind.BUDGET_TAG -> listOfNotNull(values.budgetTag)
        LookupKind.LABEL -> values.labels
    }
    var query by rememberSaveable { mutableStateOf("") }
    val rows = remember(state, kind, values.type, chosen, query) {
        pickerRows(state, kind, values.type, chosen, query)
    }
    val list = rememberLazyListState()
    val title = stringResource(
        when (kind) {
            LookupKind.CATEGORY -> R.string.lookup_pick_category
            LookupKind.PAYEE -> R.string.lookup_pick_payee
            LookupKind.BUDGET_TAG -> R.string.lookup_pick_budget_tag
            LookupKind.LABEL -> R.string.lookup_pick_label
        },
    )

    Dialog(
        onDismissRequest = model::dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val keyboard = LocalSoftwareKeyboardController.current
        SystemBarIcons()
        Surface(Modifier.fillMaxSize().semantics { paneTitle = title }) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = model::dismiss) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.lookup_close))
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = {
                            query = lineInput(it, query, Limits.NAME)
                            list.requestScrollToItem(0)
                        },
                        label = { Text(stringResource(R.string.lookup_search)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Search,
                        ),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                    )
                }
                LazyColumn(Modifier.fillMaxSize(), state = list) {
                    item(key = "title") {
                        Text(title, Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
                    }
                    // The lists may have changed or gone while this was open.
                    val notice = when {
                        state == LookupState.NotConfigured -> R.string.classification_not_configured
                        state is LookupState.Unavailable && snapshot != null -> R.string.classification_outdated
                        state is LookupState.Unavailable -> R.string.classification_unavailable
                        rows.isNotEmpty() -> null
                        pickerRows(state, kind, values.type, chosen, "").isEmpty() -> R.string.lookup_empty
                        else -> R.string.lookup_no_match
                    }
                    if (notice != null) {
                        item(key = "notice") {
                            Text(stringResource(notice), Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                        }
                    }
                    items(rows) { row ->
                        // A label is added to the others; of the rest one is the chosen one.
                        val adds = kind == LookupKind.LABEL
                        val pick = { model.pickReference(row.ref) }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .then(
                                    if (adds) {
                                        Modifier.clickable(role = Role.Button, onClick = pick)
                                    } else {
                                        Modifier.selectable(row.chosen, role = Role.RadioButton, onClick = pick)
                                    },
                                )
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (!adds) RadioButton(selected = row.chosen, onClick = null)
                            Text(
                                row.owner?.let { stringResource(R.string.lookup_owned, row.ref.name, it) }
                                    ?: row.ref.name,
                                Modifier.weight(1f),
                            )
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}
