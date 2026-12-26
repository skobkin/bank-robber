package skobkin.bankrobber.ui.finance.currencies

import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Limits
import skobkin.bankrobber.ui.finance.CurrencyChoice
import skobkin.bankrobber.ui.finance.lineInput

/**
 * Chooses a currency from the stored ones and the ISO list. Fills the screen, because a list with a
 * search does not fit into a small dialog next to the keyboard. Neither choosing nor asking for a
 * new currency closes it; that is up to the caller.
 */
@Composable
fun CurrencyPickerDialog(
    catalog: FinanceCatalog,
    selected: CurrencyChoice?,
    onPick: (CurrencyChoice) -> Unit,
    onNewCurrency: () -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val options = remember(catalog, query) { currencyOptions(catalog, query) }
    val (stored, iso) = options.partition { it.choice is CurrencyChoice.Stored }
    val list = rememberLazyListState()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val title = stringResource(R.string.currency_picker_title)
        // The keyboard of the dialog's own window.
        val keyboard = LocalSoftwareKeyboardController.current
        SystemBarIcons()
        Surface(Modifier.fillMaxSize().semantics { paneTitle = title }) {
            Column(Modifier.safeDrawingPadding()) {
                // Only this row stays in place: in landscape with the keyboard there is room for little more.
                Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.currency_picker_close))
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = {
                            query = lineInput(it, query, Limits.NAME)
                            list.requestScrollToItem(0)
                        },
                        label = { Text(stringResource(R.string.currency_picker_search)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Search,
                        ),
                        // The list follows the typing already; the key makes room to read it.
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                    )
                }
                LazyColumn(Modifier.fillMaxSize(), state = list) {
                    // While searching, the results come first: there may be room for one row only.
                    val searching = query.isNotBlank()
                    fun newCurrency() = item(key = "new") {
                        TextButton(onClick = onNewCurrency, modifier = Modifier.padding(horizontal = 8.dp)) {
                            Text(stringResource(R.string.currencies_add))
                        }
                    }
                    if (!searching) newCurrency()
                    if (options.isEmpty()) {
                        item(key = "empty") {
                            Text(stringResource(R.string.currency_picker_empty), Modifier.padding(16.dp))
                        }
                    }
                    if (stored.isNotEmpty()) {
                        item(key = "stored") { SectionTitle(stringResource(R.string.currency_picker_stored)) }
                        items(stored, key = { (it.choice as CurrencyChoice.Stored).id.value }) { OptionRow(it, it.choice == selected, onPick) }
                    }
                    if (iso.isNotEmpty()) {
                        item(key = "iso") { SectionTitle(stringResource(R.string.currency_picker_iso)) }
                        // No ISO code is among the stored ones, so the codes are unique keys.
                        items(iso, key = { it.code }) { OptionRow(it, it.choice == selected, onPick) }
                    }
                    if (searching) newCurrency()
                }
            }
        }
    }
}

/** A dialog window does not take over the icon colors of the activity's system bars. */
@Composable
internal fun SystemBarIcons() {
    val view = LocalView.current
    val dark = isSystemInDarkTheme()
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).run {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { heading() },
    )
}

@Composable
private fun OptionRow(option: CurrencyOption, selected: Boolean, onPick: (CurrencyChoice) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton) { onPick(option.choice) }
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                listOfNotNull(option.code, option.symbol).joinToString(" \u00b7 "),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(option.name)
        }
        if (selected) Icon(painterResource(R.drawable.ic_check), contentDescription = null)
    }
    HorizontalDivider()
}
