package skobkin.bankrobber.finance.rules

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.NotificationText

/** An amount that no part of the rule explains, and a number directly behind free text, ask for review. */
class OwnerDecisionTest {
    private val expense = Values(TransactionType.EXPENSE, account = Bank.black)

    private fun rule(vararg wordings: String, number: Int = 1) =
        Bank.rule(*wordings, number = number, values = expense)

    private fun Evaluation.reasons() = openPoints.map { it.reason }.distinct()

    private fun complete(result: Evaluation, amount: String, shop: String? = null) {
        assertEquals("${result.openPoints}", Outcome.COMPLETE, result.outcome)
        assertEquals("$amount", 0, BigDecimal(amount).compareTo(result.proposal!!.primary.money.amount))
        if (shop != null) assertEquals(shop, result.proposal.merchant)
    }

    private fun complete(text: String, rule: Rule, amount: String, shop: String? = null) =
        complete(Bank.evaluate(text, rule), amount, shop)

    private fun several(result: Evaluation, vararg found: String) {
        assertEquals("${result.openPoints}", Outcome.REVIEW, result.outcome)
        assertNull(result.proposal!!.primary.money.amount)
        val point = result.openPoints.single { it.reason == Reason.SEVERAL_OPERATIONS }
        assertEquals(Value.BOOKED, point.value)
        if (found.isNotEmpty()) assertEquals(found.toList(), point.raw.filter { it in found })
    }

    private fun several(text: String, rule: Rule, vararg found: String) = several(Bank.evaluate(text, rule), *found)

    @Test
    fun `an amount behind the end of the wording asks for review`() {
        several("Перевод 1 000 ₽. Комиссия 30 ₽", rule("Перевод {booked}"), "30 ₽")
    }

    @Test
    fun `an amount before the wording or on another line asks for review`() {
        val rule = rule("Pay {booked}")
        several("Fee 30 ₽. Pay 100 ₽", rule, "30 ₽")
        several("Pay 100 ₽\nBalance 5 000 ₽", rule, "5 000 ₽")
        several("Balance $ 5\nPay 100 ₽", rule, "$ 5")
        several("Pay 100 ₽ + 50 ₽", rule, "50 ₽")
        several("Pay 100 ₽, fee 3 тыс", rule)
    }

    @Test
    fun `a number without a currency outside the wording changes nothing`() {
        val rule = rule("Pay {booked}").copy(assumedCurrency = Bank.rub)
        complete("Order 12 at Coffee House 3. Pay 100 ₽ 22.12 12:30 *0007", rule, "100")
    }

    @Test
    fun `what anything takes, another read and ignored lines explain an amount`() {
        val text = "Покупка 250 ₽. Баланс 5 000 ₽"
        complete(text, rule("Покупка {booked}. Баланс {any}"), "250")
        complete(text, rule("Покупка {booked}. Баланс 5 000 ₽"), "250")
        complete(text, rule("Покупка {booked}", "Баланс {any}"), "250")
        val lines = "Покупка 250 ₽\nБаланс 5 000 ₽"
        complete(lines, rule("Покупка {booked}").copy(ignoredLines = listOf("Баланс")), "250")
        complete(lines, rule("Покупка {booked}", "Баланс {any}"), "250")
        several(lines, rule("Покупка {booked}"), "5 000 ₽")
    }

    @Test
    fun `a regular expression explains what it matches and no more`() {
        fun regex(source: String) = Bank.rule(values = expense)
            .copy(reads = listOf(Bank.read(Bank.regex(source))))
        val text = "Pay 100 ₽ at One. Pay 200 ₽ at Two"
        complete(text, regex(".*Pay (?P<booked>\\d+ ₽)"), "200")
        complete(text, regex("Pay (?P<booked>\\d+ ₽) at .+"), "100")
        several(text, regex("Pay (?P<booked>\\d+ ₽) at One"))
    }

    @Test
    fun `a shop before the wording is not an amount`() {
        complete("Coffee House. Pay 100 ₽", rule("Pay {booked}"), "100")
    }

    @Test
    fun `text and big text with the same fee make one point`() {
        val text = "Pay 100 ₽. Fee 30 ₽"
        val result = Bank.evaluate(
            Bank.event(fields = NotificationText(title = "Payment", text = text, bigText = text)),
            rule("Pay {booked}"),
        )
        several(result)
        assertEquals(listOf(Reason.SEVERAL_OPERATIONS), result.reasons() - Reason.ISSUE)
        assertEquals(listOf("30 ₽"), result.openPoints.single { it.reason == Reason.SEVERAL_OPERATIONS }.raw.filter { it == "30 ₽" })
    }

    @Test
    fun `an unexplained amount of one rule is not explained by another rule`() {
        val text = "Покупка 1 000 ₽. Комиссия 30 ₽"
        complete(text, rule("Покупка {booked}. Комиссия {any}"), "1000")
        several(
            Bank.evaluate(text, rule("Покупка {booked}"), rule("Покупка {booked}. Комиссия {any}", number = 2)),
            "30 ₽",
        )
    }

    @Test
    fun `an addition does not explain an amount and an exclusion still ignores`() {
        val text = "Pay 100 ₽ at Coffee House. Balance 5 000 ₽"
        val operation = rule("Pay {booked} at {merchant}.")
        val addition = rule("Balance {any}", number = 2).copy(
            purpose = Purpose.ADDITION,
            values = Values(description = "Groceries"),
            currencyTokens = emptyMap(),
        )
        several(Bank.evaluate(text, operation, addition), "5 000 ₽")
        val exclusion = rule(number = 3).copy(
            purpose = Purpose.EXCLUSION,
            all = listOf(Bank.contains("Balance")),
            values = Values(),
            currencyTokens = emptyMap(),
        )
        assertEquals(Outcome.EXCLUDED, Bank.evaluate(text, operation, exclusion).outcome)
    }

    private fun nameEnd(text: String, rule: Rule, vararg candidates: String): Evaluation {
        val result = Bank.evaluate(text, rule)
        assertEquals("$text ${result.openPoints}", Outcome.REVIEW, result.outcome)
        assertNull(result.proposal!!.primary.money.amount)
        val point = result.openPoints.single { it.value == Value.BOOKED && it.reason != Reason.ISSUE }
        assertEquals("$text", Reason.AMBIGUOUS_NAME_END, point.reason)
        assertEquals(
            candidates.map { Candidate.Amount(BigDecimal(it).stripTrailingZeros(), Bank.rub) },
            point.candidates.map { it as Candidate.Amount }
                .map { it.copy(amount = it.amount!!.stripTrailingZeros()) },
        )
        return result
    }

    @Test
    fun `a number with a space directly behind free text can begin at several places`() {
        val rule = rule("{merchant} {booked}")
        assertEquals("SHOP", nameEnd("SHOP 24 250 ₽", rule, "24250", "250").proposal!!.merchant)
        nameEnd("MARKET 1 250 ₽", rule, "1250", "250")
        nameEnd("SHOP 24 250,50 ₽", rule, "24250.50", "250.50")
        nameEnd("SHOP 1 250 000 ₽", rule, "1250000", "250000")
        nameEnd("Note 24 250 ₽", rule("{description} {booked}"), "24250", "250")
        nameEnd("SHOP 24 250 ₽", rule("{any} {booked}"), "24250", "250")
        nameEnd("SHOP 24 250 ₽", rule("{merchant} {booked}").copy(assumedCurrency = Bank.rub), "24250", "250")
    }

    @Test
    fun `a digit that ends a word directly before the amount may begin it`() {
        for (wording in listOf("{merchant} {booked}", "{description} {booked}", "{any} {booked}")) {
            nameEnd("SHOP2 500 ₽", rule(wording), "2500", "500")
        }
        complete("SHOP 500 ₽", rule("{merchant} {booked}"), "500", "SHOP")
        complete("H2O 500 ₽", rule("{merchant} {booked}"), "500", "H2O")
    }

    @Test
    fun `one possible amount is read as before`() {
        val rule = rule("{merchant} {booked}")
        complete("SHOP 250 ₽", rule, "250", "SHOP")
        complete("SHOP 1 000 ₽", rule, "1000", "SHOP")
        complete("SHOP 1 000,50 ₽", rule, "1000.50", "SHOP")
        complete("SHOP 24250 ₽", rule, "24250", "SHOP")
        assertEquals(listOf(Reason.INVALID_NUMBER), Bank.evaluate("SHOP 2024 250 ₽", rule).reasons() - Reason.ISSUE)
    }

    @Test
    fun `text that is not directly before the amount leaves the number whole`() {
        complete("SHOP: 1 250 ₽", rule("{merchant}: {booked}"), "1250", "SHOP")
        complete("SHOP на 1 250 ₽", rule("{merchant} на {booked}"), "1250", "SHOP")
        complete("Pay 1 250 ₽", rule("Pay {booked}"), "1250")
        complete("22.12 1 250 ₽", rule("{date} {booked}"), "1250")
        complete("SHOP ₽ 24 250", rule("{merchant} {booked}"), "24250", "SHOP")
    }

    private fun signed(wording: String) = rule(wording).copy(currencyTokens = mapOf("₽" to Bank.rub, "р" to Bank.rub))

    @Test
    fun `a number behind the currency of an amount behind free text leaves the end open`() {
        val at = "Pay at COFFEE 1234 RUB 540.50"
        nameEnd(at, rule("Pay at {merchant} {booked}"), "1234", "540.50")
        nameEnd(at, rule("{any} {booked}"), "1234", "540.50")
        nameEnd("$at on 22.12.2026", rule("Pay at {merchant} {booked}"), "1234", "540.50")
        // Here the currency can stand in front of the second number, and the shop holds the first amount.
        several("$at on 22.12.2026", rule("Pay at {merchant} {booked} on {date}"))
        nameEnd("SHOP 24 RUB 250", rule("{merchant} {booked}"), "24", "250")
        nameEnd("SHOP 24 ₽ 250", rule("{merchant} {booked}"), "24", "250")
        nameEnd("SHOP 24 р 250", signed("{description} {booked}"), "24", "250")
        val regex = Bank.rule(values = expense)
            .copy(reads = listOf(Bank.read(Bank.regex("(?P<merchant>\\D+) (?P<booked>\\d+ RUB)"))))
        nameEnd("COFFEE 1234 RUB 540", regex, "1234", "540")
    }

    @Test
    fun `a date, a time, a card mask or a sign in front leave the end known`() {
        val rule = rule("{merchant} {booked}")
        complete("SHOP 250 ₽ 22.12.2026", rule, "250", "SHOP")
        complete("SHOP 250 ₽ 22.12", rule, "250", "SHOP")
        complete("SHOP 250 ₽ 14:05", rule, "250", "SHOP")
        complete("SHOP 250 RUB *0007", rule, "250", "SHOP")
        complete("SHOP RUB 250", rule, "250", "SHOP")
        complete("250 ₽ 3 SHOP", rule("{booked} {merchant}"), "250")
        complete("SHOP 250 ₽ 1", rule("{merchant} {booked} 1"), "250", "SHOP")
    }

    private fun coded(vararg options: String) = rule(options.first()).copy(
        reads = listOf(Bank.read(*options.map { Bank.template(it) }.toTypedArray())),
        currencyTokens = mapOf("₽" to Bank.rub, "р" to Bank.rub, "руб." to Bank.rub),
    )

    private fun open(text: String, vararg rules: Rule) {
        val result = Bank.evaluate(text, *rules)
        assertEquals("$text ${result.openPoints}", Outcome.REVIEW, result.outcome)
        assertNull("$text ${result.openPoints}", result.proposal!!.primary.money.amount)
    }

    @Test
    fun `an option that is not used does not take the second number out of sight`() {
        for (text in listOf("SHOP 24 RUB 250", "SHOP 24 ₽ 250", "SHOP 24 р 250", "SHOP 24 руб. 250")) {
            open(text, coded("{booked}", "{merchant} {booked}"))
            open(text, coded("{merchant} {booked}", "{booked}"))
            open(text, coded("{booked}", "{description} {booked}"))
            open(text, coded("{booked}"), coded("{merchant} {booked}").copy(id = Bank.ruleId(2)))
            val two = coded("{booked}")
            open(text, two.copy(reads = two.reads + coded("{merchant} {booked}").reads))
            open(text, two.copy(reads = coded("{merchant} {booked}").reads + two.reads))
        }
    }

    @Test
    fun `cents behind a currency in letters are no date`() {
        for (second in listOf("10.12", "5.10", "3.05", "25.10", "10.12.", "10.12 SHOP", "-250", "+10.12")) {
            for (currency in listOf("RUB", "р", "руб.")) {
                open("COFFEE 1234 $currency $second", coded("{merchant} {booked}"))
                open("COFFEE 1234 $currency $second", coded("{merchant} {booked} {any}"))
            }
        }
        open("COFFEE 1234 ₽ -250", coded("{merchant} {booked}"))
        complete("SHOP 250 ₽ 22.12", coded("{merchant} {booked}"), "250", "SHOP")
        complete("Pay 250 RUB 22.12 14:05", coded("Pay {booked}"), "250")
        complete("SHOP 250 RUB 22.12.2026", coded("{merchant} {booked}"), "250", "SHOP")
        complete("SHOP 250 RUB 2026-12-22", coded("{merchant} {booked}"), "250", "SHOP")
        complete("SHOP 250 ₽ 2026-12-22", coded("{merchant} {booked}"), "250", "SHOP")
        complete("SHOP 250 RUB 22.12", coded("{merchant} {booked} {date}"), "250", "SHOP")
    }

    @Test
    fun `a number behind the currency counts inside free text`() {
        open("PYATEROCHKA 1234 RUB 540", coded("{merchant} {booked} {any}"))
        open("COFFEE 1234 RUB 540.50", coded("{merchant} {booked} {any}"))
        open("Карта 1234 RUB 540.50 SHOP", coded("{any} {booked} {merchant}"))
        open("COFFEE 1234 RUB 540.50.", coded("{merchant} {booked} {description}"))
        open("COFFEE 1234 RUB 540,50, SHOP", coded("{merchant} {booked} {description}"))
        open("COFFEE 1234 р. 250", coded("{merchant} {booked} {any}"))
        open("COFFEE 1234 р. 540.50", coded("{any} {booked} {merchant}"))
        for (shop in listOf("7-ELEVEN", "4 LAPY", "1C", "36.6 APTEKA")) {
            complete("Карта 250 ₽ $shop", coded("{any} {booked} {merchant}"), "250", shop)
        }
        complete("Pay 250 ₽ 540.50", coded("Pay {booked} {any}"), "250")
    }

    @Test
    fun `cents behind grouped thousands keep a number in a shop in sight`() {
        for (second in listOf("1,540.00", "1'540.00", "1.540,00", "12,540.50")) {
            open("Card 1234 RUB $second SHOP", coded("{any} {booked} {merchant}"))
        }
        open("COFFEE 1234 RUB 1,540.00 Yerevan", coded("{merchant} {booked} {description}"))
    }

    @Test
    fun `a field of grouped thousands behind a currency is read on a small stack`() {
        val text = "x 1 ₽ 1" + ",000".repeat(2400) + ".00 SHOP"
        var failure: Throwable? = null
        var result: Evaluation? = null
        val thread = Thread(null, { result = Bank.evaluate(text, rule("{any} {booked} {merchant}")) }, "small", 256L * 1024)
        thread.setUncaughtExceptionHandler { _, error -> failure = error }
        thread.start()
        thread.join()
        assertNull(failure)
        assertEquals(Outcome.REVIEW, result!!.outcome)
    }

    @Test
    fun `text on the line above the amount is not directly before it`() {
        complete("MARKET\n1 250 ₽", rule("{merchant}\n{booked}"), "1250", "MARKET")
        complete("MARKET\n1 250 ₽", rule("{any}\n{booked}"), "1250")
        val regex = Bank.rule(values = expense)
            .copy(reads = listOf(Bank.read(Bank.regex("(?P<merchant>.+)\\n(?P<booked>[0-9 ]+ ₽)"))))
        complete("MARKET\n1 250 ₽", regex, "1250", "MARKET")
        complete("MARKET\n24 RUB 250", rule("{merchant}\n{booked}"), "24", "MARKET")
    }

    @Test
    fun `a long number behind free text is cheap`() {
        val text = "SHOP " + "1 ".repeat(4900) + "₽"
        val result = Bank.evaluate(text, rule("{merchant} {booked}"))
        assertEquals(Outcome.REVIEW, result.outcome)
    }
}
