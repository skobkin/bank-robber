package skobkin.bankrobber.ui.finance.currencies

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Limits
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.finance.FormScreen
import skobkin.bankrobber.ui.finance.NameField
import skobkin.bankrobber.ui.finance.capInput
import skobkin.bankrobber.ui.finance.errorText
import skobkin.bankrobber.ui.finance.fieldError
import skobkin.bankrobber.ui.finance.violationText

/** More digits than any accepted precision has, and few enough for saved state. */
private const val PRECISION_INPUT = 10

@Composable
fun CurrencyFormScreen(model: CurrencyFormViewModel, onBack: () -> Unit, onSaved: (CurrencyId) -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val catalog = (state as? FinanceState.Ready)?.catalog
    val savedCatalog = catalog ?: FinanceCatalog()

    LaunchedEffect(catalog) {
        if (catalog != null && model.takeGone(catalog)) onBack()
    }
    val dirty = model.dirty(savedCatalog)
    LaunchedEffect(model.savedId) {
        model.takeSaved()?.let(onSaved)
    }

    FormScreen(
        title = stringResource(if (model.isNew) R.string.currency_new_title else R.string.currency_edit_title),
        model = model,
        dirty = dirty,
        onSave = model::save,
        onBack = onBack,
    ) { ready ->
        val codeFixed = model.codeFixed(ready.catalog)
        CurrencyTextField(
            model, CurrencyField.CODE, ready.catalog, stringResource(R.string.currency_code), Limits.CODE,
            KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
            readOnly = codeFixed,
            hint = if (codeFixed) stringResource(R.string.currency_code_fixed_hint) else null,
        )
        NameField(
            value = model.text(CurrencyField.NAME, ready.catalog),
            onValueChange = { model.edit(CurrencyField.NAME, it) },
            error = model.error(CurrencyField.NAME)?.let { violationText(it) },
            enabled = !model.busy,
        )
        CurrencyTextField(
            model, CurrencyField.SYMBOL, ready.catalog, stringResource(R.string.currency_symbol), Limits.SYMBOL,
            KeyboardOptions(autoCorrectEnabled = false),
        )
        CurrencyTextField(
            model, CurrencyField.PRECISION, ready.catalog, stringResource(R.string.currency_precision),
            PRECISION_INPUT, KeyboardOptions(keyboardType = KeyboardType.Number),
            hint = stringResource(R.string.currency_precision_hint),
        )
    }
}

@Composable
private fun CurrencyTextField(
    model: CurrencyFormViewModel,
    field: CurrencyField,
    catalog: FinanceCatalog,
    label: String,
    limit: Int,
    keyboard: KeyboardOptions,
    readOnly: Boolean = false,
    hint: String? = null,
) {
    val value = model.text(field, catalog)
    val error = model.error(field)?.let { violationText(it) }
    OutlinedTextField(
        value = value,
        onValueChange = { model.edit(field, capInput(it, value, limit)) },
        label = { Text(label) },
        singleLine = true,
        readOnly = readOnly,
        enabled = !model.busy,
        isError = error != null,
        supportingText = errorText(error ?: hint),
        keyboardOptions = keyboard,
        modifier = Modifier.fillMaxWidth().fieldError(error),
    )
}
