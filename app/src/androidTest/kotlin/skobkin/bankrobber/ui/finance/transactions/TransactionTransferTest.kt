package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.finance.transactions.PartialMoney
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.transactions.RelationKind
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.Side
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.storage.TransactionLookup

/** The two ways to a transfer, on the real activity and storage, with the numbers of the specification. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class TransactionTransferTest : TransactionUiTestBase() {
    private val drams = AccountId.random()
    private val savings = AccountId.random()
    private val rubles = AccountId.random()
    private val card = CardId.random()

    @Before
    fun moreAccounts() = seed {
        it.account(drams, institution, "Cash", "AMD")
            .account(savings, institution, "Savings", "AMD")
            .account(rubles, institution, "Rubles", "RUB")
            .addCard(card, institution, CardDetails("Both", accountIds = setOf(drams, savings)))
    }

    private fun expense(
        account: AccountId = drams,
        amount: String = "20000",
        code: String = "AMD",
        minute: Int = 0,
        card: CardId? = null,
    ) = entry(TransactionType.EXPENSE, Side(account, card, money(amount, code)), minute)

    private fun income(
        account: AccountId = savings,
        amount: String = "20000",
        code: String = "AMD",
        minute: Int = 2,
        card: CardId? = null,
    ) = entry(TransactionType.INCOME, Side(account, card, money(amount, code)), minute)

    private fun entry(type: TransactionType, side: Side, minute: Int): Transaction {
        val base = purchase()
        val time = checkNotNull(base.occurrence)
        return base.copy(
            type = type,
            occurrence = time.copy(at = time.at + minute * 60_000L),
            primary = side,
            original = PartialMoney.NONE,
            merchant = null,
        )
    }

    /** Relates [damaged] to a third entry, damages that and goes to the preview of the merge. */
    private fun previewWithDamage(out: Transaction, into: Transaction, damaged: Transaction) {
        val third = expense(amount = "1", minute = 60)
        store(third)
        val relation = Relation(third.id, damaged.id, RelationKind.FEE)
        runBlocking { container.transactions.relate(relation) }
        damage(relation)
        openTransactions()
        tap(row(shown("20000", "AMD")) and hasText("Expense"))
        awaitText("Change to transfer")
        combine("20000")

        awaitPart("A relation of one of the two cannot be read, and a merge would lose it.")
        awaitText("1 relation cannot be read. Relating the same transactions again may replace it.")
        rule.onNode(button("Merge for review")).assertDoesNotExist()
        rule.onNode(button("Merge and approve")).assertDoesNotExist()
    }

    @Test
    fun aDamagedRelationOfTheStartedEntryBlocksTheMerge() {
        val out = expense()
        val into = income()
        store(out)
        store(into)

        previewWithDamage(out, into, damaged = out)
    }

    @Test
    fun aDamagedRelationOfTheChosenEntryBlocksTheMerge() {
        val out = expense()
        val into = income()
        store(out)
        store(into)

        previewWithDamage(out, into, damaged = into)
    }

    private fun open(entry: Transaction) {
        openTransactions()
        tap(row(if (entry.type == TransactionType.EXPENSE) "Expense" else "Income"))
        awaitText("Change to transfer")
    }

    /** From the detail screen to the preview of the merge with the only entry that fits. */
    private fun combine(amount: String, code: String = "AMD") {
        tap("Change to transfer")
        tapInDialog("Merge with another transaction")
        awaitText("Merge with")
        tap(row(shown(amount, code)))
        awaitText("Merge into a transfer")
    }

    private fun choice(side: String) = hasText("$side: ", substring = true) and isSelectable()

    private fun button(text: String) = hasText(text) and hasClickAction()

    private fun gone(entry: Transaction) = assertEquals(TransactionLookup.Missing, find(entry))

    private fun found(entry: Transaction) = find(entry) as TransactionLookup.Found

    private fun assertTransfer(survivor: Transaction, from: AccountId, to: AccountId) {
        val result = stored(survivor)
        assertEquals(TransactionType.TRANSFER, result.type)
        assertEquals(from, result.primary.accountId)
        assertEquals(to, result.destination.accountId)
        assertEquals(money("20000", "AMD"), result.primary.money)
        assertEquals(money("20000", "AMD"), result.destination.money)
    }

    @Test
    fun twoEventsBecomeOneTransferStartedFromThePayingSide() {
        val out = expense()
        val into = income()
        val first = record()
        val second = record()
        store(out, events = setOf(first))
        store(into, events = setOf(second))
        open(out)
        combine("20000")

        awaitPart("This cannot be undone.")
        node(button("Merge for review")).assertIsNotEnabled()
        node(button("Merge and approve")).assertIsNotEnabled()
        tap(choice("From"))
        node(button("Merge and approve")).assertIsEnabled()
        tap("Merge and approve")

        awaitText("Return to review")
        awaitText("Merged from 1 transaction")
        assertTransfer(out, drams, savings)
        assertEquals(out.occurrence, stored(out).occurrence)
        assertEquals(setOf(first, second), found(out).events)
        assertEquals(setOf(into.id), stored(out).mergedFrom)
        assertEquals(Review.APPROVED, stored(out).review)
        gone(into)

        tapIcon("Back")
        awaitText("Needs review (0)")
    }

    @Test
    fun twoEventsBecomeOneTransferStartedFromTheReceivingSide() {
        val out = expense()
        val into = income()
        store(out, events = setOf(record()))
        store(into, events = setOf(record()))
        open(into)
        combine("20000")

        tap(choice("To"))
        tap("Merge for review")

        awaitText("From account")
        assertTransfer(into, drams, savings)
        assertEquals(into.occurrence, stored(into).occurrence)
        assertEquals(2, found(into).events.size)
        assertEquals(Review.NEEDS_REVIEW, stored(into).review)
        gone(out)
    }

    @Test
    fun theOtherSideIsAddedByHandFromOneEvent() {
        val out = expense()
        val event = record()
        store(out, events = setOf(event))
        open(out)

        tap("Change to transfer")
        tapInDialog("Add the other side by hand")
        awaitText("Edit transaction")
        tap(hasText("To account:", substring = true) and hasClickAction())
        tapInDialog("Example Bank \u00b7 Savings \u00b7 AMD")
        tap("Same amount")
        assertEquals(TransactionType.EXPENSE, stored(out).type)
        tap("Save")

        awaitText("From account")
        assertTransfer(out, drams, savings)
        assertEquals(setOf(event), found(out).events)
    }

    @Test
    fun leavingTheEditorOrThePreviewChangesNothing() {
        val out = expense()
        val into = income()
        val first = store(out, events = setOf(record()))
        val second = store(into, events = setOf(record()))
        open(out)

        tap("Change to transfer")
        tapInDialog("Add the other side by hand")
        awaitText("Edit transaction")
        tapIcon("Back")
        tapInDialog("Discard")
        awaitText("Change to transfer")

        combine("20000")
        tap(choice("From"))
        tapIcon("Back")
        awaitText("Merge with")
        tapIcon("Back")
        awaitText("Change to transfer")

        assertEquals(first, found(out).stored)
        assertEquals(second, found(into).stored)
    }

    @Test
    fun decliningWhatWouldBeClearedReturnsToTheEntry() {
        val out = expense().copy(category = LookupRef("test", LookupKind.CATEGORY, null, "c1", "Groceries"))
        val before = store(out)
        open(out)

        tap("Change to transfer")
        tapInDialog("Add the other side by hand")
        awaitText("Change the type?")
        tapInDialog("Cancel")

        awaitText("Change to transfer")
        assertEquals(before, found(out).stored)
    }

    @Test
    fun twoCurrenciesKeepTheirAmountsAndNoRateIsMadeUp() {
        val out = expense(account = rubles, amount = "4300", code = "RUB")
        val into = income()
        store(out)
        store(into)
        open(out)
        combine("20000")

        tap(choice("From"))
        tap("Merge and approve")

        awaitText("Return to review")
        val result = stored(out)
        assertEquals(money("4300", "RUB"), result.primary.money)
        assertEquals(money("20000", "AMD"), result.destination.money)
        assertEquals(PartialMoney.NONE, result.original)
    }

    @Test
    fun differentAmountsInOneCurrencyCanOnlyGoToReview() {
        val out = expense()
        val into = income(amount = "19990")
        store(out)
        store(into)
        open(out)
        combine("19990")
        tap(choice("From"))

        awaitText("\u2022 amounts in one currency differ")
        node(button("Merge and approve")).assertIsNotEnabled()
        tap("Merge for review")

        awaitText("From account")
        assertEquals(money("19990", "AMD"), stored(out).destination.money)
        assertEquals(Review.NEEDS_REVIEW, stored(out).review)
    }

    @Test
    fun oneCardLinkedToBothAccountsStaysOnBothSides() {
        val out = expense(card = card)
        val into = income(card = card)
        store(out)
        store(into)
        open(out)
        combine("20000")
        tap(choice("From"))
        tap("Merge and approve")

        awaitText("Return to review")
        assertEquals(card, stored(out).primary.cardId)
        assertEquals(card, stored(out).destination.cardId)
    }

    @Test
    fun aFeeStaysAnEntryOfItsOwn() {
        val out = expense()
        val into = income()
        val fee = expense(amount = "200", minute = 1)
        store(out)
        store(into)
        val before = store(fee)
        runBlocking { container.transactions.relate(Relation.of(fee.id, out.id, RelationKind.FEE)) }
        // From the income, so that the relation has to move to the survivor.
        open(into)
        combine("20000")
        tap(choice("To"))
        tap("Merge for review")

        awaitText("From account")
        assertEquals(before, found(fee).stored)
        assertEquals(setOf(Relation.of(fee.id, into.id, RelationKind.FEE)), found(into).relations)
        gone(out)
    }

    @Test
    fun evidenceOfBothIsKeptOnceAndNoScreenOfTheAbsorbedStaysBehind() {
        val out = expense()
        val into = income()
        val event = record()
        store(out, events = setOf(event))
        store(into, events = setOf(event))
        open(into)
        // Over the notification to the other entry, so that the one to be absorbed is below.
        tap(hasText(TITLE) and hasClickAction())
        tap(hasText("Expense") and hasClickAction())
        awaitText("Paid from account")
        combine("20000")
        tap(choice("From"))
        tap("Merge for review")

        awaitText("From account")
        assertEquals(setOf(event), found(out).events)
        gone(into)

        // Past every screen of an entry, straight to the list.
        tapIcon("Back")
        awaitText("Needs review (1)")
        awaitGone(hasText("This transaction no longer exists."))
    }

    @Test
    fun aCommentTypedOnTheWayIsNotLostByTheMerge() {
        val out = expense()
        val into = income()
        val event = record()
        store(out, events = setOf(event))
        store(into, events = setOf(event))
        open(into)
        tap(hasText(TITLE) and hasClickAction())
        type("Comment", "Half typed")
        tap(hasText("Expense") and hasClickAction())
        awaitText("Paid from account")
        combine("20000")
        tap(choice("From"))
        tap("Merge for review")
        awaitText("From account")
        gone(into)

        tapIcon("Back")
        awaitText("Half typed")
    }

    @Test
    fun aRuleBeingWrittenBelowIsNotLostByTheMerge() {
        seed { it.linkPackage(institution, "com.example.bank") }
        val out = expense()
        val into = income()
        val event = record()
        store(out, events = setOf(event))
        store(into, events = setOf(event))
        open(into)
        tap(hasText(TITLE) and hasClickAction())
        tap("Check with rules")
        tap("New rule for this app")
        tap(hasText("Excludes notifications", substring = true) and hasClickAction())
        // Both taps first: one that follows typing can be lost under the keyboard as it comes up.
        tap("Add a condition")
        type("Words", "purchase")
        type("Name", "Card offers")
        tap("Compare with history")
        tap(hasText(TITLE, substring = true) and hasClickAction())
        awaitGone(hasText("What would change"))
        tap(hasText("Expense") and hasClickAction())
        awaitText("Paid from account")
        combine("20000")
        tap(choice("From"))
        tap("Merge for review")
        awaitText("From account")
        gone(into)

        tapIcon("Back")
        await(field("Name") and hasText("Card offers"))
    }

    @Test
    fun aCommentSavedAboveNoLongerStopsTheWayBackAfterTheMerge() {
        val out = expense()
        val into = income()
        val event = record()
        store(out, events = setOf(event))
        store(into, events = setOf(event))
        open(into)
        tap(hasText(TITLE) and hasClickAction())
        type("Comment", "Half typed")
        tap(hasText("Expense") and hasClickAction())
        awaitText("Paid from account")
        // Saved on a second screen of the notification, so the first one has nothing left to lose.
        tap(hasText(TITLE) and hasClickAction())
        tap("Save comment")
        awaitText("Saved")
        tap(hasText("Expense") and hasClickAction())
        awaitText("Paid from account")
        combine("20000")
        tap(choice("From"))
        tap("Merge for review")
        awaitText("From account")
        gone(into)

        tapIcon("Back")
        awaitText("Needs review (1)")
    }

    @Test
    fun aScreenOverAnotherOneDoesNotStopTheWayBackAfterTheMerge() {
        val out = expense()
        val into = income()
        val event = record()
        store(out, events = setOf(event))
        store(into, events = setOf(event))
        open(out)
        tap(hasText(TITLE) and hasClickAction())
        type("Comment", "Half typed")
        // The entry to be absorbed is between the two screens of the notification.
        tap(hasText("Income") and hasClickAction())
        awaitText("Received on account")
        tap(hasText(TITLE) and hasClickAction())
        tap(hasText("Expense") and hasClickAction())
        awaitText("Paid from account")
        combine("20000")
        tap(choice("From"))
        tap("Merge for review")
        awaitText("From account")
        gone(into)

        // The lower screen keeps the draft, so nothing stays of what was above it.
        tapIcon("Back")
        await(field("Comment") and hasText("Half typed"))
        tapIcon("Back")
        awaitText("Discard unsaved comment?")
    }

    @Test
    fun aChangeBehindThePreviewAsksForEveryChoiceAgain() {
        val out = expense()
        val into = income()
        store(out)
        val second = store(into)
        open(out)
        combine("20000")
        tap(choice("From"))
        await(choice("From") and isSelected())

        runBlocking { container.transactions.settle(into.id, second.revision, Settlement.PENDING) }

        awaitPart("Something changed in the meantime")
        tapInDialog("OK")
        // The new preview has the settlements as one more conflict, and nothing is chosen.
        awaitText("To: Pending")
        awaitGone(isSelectable() and isSelected())
        node(button("Merge for review")).assertIsNotEnabled()
        assertEquals(TransactionType.INCOME, stored(into).type)
    }

    @Test
    fun aLargeFontStacksTheSidesAndKeepsEverythingReachable() {
        val out = expense()
        val into = income()
        store(out)
        store(into)
        useLargeFont()
        open(out)
        combine("20000")

        node(hasText("From")).assertIsDisplayed()
        node(hasText("To")).assertIsDisplayed()
        // Both at one scroll position, and unclipped, so that it does not matter what is in view.
        val from = rule.onNode(hasText("From")).getUnclippedBoundsInRoot()
        val to = rule.onNode(hasText("To")).getUnclippedBoundsInRoot()
        assertTrue("next to each other: $from, $to", to.top >= from.bottom)
        node(choice("From")).assertIsNotSelected()
        tap(choice("From"))
        node(button("Merge and approve")).assertIsDisplayed()
        tap("Merge and approve")
        awaitText("Return to review")
    }
}
