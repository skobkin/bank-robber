package skobkin.bankrobber.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.NotificationText
import java.math.BigDecimal

/** The findings of the review by Fable, but for those that wait for the owner. */
class FableReviewTest {
    private fun rule(
        vararg options: Option,
        assumed: CurrencyId? = null,
        account: AccountId = Bank.black,
    ) = Bank.rule(values = Values(TransactionType.EXPENSE, account = account)).copy(
        reads = listOf(Bank.read(*options)),
        assumedCurrency = assumed,
        currencyTokens = mapOf("₽" to Bank.rub, "֏" to Bank.amd),
    )

    private fun rule(template: String, assumed: CurrencyId? = null, account: AccountId = Bank.black) =
        rule(Bank.template(template), assumed = assumed, account = account)

    private fun regexRule(regex: String) = rule(Bank.regex(regex))

    private fun review(text: String, rule: Rule, reason: Reason): Evaluation {
        val result = Bank.evaluate(text, rule)
        assertEquals("$text ${result.openPoints}", Outcome.REVIEW, result.outcome)
        assertNull(text, result.proposal!!.primary.money.amount)
        assertTrue("$text ${result.openPoints}", result.openPoints.any { it.reason == reason })
        return result
    }

    private fun complete(text: String, rule: Rule, amount: String) {
        val result = Bank.evaluate(text, rule)
        assertEquals("$text ${result.openPoints}", Outcome.COMPLETE, result.outcome)
        assertEquals(text, 0, BigDecimal(amount).compareTo(result.proposal!!.primary.money.amount))
    }

    @Test
    fun `I1 minor units behind a currency word of the template`() {
        val rouble = rule("Покупка {booked} руб", assumed = Bank.rub)
        review("Покупка 250 руб 50 коп", rouble, Reason.PARTIAL_NUMBER)
        review("Покупка 250 р. 50 коп", rule("Покупка {booked} р.", assumed = Bank.rub), Reason.PARTIAL_NUMBER)
        val dollars = rule("Paid {booked} dollars", assumed = Bank.rub)
        review("Paid 12 dollars 50 cents", dollars, Reason.PARTIAL_NUMBER)
        complete("Покупка 250 руб в SHOP", rouble, "250")
    }

    @Test
    fun `I3 an amount that a regex caught nothing of is a failed one`() {
        val result = review("Сумма: скрыта", regexRule("Сумма: ?(?P<booked>[0-9 ]*)"), Reason.INVALID_NUMBER)
        assertEquals(emptyList<String>(), result.openPoints.first { it.reason == Reason.INVALID_NUMBER }.raw)
    }

    @Test
    fun `I3 an empty whole match throws nothing`() {
        review("abc", regexRule("(?P<booked>\\d*)"), Reason.INVALID_NUMBER)
    }

    @Test
    fun `I3 a match of nothing but a line break throws nothing`() {
        val event = Bank.event(fields = NotificationText(textLines = listOf("a", "b")))
        val result = Bank.evaluate(event, regexRule("(?P<booked>\\n)"))
        assertEquals(Outcome.REVIEW, result.outcome)
        assertTrue(result.openPoints.any { it.reason == Reason.INVALID_NUMBER })
    }

    @Test
    fun `I3 an optional group that took no part claims nothing`() {
        val result = Bank.evaluate("Сумма скрыта", regexRule("Сумма(?P<booked> [0-9]+)? скрыта"))
        assertEquals(Outcome.REVIEW, result.outcome)
        assertTrue(result.openPoints.none { it.reason == Reason.INVALID_NUMBER })
    }

    @Test
    fun `M1 an exclusion pasted with a no-break space fires`() {
        val exclusion = Bank.rule(
            number = 2, values = Values(),
            conditions = listOf(
                Condition(Bank.BODY, ConditionTest.PATTERN, listOf("Недостаточно\u00A0средст\u200Bв")),
            ),
        ).copy(purpose = Purpose.EXCLUSION, currencyTokens = emptyMap())
        val result = Bank.evaluate("Pay 100 ₽ Недостаточно средств", rule("Pay {booked}"), exclusion)
        assertEquals(Outcome.EXCLUDED, result.outcome)
    }

    @Test
    fun `M1 a regex of a read is normalized like the text`() {
        complete("Pay 100 ₽", regexRule("Pa\u200By\u00A0(?P<booked>[0-9]+\u2009₽)"), "100")
    }

    @Test
    fun `M2 an unconfigured code in front of a second amount`() {
        review("100 ₽ One, CHF 200 Two", rule("{booked} {merchant}"), Reason.SEVERAL_OPERATIONS)
    }

    @Test
    fun `M3 the amount behind a word before any ends at a separator and a space`() {
        val rule = rule("{booked}. Balance {any}")
        for (balance in listOf("900. 200 ₽ Two", "900, 200 ₽")) {
            review("100 ₽. Balance $balance", rule, Reason.SEVERAL_OPERATIONS)
        }
        complete("100 ₽. Balance 5 000 ₽", rule, "100")
        complete("100 ₽. Balance 5,000.50 ₽", rule, "100")
    }

    @Test
    fun `M5 an Armenian full stop may follow an amount`() {
        val dram = rule("Pay {booked}", account = Bank.dram)
        for (end in listOf("֏։", "֏․", "։", "․")) {
            val text = "Pay 5 000 $end"
            complete(text, if ('֏' in end) dram else rule("Pay {booked}", assumed = Bank.rub), "5000")
        }
    }

    @Test
    fun `M5 the stop hides neither a time nor another currency`() {
        review("Pay 12։30", rule("Pay {booked}", assumed = Bank.rub), Reason.MALFORMED_NUMBER)
        review("Pay 100։ USD", rule("Pay {booked}", assumed = Bank.rub), Reason.NO_CURRENCY)
    }
}
