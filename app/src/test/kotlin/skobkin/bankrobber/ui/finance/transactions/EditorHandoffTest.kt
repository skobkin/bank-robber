package skobkin.bankrobber.ui.finance.transactions

import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.rules.Candidate
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.Fixture
import skobkin.bankrobber.finance.rules.OpenPoint
import skobkin.bankrobber.finance.rules.Outcome as RuleOutcome
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.rules.Reason
import skobkin.bankrobber.finance.rules.Value
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.finance.rules.fixture
import skobkin.bankrobber.finance.transactions.AmountReading
import skobkin.bankrobber.finance.transactions.AmountSlot
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionText
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.occurrenceOf
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.institutions.Outcome
import skobkin.bankrobber.ui.finance.rules.CheckState
import skobkin.bankrobber.ui.finance.rules.FakeRuleRepository
import skobkin.bankrobber.ui.finance.rules.RuleCheckViewModel
import skobkin.bankrobber.ui.finance.rules.reasonText
import java.math.BigDecimal
import java.time.ZoneId

/** From the check of a notification to the editor and, where that is possible, the stored transaction. */
class EditorHandoffTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val events = FakeEventLookups()
    private val transactions = FakeTransactionRepository()
    private val proposals = Proposals()
    private var saved = SavedStateHandle()
    private lateinit var finance: FakeFinanceRepository
    private lateinit var input: Fixture

    /** The token of the last handoff, as the route carries it. */
    private var token: String? = null

    /** What the check of the case [id] proposes, after the tap that hands it over. */
    private fun handOff(id: String): Transaction = handOff(fixture(id))

    private fun handOff(case: Fixture): Transaction {
        input = case
        finance = FakeFinanceRepository(input.catalog)
        transactions.catalog = { finance.catalog }
        events.lookups[input.event.id] = EventLookup.Found(StoredEvent(1, input.event, "Synthetic comment"))
        val rules = FakeRuleRepository().also { it.add(*input.rules.toTypedArray()) }
        val source = object : LookupSource {
            override val state = MutableStateFlow(input.lookups)
        }
        val check = RuleCheckViewModel(
            input.event.id, finance, rules, events, transactions, source, proposals, Dispatchers.Unconfined,
        )
        check.refresh()
        check.create()
        token = checkNotNull(check.token)
        return checkNotNull((check.check as CheckState.Ready).checked.evaluation.proposal)
    }

    private fun editor(route: String? = token): TransactionEditorViewModel {
        val target = EditorTarget.New(input.event.id, route)
        return TransactionEditorViewModel(
            finance, transactions, events, saved, target, '.', { 0 }, { ZoneId.of("UTC") }, proposals,
        )
    }

    /** What the system keeps and gives back to a new process. */
    private fun restarted(): TransactionEditorViewModel {
        saved = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        return editor()
    }

    private val TransactionEditorViewModel.form get() = checkNotNull(editing).form
    private val TransactionEditorViewModel.open get() = checkNotNull(editing).openPoints().map { it.value to it.reason }
    private val TransactionEditorViewModel.ask get() = checkNotNull(editing).ask

    private val stored get() = transactions.stored.single().transaction

    private fun assertStored(proposal: Transaction, review: Review) {
        val record = stored
        assertEquals(proposal.type, record.type)
        assertEquals(proposal.occurrence, record.occurrence)
        assertEquals(proposal.settlement, record.settlement)
        assertEquals(proposal.primary, record.primary)
        assertEquals(proposal.destination, record.destination)
        assertEquals(proposal.original, record.original)
        assertEquals(proposal.merchant, record.merchant)
        assertEquals(proposal.description, record.description)
        assertNull(record.notes)
        assertEquals(proposal.payee, record.payee)
        assertEquals(proposal.category, record.category)
        assertEquals(proposal.budgetTag, record.budgetTag)
        assertEquals(proposal.labels, record.labels)
        assertTrue(record.mergedFrom.isEmpty())
        assertEquals(review, record.review)
        // The ID of the proposal is for checking only.
        assertTrue(record.id != proposal.id)
        assertEquals(setOf(input.event.id), transactions.events[record.id])
    }

    @Test
    fun `a complete purchase is stored as it was proposed`() {
        val proposal = handOff("K01")
        val model = editor()

        val values = model.form.values
        assertTrue(model.open.isEmpty())
        assertTrue(checkNotNull(model.editing).expanded)
        assertEquals("EXAMPLE MARKET", values.merchant)
        assertEquals(occurrenceOf(input.event), values.occurrence)
        assertFalse(model.isDirty())

        model.save(SaveAs.APPROVED)

        assertEquals(Outcome.SAVED, model.outcome)
        assertStored(proposal, Review.APPROVED)
        assertEquals("12084.72", stored.primary.money.amount?.toPlainString())
        assertEquals("9120", stored.original.amount?.toPlainString())
    }

    @Test
    fun `a complete transfer is stored as it was proposed`() {
        val proposal = handOff("T06")
        val model = editor()

        model.save(SaveAs.APPROVED)

        assertEquals(Outcome.SAVED, model.outcome)
        assertStored(proposal, Review.APPROVED)
        assertEquals(TransactionType.TRANSFER, stored.type)
        assertNotNull(stored.destination.accountId)
    }

    /** Approval is blocked, and a draft is only saved after the points were named. */
    private fun assertNamedBeforeSaving(model: TransactionEditorViewModel, value: Value, reason: Reason) {
        assertTrue("${model.open}", value to reason in model.open)

        model.save(SaveAs.APPROVED)

        assertEquals(Ask.Missing, model.ask)
        assertTrue(transactions.saves.isEmpty())
        model.dismiss()

        for (saveAs in listOf(SaveAs.DRAFT, SaveAs.NEEDS_REVIEW)) {
            model.save(saveAs)
            assertEquals(Ask.Unstored(saveAs), model.ask)
            model.dismiss()
        }
        assertTrue(transactions.saves.isEmpty())

        model.save(SaveAs.NEEDS_REVIEW)
        model.saveWithoutPoints()

        assertEquals(Outcome.SAVED, model.outcome)
        assertEquals(Review.NEEDS_REVIEW, stored.review)
    }

    @Test
    fun `an unknown card name is pointed out`() {
        handOff("T05")
        val model = editor()

        assertNull(model.form.values.primary.cardId)
        assertNull(model.form.values.primary.accountId)
        assertNamedBeforeSaving(model, Value.CARD, Reason.UNKNOWN_NAME)
    }

    @Test
    fun `a category that cannot be checked is pointed out`() {
        handOff("T14")
        val model = editor()

        assertNull(model.form.values.category)
        assertNamedBeforeSaving(model, Value.CATEGORY, Reason.UNVERIFIABLE_CLASSIFICATION)
    }

    @Test
    fun `an unknown currency is pointed out and its amount stays empty`() {
        handOff("K06")
        val model = editor()

        assertEquals("", model.form.original.text)
        assertNull(model.form.values.original.currencyId)
        assertEquals("67500.8", model.form.primary.text)
        assertNamedBeforeSaving(model, Value.ORIGINAL, Reason.UNKNOWN_CURRENCY)
    }

    @Test
    fun `a number that a shop name may share arrives as an empty amount`() {
        val rule = Bank.rule("{merchant} {booked}")
        handOff(Fixture(Bank.event("SHOP 24 250 ₽"), listOf(rule), Bank.catalog, LookupState.NotConfigured))
        val model = editor()

        assertEquals("", model.form.primary.text)
        assertNull(model.form.values.primary.money.amount)
        assertEquals("SHOP", model.form.values.merchant)
        assertNamedBeforeSaving(model, Value.BOOKED, Reason.AMBIGUOUS_NAME_END)
    }

    @Test
    fun `a number behind the currency of a shop's number arrives as an empty amount`() {
        val rule = Bank.rule("Pay at {merchant} {booked}")
        val event = Bank.event("Pay at COFFEE 1234 RUB 540.50")
        handOff(Fixture(event, listOf(rule), Bank.catalog, LookupState.NotConfigured))
        val model = editor()

        assertEquals("", model.form.primary.text)
        assertNull(model.form.values.primary.money.amount)
        assertNamedBeforeSaving(model, Value.BOOKED, Reason.AMBIGUOUS_NAME_END)
    }

    @Test
    fun `a shop beside a name that is not known arrives as an empty one`() {
        val rule = Bank.rule("Pay {booked} {merchant} {card}")
        val event = Bank.event("Pay 250 ₽ COFFEE HOUSE *0099")
        handOff(Fixture(event, listOf(rule), Bank.catalog, LookupState.NotConfigured))
        val model = editor()

        assertNull(model.form.values.merchant)
        assertTrue(model.text(TransactionText.MERCHANT, "Coffee House"))
        assertFalse(Value.MERCHANT to Reason.AMBIGUOUS_NAME_END in model.open)

        assertTrue(model.text(TransactionText.MERCHANT, ""))
        assertNamedBeforeSaving(model, Value.MERCHANT, Reason.AMBIGUOUS_NAME_END)
    }

    @Test
    fun `an ambiguous amount arrives as the unanswered question`() {
        handOff("K09")
        val model = editor()

        val reading = model.form.primary.read() as AmountReading.Unresolved
        assertEquals(BigDecimal("1.234"), reading.asDecimal)
        assertEquals(BigDecimal("1234"), reading.asGrouped)
        assertTrue(Value.BOOKED to Reason.AMBIGUOUS_NUMBER in model.open)

        for (saveAs in listOf(SaveAs.APPROVED, SaveAs.DRAFT)) {
            model.save(saveAs)
            assertEquals(AmountSlot.PRIMARY, model.attention)
            assertNull(model.ask)
        }
        assertTrue(transactions.saves.isEmpty())

        model.answer(AmountSlot.PRIMARY, grouped = true)

        assertTrue(model.open.isEmpty())
        model.save(SaveAs.APPROVED)
        assertEquals(Outcome.SAVED, model.outcome)
        assertEquals("1234", stored.primary.money.amount?.toPlainString())
    }

    @Test
    fun `answering with the decimal reading deals with the point too`() {
        handOff("K09")
        val model = editor()

        model.answer(AmountSlot.PRIMARY, grouped = false)

        assertTrue(model.open.isEmpty())
    }

    @Test
    fun `a point goes away when its value is filled or it is ticked off`() {
        handOff("T05")
        val model = editor()
        val card = checkNotNull(model.editing).openPoints().single { it.value == Value.CARD }

        model.openAccount(SideRole.PRIMARY)
        model.pickAccount(SideRole.PRIMARY, finance.catalog.accounts.keys.first())
        assertTrue(card in checkNotNull(model.editing).openPoints())

        model.tick(card, true)

        assertFalse(card in checkNotNull(model.editing).openPoints())
    }

    /** An income whose account the notification names, but the catalog does not. */
    private fun unknownReceiver(): TransactionEditorViewModel {
        val rule = Bank.rule("Income {booked} to {account}", values = Values(TransactionType.INCOME))
        handOff(Fixture(Bank.event("Income 700 ₽ to Nobody"), listOf(rule), Bank.catalog, LookupState.NotConfigured))
        return editor()
    }

    private fun TransactionEditorViewModel.pick(role: SideRole, account: AccountId) {
        openAccount(role)
        pickAccount(role, account)
    }

    @Test
    fun `a point about the receiving side stays with it when the type becomes a transfer`() {
        val model = unknownReceiver()
        val point = PointToCheck(Value.ACCOUNT, Reason.UNKNOWN_NAME)
        assertEquals(listOf(point), checkNotNull(model.editing).openPoints())

        model.setType(TransactionType.TRANSFER)
        model.pick(SideRole.PRIMARY, Bank.black)

        assertEquals(listOf(point), checkNotNull(restarted().editing).openPoints())
        assertEquals(Value.TO_ACCOUNT, checkNotNull(model.editing).placed(Value.ACCOUNT))

        model.pick(SideRole.DESTINATION, Bank.blackCard)

        assertTrue(model.open.isEmpty())
    }

    @Test
    fun `a point that was dealt with does not come back when the type changes`() {
        val model = unknownReceiver()
        model.pick(SideRole.PRIMARY, Bank.black)
        assertTrue(model.open.isEmpty())

        model.setType(TransactionType.TRANSFER)
        assertTrue(model.open.isEmpty())

        model.setType(TransactionType.INCOME)
        assertTrue(model.open.isEmpty())
        assertEquals(Bank.black, model.form.values.primary.accountId)
    }

    private fun TransactionEditorViewModel.type(to: TransactionType) {
        setType(to)
        if (ask is Ask.Clear) confirmClear()
        assertEquals(to, form.values.type)
    }

    @Test
    fun `a point about a side that the type no longer has goes away with it`() {
        val model = unknownReceiver()
        model.type(TransactionType.TRANSFER)
        assertEquals(1, model.open.size)

        model.type(TransactionType.EXPENSE)
        assertTrue(model.open.isEmpty())
        assertTrue(checkNotNull(restarted().editing).listedPoints().isEmpty())

        model.type(TransactionType.TRANSFER)
        assertEquals(1, model.open.size)

        model.type(TransactionType.EXPENSE)
        model.type(TransactionType.INCOME)
        assertTrue(model.open.isEmpty())
    }

    @Test
    fun `a point about the receiving side of a transfer goes away or stays with it`() {
        val rule = Bank.rule("Move {booked} to {toAccount}", values = Values(TransactionType.TRANSFER, account = Bank.black))
        val case = Fixture(Bank.event("Move 700 ₽ to Nobody"), listOf(rule), Bank.catalog, LookupState.NotConfigured)
        val point = listOf<Pair<Value?, Reason>>(Value.TO_ACCOUNT to Reason.UNKNOWN_NAME)
        for (type in listOf(TransactionType.EXPENSE, TransactionType.INCOME)) {
            handOff(case)
            saved = SavedStateHandle()
            val model = editor()
            assertEquals(point, model.open)

            model.type(type)

            assertEquals("$type", if (type == TransactionType.INCOME) point else emptyList(), model.open)
            if (type == TransactionType.INCOME) {
                model.pick(SideRole.PRIMARY, Bank.blackCard)
                assertTrue(model.open.isEmpty())
            }
        }
    }

    @Test
    fun `a second side that the type never had stays a point`() {
        val rule = Bank.rule("Pay {booked} to {toAccount}")
        handOff(Fixture(Bank.event("Pay 100 ₽ to Dram"), listOf(rule), Bank.catalog, LookupState.NotConfigured))
        val model = editor()

        assertEquals(listOf<Pair<Value?, Reason>>(Value.TO_ACCOUNT to Reason.NOT_A_TRANSFER), model.open)
        model.type(TransactionType.INCOME)
        assertEquals(1, model.open.size)
    }

    @Test
    fun `a point about a second side stays with it when the type becomes a transfer`() {
        val income = Values(TransactionType.INCOME)
        for ((value, rule, text) in listOf(
            Triple(Value.TO_ACCOUNT, Bank.rule("Got {booked} to {toAccount}", values = income), "Got 100 ₽ to Black Card"),
            Triple(Value.RECEIVED, Bank.rule("Got {booked} ({received})", values = income), "Got 100 ₽ (90 ₽)"),
        )) {
            val case = Fixture(
                Bank.event(text), listOf(rule.copy(defaults = listOf(Bank.default()))), Bank.catalog, LookupState.NotConfigured,
            )
            handOff(case)
            saved = SavedStateHandle()
            val model = editor()
            val point = listOf<Pair<Value?, Reason>>(value to Reason.NOT_A_TRANSFER)
            assertEquals(point, model.open)

            model.type(TransactionType.TRANSFER)
            assertEquals(value, checkNotNull(model.editing).placed(value))
            // The sending side is not what the point is about.
            model.pick(SideRole.PRIMARY, Bank.blackCard)
            model.amount(AmountSlot.PRIMARY, "100", 0)
            assertEquals(point, model.open)
            assertEquals(point, restarted().open)

            if (value == Value.RECEIVED) model.amount(AmountSlot.DESTINATION, "90", 0) else {
                model.pick(SideRole.DESTINATION, Bank.elsewhere)
            }
            assertTrue("$value ${model.open}", model.open.isEmpty())
        }
    }

    @Test
    fun `a space in an empty field deals with no point`() {
        val rules = listOf(
            Bank.rule("Pay {booked} at {merchant}"), Bank.rule("Pay {booked} at {merchant} in {any}", number = 2),
        )
        handOff(Fixture(Bank.event("Pay 100 ₽ at Coffee in Mall"), rules, Bank.catalog, LookupState.NotConfigured))
        val model = editor()
        val point = listOf<Pair<Value?, Reason>>(Value.MERCHANT to Reason.CONFLICT)
        assertEquals(point, model.open)

        model.text(TransactionText.MERCHANT, " ")
        assertEquals(point, model.open)
        model.text(TransactionText.MERCHANT, "Coffee")
        assertTrue(model.open.isEmpty())
    }

    @Test
    fun `a version stored unheard deals with no point and brings none back`() {
        val model = unknownReceiver()
        model.pick(SideRole.PRIMARY, Bank.black)
        transactions.failureAfterSave = IllegalStateException()
        model.save(SaveAs.NEEDS_REVIEW)
        val again = restarted()
        again.text(TransactionText.NOTES, "Later")

        again.save(SaveAs.NEEDS_REVIEW)
        assertEquals(Ask.Stale, again.ask)
        again.keepMine()

        assertTrue(again.open.isEmpty())
        again.openAccount(SideRole.PRIMARY)
        again.pickAccount(SideRole.PRIMARY, null)
        assertEquals(1, again.open.size)
    }

    @Test
    fun `a ticked point stays in the list and can be unticked`() {
        handOff("T05")
        val model = editor()
        val points = checkNotNull(model.editing).openPoints()

        model.tick(points.first(), true)
        model.tick(points.first(), true)

        assertEquals(points, checkNotNull(model.editing).listedPoints())
        assertEquals(points.drop(1), checkNotNull(model.editing).openPoints())

        model.tick(points.first(), false)

        assertEquals(points, checkNotNull(model.editing).openPoints())
    }

    private fun tickAll(model: TransactionEditorViewModel) =
        checkNotNull(model.editing).openPoints().forEach { model.tick(it, true) }

    @Test
    fun `ticks survive recreation and ticked points are still named before a draft`() {
        handOff("T05")
        tickAll(editor())

        val model = restarted()

        assertTrue(model.open.isEmpty())
        assertFalse(checkNotNull(model.editing).listedPoints().isEmpty())
        model.save(SaveAs.DRAFT)
        assertEquals(Ask.Unstored(SaveAs.DRAFT), model.ask)
        assertTrue(transactions.saves.isEmpty())
    }

    /** Only the open points keep the case [id] from being approved: no value that is needed is missing. */
    private fun assertApprovedOnceTicked(id: String) {
        val proposal = handOff(id)
        val model = editor()
        model.save(SaveAs.APPROVED)
        assertEquals(Ask.Missing, model.ask)
        assertTrue(transactions.saves.isEmpty())
        model.dismiss()

        tickAll(model)
        model.save(SaveAs.APPROVED)

        assertNull(model.ask)
        assertEquals(Outcome.SAVED, model.outcome)
        assertStored(proposal, Review.APPROVED)
    }

    @Test
    fun `ticking every point allows approval`() = assertApprovedOnceTicked("T14")

    @Test
    fun `ticking the point of an amount that is not needed allows approval`() = assertApprovedOnceTicked("K06")

    @Test
    fun `leaving after a tick asks first and not after it is taken back`() {
        handOff("T05")
        val model = editor()
        val point = checkNotNull(model.editing).openPoints().first()

        model.tick(point, true)
        assertTrue(model.isDirty())

        model.tick(point, false)
        assertFalse(model.isDirty())
    }

    @Test
    fun `leaving after answering with the decimal reading asks first`() {
        handOff("K09")
        val model = editor()
        assertFalse(model.isDirty())

        model.answer(AmountSlot.PRIMARY, grouped = false)

        assertTrue(model.isDirty())
    }

    @Test
    fun `a section with an open point is open`() {
        handOff("T05")
        assertTrue(checkNotNull(editor().editing).expanded)

        handOff("T14")
        saved = SavedStateHandle()
        assertTrue(checkNotNull(editor().editing).classified)
    }

    @Test
    fun `with two institutions no reading of an unclear amount is taken from one of them`() {
        val currency = CurrencyId.random()
        val readings = listOf("1.234", "1234").map { Candidate.Amount(BigDecimal(it), currency) }
        val points = listOf(
            OpenPoint(Reason.AMBIGUOUS_NUMBER, Value.BOOKED, readings),
            OpenPoint(Reason.TWO_INSTITUTIONS),
        )
        val values = Transaction(TransactionId.random(), createdAt = 0, editedAt = 0, review = Review.DRAFT)

        val proposal = checkNotNull(proposalOf("event", Evaluation(RuleOutcome.REVIEW, values, openPoints = points)))

        assertTrue(proposal.ambiguous.isEmpty())
        assertNull(proposal.values.primary.money.currencyId)
    }

    @Test
    fun `a point is named as the field of the editor is`() {
        val expense = TransactionType.EXPENSE
        val transfer = TransactionType.TRANSFER

        assertEquals(R.string.transaction_field_original, pointName(Value.ORIGINAL, expense))
        assertEquals(R.string.transaction_field_merchant, pointName(Value.MERCHANT, expense))
        assertEquals(R.string.transaction_edit_amount, pointName(Value.BOOKED, expense))
        assertEquals(R.string.transaction_edit_amount_from, pointName(Value.BOOKED, transfer))
        assertEquals(R.string.transaction_edit_amount_to, pointName(Value.RECEIVED, transfer))
        assertEquals(R.string.transaction_field_account_expense, pointName(Value.ACCOUNT, expense))
        assertEquals(R.string.transaction_field_source_account, pointName(Value.ACCOUNT, transfer))
    }

    @Test
    fun `no point gives advice on the rule`() {
        // These say nothing of a rule.
        val shared = setOf(Reason.TRUNCATED_NUMBER, Reason.AMBIGUOUS_NUMBER, Reason.CATEGORY_DIRECTION)

        for (reason in Reason.entries - shared - Reason.ISSUE) {
            assertNotEquals("$reason", reasonText(reason), pointReason(reason))
        }
    }

    @Test
    fun `clearing a filled value brings its point back`() {
        handOff("K06")
        val model = editor()

        assertTrue(model.amount(AmountSlot.ORIGINAL, "135", 0))
        assertFalse(model.open.any { it.first == Value.ORIGINAL })

        assertTrue(model.amount(AmountSlot.ORIGINAL, "", 3))
        assertTrue(model.open.any { it.first == Value.ORIGINAL })
    }

    @Test
    fun `nothing overwrites the form after the start`() {
        handOff("K01")
        val model = editor()
        assertTrue(model.text(TransactionText.MERCHANT, "Mine"))

        // A second load and another proposal for the same notification.
        model.load()
        handOff("K01")
        model.load()

        assertEquals("Mine", model.form.values.merchant)
    }

    @Test
    fun `recreation keeps values and open points and overwrites nothing`() {
        handOff("T05")
        val model = editor()
        val points = model.open
        assertTrue(model.text(TransactionText.NOTES, "Mine"))

        for (next in listOf(editor(), restarted())) {
            assertEquals("Mine", next.form.values.notes)
            assertEquals("250", next.form.primary.text)
            assertEquals(points, next.open)
            assertNull(next.notice)
        }
    }

    @Test
    fun `recreation keeps an unanswered amount unanswered`() {
        handOff("K09")
        editor()

        val model = restarted()

        assertTrue(model.form.primary.read() is AmountReading.Unresolved)
        assertTrue(Value.BOOKED to Reason.AMBIGUOUS_NUMBER in model.open)
    }

    @Test
    fun `after the process died before the editor only time and link are there and it says so`() {
        handOff("K01")
        // As a new process: nothing is held in memory.
        proposals.clear(checkNotNull(token))

        val model = editor()

        assertEquals(R.string.transaction_proposal_lost, model.notice)
        assertOnlyTimeAndLink(model)
    }

    private fun assertOnlyTimeAndLink(model: TransactionEditorViewModel) {
        val values = model.form.values
        assertEquals(occurrenceOf(input.event), values.occurrence)
        assertEquals(setOf(input.event.id), checkNotNull(model.editing).events)
        assertEquals(
            Transaction(values.id, occurrence = values.occurrence, createdAt = 0, editedAt = 0, review = Review.DRAFT),
            values,
        )
        assertEquals("", model.form.primary.text)
        assertTrue(model.open.isEmpty())
    }

    /** A check of the notification that shows [linked], and the editor opened with what it hands over. */
    private fun addAnother(byHand: Boolean): TransactionEditorViewModel {
        handOff("K01")
        editor().save(SaveAs.DRAFT)
        val linked = stored.id.value
        val rules = FakeRuleRepository().also { it.add(*input.rules.toTypedArray()) }
        val source = object : LookupSource {
            override val state = MutableStateFlow(input.lookups)
        }
        val check = RuleCheckViewModel(
            input.event.id, finance, rules, events, transactions, source, proposals, Dispatchers.Unconfined,
        )
        check.refresh()
        saved = SavedStateHandle()
        if (byHand) {
            check.enterByHand()
            token = null
        } else {
            check.create()
            token = checkNotNull(check.token)
        }
        assertEquals(setOf(linked), transactions.events.keys.map { it.value }.toSet())
        return editor()
    }

    @Test
    fun `what the check showed as linked is not asked about again`() {
        for (byHand in listOf(false, true)) {
            transactions.stored.clear()
            transactions.events.clear()
            saved = SavedStateHandle()
            val model = addAnother(byHand)

            model.save(SaveAs.DRAFT)

            assertEquals("by hand: $byHand", Outcome.SAVED, model.outcome)
            assertEquals(2, transactions.stored.size)
        }
    }

    @Test
    fun `after the process died what the check showed is asked about at saving`() {
        addAnother(byHand = false)

        val model = restarted()
        model.save(SaveAs.DRAFT)

        assertEquals(Ask.Taken(SaveAs.DRAFT), model.ask)
        assertEquals(1, transactions.stored.size)
    }

    /** Another transaction of the notification, stored behind the back of the check. */
    private fun another() {
        val entry = transaction()
        transactions.add(entry)
        transactions.events[entry.id] = setOf(input.event.id)
    }

    private fun TransactionEditorViewModel.saveAsAnother() = saveAsAnother(checkNotNull(taken))

    @Test
    fun `saving as another after approve approves`() {
        handOff("K01")
        another()
        val model = editor()
        model.save(SaveAs.APPROVED)
        assertEquals(Ask.Taken(SaveAs.APPROVED), model.ask)

        model.saveAsAnother()

        assertEquals(Outcome.SAVED, model.outcome)
        assertEquals(Review.APPROVED, transactions.stored.last().transaction.review)
    }

    @Test
    fun `accepted points are not asked about again`() {
        handOff("T05")
        another()
        val model = editor()
        model.save(SaveAs.DRAFT)
        model.saveWithoutPoints()
        assertEquals(Ask.Taken(SaveAs.DRAFT), model.ask)

        model.saveAsAnother()

        assertEquals(Outcome.SAVED, model.outcome)
        assertEquals(2, transactions.stored.size)
    }

    @Test
    fun `what a check showed is dropped with its proposal`() {
        handOff("K01")
        another()
        val rules = FakeRuleRepository().also { it.add(*input.rules.toTypedArray()) }
        val source = object : LookupSource {
            override val state = MutableStateFlow(input.lookups)
        }
        val check = RuleCheckViewModel(
            input.event.id, finance, rules, events, transactions, source, proposals, Dispatchers.Unconfined,
        )
        check.refresh()
        check.create()

        // Back on the check before an editor took anything.
        check.refresh()

        assertEquals(emptySet<String>(), proposals.takeShown(input.event.id))
    }

    @Test
    fun `a token works once`() {
        handOff("K01")
        editor()
        saved = SavedStateHandle()

        val again = editor()

        assertOnlyTimeAndLink(again)
    }

    @Test
    fun `an unknown token gives nothing and leaves the proposal`() {
        handOff("K01")

        assertOnlyTimeAndLink(editor("00000000-0000-0000-0000-000000000000"))

        assertNotNull(proposals.take(checkNotNull(token), input.event.id))
    }

    @Test
    fun `entering by hand after an abandoned proposal starts empty`() {
        handOff("K01")

        val model = editor(route = null)

        assertNull(model.notice)
        assertOnlyTimeAndLink(model)
    }

    @Test
    fun `a proposal is only for its own notification`() {
        handOff("K01")

        assertNull(proposals.take(checkNotNull(token), "another"))
    }

    @Test
    fun `saved state and route carry nothing of the notification`() {
        handOff("T05")
        editor()

        val kept = saved.keys().joinToString { "${saved.get<Any>(it)}" } + token

        // The raw name that could not be used, the words around it, and the comment.
        for (text in listOf("mystery", "Оплата", "Карта", "Платёж", "Synthetic comment")) {
            assertFalse(text, text in kept)
        }
        assertTrue(Reason.UNKNOWN_NAME.name in kept)
    }
}
