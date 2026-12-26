package skobkin.bankrobber.ui.finance.transactions

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.finance.transactions.Occurrence
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule

class TransactionListViewModelTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val repository = FakeTransactionRepository()
    private val saved = SavedStateHandle()

    private fun model() = TransactionListViewModel(FakeFinanceRepository(), repository, saved)

    /** The later [number], the further up. */
    private fun entry(number: Int, review: Review = Review.DRAFT) = transaction(
        review = review,
        occurrence = Occurrence(1_780_000_000_000 + number * 1000L, 0, null),
    )

    private val TransactionListViewModel.ids get() = list!!.entries.map { it.id }

    @Test
    fun startsWithWhatNeedsReview() {
        repository.add(entry(1, Review.NEEDS_REVIEW), entry(2))

        val model = model()

        assertEquals(ListFilter.NEEDS_REVIEW, model.filter)
        assertEquals(1, model.list!!.entries.size)
        assertEquals(1, model.list!!.counts[Review.NEEDS_REVIEW])
        assertEquals(1, model.list!!.counts[Review.DRAFT])
    }

    @Test
    fun startsWithEverythingWhenNothingNeedsReview() {
        repository.add(entry(1), entry(2, Review.APPROVED))

        val model = model()

        assertEquals(ListFilter.ALL, model.filter)
        assertEquals(2, model.list!!.entries.size)
    }

    @Test
    fun theChosenChipSurvivesRecreationAndStaysWhenSomethingArrives() {
        model().select(ListFilter.DRAFTS)

        repository.add(entry(1, Review.NEEDS_REVIEW), entry(2))

        val model = model()
        assertEquals(ListFilter.DRAFTS, model.filter)
        assertEquals(1, model.list!!.entries.size)
    }

    @Test
    fun theFirstLoadIsFilledUpFromShortPages() {
        val entries = (1..5).map(::entry)
        repository.add(*entries.toTypedArray())
        repository.perPage = 2
        val model = model()

        // The first load fills up to a page of the screen.
        assertEquals(entries.reversed().map { it.id.value }, model.ids)
        assertNull(model.list!!.next)
    }

    @Test
    fun loadingMoreAppendsAndNeverRepeatsAnEntry() {
        val entries = (1..PAGE + 3).map(::entry)
        repository.add(*entries.toTypedArray())
        val model = model()
        assertEquals(PAGE, model.ids.size)
        // The topmost moves to the end, where the next page starts, without a change being signalled.
        val top = repository.stored.indexOfFirst { it.transaction.id == entries.last().id }
        repository.stored[top] = repository.stored[top].copy(
            transaction = entries.last().copy(occurrence = Occurrence(1, 0, null)),
        )

        model.loadMore()

        assertEquals(PAGE + 3, model.ids.size)
        assertEquals(model.ids.distinct(), model.ids)
        assertNull(model.list!!.next)
    }

    @Test
    fun emptyPagesBeforeTheEndAreSkipped() {
        repository.add(entry(1))
        repository.emptyPages = 1

        val model = model()

        assertEquals(1, model.ids.size)
    }

    @Test
    fun aChangeReloadsAsFarAsWasShown() {
        val entries = (1..PAGE + 10).map(::entry)
        repository.add(*entries.toTypedArray())
        val model = model()
        model.loadMore()
        assertEquals(PAGE + 10, model.ids.size)

        repository.stored.removeAll { it.transaction.id == entries.first().id }
        repository.changed()

        assertEquals(PAGE + 9, model.ids.size)
        assertFalse(entries.first().id.value in model.ids)
    }

    @Test
    fun aLoadIsNotRepeatedForTheSignalOfItsOwnFailure() {
        repository.add(entry(1))
        repository.failingReads = 10

        val model = model()

        assertEquals(1, repository.pages)
        assertTrue(model.failed)
        repository.failingReads = 0
        repository.changed()
        assertFalse(model.failed)
        assertEquals(1, model.ids.size)
    }

    @Test
    fun loadingMoreThatFailsIsNotRepeatedByItself() {
        repository.add(*(1..PAGE + 3).map(::entry).toTypedArray())
        val model = model()
        val before = repository.pages
        repository.failingReads = 10

        model.loadMore()

        assertEquals(before + 1, repository.pages)
        assertTrue(model.failed)
    }

    @Test
    fun aFirstLoadThatCannotEvenCountSaysSoAndCanBeRetried() {
        repository.add(entry(1, Review.NEEDS_REVIEW))
        repository.countsFailure = IllegalStateException()
        val model = model()
        assertTrue(model.failed)

        repository.countsFailure = null
        model.refresh()

        assertFalse(model.failed)
        assertEquals(ListFilter.NEEDS_REVIEW, model.filter)
        assertEquals(1, model.shown!!.entries.size)
    }

    @Test
    fun aChipWhoseLoadCannotCountSaysSoAndCanBeRetried() {
        repository.add(entry(1), entry(2, Review.APPROVED))
        val model = model()
        repository.countsFailure = IllegalStateException()

        model.select(ListFilter.DRAFTS)

        assertTrue(model.failed)
        assertNull(model.shown)
        repository.countsFailure = null
        model.refresh()
        assertFalse(model.failed)
        assertEquals(1, model.shown!!.entries.size)
    }

    @Test
    fun aFailedLoadSaysSoAndCanBeRetried() {
        repository.add(entry(1))
        repository.failure = IllegalStateException()
        val model = model()
        assertTrue(model.failed)

        repository.failure = null
        model.refresh()

        assertFalse(model.failed)
        assertEquals(1, model.ids.size)
    }
}
