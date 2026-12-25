package skobkin.bankrobber.ui.finance.institutions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Card
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.EntityKind
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.storage.FinanceRepository

/** What a card form is about. */
sealed interface CardTarget {
    data class New(val institutionId: InstitutionId) : CardTarget
    data class Existing(val id: CardId) : CardTarget
}

data class CardForm(
    val name: String = "",
    val lastFour: String = "",
    val accountIds: Set<AccountId> = emptySet(),
    val aliases: List<String> = emptyList(),
    val notes: String = "",
)

class CardFormViewModel(
    finance: FinanceRepository,
    saved: SavedStateHandle,
    private val target: CardTarget,
) : EntityViewModel(finance) {
    val isNew = target is CardTarget.New

    /** Made once, so that a repeated save finds what the first one added. */
    val id: CardId = when (target) {
        is CardTarget.Existing -> target.id
        is CardTarget.New -> CardId(saved.get<String>(NEW_ID) ?: CardId.random().value.also { saved[NEW_ID] = it })
    }

    // Null while untouched. Only touched fields replace what is stored when saving.
    private var nameDraft: String? by saved.draft("name")
    private var lastFourDraft: String? by saved.draft("lastFour")
    // Links are kept as what was ticked and cleared, so that saving leaves those of others alone.
    private var addedDraft: ArrayList<String>? by saved.draft("accountsAdded")
    private var removedDraft: ArrayList<String>? by saved.draft("accountsRemoved")
    private var aliasesDraft: ArrayList<String>? by saved.draft("aliases")
    private var notesDraft: String? by saved.draft("notes")
    private var expandedDraft: Boolean? by saved.draft("expanded")
    private var deleteDraft: Boolean? by saved.draft("deleteAsked")

    /** The last input for the digits was not taken over. */
    var lastFourRefused by mutableStateOf(false)
        private set

    val detailsExpanded: Boolean get() = expandedDraft ?: !isNew

    val deleteAsked: Boolean get() = deleteDraft == true

    init {
        closeWhen { catalog ->
            when (target) {
                is CardTarget.Existing -> id !in catalog.cards
                is CardTarget.New -> target.institutionId !in catalog.institutions
            }
        }
    }

    fun form(catalog: FinanceCatalog): CardForm {
        val stored = stored(catalog)
        return CardForm(
            nameDraft ?: stored.name,
            lastFourDraft ?: stored.lastFour,
            stored.accountIds - ids(removedDraft) + ids(addedDraft),
            aliasesDraft ?: stored.aliases,
            notesDraft ?: stored.notes,
        )
    }

    fun isDirty(catalog: FinanceCatalog): Boolean =
        !ending && form(catalog) != stored(catalog) && wouldChange(catalog, ::applied)

    /** Whether something was typed or chosen, for when there is no catalog to compare it with. */
    fun hasDraft(): Boolean =
        !ending &&
            listOf(nameDraft, lastFourDraft, addedDraft, removedDraft, aliasesDraft, notesDraft).any { it != null }

    private fun stored(catalog: FinanceCatalog): CardForm = catalog.cards[id]?.let {
        CardForm(it.name, it.lastFour.orEmpty(), it.accountIds, it.aliases, it.notes.orEmpty())
    } ?: CardForm()

    fun institutionId(catalog: FinanceCatalog): InstitutionId? = when (target) {
        is CardTarget.New -> target.institutionId
        is CardTarget.Existing -> catalog.cards[id]?.institutionId
    }

    fun card(catalog: FinanceCatalog): Card? = catalog.cards[id]

    fun offeredAccounts(catalog: FinanceCatalog): List<Account> {
        val institution = institutionId(catalog) ?: return emptyList()
        return accountsOffered(catalog, institution, stored(catalog).accountIds, form(catalog).accountIds)
    }

    fun setName(text: String) {
        nameDraft = text
        edited(FormField.NAME)
    }

    fun setLastFour(input: String) {
        // A space or line break copied along with the digits would be refused without being visible.
        val digits = input.trim()
        // After a refused input the text field reports the text it went back to, as when it loses the
        // focus. That is no edit.
        if (digits == currentCatalog()?.let { form(it).lastFour }) return
        lastFourRefused = !isLastFourInput(digits)
        if (lastFourRefused) return
        lastFourDraft = digits
        edited(FormField.LAST_FOUR)
    }

    fun setLinked(account: AccountId, linked: Boolean) {
        val catalog = currentCatalog() ?: return
        val stored = account in stored(catalog).accountIds
        var added = ids(addedDraft) - account
        var removed = ids(removedDraft) - account
        if (linked && !stored) added = added + account
        if (!linked && stored) removed = removed + account
        addedDraft = draftOf(added)
        removedDraft = draftOf(removed)
        edited(FormField.ACCOUNTS)
    }

    fun setAliases(list: List<String>) {
        aliasesDraft = ArrayList(list)
        edited(FormField.ALIASES)
    }

    fun setNotes(text: String) {
        notesDraft = text
        edited(FormField.NOTES)
    }

    fun expandDetails(expanded: Boolean) {
        expandedDraft = expanded
    }

    fun askDelete(ask: Boolean) {
        deleteDraft = ask
    }

    fun save() {
        if (ending || busy) return
        clearViolation()
        change(R.string.institutions_failed_save, ::refused, { finish(Outcome.SAVED) }, ::applied)
    }

    private fun applied(catalog: FinanceCatalog): FinanceCatalog {
        val form = form(catalog)
        val details = CardDetails(form.name, form.lastFour.ifEmpty { null }, form.accountIds, form.aliases, form.notes)
        return if (target is CardTarget.New && id !in catalog.cards) {
            catalog.addCard(id, target.institutionId, details)
        } else {
            catalog.editCard(id, details)
        }
    }

    fun setArchived(archived: Boolean) {
        if (ending || busy) return
        clearViolation()
        change(R.string.institutions_failed_archive, ::refused) { it.setCardArchived(id, archived) }
    }

    fun delete() {
        if (ending || busy) return
        deleteDraft = false
        clearViolation()
        change(R.string.institutions_failed_delete, ::refused, { finish(Outcome.CLOSED) }) { it.deleteCard(id) }
    }

    private fun refused(violation: Violation) {
        if (violation is Violation.NotFound &&
            (violation.kind == EntityKind.CARD || violation.kind == EntityKind.INSTITUTION)
        ) {
            finish(Outcome.CLOSED)
            return
        }
        report(violation)
        when (fieldOf(violation)) {
            FormField.ACCOUNTS -> if (violation is Violation.NotFound) dropMissingAccounts()
            // Both are shown at that field, and the violation is the newer one.
            FormField.LAST_FOUR -> lastFourRefused = false
            FormField.ALIASES, FormField.NOTES -> expandedDraft = true
            else -> Unit
        }
    }

    /** A deleted account has no checkbox left to uncheck it with. */
    private fun dropMissingAccounts() {
        val catalog = currentCatalog() ?: return
        addedDraft = draftOf(ids(addedDraft).filterTo(LinkedHashSet()) { it in catalog.accounts })
    }

    private fun ids(draft: List<String>?): Set<AccountId> = draft.orEmpty().mapTo(LinkedHashSet()) { AccountId(it) }

    private fun draftOf(ids: Set<AccountId>): ArrayList<String>? =
        if (ids.isEmpty()) null else ArrayList(ids.map { it.value })

    private companion object {
        const val NEW_ID = "newId"
    }
}
