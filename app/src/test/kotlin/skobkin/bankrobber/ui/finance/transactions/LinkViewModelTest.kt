package skobkin.bankrobber.ui.finance.transactions

import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.institutions.Outcome
import java.util.UUID

private val FIRST = UUID(0, 1).toString()
private val SECOND = UUID(0, 2).toString()

class LinkViewModelTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val repository = FakeTransactionRepository()
    private val entry = transaction()
    private val other = transaction()

    private fun model(target: LinkTarget) = LinkViewModel(FakeFinanceRepository(), repository, target)

    @Test
    fun theEntriesOfANotificationAreMarkedAndAnotherOneIsLinkedOnce() {
        repository.events[entry.id] = setOf(FIRST)
        repository.add(entry, other)
        val model = model(LinkTarget.Event(FIRST))
        assertEquals(setOf(entry.id.value), model.marked)

        model.link(entry.id.value)
        assertEquals(emptyList<String>(), repository.calls)
        model.link(other.id.value)
        model.link(other.id.value)

        assertEquals(listOf("link $FIRST"), repository.calls)
        assertEquals(setOf(FIRST), repository.events[other.id])
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun theNotificationsOfAnEntryAreMarkedAndAnotherOneIsAttached() {
        repository.events[entry.id] = setOf(FIRST)
        repository.add(entry)
        val model = model(LinkTarget.Entry(entry.id))
        assertEquals(setOf(FIRST), model.marked)

        model.link(SECOND)

        assertEquals(setOf(FIRST, SECOND), repository.events[entry.id])
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun aFailedLinkStaysAndSaysWhy() {
        repository.add(entry)
        val model = model(LinkTarget.Entry(entry.id))
        repository.changeFailure = NotWritableException(RuntimeException())

        model.link(FIRST)

        assertEquals(R.string.finance_failed_not_writable, model.error)
        assertNull(model.outcome)
    }
}
