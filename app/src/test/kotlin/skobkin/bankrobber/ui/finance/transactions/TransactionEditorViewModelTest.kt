package skobkin.bankrobber.ui.finance.transactions

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.AccountOption
import skobkin.bankrobber.finance.transactions.AmountReading
import skobkin.bankrobber.finance.transactions.AmountSlot
import skobkin.bankrobber.finance.transactions.Occurrence
import skobkin.bankrobber.finance.transactions.Pick
import skobkin.bankrobber.finance.transactions.RebaseField
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.SelectionProblem
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionText
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.amd
import skobkin.bankrobber.finance.transactions.card
import skobkin.bankrobber.finance.transactions.catalog
import skobkin.bankrobber.finance.transactions.drams
import skobkin.bankrobber.finance.transactions.kzt
import skobkin.bankrobber.finance.transactions.money
import skobkin.bankrobber.finance.transactions.moreRubles
import skobkin.bankrobber.finance.transactions.rub
import skobkin.bankrobber.finance.transactions.rubles
import skobkin.bankrobber.finance.transactions.side
import skobkin.bankrobber.finance.transactions.tenge
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.storage.StoredTransaction
import skobkin.bankrobber.ui.finance.CurrencyChoice
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.institutions.Outcome
import java.math.BigDecimal
import java.time.ZoneId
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

    private fun model(target: EditorTarget = EditorTarget.New(), separator: Char = '.'): TransactionEditorViewModel =
        TransactionEditorViewModel(
            finance, repository, events, saved, target, separator, { NOW }, { ZoneId.of("Asia/Yerevan") },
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
    fun anEntryThatIsGoneOrUnreadableSaysSo() {
        assertEquals(EditorStatus.GONE, model(EditorTarget.Existing(TransactionId.random())).status)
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

    /** Every action that uses amounts, with what it needs to be offered. */
    private val actions: List<Pair<String, (TransactionEditorViewModel) -> Unit>> = listOf(
        "same amount" to { it.copyAmount() },
        "account picker" to { it.openAccount(SideRole.PRIMARY) },
        "account of the same currency" to { it.pickAccount(SideRole.PRIMARY, drams) },
        "account of another currency" to { it.pickAccount(SideRole.PRIMARY, tenge) },
        "no account" to { it.pickAccount(SideRole.PRIMARY, null) },
        "destination account" to { it.pickAccount(SideRole.DESTINATION, rubles) },
        "move to original" to { it.chooseAccountOption(AccountOption.MOVE_TO_ORIGINAL) },
        "currency" to { it.openCurrency(AmountSlot.ORIGINAL) },
        "no currency" to { it.clearCurrency(AmountSlot.ORIGINAL) },
        "expense" to { it.setType(TransactionType.EXPENSE) },
        "income" to { it.setType(TransactionType.INCOME) },
        "save draft" to { it.save(SaveAs.DRAFT) },
        "save for review" to { it.save(SaveAs.NEEDS_REVIEW) },
        "save" to { it.save(SaveAs.KEEP) },
        "approve" to { it.save(SaveAs.APPROVED) },
    )

    @Test
    fun anOpenQuestionOrABadAmountStopsEveryActionAndPointsAtTheField() {
        val entry = transaction(
            type = TransactionType.TRANSFER,
            primary = side(drams, "100", amd),
            destination = side(rubles, "20", rub),
        )
        for (slot in AmountSlot.entries) {
            for (text in listOf("1,234", "1.2.3")) {
                for ((name, action) in actions) {
                    repository.stored.clear()
                    saved = SavedStateHandle()
                    val target = existing(entry)
                    model(target).paste(slot, text)
                    val model = restarted(target)
                    val before = model.editing
                    val refusals = model.refusals

                    action(model)

                    val case = "$name, $slot, $text"
                    assertEquals(case, before?.form, model.form)
                    assertNull(case, model.ask)
                    assertEquals(case, slot, model.attention)
                    assertTrue(case, model.refusals > refusals)
                    assertTrue(case, repository.saves.isEmpty())
                }
            }
        }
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

    // Account and currency.

    @Test
    fun anAccountOfTheSameCurrencyOrForABareAmountAppliesAtOnce() {
        val model = model()
        model.type(AmountSlot.PRIMARY, "7620")

        model.pickAccount(SideRole.PRIMARY, drams)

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

        model.pickAccount(SideRole.PRIMARY, tenge)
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
        editor.pickAccount(SideRole.PRIMARY, rubles)
        editor.save(SaveAs.APPROVED)

        assertEquals(Review.APPROVED, stored.review)
        assertEquals(side(rubles, "2103.1", rub), stored.primary)
    }

    @Test
    fun cancellingAnAccountChoiceChangesNothing() {
        val entry = transaction(primary = side(drams, "100", amd), original = money("5", kzt))
        val model = model(existing(entry))
        val before = model.form

        model.pickAccount(SideRole.PRIMARY, rubles)
        model.dismiss()

        assertEquals(before, model.form)
        assertNull(model.ask)
    }

    @Test
    fun aDifferentOriginalIsReplacedOnlyOnRequest() {
        val entry = transaction(primary = side(drams, "100", amd), original = money("5", kzt))
        val model = model(existing(entry))

        model.pickAccount(SideRole.PRIMARY, rubles)
        model.chooseAccountOption(AccountOption.KEEP_ORIGINAL_DROP_AMOUNT)

        assertEquals("", model.form.primary.text)
        assertEquals(exact("5"), model.reading(AmountSlot.ORIGINAL))
        assertEquals(rubles, model.values.primary.accountId)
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
    fun aCardWithoutALinkIsLinkedOnlyOnItsOwnConfirmationOrDropped() {
        val model = model()
        model.pickAccount(SideRole.PRIMARY, moreRubles)
        model.pickCard(SideRole.PRIMARY, card)
        assertEquals(listOf(SideRole.PRIMARY), model.unlinkedCards(finance.catalog))
        assertTrue(model.editing!!.expanded)

        model.askLinkCard(SideRole.PRIMARY)
        assertEquals(0, finance.updates)
        model.linkCard()

        assertEquals(setOf(rubles, moreRubles), finance.catalog.cards.getValue(card).accountIds)
        assertEquals(emptyList<SideRole>(), model.unlinkedCards(finance.catalog))
        assertNull(model.ask)

        model.pickCard(SideRole.PRIMARY, null)
        assertNull(model.values.primary.cardId)
    }

    @Test
    fun aRefusedCardStaysAtTheCardAndKeepsTheInput() {
        val model = model()
        model.pickAccount(SideRole.PRIMARY, moreRubles)
        model.pickCard(SideRole.PRIMARY, card)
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
        val editor = model(EditorTarget.Existing(entry.id))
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
        editor.save(SaveAs.DRAFT)
        assertEquals("Mine", stored.merchant)
        assertEquals(setOf(EVENT), repository.events[stored.id])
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
}
