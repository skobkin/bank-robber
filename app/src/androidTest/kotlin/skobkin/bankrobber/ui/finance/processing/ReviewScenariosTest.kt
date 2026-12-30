package skobkin.bankrobber.ui.finance.processing

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.isSelectable
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.math.BigDecimal
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.rules.SyntheticReplay
import skobkin.bankrobber.finance.rules.Default
import skobkin.bankrobber.finance.rules.gold
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.TypeChange
import skobkin.bankrobber.finance.transactions.changeType
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.TransactionLookup
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.RelationKind
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.rules.Read
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.storage.TransactionEdit

/** The scenarios in which the owner decides, by taps. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ReviewScenariosTest : ReviewUiTestBase() {
    @Test
    fun s05AMissingDestinationIsChosenByTheOwner() {
        processingOn(listOf(SyntheticReplay.fromSavings, SyntheticReplay.fromBlack))
        val event = capture(notification(1))
        awaitState(event, DecisionState.TASK)
        assertEquals(0, entries().size)
        assertToReview(1)

        openTransactions()
        awaitText(WAITING)
        screenshot("list-item")
        open(MISSING)
        awaitText("With your rules now")
        screenshot("item-missing")
        systemBack()
        awaitText(WAITING)

        open(MISSING)
        tap(CREATE)
        awaitText("Save for review")
        systemBack()
        awaitText("With your rules now")
        assertEquals(DecisionState.TASK, state(event))
        assertEquals(0, entries().size)

        tap(CREATE)
        tap(hasText("To account:", substring = true) and hasClickAction())
        tapInDialog("Demo Bank \u00b7 Black \u00b7 RUB")
        tap("Save for review")

        awaitThat { state(event) == DecisionState.DONE }
        awaitText("Needs review (1)")
        awaitGone(hasText(WAITING))
        assertEquals(Review.NEEDS_REVIEW, entries().single().transaction.review)
        assertEquals(1, links(event))
        tapIcon("Back")
        assertToReview(1)
    }

    @Test
    fun s12ARevisedAmountIsLinkedWithoutChangingAnyValue() {
        processingOn()
        val first = capture(notification(22))
        awaitState(first, DecisionState.DONE)
        val before = entries().single()
        val second = capture(
            notification(
                22,
                later = 40_000,
                body = "\u041f\u043e\u043a\u0443\u043f\u043a\u0430: 3 800 AMD (5 045,70 \u20b8)\nDEMO TEL\n" +
                    "\u0414\u043e\u0441\u0442\u0443\u043f\u043d\u043e: 470 745,23 \u20b8",
            ),
        )
        awaitState(second, DecisionState.TASK)
        assertEquals(1, entries().size)
        assertToReview(2)

        openTransactions()
        awaitText(PREPARED)
        open(UPDATE)
        awaitText("Notifications, oldest first")
        await(hasText("Changed: ", substring = true))
        screenshot("item-update")
        assertEquals(1, links(first) + links(second))
        systemBack()
        open(UPDATE)
        tap("Link as evidence")

        awaitThat { state(second) == DecisionState.DONE }
        awaitGone(hasText(WAITING))
        val after = entries().single()
        assertEquals(before.transaction, after.transaction)
        assertEquals(Settlement.PENDING, after.transaction.settlement)
        assertEquals(1, links(first))
        assertEquals(1, links(second))
    }

    @Test
    fun s15ASecondAlertOfATransferIsLinkedAfterLookingAtIt() {
        processingOn()
        val first = capture(notification(1))
        awaitState(first, DecisionState.DONE)
        val second = capture(notification(1, later = 90_000, key = "fresh"))
        awaitState(second, DecisionState.TASK)

        openTransactions()
        open(COUNTERPART)
        awaitText("Existing transactions")
        screenshot("item-counterpart")
        tap("Open")
        awaitText("Add related operation")
        node(hasText("When it was prepared, the rule’s default filled in: To account"))
        systemBack()
        awaitText("Existing transactions")
        tap("Link as evidence")

        awaitThat { state(second) == DecisionState.DONE }
        assertEquals(1, entries().size)
        assertEquals(1, links(second))
    }

    @Test
    fun s15OfTwoEqualTransfersNoneIsChosenForTheOwner() {
        processingOn()
        val first = capture(notification(1))
        awaitState(first, DecisionState.DONE)
        val twin = entries().single().transaction.copy(id = TransactionId.random())
        runBlocking { container.transactions.save(TransactionEdit(twin, null, SaveAs.NEEDS_REVIEW)) }
        val second = capture(notification(1, later = 90_000, key = "fresh"))
        awaitState(second, DecisionState.TASK)

        openTransactions()
        open(COUNTERPART)
        awaitText("Existing transactions")
        await(hasText("Link as evidence") and isNotEnabled())
        screenshot("item-two-candidates")
        assertEquals(0, links(second))

        rule.onAllNodes(isSelectable() and hasText("Transfer"))[1].performScrollToAndClick()
        tap("Link as evidence")

        awaitThat { state(second) == DecisionState.DONE }
        assertEquals(2, entries().size)
        assertEquals(1, links(second))
    }

    @Test
    fun s17APurchaseAndItsFeeAreTwoTransactionsOfOneNotification() {
        processingOn()
        val event = capture(
            notification(
                22,
                body = "\u041f\u043e\u043a\u0443\u043f\u043a\u0430: 1 200,00 \u20b8, " +
                    "\u043a\u043e\u043c\u0438\u0441\u0441\u0438\u044f 30 \u20b8\nDEMO TEL\n" +
                    "\u0414\u043e\u0441\u0442\u0443\u043f\u043d\u043e: 86 700,00 \u20b8",
            ),
        )
        awaitState(event, DecisionState.TASK)
        assertEquals(0, entries().size)

        openTransactions()
        open(ADDITIONAL)
        awaitText("With your rules now")
        screenshot("item-additional")
        systemBack()
        rule.activityRule.scenario.recreate()
        open(ADDITIONAL)
        tap(CREATE)
        awaitText("Save for review")
        type("Notes", "Principal")
        tap("Save for review")
        // The additional amount is not stored, which the editor says first.
        tapInDialog("Save for review")
        awaitThat { state(event) == DecisionState.DONE }
        awaitGone(hasText(WAITING))
        val purchase = entries().single().transaction
        tapIcon("Back")

        tap("History")
        open("DEMO TEL")
        tap("Check with rules")
        awaitText("You saved or linked it.")
        tap("Add another")
        awaitText("Save for review")
        type("Amount", "30")
        type("Notes", "Fee")
        tap("Save for review")
        tapInDialog("Save for review")
        awaitThat { entries().size == 2 }
        val fee = entries().single { it.transaction.id != purchase.id }.transaction
        awaitGone(hasText("Save for review"))
        // However deep the editor left it, down to the dashboard.
        while (rule.onAllNodes(hasText("Select apps")).fetchSemanticsNodes().isEmpty()) systemBack()
        openTransactions()
        open(shown("30", "KZT"))
        tap("Add related operation")
        tapInDialog("This is a fee for\u2026")
        awaitText("This is the transaction itself")
        tap(row(shown("1200", "KZT")))
        awaitPart("This is a fee for:")
        rest()

        val relations = (find(fee) as TransactionLookup.Found).relations
        assertEquals(setOf(Relation(fee.id, purchase.id, RelationKind.FEE)), relations)
        assertEquals(2, links(event))
        assertEquals(DecisionState.DONE, state(event))
    }

    @Test
    fun s21ASavedByHandBeforeTheProcessorGetsToItIsNotPreparedAgain() {
        processingOn()
        val event = append(notification(14))

        tap("History")
        open("iBank.Games")
        tap("Check with rules")
        tap(CREATE)
        tap("Save for review")
        awaitThat { entries().size == 1 }
        wake()

        rest()
        assertEquals(1, entries().size)
    }

    @Test
    fun s21BTheProcessorWinningKeepsTheTypedInputUntilTheOwnerDecides() {
        processingOn()
        val event = append(notification(14))

        tap("History")
        open("iBank.Games")
        tap("Check with rules")
        tap(CREATE)
        awaitText("Save for review")
        type("Notes", "Typed by hand")
        wake()
        awaitState(event, DecisionState.DONE)

        tap("Save for review")
        awaitText(TAKEN)
        tapInDialog("Cancel")
        node(hasText("Typed by hand"))
        tap("Save for review")
        tapInDialog("Open the saved one")
        tapInDialog("Discard")

        awaitText("Add related operation")
        assertEquals(1, entries().size)
    }

    @Test
    fun s22WhatWasUndoneIsNeverPreparedAgain() {
        for (undo in listOf("ignore", "unlink", "delete")) {
            runBlocking {
                container.finance.reset()
                container.events.deleteAll()
            }
            seed { SyntheticReplay.catalog }
            processingOn()
            val event = capture(notification(22))
            awaitState(event, DecisionState.DONE)
            val prepared = entries().single()
            val id = prepared.transaction.id
            runBlocking {
                when (undo) {
                    "ignore" -> container.transactions.review(id, prepared.revision, SaveAs.IGNORED)
                    "unlink" -> container.transactions.unlink(id, event)
                    else -> container.transactions.delete(id, prepared.revision)
                }
            }
            saveRules(listOf(SyntheticReplay.promotions.copy(id = skobkin.bankrobber.finance.rules.RuleId.random())))
            rule.activityRule.scenario.recreate()
            rest()

            assertEquals(undo, if (undo == "delete") 0 else 1, entries().size)
            assertEquals(undo, if (undo == "ignore") 1 else 0, links(event))
            assertEquals(undo, DecisionState.DONE, state(event))
        }
    }

    @Test
    fun s23ANotificationDeletedBeforeTheWriteLeavesNothing() {
        processingOn()
        val event = append(notification(22))
        runBlocking { container.events.delete(event) }
        rest()

        assertEquals(0, entries().size)
        assertToReview(0)
    }

    @Test
    fun s23APreparedTransactionOutlivesItsNotification() {
        processingOn()
        val event = capture(notification(22))
        awaitState(event, DecisionState.DONE)
        openTransactions()
        open(PREPARED)
        await(hasText("From ", substring = true))
        screenshot("prepared-detail")
        tapIcon("Back")
        tapIcon("Back")
        runBlocking { container.events.delete(event) }

        openTransactions()
        open(PREPARED)

        awaitText(DELETED_SOURCE)
        assertEquals(1, entries().size)
        assertEquals(1, hasTextCount(PREPARED))
    }

    /** Line 22 prepared and two updates of it, which wait. */
    private fun updates(): List<String> {
        processingOn()
        val first = capture(notification(22))
        awaitState(first, DecisionState.DONE)
        val second = capture(notification(22, later = 40_000, body = update("5 045,70")))
        val third = capture(notification(22, later = 80_000, body = update("5 050,00")))
        awaitState(second, DecisionState.TASK)
        awaitState(third, DecisionState.TASK)
        return listOf(first, second, third)
    }

    private fun update(amount: String) =
        "\u041f\u043e\u043a\u0443\u043f\u043a\u0430: 3 800 AMD ($amount \u20b8)\nDEMO TEL\n" +
            "\u0414\u043e\u0441\u0442\u0443\u043f\u043d\u043e: 470 745,23 \u20b8"

    @Test
    fun createSeparatelyLeavesTheOtherUpdateWaitingBesideTheNewTransaction() {
        val (first, second, third) = updates()
        openTransactions()
        open(UPDATE)

        tap("Create separately")
        tap("Save for review")

        awaitState(third, DecisionState.DONE)
        assertEquals(DecisionState.TASK, state(second))
        assertEquals(2, entries().size)
        assertEquals(1, links(third))
        assertEquals(0, links(second))
        assertEquals(1, links(first))
        open(UPDATE)
        awaitText("Notifications, oldest first")
        node(hasText("Linked to: Expense, ${shown("5050", "KZT")}", substring = true))
        node(hasText("Link as evidence"))
        node(hasText("Links the one open notification.", substring = true))
        screenshot("item-after-separately")
    }

    @Test
    fun createFromTheChosenUpdateMakesItsValuesAndLeavesTheNewerOne() {
        val (_, second, third) = updates()
        openTransactions()
        open(UPDATE)
        awaitText("Notifications, oldest first")

        // The first of the two open ones: the older, which is not chosen by itself.
        rule.onAllNodes(hasText("Create from this one") and isSelectable())[0].performScrollToAndClick()
        tap("Create separately")
        tap("Save for review")

        awaitState(second, DecisionState.DONE)
        assertEquals(DecisionState.TASK, state(third))
        assertEquals(1, links(second))
        assertEquals(0, links(third))
        val made = runBlocking { container.transactions.ofEvent(second) }.single() as TransactionEntry.Readable
        assertEquals(0, made.stored.transaction.primary.money.amount!!.compareTo(BigDecimal("5045.70")))
        awaitText(WAITING)
    }

    @Test
    fun s22TwoPreparedOnesMergedByHandStayOneAndNameBothSources() {
        val income = SyntheticReplay.goldPurchase.copy(
            reads = listOf(
                Read(
                    SyntheticReplay.message,
                    listOf(Bank.template("\u041f\u043e\u043a\u0443\u043f\u043a\u0430: {any} ({booked})")),
                ),
            ),
            values = SyntheticReplay.goldPurchase.values.copy(type = TransactionType.INCOME),
        )
        processingOn(listOf(SyntheticReplay.payment, income))
        val paid = capture(notification(14))
        val received = capture(notification(22))
        awaitState(paid, DecisionState.DONE)
        awaitState(received, DecisionState.DONE)
        openTransactions()
        open(shown("1275", "RUB"))
        tap("Change to transfer")
        tapInDialog("Merge with another transaction")
        awaitText("Merge with")
        tap(row(shown("5032.15", "KZT")))
        awaitText("Merge into a transfer")
        tap(hasText("From: ", substring = true) and isSelectable())
        tap("Merge for review")
        awaitText("Merged from 1 transaction")
        awaitText("Prepared from notifications")
        awaitThat { rule.onAllNodes(hasText("From Demo", substring = true)).fetchSemanticsNodes().size == 2 }
        screenshot("merged-detail")
        tapIcon("Back")
        node(hasText("Prepared from notifications", substring = true) and hasClickAction())
        screenshot("merged-list")

        rest()

        val survivor = entries().single().transaction
        assertEquals(TransactionType.TRANSFER, survivor.type)
        assertEquals(1, links(paid))
        assertEquals(1, links(received))
        assertEquals(DecisionState.DONE, state(paid))
        assertEquals(DecisionState.DONE, state(received))
    }

    /** A rule that reads the wallet's purchase as an income and fills in its account by default. */
    private val defaultIncome = SyntheticReplay.goldPurchase.copy(
        reads = listOf(
            Read(
                SyntheticReplay.message,
                listOf(Bank.template("\u041f\u043e\u043a\u0443\u043f\u043a\u0430: {any} ({booked})")),
            ),
        ),
        values = SyntheticReplay.goldPurchase.values.copy(type = TransactionType.INCOME, account = null),
        defaults = listOf(Default(SideRole.PRIMARY, gold)),
    )

    @Test
    fun theDefaultOfAnIncomeThatSurvivedAMergeIsNotCalledTheSource() {
        processingOn(listOf(SyntheticReplay.payment, defaultIncome))
        val paid = capture(notification(14))
        val received = capture(notification(22))
        awaitState(paid, DecisionState.DONE)
        awaitState(received, DecisionState.DONE)
        val id = (runBlocking { container.transactions.ofEvent(received) }.single() as TransactionEntry.Readable)
            .stored.transaction.id
        openTransactions()
        open(shown("5032.15", "KZT"))
        tap("Change to transfer")
        tapInDialog("Merge with another transaction")
        awaitText("Merge with")
        tap(row(shown("1275", "RUB")))
        awaitText("Merge into a transfer")
        tap(hasText("From: ", substring = true) and isSelectable())
        tap("Merge for review")

        awaitText("Merged from 1 transaction")
        assertEquals(id, entries().single().transaction.id)
        node(hasText(FILLED_ACCOUNT))
    }

    @Test
    fun theDefaultOfAnIncomeChangedIntoATransferIsNotCalledTheSource() {
        processingOn(listOf(defaultIncome))
        val received = capture(notification(22))
        awaitState(received, DecisionState.DONE)
        val prepared = entries().single()
        val transfer = changeType(prepared.transaction, TransactionType.TRANSFER) as TypeChange.Applied
        runBlocking {
            container.transactions.save(TransactionEdit(transfer.result, prepared.revision, SaveAs.NEEDS_REVIEW))
        }

        openTransactions()
        open(shown("5032.15", "KZT"))

        node(hasText(FILLED_ACCOUNT))
    }

    private fun hasTextCount(text: String) = rule.onAllNodes(hasText(text) and !hasAnyAncestor(isDialog()))
        .fetchSemanticsNodes().size

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.performScrollToAndClick() {
        performScrollTo()
        performClick()
        rule.waitForIdle()
    }

    private companion object {
        const val FILLED_ACCOUNT = "When it was prepared, the rule’s default filled in: Account"
        const val TAKEN = "This notification already has a transaction"
        const val DELETED_SOURCE =
            "The notification it was prepared from was deleted. The transaction is complete as it is."
    }
}
