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

    @Test
    fun `the currency of the amount read is not lent to digits in front of it`() {
        fun beside(first: String) = rule(first).copy(currencyTokens = mapOf("₽" to Bank.rub, "$" to Bank.rub))
        for ((first, line, amount) in listOf(
            Triple("{date} {booked}", "22.12 RUB 250", "250"),
            Triple("{date} {booked}", "22.12 $25", "25"),
            Triple("Card 1234 {booked}", "Card 1234 $25.00", "25"),
            Triple("SHOP 24 {booked}", "SHOP 24 ₽250", "250"),
        )) {
            assertComplete(Bank.evaluate("$line\nSHOP", beside(first)), amount)
        }
    }

    private fun wordings(vararg templates: String) = Bank.rule(values = expense)
        .copy(reads = listOf(Bank.read(*templates.map { Bank.template(it) }.toTypedArray())))

    @Test
    fun `an anything of a wording that was not used warns too`() {
        for ((second, shop) in listOf("{any}\n{merchant}" to "\nSHOP", "{any}" to "", "{any} в {merchant}" to " в SHOP")) {
            val rule = wordings("Покупка: {booked}", second)

            assertKept(Bank.evaluate("Покупка: 250 ₽, комиссия 30 ₽$shop", rule), "250", "30 ₽")
        }
    }

    @Test
    fun `what a used wording names is no question for an anything of an unused one`() {
        val text = "Покупка: 250 ₽. Баланс 5 000 ₽"
        for (named in listOf("Баланс {any}", "Баланс 5 000 ₽")) {
            assertComplete(Bank.evaluate(text, wordings("Покупка: {booked}. $named", "Покупка: {any}")), "250")
        }
    }

    @Test
    fun `an anything of another rule that runs over the amount read warns`() {
        val reading = Bank.rule("Покупка: {booked}, {any}", values = expense)
        val operation = Bank.rule("{any}\n{merchant}", number = 2, values = expense)
        val addition = operation.copy(purpose = Purpose.ADDITION, values = Values(), currencyTokens = emptyMap())
        for (other in listOf(operation, addition)) {
            val result = Bank.evaluate("Покупка: 250 ₽, комиссия 30 ₽\nSHOP", reading, other)

            assertKept(result, "250", "30 ₽")
            assertEquals(listOf(Bank.ruleId(2)), result.additional().single().rules)
        }
    }

    private fun assertBroken(text: String, rule: Rule) {
        val result = Bank.evaluate(text, rule)
        val told = "$text ${result.openPoints.map { it.reason }}"
        assertEquals(told, Outcome.REVIEW, result.outcome)
        assertNull(told, result.proposal!!.primary.money.amount)
    }

    @Test
    fun `an emoji mark that is not directly behind a digit leaves the amount open`() {
        val m = "\uFE0F"
        for (number in listOf(
            "1 ${m}200 ₽", "12.${m}34 ₽", "12\u20E3${m}34 ₽", "12$m:34 ₽", "12$m|34 ₽", "12$m₽34", "12$m ₽34",
            "12${m}RUB 34",
        )) {
            assertBroken("Pay $number at Cafe", Bank.rule("{booked} at {merchant}"))
        }
        for (number in listOf("1,${m}200", "12 ${m}340")) assertBroken("Pay RUB $number", Bank.rule("Pay {booked}"))
    }

    @Test
    fun `a mark behind a sign or word and a time without one change nothing`() {
        val m = "\uFE0F"
        assertComplete(Bank.evaluate("Pay 250 ₽ ✔$m", Bank.rule("Pay {booked}")), "250")
        assertComplete(Bank.evaluate("✔$m 250 ₽ at Cafe", Bank.rule("{booked} at {merchant}")), "250")
        assertComplete(Bank.evaluate("Cafe$m 250 ₽ at Cafe", Bank.rule("{booked} at {merchant}")), "250")
        assertComplete(Bank.evaluate("12:30 250 ₽ at Cafe", Bank.rule("{time} {booked} at {merchant}")), "250")
    }

    @Test
    fun `an emoji mark between a fee and its currency does not hide it`() {
        val m = "\uFE0F"
        for ((fee, found) in listOf("30$m ₽" to "30$m ₽", "30$m\u20E3 ₽" to "30$m\u20E3 ₽", "₽${m}30" to "₽${m}30", "30$m р." to "30")) {
            val result = Bank.evaluate("Покупка: 250 ₽, комиссия $fee\nSHOP", rule())

            assertKept(result, "250", found)
        }
    }

    @Test
    fun `the digits of a masked card with a currency ask as an amount does`() {
        assertKept(Bank.evaluate("Покупка: 250 ₽, карта *1234 RUB\nSHOP", rule()), "250", "1234 RUB")
        assertKept(Bank.evaluate("Покупка: 250 ₽, карта *1234 30 ₽\nSHOP", rule()), "250", "1234 30 ₽")
    }

    @Test
    fun `an amount in digits of two chars or behind a mark of a mask asks for review`() {
        val bold = "\uD835\uDFD1\uD835\uDFCE"
        for (rest in listOf(
            ", комиссия $bold ₽", " • 1000 ₽", " •1000 ₽", " • 1500 RUB", " * 1500 ₽", ", fee *1500 ₽",
        )) {
            val result = Bank.evaluate("Покупка: 250 ₽$rest\nSHOP", rule())

            assertEquals(rest, Outcome.REVIEW, result.outcome)
            assertEquals(rest, listOf(Reason.ADDITIONAL_AMOUNT), result.openPoints.map { it.reason })
            assertEquals(rest, 0, BigDecimal("250").compareTo(result.proposal!!.primary.money.amount))
        }
    }
}
