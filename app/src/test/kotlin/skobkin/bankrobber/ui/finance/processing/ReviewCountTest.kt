package skobkin.bankrobber.ui.finance.processing

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.transactions.FakeTransactionRepository

class ReviewCountTest {
    private val finance = FakeFinanceRepository()
    private val transactions = FakeTransactionRepository()
    private val processing = FakeProcessingRepository()

    private suspend fun count(exists: Boolean = true) =
        toReview({ exists }, finance, transactions, processing, Dispatchers.Unconfined).first()

    @Test
    fun `it counts each item once and each transaction that needs review`() = runTest {
        transactions.add(transaction(review = Review.NEEDS_REVIEW), transaction(review = Review.DRAFT))
        processing.put("a", DecisionState.TASK)
        processing.put("b", DecisionState.TASK, Decision(related = listOf("a")))
        processing.put("c", DecisionState.UNCERTAIN)
        processing.put("d", DecisionState.PROBLEM)
        processing.put("e", DecisionState.UNMATCHED)
        processing.put("f", DecisionState.DONE)

        assertEquals(2, count())
    }

    @Test
    fun `without finance data nothing is opened`() = runTest {
        assertEquals(0, count(exists = false))
        assertEquals(FinanceState.Loading, finance.state.value)
    }

    @Test
    fun `what cannot be counted is not said to be nothing`() = runTest {
        transactions.countsFailure = IllegalStateException()

        assertEquals(null, count())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `it counts again after every change`() = runTest(UnconfinedTestDispatcher()) {
        val counts = async {
            toReview({ true }, finance, transactions, processing, Dispatchers.Unconfined).take(2).toList()
        }

        processing.put("a", DecisionState.TASK)
        transactions.changed()

        assertEquals(listOf(0, 1), counts.await())
    }
}
