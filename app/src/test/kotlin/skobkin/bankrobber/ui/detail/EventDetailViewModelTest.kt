package skobkin.bankrobber.ui.detail

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.storage.ReadOnlyCatalogException
import skobkin.bankrobber.storage.StorageProblem
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.storage.TransactionGoneException
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.transactions.FakeEventLookups
import skobkin.bankrobber.ui.finance.transactions.FakeTransactionRepository

class EventDetailViewModelTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val finance = FakeFinanceRepository()
    private val transactions = FakeTransactionRepository()
    private val events = FakeEventLookups()

    private var draftsDropped = 0

    private fun model(eventId: String = "shown", repository: TransactionRepository = transactions) =
        EventDetailViewModel(eventId, events, finance, repository) { draftsDropped++ }

    /** Holds back the links of an event, which [FakeTransactionRepository] cannot. */
    private class HeldLinks(private val fake: FakeTransactionRepository) : TransactionRepository by fake {
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun ofEvent(eventId: String): List<TransactionEntry> {
            gate?.await()
            return fake.ofEvent(eventId)
        }
    }

    @Test
    fun theFinanceStorageIsOpenedForTheCount() {
        transactions.eventLinks["shown"] = 2
        transactions.eventLinks["other"] = 7

        val model = model()

        assertTrue(finance.state.value is FinanceState.Ready)
        assertEquals(2, model.linkedTransactions)
    }

    @Test
    fun theCountIsUnknownUntilItArrivesAndFollowsChanges() {
        transactions.eventLinks["shown"] = 1
        val gate = CompletableDeferred<Unit>().also { transactions.countGate = it }
        val model = model()
        assertNull(model.linkedTransactions)

        gate.complete(Unit)
        assertEquals(1, model.linkedTransactions)

        transactions.eventLinks["shown"] = 0
        transactions.changed()
        assertEquals(0, model.linkedTransactions)
    }

    @Test
    fun aCountThatTakesTooLongStaysUnknown() = runTest {
        transactions.eventLinks["shown"] = 1
        val gate = CompletableDeferred<Unit>().also { transactions.countGate = it }
        val model = model()

        advanceTimeBy(1_500)
        gate.complete(Unit)

        assertNull(model.linkedTransactions)
    }

    @Test
    fun deletingDoesNotWaitForACountThatNeverComes() {
        transactions.countGate = CompletableDeferred()
        val model = model()

        model.delete()

        assertEquals(listOf("shown"), events.deleted)
        assertEquals(1, draftsDropped)
        assertTrue(model.deleted)
        assertNull(model.linkedTransactions)
    }

    @Test
    fun linkedTransactionsAreListedAndFollowChanges() {
        val model = model()
        assertEquals(emptyList<TransactionEntry>(), model.links)

        val entry = transaction()
        transactions.events[entry.id] = setOf("shown")
        transactions.add(entry)

        assertEquals(listOf(entry), model.links?.map { (it as TransactionEntry.Readable).stored.transaction })
    }

    @Test
    fun aFailedLoadOfTheLinksSaysSo() {
        transactions.failure = IllegalStateException()

        val model = model()

        assertNull(model.links)
        assertTrue(model.linksFailed)
    }

    @Test
    fun unlinkingKeepsBothAndRunsOnce() {
        val entry = transaction()
        transactions.events[entry.id] = setOf("shown")
        transactions.add(entry)
        val model = model()
        val gate = CompletableDeferred<Unit>().also { transactions.gate = it }

        model.unlink(entry.id.value)
        model.unlink(entry.id.value)
        gate.complete(Unit)

        assertEquals(listOf("unlink shown"), transactions.calls)
        assertEquals(emptyList<TransactionEntry>(), model.links)
        assertEquals(1, transactions.stored.size)
        assertTrue(events.deleted.isEmpty())
    }

    @Test
    fun aRefusedUnlinkSaysWhy() {
        val entry = transaction()
        transactions.events[entry.id] = setOf("shown")
        transactions.add(entry)
        val model = model()
        val failures = listOf(
            TransactionGoneException(entry.id) to R.string.transaction_gone,
            NotWritableException(RuntimeException()) to R.string.finance_failed_not_writable,
            ReadOnlyCatalogException() to R.string.finance_failed_read_only,
            IllegalStateException() to R.string.transaction_failed_change,
        )

        for ((failure, message) in failures) {
            transactions.changeFailure = failure
            model.unlink(entry.id.value)
            assertEquals(message, model.error)
        }
    }

    @Test
    fun anUnavailableStorageIsOpenedAgainOnRequest() {
        finance.stored = FinanceState.Unavailable(StorageProblem.DATABASE_UNAVAILABLE)
        transactions.failure = IllegalStateException()
        val model = model()
        assertTrue(model.linksFailed)

        finance.stored = FinanceState.Ready(FinanceCatalog())
        transactions.failure = null
        model.retryFinance()

        assertEquals(1, finance.retries)
        assertFalse(model.linksFailed)
        assertEquals(emptyList<TransactionEntry>(), model.links)
        assertNull(model.error)
    }

    @Test
    fun aRetryThatDoesNotHelpSaysSoAndRunsOnce() {
        finance.stored = FinanceState.Unavailable(StorageProblem.KEY_LOST)
        transactions.failure = IllegalStateException()
        val model = model()
        val gate = CompletableDeferred<Unit>().also { finance.gate = it }

        model.retryFinance()
        model.retryFinance()
        assertTrue(model.retrying)
        gate.complete(Unit)

        assertEquals(1, finance.retries)
        assertFalse(model.retrying)
        assertEquals(R.string.finance_failed_retry, model.error)
    }

    @Test
    fun aRetryThatEndsInAReadOnlyCatalogSaysSoAndHasTheLinks() {
        val entry = transaction()
        transactions.events[entry.id] = setOf("shown")
        transactions.add(entry)
        finance.stored = FinanceState.Unavailable(StorageProblem.DATABASE_UNAVAILABLE)
        transactions.failure = IllegalStateException()
        val model = model()

        finance.stored = FinanceState.Ready(FinanceCatalog(), unreadable = 1)
        transactions.failure = null
        model.retryFinance()

        assertEquals(R.string.finance_failed_retry, model.error)
        assertEquals(listOf(entry), model.links?.map { (it as TransactionEntry.Readable).stored.transaction })
    }

    @Test
    fun linksReadAgainOnRequestAreNotShownAsFailedMeanwhile() {
        val held = HeldLinks(transactions)
        transactions.failure = IllegalStateException()
        val model = model(repository = held)
        transactions.failure = null
        val gate = CompletableDeferred<Unit>().also { held.gate = it }

        model.retryLinks()

        assertFalse(model.linksFailed)
        assertNull(model.links)
        gate.complete(Unit)
        assertEquals(emptyList<TransactionEntry>(), model.links)
    }

    @Test
    fun linksReadAgainByARetryThatHelpedAreNotShownAsFailedMeanwhile() {
        val held = HeldLinks(transactions)
        finance.stored = FinanceState.Unavailable(StorageProblem.DATABASE_UNAVAILABLE)
        transactions.failure = IllegalStateException()
        val model = model(repository = held)
        finance.stored = FinanceState.Ready(FinanceCatalog())
        transactions.failure = null
        val gate = CompletableDeferred<Unit>().also { held.gate = it }

        model.retryFinance()

        assertFalse(model.linksFailed)
        assertNull(model.links)
        gate.complete(Unit)
        assertEquals(emptyList<TransactionEntry>(), model.links)
        assertNull(model.error)
    }
}
