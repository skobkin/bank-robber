package skobkin.bankrobber.ui.finance.institutions

import androidx.lifecycle.SavedStateHandle
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.settings.SettingsRepository
import skobkin.bankrobber.storage.FinanceRepository

class InstitutionDetailViewModel(
    finance: FinanceRepository,
    settings: SettingsRepository,
    saved: SavedStateHandle,
    val institutionId: InstitutionId,
) : EntityViewModel(finance) {
    val settings = settings.settings

    private var archivedDraft: Boolean? by saved.draft("showArchived")
    private var archiveDraft: Boolean? by saved.draft("archiveAsked")
    private var deleteDraft: Boolean? by saved.draft("deleteAsked")

    private var notesExpandedDraft: Boolean? by saved.draft("notesExpanded")

    val showArchived: Boolean get() = archivedDraft == true

    /** Long notes are shown in full. */
    val notesExpanded: Boolean get() = notesExpandedDraft == true

    /** The confirmation for archiving is open. */
    val archiveAsked: Boolean get() = archiveDraft == true

    /** The dialog about deleting is open: a confirmation, or what blocks it. */
    val deleteAsked: Boolean get() = deleteDraft == true

    init {
        closeWhen { institutionId !in it.institutions }
    }

    fun showArchived(show: Boolean) {
        archivedDraft = show
    }

    fun expandNotes(expand: Boolean) {
        notesExpandedDraft = expand
    }

    fun askArchive(ask: Boolean) {
        archiveDraft = ask
    }

    fun askDelete(ask: Boolean) {
        deleteDraft = ask
    }

    fun setArchived(archived: Boolean) {
        if (ending) return
        archiveDraft = false
        change(R.string.institutions_failed_archive, ::refused) {
            it.setInstitutionArchived(institutionId, archived)
        }
    }

    fun delete() {
        if (ending) return
        deleteDraft = false
        change(R.string.institutions_failed_delete, ::refused, { finish(Outcome.CLOSED) }) {
            it.deleteInstitution(institutionId)
        }
    }

    /** Whether deleting is refused for now. */
    fun hasDependents(catalog: FinanceCatalog): Boolean =
        catalog.accountsOf(institutionId).isNotEmpty() || catalog.cardsOf(institutionId).isNotEmpty()

    private fun refused(violation: Violation) {
        when (violation) {
            is Violation.HasDependents -> deleteDraft = true
            // The only other refusal is that the institution is gone, which closes the screen.
            else -> finish(Outcome.CLOSED)
        }
    }
}
