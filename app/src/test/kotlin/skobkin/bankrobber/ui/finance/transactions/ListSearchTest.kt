package skobkin.bankrobber.ui.finance.transactions

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.SortKey
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.storage.TransactionQuery

class ListSearchTest {
    private val account = AccountId.random()

    @Test
    fun everythingSetIsAskedForTogetherWithTheChip() {
        val search = ListSearch(" shop ", account, 10, 20, TransactionType.INCOME, Settlement.PENDING)

        assertEquals(
            TransactionQuery(Review.DRAFT, account, 10L..20L, TransactionType.INCOME, Settlement.PENDING, "shop"),
            search.query(Review.DRAFT),
        )
        assertTrue(search.active)
        assertTrue(search.needsContent)
    }

    @Test
    fun nothingSetFiltersNothing() {
        val search = ListSearch(text = "  ")

        assertEquals(TransactionQuery(), search.query(null))
        assertFalse(search.active)
        assertNull(search.query(null).days)
    }

    @Test
    fun oneEndOfARangeStillLeavesOutUndatedEntries() {
        val since = ListSearch(from = 10).query(null).days!!
        val until = ListSearch(to = 10).query(null).days!!

        assertTrue(10L in since && 1_000_000L in since)
        assertFalse(SortKey.UNDATED_DAY in since)
        assertTrue(-1_000_000L in until)
        assertFalse(11L in until)
        assertFalse(ListSearch(from = 10, account = account).needsContent)
    }

    @Test
    fun aRangeNeverEndsBeforeItStarts() {
        assertEquals(ListSearch(from = 30, to = 30), ListSearch(from = 10, to = 20).since(30))
        assertEquals(ListSearch(from = 5, to = 5), ListSearch(from = 10, to = 20).until(5))
        assertEquals(ListSearch(from = 15, to = 20), ListSearch(from = 10, to = 20).since(15))
    }

    @Test
    fun itIsRestoredAsItWasSavedAndClearedValuesStayCleared() {
        val saved = SavedStateHandle()
        val search = ListSearch("shop", account, 10, 20, TransactionType.TRANSFER, Settlement.SETTLED)

        search.save(saved)
        assertEquals(search, ListSearch.restore(saved))

        ListSearch().save(saved)
        assertEquals(ListSearch(), ListSearch.restore(saved))
    }
}
