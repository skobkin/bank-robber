package skobkin.bankrobber.ui.finance.institutions

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.finance.FormScreen
import skobkin.bankrobber.ui.finance.NameField
import skobkin.bankrobber.ui.finance.NotesField
import skobkin.bankrobber.ui.finance.violationText

@Composable
fun InstitutionFormScreen(model: InstitutionFormViewModel, onBack: () -> Unit, onSaved: (InstitutionId) -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    LeaveEffect(model) { if (it == Outcome.SAVED) onSaved(model.id) else onBack() }

    FormScreen(
        title = stringResource(if (model.isNew) R.string.institutions_new else R.string.institutions_edit_title),
        model = model,
        dirty = (state as? FinanceState.Ready)?.let { model.isDirty(it.catalog) } ?: model.hasDraft(),
        onSave = model::save,
        onBack = onBack,
    ) { ready ->
        val form = model.form(ready.catalog)
        val message = model.violation?.let { violationText(it) }
        val field = model.violation?.let(::fieldOf)
        FormMessage(message.takeIf { field == FormField.FORM })
        NameField(
            value = form.name,
            onValueChange = model::setName,
            error = message.takeIf { field == FormField.NAME },
            enabled = model.canChange(ready),
        )
        NotesField(
            value = form.notes,
            onValueChange = model::setNotes,
            error = message.takeIf { field == FormField.NOTES },
            enabled = model.canChange(ready),
        )
    }
}
