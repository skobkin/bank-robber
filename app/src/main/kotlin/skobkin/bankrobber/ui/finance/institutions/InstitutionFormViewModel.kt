package skobkin.bankrobber.ui.finance.institutions

import androidx.lifecycle.SavedStateHandle
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.EntityKind
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.storage.FinanceRepository

data class InstitutionForm(val name: String = "", val notes: String = "")

/** [existing] is null for a new institution. */
class InstitutionFormViewModel(
    finance: FinanceRepository,
    saved: SavedStateHandle,
    existing: InstitutionId?,
) : EntityViewModel(finance) {
    val isNew = existing == null

    /** Made once, so that a repeated save finds what the first one added. */
    val id: InstitutionId = existing
        ?: InstitutionId(saved.get<String>(NEW_ID) ?: InstitutionId.random().value.also { saved[NEW_ID] = it })

    // Null while untouched. Only touched fields replace what is stored when saving.
    private var nameDraft: String? by saved.draft("name")
    private var notesDraft: String? by saved.draft("notes")

    init {
        if (!isNew) closeWhen { id !in it.institutions }
    }

    fun form(catalog: FinanceCatalog): InstitutionForm {
        val stored = stored(catalog)
        return InstitutionForm(nameDraft ?: stored.name, notesDraft ?: stored.notes)
    }

    fun isDirty(catalog: FinanceCatalog): Boolean =
        !ending && form(catalog) != stored(catalog) && wouldChange(catalog, ::applied)

    /** Whether something was typed, for when there is no catalog to compare it with. */
    fun hasDraft(): Boolean = !ending && (nameDraft != null || notesDraft != null)

    private fun stored(catalog: FinanceCatalog): InstitutionForm =
        catalog.institutions[id]?.let { InstitutionForm(it.name, it.notes.orEmpty()) } ?: InstitutionForm()

    fun setName(text: String) {
        nameDraft = text
        edited(FormField.NAME)
    }

    fun setNotes(text: String) {
        notesDraft = text
        edited(FormField.NOTES)
    }

    fun save() {
        if (ending) return
        clearViolation()
        change(R.string.institutions_failed_save, ::refused, { finish(Outcome.SAVED) }, ::applied)
    }

    private fun applied(catalog: FinanceCatalog): FinanceCatalog {
        val form = form(catalog)
        return if (isNew && id !in catalog.institutions) {
            catalog.addInstitution(id, form.name, form.notes)
        } else {
            catalog.editInstitution(id, form.name, form.notes)
        }
    }

    private fun refused(violation: Violation) {
        if (violation == Violation.NotFound(EntityKind.INSTITUTION)) finish(Outcome.CLOSED) else report(violation)
    }

    private companion object {
        const val NEW_ID = "newId"
    }
}
