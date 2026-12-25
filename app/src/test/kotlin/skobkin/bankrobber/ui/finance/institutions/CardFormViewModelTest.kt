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
import skobkin.bankrobber.finance.EntityKind
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule

class CardFormViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val repository = FakeFinanceRepository(sample())
    private val saved = SavedStateHandle()

    private fun create(handle: SavedStateHandle = saved) =
        CardFormViewModel(repository, handle, CardTarget.New(BANK))

    private fun edit() = CardFormViewModel(repository, saved, CardTarget.Existing(DEBIT))

    private fun card(model: CardFormViewModel) = repository.catalog.cards.getValue(model.id)

    @Test
    fun createsWithNameAlone() {
        val model = create()
        model.setName("Virtual")
        model.save()
        assertNull(card(model).lastFour)
        assertTrue(card(model).accountIds.isEmpty())
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun longerInputForTheDigitsIsRefusedAndNotKept() {
        val model = create()
        model.setLastFour("12")
        for (input in listOf("4111111111111111", "4111 1111 1111 1111", "12345")) {
            model.setLastFour(input)
            assertTrue(model.lastFourRefused)
            assertEquals("12", model.form(repository.catalog).lastFour)
        }
        assertFalse(saved.keys().any { saved.get<Any>(it).toString().contains("4111") })
        model.setLastFour("0042")
        assertFalse(model.lastFourRefused)
        assertEquals("0042", model.form(repository.catalog).lastFour)
    }

    @Test
    fun onlySpaceAroundTheDigitsIsDropped() {
        for (input in listOf("0042\n", "\n0042", " 0042 ", "0042\u00a0")) {
            val model = create(SavedStateHandle())
            model.setLastFour(input)
            assertFalse(model.lastFourRefused)
            assertEquals("0042", model.form(repository.catalog).lastFour)
            // Joined, these would be digits that nobody entered.
            for (inside in listOf("41\n11", "4 11", "4111\n1111", "0042\n1234")) {
                model.setLastFour(inside)
                assertTrue(model.lastFourRefused)
                assertEquals("0042", model.form(repository.catalog).lastFour)
            }
        }
    }

    @Test
    fun tooFewDigitsAreRefusedAtTheirField() {
        val model = create()
        model.setName("Virtual")
        model.setLastFour("42")
        model.save()
        assertEquals(Violation.LastFourInvalid, model.violation)
        assertEquals(FormField.LAST_FOUR, fieldOf(model.violation!!))
        model.setLastFour("")
        assertNull(model.violation)
        model.save()
        assertNull(card(model).lastFour)
    }

    /** As the text field does after a refused input, for example when it loses the focus. */
    @Test
    fun reportingTheShownDigitsAgainIsNoEdit() {
        val model = create()
        model.setLastFour("42")
        model.setLastFour("4111111111111111")
        model.setLastFour("42")
        assertTrue(model.lastFourRefused)
        model.setLastFour("4")
        assertFalse(model.lastFourRefused)

        val stored = CardFormViewModel(repository, SavedStateHandle(), CardTarget.Existing(DEBIT))
        stored.setLastFour("4111111111111111")
        stored.setLastFour("0042")
        assertTrue(stored.lastFourRefused)
        assertFalse(stored.hasDraft())
    }

    @Test
    fun aRefusedSaveOfTheDigitsStaysReportedUntilTheyAreEdited() {
        val model = create()
        model.setName("Virtual")
        model.setLastFour("42")
        model.save()
        model.setLastFour("42")
        assertEquals(Violation.LastFourInvalid, model.violation)
        model.setLastFour("421")
        assertNull(model.violation)
    }

    /** The text field does not report the same input twice, so nothing would bring the message back. */
    @Test
    fun refusedDigitsStayReportedUnlessTheSaveRefusesTheFieldItself() {
        val model = create()
        model.setLastFour("42")
        model.setLastFour("4111111111111111")
        model.save()
        assertEquals(Violation.NameBlank, model.violation)
        assertTrue(model.lastFourRefused)
        model.setName("Virtual")
        model.save()
        assertEquals(Violation.LastFourInvalid, model.violation)
        assertFalse(model.lastFourRefused)
    }

    @Test
    fun secondSaveAndRestoreMakeOneCard() {
        val model = create()
        model.setName("Virtual")
        model.setLinked(SAVINGS, true)
        val gate = CompletableDeferred<Unit>()
        repository.gate = gate
        model.save()
        model.save()
        gate.complete(Unit)
        model.save()
        assertEquals(1, repository.updates)
        val restored = create(saved.restored())
        assertEquals(model.id, restored.id)
        assertEquals(setOf(SAVINGS), restored.form(repository.catalog).accountIds)
        restored.save()
        assertEquals(2, repository.catalog.cards.size)
    }

    @Test
    fun formRestoredAfterItsSaveHasNothingToDiscard() {
        val first = create()
        // Stored without the space and without the notes.
        first.setName("Virtual ")
        first.setNotes(" ")
        assertTrue(first.isDirty(repository.catalog))
        first.save()
        val restored = create(saved.restored())
        assertEquals("Virtual ", restored.form(repository.catalog).name)
        assertFalse(restored.isDirty(repository.catalog))
        restored.setLastFour("42")
        assertTrue(restored.isDirty(repository.catalog))
    }

    @Test
    fun failedSaveCanBeRepeated() {
        val model = create()
        model.setName("Virtual")
        repository.updateFailure = IllegalStateException()
        model.save()
        assertEquals(R.string.institutions_failed_save, model.error)
        repository.updateFailure = null
        model.save()
        assertEquals("Virtual", card(model).name)
    }

    @Test
    fun vanishedAccountIsShownAtTheListAndDropped() {
        val model = create()
        model.setName("Virtual")
        model.setLinked(MAIN, true)
        model.setLinked(SAVINGS, true)
        repository.replace(repository.catalog.deleteAccount(SAVINGS))
        model.save()
        assertEquals(FormField.ACCOUNTS, fieldOf(model.violation!!))
        assertNull(model.outcome)
        assertEquals(setOf(MAIN), model.form(repository.catalog).accountIds)
        model.save()
        assertEquals(setOf(MAIN), card(model).accountIds)
    }

    @Test
    fun accountArchivedInTheMeantimeStaysUncheckable() {
        val model = create()
        model.setName("Virtual")
        model.setLinked(SAVINGS, true)
        repository.replace(repository.catalog.setAccountArchived(SAVINGS, true))
        model.save()
        assertEquals(Violation.AccountArchived(SAVINGS), model.violation)
        assertTrue(model.offeredAccounts(repository.catalog).any { it.id == SAVINGS })
        model.setLinked(SAVINGS, false)
        assertNull(model.violation)
        model.save()
        assertTrue(card(model).accountIds.isEmpty())
    }

    @Test
    fun editingKeepsUntouchedDetailsAndArchivedLinks() {
        val model = edit()
        assertFalse(model.isDirty(repository.catalog))
        model.setName("Renamed")
        repository.replace(repository.catalog.setAccountArchived(MAIN, true).setCardArchived(DEBIT, true))
        model.save()
        val card = repository.catalog.cards.getValue(DEBIT)
        assertEquals("Renamed", card.name)
        assertEquals("0042", card.lastFour)
        assertEquals(setOf(MAIN), card.accountIds)
        assertTrue(card.archived)
    }

    @Test
    fun archivesRestoresAndDeletes() {
        val model = edit()
        model.setArchived(true)
        assertTrue(card(model).archived)
        model.setArchived(false)
        assertFalse(card(model).archived)
        model.askDelete(true)
        model.delete()
        assertFalse(DEBIT in repository.catalog.cards)
        assertEquals(2, repository.catalog.accounts.size)
        assertEquals(Outcome.CLOSED, model.outcome)
    }

    @Test
    fun closesWhenTheCardOrItsInstitutionIsGone() {
        val existing = edit()
        val new = create(SavedStateHandle())
        repository.replace(FinanceCatalog())
        assertEquals(Outcome.CLOSED, existing.outcome)
        assertEquals(Outcome.CLOSED, new.outcome)
    }

    @Test
    fun additionsHereAndElsewhereBothStay() {
        val model = editWithFour(setOf(MAIN))
        model.setLinked(SAVINGS, true)
        changeElsewhere(add = setOf(THIRD))
        model.save()
        assertLinks(setOf(MAIN, SAVINGS, THIRD))
    }

    @Test
    fun removalHereKeepsAnAdditionElsewhere() {
        val model = editWithFour(setOf(MAIN))
        model.setLinked(MAIN, false)
        changeElsewhere(add = setOf(THIRD))
        model.save()
        assertLinks(setOf(THIRD))
    }

    @Test
    fun additionHereDoesNotBringBackALinkRemovedElsewhere() {
        val model = editWithFour(setOf(MAIN))
        model.setLinked(SAVINGS, true)
        changeElsewhere(remove = setOf(MAIN))
        model.save()
        assertLinks(setOf(SAVINGS))
    }

    @Test
    fun mixedChangesOfBothSidesAreAllApplied() {
        val model = editWithFour(setOf(MAIN, SAVINGS))
        tickMixed(model)
        changeMixedElsewhere()
        assertEquals(setOf(THIRD, FOURTH), model.form(repository.catalog).accountIds)
        model.save()
        assertLinks(setOf(THIRD, FOURTH))
    }

    @Test
    fun theSameChangeOnBothSidesSavesCleanly() {
        val model = editWithFour(setOf(MAIN))
        model.setLinked(SAVINGS, true)
        model.setLinked(MAIN, false)
        changeElsewhere(add = setOf(SAVINGS), remove = setOf(MAIN))
        assertFalse(model.isDirty(repository.catalog))
        model.save()
        assertNull(model.violation)
        assertEquals(Outcome.SAVED, model.outcome)
        assertLinks(setOf(SAVINGS))
    }

    @Test
    fun restoredDraftIsAppliedToALaterChange() {
        tickMixed(editWithFour(setOf(MAIN, SAVINGS)))
        val restored = CardFormViewModel(repository, saved.restored(), CardTarget.Existing(DEBIT))
        changeMixedElsewhere()
        restored.save()
        assertLinks(setOf(THIRD, FOURTH))
    }

    @Test
    fun restoredDraftIsAppliedToAnEarlierChange() {
        tickMixed(editWithFour(setOf(MAIN, SAVINGS)))
        val handle = saved.restored()
        changeMixedElsewhere()
        CardFormViewModel(repository, handle, CardTarget.Existing(DEBIT)).save()
        assertLinks(setOf(THIRD, FOURTH))
    }

    @Test
    fun changeArrivingWhileTheSaveWaitsIsKept() {
        val model = editWithFour(setOf(MAIN, SAVINGS))
        tickMixed(model)
        val gate = CompletableDeferred<Unit>()
        repository.gate = gate
        model.save()
        changeMixedElsewhere()
        gate.complete(Unit)
        assertEquals(Outcome.SAVED, model.outcome)
        assertLinks(setOf(THIRD, FOURTH))
    }

    @Test
    fun tickingAndClearingAgainLeavesNoDraft() {
        val model = editWithFour(setOf(MAIN))
        model.setLinked(SAVINGS, true)
        model.setLinked(SAVINGS, false)
        model.setLinked(MAIN, false)
        model.setLinked(MAIN, true)
        assertFalse(model.hasDraft())
        assertFalse(model.isDirty(repository.catalog))
        changeElsewhere(add = setOf(SAVINGS), remove = setOf(MAIN))
        model.save()
        assertLinks(setOf(SAVINGS))
    }

    @Test
    fun tickedAccountDeletedElsewhereIsDroppedAndTheRestKept() {
        val model = editWithFour(setOf(MAIN, SAVINGS))
        tickMixed(model)
        repository.replace(repository.catalog.deleteAccount(THIRD))
        model.setLinked(FOURTH, true)
        changeElsewhere(remove = setOf(SAVINGS))
        model.save()
        assertEquals(Violation.NotFound(EntityKind.ACCOUNT), model.violation)
        assertEquals(FormField.ACCOUNTS, fieldOf(model.violation!!))
        assertEquals(setOf(FOURTH), model.form(repository.catalog).accountIds)
        model.save()
        assertLinks(setOf(FOURTH))
    }

    @Test
    fun tickedAccountLinkedAndArchivedElsewhereSaves() {
        val model = editWithFour(setOf(MAIN))
        model.setLinked(SAVINGS, true)
        changeElsewhere(add = setOf(SAVINGS))
        repository.replace(repository.catalog.setAccountArchived(SAVINGS, true))
        model.save()
        assertNull(model.violation)
        assertEquals(Outcome.SAVED, model.outcome)
        assertLinks(setOf(MAIN, SAVINGS))
    }

    /** The form of the card with [linked], in a catalog of four accounts. */
    private fun editWithFour(linked: Set<AccountId>): CardFormViewModel {
        repository.replace(
            sample()
                .addAccount(THIRD, BANK, AccountDetails("Third", TOKENS))
                .addAccount(FOURTH, BANK, AccountDetails("Fourth", TOKENS)),
        )
        changeElsewhere(add = linked)
        return edit()
    }

    private fun changeElsewhere(add: Set<AccountId> = emptySet(), remove: Set<AccountId> = emptySet()) {
        val card = repository.catalog.cards.getValue(DEBIT)
        val details = CardDetails(card.name, card.lastFour, card.accountIds - remove + add)
        repository.replace(repository.catalog.editCard(DEBIT, details))
    }

    private fun tickMixed(model: CardFormViewModel) {
        model.setLinked(THIRD, true)
        model.setLinked(MAIN, false)
    }

    private fun changeMixedElsewhere() = changeElsewhere(add = setOf(FOURTH), remove = setOf(SAVINGS))

    private fun assertLinks(expected: Set<AccountId>) =
        assertEquals(expected, repository.catalog.cards.getValue(DEBIT).accountIds)

    private companion object {
        val THIRD = AccountId.random()
        val FOURTH = AccountId.random()
    }
}
