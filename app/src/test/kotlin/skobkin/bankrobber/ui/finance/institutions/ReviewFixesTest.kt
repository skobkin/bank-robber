package skobkin.bankrobber.ui.finance.institutions

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.AccountDetails
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Limits
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.StorageProblem
import skobkin.bankrobber.ui.finance.CurrencyChoice
import skobkin.bankrobber.ui.finance.Distinction
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.canAddAlias
import skobkin.bankrobber.ui.finance.distinction

class ReviewFixesTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val repository = FakeFinanceRepository(sample())

    private fun unavailable() {
        repository.stored = FinanceState.Unavailable(StorageProblem.NOT_WRITABLE)
    }

    @Test
    fun draftIsKnownWithoutTheCatalog() {
        unavailable()
        val institution = InstitutionFormViewModel(repository, SavedStateHandle(), BANK)
        val account = AccountFormViewModel(repository, SavedStateHandle(), AccountTarget.Existing(MAIN))
        val card = CardFormViewModel(repository, SavedStateHandle(), CardTarget.Existing(DEBIT))
        assertFalse(institution.hasDraft())
        assertFalse(account.hasDraft())
        assertFalse(card.hasDraft())
        // Emptied fields are drafts too.
        institution.setNotes("")
        account.setAliases(emptyList())
        card.setLastFour("")
        assertTrue(institution.hasDraft())
        assertTrue(account.hasDraft())
        assertTrue(card.hasDraft())
    }

    @Test
    fun everyContentFieldCounts() {
        fun account(edit: AccountFormViewModel.() -> Unit) =
            AccountFormViewModel(repository, SavedStateHandle(), AccountTarget.New(BANK)).apply(edit).hasDraft()

        fun card(edit: CardFormViewModel.() -> Unit) =
            CardFormViewModel(repository, SavedStateHandle(), CardTarget.New(BANK)).apply(edit).hasDraft()

        assertTrue(account { setName("a") })
        assertTrue(account { pickCurrency(CurrencyChoice.Template(EUR)) })
        assertTrue(account { setNotes("a") })
        assertFalse(account { expandDetails(true) })
        assertTrue(card { setName("a") })
        assertTrue(card { setLinked(MAIN, true) })
        assertTrue(card { setAliases(listOf("a")) })
        assertTrue(card { setNotes("a") })
        assertFalse(card { askDelete(true) })
    }

    @Test
    fun savedFormsAreNotDirtyAlthoughOtherTextWasTyped() {
        val institution = InstitutionFormViewModel(repository, SavedStateHandle(), BANK)
        institution.setName("Example Bank ")
        institution.save()
        assertFalse(institution.isDirty(repository.catalog))

        // Chosen from the ISO list, stored as a currency of the catalog.
        val account = AccountFormViewModel(repository, SavedStateHandle(), AccountTarget.New(BANK))
        account.setName("Everyday")
        account.pickCurrency(CurrencyChoice.Template(EUR))
        account.save()
        assertFalse(account.isDirty(repository.catalog))

        val card = CardFormViewModel(repository, SavedStateHandle(), CardTarget.Existing(DEBIT))
        card.setNotes(" ")
        card.save()
        assertFalse(card.isDirty(repository.catalog))

        assertEquals(List(3) { Outcome.SAVED }, listOf(institution.outcome, account.outcome, card.outcome))
    }

    @Test
    fun everyRefusedSaveIsCounted() {
        val model = AccountFormViewModel(repository, SavedStateHandle(), AccountTarget.New(BANK))
        model.setName("Everyday")
        model.save()
        model.save()
        assertEquals(2, model.refusals)
        model.pickCurrency(CurrencyChoice.Template(EUR))
        model.setName(" ")
        model.save()
        assertEquals(3, model.refusals)
        model.setName("Everyday")
        model.save()
        assertEquals(3, model.refusals)
    }

    @Test
    fun vanishedAccountClosesInsteadOfFailing() {
        val model = AccountFormViewModel(repository, SavedStateHandle(), AccountTarget.Existing(SAVINGS))
        model.setName("Renamed")
        val gate = CompletableDeferred<Unit>()
        repository.gate = gate
        model.save()
        repository.replace(sample().deleteAccount(SAVINGS))
        gate.complete(Unit)
        assertNull(model.error)
        assertEquals(Outcome.CLOSED, model.outcome)
    }

    @Test
    fun untouchedCurrencyKeepsAChangeMadeElsewhere() {
        val other = sample().useTemplate(EUR, skobkin.bankrobber.finance.CurrencyId.random())
        repository.replace(other)
        val model = AccountFormViewModel(repository, SavedStateHandle(), AccountTarget.Existing(MAIN))
        model.setName("Renamed")
        val euro = other.currencyByCode("EUR")!!.id
        repository.replace(other.editAccount(MAIN, AccountDetails("Main", euro)))
        model.save()
        assertEquals(euro, repository.catalog.accounts.getValue(MAIN).currencyId)
    }

    @Test
    fun untouchedLinksKeepAChangeMadeElsewhere() {
        val model = CardFormViewModel(repository, SavedStateHandle(), CardTarget.Existing(DEBIT))
        model.setName("Renamed")
        repository.replace(sample().editCard(DEBIT, CardDetails("Debit", "0042", setOf(MAIN, SAVINGS))))
        model.save()
        assertEquals(setOf(MAIN, SAVINGS), repository.catalog.cards.getValue(DEBIT).accountIds)
    }

    @Test
    fun refusedSaveLeavesNoCurrencyOfTheTemplate() {
        val model = AccountFormViewModel(repository, SavedStateHandle(), AccountTarget.New(BANK))
        model.pickCurrency(CurrencyChoice.Template(EUR))
        model.setName("Everyday")
        model.setAliases(listOf("x", "x"))
        model.save()
        assertNull(repository.catalog.currencyByCode("EUR"))
        assertEquals(2, repository.catalog.accounts.size)
    }

    @Test
    fun listDraftsOfAliasesAndLinksSurviveRestore() {
        val saved = SavedStateHandle()
        CardFormViewModel(repository, saved, CardTarget.New(BANK)).apply {
            setAliases(listOf("*1", "*2"))
            setLinked(MAIN, true)
        }
        val form = CardFormViewModel(repository, saved.restored(), CardTarget.New(BANK)).form(repository.catalog)
        assertEquals(listOf("*1", "*2"), form.aliases)
        assertEquals(setOf(MAIN), form.accountIds)
    }

    @Test
    fun hugeSearchTextIsCut() {
        val model = InstitutionListViewModel(repository, SavedStateHandle())
        model.search("a".repeat(100_000))
        assertEquals(Limits.NAME * 2, model.query.length)
    }

    @Test
    fun noAliasFieldBeyondTheLimit() {
        assertTrue(canAddAlias(List(Limits.ALIASES - 1) { "$it" }))
        assertFalse(canAddAlias(List(Limits.ALIASES) { "$it" }))
    }

    @Test
    fun emptyListsSayWhetherThingsAreArchived() {
        val none = FinanceCatalog().addInstitution(BANK, "Example Bank", null)
        val archived = sample().setAccountArchived(MAIN, true).setAccountArchived(SAVINGS, true)
            .setCardArchived(DEBIT, true)
        assertEquals(R.string.institutions_accounts_empty, emptyAccountsText(none, BANK, readOnly = false))
        assertEquals(R.string.institutions_accounts_all_archived, emptyAccountsText(archived, BANK, readOnly = false))
        assertEquals(R.string.institutions_cards_empty, emptyCardsText(none, BANK, readOnly = false))
        assertEquals(R.string.institutions_cards_all_archived, emptyCardsText(archived, BANK, readOnly = false))
        assertEquals(R.string.institutions_no_accounts_to_link, noAccountToLinkText(none, BANK, readOnly = false))
        assertEquals(
            R.string.institutions_no_active_account_to_link,
            noAccountToLinkText(archived, BANK, readOnly = false),
        )
    }

    @Test
    fun emptyListsOfAReadOnlyCatalogCoverOnlyWhatCanBeRead() {
        val none = FinanceCatalog().addInstitution(BANK, "Example Bank", null)
        val archived = sample().setAccountArchived(MAIN, true).setAccountArchived(SAVINGS, true)
            .setCardArchived(DEBIT, true)
        assertEquals(R.string.institutions_accounts_none_readable, emptyAccountsText(none, BANK, readOnly = true))
        assertEquals(
            R.string.institutions_accounts_readable_archived,
            emptyAccountsText(archived, BANK, readOnly = true),
        )
        assertEquals(R.string.institutions_cards_none_readable, emptyCardsText(none, BANK, readOnly = true))
        assertEquals(R.string.institutions_cards_readable_archived, emptyCardsText(archived, BANK, readOnly = true))
        assertEquals(
            R.string.institutions_no_readable_account_to_link,
            noAccountToLinkText(none, BANK, readOnly = true),
        )
        assertEquals(
            R.string.institutions_no_readable_active_account_to_link,
            noAccountToLinkText(archived, BANK, readOnly = true),
        )
    }

    @Test
    fun emptyInstitutionListSaysWhyAndWhetherSomeCannotBeRead() {
        fun texts(readOnly: Boolean) = listOf(
            emptyInstitutionsText(none = true, searching = false, archived = false, readOnly),
            emptyInstitutionsText(none = false, searching = true, archived = true, readOnly),
            emptyInstitutionsText(none = false, searching = false, archived = true, readOnly),
            emptyInstitutionsText(none = false, searching = false, archived = false, readOnly),
        )
        val complete = listOf(
            R.string.institutions_empty,
            R.string.institutions_no_match,
            R.string.institutions_none_archived,
            R.string.institutions_all_archived,
        )
        val readable = listOf(
            R.string.institutions_none_readable,
            R.string.institutions_no_readable_match,
            R.string.institutions_none_readable_archived,
            R.string.institutions_readable_archived,
        )
        assertEquals(complete, texts(readOnly = false))
        assertEquals(readable, texts(readOnly = true))
    }

    @Test
    fun missingEntityOfAReadOnlyCatalogKeepsItsScreen() {
        val institution = InstitutionDetailViewModel(repository, FakeSettingsRepository(), SavedStateHandle(), BANK)
        val form = InstitutionFormViewModel(repository, SavedStateHandle(), BANK)
        val account = AccountFormViewModel(repository, SavedStateHandle(), AccountTarget.Existing(MAIN))
        val card = CardFormViewModel(repository, SavedStateHandle(), CardTarget.Existing(DEBIT))

        repository.stored = FinanceState.Ready(FinanceCatalog(), unreadable = 1)
        institution.retry()

        assertNull(institution.outcome)
        assertNull(form.outcome)
        assertNull(account.outcome)
        assertNull(card.outcome)

        repository.replace(FinanceCatalog())
        assertEquals(Outcome.CLOSED, institution.outcome)
        assertEquals(Outcome.CLOSED, form.outcome)
        assertEquals(Outcome.CLOSED, account.outcome)
        assertEquals(Outcome.CLOSED, card.outcome)
    }

    @Test
    fun listRowsCarryTheFirstLineOfTheNotes() {
        val catalog = FinanceCatalog().addInstitution(BANK, "Example Bank", "\n  Joint  \nsecond")
        assertEquals("Joint", institutionRows(catalog, "", false).single().note)
        assertNull(firstLine(null))
        assertEquals("Joint", firstLine("\u200B\n\uFEFF \nJoint"))
        assertNull(firstLine("\u200B"))
    }

    @Test
    fun accountsAreToldApartOnlyWhenTheyLookTheSame() {
        val alias = AccountId.random()
        val notes = AccountId.random()
        val catalog = sample()
            .addAccount(alias, BANK, AccountDetails("Twin", TOKENS, listOf("*1111", "*2"), "ignored"))
            .addAccount(notes, BANK, AccountDetails("Twin", TOKENS, notes = "Holiday\nmore"))
        fun hint(id: AccountId) = distinction(catalog.accounts.getValue(id), catalog)
        assertEquals(Distinction.Detail("*1111"), hint(alias))
        assertEquals(Distinction.Detail("Holiday"), hint(notes))
        assertNull(hint(MAIN))
    }

    @Test
    fun shownNotesStayExpandedAfterRestore() {
        val saved = SavedStateHandle()
        InstitutionDetailViewModel(repository, FakeSettingsRepository(), saved, BANK).expandNotes(true)
        val restored = InstitutionDetailViewModel(repository, FakeSettingsRepository(), saved.restored(), BANK)
        assertTrue(restored.notesExpanded)
    }
}
