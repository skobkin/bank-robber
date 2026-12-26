package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.transactions.Occurrence
import skobkin.bankrobber.finance.transactions.PartialMoney
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.Side
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionType
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(AndroidJUnit4::class)
class TransactionSearchTest : TransactionUiTestBase() {
    private val cash = AccountId.random()

    private fun at(day: LocalDate) =
        Occurrence(day.atTime(LocalTime.NOON).toInstant(ZoneOffset.UTC).toEpochMilli(), 0, null)

    private fun entry(
        merchant: String,
        type: TransactionType = TransactionType.EXPENSE,
        account: AccountId = tenge,
        occurrence: Occurrence? = at(LocalDate.now().withDayOfMonth(1)),
        settlement: Settlement = Settlement.UNKNOWN,
    ) = purchase().copy(
        id = TransactionId.random(),
        type = type,
        occurrence = occurrence,
        settlement = settlement,
        primary = Side(account, null, money("100", if (account == cash) "AMD" else "KZT")),
        original = PartialMoney.NONE,
        merchant = merchant,
    )

    private fun addCash() {
        seed { it.account(cash, institution, "Cash", "AMD") }
    }

    private fun search(text: String) = type("Search merchant and description", text)

    private fun openFilters() {
        tap("Filters")
        awaitText("Done")
    }

    private fun inDialog(text: String) = hasText(text, substring = true) and hasClickAction() and hasAnyAncestor(isDialog())

    @Test
    fun aSearchFindsTheOldestOfAFewHundredAndSaysThatItIsThrough() {
        store(entry("Needle Shop", occurrence = at(LocalDate.of(2020, 1, 1))))
        repeat(300) { store(entry("Entry $it", occurrence = at(LocalDate.of(2026, 1, 1)))) }
        openTransactions()
        awaitText("Needs review (301)")

        search("needle")

        await(row("Needle Shop"))
        awaitText("End of results.")
        // The counts are of everything, so they are left out next to filtered rows.
        await(hasText("Needs review") and isSelectable())
        tap("Clear all")
        awaitText("Needs review (301)")
        awaitGone(hasText("End of results."))
    }

    @Test
    fun aSearchWithoutAHitSaysSoAndNamesWhatItCouldNotSearch() {
        store(entry("Shop"))
        val broken = entry("Hidden")
        store(broken)
        damage("transactions", broken.id.value)
        openTransactions()

        search("nothing like it")

        awaitText("Nothing matches the search and filters.")
        awaitText("1 transaction cannot be read and was not searched.")
    }

    @Test
    fun eachFilterNarrowsTheListAndIsRemovedOnItsOwn() {
        addCash()
        val today = LocalDate.now().withDayOfMonth(1)
        store(entry("Tenge expense", occurrence = at(today.minusDays(40))))
        store(entry("Cash income", TransactionType.INCOME, cash, settlement = Settlement.PENDING))
        store(entry("Undated", occurrence = null), SaveAs.NEEDS_REVIEW)
        seed { it.setAccountArchived(cash, true) }
        openTransactions()
        await(row("Undated"))

        // An archived account is offered too.
        openFilters()
        tapInDialog("Any account")
        tap(inDialog("Cash"))
        tapInDialog("Done")
        await(row("Cash income"))
        awaitGone(row("Tenge expense"))
        tap(inChips("Cash"))
        await(row("Tenge expense"))

        openFilters()
        tapInDialog("Income")
        tapInDialog("Done")
        awaitGone(row("Tenge expense"))
        await(row("Cash income"))
        tap(inChips("Income"))
        await(row("Tenge expense"))

        openFilters()
        tapInDialog("Pending")
        tapInDialog("Done")
        awaitGone(row("Tenge expense"))
        await(row("Cash income"))
        tap(inChips("Settlement: Pending"))
        await(row("Tenge expense"))

        openFilters()
        tap(inDialog("From: any day"))
        tap(inDialog(pickerDay(today)))
        tapInDialog("OK")
        tapInDialog("Done")
        awaitText("Transactions without a date are not shown while a date range is set.")
        await(row("Cash income"))
        awaitGone(row("Tenge expense"))
        awaitGone(row("Undated"))
        tap(inChips("From:"))
        await(row("Undated"))
        await(row("Tenge expense"))
    }

    /** An active filter above the list, which is removed by a tap. */
    /** How the date picker names a day, in the language of the device. */
    private fun pickerDay(day: LocalDate): String = checkNotNull(
        DatePickerDefaults.dateFormatter().formatDate(
            day.toEpochDay() * 86_400_000,
            rule.activity.resources.configuration.locales[0],
            forContentDescription = true,
        ),
    )

    private fun inChips(text: String) = hasText(text, substring = true) and hasClickAction() and
        androidx.compose.ui.test.hasContentDescription("Remove filter")

    @Test
    fun searchFiltersAndChipSurviveRecreation() {
        store(entry("Shop", settlement = Settlement.PENDING))
        store(entry("Shop two"))
        store(entry("Cinema", settlement = Settlement.PENDING))
        openTransactions()
        search("shop")
        openFilters()
        tapInDialog("Pending")

        rule.activityRule.scenario.recreate()

        awaitText("Done")
        tapInDialog("Done")
        await(row("Shop") and !hasText("Shop two"))
        awaitGone(row("Cinema"))
        awaitGone(row("Shop two"))
        await(inChips("Text: shop"))
        await(inChips("Settlement: Pending"))
        await(hasText("Needs review") and isSelectable() and isSelected())
    }

    @Test
    fun thePickingListSearchesToo() {
        store(entry("Shop"))
        store(entry("Cinema"))
        store(entry("Bank fee"))
        openTransactions()
        tap(row("Bank fee"))
        tap("Add related operation")
        tapInDialog("This is a fee for\u2026")

        search("shop")

        awaitGone(row("Cinema"))
        tap(row("Shop"))
        await(hasText("This is a fee for:", substring = true))
    }
}
