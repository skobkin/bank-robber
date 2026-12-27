package skobkin.bankrobber.ui.finance.transactions

import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.finance.transactions.Occurrence
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.noon
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.institutions.Outcome

class MergePickViewModelTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val repository = FakeTransactionRepository()
    private val expense = transaction(review = Review.APPROVED)

    private fun model() = MergePickViewModel(FakeFinanceRepository(), repository, expense.id)

    private fun at(minutes: Long) = Occurrence(noon.at + minutes * 60_000, noon.offsetSeconds, noon.zone)

    private fun income(minutes: Long?, review: Review = Review.NEEDS_REVIEW) =
        transaction(TransactionType.INCOME, occurrence = minutes?.let(::at), review = review)

    @Test
    fun onlyTheOtherTypeThatIsNotIgnoredIsOfferedTheNearestFirst() {
        val undated = income(null)
        val before = income(-10)
        val after = income(10)
        val near = income(1, Review.DRAFT)
        val far = income(-60 * 24 * 30)
        repository.add(
            expense,
            undated,
            before,
            after,
            near,
            far,
            income(0, Review.IGNORED),
            transaction(occurrence = at(0)),
            transaction(TransactionType.TRANSFER),
            transaction(null),
        )
        repository.perPage = 3

        val candidates = model().candidates!!

        // Of two equally near the newer one is first.
        assertEquals(listOf(near, after, before, far, undated), candidates.entries)
        assertEquals(4, candidates.leftOut)
        assertFalse(candidates.loading)
    }

    @Test
    fun theNearestDaysAreShownFirstAndDoNotMoveWhileTheRestIsRead() {
        val near = income(-60)
        val nearer = income(1)
        val later = income(60 * 24 * 40)
        val earlier = income(-60 * 24 * 10)
        repository.add(expense, near, nearer, later, earlier, income(null), transaction(TransactionType.TRANSFER))
        repository.perPage = 2
        val rest = CompletableDeferred<Unit>()
        repository.onPage = { if (it.days == null) rest.await() }

        val model = model()

        assertEquals(listOf(nearer, near), model.candidates!!.entries)
        assertTrue(model.candidates!!.loading)
        rest.complete(Unit)

        val candidates = model.candidates!!
        assertEquals(listOf(nearer, near, earlier, later), candidates.entries.take(4))
        assertEquals(5, candidates.entries.size)
        assertEquals(1, candidates.leftOut)
        assertFalse(candidates.loading)
    }

    @Test
    fun anIncomeIsOfferedExpenses() {
        val income = income(0)
        repository.add(income, expense)

        val candidates = MergePickViewModel(FakeFinanceRepository(), repository, income.id).candidates!!

        assertEquals(listOf(expense), candidates.entries)
        assertEquals(0, candidates.leftOut)
    }

    @Test
    fun theListFollowsChanges() {
        repository.add(expense)
        val model = model()
        assertTrue(model.candidates!!.entries.isEmpty())

        repository.add(income(0))

        assertEquals(1, model.candidates!!.entries.size)
    }

    @Test
    fun itClosesWhenTheEntryIsGone() {
        repository.add(expense)
        val model = model()
        assertNull(model.outcome)

        repository.stored.clear()
        repository.changed()

        assertEquals(Outcome.CLOSED, model.outcome)
    }

    @Test
    fun aSecondRetryWaitsForTheFirstAndReadsNothingAgain() {
        repository.add(expense, income(1), income(60 * 24 * 40))
        repository.failure = IllegalStateException()
        val model = model()
        assertTrue(model.failed)
        repository.failure = null
        val rest = CompletableDeferred<Unit>()
        repository.onPage = { if (it.days == null) rest.await() }

        model.refresh()
        val read = repository.pages
        model.refresh()
        assertEquals(read, repository.pages)
        rest.complete(Unit)

        assertEquals(read, repository.pages)
        assertFalse(model.failed)
        assertFalse(model.candidates!!.loading)
        assertEquals(2, model.candidates!!.entries.size)
    }

    @Test
    fun aFailedLoadCanBeRetried() {
        repository.add(expense, income(0))
        repository.failure = IllegalStateException()
        val model = model()
        assertTrue(model.failed)

        repository.failure = null
        model.refresh()

        assertFalse(model.failed)
        assertEquals(1, model.candidates!!.entries.size)
    }

    @Test
    fun aRetryIsShownAsLoading() {
        repository.add(expense, income(0))
        val model = model()
        repository.failure = IllegalStateException()
        repository.changed()
        assertTrue(model.failed)
        repository.failure = null
        val page = CompletableDeferred<Unit>()
        repository.onPage = { page.await() }

        model.refresh()

        assertFalse(model.failed)
        assertTrue(model.candidates!!.loading)
        page.complete(Unit)
        assertFalse(model.candidates!!.loading)
    }

    @Test
    fun aRetryAfterAFailedOneKeepsTheCompleteListUntilAllIsRead() {
        repository.add(expense, income(1), income(60 * 24 * 40))
        val model = model()
        repository.failure = IllegalStateException()
        repository.changed()
        model.refresh()
        assertTrue(model.failed)
        repository.failure = null
        val rest = CompletableDeferred<Unit>()
        repository.onPage = { if (it.days == null) rest.await() }

        model.refresh()

        assertEquals(2, model.candidates!!.entries.size)
        rest.complete(Unit)
        assertEquals(2, model.candidates!!.entries.size)
    }
}
