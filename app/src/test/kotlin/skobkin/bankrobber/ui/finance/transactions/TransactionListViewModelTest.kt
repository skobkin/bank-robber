package skobkin.bankrobber.ui.finance.transactions

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.finance.transactions.Occurrence
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.TransactionLimits
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.storage.TransactionQuery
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

    /** A reload after a change that fails once. */
    private fun failReload() {
        repository.failure = IllegalStateException()
        repository.changed()
        repository.failure = null
    }

    @Test
    fun aRetryIsShownAsLoadingAndKeepsWhatIsListed() {
        repository.add(entry(1), entry(2), entry(3))
        val model = model()
        failReload()
        assertTrue(model.failed)
        val page = CompletableDeferred<Unit>()
        repository.onPage = { page.await() }

        model.refresh()

        assertFalse(model.failed)
        assertTrue(model.shown!!.loading)
        assertEquals(3, model.shown!!.entries.size)
        page.complete(Unit)
        assertFalse(model.shown!!.loading)
    }

    @Test
    fun furtherTapsOnRetryReadNothingAgain() {
        repository.add(entry(1), entry(2), entry(3))
        val model = model()
        failReload()
        val page = CompletableDeferred<Unit>()
        repository.onPage = { page.await() }
        val read = repository.pages

        repeat(4) { model.refresh() }
        page.complete(Unit)

        assertEquals(read + 1, repository.pages)
    }

    @Test
    fun aRetryThatFailsAgainSaysSoAndStopsLoading() {
        repository.add(*(1..PAGE + 3).map(::entry).toTypedArray())
        val model = model()
        failReload()
        val page = CompletableDeferred<Unit>()
        repository.onPage = {
            page.await()
            error("The record cannot be read")
        }

        model.refresh()
        assertTrue(model.shown!!.loading)
        page.complete(Unit)

        assertTrue(model.failed)
        assertFalse(model.shown!!.loading)
        assertEquals(PAGE, model.shown!!.entries.size)
    }

    @Test
    fun askingForMoreBehindAFailingReloadDoesNotHideTheFailure() {
        repository.add(*(1..PAGE + 3).map(::entry).toTypedArray())
        val model = model()
        val reload = CompletableDeferred<Unit>()
        repository.onPage = {
            repository.onPage = {}
            reload.await()
            error("The record cannot be read")
        }
        repository.changed()
        val read = repository.pages

        // The list still shows what it had, so the screen asks for more while the reload runs.
        model.loadMore()
        reload.complete(Unit)

        assertTrue(model.failed)
        assertEquals(read, repository.pages)
        assertEquals(PAGE, model.shown!!.entries.size)
    }

    private fun merchant(number: Int, name: String, review: Review = Review.DRAFT) =
        entry(number, review).copy(merchant = name)

    private fun TransactionListViewModel.type(text: String) = search(search.copy(text = text))

    @Test
    fun aSearchRunsOnceTypingPausesAndOnlyForTheLastInput() = runTest {
        repository.add(merchant(1, "Bakery"), merchant(2, "Baker Street"), merchant(3, "Cinema"))
        val model = model()
        repository.queries.clear()

        model.type("b")
        advanceTimeBy(SEARCH_PAUSE - 1)
        model.type("bakery")
        advanceTimeBy(SEARCH_PAUSE - 1)
        // Nothing has run, and what was found before is not passed off as the result.
        assertEquals(emptyList<String>(), repository.queries.map { it.text })
        assertNull(model.shown)

        advanceTimeBy(2)

        assertEquals(listOf("bakery"), repository.queries.map { it.text })
        assertEquals(1, model.shown!!.entries.size)
        assertFalse(model.shown!!.loading)
    }

    @Test
    fun aPastedTextIsSearchedForAsItIsShown() = runTest {
        repository.add(merchant(1, "Coffee House Main street"), merchant(2, "Cinema"))
        val model = model()

        model.type("Coffee House\nMain street\n")
        advanceTimeBy(SEARCH_PAUSE + 1)

        assertEquals("Coffee House Main street", model.search.text)
        assertEquals(1, model.shown!!.entries.size)

        // One that is too large for saved state is cut.
        model.type("a".repeat(500_000))
        assertEquals(2 * TransactionLimits.DESCRIPTION, ListSearch.restore(saved).text.length)
    }

    @Test
    fun aNewerInputCancelsTheSearchThatIsRunning() = runTest {
        repository.add(merchant(1, "Bakery"), merchant(2, "Cinema"), merchant(3, "Cinema"), merchant(4, "Bakery"))
        val model = model()
        val slow = CompletableDeferred<Unit>()
        repository.onPage = { if (it.text == "bakery") slow.await() }
        repository.perPage = 1
        model.type("bakery")
        advanceTimeBy(SEARCH_PAUSE + 1)
        assertTrue(model.shown!!.loading)

        model.type("cinema")
        advanceTimeBy(SEARCH_PAUSE + 1)
        slow.complete(Unit)
        runCurrent()

        assertEquals("cinema", model.shown!!.query.text)
        assertEquals(2, model.shown!!.entries.size)
        // Its step ran to the end, as a real one does, and no further one followed.
        assertEquals(1, repository.queries.count { it.text == "bakery" })
        assertFalse(model.failed)
    }

    @Test
    fun aSearchThatFailsAfterItWasReplacedSaysNothingAboutTheNewerOne() = runTest {
        repository.add(merchant(1, "Bakery"), merchant(2, "Cinema"))
        val model = model()
        val slow = CompletableDeferred<Unit>()
        repository.onPage = {
            if (it.text == "bakery") {
                slow.await()
                // With a signal of its own, which is no news for the newer search either.
                repository.changed()
                error("The record cannot be read")
            }
        }
        model.type("bakery")
        advanceTimeBy(SEARCH_PAUSE + 1)

        model.type("cinema")
        slow.complete(Unit)
        runCurrent()

        assertFalse(model.failed)
        advanceTimeBy(SEARCH_PAUSE + 1)
        assertEquals(1, model.shown!!.entries.size)
        assertFalse(model.failed)
        assertEquals(1, repository.queries.count { it.text == "cinema" })
    }

    /** A chip has no pause, so the newer load is held open to see what is shown meanwhile. */
    @Test
    fun aNextPageThatFailsAfterTheChipWasLeftSaysNothingAboutTheNewChip() {
        repository.add(*(1..PAGE + 3).map(::entry).toTypedArray(), entry(0, Review.APPROVED))
        val model = model()
        val (old, new) = CompletableDeferred<Unit>() to CompletableDeferred<Unit>()
        repository.onPage = { if (it.review == Review.APPROVED) new.await() else old.await() }
        model.loadMore()

        model.select(ListFilter.APPROVED)
        old.completeExceptionally(IllegalStateException())

        assertFalse(model.failed)
        assertTrue(model.shown!!.loading)
        new.complete(Unit)
        assertEquals(1, model.shown!!.entries.size)
        assertFalse(model.failed)
    }

    @Test
    fun whatIsFoundIsShownWhileTheSearchGoesOn() = runTest {
        repository.add(merchant(3, "Cinema"), merchant(2, "Bakery"), merchant(1, "Cinema"))
        val model = model()
        repository.perPage = 1
        val second = CompletableDeferred<Unit>()
        var pages = 0
        repository.onPage = { if (it.text == "cinema" && ++pages == 2) second.await() }

        model.type("cinema")
        advanceTimeBy(SEARCH_PAUSE + 1)

        assertEquals(1, model.shown!!.entries.size)
        assertTrue(model.shown!!.loading)
        second.complete(Unit)
        runCurrent()
        assertEquals(2, model.shown!!.entries.size)
        assertFalse(model.shown!!.loading)
        assertNull(model.shown!!.next)
    }

    @Test
    fun whatArrivesDuringASearchIsNeitherLostNorListedTwice() = runTest {
        repository.add(merchant(3, "Cinema"), merchant(1, "Cinema"))
        val model = model()
        repository.perPage = 1
        val second = CompletableDeferred<Unit>()
        var pages = 0
        repository.onPage = { if (it.text == "cinema" && ++pages == 2) second.await() }
        model.type("cinema")
        advanceTimeBy(SEARCH_PAUSE + 1)

        // Above where the scan is by now.
        repository.add(merchant(4, "Cinema"))
        repository.add(merchant(2, "Cinema"))
        second.complete(Unit)
        runCurrent()

        assertEquals(4, model.ids.size)
        assertEquals(model.ids.distinct(), model.ids)
    }

    @Test
    fun theSearchCombinesWithTheChipAndSurvivesRecreation() {
        repository.add(
            merchant(1, "Bakery", Review.APPROVED).copy(settlement = Settlement.SETTLED),
            merchant(2, "Bakery"),
            merchant(3, "Cinema", Review.APPROVED).copy(settlement = Settlement.SETTLED),
        )
        val model = model()
        model.select(ListFilter.APPROVED)
        model.search(ListSearch(settlement = Settlement.SETTLED, type = TransactionType.EXPENSE))
        assertEquals(2, model.shown!!.entries.size)
        model.search(model.search.copy(from = 0, to = 100_000))
        assertEquals(2, model.shown!!.entries.size)
        assertEquals(
            TransactionQuery(
                review = Review.APPROVED,
                days = 0L..100_000L,
                type = TransactionType.EXPENSE,
                settlement = Settlement.SETTLED,
            ),
            model.shown!!.query,
        )
        // The counts stay those of everything.
        assertEquals(1, model.shown!!.counts[Review.DRAFT])

        val again = model()

        assertEquals(model.search, again.search)
        assertEquals(ListFilter.APPROVED, again.filter)
        assertEquals(2, again.shown!!.entries.size)
    }

    @Test
    fun aNewChipDoesNotWaitForTheRunningSearch() {
        repository.add(entry(1), entry(2, Review.APPROVED), entry(3))
        val model = model()
        repository.perPage = 1
        val slow = CompletableDeferred<Unit>()
        repository.onPage = { if (it.review == Review.DRAFT) slow.await() }
        model.select(ListFilter.DRAFTS)

        model.select(ListFilter.APPROVED)
        slow.complete(Unit)

        assertEquals(1, model.shown!!.entries.size)
        assertEquals(Review.APPROVED, model.shown!!.query.review)
        assertEquals(1, repository.queries.count { it.review == Review.DRAFT })
    }

    @Test
    fun rowsThatCannotBeSearchedAreCounted() = runTest {
        repository.add(merchant(2, "Cinema"), merchant(1, "Cinema"))
        val model = model()
        repository.perPage = 1
        repository.skippedPerPage = 2

        model.type("cinema")
        advanceTimeBy(SEARCH_PAUSE + 1)

        assertEquals(4, model.shown!!.skipped)
    }
}
