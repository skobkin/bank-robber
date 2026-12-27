package skobkin.bankrobber.ui.finance.transactions

import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.transactions.RelationKind
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.storage.TransactionGoneException
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.institutions.Outcome
import skobkin.bankrobber.ui.stored as storedEvent

class TransactionDetailViewModelTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val repository = FakeTransactionRepository()
    private val events = FakeEventLookups()
    private val entry = transaction(review = Review.NEEDS_REVIEW)

    private fun model(): TransactionDetailViewModel =
        TransactionDetailViewModel(FakeFinanceRepository(), repository, events, entry.id)

    private val TransactionDetailViewModel.found get() = detail as TransactionDetail.Found

    @Test
    fun linkedNotificationsAreShownWithWhatBecameOfThem() {
        repository.add(entry)
        repository.events[entry.id] = setOf("a-gone", "b-found", "c-locked", "d-broken")
        events.lookups["b-found"] = EventLookup.Found(storedEvent(1))
        events.lookups["c-locked"] = EventLookup.Unavailable
        events.lookups["d-broken"] = EventLookup.Unreadable

        val evidence = model().found.evidence

        // Those that can be shown come first.
        assertEquals(listOf("b-found", "a-gone", "c-locked", "d-broken"), evidence.map { it.eventId })
        assertEquals(EventLookup.Missing, evidence[1].lookup)
        assertEquals(EventLookup.Unavailable, evidence[2].lookup)
    }

    @Test
    fun everyLinkCanBeRemovedWhateverBecameOfItsNotification() {
        repository.add(entry, revision = 4)
        repository.events[entry.id] = setOf("a-gone", "b-found", "d-broken", "e-kept")
        events.lookups["b-found"] = EventLookup.Found(storedEvent(1))
        events.lookups["d-broken"] = EventLookup.Unreadable
        val model = model()

        for (id in listOf("b-found", "a-gone", "d-broken")) model.unlink(id)

        assertEquals(listOf("unlink b-found", "unlink a-gone", "unlink d-broken"), repository.calls)
        assertEquals(listOf("e-kept"), model.found.evidence.map { it.eventId })
        // Links are a set: the transaction itself does not change.
        assertEquals(4, model.found.stored.revision)
        assertNull(model.error)
    }

    @Test
    fun aFailedUnlinkSaysSoAndKeepsTheLink() {
        repository.add(entry)
        repository.events[entry.id] = setOf("a-gone")
        repository.changeFailure = NotWritableException(RuntimeException())
        val model = model()

        model.unlink("a-gone")

        assertEquals(R.string.finance_failed_not_writable, model.error)
        assertEquals(listOf("a-gone"), model.found.evidence.map { it.eventId })
    }

    @Test
    fun aDoubleTapUnlinksOnce() {
        repository.add(entry)
        repository.events[entry.id] = setOf("a-gone", "b-gone")
        val model = model()
        val gate = CompletableDeferred<Unit>().also { repository.gate = it }

        model.unlink("a-gone")
        model.unlink("a-gone")
        model.unlink("b-gone")
        gate.complete(Unit)

        assertEquals(listOf("unlink a-gone"), repository.calls)
        assertEquals(listOf("b-gone"), model.found.evidence.map { it.eventId })
    }

    @Test
    fun relationsComeWithTheOtherTransaction() {
        val original = transaction()
        repository.add(entry, original)
        repository.relations[entry.id] = setOf(Relation(entry.id, original.id, RelationKind.FEE))

        val related = model().found.relations.single()

        assertEquals(original, related.other)
    }

    @Test
    fun relationsThatCannotBeReadAreCounted() {
        repository.add(entry)
        repository.unreadableRelations[entry.id] = 2

        val found = model().found

        assertEquals(2, found.unreadableRelations)
        assertEquals(emptyList<Related>(), found.relations)
    }

    @Test
    fun anActionCarriesTheShownRevision() {
        repository.add(entry, revision = 4)
        val model = model()

        model.approve(4)

        assertEquals(listOf("review APPROVED 4"), repository.calls)
        assertEquals(Review.APPROVED, model.found.stored.transaction.review)
        assertEquals(5, model.found.stored.revision)
        assertNull(model.error)
    }

    @Test
    fun aStaleActionReloadsSaysSoAndDoesNothingElse() {
        repository.add(entry, revision = 4)
        val model = model()

        model.ignore(3)

        assertEquals(R.string.transaction_changed, model.error)
        assertEquals(Review.NEEDS_REVIEW, model.found.stored.transaction.review)
        assertEquals(4, model.found.stored.revision)
        assertNull(model.outcome)
    }

    @Test
    fun anActionIsAcceptedOnceHoweverOftenItIsAskedFor() {
        repository.add(entry)
        val model = model()
        val gate = CompletableDeferred<Unit>().also { repository.gate = it }

        model.approve(1)
        model.approve(1)
        model.ignore(1)
        model.delete(1)
        assertTrue(model.busy)
        gate.complete(Unit)

        assertEquals(listOf("review APPROVED 1"), repository.calls)
        assertNull(model.error)
        assertEquals(false, model.busy)
    }

    @Test
    fun settlementIsSavedOnItsOwn() {
        repository.add(entry)
        val model = model()

        model.settle(1, Settlement.PENDING)

        assertEquals(Settlement.PENDING, model.found.stored.transaction.settlement)
    }

    @Test
    fun deletingClosesWithoutCallingTheEntryGone() {
        repository.add(entry)
        val model = model()

        model.delete(1)
        model.refresh()

        assertEquals(Outcome.CLOSED, model.outcome)
        assertTrue(model.detail is TransactionDetail.Found)
        assertTrue(repository.stored.isEmpty())
    }

    @Test
    fun anEntryDeletedElsewhereIsGoneAndClosesOnRequest() {
        repository.add(entry)
        val model = model()

        repository.stored.clear()
        repository.changed()

        assertEquals(TransactionDetail.Gone, model.detail)
        assertNull(model.outcome)
        model.close()
        assertEquals(Outcome.CLOSED, model.outcome)
    }

    @Test
    fun aLoadIsNotRepeatedForTheSignalOfItsOwnFailure() {
        repository.add(entry)
        repository.failingReads = 10

        val model = model()

        assertEquals(1, repository.finds)
        assertEquals(TransactionDetail.Failed, model.detail)
        repository.failingReads = 0
        repository.changed()
        assertEquals(entry, model.found.stored.transaction)
    }

    @Test
    fun anotherEntryThatIsGoneDoesNotCloseThisOne() {
        repository.add(entry)
        val model = model()
        repository.changeFailure = TransactionGoneException(TransactionId.random())

        model.approve(1)

        assertEquals(R.string.transaction_other_gone, model.error)
        assertEquals(entry, model.found.stored.transaction)
        assertNull(model.outcome)
    }

    @Test
    fun aFailedChangeSaysWhy() {
        repository.add(entry)
        val model = model()
        repository.gate = CompletableDeferred<Unit>().also { it.completeExceptionally(NotWritableException(RuntimeException())) }

        model.approve(1)

        assertEquals(R.string.finance_failed_not_writable, model.error)
    }

    @Test
    fun removingARelationLeavesBothEntries() {
        val original = transaction()
        repository.add(entry, original)
        val relation = Relation.of(entry.id, original.id, RelationKind.FEE)
        repository.relations[entry.id] = setOf(relation)
        repository.relations[original.id] = setOf(relation)
        val model = model()

        model.unrelate(relation)

        assertEquals(emptyList<Related>(), model.found.relations)
        assertEquals(2, repository.stored.size)
        assertNull(model.error)
    }

    @Test
    fun removingARelationWhoseOtherEntryIsGoneSaysSoAndStays() {
        val original = transaction()
        repository.add(entry)
        val model = model()

        model.unrelate(Relation.of(entry.id, original.id, RelationKind.FEE))

        assertEquals(R.string.transaction_other_gone, model.error)
        assertNull(model.outcome)
    }
}
