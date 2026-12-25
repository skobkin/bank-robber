package skobkin.bankrobber.ui.finance.institutions

import androidx.lifecycle.SavedStateHandle
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Limits
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.ui.finance.FinanceViewModel
import skobkin.bankrobber.ui.finance.lineInput

class InstitutionListViewModel(finance: FinanceRepository, saved: SavedStateHandle) : FinanceViewModel(finance) {
    private var queryDraft: String? by saved.draft("query")
    private var archivedDraft: Boolean? by saved.draft("archived")

    val query: String get() = queryDraft.orEmpty()
    val showArchived: Boolean get() = archivedDraft == true

    fun search(text: String) {
        queryDraft = lineInput(text, query, Limits.NAME)
    }

    fun showArchived(archived: Boolean) {
        archivedDraft = archived
    }

    fun clearFilter() {
        queryDraft = null
        archivedDraft = null
    }

    fun rows(catalog: FinanceCatalog): List<InstitutionRow> = institutionRows(catalog, query, showArchived)
}
