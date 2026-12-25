package skobkin.bankrobber.ui.finance.institutions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountDetails
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Card
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.EntityKind
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.IsoCurrencies
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.finance.refuse
import skobkin.bankrobber.finance.showsNothing
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.ui.finance.CurrencyChoice

/** What an account form is about. */
sealed interface AccountTarget {
    data class New(val institutionId: InstitutionId) : AccountTarget
    data class Existing(val id: AccountId) : AccountTarget
}

data class AccountForm(
    val name: String = "",
    val currency: CurrencyChoice? = null,
    val aliases: List<String> = emptyList(),
    val notes: String = "",
)

private const val STORED = "id:"
private const val TEMPLATE = "code:"

class AccountFormViewModel(
    finance: FinanceRepository,
    saved: SavedStateHandle,
    private val target: AccountTarget,
) : EntityViewModel(finance) {
    val isNew = target is AccountTarget.New

    /** Made once, so that a repeated save finds what the first one added. */
    val id: AccountId = when (target) {
        is AccountTarget.Existing -> target.id
        is AccountTarget.New ->
            AccountId(saved.get<String>(NEW_ID) ?: AccountId.random().value.also { saved[NEW_ID] = it })
    }

    // Null while untouched. Only touched fields replace what is stored when saving.
    private var nameDraft: String? by saved.draft("name")
    private var currencyDraft: String? by saved.draft("currency")
    private var aliasesDraft: ArrayList<String>? by saved.draft("aliases")
    private var notesDraft: String? by saved.draft("notes")
    private var expandedDraft: Boolean? by saved.draft("expanded")
    private var deleteDraft: Boolean? by saved.draft("deleteAsked")

    /** Saving was tried without a currency. */
    var currencyMissing by mutableStateOf(false)
        private set

    val detailsExpanded: Boolean get() = expandedDraft ?: !isNew

    /** The dialog about deleting is open: a confirmation, or what blocks it. */
    val deleteAsked: Boolean get() = deleteDraft == true

    init {
        closeWhen { catalog ->
            when (target) {
                is AccountTarget.Existing -> id !in catalog.accounts
                is AccountTarget.New -> target.institutionId !in catalog.institutions
            }
        }
    }

    fun form(catalog: FinanceCatalog): AccountForm {
        val stored = stored(catalog)
        return AccountForm(
            nameDraft ?: stored.name,
            currencyDraft?.let { choice(it, catalog) } ?: stored.currency,
            aliasesDraft ?: stored.aliases,
            notesDraft ?: stored.notes,
        )
    }

    fun isDirty(catalog: FinanceCatalog): Boolean {
        val form = form(catalog)
        // Without a currency there is nothing to try.
        return !ending && form != stored(catalog) && (form.currency == null || wouldChange(catalog, ::applied))
    }

    /** Whether something was typed or chosen, for when there is no catalog to compare it with. */
    fun hasDraft(): Boolean =
        !ending && listOf(nameDraft, currencyDraft, aliasesDraft, notesDraft).any { it != null }

    private fun stored(catalog: FinanceCatalog): AccountForm = catalog.accounts[id]?.let {
        AccountForm(it.name, CurrencyChoice.Stored(it.currencyId), it.aliases, it.notes.orEmpty())
    } ?: AccountForm()

    /** An entry of the ISO list stands for the stored currency once its code is stored. */
    private fun choice(text: String, catalog: FinanceCatalog): CurrencyChoice? = if (text.startsWith(STORED)) {
        CurrencyChoice.Stored(CurrencyId(text.removePrefix(STORED)))
    } else {
        IsoCurrencies.find(text.removePrefix(TEMPLATE))?.let { template ->
            catalog.currencyByCode(template.code)?.let { CurrencyChoice.Stored(it.id) }
                ?: CurrencyChoice.Template(template)
        }
    }

    /** The institution of the account, null if either is not there. */
    fun institutionId(catalog: FinanceCatalog): InstitutionId? = when (target) {
        is AccountTarget.New -> target.institutionId
        is AccountTarget.Existing -> catalog.accounts[id]?.institutionId
    }

    fun account(catalog: FinanceCatalog): Account? = catalog.accounts[id]

    /** What blocks deleting. */
    fun linkedCards(catalog: FinanceCatalog): List<Card> =
        catalog.cardsLinkedTo(id).sortedByName({ it.name }, { it.id.value })

    fun setName(text: String) {
        nameDraft = text
        edited(FormField.NAME)
    }

    fun pickCurrency(picked: CurrencyChoice) {
        currencyDraft = when (picked) {
            is CurrencyChoice.Stored -> STORED + picked.id.value
            is CurrencyChoice.Template -> TEMPLATE + picked.template.code
        }
        currencyMissing = false
        edited(FormField.CURRENCY)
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
        val shown = currentCatalog()?.let(::form) ?: return
        currencyMissing = shown.currency == null
        if (currencyMissing) {
            countRefusal()
            if (showsNothing(shown.name)) refused(Violation.NameBlank)
            return
        }
        change(R.string.institutions_failed_save, ::refused, { finish(Outcome.SAVED) }, ::applied)
    }

    /** Stores a chosen ISO currency and the account in one change. */
    private fun applied(catalog: FinanceCatalog): FinanceCatalog {
        // Without the account there is no stored currency to fall back on.
        if (target is AccountTarget.Existing && id !in catalog.accounts) {
            refuse(Violation.NotFound(EntityKind.ACCOUNT))
        }
        val form = form(catalog)
        var next = catalog
        val currencyId = when (val picked = checkNotNull(form.currency)) {
            is CurrencyChoice.Stored -> picked.id
            is CurrencyChoice.Template -> {
                next = next.useTemplate(picked.template, CurrencyId.random())
                checkNotNull(next.currencyByCode(picked.template.code)).id
            }
        }
        val details = AccountDetails(form.name, currencyId, form.aliases, form.notes)
        return if (target is AccountTarget.New && id !in next.accounts) {
            next.addAccount(id, target.institutionId, details)
        } else {
            next.editAccount(id, details)
        }
    }

    fun setArchived(archived: Boolean) {
        if (ending || busy) return
        clearViolation()
        change(R.string.institutions_failed_archive, ::refused) { it.setAccountArchived(id, archived) }
    }

    fun delete() {
        if (ending || busy) return
        deleteDraft = false
        clearViolation()
        change(R.string.institutions_failed_delete, ::refused, { finish(Outcome.CLOSED) }) { it.deleteAccount(id) }
    }

    private fun refused(violation: Violation) {
        when {
            violation is Violation.NotFound &&
                (violation.kind == EntityKind.ACCOUNT || violation.kind == EntityKind.INSTITUTION) ->
                finish(Outcome.CLOSED)
            // Linked in the meantime: the dialog shows by which cards.
            violation is Violation.HasCards -> deleteDraft = true
            else -> {
                report(violation)
                if (fieldOf(violation) == FormField.ALIASES || fieldOf(violation) == FormField.NOTES) {
                    expandedDraft = true
                }
            }
        }
    }

    private companion object {
        const val NEW_ID = "newId"
    }
}
