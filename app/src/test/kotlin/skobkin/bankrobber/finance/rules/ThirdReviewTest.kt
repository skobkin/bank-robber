package skobkin.bankrobber.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Currency
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.NotificationText
import java.math.BigDecimal

private val cad = CurrencyId("21000000-0000-0000-0000-000000000009")
private val canadian = AccountId("31000000-0000-0000-0000-000000000009")
private val dollars = AccountId("31000000-0000-0000-0000-000000000008")

private val foreign: FinanceCatalog = Bank.catalog.copy(
    currencies = Bank.catalog.currencies + (cad to Currency(cad, "CAD", "Dollar", precision = 2)),
    accounts = Bank.catalog.accounts + mapOf(
        canadian to Account(canadian, Bank.id, "Canadian", cad),
        dollars to Account(dollars, Bank.id, "Dollars", Bank.usd),
    ),
)

/** Every example of the third review, by its findings. */
class ThirdReviewTest {
    private fun rule(template: String, assumed: CurrencyId? = null, account: AccountId = Bank.black) =
        Bank.rule(template, values = Values(TransactionType.EXPENSE, account = account)).copy(
            assumedCurrency = assumed,
            currencyTokens = mapOf("₽" to Bank.rub, "руб" to Bank.rub),
        )

    private fun excluding(test: ConditionTest, text: String, fields: Set<SourceField> = Bank.BODY) = Bank.rule(
        number = 2, values = Values(), conditions = listOf(Condition(fields, test, listOf(text))),
    ).copy(purpose = Purpose.EXCLUSION, currencyTokens = emptyMap())

    private fun assertExcluded(text: String, test: ConditionTest, wanted: String) = assertEquals(
        "$wanted on $text", Outcome.EXCLUDED,
        Bank.evaluate(text, rule("Pay {booked}"), excluding(test, wanted)).outcome,
    )

    @Test
    fun `T1 a line break counts as a space`() {
        assertExcluded("Status: declined\nPay 100 ₽", ConditionTest.CONTAINS, "declined ")
        assertExcluded("Pay 100 ₽\ndeclined by bank", ConditionTest.CONTAINS, " declined")
        assertExcluded("Покупка 459,90 ₽ в SHOP\nОтказ\nДоступно 12,55 ₽", ConditionTest.CONTAINS, "отказ ")
        assertExcluded("Declined\nPay 100 ₽", ConditionTest.STARTS_WITH, "declined ")
        assertExcluded("Declined Pay 100 ₽", ConditionTest.STARTS_WITH, " declined")
        val lines = Bank.event(fields = NotificationText(textLines = listOf("Pay 100 ₽ declined", "x")))
        val result = Bank.evaluate(lines, rule("Pay {booked}"), excluding(ConditionTest.CONTAINS, "declined "))
        assertEquals(Outcome.EXCLUDED, result.outcome)
    }

    @Test
    fun `T1 a spaced word matches a line of its own and no part of a word`() {
        val rule = rule("Pay {booked}").copy(all = listOf(Bank.contains(" MIR ")))
        assertEquals(Outcome.UNMATCHED, Bank.evaluate("Pay 100 ₽ MIRROR", rule).outcome)
        assertEquals(Outcome.COMPLETE, Bank.evaluate("Pay 100 ₽\nMIR\nBye", rule).outcome)
    }

    @Test
    fun `T1 a none condition and a whole title`() {
        val rule = rule("Pay {booked}")
        val none = rule.copy(none = listOf(Bank.contains("declined ")))
        assertEquals(Outcome.UNMATCHED, Bank.evaluate("Pay 100 ₽ declined\nx", none).outcome)
        val title = excluding(ConditionTest.EQUALS, "Payment ", setOf(SourceField.TITLE))
        assertEquals(Outcome.EXCLUDED, Bank.evaluate("Pay 100 ₽", rule, title).outcome)
        assertExcluded("Not\nsent", ConditionTest.EQUALS, "Not\nsent")
    }

    private fun review(text: String, template: String, assumed: CurrencyId = Bank.rub) {
        val result = Bank.evaluate(text, rule(template, assumed), catalog = foreign)
        assertEquals("$text ${result.openPoints}", Outcome.REVIEW, result.outcome)
        assertNull(text, result.proposal!!.primary.money.amount)
    }

    private fun complete(text: String, rule: Rule) {
        val result = Bank.evaluate(text, rule, catalog = foreign)
        assertEquals("$text ${result.openPoints}", Outcome.COMPLETE, result.outcome)
        assertEquals(text, 0, BigDecimal(100).compareTo(result.proposal!!.primary.money.amount))
    }

    @Test
    fun `T2 a word of another currency keeps the assumed one out, whoever wrote it`() {
        review("Сумма евро: 100", "Сумма евро: {booked}")
        review("Amount in dollars: 100", "Amount in dollars: {booked}")
        for (text in listOf("100 (руб) евро", "100 (евро)", "100, евро", "100 (долларов)", "100 (RUB) евро")) {
            review(text, "{booked}")
        }
    }

    @Test
    fun `T2 a word of the assumed currency does not`() {
        complete("Amount in rubles: 100", rule("Amount in rubles: {booked}", Bank.rub))
        complete("Сумма тенге: 100", rule("Сумма тенге: {booked}", Bank.kzt, Bank.gold))
        complete("Сумма (руб.): 100", rule("Сумма (руб.): {booked}", Bank.rub))
        complete("100 (рублей)", rule("{booked}", Bank.rub))
        complete("Amount in dollars: 100", rule("Amount in dollars: {booked}", Bank.usd, dollars))
    }

    @Test
    fun `T2 a dollar is that of the United States only`() {
        review("Amount in dollars: 100", "Amount in dollars: {booked}", cad)
        review("100 (доллар)", "{booked}", cad)
    }

    private val roubles = mapOf("₽" to Bank.rub)

    @Test
    fun `T3 a second amount in an unconfigured word, read by another option`() {
        val rule = Bank.rule().copy(
            reads = listOf(
                Bank.read(
                    Bank.regex("Pay (?P<booked>[0-9]+ ₽).*"), Bank.regex("Refund (?P<booked>[0-9]+ руб)"),
                ),
            ),
            currencyTokens = roubles,
        )
        val result = Bank.evaluate("Pay 100 ₽ at One. Refund 50 руб", rule)
        assertEquals(Outcome.REVIEW, result.outcome)
        assertNull(result.proposal!!.primary.money.amount)
    }

    @Test
    fun `T3 a currency word in front of a second amount`() {
        val rule = Bank.rule("{booked} {merchant}").copy(currencyTokens = roubles)
        for (text in listOf("100 ₽ One, EUR 200 Two", "100 ₽ One, евро 200 Two")) {
            val result = Bank.evaluate(text, rule)
            assertEquals(text, Outcome.REVIEW, result.outcome)
            assertNull(text, result.proposal!!.primary.money.amount)
        }
        complete("100 ₽ One, 200 SHOP", rule)
    }

    @Test
    fun `T3 a shop named like a currency before a number asks for review`() {
        val result = Bank.evaluate("Pay 250 ₽ at Кафе Сом 24", rule("Pay {booked} at {merchant}"))
        assertEquals(Outcome.REVIEW, result.outcome)
    }
}
