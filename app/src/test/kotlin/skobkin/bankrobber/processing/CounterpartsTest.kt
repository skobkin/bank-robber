package skobkin.bankrobber.processing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.transactions.Occurrence
import skobkin.bankrobber.finance.transactions.PartialMoney
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.Side
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionType
import java.math.BigDecimal

class CounterpartsTest {
    private val one = AccountId("30000000-0000-0000-0000-000000000001")
    private val two = AccountId("30000000-0000-0000-0000-000000000002")
    private val three = AccountId("30000000-0000-0000-0000-000000000003")
    private val rub = CurrencyId("20000000-0000-0000-0000-000000000001")
    private val usd = CurrencyId("20000000-0000-0000-0000-000000000002")

    private fun side(account: AccountId?, amount: String?, currency: CurrencyId? = rub) =
        Side(account, null, PartialMoney(amount?.let(::BigDecimal), currency.takeIf { amount != null || account != null }))

    private fun transfer(
        from: Side = side(one, "100"),
        to: Side = side(two, "100"),
        at: Long? = 1_000_000,
        type: TransactionType? = TransactionType.TRANSFER,
    ) = Transaction(
        id = TransactionId.random(), type = type, occurrence = at?.let { Occurrence(it, 0, null) }, createdAt = 0,
        editedAt = 0, review = Review.NEEDS_REVIEW, primary = from,
        destination = if (type == TransactionType.TRANSFER) to else Side.EMPTY,
    )

    @Test
    fun theSameTransferWithinTenMinutesOnEitherSideIsOne() {
        val proposal = transfer()
        assertTrue(isCounterpart(proposal, transfer(at = 1_000_000 + 600_000)))
        assertTrue(isCounterpart(proposal, transfer(at = 1_000_000 - 600_000)))
        assertFalse(isCounterpart(proposal, transfer(at = 1_000_000 + 600_001)))
        assertFalse(isCounterpart(proposal, transfer(at = null)))
    }

    @Test
    fun theAccountsHaveToBeTheSameInTheSameOrderAsFarAsKnown() {
        val proposal = transfer()
        assertFalse(isCounterpart(proposal, transfer(side(two, "100"), side(one, "100"))))
        assertFalse(isCounterpart(proposal, transfer(to = side(three, "100"))))
        assertTrue(isCounterpart(proposal, transfer(to = side(null, null))))
        assertTrue(isCounterpart(transfer(to = side(null, null)), transfer()))
    }

    @Test
    fun oneSideAtLeastHasToShareAKnownAccount() {
        val proposal = transfer()
        val nobody = side(null, "100")
        assertFalse(isCounterpart(proposal, transfer(nobody, Side.EMPTY, type = null)))
        assertFalse(isCounterpart(proposal, transfer(nobody, nobody)))
        assertTrue(isCounterpart(proposal, transfer(side(one, "100"), Side.EMPTY, type = null)))
        assertTrue(isCounterpart(proposal, transfer(side(one, "100"), nobody)))
        assertTrue(isCounterpart(proposal, transfer(nobody, side(two, "100"))))
        assertTrue("amount on one side, account on the other", isCounterpart(proposal, transfer(nobody, side(two, "5", usd))))
        assertFalse("the account is on the other side", isCounterpart(proposal, transfer(side(two, "100"), Side.EMPTY, type = null)))
        assertFalse(isCounterpart(proposal, transfer(side(one, "100"), side(three, "100"))))
        assertFalse(isCounterpart(transfer(nobody, nobody), transfer()))
    }

    @Test
    fun anAmountAndItsCurrencyHaveToBeTheSameOnAKnownSide() {
        val proposal = transfer()
        assertFalse(isCounterpart(proposal, transfer(side(one, "101"), side(two, "101"))))
        assertFalse(isCounterpart(proposal, transfer(side(one, "100", usd), side(two, "100", usd))))
        assertTrue("another currency arrives", isCounterpart(proposal, transfer(to = side(two, "2", usd))))
        assertFalse(isCounterpart(proposal, transfer(side(one, null), side(two, null))))
    }

    @Test
    fun onlyATransferOrAnEntryOfNoTypeYetCanBeOne() {
        assertTrue(isCounterpart(transfer(), transfer(type = null)))
        assertFalse(isCounterpart(transfer(), transfer(type = TransactionType.EXPENSE)))
        assertFalse(isCounterpart(transfer(type = TransactionType.EXPENSE), transfer()))
    }
}
