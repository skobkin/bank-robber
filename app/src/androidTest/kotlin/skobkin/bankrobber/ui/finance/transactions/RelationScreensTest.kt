package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.transactions.RelationKind
import skobkin.bankrobber.finance.transactions.Side
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.storage.TransactionLookup

@RunWith(AndroidJUnit4::class)
class RelationScreensTest : TransactionUiTestBase() {
    private fun entry(merchant: String, amount: String, type: TransactionType = TransactionType.EXPENSE): Transaction =
        purchase().copy(
            id = TransactionId.random(),
            type = type,
            primary = Side(tenge, null, money(amount, "KZT")),
            original = skobkin.bankrobber.finance.transactions.PartialMoney.NONE,
            merchant = merchant,
        )

    private fun relations(transaction: Transaction) = (find(transaction) as TransactionLookup.Found).relations

    /** Opens the entry of [merchant] from the list. */
    private fun open(merchant: String) {
        openTransactions()
        tap(row(merchant))
        awaitText("Add related operation")
    }

    private fun relate(choice: String, merchant: String) {
        tap("Add related operation")
        tapInDialog(choice)
        awaitText("This is the transaction itself")
        tap(row(merchant))
    }

    /** The line of the other entry, which opens it. */
    private fun line(start: String) = hasText(start, substring = true) and hasClickAction()

    @Test
    fun aFeeLeavesThePurchaseAsItWasAndIsSaidFromBothSides() {
        val purchase = store(entry("Shop", "10000")).transaction
        val fee = store(entry("Bank fee", "150")).transaction

        open("Bank fee")
        relate("This is a fee for\u2026", "Shop")

        await(line("This is a fee for: Expense, ${shown("10000", "KZT")}"))
        await(line("Needs review"))
        assertEquals(setOf(Relation(fee.id, purchase.id, RelationKind.FEE)), relations(purchase))
        assertEquals(purchase, stored(purchase))
        assertEquals(fee, stored(fee))

        tap(line("This is a fee for:"))
        await(line("Its fee: Expense, ${shown("150", "KZT")}"))
    }

    @Test
    fun aPartialRefundStaysItsOwnIncomeAndTheRelationIsRemovedOnRequest() {
        val purchase = store(entry("Shop", "10000")).transaction
        val refund = store(entry("Shop refund", "2500", TransactionType.INCOME)).transaction

        open("Shop")
        relate("This has a refund\u2026", "Shop refund")

        await(line("Its refund: Income, ${shown("2500", "KZT")}"))
        assertEquals(purchase, stored(purchase))
        assertEquals(refund, stored(refund))

        tap("Remove relation")
        awaitText("Only the relation is removed. Both transactions stay as they are.")
        tapInDialog("Cancel")
        assertEquals(1, relations(purchase).size)
        tap("Remove relation")
        tapInDialog("Remove relation")

        awaitText("No related operation.")
        assertEquals(emptySet<Relation>(), relations(purchase))
        assertEquals(purchase, stored(purchase))
        assertEquals(refund, stored(refund))
    }

    @Test
    fun aReversalIsNamedFromBothSidesAndSurvivesRecreation() {
        val purchase = store(entry("Shop", "10000")).transaction
        val reversal = store(entry("Shop reversal", "10000", TransactionType.INCOME)).transaction

        open("Shop reversal")
        tap("Add related operation")
        rule.activityRule.scenario.recreate()
        tapInDialog("This is a reversal of\u2026")
        awaitText("This is the transaction itself")
        rule.activityRule.scenario.recreate()
        tap(row("Shop"))

        await(line("This reverses: Expense"))
        assertEquals(setOf(Relation(reversal.id, purchase.id, RelationKind.REVERSAL)), relations(purchase))
        tap(line("This reverses:"))
        await(line("Reversed by: Income"))
    }

    @Test
    fun aSecondRelationOfAPairIsExplainedAndReplacedOnlyOnRequest() {
        val purchase = store(entry("Shop", "10000")).transaction
        val other = store(entry("Other", "100")).transaction
        val fee = Relation(other.id, purchase.id, RelationKind.FEE)
        runBlocking { container.transactions.relate(fee) }

        open("Shop")
        relate("This has a refund\u2026", "Other")

        awaitPart("related already: the other is a fee for this one.")
        awaitPart("the one you picked (${shown("100", "KZT")}, ")
        tapInDialog("Cancel")
        assertEquals(setOf(fee), relations(purchase))
        tap(row("Other"))
        tapInDialog("Replace")

        await(line("Its refund: Expense"))
        assertEquals(setOf(Relation(other.id, purchase.id, RelationKind.REFUND)), relations(purchase))
    }

    private val unreadable = "1 relation cannot be read. Relating the same transactions again may replace it."

    @Test
    fun aDamagedRelationIsSaidAndRelatingThePairAgainReplacesIt() {
        val purchase = store(entry("Shop", "10000")).transaction
        val fee = store(entry("Bank fee", "150")).transaction
        val relation = Relation(fee.id, purchase.id, RelationKind.FEE)
        runBlocking { container.transactions.relate(relation) }
        damage(relation)

        open("Bank fee")

        awaitText(unreadable)
        rule.onNode(hasText("No related operation.")).assertDoesNotExist()

        relate("This is a fee for\u2026", "Shop")

        await(line("This is a fee for:"))
        awaitGone(hasText(unreadable))
        assertEquals(setOf(relation), relations(purchase))
    }

    @Test
    fun aDamagedRelationIsSaidBesideTheReadableOnes() {
        val purchase = store(entry("Shop", "10000")).transaction
        val fee = store(entry("Bank fee", "150")).transaction
        val other = store(entry("Other", "100")).transaction
        val damaged = Relation(fee.id, purchase.id, RelationKind.FEE)
        runBlocking {
            container.transactions.relate(damaged)
            container.transactions.relate(Relation(other.id, purchase.id, RelationKind.REFUND))
        }
        damage(damaged)

        open("Shop")

        awaitText(unreadable)
        await(line("Its refund:"))
    }

    @Test
    fun anUnreadableOtherEntryIsNamedAsSuch() {
        val purchase = store(entry("Shop", "10000")).transaction
        val other = store(entry("Other", "100")).transaction
        runBlocking { container.transactions.relate(Relation(other.id, purchase.id, RelationKind.FEE)) }
        damage("transactions", other.id.value)

        openTransactions()
        tap(row("Shop"))

        await(line("Its fee: a transaction that cannot be read"))
        tap(line("Its fee:"))
        awaitPart("This transaction is stored but cannot be read.")
        tapIcon("Back")
        assertEquals(purchase, stored(purchase))
    }
}
