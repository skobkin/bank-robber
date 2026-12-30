package skobkin.bankrobber.ui.finance.rules

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.rules.CompiledRules
import skobkin.bankrobber.finance.rules.evaluate
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.ItemChangedException
import skobkin.bankrobber.storage.StoredTransaction
import skobkin.bankrobber.storage.TargetChangedException
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.processing.FakeProcessingRepository
import skobkin.bankrobber.ui.finance.transactions.FakeEventLookups
import skobkin.bankrobber.ui.finance.transactions.FakeTransactionRepository
import skobkin.bankrobber.ui.finance.transactions.Proposals
import skobkin.bankrobber.ui.finance.transactions.id

/** The check screen opened for a decision. */
class ItemCheckViewModelTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val finance = FakeFinanceRepository(Bank.catalog)
    private val rules = FakeRuleRepository()
    private val events = FakeEventLookups()
    private val transactions = FakeTransactionRepository()
    private val processing = FakeProcessingRepository()
    private val proposals = Proposals()
    private val saved = SavedStateHandle()

    private val purchase = Bank.rule("Pay {booked} at {merchant}")
    private val first = Bank.event("Pay 250 \u20bd at Coffee House", id = "00000000-0000-0000-0000-00000000000a")
    private val second = Bank.event("Pay 300 \u20bd at Coffee House", id = "00000000-0000-0000-0000-00000000000b")

    private var recorded = 0L

    private fun record(vararg captured: skobkin.bankrobber.model.CapturedEvent) = captured.forEach {
        events.lookups[it.id] = EventLookup.Found(StoredEvent(++recorded, it, null))
    }

    private fun task(id: String, vararg reasons: String, related: List<String> = emptyList()) = processing.put(
        id,
        DecisionState.TASK,
        Decision(result = "COMPLETE", reasons = reasons.toList(), rules = listOf(purchase.id.value), related = related),
    )

    /** Two alerts of one item; the second may update the first. */
    private fun update() {
        record(first, second)
        rules.add(purchase)
        task(first.id, Decision.POSSIBLE_UPDATE)
        task(second.id, Decision.POSSIBLE_UPDATE, related = listOf(first.id))
        processing.alerts = listOf(first.id, second.id)
    }

    private fun model(eventId: String = second.id, state: SavedStateHandle = saved) = RuleCheckViewModel(
        eventId,
        finance,
        rules,
        events,
        transactions,
        object : LookupSource {
            override val state = MutableStateFlow<LookupState>(LookupState.NotConfigured)
        },
        proposals,
        Dispatchers.Unconfined,
        processing,
        state,
    ).also { it.refresh() }

    private val RuleCheckViewModel.checked get() = (check as CheckState.Ready).checked
    private val RuleCheckViewModel.item get() = checked.item!!

    private fun entry(): TransactionEntry.Readable {
        transactions.add(transaction(review = Review.NEEDS_REVIEW))
        return TransactionEntry.Readable(transactions.stored.last())
    }

    private fun linked(eventId: String, vararg entries: TransactionEntry) {
        val before = processing.links
        processing.links = { if (it == eventId) entries.toList() else before(it) }
    }

    @Test
    fun `opening an item shows its alerts and writes nothing`() {
        update()

        val model = model()

        assertEquals(listOf(first.id, second.id), model.item.alerts.map { it.eventId })
        assertEquals(second.id, model.checked.event.id)
        assertTrue(processing.calls.isEmpty())
        assertTrue(transactions.saves.isEmpty())
        assertTrue(transactions.calls.isEmpty())
        assertFalse(model.leave)
    }

    @Test
    fun `dismissing ends every open alert shown and leaves`() {
        update()
        val model = model()

        model.dismiss()

        assertEquals(listOf("dismiss [${first.id}, ${second.id}]"), processing.calls)
        assertEquals(listOf(true), processing.asItems)
        assertTrue(model.leave)
    }

    @Test
    fun `the one linked transaction is the target and linking it links all open alerts`() {
        update()
        processing.put(first.id, DecisionState.DONE, Decision())
        val target = entry()
        linked(first.id, target)
        val model = model()
        assertEquals(target.id, model.target?.id)

        model.link()

        assertEquals(listOf("link [${second.id}] ${target.id} 1"), processing.calls)
        assertEquals(listOf(true), processing.asItems)
        assertTrue(model.leave)
    }

    @Test
    fun `of several targets none is chosen for the owner`() {
        update()
        val (one, other) = entry() to entry()
        linked(first.id, one, other)
        val model = model()
        assertNull(model.target)

        model.link()
        assertTrue(processing.calls.isEmpty())
        model.choose(other.id)
        model.link()

        assertEquals(listOf("link [${first.id}, ${second.id}] ${other.id} 1"), processing.calls)
    }

    @Test
    fun `an update that arrives meanwhile is shown before anything is done`() {
        record(first)
        rules.add(purchase)
        task(first.id, Decision.POSSIBLE_UPDATE)
        processing.alerts = listOf(first.id)
        val model = model(first.id)

        record(second)
        task(second.id, Decision.POSSIBLE_UPDATE, related = listOf(first.id))
        processing.alerts = listOf(first.id, second.id)
        model.dismiss()

        assertTrue(processing.calls.isEmpty())
        assertEquals(R.string.review_changed, model.notice)
        assertEquals(2, model.item.alerts.size)
        assertFalse(model.leave)
    }

    @Test
    fun `a target changed before the tap is shown and not linked`() {
        update()
        val target = entry()
        linked(first.id, target)
        val model = model()

        val changed = TransactionEntry.Readable(StoredTransaction(target.stored.transaction, 2))
        processing.links = { if (it == first.id) listOf(changed) else emptyList() }
        model.link()

        assertTrue(processing.calls.isEmpty())
        assertEquals(R.string.review_changed, model.notice)
    }

    @Test
    fun `a refusal by the store is shown and nothing is left`() {
        for (failure in listOf(TargetChangedException(), ItemChangedException())) {
            processing.calls.clear()
            update()
            linked(first.id, entry())
            val model = model(state = SavedStateHandle())
            model.choose(model.item.targets.first().id)
            processing.failure = failure

            model.link()

            assertEquals(1, processing.calls.size)
            assertEquals(R.string.review_changed, model.notice)
            assertFalse(model.leave)
            processing.links = { emptyList() }
        }
    }

    @Test
    fun `a link that the store refuses as changed shows the item again`() =
        assertShownAgainAfterRefusal(RuleCheckViewModel::link)

    @Test
    fun `a dismissal that the store refuses as changed shows the item again`() =
        assertShownAgainAfterRefusal(RuleCheckViewModel::dismiss)

    private fun assertShownAgainAfterRefusal(act: (RuleCheckViewModel) -> Unit) {
        update()
        linked(second.id, entry())
        val model = model()
        // Settled between the check and the write.
        processing.failure = ItemChangedException()
        processing.beforeFailure = { processing.alerts = listOf(second.id) }

        act(model)

        assertEquals(1, processing.calls.size)
        assertEquals(R.string.review_changed, model.notice)
        assertEquals(listOf(second.id), model.item.alerts.map { it.eventId })
        assertFalse(model.leave)
    }

    @Test
    fun `a transaction picked from the list is offered and chosen`() {
        update()
        val other = entry()
        val picked = entry()
        linked(first.id, other)
        val model = model()

        model.pick(picked.id)

        assertEquals(listOf(other.id, picked.id), model.item.targets.map { it.id })
        assertEquals(picked.id, model.target?.id)
        assertTrue(processing.calls.isEmpty())
    }

    @Test
    fun `a picked transaction that is deleted before the tap is not linked`() {
        update()
        val picked = entry()
        val model = model()
        model.pick(picked.id)

        transactions.stored.clear()
        model.link()

        assertTrue(processing.calls.isEmpty())
        assertNull(model.target)
    }

    @Test
    fun `saving in the editor leaves the item and cancelling keeps it`() {
        update()
        val model = model()

        model.create()
        model.opened()
        model.refresh()
        assertFalse(model.leave)

        model.create()
        processing.put(second.id, DecisionState.DONE, Decision(result = Decision.OWNER))
        model.refresh()

        assertTrue(model.leave)
    }

    @Test
    fun `after the death of the process a save in the editor still leaves`() {
        update()
        val before = model()
        before.enterByHand()
        ViewModelStore().also { it.put("check", before) }.clear()
        processing.put(second.id, DecisionState.DONE, Decision(result = Decision.OWNER))

        val after = model(state = SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }))

        assertTrue(after.leave)
    }

    @Test
    fun `the alert that was chosen is the one checked and offered`() {
        update()
        val model = model()

        model.select(first.id)
        assertEquals(first.id, model.checked.event.id)
        model.create()

        assertEquals("250", proposals.take(checkNotNull(model.token), first.id)!!.values.primary.money.amount.toString())
    }

    @Test
    fun `an item whose notification is deleted says so and is swept away`() {
        rules.add(purchase)
        task(first.id, "ISSUE")

        val model = model(first.id)

        assertEquals(EventLookup.Missing, (model.check as CheckState.NoEvent).lookup)
        assertEquals(listOf("sweep"), processing.calls)
    }

    @Test
    fun `an item whose notification cannot be read can be dismissed`() {
        task(first.id, "ISSUE")
        events.lookups[first.id] = EventLookup.Unreadable
        val model = model(first.id)

        model.dismiss()

        assertEquals(listOf("dismiss [${first.id}]"), processing.calls)
        assertEquals(listOf(true), processing.asItems)
        assertTrue(model.leave)
    }

    @Test
    fun `a handled notification shows what became of it and no item`() {
        record(first)
        processing.put(first.id, DecisionState.DONE, Decision(reasons = listOf(Decision.DISMISSED)))

        val model = model(first.id)

        assertNull(model.checked.item)
        assertEquals(DecisionState.DONE, model.checked.noted?.let { it as skobkin.bankrobber.storage.DecisionLookup.Found }?.state)
        assertTrue(processing.calls.isEmpty())
    }

    @Test
    fun `an uncertain notification is its own item`() {
        record(first)
        processing.put(first.id, DecisionState.UNCERTAIN)
        val model = model(first.id)

        model.dismiss()

        assertEquals(listOf("dismiss [${first.id}]"), processing.calls)
    }

    @Test
    fun `an unreadable decision can be marked as handled`() {
        record(first)
        processing.rows[first.id] = skobkin.bankrobber.storage.DecisionLookup.Unreadable
        val model = model(first.id)

        model.markHandled()

        assertEquals(listOf("handled ${first.id}"), processing.calls)
        assertTrue(model.leave)
    }

    @Test
    fun `the candidates of a proposed transfer are searched anew`() {
        val transfer = Bank.rule(
            "Move {booked}",
            values = skobkin.bankrobber.finance.rules.Values(skobkin.bankrobber.finance.transactions.TransactionType.TRANSFER),
        )
        val event = Bank.event("Move 100 \u20bd", id = first.id)
        record(event)
        rules.add(transfer)
        task(event.id, Decision.POSSIBLE_COUNTERPART)
        val candidate = entry()
        processing.found = skobkin.bankrobber.storage.Counterparts(listOf(candidate))
        val model = model(event.id)

        assertEquals(listOf(candidate.id), model.item.targets.map { it.id })
        assertEquals(candidate.id, model.target?.id)

        processing.found = skobkin.bankrobber.storage.Counterparts(more = true)
        model.refresh()
        assertTrue(model.item.counterparts.more)
        assertNull(model.target)
    }

    /** As the processor noted it, had it judged [event] by the rules that are there. */
    private fun noted(event: CapturedEvent, vararg reasons: String): Decision {
        val evaluation = evaluate(
            event,
            CompiledRules.of(listOf(purchase), emptyList()),
            Bank.catalog,
            true,
            LookupState.NotConfigured,
        )
        return Decision(
            result = evaluation.outcome.name,
            reasons = reasons.toList() + evaluation.openPoints.map { it.reason.name },
            rules = evaluation.matched.map { it.value },
        )
    }

    private val unread = Bank.event("Hello", id = "00000000-0000-0000-0000-00000000000c")

    @Test
    fun `each alert is compared with what was noted about that one`() {
        record(first, unread)
        rules.add(purchase)
        processing.put(first.id, DecisionState.TASK, noted(first, Decision.POSSIBLE_UPDATE))
        processing.put(unread.id, DecisionState.TASK, noted(unread, Decision.POSSIBLE_UPDATE))
        processing.alerts = listOf(first.id, unread.id)
        val model = model(first.id)
        assertEquals(unread.id, model.checked.event.id)
        assertFalse(model.checked.differs)

        model.select(first.id)
        assertFalse(model.checked.differs)

        // One that arrives while the item is open is the one shown after the next read.
        record(second)
        processing.put(second.id, DecisionState.TASK, noted(second, Decision.POSSIBLE_UPDATE))
        processing.alerts = listOf(first.id, unread.id, second.id)
        val reopened = model(first.id, SavedStateHandle())
        assertEquals(second.id, reopened.checked.event.id)
        assertFalse(reopened.checked.differs)
    }

    @Test
    fun `another result than the one noted about the shown alert is said`() {
        record(first, second)
        rules.add(purchase)
        processing.put(first.id, DecisionState.TASK, noted(first))
        processing.put(second.id, DecisionState.TASK, noted(unread))
        processing.alerts = listOf(first.id, second.id)
        val model = model(first.id)

        assertEquals(second.id, model.checked.event.id)
        assertTrue(model.checked.differs)
    }

    @Test
    fun `an uncertain one shows the earlier ones of its post and stands beside them`() {
        record(first, second)
        rules.add(purchase)
        val target = entry()
        processing.put(first.id, DecisionState.DONE, Decision())
        processing.put(second.id, DecisionState.UNCERTAIN, Decision(related = listOf(first.id)))
        transactions.events[TransactionId(target.id)] = setOf(first.id)

        val model = model(second.id)

        assertEquals(listOf(first.id, second.id), model.item.alerts.map { it.eventId })
        assertEquals(setOf(second.id), model.item.open)
        assertEquals(second.id, model.checked.event.id)
        assertEquals(listOf(target.id), model.item.targets.map { it.id })
        assertTrue(model.item.separately)
        model.dismiss()
        assertEquals(listOf("dismiss [${second.id}]"), processing.calls)
    }

    @Test
    fun `one that may update an unknown notification is created separately`() {
        record(first)
        rules.add(purchase)
        processing.put(first.id, DecisionState.UNCERTAIN, Decision(marked = true))

        assertTrue(model(first.id).item.separately)
    }

    @Test
    fun `what is said of an unknown earlier notification is shown with a lone one`() {
        record(first)
        rules.add(purchase)
        processing.put(first.id, DecisionState.UNCERTAIN, Decision(marked = true))

        assertTrue(model(first.id).item.listed)
    }

    @Test
    fun `an uncertain one is created separately beside an earlier one without a transaction`() {
        record(first, second)
        rules.add(purchase)
        processing.put(first.id, DecisionState.DONE, Decision())
        processing.put(second.id, DecisionState.UNCERTAIN, Decision(related = listOf(first.id)))

        val item = model(second.id).item

        assertTrue(item.targets.isEmpty())
        assertTrue(item.separately)
    }

    @Test
    fun `a lone item without anything beside it is just created`() {
        record(first)
        rules.add(purchase)
        task(first.id)

        assertFalse(model(first.id).item.separately)
    }

    @Test
    fun `the editor is about the chosen alert, not about the one that was opened`() {
        update()
        val model = model()

        model.select(first.id)

        assertEquals(first.id, model.editorEvent)
    }

    @Test
    fun `a deleted alert cannot be selected`() {
        update()
        events.lookups.remove(first.id)
        val model = model()

        model.select(first.id)

        assertEquals(second.id, model.checked.event.id)
    }

    @Test
    fun `the only transaction is not chosen beside one that cannot be read`() {
        update()
        val target = entry()
        linked(first.id, target, TransactionEntry.Unreadable(TransactionId.random().value, null))

        assertNull(model().target)
    }
}
