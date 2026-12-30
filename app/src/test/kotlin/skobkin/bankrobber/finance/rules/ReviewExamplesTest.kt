package skobkin.bankrobber.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Currency
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.TransactionType
import java.math.BigDecimal

private val cad = CurrencyId("21000000-0000-0000-0000-000000000009")
private val dollars = AccountId("31000000-0000-0000-0000-000000000009")

private val withCad: FinanceCatalog =
    Bank.catalog.copy(currencies = Bank.catalog.currencies + (cad to Currency(cad, "CAD", "Dollar", precision = 2)))

private val withDollars: FinanceCatalog =
    Bank.catalog.copy(accounts = Bank.catalog.accounts + (dollars to Account(dollars, Bank.id, "Dollars", Bank.usd)))

private fun rule(vararg options: Option, assumed: Boolean = false, account: AccountId = Bank.black) =
    Bank.rule(values = Values(TransactionType.EXPENSE, account = account)).copy(
        reads = listOf(Bank.read(*options)),
        assumedCurrency = Bank.rub.takeIf { assumed },
        currencyTokens = mapOf("₽" to Bank.rub, "$" to Bank.usd),
    )

private fun rule(template: String, assumed: Boolean = false, account: AccountId = Bank.black) =
    rule(Bank.template(template), assumed = assumed, account = account)

private fun regexRule(regex: String) = rule(Bank.regex(regex))

private fun run(text: String, rule: Rule, catalog: FinanceCatalog = Bank.catalog) =
    Bank.evaluate(text, rule, catalog = catalog)

/** REVIEW, and no amount that could be saved by mistake. */
private fun noAmount(text: String, rule: Rule, catalog: FinanceCatalog = Bank.catalog): Evaluation {
    val result = run(text, rule, catalog)
    assertEquals("$text ${result.openPoints} ${result.error}", Outcome.REVIEW, result.outcome)
    assertNull(text, result.proposal!!.primary.money.amount)
    return result
}

private fun complete(
    text: String,
    rule: Rule,
    amount: String,
    merchant: String? = null,
    catalog: FinanceCatalog = Bank.catalog,
): Evaluation {
    val result = run(text, rule, catalog)
    assertEquals("$text ${result.openPoints} ${result.error}", Outcome.COMPLETE, result.outcome)
    assertEquals(text, 0, BigDecimal(amount).compareTo(result.proposal!!.primary.money.amount))
    assertEquals(text, merchant, result.proposal.merchant)
    return result
}

/** Every example of the first review, by its findings. */
class ReviewExamplesTest {
    private val expenseAt = Bank.template("Pay {booked} at {merchant}").copy(type = TransactionType.EXPENSE)
    private val refund = Bank.template("Refund {booked}").copy(type = TransactionType.INCOME)

    private fun untyped(vararg options: Option) =
        rule(*options).copy(values = Values(account = Bank.black))

    @Test
    fun `C1 a later option reads a second operation at the same place`() {
        noAmount("Pay 100 ₽ at One. Refund 50 ₽", untyped(expenseAt, refund))
    }

    @Test
    fun `C1 the order of options hides no operation`() {
        noAmount("Pay 100 ₽ at One. Refund 50 ₽", untyped(refund, expenseAt))
    }

    @Test
    fun `C2 the next line swallowed as the merchant`() {
        noAmount("Покупка: 100 ₽\nПокупка: 200 ₽", rule("Покупка: {booked}\n{merchant}"))
    }

    @Test
    fun `C2 the next line swallowed beside a second option`() {
        val rule = rule(Bank.template("Покупка: {booked}\n{merchant}"), Bank.template("Покупка: {booked}"))
        noAmount("Покупка: 100 ₽\nПокупка: 200 ₽", rule)
    }

    @Test
    fun `C2 the rest of a line swallowed as the merchant`() {
        noAmount("Pay 100 ₽ at One. Pay 200 ₽", rule("Pay {booked} at {merchant}"))
    }

    @Test
    fun `C2 the next line swallowed by any`() {
        noAmount("Pay 100 ₽\nPay 200 ₽", rule("Pay {booked}\n{any}"))
    }

    @Test
    fun `C2 a template without words swallows a second amount`() {
        noAmount("100 ₽ One, 200 ₽ Two", rule("{booked} {merchant}"))
        noAmount("100 ₽ One, 200 ₽ Two", rule("{booked} {any}"))
    }

    @Test
    fun `C2 a regex swallows a second operation in a named group`() {
        noAmount("Pay 100 ₽ at One. Pay 200 ₽ at Two", regexRule("Pay (?P<booked>[0-9]+ ₽) at (?P<merchant>.+)"))
    }

    @Test
    fun `C3 a letter for thousands or millions`() {
        for (text in listOf("Pay \$5k", "Pay \$1.5M", "Pay USD 5k", "Pay 5к ₽")) {
            noAmount(text, rule("Pay {booked}", account = dollars), withDollars)
        }
    }

    @Test
    fun `C3 a word for thousands or millions is never multiplied`() {
        for (text in listOf("Pay \$1.5 million", "Pay ₽1.5 млн", "Pay \$5 тыс", "Pay 5 ₽ thousand", "Pay 2 bn ₽")) {
            noAmount(text, rule("Pay {booked}"))
        }
    }

    @Test
    fun `C3 minor units behind the currency`() {
        noAmount("Pay 100 руб. 50 коп.", rule("Pay {booked}").copy(currencyTokens = mapOf("руб" to Bank.rub)))
        noAmount("Pay 100 ₽ 5 cents", rule("Pay {booked}"))
    }

    @Test
    fun `C3 a time is no amount`() {
        noAmount("Вход в приложение в 12:30", rule("{any} {booked}", assumed = true))
        noAmount("Pay RUB 12:30", rule("Pay {booked}"))
    }

    @Test
    fun `C3 a mark between digits breaks the number`() {
        for (text in listOf("Pay 12:30 100", "Pay 100;200", "Pay 100(5)")) {
            noAmount(text, rule("Pay {booked}", assumed = true))
        }
    }

    @Test
    fun `C4 dollars of another country are not the configured dollar`() {
        for (text in listOf("CA\$100 at SHOP", "A\$ 100 at SHOP", "HK\$ 100 at SHOP", "C\$100 at SHOP")) {
            for (template in listOf("{booked} at {merchant}", "{booked}")) {
                val result = noAmount(text, rule(template, account = dollars), withDollars)
                assertTrue(text, result.openPoints.any { it.reason == Reason.UNKNOWN_CURRENCY })
            }
        }
    }

    @Test
    fun `C4 a configured prefixed dollar still reads`() {
        val rule = rule("{booked}", account = dollars).copy(currencyTokens = mapOf("US\$" to Bank.usd))
        complete("US\$100", rule, "100", catalog = withDollars)
    }

    @Test
    fun `C4 another currency after the first one`() {
        noAmount("Pay 100 ₽ USD", rule("Pay {booked}"))
        for (catalog in listOf(withDollars, withDollars.copy(currencies = withCad.currencies))) {
            noAmount("100 \$ CAD", rule("{booked}", account = dollars), catalog)
            noAmount("100 \$ CAD", rule("{booked} {merchant}", account = dollars), catalog)
        }
    }

    @Test
    fun `C4 a capital word that starts a merchant survives behind a currency`() {
        complete("Pay 250 ₽ TOP SHOP", rule("Pay {booked} {merchant}"), "250", "TOP SHOP")
        complete("Pay 250 ₽ MAD CATS", rule("Pay {booked} {merchant}"), "250", "MAD CATS")
        noAmount("Pay 250 ₽ CAD SHOP", rule("Pay {booked} {merchant}"), withCad)
    }

    @Test
    fun `I1 a merchant behind a currency in front keeps its first word`() {
        val rule = rule("Pay {booked} {merchant}")
        complete("Pay RUB 250 AMAZON PRIME VIDEO", rule, "250", "AMAZON PRIME VIDEO")
        complete("Pay RUB 250 TOP SHOP", rule, "250", "TOP SHOP")
    }

    @Test
    fun `I1 a currency is never the merchant`() {
        complete("Pay 250 ₽", rule("Pay {booked} {merchant}"), "250")
    }

    @Test
    fun `I2 an ordinary pattern condition stops at its first match`() {
        for (regex in listOf("[a-z]", "\\p{L}")) {
            val rule = rule("Pay {booked}")
                .copy(all = listOf(Condition(Bank.BODY, ConditionTest.PATTERN, listOf(regex))))
            complete("Pay 100 ₽\n" + "lorem ipsum ".repeat(7), rule, "100")
        }
    }

    @Test
    fun `I3 a date group of a regex must be a date`() {
        noAmount("22.12 1 250 ₽", regexRule("(?P<date>[0-9. ]+) (?P<booked>[0-9]+ ₽)"))
    }

    @Test
    fun `I3 a time group of a regex must be a time`() {
        noAmount("1 250 ₽", regexRule("(?P<time>[0-9]+) (?P<booked>[0-9]+ ₽)"))
    }

    @Test
    fun `I4 a comma of the template does not split a number`() {
        val result = noAmount("SHOP, 1,250 ₽", rule("{merchant},{booked}"))
        val open = result.openPoints.first { it.reason == Reason.AMBIGUOUS_NUMBER }
        assertEquals(listOf("1.25", "1250").map { Candidate.Amount(BigDecimal(it), Bank.rub) }, open.candidates)
    }

    @Test
    fun `I4 a dot of the template does not split a number`() {
        noAmount("SHOP 1.250,00 ₽", rule("{any}.{booked}"))
    }

    @Test
    fun `I5 the start of a longer account name is ambiguous`() {
        for (template in listOf("From {account} {merchant}: {booked}", "From {account} {any}: {booked}")) {
            val result = run("From Black Card SHOP: 100 ₽", rule(template).copy(values = Values(TransactionType.EXPENSE)))
            assertEquals(template, Outcome.REVIEW, result.outcome)
            assertNull(template, result.proposal!!.primary.accountId)
        }
    }

    @Test
    fun `I5 a literal that ends a name settles it`() {
        val rule = rule("From {account}: {booked}").copy(values = Values(TransactionType.EXPENSE))
        val result = complete("From Black: 100 ₽", rule, "100")
        assertEquals(Bank.black, result.proposal!!.primary.accountId)
    }

    @Test
    fun `I5 a name of a regex is a whole word`() {
        val rule = regexRule("(?P<account>Black).* (?P<booked>[0-9]+ ₽)").copy(values = Values(TransactionType.EXPENSE))
        val result = run("Blackwood 100 ₽", rule)
        assertEquals(Outcome.REVIEW, result.outcome)
        assertNull(result.proposal!!.primary.accountId)
    }

    @Test
    fun `I6 digits in a shop name are no second operation`() {
        complete("250 ₽, PYATEROCHKA 1234, MOSCOW", rule("{booked}, {merchant}"), "250", "PYATEROCHKA 1234, MOSCOW")
        complete("250 ₽ at Shop 7 at Mall", rule("{booked} at {merchant}"), "250", "Shop 7 at Mall")
    }

    @Test
    fun `I7 a capital word of a shop name is no currency beside a known one`() {
        for (shop in listOf("BAR TOP", "PIZZA MAD", "HAIR GEL")) {
            complete("$shop 250 ₽", rule("{merchant} {booked}"), "250", shop)
        }
        noAmount("EUR 250 ₽", rule("{booked}"))
    }

    @Test
    fun `a blank card is a failed claim, so no default applies`() {
        val rule = Bank.rule(values = Values(TransactionType.EXPENSE)).copy(
            reads = listOf(Bank.read("Pay {booked}"), Bank.read("Card {card}.")),
            defaults = listOf(Bank.default()),
        )
        val result = run("Card  . Pay 100 ₽", rule)
        assertEquals(Outcome.REVIEW, result.outcome)
        assertNull(result.proposal!!.primary.accountId)
    }

    @Test
    fun `dates and times must be real ones`() {
        noAmount("1.50 250 ₽", rule("{date} {booked}"))
        noAmount("99:99 250 ₽", rule("{time} {booked}"))
        complete("31.12.26 250 ₽", rule("{date} {booked}"), "250")
        complete("12.31 23:59 250 ₽", rule("{date} {time} {booked}"), "250")
    }

    @Test
    fun `no assumed currency beside a named one behind a comma or a dot`() {
        noAmount("Pay 100, USD", rule("Pay {booked}", assumed = true))
        noAmount("Pay 100. USD", rule("Pay {booked}", assumed = true))
    }

    @Test
    fun `an emoji or a bar beside an amount with its currency`() {
        // The last one stands for an emoji that is newer than the phone.
        for (text in listOf(
            "Pay 250 ₽✅", "Pay 250 ₽|SHOP", "Pay 💳250 ₽", "Pay ⚠️250 ₽", "Pay 250 ₽→", "Pay ◾250 ₽", "Pay \uD83E\uDEFF250 ₽",
        )) {
            complete(text, rule("Pay {any}{booked}"), "250")
        }
        for (text in listOf("Pay 250✅", "Pay 250→", "Pay 250 ₽→300 ₽", "Pay •1234 RUB")) {
            noAmount(text, rule("Pay {booked}", assumed = true))
        }
    }

    @Test
    fun `spaces in a condition text are part of it`() {
        val rule = rule("Pay {booked}").copy(all = listOf(Bank.contains(" MIR ")))
        assertEquals(Outcome.UNMATCHED, run("Pay 100 ₽ MIRROR", rule).outcome)
        complete("Pay 100 ₽   MIR  card", rule, "100")
    }

    @Test
    fun `trying the ends of a name counts against the budget`() {
        val rule = rule("Card {card} {booked}")
        val options = Array(RuleLimits.OPTIONS) { Bank.template("Card {card} {booked}") }
        var checks = 0
        val result = evaluate(
            Bank.event("Card " + "1 ".repeat(4900) + "₽"), CompiledRules.of(listOf(rule(*options), rule)),
            Bank.catalog, true, LookupState.NotConfigured,
        ) { checks++ }
        assertEquals(ErrorReason.TOO_MUCH_WORK, result.error)
        assertTrue("$checks", checks > 1000)
    }

    @Test
    fun `an unknown currency word in front keeps the assumed one out`() {
        for (text in listOf("Pay евро 100", "Pay доллара 100", "Pay euro: 100", "Pay тенге 100", "Pay драмов 100")) {
            noAmount(text, rule("{any} {booked}", assumed = true))
        }
    }

    @Test
    fun `an ordinary word before a number keeps the assumed currency`() {
        complete("SHOP 100", rule("{any} {booked}", assumed = true), "100")
        complete("Cafe 100", rule("{merchant} {booked}", assumed = true), "100", "Cafe")
    }

    /** The rest of a line that a merchant took holds an amount, so it cannot be told what it is. */
    @Test
    fun `a balance in the merchant asks for review`() {
        noAmount("Pay 250 ₽ at BIG SHOP. Balance 5 000 ₽", rule("Pay {booked} at {merchant}"))
    }

    @Test
    fun `a balance that no part of the rule explains asks for review`() {
        noAmount("Pay 250 ₽ at BIG SHOP\nBalance 5 000 ₽", rule("Pay {booked} at {merchant}"))
        noAmount("Pay 250 ₽. Balance 5 000 ₽", rule("Pay {booked}"))
        complete("Pay 250 ₽ Balance 5 000 ₽", rule("Pay {booked} {any}"), "250")
    }
}
