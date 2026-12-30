package skobkin.bankrobber.ui.finance.transactions

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.rules.Value
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.processing.FakeProcessingRepository
import skobkin.bankrobber.ui.finance.processing.ReviewSources
import skobkin.bankrobber.ui.finance.rules.FakeRuleRepository

/** What the list shows beside the transactions: the items to decide and where a transaction came from. */
class NeedsReviewItemsTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val finance = FakeFinanceRepository(Bank.catalog)
    private val transactions = FakeTransactionRepository()
    private val processing = FakeProcessingRepository()
    private val events = FakeEventLookups()
    private val rules = FakeRuleRepository()

    private val review = ReviewSources(
        processing,
        events,
        finance,
        rules,
        object : LookupSource {
            override val state = MutableStateFlow<LookupState>(LookupState.NotConfigured)
        },
        Dispatchers.Unconfined,
    )

    private fun model(saved: SavedStateHandle = SavedStateHandle()) =
        TransactionListViewModel(finance, transactions, saved, review = review)

    private fun event(id: String, text: String = "Pay 250 \u20bd at Coffee House") {
        events.lookups[id] = EventLookup.Found(StoredEvent(1, Bank.event(text, id = id), null))
    }

    @Test
    fun `items alone are something to review`() {
        transactions.add(transaction(review = Review.APPROVED))
        processing.put("a", DecisionState.TASK)

        val model = model()

        assertEquals(ListFilter.NEEDS_REVIEW, model.filter)
        assertEquals(listOf("a"), model.items!!.single().eventIds)
    }

    @Test
    fun `the items follow every change and typing does not read them again`() {
        val model = model()
        processing.put("a", DecisionState.TASK)
        transactions.changed()
        assertEquals(1, model.items!!.size)
        val reads = processing.pagesRead

        model.search(model.search.copy(text = "cof"))
        model.select(ListFilter.DRAFTS)

        assertEquals(reads, processing.pagesRead)
    }

    @Test
    fun `an item says what the rules read of its notification now`() {
        event("a")
        rules.add(Bank.rule("Pay {booked} at {merchant}"))
        val model = model()

        model.describe("a")

        assertEquals("250", model.details["a"]!!.read!!.primary.money.amount.toString())
    }

    @Test
    fun `a prepared transaction names its source and the defaults from the decision alone`() {
        val prepared = transaction(review = Review.NEEDS_REVIEW)
        val byHand = transaction(review = Review.NEEDS_REVIEW)
        transactions.add(prepared, byHand)
        transactions.events[prepared.id] = setOf("a")
        transactions.events[byHand.id] = setOf("b")
        processing.put(
            "a",
            DecisionState.DONE,
            Decision(transactionId = prepared.id.value, defaults = listOf("ACCOUNT", "OF_A_LATER_VERSION")),
        )
        processing.put("b", DecisionState.DONE, Decision(result = Decision.OWNER))
        val model = model()

        model.origin(prepared.id.value)
        model.origin(byHand.id.value)

        val origin = model.origins[prepared.id.value]!!
        assertEquals(listOf(Value.ACCOUNT), origin.defaults)
        assertEquals(listOf(EventLookup.Missing), origin.sources)
        assertNull(model.origins[byHand.id.value])
    }

    @Test
    fun `a merged one keeps the source of what it took in`() {
        val absorbed = TransactionId.random()
        val survivor = transaction().copy(mergedFrom = setOf(absorbed))
        transactions.add(survivor)
        transactions.events[survivor.id] = setOf("a")
        processing.put("a", DecisionState.DONE, Decision(transactionId = absorbed.value))
        val model = model()

        model.origin(survivor.id.value)

        assertEquals(emptyList<Value>(), model.origins[survivor.id.value]!!.defaults)
    }

    @Test
    fun `items that cannot be read are said to be so, not remembered as none`() {
        transactions.add(transaction(review = Review.APPROVED))
        processing.pageFailure = IllegalStateException()
        val saved = SavedStateHandle()

        val model = model(saved)

        assertEquals(true, model.itemsFailed)
        assertEquals(ListFilter.NEEDS_REVIEW, model.filter)
        assertEquals(emptySet<String>(), saved.keys().filter { it == "transactionFilter" }.toSet())
        processing.pageFailure = null
        transactions.changed()
        assertEquals(false, model.itemsFailed)
    }

    @Test
    fun `with transactions to review a failed read of the items changes nothing of the chip`() {
        transactions.add(transaction(review = Review.NEEDS_REVIEW))
        processing.pageFailure = IllegalStateException()
        val saved = SavedStateHandle()

        val model = model(saved)

        assertEquals(ListFilter.NEEDS_REVIEW, model.filter)
        assertEquals(ListFilter.NEEDS_REVIEW.name, saved.get<String>("transactionFilter"))
    }

    @Test
    fun `a decision about another transaction of the notification makes none prepared`() {
        val purchase = transaction()
        val fee = transaction()
        transactions.add(purchase, fee)
        transactions.events[fee.id] = setOf("a")
        processing.put("a", DecisionState.DONE, Decision(transactionId = purchase.id.value))
        val model = model()

        model.origin(fee.id.value)

        assertNull(model.origins[fee.id.value])
    }

    @Test
    fun `merged ones name every source and only their own defaults`() {
        val absorbed = TransactionId.random()
        val survivor = transaction().copy(mergedFrom = setOf(absorbed))
        transactions.add(survivor)
        transactions.events[survivor.id] = setOf("a", "b")
        event("a")
        event("b")
        processing.put(
            "a",
            DecisionState.DONE,
            Decision(transactionId = survivor.id.value, defaults = listOf("ACCOUNT")),
        )
        processing.put("b", DecisionState.DONE, Decision(transactionId = absorbed.value, defaults = listOf("TYPE")))
        val model = model()

        model.origin(survivor.id.value)

        val origin = model.origins[survivor.id.value]!!
        assertEquals(listOf(Value.ACCOUNT), origin.defaults)
        assertEquals(2, origin.sources.size)
    }

    @Test
    fun `what was taken into one made by hand brings its source but not its defaults`() {
        val absorbed = TransactionId.random()
        val survivor = transaction().copy(mergedFrom = setOf(absorbed))
        transactions.add(survivor)
        transactions.events[survivor.id] = setOf("a")
        processing.put("a", DecisionState.DONE, Decision(transactionId = absorbed.value, defaults = listOf("TYPE")))
        val model = model()

        model.origin(survivor.id.value)

        assertEquals(emptyList<Value>(), model.origins[survivor.id.value]!!.defaults)
        assertEquals(1, model.origins[survivor.id.value]!!.sources.size)
    }

    @Test
    fun `an item says what is still missing now`() {
        event("a")
        rules.add(Bank.rule("Pay {booked} at {merchant}", values = Values(TransactionType.EXPENSE)))
        val model = model()

        model.describe("a")

        assertEquals(listOf(R.string.transaction_issue_account), model.details["a"]!!.missing)
    }
}
