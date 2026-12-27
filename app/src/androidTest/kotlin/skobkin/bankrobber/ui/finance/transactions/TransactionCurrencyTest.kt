package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CurrencyDetails
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.IsoCurrencies
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Side
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionType

/** Two currencies with one symbol and precision: every amount has to say which one it is. */
@RunWith(AndroidJUnit4::class)
class TransactionCurrencyTest : TransactionUiTestBase() {
    private val dollars = AccountId.random()
    private val loonies = AccountId.random()

    @Before
    fun dollarAccounts() = seed {
        var next = it.account(dollars, institution, "Dollars", "USD")
            .account(loonies, institution, "Loonies", "CAD")
        for (code in listOf("USD", "CAD")) {
            val template = checkNotNull(IsoCurrencies.find(code))
            val id = checkNotNull(next.currencyByCode(code)).id
            next = next.editCurrency(id, CurrencyDetails(code, template.name, "$", template.precision))
        }
        next
    }

    /** Written out, not through the formatter under test. */
    private val usd get() = plain("100.00") + "\u00a0USD"
    private val cad get() = plain("100.00") + "\u00a0CAD"

    private fun dollarPurchase() = purchase(dollars).let {
        it.copy(primary = Side(dollars, null, money("100", "USD")), original = money("100", "CAD"))
    }

    @Test
    fun theListAndTheDetailSayWhichDollar() {
        store(dollarPurchase())

        openTransactions()
        await(row() and hasText(usd))
        await(row() and hasText("Original amount: $cad"))

        tap(row())
        awaitText("Paid from account")
        awaitText(usd)
        awaitText(cad)
    }

    @Test
    fun theMergePreviewSaysWhichDollarEachOriginalIs() {
        val out = dollarPurchase().copy(original = money("100", "USD"), merchant = null)
        val into = out.copy(
            id = TransactionId.random(),
            type = TransactionType.INCOME,
            primary = Side(loonies, null, money("100", "CAD")),
            original = money("100", "CAD"),
        )
        store(out)
        store(into)
        openTransactions()
        tap(row("Expense"))
        tap("Change to transfer")
        tapInDialog("Merge with another transaction")
        awaitText("Merge with")
        tap(row("Income"))
        awaitText("Merge into a transfer")

        node(hasText("From: $usd") and isSelectable())
        node(hasText("To: $cad") and isSelectable())
    }

    @Test
    fun theAccountCurrencyDialogSaysWhichDollar() {
        store(dollarPurchase(), SaveAs.DRAFT)
        openEditor()

        tap(hasText("account:", substring = true) and hasClickAction())
        tap(hasText("Loonies", substring = true) and isSelectable())

        awaitText("The account has another currency")
        awaitText("Entered amount: $usd")
        awaitText("Original amount: $cad")
    }

    @Test
    fun aStaleEditOfTheOriginalAmountSaysWhichDollarEachIs() {
        val purchase = dollarPurchase().copy(original = money("50", "USD"))
        val revision = store(purchase, SaveAs.DRAFT).revision
        openEditor()
        type("Original amount", "100")
        store(purchase.copy(original = money("100", "CAD")), SaveAs.KEEP, base = revision)

        tap("Save draft")
        tapInDialog("Keep my changes on the new version")

        awaitText("Both versions changed these fields")
        await(hasText("Mine: $usd") and isSelectable())
        await(hasText("Stored: $cad") and isSelectable())
    }

    private fun openEditor() {
        openTransactions()
        tap(hasText("All") and isSelectable())
        tap(row())
        tap("Edit")
        awaitText("Edit transaction")
    }
}
