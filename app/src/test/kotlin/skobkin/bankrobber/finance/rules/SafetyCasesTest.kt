package skobkin.bankrobber.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.NotificationText
import java.math.BigDecimal

/** A second amount under the {any} that runs over the one read, and an emoji mark in front of a number. */
class SafetyCasesTest {
    private val expense = Values(TransactionType.EXPENSE, account = Bank.black)

    /** A shop behind whatever stands on the first line, as in the wallet example of docs/rules.md. */
    private fun rule(amount: String = "Покупка: {booked}", any: String = "{any}\n{merchant}") =
        Bank.rule(amount, any, values = expense)

    private fun Evaluation.additional() = openPoints.filter { it.reason == Reason.ADDITIONAL_AMOUNT }

    private fun assertKept(result: Evaluation, amount: String, vararg found: String) {
        assertEquals("${result.openPoints}", Outcome.REVIEW, result.outcome)
        assertEquals(0, BigDecimal(amount).compareTo(result.proposal!!.primary.money.amount))
        assertEquals("${result.openPoints}", listOf(Reason.ADDITIONAL_AMOUNT), result.openPoints.map { it.reason })
        val point = result.openPoints.single()
        assertNull(point.value)
        assertEquals(found.toList(), point.raw)
    }

    private fun assertComplete(result: Evaluation, amount: String) {
        assertEquals("${result.openPoints}", Outcome.COMPLETE, result.outcome)
        assertEquals(0, BigDecimal(amount).compareTo(result.proposal!!.primary.money.amount))
    }

    @Test
    fun `an amount behind the one read under the same anything asks for review`() {
        val result = Bank.evaluate("Покупка: 1 200,00 ₽, комиссия 30 ₽\nSHOP", rule())

        assertKept(result, "1200", "30 ₽")
        assertEquals("SHOP", result.proposal!!.merchant)
        assertEquals(listOf(Bank.ruleId(1)), result.additional().single().rules)
        assertEquals(listOf(Fragment(SourceField.TEXT, null, 30, 34)), result.additional().single().places)
    }

    @Test
    fun `an amount before the one read under the same anything asks for review`() {
        assertKept(Bank.evaluate("Комиссия 30 ₽. Покупка: 250 ₽\nSHOP", rule()), "250", "30 ₽")
    }

    @Test
    fun `an amount with its currency in front asks for review too`() {
        assertKept(Bank.evaluate("Покупка: 250 ₽, fee RUB 30\nSHOP", rule()), "250", "RUB 30")
        assertKept(Bank.evaluate("Покупка: RUB 250, RUB 30\nSHOP", rule()), "250", "RUB 30")
    }

    @Test
    fun `several further amounts make one point`() {
        val result = Bank.evaluate("Покупка: 250 ₽, fee 30 ₽, tip 5 ₽\nSHOP", rule())

        assertKept(result, "250", "30 ₽", "5 ₽")
    }

    @Test
    fun `equal text and big text make one point`() {
        val text = "Покупка: 250 ₽, комиссия 30 ₽\nSHOP"
        val fields = NotificationText(title = "Payment", text = text, bigText = text)

        assertKept(Bank.evaluate(Bank.event(fields = fields), rule()), "250", "30 ₽")
    }

    @Test
    fun `an anything that does not run over the amount read warns of nothing`() {
        assertComplete(Bank.evaluate("Покупка 250 ₽. Комиссия 30 ₽", Bank.rule("Покупка {booked}. Комиссия {any}")), "250")
        assertComplete(Bank.evaluate("Покупка 250 ₽. Баланс 5 000 ₽", Bank.rule("Покупка {booked}. Баланс {any}")), "250")
    }

    @Test
    fun `an ignored line is not searched`() {
        val rule = rule().copy(ignoredLines = listOf("Баланс"))

        assertComplete(Bank.evaluate("Покупка: 250 ₽\nSHOP\nБаланс 5 000 ₽", rule), "250")
    }

    @Test
    fun `an amount on another line of the anything is not one of this line`() {
        // A regex can name a group any, and that can cross lines.
        val across = Bank.rule(values = expense)
            .copy(reads = listOf(Bank.read("Pay {booked}"), Bank.read(Bank.regex("(?P<any>(?s).+)"))))

        val result = Bank.evaluate("Pay 250 ₽\nBalance 5 000 ₽", across)

        assertEquals(emptyList<OpenPoint>(), result.additional())
    }

    @Test
    fun `dates, times and digits of a shop under anything are no amounts`() {
        val line = "Покупка: 250 ₽, 22.12.2026 14:05, SHOP 24, *0007 ✔\uFE0F\nSHOP"

        assertComplete(Bank.evaluate(line, rule()), "250")
        assertComplete(Bank.evaluate(line, rule().copy(assumedCurrency = Bank.rub)), "250")
    }

    @Test
    fun `an emoji mark in front of the number that is read leaves the amount open`() {
        val mark = "\uFE0F"
        val key = "\uFE0F\u20E3"
        val rule = Bank.rule("{booked} at {merchant}")
        for (text in listOf(
            "Pay 12${mark}34 ₽ at Cafe",
            "Pay 12${key}34 ₽ at Cafe",
            "Pay 12$mark.34 ₽ at Cafe",
            "Pay 12$mark 34 ₽ at Cafe",
            "Pay 12${mark}34${mark}56 ₽ at Cafe",
        )) {
            val result = Bank.evaluate(text, rule)
            val told = "$text ${result.openPoints.map { it.reason }}"
            assertEquals(told, Outcome.REVIEW, result.outcome)
            assertNull(told, result.proposal!!.primary.money.amount)
            assertEquals(told, true, result.openPoints.any { it.reason == Reason.MALFORMED_NUMBER })
        }
    }

    @Test
    fun `an emoji mark that is not behind a digit changes nothing in front of a number`() {
        for (text in listOf("✔\uFE0F 250 ₽ at Cafe", "✔\uFE0F250 ₽ at Cafe", "250 ₽ at Cafe ✔\uFE0F")) {
            assertComplete(Bank.evaluate(text, Bank.rule("{booked} at {merchant}")), "250")
        }
    }
}
