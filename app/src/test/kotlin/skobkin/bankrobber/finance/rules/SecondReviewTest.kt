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
import java.math.BigDecimal

private val cad = CurrencyId("21000000-0000-0000-0000-000000000009")
private val dollars = AccountId("31000000-0000-0000-0000-000000000009")

private val foreign: FinanceCatalog = Bank.catalog.copy(
    currencies = Bank.catalog.currencies + (cad to Currency(cad, "CAD", "Dollar", precision = 2)),
    accounts = Bank.catalog.accounts + (dollars to Account(dollars, Bank.id, "Dollars", Bank.usd)),
)

private val tokens = mapOf("₽" to Bank.rub, "$" to Bank.usd, "₸" to Bank.kzt, "руб" to Bank.rub, "р" to Bank.rub)

private fun rule(
    vararg reads: Read,
    assumed: CurrencyId? = null,
    account: AccountId = Bank.black,
    currencies: Map<String, CurrencyId> = tokens,
) = Bank.rule(values = Values(TransactionType.EXPENSE, account = account)).copy(
    reads = reads.toList(),
    assumedCurrency = assumed,
    currencyTokens = currencies,
)

private fun rule(template: String, assumed: CurrencyId? = null, account: AccountId = Bank.black) =
    rule(Bank.read(template), assumed = assumed, account = account)

private fun options(vararg templates: String) = Bank.read(*templates.map { Bank.template(it) }.toTypedArray())

private fun run(text: String, rule: Rule) = Bank.evaluate(text, rule, catalog = foreign)

private fun review(text: String, rule: Rule): Evaluation {
    val result = run(text, rule)
    assertEquals("$text ${result.openPoints} ${result.error}", Outcome.REVIEW, result.outcome)
    assertNull(text, result.proposal!!.primary.money.amount)
    return result
}

private fun complete(text: String, rule: Rule, amount: String, merchant: String? = null) {
    val result = run(text, rule)
    assertEquals("$text ${result.openPoints} ${result.error}", Outcome.COMPLETE, result.outcome)
    assertEquals(text, 0, BigDecimal(amount).compareTo(result.proposal!!.primary.money.amount))
    assertEquals(text, merchant, result.proposal.merchant)
}

/** Every example of the second review, by its findings. */
class SecondReviewTest {
    private fun excluding(test: ConditionTest, text: String, fields: Set<SourceField> = Bank.BODY) = Bank.rule(
        number = 2, values = Values(), conditions = listOf(Condition(fields, test, listOf(text))),
    ).copy(purpose = Purpose.EXCLUSION, currencyTokens = emptyMap())

    private fun assertExcluded(text: String, exclusion: Rule) = assertEquals(
        text, Outcome.EXCLUDED, Bank.evaluate(text, rule("Pay {booked}"), exclusion).outcome,
    )

    @Test
    fun `N1 the end of a text counts as a space`() {
        assertExcluded("Pay 100 ₽ declined", excluding(ConditionTest.CONTAINS, "declined "))
    }

    @Test
    fun `N1 the start of a text counts as a space`() {
        assertExcluded("Declined Pay 100 ₽", excluding(ConditionTest.CONTAINS, " declined"))
    }

    @Test
    fun `N1 a space behind the wanted start or whole text`() {
        assertExcluded("Declined", excluding(ConditionTest.STARTS_WITH, "declined "))
        assertExcluded("Pay 100 ₽", excluding(ConditionTest.EQUALS, "Payment ", setOf(SourceField.TITLE)))
    }

    @Test
    fun `N1 a space in a wanted word still ends it`() {
        val rule = rule("Pay {booked}").copy(all = listOf(Bank.contains(" MIR ")))
        assertEquals(Outcome.UNMATCHED, run("Pay 100 ₽ MIRROR", rule).outcome)
        complete("Pay 100 ₽   MIR", rule, "100")
    }

    @Test
    fun `N2 a second currency in brackets`() {
        for (text in listOf("100 \$ (CAD)", "100 \$ (EUR)", "100 \$ (RUB)", "100 \$ [RUB]", "\$100 (CAD)")) {
            review(text, rule("{booked}", account = dollars))
        }
        complete("100 ₽ (руб.)", rule("{booked}"), "100")
    }

    @Test
    fun `N3 a balance that any takes is no second operation`() {
        val balance = "SHOP. Баланс 5 000 ₽"
        complete("250 ₽ $balance", rule("{booked} {merchant}. Баланс {any}"), "250", "SHOP")
        complete("- 250 ₽ $balance", rule("- {booked} {merchant}. Баланс {any}"), "250", "SHOP")
        complete("12:30 250 ₽ $balance", rule("{time} {booked} {merchant}. Баланс {any}"), "250", "SHOP")
        complete("250 ₽ at SHOP. Balance \$5 000", rule("{booked} at {merchant}. Balance {any}"), "250", "SHOP")
        complete("SHOP: 250 ₽. Баланс 5 000 ₽", rule("{merchant}: {booked}. Баланс {any}"), "250", "SHOP")
    }

    @Test
    fun `N3 a balance behind an amount in brackets`() {
        val text = "Pay 10 \$ (900 ₽) at SHOP. Balance 5 000 ₽"
        // The amount before the brackets is one that the second wording does not explain.
        val both = rule("Pay {original} ({booked}) at {merchant}. Balance {any}")
        complete(text, both.copy(currencyTokens = both.currencyTokens + ("\$" to Bank.usd)), "900", "SHOP")
        review(text, rule("({booked}) at {merchant}. Balance {any}"))
    }

    @Test
    fun `N3 a read of its own for the balance`() {
        for (balance in listOf("Баланс {any}", "Карта {card}, баланс {any}")) {
            val rule = rule(Bank.read("Оплата {booked}"), Bank.read(balance))
            val card = if ("card" in balance) "Карта subs, баланс" else "Баланс"
            complete("Оплата 250 ₽. $card 5 000 ₽", rule, "250")
            complete("Оплата 250 ₽\n$card 5 000 ₽", rule, "250")
        }
    }

    @Test
    fun `N3 a second operation behind a word and any is still seen`() {
        review("250 ₽ at SHOP, 200 ₽", rule("{booked} at {any}"))
        review("250 ₽ Баланс 5 000 ₽, 200 ₽", rule("{booked} Баланс {any}"))
    }

    @Test
    fun `N4 a shop that starts with a digit has no currency of the amount`() {
        val rule = rule("Pay {booked} {merchant}. Balance {any}")
        for (shop in listOf("7-ELEVEN", "4 LAPY", "36.6 APTEKA", "1C", "5ka", "24 HOUR SHOP")) {
            complete("Pay 250 ₽ $shop. Balance 5 000 ₽", rule, "250", shop)
        }
        complete("250 RUB 22.12.2026 SHOP", rule("{booked} {any}"), "250")
    }

    @Test
    fun `N5 digits of a shop name before the amount`() {
        val chain = rule("Покупка {merchant} {booked}. Баланс {any}")
        complete("Покупка PYATEROCHKA 1234 MOSCOW 250 ₽. Баланс 5 000 ₽", chain, "250", "PYATEROCHKA 1234 MOSCOW")
        val street = rule("на {booked} в {merchant}. Баланс {any}")
        complete("Оплата на 250 ₽ в SHOP на Ленина 5. Баланс 900 ₽", street, "250", "SHOP на Ленина 5")
    }

    @Test
    fun `N5 a number right behind the leading words is a second operation`() {
        review("Pay 100 ₽ at One. Pay 200 at Two", rule("Pay {booked} at {merchant}"))
        review("Покупка 100 ₽ SHOP. Покупка 3 за месяц", rule("Покупка {booked} {merchant}. Покупка"))
        review("Покупка A 100 ₽. Баланс. Покупка 200", rule("Покупка {merchant} {booked}. Баланс"))
    }

    @Test
    fun `N6 a fallback option that reads the same amount differently`() {
        fun both(first: String, second: String) = rule(options(first, second))
        complete("12:30 100 ₽", both("{time} {booked}", "{any} {booked}"), "100")
        complete("Card *0007 100 ₽", both("Card *0007 {booked}", "Card {any} {booked}"), "100")
        complete("Pay 100 ₽ at Shop 24", both("Pay {booked} at {merchant}", "{booked}"), "100", "Shop 24")
    }

    @Test
    fun `N7 the assumed currency named by the text itself`() {
        for (template in listOf("Amount in rubles: {booked}", "Сумма (руб.): {booked}", "Сумма, RUB: {booked}")) {
            complete(template.replace("{booked}", "100"), rule(template, assumed = Bank.rub), "100")
        }
        complete("Сумма тенге: 100", rule("Сумма тенге: {booked}", assumed = Bank.kzt, account = Bank.gold), "100")
        complete("100, ₽", rule("{booked}", assumed = Bank.rub), "100")
        complete("100 (RUB)", rule("{booked}", assumed = Bank.rub), "100")
    }

    @Test
    fun `N7 another currency nearby still keeps the assumed one out`() {
        review("100, \$", rule("{booked}", assumed = Bank.rub))
        review("Pay евро 100", rule("{any} {booked}", assumed = Bank.rub))
        review("Amount in USD: 100", rule("Amount in USD: {booked}", assumed = Bank.rub))
    }

    @Test
    fun `N7 the assumed currency named first hides no other one`() {
        for (text in listOf("100 (RUB) (USD)", "100 (RUB/USD)", "USD (RUB) 100")) {
            review(text, rule("{any} {booked}".takeIf { text.startsWith("USD") } ?: "{booked}", assumed = Bank.rub))
        }
    }

    @Test
    fun `N8 a second amount in a currency word that is not configured`() {
        val only = mapOf("₽" to Bank.rub)
        val rule = rule(Bank.read("{booked} {merchant}"), currencies = only)
        for (second in listOf("200 руб", "200 евро", "200 тыс", "200 million")) {
            review("100 ₽ One, $second Two", rule)
        }
        val expression = rule(
            Bank.read(Bank.regex("Pay (?P<booked>[0-9]+ ₽) at (?P<merchant>.+)")),
            currencies = only,
        )
        review("Pay 100 ₽ at One. Pay 200 руб at Two", expression)
    }

    @Test
    fun `minor units joined by a word`() {
        for (text in listOf("Pay 100 руб и 50 коп.", "Pay 100 \$ and 50 cents", "Pay 5 ₽ 30 центов")) {
            review(text, rule("Pay {booked}"))
        }
    }

    @Test
    fun `one amount that no option reads is no several operations`() {
        val result = run("Pay RUB 250", rule("Pay {booked} {merchant}"))
        assertEquals(Outcome.REVIEW, result.outcome)
        assertEquals(emptyList<Reason>(), result.openPoints.map { it.reason }.filter { it == Reason.SEVERAL_OPERATIONS })
    }

    /** Purchase, amount, shop and balance, in the ways banks write them. */
    @Test
    fun `ordinary layouts give their amount and shop`() {
        val english = "Pay {booked} at {merchant}. Balance {any}"
        val russian = "Оплата {booked} в {merchant}. Баланс {any}"
        val layouts = listOf(
            Triple(english, "Pay 250 ₽ at SHOP 24. Balance 5 000 ₽", "SHOP 24"),
            Triple(english, "Pay 250 ₽ at OZON.RU. Balance 5 000 ₽", "OZON.RU"),
            Triple(russian, "Оплата 250 ₽ в PYATEROCHKA 1234. Баланс 5 000 ₽", "PYATEROCHKA 1234"),
            Triple(russian, "Оплата 250 р в ИП ИВАНОВ И.И.. Баланс 5 000 USD", "ИП ИВАНОВ И.И."),
            Triple(russian, "Оплата 250 руб в SHOP 24, MOSCOW. Баланс 5 000 €", "SHOP 24, MOSCOW"),
            Triple(
                "Покупка {booked} {merchant} Баланс: {any}",
                "Покупка 250 ₽ 36.6 APTEKA Баланс: 5 000 ₽", "36.6 APTEKA",
            ),
            Triple(
                "карта *1234. {booked}. {merchant}. Доступно {any}",
                "карта *1234. 250 ₽. 7-ELEVEN. Доступно 5 000 ₽", "7-ELEVEN",
            ),
            Triple(
                "Purchase {booked} at {merchant} on {date}. Avail bal {any}",
                "Purchase \$250 at 4 LAPY on 22.12.2026. Avail bal \$5 000", "4 LAPY",
            ),
            Triple(
                "Balance {any}. Pay {booked} at {merchant}",
                "Balance 5 000 ₽. Pay 250 ₽ at SHOP, MOSCOW", "SHOP, MOSCOW",
            ),
            Triple(
                "Pay {booked} at {merchant}. Cashback {any}",
                "Pay 250 ₽ at SHOP 24. Cashback 5 ₽. Balance 5 000 ₽", "SHOP 24",
            ),
            Triple("Покупка {booked} в {merchant}. {any}", "Покупка 250 ₸ в 1C. Остаток 5 000 ₸", "1C"),
            Triple("{booked} {merchant}. Баланс {any}", "250 ₽ 5ka. Баланс 5 000 ₽", "5ka"),
            Triple("{booked} at {merchant}. Balance {any}", "250 ₽ at Shop 7. Balance 5 000 ₽", "Shop 7"),
            Triple("{merchant}: {booked}. Баланс {any}", "STORE 24: 250 ₽. Баланс 5 000 ₽", "STORE 24"),
            Triple(
                "Покупка {merchant} {booked}. Баланс {any}",
                "Покупка PYATEROCHKA 1234 MOSCOW 250 ₽. Баланс 5 000 ₽", "PYATEROCHKA 1234 MOSCOW",
            ),
            Triple(
                "Покупка {booked} {merchant}. Доступно {any}",
                "Покупка 250 ₽ 24 HOUR SHOP. Доступно 5 000 ₽", "24 HOUR SHOP",
            ),
        )
        assertEquals(16, layouts.size)
        // Without {any} the balance is an amount that the wording does not explain.
        review("Pay 250 ₽ at OZON.RU. Balance 5 000 ₽", rule("Pay {booked} at {merchant}. Balance"))
        for ((template, text, shop) in layouts) {
            val account = when {
                "₸" in text -> Bank.gold
                "\$250" in text -> dollars
                else -> Bank.black
            }
            complete(text, rule(template, account = account), "250", shop)
        }
    }
}
