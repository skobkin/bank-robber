package skobkin.bankrobber.ui.finance.transactions

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.storage.ReadOnlyCatalogException
import skobkin.bankrobber.finance.transactions.TransactionViolation
import skobkin.bankrobber.finance.transactions.TransactionRefused
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.finance.RuleViolation
import skobkin.bankrobber.finance.EntityKind
import skobkin.bankrobber.finance.IsoCurrencies
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.transactions.AccountOption
import skobkin.bankrobber.finance.transactions.AmountReading
import skobkin.bankrobber.finance.transactions.AmountSlot
import skobkin.bankrobber.finance.transactions.Occurrence
import skobkin.bankrobber.finance.transactions.PartialMoney
import skobkin.bankrobber.finance.transactions.Pick
import skobkin.bankrobber.finance.transactions.RebaseField
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.SelectionProblem
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionLimits
import skobkin.bankrobber.finance.transactions.TransactionText
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.amd
import skobkin.bankrobber.finance.transactions.card
import skobkin.bankrobber.finance.transactions.catalog
import skobkin.bankrobber.finance.transactions.drams
import skobkin.bankrobber.finance.transactions.groceries
import skobkin.bankrobber.finance.transactions.kzt
import skobkin.bankrobber.finance.transactions.money
import skobkin.bankrobber.finance.transactions.moreRubles
import skobkin.bankrobber.finance.transactions.rub
import skobkin.bankrobber.finance.transactions.rubles
import skobkin.bankrobber.finance.transactions.side
import skobkin.bankrobber.finance.transactions.tenge
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.StorageProblem
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.storage.StoredTransaction
import skobkin.bankrobber.ui.finance.CurrencyChoice
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.institutions.Outcome
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import skobkin.bankrobber.ui.stored as storedEvent

private const val NOW = 1_790_000_000_000
private val EVENT = UUID(0, 1).toString()

class TransactionEditorViewModelTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val finance = FakeFinanceRepository(catalog())
    private val repository = FakeTransactionRepository().also { it.catalog = { finance.catalog } }
    private val events = FakeEventLookups()
    private var saved = SavedStateHandle()

    private fun model(
        target: EditorTarget = EditorTarget.New(),
        separator: Char = '.',
        zone: String = "Asia/Yerevan",
    ): TransactionEditorViewModel =
        TransactionEditorViewModel(
            finance, repository, events, saved, target, separator, { NOW }, { ZoneId.of(zone) },
        ).also { it.load() }

    /** What the system keeps and gives back to a new process. */
    private fun restarted(target: EditorTarget = EditorTarget.New(), separator: Char = '.'): TransactionEditorViewModel {
        saved = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        return model(target, separator)
    }

    private val TransactionEditorViewModel.form get() = checkNotNull(editing).form
    private val TransactionEditorViewModel.values get() = form.values
    private val TransactionEditorViewModel.ask get() = checkNotNull(editing).ask

    private fun TransactionEditorViewModel.reading(slot: AmountSlot) = form.amount(slot).read()

    /** One change that brings the whole text, as a paste does. */
    private fun TransactionEditorViewModel.paste(slot: AmountSlot, text: String) =
        assertTrue(amount(slot, text, form.amount(slot).text.length))

    private fun TransactionEditorViewModel.type(slot: AmountSlot, text: String) {
        amount(slot, "", form.amount(slot).text.length)
        for (end in 1..text.length) assertTrue(amount(slot, text.take(end), 0))
    }

    private fun TransactionEditorViewModel.take(role: SideRole, account: AccountId?) {
        openAccount(role)
        pickAccount(role, account)
    }

    private fun TransactionEditorViewModel.takeCard(role: SideRole, card: CardId?) {
        openCard(role)
        pickCard(role, card)
    }

    private fun exact(value: String) = AmountReading.Exact(BigDecimal(value))

    private fun existing(entry: Transaction, revision: Long = 1): EditorTarget {
        repository.add(entry, revision = revision)
        return EditorTarget.Existing(entry.id)
    }

    private fun complete(review: Review = Review.DRAFT) = transaction(
        primary = side(drams, "7620", amd),
        original = money("10072.38", kzt),
        review = review,
    )

    private val stored get() = repository.stored.single().transaction

    // New entries and events.

    @Test
    fun openedForATransferItHasTheChangeAsUnsavedInput() {
        val income = transaction(TransactionType.INCOME, primary = side(drams, "20000", amd))
        existing(income)

        val model = model(EditorTarget.Existing(income.id, toTransfer = true))

        val values = model.preview()!!
        assertEquals(TransactionType.TRANSFER, values.type)
        assertEquals(drams, values.destination.accountId)
        assertNull(values.primary.accountId)
        assertNull(model.editing?.ask)
        assertTrue(model.isDirty())
        assertTrue(repository.saves.isEmpty())
    }

    @Test
    fun openedForATransferWhatWouldBeClearedIsNamedFirst() {
        val expense = transaction(primary = side(drams, "20000", amd)).copy(category = groceries)
        existing(expense)

        val model = model(EditorTarget.Existing(expense.id, toTransfer = true))

        assertEquals(TransactionType.TRANSFER, (model.editing?.ask as Ask.Clear).to)
        assertEquals(TransactionType.EXPENSE, model.preview()?.type)

        model.confirmClear()

        assertEquals(TransactionType.TRANSFER, model.preview()?.type)
        assertNull(model.preview()?.category)
    }

    @Test
    fun decliningWhatATransferWouldClearLeavesTheEditorWithNothingChanged() {
        val expense = transaction(primary = side(drams, "20000", amd)).copy(category = groceries)
        existing(expense)
        val target = EditorTarget.Existing(expense.id, toTransfer = true)
        model(target)

        // Also after the process died with the question on screen.
        val model = restarted(target)
        model.dismiss()

        assertEquals(Outcome.CLOSED, model.outcome)
        assertTrue(repository.saves.isEmpty())
    }

    @Test
    fun decliningAChangeOfTypeChosenInTheEditorStaysThere() {
        val expense = transaction(primary = side(drams, "20000", amd)).copy(category = groceries)
        val model = model(existing(expense))
        model.setType(TransactionType.TRANSFER)

        model.dismiss()

        assertNull(model.outcome)
        assertEquals(TransactionType.EXPENSE, model.preview()?.type)
    }

    @Test
    fun aNewEntryStartsNowInTheCurrentZoneWithNothingElse() {
        val model = model()

        assertEquals(EditorStatus.READY, model.status)
        assertEquals(Occurrence(NOW, 14_400, "Asia/Yerevan"), model.values.occurrence)
        assertNull(model.values.type)
        assertEquals("", model.form.primary.text)
        assertFalse(model.isDirty())
        model.clearTime()
        assertNull(model.values.occurrence)
        assertTrue(model.isDirty())
    }

    @Test
    fun theIdOfANewEntryIsMadeOnce() {
        val first = model().values.id

        assertEquals(first, restarted().values.id)
    }

    @Test
    fun anEntryFromANotificationTakesItsTimeAndLinkAndNothingElse() {
        val captured = storedEvent(1).let { it.copy(event = it.event.copy(id = EVENT, postTime = 1_780_000_000_000)) }
        events.lookups[EVENT] = EventLookup.Found(captured)

        val model = model(EditorTarget.New(EVENT))

        assertEquals(Occurrence(1_780_000_000_000, 0, "UTC"), model.values.occurrence)
        assertEquals(setOf(EVENT), model.editing?.events)
        assertEquals(Transaction(model.values.id, occurrence = model.values.occurrence, createdAt = 0, editedAt = 0, review = Review.DRAFT), model.values)
        assertEquals(listOf(EVENT), model.evidence.map { it.eventId })
    }

    @Test
    fun aDeletedNotificationStillGetsItsLink() {
        val model = model(EditorTarget.New(EVENT))

        model.save(SaveAs.DRAFT)

        assertEquals(setOf(EVENT), repository.events[model.values.id])
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun anOlderReadOfTheNotificationsDoesNotReplaceANewerOne() {
        events.lookups[EVENT] = EventLookup.Found(storedEvent(1))
        val model = model(EditorTarget.New(EVENT))
        val gate = CompletableDeferred<Unit>()
        events.gate = gate
        model.refreshEvidence()
        events.gate = null
        events.lookups[EVENT] = EventLookup.Missing

        model.refreshEvidence()
        gate.complete(Unit)

        assertEquals(listOf(EventLookup.Missing), model.evidence.map { it.lookup })
    }

    @Test
    fun anEntryThatIsGoneOrUnreadableSaysSo() {
        assertEquals(EditorStatus.GONE, model(EditorTarget.Existing(TransactionId.random())).status)

        val unreadable = TransactionId.random()
        repository.unreadable += unreadable
        assertEquals(EditorStatus.UNREADABLE, model(EditorTarget.Existing(unreadable)).status)
    }

    @Test
    fun aFailedLoadCanBeTriedAgain() {
        val target = existing(complete())
        repository.failure = IllegalStateException()
        val model = model(target)
        assertEquals(EditorStatus.FAILED, model.status)

        repository.failure = null
        model.load()

        assertEquals(EditorStatus.READY, model.status)
    }

    @Test
    fun aFailedLoadIsTriedAgainWhenTheStorageSignalsAChange() {
        val target = existing(complete())
        repository.failure = IllegalStateException()
        val model = model(target)
        assertEquals(EditorStatus.FAILED, model.status)

        repository.failure = null
        repository.changed()

        assertEquals(EditorStatus.READY, model.status)
    }

    @Test
    fun aLoadThatKeepsFailingIsNotRepeatedByItsOwnSignal() {
        val target = existing(complete())
        repository.failingReads = 100

        val model = model(target)

        assertEquals(EditorStatus.FAILED, model.status)
        // The first load and the retry that model() asks for.
        assertEquals(2, repository.finds)
    }

    // Everything survives the process.

    @Test
    fun inputBaseAndRevisionSurviveTheProcess() {
        val target = existing(complete(), revision = 4)
        val model = model(target)
        model.text(TransactionText.NOTES, "Synthetic note")
        model.paste(AmountSlot.PRIMARY, "1,234")
        repository.stored.clear()

        val again = restarted(target)

        assertEquals("Synthetic note", again.values.notes)
        assertEquals(4L, again.editing?.revision)
        assertTrue(again.reading(AmountSlot.PRIMARY) is AmountReading.Unresolved)
        assertTrue(again.isDirty())
    }

    // Stored amounts.

    @Test
    fun untouchedStoredAmountsStayExactWithACommaLocale() {
        val long = "1234567890".repeat(4) + "." + "123456789012345678901234567891"
        for (amount in listOf("1.234", long)) {
            repository.stored.clear()
            saved = SavedStateHandle()
            val entry = transaction(primary = side(drams, amount, amd))
            val target = existing(entry)
            model(target, ',').text(TransactionText.DESCRIPTION, "Synthetic")

            restarted(target, '.').save(SaveAs.KEEP)

            assertEquals(BigDecimal(amount), stored.primary.money.amount)
            assertEquals("Synthetic", stored.description)
        }
    }

    // Unresolved and invalid amounts.

    private fun transferEntry() = transaction(
        type = TransactionType.TRANSFER,
        primary = side(drams, "100", amd),
        destination = side(rubles, "20", rub),
    )

    /** [prepare] opens what the action is offered in, while the amounts are still fine. */
    private class Action(
        val name: String,
        val entry: (() -> Transaction)? = null,
        val prepare: (TransactionEditorViewModel) -> Unit = {},
        val run: (TransactionEditorViewModel) -> Unit,
    )

    /** Every action that uses amounts. */
    private fun actions(): List<Action> {
        fun picker(role: SideRole): (TransactionEditorViewModel) -> Unit = { it.openAccount(role) }
        val bare = { transaction(primary = side(drams, "100", amd)).copy(type = null) }
        return listOf(
            Action("same amount") { it.copyAmount() },
            Action("account picker") { it.openAccount(SideRole.PRIMARY) },
            Action("account of the same currency", prepare = picker(SideRole.PRIMARY)) {
                it.pickAccount(SideRole.PRIMARY, drams)
            },
            Action("account of another currency", prepare = picker(SideRole.PRIMARY)) {
                it.pickAccount(SideRole.PRIMARY, tenge)
            },
            Action("no account", prepare = picker(SideRole.PRIMARY)) { it.pickAccount(SideRole.PRIMARY, null) },
            Action("destination account", prepare = picker(SideRole.DESTINATION)) {
                it.pickAccount(SideRole.DESTINATION, rubles)
            },
            Action("move to original", prepare = {
                it.openAccount(SideRole.PRIMARY)
                it.pickAccount(SideRole.PRIMARY, tenge)
            }) { it.chooseAccountOption(AccountOption.MOVE_TO_ORIGINAL) },
            Action("currency") { it.openCurrency(AmountSlot.ORIGINAL) },
            Action("picked currency", prepare = { it.openCurrency(AmountSlot.ORIGINAL) }) {
                it.pickCurrency(CurrencyChoice.Stored(amd))
            },
            Action("no currency") { it.clearCurrency(AmountSlot.ORIGINAL) },
            Action("expense") { it.setType(TransactionType.EXPENSE) },
            Action("income") { it.setType(TransactionType.INCOME) },
            Action("transfer", entry = bare) { it.setType(TransactionType.TRANSFER) },
            Action("which side", entry = bare, prepare = { it.setType(TransactionType.TRANSFER) }) {
                it.answerSide(SideRole.PRIMARY)
            },
            Action("confirmed clearing", prepare = { it.setType(TransactionType.EXPENSE) }) { it.confirmClear() },
            Action("keep my changes", prepare = {
                it.text(TransactionText.MERCHANT, "Mine")
                changeElsewhere { stored -> stored.copy(notes = "Theirs") }
                it.save(SaveAs.KEEP)
                assertEquals(Ask.Stale, it.ask)
            }) { it.keepMine() },
            Action("save draft") { it.save(SaveAs.DRAFT) },
            Action("save for review") { it.save(SaveAs.NEEDS_REVIEW) },
            Action("save") { it.save(SaveAs.KEEP) },
            Action("approve") { it.save(SaveAs.APPROVED) },
        )
    }

    @Test
    fun anOpenQuestionOrABadAmountStopsEveryActionAndPointsAtTheField() {
        for (slot in AmountSlot.entries) {
            for (text in listOf("1,234", "1.2.3")) {
                for (action in actions()) {
                    repository.stored.clear()
                    saved = SavedStateHandle()
                    val entry = action.entry?.invoke() ?: transferEntry()
                    val target = existing(entry)
                    model(target).also(action.prepare).paste(slot, text)
                    val model = restarted(target)
                    val before = model.editing
                    val refusals = model.refusals
                    val saves = repository.saves.size

                    action.run(model)

                    val case = "${action.name}, $slot, $text"
                    assertEquals(case, before?.form, model.form)
                    assertTrue(case, model.ask == null || model.ask == before?.ask)
                    assertEquals(case, slot, model.attention)
                    assertTrue(case, model.refusals > refusals)
                    assertEquals(case, saves, repository.saves.size)
                }
            }
        }
    }

    @Test
    fun aPasteAfterTheAppChangedTheTextIsAskedToo() {
        val entry = transaction(
            type = TransactionType.TRANSFER,
            primary = side(rubles, "100", rub),
            destination = side(moreRubles, null, rub),
        )
        val model = model(existing(entry))
        model.copyAmount()
        assertEquals("100", model.form.destination.text)

        // The cursor is at the end of the text the app put there: nothing is replaced.
        model.amount(AmountSlot.DESTINATION, "100,234", 0)
        assertTrue(model.reading(AmountSlot.DESTINATION) is AmountReading.Unresolved)
        model.answer(AmountSlot.DESTINATION, grouped = false)
        model.copyAmount()
        model.paste(AmountSlot.DESTINATION, "1,234")

        assertTrue(model.reading(AmountSlot.DESTINATION) is AmountReading.Unresolved)
    }

    @Test
    fun afterTheAnswerTheSameActionUsesTheChosenAmount() {
        for ((grouped, amount) in listOf(false to "1.234", true to "1234")) {
            repository.stored.clear()
            repository.saves.clear()
            saved = SavedStateHandle()
            val model = model()
            model.paste(AmountSlot.PRIMARY, "1,234")
            model.save(SaveAs.DRAFT)
            assertTrue(repository.saves.isEmpty())

            model.answer(AmountSlot.PRIMARY, grouped)
            assertEquals(exact(amount), model.reading(AmountSlot.PRIMARY))
            model.save(SaveAs.DRAFT)

            assertEquals(BigDecimal(amount), stored.primary.money.amount)
        }
    }

    @Test
    fun aPasteOverASelectionIsAsked() {
        val model = model()
        model.type(AmountSlot.PRIMARY, "1,23")

        model.amount(AmountSlot.PRIMARY, "1,234", 4)

        assertTrue(model.reading(AmountSlot.PRIMARY) is AmountReading.Unresolved)
    }

    @Test
    fun tooLongInputIsRefusedWholeAndSaysSo() {
        val model = model()
        model.text(TransactionText.MERCHANT, "Example")

        assertFalse(model.text(TransactionText.MERCHANT, "x".repeat(201)))
        assertEquals("Example", model.values.merchant)
        assertEquals(Refused(TransactionText.MERCHANT, 200), model.tooLong)
        assertFalse(model.amount(AmountSlot.PRIMARY, "1".repeat(101), 0))
        assertEquals("", model.form.primary.text)
        assertEquals(Refused(AmountSlot.PRIMARY, AMOUNT_INPUT), model.tooLong)
    }

    private fun TransactionEditorViewModel.refuse(slot: AmountSlot) {
        assertFalse(amount(slot, "1".repeat(AMOUNT_INPUT + 1), 0))
        assertEquals(Refused(slot, AMOUNT_INPUT), tooLong)
    }

    @Test
    fun aRefusedPasteIsForgottenOnceTheAppChangesTheAmount() {
        val model = model()
        model.paste(AmountSlot.PRIMARY, "1,234")
        model.refuse(AmountSlot.PRIMARY)
        model.answer(AmountSlot.PRIMARY, grouped = true)
        assertNull(model.tooLong)

        // The amount moves to the other side.
        model.refuse(AmountSlot.PRIMARY)
        model.setType(TransactionType.TRANSFER)
        model.answerSide(SideRole.DESTINATION)

        assertEquals("", model.form.primary.text)
        assertNull(model.tooLong)
    }

    @Test
    fun sameAmountForgetsARefusalEvenOfAnAmountThatWasThereAlready() {
        val entry = transaction(
            type = TransactionType.TRANSFER,
            primary = side(rubles, "100", rub),
            destination = side(moreRubles, "100", rub),
        )
        val model = model(existing(entry))
        model.refuse(AmountSlot.DESTINATION)

        model.copyAmount()

        assertNull(model.tooLong)
        // Another field keeps its message.
        assertFalse(model.text(TransactionText.NOTES, "x".repeat(TransactionLimits.NOTES + 1)))
        model.copyAmount()
        assertEquals(Refused(TransactionText.NOTES, TransactionLimits.NOTES), model.tooLong)
    }

    @Test
    fun movingOntoANewerVersionForgetsWhatWasRefused() {
        val model = model(existing(complete()))
        model.text(TransactionText.MERCHANT, "Mine")
        assertFalse(model.text(TransactionText.NOTES, "x".repeat(TransactionLimits.NOTES + 1)))
        changeElsewhere { it.copy(notes = "Theirs") }
        model.save(SaveAs.KEEP)

        model.keepMine()

        assertEquals("Theirs", model.values.notes)
        assertNull(model.tooLong)
    }

    // Account and currency.

    @Test
    fun anAccountOfTheSameCurrencyOrForABareAmountAppliesAtOnce() {
        val model = model()
        model.type(AmountSlot.PRIMARY, "7620")

        model.take(SideRole.PRIMARY, drams)

        assertNull(model.ask)
        assertEquals(drams, model.values.primary.accountId)
        assertEquals(amd, model.values.primary.money.currencyId)
    }

    @Test
    fun theForeignPurchaseStaysOneEntryThroughApprovalCorrectionAndSettlement() {
        events.lookups[EVENT] = EventLookup.Found(storedEvent(1))
        val model = model(EditorTarget.New(EVENT))
        model.setType(TransactionType.EXPENSE)
        model.type(AmountSlot.PRIMARY, "7620")
        model.openCurrency(AmountSlot.PRIMARY)
        model.pickCurrency(CurrencyChoice.Stored(amd))

        model.take(SideRole.PRIMARY, tenge)
        assertEquals(Ask.AccountCurrency(SideRole.PRIMARY, tenge), model.ask)
        model.chooseAccountOption(AccountOption.MOVE_TO_ORIGINAL)
        model.paste(AmountSlot.PRIMARY, "10 072,38")
        model.setSettlement(Settlement.PENDING)
        model.save(SaveAs.APPROVED)
        val id = stored.id
        assertEquals(1, repository.saves.size)
        assertEquals(Review.APPROVED, stored.review)
        assertEquals(Settlement.PENDING, stored.settlement)
        assertEquals(setOf(EVENT), repository.events[id])

        saved = SavedStateHandle()
        val editor = model(EditorTarget.Existing(id))
        editor.type(AmountSlot.PRIMARY, "10080.01")
        assertTrue(editor.factsChanged())
        editor.setSettlement(Settlement.SETTLED)
        editor.save(SaveAs.APPROVED)

        assertEquals(id, stored.id)
        assertEquals(Review.APPROVED, stored.review)
        assertEquals(Settlement.SETTLED, stored.settlement)
        assertEquals(side(tenge, "10080.01", kzt), stored.primary)
        assertEquals(money("7620", amd), stored.original)
    }

    @Test
    fun theAmbiguousCreditShowsItsGapAndIsApprovedOnceTheAccountIsKnown() {
        val model = model()
        model.setType(TransactionType.INCOME)
        model.paste(AmountSlot.PRIMARY, "2 103,10")
        model.openCurrency(AmountSlot.PRIMARY)
        model.pickCurrency(CurrencyChoice.Stored(rub))
        model.save(SaveAs.NEEDS_REVIEW)
        assertEquals(money("2103.1", rub), stored.primary.money)
        assertNull(stored.primary.accountId)

        val id = stored.id
        saved = SavedStateHandle()
        val editor = model(EditorTarget.Existing(id))
        editor.save(SaveAs.APPROVED)
        assertEquals(Ask.Missing, editor.ask)
        editor.dismiss()
        editor.take(SideRole.PRIMARY, rubles)
        editor.save(SaveAs.APPROVED)

        assertEquals(Review.APPROVED, stored.review)
        assertEquals(side(rubles, "2103.1", rub), stored.primary)
    }

    @Test
    fun cancellingAnAccountChoiceChangesNothing() {
        val entry = transaction(primary = side(drams, "100", amd), original = money("5", kzt))
        val model = model(existing(entry))
        val before = model.form

        model.take(SideRole.PRIMARY, rubles)
        model.dismiss()

        assertEquals(before, model.form)
        assertNull(model.ask)
    }

    @Test
    fun aDifferentOriginalIsReplacedOnlyOnRequest() {
        val entry = transaction(primary = side(drams, "100", amd), original = money("5", kzt))
        val model = model(existing(entry))

        model.take(SideRole.PRIMARY, rubles)
        model.chooseAccountOption(AccountOption.KEEP_ORIGINAL_DROP_AMOUNT)

        assertEquals("", model.form.primary.text)
        assertEquals(exact("5"), model.reading(AmountSlot.ORIGINAL))
        assertEquals(rubles, model.values.primary.accountId)
    }

    @Test
    fun anAmountThatMovesToTheOriginalIsShown() {
        val model = model(existing(transaction(primary = side(drams, "100", amd))))
        assertEquals(false, model.editing?.expanded)

        model.take(SideRole.PRIMARY, rubles)
        model.chooseAccountOption(AccountOption.MOVE_TO_ORIGINAL)
        assertEquals(true, model.editing?.expanded)

        model.expand(false)
        model.type(AmountSlot.PRIMARY, "200")
        model.take(SideRole.PRIMARY, tenge)
        model.chooseAccountOption(AccountOption.REPLACE_ORIGINAL)

        assertEquals(exact("200"), model.reading(AmountSlot.ORIGINAL))
        assertEquals(true, model.editing?.expanded)
    }

    @Test
    fun aCurrencyMadeElsewhereGoesToTheFieldThatAskedForIt() {
        val model = model()
        model.openCurrency(AmountSlot.ORIGINAL)
        model.leaveForNewCurrency()
        assertNull(model.ask)

        val again = restarted()
        again.currencyCreated(kzt)

        assertEquals(kzt, again.values.original.currencyId)
    }

    @Test
    fun theFormOfANewCurrencyIsNotOpenedWhileAnotherChoiceIsStored() {
        val model = model()
        model.openCurrency(AmountSlot.PRIMARY)
        val gate = CompletableDeferred<Unit>().also { finance.gate = it }
        model.pickCurrency(CurrencyChoice.Template(checkNotNull(IsoCurrencies.find("USD"))))

        assertFalse(model.leaveForNewCurrency())
        gate.complete(Unit)

        // Nor once that choice has closed the picker.
        assertFalse(model.leaveForNewCurrency())
        assertEquals("USD", finance.catalog.currencies[model.values.primary.money.currencyId]?.code)

        model.openCurrency(AmountSlot.PRIMARY)
        assertTrue(model.leaveForNewCurrency())
        model.currencyCreated(kzt)
        assertEquals(kzt, model.values.primary.money.currencyId)
    }

    @Test
    fun aCardWithoutALinkIsLinkedOnlyOnItsOwnConfirmationOrDropped() {
        val model = model()
        model.take(SideRole.PRIMARY, moreRubles)
        model.takeCard(SideRole.PRIMARY, card)
        assertEquals(listOf(SideRole.PRIMARY), model.unlinkedCards(finance.catalog))
        assertTrue(model.editing!!.expanded)

        model.askLinkCard(SideRole.PRIMARY)
        assertEquals(0, finance.updates)
        model.linkCard()

        assertEquals(setOf(rubles, moreRubles), finance.catalog.cards.getValue(card).accountIds)
        assertEquals(emptyList<SideRole>(), model.unlinkedCards(finance.catalog))
        assertNull(model.ask)

        model.removeCard(SideRole.PRIMARY)
        assertNull(model.values.primary.cardId)
    }

    @Test
    fun aRefusedCardStaysAtTheCardAndKeepsTheInput() {
        val model = model()
        model.take(SideRole.PRIMARY, moreRubles)
        model.takeCard(SideRole.PRIMARY, card)
        model.type(AmountSlot.PRIMARY, "5")

        model.save(SaveAs.DRAFT)

        assertTrue(model.selectionProblems.single() is SelectionProblem.CardNotLinked)
        assertEquals("5", model.form.primary.text)
        assertNull(model.outcome)
    }

    // Type.

    @Test
    fun aChangeOfTypeThatDropsSomethingIsShownFirst() {
        val entry = transaction(
            type = TransactionType.TRANSFER,
            primary = side(drams, "100", amd),
            destination = side(rubles, "20", rub),
        )
        val model = model(existing(entry))

        model.setType(TransactionType.EXPENSE)
        assertEquals(Ask.Clear(TransactionType.EXPENSE, null), model.ask)
        assertEquals(TransactionType.TRANSFER, model.values.type)
        model.confirmClear()

        assertEquals(TransactionType.EXPENSE, model.values.type)
        assertTrue(model.values.destination.isEmpty)
        assertEquals("", model.form.destination.text)
        assertEquals("100", model.form.primary.text)
    }

    @Test
    fun aTransferOfAnEntryWithoutATypeAsksWhichSideItWas() {
        val model = model()
        model.type(AmountSlot.PRIMARY, "100")

        model.setType(TransactionType.TRANSFER)
        assertEquals(Ask.WhichSide(TransactionType.TRANSFER), model.ask)
        model.answerSide(SideRole.DESTINATION)

        assertEquals("", model.form.primary.text)
        assertEquals(exact("100"), model.reading(AmountSlot.DESTINATION))
    }

    @Test
    fun sameAmountCopiesBetweenSidesOfOneCurrency() {
        val entry = transaction(
            type = TransactionType.TRANSFER,
            primary = side(rubles, "100", rub),
            destination = side(moreRubles, currency = rub),
        )
        val model = model(existing(entry))

        model.copyAmount()

        assertEquals(exact("100"), model.reading(AmountSlot.DESTINATION))
    }

    // Time.

    @Test
    fun theTimeOfAnotherZoneIsEditedInThatZone() {
        val entry = transaction(occurrence = Occurrence(0, 3_600, "Europe/Paris"))
        val model = model(existing(entry))

        model.openTime()
        model.pickTime(10, 30)

        // Winter in Paris: UTC+1 on 1970-01-01.
        assertEquals(Occurrence(9 * 3_600_000L + 30 * 60_000, 3_600, "Europe/Paris"), model.values.occurrence)
    }

    @Test
    fun aDateOrTimeConfirmedUnchangedStaysExact() {
        // The offset is one that the zone does not have by today's rules.
        val exact = Occurrence(1_780_000_012_345, 10_800, "Asia/Yerevan")
        val model = model(existing(complete().copy(occurrence = exact)))
        val local = Instant.ofEpochMilli(exact.at).atOffset(ZoneOffset.ofTotalSeconds(exact.offsetSeconds))

        model.openTime()
        model.pickTime(local.hour, local.minute)
        assertEquals(exact, model.values.occurrence)
        assertNull(model.ask)
        model.openDate()
        model.pickDate(local.toLocalDate().toEpochDay())
        assertEquals(exact, model.values.occurrence)
        assertFalse(model.isDirty())
    }

    @Test
    fun aDateForAClearedTimeAsksForTheTimeToo() {
        val model = model()
        model.clearTime()

        model.openDate()
        model.pickDate(1)
        assertEquals(Ask.PickTime(1), model.ask)
        assertNull(model.values.occurrence)
        model.pickTime(0, 0)

        assertEquals(Occurrence(86_400_000L - 14_400_000, 14_400, "Asia/Yerevan"), model.values.occurrence)
    }

    @Test
    fun aNewTimeThatComesTwiceIsTheFirstEvenWhereWinterIsUtc() {
        val model = model(zone = "Europe/London")
        model.clearTime()
        model.openDate()
        model.pickDate(LocalDate.of(2026, 10, 25).toEpochDay())
        model.pickTime(1, 30)
        val first = Instant.parse("2026-10-25T00:30:00Z").toEpochMilli()
        assertEquals(Occurrence(first, 3_600, "Europe/London"), model.values.occurrence)
    }

    // Saving.

    @Test
    fun approvalSaysWhatIsMissingAndStoresNothing() {
        val model = model()

        model.save(SaveAs.APPROVED)

        assertEquals(Ask.Missing, model.ask)
        assertTrue(repository.saves.isEmpty())
    }

    @Test
    fun onlyAChangeOfFactsAsksForANewApproval() {
        val model = model(existing(complete(Review.APPROVED)))
        model.text(TransactionText.MERCHANT, "Example Market")
        assertFalse(model.factsChanged())

        model.type(AmountSlot.PRIMARY, "7621")

        assertTrue(model.factsChanged())
    }

    @Test
    fun oneSaveIsAcceptedHoweverOftenItIsAskedFor() {
        val model = model()
        val gate = CompletableDeferred<Unit>().also { repository.gate = it }

        model.save(SaveAs.DRAFT)
        model.save(SaveAs.DRAFT)
        model.save(SaveAs.NEEDS_REVIEW)
        gate.complete(Unit)
        model.save(SaveAs.DRAFT)

        assertEquals(1, repository.saves.size)
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun nothingIsWrittenAfterDiscarding() {
        val model = model()

        model.discard()
        model.save(SaveAs.DRAFT)

        assertTrue(repository.saves.isEmpty())
        assertEquals(Outcome.CLOSED, model.outcome)
    }

    @Test
    fun aFailedSaveKeepsTheInput() {
        val model = model()
        model.text(TransactionText.MERCHANT, "Example Market")
        repository.changeFailure = NotWritableException(RuntimeException())

        model.save(SaveAs.DRAFT)

        assertEquals(R.string.finance_failed_not_writable, model.error)
        assertEquals("Example Market", model.values.merchant)
        assertNull(model.outcome)
    }

    @Test
    fun aSaveThatMayHaveArrivedRemembersWhatItSent() {
        val model = model()
        model.text(TransactionText.MERCHANT, "Example Market")
        repository.gate = CompletableDeferred()
        repository.changeFailure = NotWritableException(RuntimeException())
        model.save(SaveAs.DRAFT)

        // The commit failed and nothing could be read back: the storage is unavailable then.
        finance.stored = FinanceState.Unavailable(StorageProblem.NOT_WRITABLE)
        runBlocking { finance.retry() }
        repository.gate?.complete(Unit)

        assertEquals("Example Market", model.editing?.sent?.merchant)
    }

    // Stale saves.

    @Test
    fun theSettlementAloneIsSavedWithoutAQuestionAboutApproval() {
        val model = model(existing(complete(Review.APPROVED)))

        model.setSettlement(Settlement.SETTLED)

        assertTrue(model.isDirty())
        assertFalse(model.factsChanged())
        model.save(SaveAs.KEEP)
        assertEquals(Outcome.SAVED, model.outcome)
        assertEquals(Settlement.SETTLED, stored.settlement)
        assertEquals(Review.APPROVED, stored.review)
    }

    @Test
    fun theChosenSettlementSurvivesTheProcess() {
        val target = existing(complete())
        model(target).setSettlement(Settlement.PENDING)

        val model = restarted(target)

        assertEquals(Settlement.PENDING, model.values.settlement)
        assertTrue(model.isDirty())
    }

    @Test
    fun aSettlementChangedOnBothSidesIsAConflict() {
        val model = model(existing(complete()))
        model.setSettlement(Settlement.PENDING)
        changeElsewhere { it.copy(settlement = Settlement.SETTLED) }
        model.save(SaveAs.KEEP)

        model.keepMine()

        assertEquals(listOf(RebaseField.SETTLEMENT), model.rebaseOf()?.conflicts)
        assertEquals(Settlement.SETTLED, stored.settlement)
        model.choose(RebaseField.SETTLEMENT, Pick.FIRST)
        model.confirmConflicts()
        assertEquals(Settlement.PENDING, model.values.settlement)
        assertEquals(Settlement.SETTLED, stored.settlement)
    }

    private fun changeElsewhere(change: (Transaction) -> Transaction) {
        val now = repository.stored.single()
        repository.stored[0] = StoredTransaction(change(now.transaction), now.revision + 1)
    }

    @Test
    fun aStaleSaveAsksAndCancelKeepsTheInput() {
        val model = model(existing(complete()))
        model.text(TransactionText.MERCHANT, "Mine")
        changeElsewhere { it.copy(notes = "Theirs") }

        model.save(SaveAs.KEEP)
        assertEquals(Ask.Stale, model.ask)
        model.dismiss()

        assertEquals("Mine", model.values.merchant)
        assertNull(stored.merchant)
    }

    @Test
    fun keepingMyChangesMovesThemOntoTheNewVersionUnsaved() {
        val model = model(existing(complete()))
        model.text(TransactionText.MERCHANT, "Mine")
        changeElsewhere { it.copy(notes = "Theirs") }
        model.save(SaveAs.KEEP)

        model.keepMine()

        assertNull(model.ask)
        assertEquals("Mine", model.values.merchant)
        assertEquals("Theirs", model.values.notes)
        assertEquals(2L, model.editing?.revision)
        assertTrue(model.isDirty())
        assertNotNull(model.notice)
        assertNull(stored.merchant)

        model.save(SaveAs.KEEP)
        assertEquals("Mine", stored.merchant)
        assertEquals("Theirs", stored.notes)
    }

    @Test
    fun detailsThatOnlyTheNewVersionHasAreShown() {
        val model = model(existing(complete().copy(original = PartialMoney.NONE)))
        assertEquals(false, model.editing?.expanded)
        model.setSettlement(Settlement.SETTLED)
        changeElsewhere { it.copy(original = money("10", kzt)) }
        model.save(SaveAs.KEEP)

        model.keepMine()

        assertEquals(money("10", kzt), model.preview()?.original)
        assertEquals(true, model.editing?.expanded)
    }

    @Test
    fun conflictsAreDecidedOneByOneBeforeTheResultIsThere() {
        val target = existing(complete())
        model(target).apply {
            text(TransactionText.MERCHANT, "Mine")
            type(AmountSlot.PRIMARY, "1")
            changeElsewhere { it.copy(merchant = "Theirs", primary = side(drams, "2", amd)) }
            save(SaveAs.KEEP)
            keepMine()
        }
        val model = restarted(target)
        val conflicts = model.ask as Ask.Conflicts
        assertTrue(conflicts.choices.isEmpty())

        model.choose(RebaseField.MERCHANT, Pick.SECOND)
        model.confirmConflicts()
        assertTrue(model.ask is Ask.Conflicts)
        model.choose(RebaseField.PRIMARY_AMOUNT, Pick.FIRST)
        model.confirmConflicts()

        assertNull(model.ask)
        assertEquals("Theirs", model.values.merchant)
        assertEquals(exact("1"), model.reading(AmountSlot.PRIMARY))
        assertEquals(2L, model.editing?.revision)
        assertTrue(model.isDirty())
    }

    @Test
    fun discardingMyChangesReloadsTheStoredVersion() {
        val model = model(existing(complete()))
        model.text(TransactionText.MERCHANT, "Mine")
        changeElsewhere { it.copy(notes = "Theirs") }
        model.save(SaveAs.KEEP)

        model.discardMine()

        assertNull(model.values.merchant)
        assertEquals("Theirs", model.values.notes)
        assertEquals(2L, model.editing?.revision)
        assertFalse(model.isDirty())
    }

    @Test
    fun aDeletedEntryCanOnlyBecomeANewOneOnRequest() {
        val entry = complete()
        repository.events[entry.id] = setOf(EVENT)
        existing(entry)
        val target = EditorTarget.Existing(entry.id)
        val editor = model(target)
        editor.text(TransactionText.MERCHANT, "Mine")
        repository.stored.clear()

        editor.save(SaveAs.KEEP)
        assertEquals(Ask.Gone, editor.ask)
        editor.dismiss()
        editor.save(SaveAs.KEEP)
        assertTrue(repository.stored.isEmpty())
        editor.saveAsNew()

        assertNull(editor.editing?.base)
        assertNull(editor.editing?.revision)
        assertTrue(editor.values.id != entry.id)
        assertEquals("Mine", editor.values.merchant)
        assertNull(editor.savedInstead)
        editor.save(SaveAs.DRAFT)
        assertEquals("Mine", stored.merchant)
        assertEquals(setOf(EVENT), repository.events[stored.id])
        assertEquals(stored.id, editor.savedInstead)

        // Also in a new process, here one that died before it heard of the save.
        val again = restarted(target)
        again.save(SaveAs.DRAFT)
        assertEquals(stored.id, again.savedInstead)

        // Not when the input is dropped, nor when the entry that was opened is saved.
        val dropped = restarted(target)
        dropped.discard()
        assertNull(dropped.savedInstead)
        saved = SavedStateHandle()
        repository.stored.clear()
        val usual = model(existing(complete()))
        usual.save(SaveAs.KEEP)
        assertEquals(Outcome.SAVED, usual.outcome)
        assertNull(usual.savedInstead)
    }

    @Test
    fun anEntryStoredBeforeTheProcessDiedCountsAsSaved() {
        val model = model(EditorTarget.New(EVENT))
        model.text(TransactionText.MERCHANT, "Example Market ")
        val before = saved.keys().associateWith { saved.get<Any>(it) }
        model.save(SaveAs.NEEDS_REVIEW)
        assertEquals(1, repository.stored.size)
        // The process died before the answer: the state is the one from before the save.
        saved = SavedStateHandle(before)
        val again = model(EditorTarget.New(EVENT))
        again.text(TransactionText.MERCHANT, "Example Market")

        again.save(SaveAs.NEEDS_REVIEW)

        assertEquals(Outcome.SAVED, again.outcome)
        assertEquals(1, repository.stored.size)
    }

    @Test
    fun aDifferentVersionUnderTheNewIdIsTreatedAsStale() {
        val target = EditorTarget.New()
        val model = model(target)
        model.text(TransactionText.MERCHANT, "First")
        repository.failureAfterSave = IllegalStateException()
        model.save(SaveAs.DRAFT)
        val again = restarted(target)
        again.text(TransactionText.MERCHANT, "Second")

        again.save(SaveAs.DRAFT)
        assertEquals(Ask.Stale, again.ask)
        again.keepMine()
        again.save(SaveAs.KEEP)

        assertEquals("Second", stored.merchant)
        assertEquals(1, repository.stored.size)
    }

    @Test
    fun aSaveThatFailedAfterStoringIsFoundAsSaved() {
        val model = model()
        repository.failureAfterSave = IllegalStateException()
        model.save(SaveAs.DRAFT)
        assertEquals(R.string.transaction_failed_change, model.error)

        model.save(SaveAs.DRAFT)

        assertEquals(Outcome.SAVED, model.outcome)
        assertEquals(1, repository.stored.size)
    }

    // Refusals that leave nothing behind.

    @Test
    fun aRefusedSaveDoesNotBecomeTheBaseOfALaterRebase() {
        val refusals = listOf(
            ReadOnlyCatalogException(),
            NotWritableException(RuntimeException()),
            TransactionRefused(TransactionViolation.TooLong(TransactionText.NOTES, 1)),
        )
        for (refusal in refusals) {
            repository.stored.clear()
            repository.changeFailure = null
            saved = SavedStateHandle()
            val target = EditorTarget.New()
            val model = model(target)
            model.type(AmountSlot.PRIMARY, "1")
            repository.failureAfterSave = IllegalStateException()
            model.save(SaveAs.DRAFT)
            val again = restarted(target)
            again.type(AmountSlot.PRIMARY, "2")
            repository.changeFailure = refusal
            again.save(SaveAs.DRAFT)
            repository.changeFailure = null

            again.save(SaveAs.DRAFT)
            assertEquals(Ask.Stale, again.ask)
            again.keepMine()

            assertEquals(refusal.javaClass.name, exact("2"), again.reading(AmountSlot.PRIMARY))
        }
    }

    @Test
    fun anUnclearFailureKeepsWhatWasSentAsTheBase() {
        val target = EditorTarget.New()
        val model = model(target)
        model.type(AmountSlot.PRIMARY, "1")
        repository.failureAfterSave = IllegalStateException()
        model.save(SaveAs.DRAFT)

        assertEquals(BigDecimal("1"), model.editing?.sent?.primary?.money?.amount)
    }

    @Test
    fun aRefusalAtAnAmountFieldPointsAtIt() {
        val refusals = listOf(
            TransactionViolation.AmountNotPositive(AmountSlot.ORIGINAL),
            TransactionViolation.CurrencyMissing(AmountSlot.ORIGINAL),
            TransactionViolation.AmountNotPositive(AmountSlot.PRIMARY),
        )
        for (violation in refusals) {
            saved = SavedStateHandle()
            val model = model()
            repository.changeFailure = TransactionRefused(violation)

            model.save(SaveAs.DRAFT)

            val slot = (violation as? TransactionViolation.AmountNotPositive)?.slot
                ?: (violation as TransactionViolation.CurrencyMissing).slot
            assertEquals(slot, model.attention)
            assertEquals(slot == AmountSlot.ORIGINAL, model.editing?.expanded)
        }
    }

    // A picker that is fading out.

    @Test
    fun aSecondChoiceAfterThePickerClosedChangesNothing() {
        val model = model()
        model.take(SideRole.PRIMARY, drams)
        model.pickAccount(SideRole.PRIMARY, rubles)

        assertEquals(drams, model.values.primary.accountId)
        assertNull(model.ask)

        model.takeCard(SideRole.PRIMARY, card)
        model.pickCard(SideRole.PRIMARY, null)

        assertEquals(card, model.values.primary.cardId)

        model.take(SideRole.PRIMARY, tenge)
        model.pickAccount(SideRole.PRIMARY, rubles)

        assertEquals(drams, model.values.primary.accountId)
    }

    // Saved state that cannot be read.

    private fun damaged(target: EditorTarget): TransactionEditorViewModel {
        val kept = saved.keys().associateWith { saved.get<Any>(it) }
        saved = SavedStateHandle(kept + ("editing" to "{\"Synthetic"))
        return model(target)
    }

    @Test
    fun aSavedInputThatCannotBeReadIsDroppedWithAWord() {
        val target = existing(complete())
        model(target).text(TransactionText.MERCHANT, "Example")

        val model = damaged(target)

        assertEquals(EditorStatus.READY, model.status)
        assertNull(model.values.merchant)
        assertEquals(R.string.transaction_input_lost, model.notice)
        assertFalse(model.isDirty())
    }

    @Test
    fun aNewEntryThatWasStoredIsNotStoredAgainAfterItsInputWasLost() {
        val target = EditorTarget.New(EVENT)
        val model = model(target)
        repository.failureAfterSave = IllegalStateException()
        model.save(SaveAs.DRAFT)

        val again = damaged(target)

        assertEquals(1L, again.editing?.revision)
        again.save(SaveAs.KEEP)
        assertEquals(1, repository.stored.size)
    }

    @Test
    fun theSameHoldsForAnEntryMadeFromADeletedOne() {
        val entry = complete()
        existing(entry)
        val target = EditorTarget.New()
        val model = model(target)
        model.type(AmountSlot.PRIMARY, "1")
        repository.failureAfterSave = IllegalStateException()
        model.save(SaveAs.DRAFT)
        model.type(AmountSlot.PRIMARY, "2")
        model.save(SaveAs.DRAFT)
        model.keepMine()
        repository.stored.removeAll { it.transaction.id != entry.id }
        model.save(SaveAs.DRAFT)
        assertEquals(Ask.Gone, model.ask)
        model.saveAsNew()
        repository.failureAfterSave = IllegalStateException()
        model.save(SaveAs.DRAFT)
        val count = repository.stored.size

        val again = damaged(target)
        again.save(SaveAs.DRAFT)

        assertEquals(count, repository.stored.size)
    }

    // Small words.

    @Test
    fun aNotificationThatCannotBeReadIsSaid() {
        for (lookup in listOf(EventLookup.Missing, EventLookup.Unreadable, EventLookup.Unavailable)) {
            saved = SavedStateHandle()
            events.lookups[EVENT] = lookup

            val model = model(EditorTarget.New(EVENT))

            assertEquals(R.string.transaction_event_unread, model.notice)
            assertEquals(setOf(EVENT), model.editing?.events)
        }
    }

    @Test
    fun aRefusedCardLinkIsAboutTheCardThatWasAskedFor() {
        val model = model()
        model.take(SideRole.PRIMARY, moreRubles)
        model.takeCard(SideRole.PRIMARY, card)
        finance.updateFailure = RuleViolation(Violation.UsedByTransactions(EntityKind.CARD, 1))

        model.askLinkCard(SideRole.PRIMARY)
        model.linkCard()

        assertEquals(SideRole.PRIMARY, model.violationRole)
        assertTrue(model.violation != null)

        // It says nothing about another account.
        model.take(SideRole.PRIMARY, rubles)
        assertNull(model.violation)
    }

    @Test
    fun whatTheStoredEntryHasStaysToBeChosenAgain() {
        val entry = complete().copy(primary = side(rubles, "500", rub, card))
        val model = model(existing(entry))

        model.takeCard(SideRole.PRIMARY, null)
        model.take(SideRole.PRIMARY, null)

        assertEquals(setOf(rubles), model.editing?.known?.accounts)
        assertEquals(setOf(card), model.editing?.known?.cards)
    }
}
