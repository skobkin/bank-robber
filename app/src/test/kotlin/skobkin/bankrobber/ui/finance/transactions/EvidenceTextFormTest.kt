package skobkin.bankrobber.ui.finance.transactions

import org.junit.Assert.assertFalse
import org.junit.Test
import skobkin.bankrobber.finance.transactions.Linked
import skobkin.bankrobber.finance.transactions.MergePlan
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.StoredTransaction
import skobkin.bankrobber.ui.stored

/** Nothing that holds a notification prints it. */
class EvidenceTextFormTest {
    @Test
    fun noGeneratedTextFormCarriesTheNotification() {
        val event = stored(1).let {
            it.copy(event = it.event.copy(text = it.event.text.copy(title = "Secret title", text = "Secret body")))
        }
        val lookup = EventLookup.Found(event)
        val evidence = Evidence(event.event.id, lookup)
        val entry = MergeEntry(1, Linked(transaction(), emptySet(), emptySet()), listOf(evidence), emptyList())
        val holders = listOf(
            lookup,
            evidence,
            entry,
            MergePreview.Found(entry, entry, MergePlan.Blocked(emptyList())),
            TransactionDetail.Found(StoredTransaction(transaction(), 1), listOf(evidence), emptyList(), 0),
        )

        for (holder in holders) {
            val text = holder.toString()
            assertFalse(holder.javaClass.simpleName, "Secret" in text)
        }
    }
}
