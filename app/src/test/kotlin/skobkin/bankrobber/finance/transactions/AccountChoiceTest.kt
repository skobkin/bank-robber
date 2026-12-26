package skobkin.bankrobber.finance.transactions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AccountChoiceTest {
    private val catalog = catalog()
    private val inTenge = catalog.accounts.getValue(tenge)
    private val role = SideRole.PRIMARY

    private fun applied(transaction: Transaction) =
        (chooseAccount(transaction, role, inTenge) as AccountChange.Applied).result

    private fun options(transaction: Transaction) =
        (chooseAccount(transaction, role, inTenge) as AccountChange.NeedsChoice).options

    private fun choose(transaction: Transaction, option: AccountOption) =
        chooseAccount(transaction, role, inTenge, option)

    private val drafted = transaction(primary = side(drams, "7620", amd, card))

    @Test
    fun anAmountWithoutOrInTheSameCurrencyIsKept() {
        val bare = transaction(primary = side(null, "5"))
        assertEquals(side(tenge, "5", kzt), applied(bare).primary)
        assertEquals(side(tenge, "5", kzt), applied(transaction(primary = side(null, "5", kzt))).primary)
        assertEquals(side(tenge, null, kzt), applied(transaction()).primary)
    }

    @Test
    fun theDestinationIsChosenTheSameWay() {
        val transfer = transaction(TransactionType.TRANSFER, side(drams, "1", amd))
        val result = chooseAccount(transfer, SideRole.DESTINATION, inTenge) as AccountChange.Applied
        assertEquals(side(tenge, null, kzt), result.result.destination)
        assertEquals(transfer.primary, result.result.primary)
    }

    @Test
    fun aBareCurrencyIsReplacedOnConfirmation() {
        val draft = transaction(primary = side(null, null, amd))
        assertEquals(listOf(AccountOption.USE_ACCOUNT_CURRENCY), options(draft))
        assertEquals(side(tenge, null, kzt), choose(draft, AccountOption.USE_ACCOUNT_CURRENCY).primary)
    }

    @Test
    fun anAmountInAnotherCurrencyMovesToTheOriginalOrIsCleared() {
        for (original in listOf(PartialMoney.NONE, money("7620", amd))) {
            val draft = drafted.copy(original = original)
            assertEquals(listOf(AccountOption.MOVE_TO_ORIGINAL, AccountOption.CLEAR_AMOUNT), options(draft))

            val moved = choose(draft, AccountOption.MOVE_TO_ORIGINAL)
            assertEquals(side(tenge, null, kzt, card), moved.primary)
            assertEquals(money("7620", amd), moved.original)

            val cleared = choose(draft, AccountOption.CLEAR_AMOUNT)
            assertEquals(side(tenge, null, kzt, card), cleared.primary)
            assertEquals(original, cleared.original)
        }
    }

    @Test
    fun aDifferentOriginalIsNeverReplacedUnasked() {
        for (original in listOf(money("20", rub), money("7620", null), money(null, amd))) {
            val draft = drafted.copy(original = original)
            assertEquals(
                listOf(AccountOption.REPLACE_ORIGINAL, AccountOption.KEEP_ORIGINAL_DROP_AMOUNT),
                options(draft),
            )
            assertThrows(IllegalArgumentException::class.java) { choose(draft, AccountOption.MOVE_TO_ORIGINAL) }
            assertThrows(IllegalArgumentException::class.java) { choose(draft, AccountOption.CLEAR_AMOUNT) }

            val replaced = choose(draft, AccountOption.REPLACE_ORIGINAL)
            assertEquals(money("7620", amd), replaced.original)
            assertEquals(side(tenge, null, kzt, card), replaced.primary)

            val kept = choose(draft, AccountOption.KEEP_ORIGINAL_DROP_AMOUNT)
            assertEquals(original, kept.original)
            assertEquals(side(tenge, null, kzt, card), kept.primary)
        }
    }

    @Test
    fun anAmbiguousCreditIsApprovedOnceTheAccountIsChosen() {
        val credit = transaction(TransactionType.INCOME, side(null, "2103.10", rub))
        assertEquals(listOf(Issue.MissingAccount(SideRole.PRIMARY)), issues(checked(credit), catalog))
        val chosen = chooseAccount(credit, SideRole.PRIMARY, catalog.accounts.getValue(rubles))
        val result = (chosen as AccountChange.Applied).result.copy(category = rewards)
        assertEquals(Review.APPROVED, reviewAfter(credit, checked(result), SaveAs.APPROVED, catalog))
    }
}
