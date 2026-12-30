package skobkin.bankrobber.finance.transactions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.AccountDetails
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails

class TypeChangeTest {
    private val paying = side(rubles, "10", rub, card)
    private val classified = transaction(primary = paying, original = money("7620", amd))
        .copy(category = groceries, payee = market, budgetTag = daily, labels = listOf(travel, foreign))
    private val classifications = setOf(Cleared.CATEGORY, Cleared.PAYEE, Cleared.BUDGET_TAG, Cleared.LABELS)

    private fun applied(transaction: Transaction, to: TransactionType, filledSide: SideRole? = null) =
        changeType(transaction, to, filledSide) as TypeChange.Applied

    @Test
    fun theSameTypeChangesNothing() {
        assertEquals(TypeChange.Applied(classified, emptySet()), changeType(classified, TransactionType.EXPENSE))
    }

    @Test
    fun switchingBetweenExpenseAndIncomeClearsOnlyTheCategory() {
        val change = applied(classified, TransactionType.INCOME)
        assertEquals(setOf(Cleared.CATEGORY), change.cleared)
        assertEquals(classified.copy(type = TransactionType.INCOME, category = null), change.result)

        val kept = transaction(null, paying).copy(category = rewards)
        assertEquals(TypeChange.Applied(kept.copy(type = TransactionType.INCOME), emptySet()),
            changeType(kept, TransactionType.INCOME))
        assertEquals(emptySet<Cleared>(), applied(transaction(), TransactionType.INCOME).cleared)
    }

    @Test
    fun anExpenseBecomesThePayingSideOfATransfer() {
        val change = applied(classified, TransactionType.TRANSFER)
        assertEquals(classifications, change.cleared)
        assertEquals(paying, change.result.primary)
        assertEquals(Side.EMPTY, change.result.destination)
        assertEquals(classified.original, change.result.original)
        checked(change.result)
    }

    @Test
    fun anIncomeBecomesTheReceivingSideOfATransfer() {
        val change = applied(transaction(TransactionType.INCOME, paying), TransactionType.TRANSFER)
        assertEquals(emptySet<Cleared>(), change.cleared)
        assertEquals(Side.EMPTY, change.result.primary)
        assertEquals(paying, change.result.destination)
        assertTrue(change.moved)
    }

    @Test
    fun anUnknownTypeAsksWhichSideItWas() {
        val draft = transaction(null, paying)
        assertEquals(TypeChange.NeedsSide, changeType(draft, TransactionType.TRANSFER))
        assertEquals(paying, applied(draft, TransactionType.TRANSFER, SideRole.PRIMARY).result.primary)
        assertEquals(paying, applied(draft, TransactionType.TRANSFER, SideRole.DESTINATION).result.destination)
        assertEquals(Side.EMPTY, applied(draft, TransactionType.TRANSFER, SideRole.DESTINATION).result.primary)
        assertEquals(TransactionType.TRANSFER, applied(transaction(null), TransactionType.TRANSFER).result.type)
    }

    @Test
    fun aTransferKeepsOneSideAndSaysWhatItDrops() {
        val receiving = side(drams, "20000", amd)
        val transfer = transaction(TransactionType.TRANSFER, paying, receiving)

        val expense = applied(transfer, TransactionType.EXPENSE)
        assertEquals(setOf(Cleared.DESTINATION), expense.cleared)
        assertEquals(paying, expense.result.primary)
        assertFalse(expense.moved)

        val income = applied(transfer, TransactionType.INCOME)
        assertEquals(setOf(Cleared.PRIMARY), income.cleared)
        assertEquals(receiving, income.result.primary)
        assertEquals(Side.EMPTY, income.result.destination)
        assertTrue(income.moved)

        val oneSided = transaction(TransactionType.TRANSFER, destination = receiving)
        assertEquals(emptySet<Cleared>(), applied(oneSided, TransactionType.INCOME).cleared)
    }

    @Test
    fun anArchivedAccountAndARelinkedCardMoveWithoutObjection() {
        val changed = catalog()
            .setAccountArchived(rubles, true)
            .editCard(card, CardDetails("Card", accountIds = emptySet()))
        val income = transaction(TransactionType.INCOME, paying)
        val moved = applied(income, TransactionType.TRANSFER).result
        assertEquals(emptyList<SelectionProblem>(), checkSelections(moved, Associations.of(income), changed))

        // Neither the same card with another account nor a new archived one is covered by that.
        val otherPair = moved.copy(destination = side(moreRubles, "10", rub, card))
        assertEquals(
            listOf(SelectionProblem.CardNotLinked(SideRole.DESTINATION, moreRubles, card)),
            checkSelections(otherPair, Associations.of(income), changed),
        )
        val archived = AccountId.random()
        val withNew = changed.addAccount(archived, exampleBank, AccountDetails("Old", rub))
            .setAccountArchived(archived, true)
        assertEquals(
            listOf(SelectionProblem.AccountArchived(SideRole.PRIMARY)),
            checkSelections(moved.copy(primary = side(archived, "10", rub)), Associations.of(income), withNew),
        )
    }
}
