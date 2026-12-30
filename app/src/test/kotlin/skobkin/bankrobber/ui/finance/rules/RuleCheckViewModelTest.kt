package skobkin.bankrobber.ui.finance.rules

import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.OpenPoint
import skobkin.bankrobber.finance.rules.Outcome
import skobkin.bankrobber.finance.rules.Reason
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.Value
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.finance.transactions.CategoryDirection
import skobkin.bankrobber.finance.transactions.LookupItem
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupSnapshot
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.StorageProblem
import skobkin.bankrobber.storage.StoredTransaction
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.transactions.FakeEventLookups
import skobkin.bankrobber.ui.finance.transactions.FakeTransactionRepository
import skobkin.bankrobber.ui.finance.transactions.Proposals

class RuleCheckViewModelTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val finance = FakeFinanceRepository(Bank.catalog)
    private val rules = FakeRuleRepository()
    private val events = FakeEventLookups()
    private val transactions = FakeTransactionRepository()
    private val lookups = MutableStateFlow<LookupState>(LookupState.NotConfigured)
    private val proposals = Proposals()

    private val purchase = Bank.rule("Pay {booked} at {merchant}")
    private val event = Bank.event("Pay 250 ₽ at Coffee House")

    private fun record(text: String = "Pay 250 ₽ at Coffee House") {
        events.lookups[event.id] = EventLookup.Found(StoredEvent(1, Bank.event(text, id = event.id), null))
    }

    private fun model(): RuleCheckViewModel = RuleCheckViewModel(
        event.id,
        finance,
        rules,
        events,
        transactions,
        object : LookupSource {
            override val state = lookups
        },
        proposals,
        Dispatchers.Unconfined,
    ).also { it.refresh() }

    private fun ready(): RuleCheckViewModel {
        record()
        rules.add(purchase)
        return model()
    }

    private val RuleCheckViewModel.checked get() = (check as CheckState.Ready).checked
    private fun take(token: String?) = proposals.take(checkNotNull(token), event.id)

    @Test
    fun `it shows what the rules make of the notification and writes nothing`() {
        val model = ready()

        assertEquals(Outcome.COMPLETE, model.checked.evaluation.outcome)
        assertNull(model.token)
        assertTrue(rules.calls.isEmpty())
        assertTrue(transactions.saves.isEmpty())
        assertEquals(0, finance.updates)
    }

    @Test
    fun `retrying unreadable rules checks again`() {
        record()
        rules.add(purchase)
        rules.unavailable(StorageProblem.entries.first())
        val model = model()
        assertEquals(CheckState.NoRules, model.check)

        model.retryRules()
        assertEquals(CheckState.NoRules, model.check)
        assertEquals(R.string.finance_failed_retry, model.error)
        model.clearError()

        rules.publish()
        model.retryRules()

        assertEquals(Outcome.COMPLETE, model.checked.evaluation.outcome)
    }

    @Test
    fun `retrying an unavailable notification reads it again`() {
        rules.add(purchase)
        events.lookups[event.id] = EventLookup.Unavailable
        val model = model()

        model.retryEvent()
        assertEquals(R.string.rules_check_events_unavailable, model.error)
        model.clearError()

        record()
        model.retryEvent()

        assertEquals(Outcome.COMPLETE, model.checked.evaluation.outcome)
    }

    @Test
    fun `it does not ask for another tap when there is nothing to tap`() {
        val model = ready()
        events.lookups.remove(event.id)

        model.create()

        assertEquals(R.string.rules_check_changed_only, model.notice)
        assertNull(model.token)
    }

    private fun report(text: String, rule: skobkin.bankrobber.finance.rules.Rule): Report {
        record(text)
        rules.add(rule)
        val model = model()
        return checkReport(model.checked, mapOf(rule.id to rule.name))
    }

    private fun hintFor(reason: Reason, rules: List<RuleId>, matched: List<RuleId>): Words? {
        val checked = ready().checked
        val evaluation = checked.evaluation.copy(
            openPoints = listOf(OpenPoint(reason, rules = rules)),
            matched = matched,
        )
        return checkReport(checked.copy(evaluation = evaluation), mapOf(purchase.id to purchase.name))
            .points.single().hint
    }

    private fun pointsFor(vararg points: OpenPoint): List<ReportPoint> {
        val checked = ready().checked
        val evaluation = checked.evaluation.copy(openPoints = points.toList(), matched = points.flatMap { it.rules })
        return checkReport(checked.copy(evaluation = evaluation), mapOf(purchase.id to purchase.name)).points
    }

    @Test
    fun `points said once keep their own advice`() {
        val other = RuleId.random()
        val amount = OpenPoint(Reason.PARTIAL_NUMBER, Value.BOOKED, rules = listOf(purchase.id))

        val points = pointsFor(
            amount,
            amount.copy(rules = listOf(other)),
            OpenPoint(Reason.NOT_ONE_ACCOUNT_FOR_CARD, Value.CARD, rules = listOf(purchase.id)),
        )

        assertEquals(
            listOf(
                Words(R.string.rules_check_edit_rules),
                Words(R.string.rules_check_edit_rule, Words(R.string.rules_named, purchase.name)),
            ),
            points.map { it.hint },
        )
    }

    @Test
    fun `every reason that asks to change a rule says which one`() {
        // A new reason belongs to one of these two.
        val elsewhere = setOf(Reason.TRUNCATED_NUMBER, Reason.ARCHIVED_NAME, Reason.ISSUE)
        val rule = setOf(
            Reason.CONFLICT, Reason.SEVERAL_OPERATIONS, Reason.MONEY_FROM_SEVERAL_RULES, Reason.TWO_INSTITUTIONS,
            Reason.EXCLUDED_BY_OTHER_INSTITUTION, Reason.INVALID_NUMBER, Reason.PARTIAL_NUMBER,
            Reason.MALFORMED_NUMBER, Reason.AMBIGUOUS_NUMBER, Reason.SIGN, Reason.TWO_CURRENCIES,
            Reason.UNKNOWN_CURRENCY, Reason.NO_CURRENCY, Reason.AMBIGUOUS_NAME_END, Reason.UNKNOWN_NAME,
            Reason.AMBIGUOUS_NAME, Reason.BROKEN_REFERENCE, Reason.NOT_ONE_ACCOUNT_FOR_CARD,
            Reason.CONFLICTING_DEFAULTS, Reason.DEFAULT_IN_OTHER_CURRENCY, Reason.SAME_ACCOUNT,
            Reason.ACCOUNT_IN_OTHER_CURRENCY, Reason.CARD_NOT_LINKED, Reason.NOT_A_TRANSFER,
            Reason.CLASSIFIED_TRANSFER, Reason.CATEGORY_DIRECTION, Reason.UNVERIFIABLE_CLASSIFICATION,
            Reason.ARCHIVED_CLASSIFICATION, Reason.MISSING_CLASSIFICATION, Reason.TEXT_TOO_LONG,
            Reason.ADDITIONAL_AMOUNT,
        )
        assertEquals(Reason.entries.toSet(), rule + elsewhere)

        val hinted = Reason.entries.filter { reason ->
            rules.stored.clear()
            pointsFor(OpenPoint(reason, rules = listOf(purchase.id))).any { it.hint != null }
        }

        assertEquals(rule, hinted.toSet())
    }

    @Test
    fun `a value fixed by a rule names it as the editor does`() {
        val report = report("Pay 250 \u20bd at Coffee House", purchase)

        val origins = report.values.flatMap { it.origins }
        assertTrue(Words(R.string.rules_origin_rule_by, Words(R.string.rules_named, purchase.name)) in origins)
    }

    @Test
    fun `a tap that finds the check failing says nothing of a change`() {
        val model = ready()
        events.gate = CompletableDeferred<Unit>().apply { completeExceptionally(IllegalStateException()) }

        model.create()

        assertEquals(CheckState.Failed, model.check)
        assertNull(model.notice)
        assertNull(model.token)
    }

    @Test
    fun `checking again after a failure shows that it is read`() {
        record()
        rules.add(purchase)
        events.gate = CompletableDeferred<Unit>().apply { completeExceptionally(IllegalStateException()) }
        val model = model()
        assertEquals(CheckState.Failed, model.check)

        events.gate = CompletableDeferred()
        model.refresh()

        assertEquals(CheckState.Loading, model.check)
        events.gate?.complete(Unit)
        assertEquals(Outcome.COMPLETE, model.checked.evaluation.outcome)
    }

    @Test
    fun `an entry that is archived or no longer in the list names the rule to edit`() {
        val named = Words(R.string.rules_check_edit_rule, listOf(Words(R.string.rules_named, purchase.name)))

        for (reason in listOf(Reason.ARCHIVED_CLASSIFICATION, Reason.MISSING_CLASSIFICATION)) {
            rules.stored.clear()
            assertEquals(named.args.single(), hintFor(reason, listOf(purchase.id), listOf(purchase.id))?.args?.single())
        }
    }

    @Test
    fun `two institutions say that one of the rules is to be edited`() {
        val hint = hintFor(Reason.TWO_INSTITUTIONS, emptyList(), listOf(purchase.id, RuleId.random()))

        assertEquals(R.string.rules_check_edit_rules, hint?.id)
    }

    @Test
    fun `advice about the rule names it`() {
        val report = report("Pay 1,234 ₽ at Coffee House", purchase)

        val hint = checkNotNull(report.points.single { it.hint != null }.hint)
        assertEquals(R.string.rules_check_number_format, hint.id)
        assertEquals(Words(R.string.rules_named, purchase.name), hint.args.single())
    }

    @Test
    fun `an unchanged check hands the values over`() {
        val model = ready()

        model.create()

        assertNull(model.notice)
        assertEquals("Coffee House", take(model.token)?.values?.merchant)
    }

    private fun assertNeedsANewTap(change: () -> Unit) {
        val model = ready()
        val shown = model.checked
        change()

        model.create()

        assertNull(model.token)
        assertEquals(R.string.rules_check_changed, model.notice)
        assertTrue(shown != model.checked)

        model.clearNotice()
        model.create()

        assertNotNull(model.token)
    }

    @Test
    fun `a changed notification needs a new tap`() = assertNeedsANewTap { record("Pay 300 ₽ at Coffee House") }

    @Test
    fun `a changed rule needs a new tap`() = assertNeedsANewTap {
        rules.stored.clear()
        rules.add(purchase.copy(values = Values(type = TransactionType.INCOME, account = Bank.black)), revision = 2)
    }

    @Test
    fun `a changed catalog needs a new tap`() = assertNeedsANewTap {
        finance.replace(finance.catalog.addInstitution(InstitutionId.random(), "Another", null))
    }

    @Test
    fun `a changed list needs a new tap`() = assertNeedsANewTap {
        val item = LookupItem(LookupKind.PAYEE, null, "1", "Somebody", direction = CategoryDirection.EXPENSE)
        lookups.value = LookupState.Available(LookupSnapshot("synthetic", listOf(item)))
    }

    @Test
    fun `a transaction linked in the meantime needs a new tap`() = assertNeedsANewTap {
        val entry = Transaction(TransactionId.random(), createdAt = 0, editedAt = 0, review = Review.DRAFT)
        transactions.stored += StoredTransaction(entry, 1)
        transactions.events[entry.id] = setOf(event.id)
    }

    @Test
    fun `a notification that is gone or unreadable stops the handoff`() {
        for (lookup in listOf(EventLookup.Missing, EventLookup.Unreadable)) {
            val model = ready()
            events.lookups[event.id] = lookup

            model.create()

            assertNull(model.token)
            assertEquals(CheckState.NoEvent(lookup), model.check)
            rules.stored.clear()
        }
    }

    @Test
    fun `two quick taps make one handoff`() {
        val model = ready()
        events.gate = CompletableDeferred()
        model.create()
        model.create()
        events.gate?.complete(Unit)

        val token = model.token
        model.opened()
        model.create()

        assertNull(model.token)
        assertNotNull(take(token))
    }

    @Test
    fun `a new check drops a proposal that was not taken`() {
        val model = ready()
        model.create()
        val token = model.token
        model.opened()

        model.refresh()

        assertNull(take(token))
        // And the next tap works again.
        model.create()
        assertNotNull(model.token)
    }

    @Test
    fun `leaving the screen drops the proposal`() {
        val store = ViewModelStore()
        val model = ready()
        store.put("check", model)
        model.create()
        val token = model.token

        store.clear()

        assertNull(take(token))
    }

    @Test
    fun `leaving another check keeps the proposal of this one`() {
        val store = ViewModelStore()
        val other = ready()
        store.put("other", other)
        other.create()
        val model = model()
        model.create()

        store.clear()

        assertNotNull(take(model.token))
    }

    @Test
    fun `entering by hand drops the proposal`() {
        val model = ready()
        model.create()
        val token = model.token

        model.enterByHand()

        assertNull(take(token))
    }

    @Test
    fun `two different unclear numbers are no question with two answers`() {
        val text = NotificationText(title = "Payment", text = "Pay 1,234 ₽", bigText = "Pay 5,678 ₽")
        events.lookups[event.id] = EventLookup.Found(StoredEvent(1, Bank.event(fields = text, id = event.id), null))
        rules.add(Bank.rule("Pay {booked}"))
        val model = model()

        model.create()

        val proposal = checkNotNull(take(model.token))
        assertTrue(proposal.ambiguous.isEmpty())
        assertTrue(proposal.points.any { it.value == Value.BOOKED })
    }

    @Test
    fun `without a recognized operation nothing is handed over`() {
        record("Your code is 1234")
        rules.add(purchase.copy(all = listOf(Bank.contains("Pay"))))

        val model = model()
        model.create()

        assertEquals(Outcome.UNMATCHED, model.checked.evaluation.outcome)
        assertNull(model.token)
    }

    @Test
    fun `rules that cannot be read are said so`() {
        record()
        rules.unavailable(StorageProblem.KEYSTORE_UNAVAILABLE)

        assertEquals(CheckState.NoRules, model().check)
    }

    @Test
    fun `text forms carry nothing of the notification`() {
        val model = ready()
        model.create()

        val forms = listOf(model.check.toString(), model.checked.toString(), take(model.token).toString())

        assertTrue(forms.toString(), forms.none { "Coffee" in it || "250" in it || RuleId(purchase.id.value).value in it })
    }
}
