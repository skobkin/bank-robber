package skobkin.bankrobber.finance.rules

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Card
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.Currency
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.NotificationText

/** Every example of docs/rules.md, in the order of the document. */
class DocumentedExamplesTest {
    private val expense = Values(TransactionType.EXPENSE, account = Bank.black)

    private fun rule(vararg wordings: String, values: Values = expense) = Bank.rule(*wordings, values = values)

    /** One pattern with a regular expression. */
    private fun regexRule(regex: String) =
        Bank.rule(values = expense).copy(reads = listOf(Bank.read(Bank.regex(regex))))

    private fun run(rule: Rule, text: String, catalog: FinanceCatalog = Bank.catalog) =
        Bank.evaluate(text, rule, catalog = catalog)

    private fun complete(text: String, rule: Rule, amount: String, catalog: FinanceCatalog = Bank.catalog): Evaluation {
        val result = run(rule, text, catalog)
        assertEquals("$text ${result.openPoints}", Outcome.COMPLETE, result.outcome)
        same(amount, result.proposal!!.primary.money.amount)
        return result
    }

    private fun review(text: String, rule: Rule, reason: Reason, catalog: FinanceCatalog = Bank.catalog): Evaluation {
        val result = run(rule, text, catalog)
        assertEquals("$text ${result.openPoints}", Outcome.REVIEW, result.outcome)
        assertTrue("$text ${result.openPoints}", result.openPoints.any { it.reason == reason })
        return result
    }

    private fun same(expected: String, actual: BigDecimal?) =
        assertEquals("$actual", 0, BigDecimal(expected).compareTo(actual))

    private fun Evaluation.shop() = proposal!!.merchant

    private val extra = AccountId("31000000-0000-0000-0000-000000000009")

    private fun withAccount(currency: CurrencyId) =
        Bank.catalog.copy(accounts = Bank.catalog.accounts + (extra to Account(extra, Bank.id, "Extra", currency)))

    // The two examples.

    private val wallet = FinanceCatalog(
        institutions = listOf(
            Institution(purchase.institutionId, "Kaspi", packages = setOf(purchase.packageName)),
            Institution(transfer.institutionId, "Bank T", packages = setOf(transfer.packageName)),
        ).associateBy { it.id },
        accounts = listOf(
            Account(gold, purchase.institutionId, "Kaspi Gold", kzt),
            Account(savings, transfer.institutionId, "Savings", rub),
            Account(black, transfer.institutionId, "Black", rub),
        ).associateBy { it.id },
        currencies = listOf(kzt to "KZT", usd to "USD", rub to "RUB", Bank.amd to "AMD")
            .map { (id, code) -> Currency(id, code, code, precision = 2) }
            .associateBy { it.id },
    )

    private fun example(rule: Rule, title: String, text: String, catalog: FinanceCatalog = wallet) = evaluate(
        Bank.event(fields = NotificationText(title = title, text = text)).copy(packageName = rule.packageName),
        CompiledRules.of(listOf(rule)), catalog, true, LookupState.NotConfigured,
    )

    private val purchaseText = "Покупка: 9 120 AMD (12 084,72 ₸)\nEXAMPLE MARKET\nДоступно: 99 999,99 ₸"

    @Test
    fun aCardPurchase() {
        val result = example(purchase, "Kaspi Gold", purchaseText)
        assertEquals("${result.openPoints}", Outcome.COMPLETE, result.outcome)
        val transaction = result.proposal!!
        assertEquals(TransactionType.EXPENSE, transaction.type)
        assertEquals(gold, transaction.primary.accountId)
        same("12084.72", transaction.primary.money.amount)
        assertEquals(kzt, transaction.primary.money.currencyId)
        same("9120", transaction.original.amount)
        assertEquals(Bank.amd, transaction.original.currencyId)
        assertEquals(Settlement.PENDING, transaction.settlement)
        assertEquals("EXAMPLE MARKET", transaction.merchant)

        val inDollars = example(purchase, "Kaspi Gold", "Покупка: 135 $ (67 500,80 ₸)\nEXAMPLE SUB")
        assertEquals(usd, inDollars.proposal!!.original.currencyId)
        val local = example(purchase, "Kaspi Gold", "Покупка: 1 200,00 ₸\nMOBILE")
        assertEquals(Outcome.COMPLETE, local.outcome)
        assertEquals(Settlement.UNKNOWN, local.proposal!!.settlement)
        // Only the foreign amount: the third wording takes it, and the booked one is missing.
        val foreign = example(purchase, "Kaspi Gold", "Покупка: 9 120 AMD\nEXAMPLE MARKET")
        assertEquals(Outcome.REVIEW, foreign.outcome)
        assertNull(foreign.proposal!!.primary.money.amount)
        // The second pattern takes the whole line, so a fee on it is another amount under the same {any}.
        val withFee = "Покупка: 1 200,00 ₸, комиссия 30 ₸\nMOBILE"
        val noticed = example(purchase, "Kaspi Gold", withFee)
        assertEquals(Outcome.REVIEW, noticed.outcome)
        assertEquals(listOf(Reason.ADDITIONAL_AMOUNT), noticed.openPoints.map { it.reason })
        same("1200", noticed.proposal!!.primary.money.amount)
        assertEquals(Outcome.REVIEW, example(purchase.copy(reads = purchase.reads.take(1)), "Kaspi Gold", withFee).outcome)
    }

    @Test
    fun aTransferBetweenYourAccounts() {
        val text = "Перевод между счетами на Black 10 000 RUB"
        val result = example(transfer, "Перевод", text)
        assertEquals("${result.openPoints}", Outcome.COMPLETE, result.outcome)
        val transaction = result.proposal!!
        assertEquals(savings, transaction.primary.accountId)
        assertEquals(black, transaction.destination.accountId)
        same("10000", transaction.primary.money.amount)
        same("10000", transaction.destination.money.amount)
        assertEquals(listOf(OriginKind.DEFAULT), result.origins.getValue(Value.ACCOUNT).map { it.kind })
        assertEquals(listOf(OriginKind.COPIED), result.origins.getValue(Value.BOOKED).map { it.kind })

        val without = example(transfer.copy(defaults = emptyList()), "Перевод", text)
        assertEquals(Outcome.REVIEW, without.outcome)
        assertNull(without.proposal!!.primary.accountId)
        assertNull(without.proposal!!.primary.money.amount)
    }

    // Writing a first rule.

    @Test
    fun aFirstRuleNeedsTheSignOfItsCurrency() {
        val first = rule("Pay {booked}").copy(currencyTokens = emptyMap())
        review("Pay 250 ₽", first, Reason.UNKNOWN_CURRENCY)
        complete("Pay 250 ₽", first.copy(currencyTokens = mapOf("₽" to Bank.rub)), "250")
    }

    // When it applies.

    @Test
    fun conditionsFindPartsOfWordsAndSeeSkippedLines() {
        val bonus = rule("Pay {booked}").copy(all = listOf(Bank.contains("on")))
        assertEquals(Outcome.COMPLETE, run(bonus, "Pay 100 ₽. BONUS").outcome)
        val skipping = rule("Pay {booked}").copy(all = listOf(Bank.contains("Balance")), ignoredLines = listOf("Balance"))
        complete("Pay 100 ₽\nBalance 900 ₽", skipping, "100")
    }

    @Test
    fun anExclusionIgnoresANotification() {
        val promotion = rule().copy(
            id = Bank.ruleId(2), purpose = Purpose.EXCLUSION, all = listOf(Bank.contains("Скидка")), values = Values(),
            currencyTokens = emptyMap(),
        )
        val result = Bank.evaluate("Pay 1 000 ₽\nСкидка до 500 ₽", rule("Pay {booked}"), promotion)
        assertEquals(Outcome.EXCLUDED, result.outcome)
        assertNull(result.proposal)
    }

    @Test
    fun anAdditionAddsADescription() {
        val addition = Rule(
            id = Bank.ruleId(2), name = "Groceries", institutionId = Bank.id, packageName = Bank.APP,
            purpose = Purpose.ADDITION,
            all = listOf(Bank.contains("EXAMPLE MARKET", setOf(SourceField.FOUND_MERCHANT))),
            values = Values(description = "Groceries"),
        )
        val shop = rule("Pay {booked} at {merchant}")
        val result = Bank.evaluate("Pay 100 ₽ at EXAMPLE MARKET", shop, addition)
        assertEquals("${result.openPoints}", Outcome.COMPLETE, result.outcome)
        assertEquals("Groceries", result.proposal!!.description)

        val own = shop.copy(values = expense.copy(description = "Food"))
        val conflict = Bank.evaluate("Pay 100 ₽ at EXAMPLE MARKET", own, addition)
        assertTrue(conflict.openPoints.any { it.reason == Reason.CONFLICT && it.value == Value.DESCRIPTION })
    }

    @Test
    fun twoRulesThatDisagreeAskForReview() {
        val income = Bank.rule("Pay {booked}", number = 2, values = Values(TransactionType.INCOME, account = Bank.black))
        val result = Bank.evaluate("Pay 250 ₽", rule("Pay {booked}"), income)
        assertEquals(Outcome.REVIEW, result.outcome)
        same("250", result.proposal!!.primary.money.amount)
        assertNull(result.proposal!!.type)
    }

    // Wording and placeholders.

    @Test
    fun wordingsIgnoreCaseAndRunsOfSpaces() {
        complete("PAY   100 ₽", rule("pay {booked}"), "100")
        complete("Info. Pay 100 ₽ now", rule("Pay {booked}"), "100")
        assertEquals("Coffee House, Main street", run(rule("Pay {booked} at {merchant}"), "Pay 100 ₽ at Coffee House, Main street").shop())
        assertEquals("Coffee House", run(rule("Pay {booked} at {merchant} "), "Pay 100 ₽ at Coffee House").shop())
        complete("{Pay} 100 ₽", rule("{{Pay}} {booked}"), "100")
    }

    @Test
    fun aWordingWhoseShopIsOnlyAMarkGivesWay() {
        val both = Bank.read(Bank.template("Pay {booked} {merchant}"), Bank.template("Pay {booked}, {merchant}"))
        assertEquals("OZON", complete("Pay 100 ₽, OZON", rule().copy(reads = listOf(both)), "100").shop())
        val dash = Bank.read(Bank.template("Pay {booked} {merchant}"), Bank.template("Pay {booked} - {merchant}"))
        assertEquals("OZON", complete("Pay 100 ₽ - OZON", rule().copy(reads = listOf(dash)), "100").shop())
    }

    @Test
    fun lettersWhoseCapitalsAreOtherLetters() {
        for ((small, large) in listOf("alış" to "ALIŞ", "iade" to "İADE", "groß" to "GROSS", "արև" to "ԱՐԵՎ")) {
            complete("$small 100 ₽", rule("$small {booked}"), "100")
            assertEquals(large, Outcome.REVIEW, run(rule("$small {booked}"), "$large 100 ₽").outcome)
        }
        for ((word, found) in listOf("ALIŞ" to true, "İADE" to true, "GROSS" to false, "ԱՐԵՎ" to false)) {
            val unless = rule("Pay {booked}").copy(
                none = listOf("alış", "iade", "groß", "արև").map { Bank.contains(it) },
            )
            assertEquals(word, found, run(unless, "$word. Pay 100 ₽").outcome == Outcome.UNMATCHED)
        }
    }

    @Test
    fun aCodeWithADigitHasToBeASignToo() {
        val points = CurrencyId("41000000-0000-0000-0000-000000000009")
        val catalog = withAccount(points)
            .let { it.copy(currencies = it.currencies + (points to Currency(points, "X5", "X5", precision = 0))) }
        val paying = rule("Pay {booked}", values = Values(TransactionType.EXPENSE, account = extra))
        assertEquals(Outcome.REVIEW, run(paying, "Pay 100 X5", catalog).outcome)
        complete("Pay 100 X5", paying.copy(currencyTokens = mapOf("X5" to points)), "100", catalog)
    }

    @Test
    fun dateAndTimeTakeTheirOwnDigits() {
        complete("22.12.26 12:30 250 ₽", rule("{date} {time} {booked}"), "250")
        review("12:30 250 ₽", rule("{any} {booked}"), Reason.PARTIAL_NUMBER)
    }

    // Amounts.

    @Test
    fun anAmountThatNoWordingCovers() {
        val paying = rule("Pay {booked}")
        for (text in listOf("Fee 30 ₽. Pay 100 ₽", "Pay 100 ₽. Fee 30 ₽", "Pay 100 ₽\nFee 30 ₽")) {
            review(text, paying, Reason.SEVERAL_OPERATIONS)
        }
        complete("Order 12. Pay 100 ₽", paying, "100")
        for (wording in listOf("{merchant} {booked}", "{description} {booked}", "{any} {booked}")) {
            review("SHOP 24 250 ₽", rule(wording), Reason.AMBIGUOUS_NAME_END)
        }
        review("COFFEE 1234 RUB 540.50", rule("{merchant} {booked}"), Reason.AMBIGUOUS_NAME_END)
        review("COFFEE 1234 RUB 540.50", rule("{merchant} {booked} {any}"), Reason.AMBIGUOUS_NAME_END)
        for (text in listOf("Visa 24 250 ₽", "Visa 1234 RUB 540.50")) {
            review(text, rule("{card} {booked}"), Reason.AMBIGUOUS_NAME_END)
        }
        complete("MARKET\n1 250 ₽", rule("{merchant}\n{booked}"), "1250")
        complete("Order 12. Pay 100 ₽", paying, "100")
        review("Pay 100 ₽. Fee 3 тыс", paying, Reason.SEVERAL_OPERATIONS)
        val titled = Bank.event(fields = NotificationText(title = "Fee 30 ₽", text = "Pay 100 ₽"))
        assertEquals(Outcome.COMPLETE, Bank.evaluate(titled, paying).outcome)
    }

    @Test
    fun aNumberThatCanMeanTwoAmounts() {
        val plain = rule("Pay {booked}")
        review("Pay 1,234 ₽", plain, Reason.AMBIGUOUS_NUMBER)
        complete("Pay 1,234 ₽", plain.copy(numbers = NumberFormat.DOT_DECIMAL), "1234")
        complete("Pay 1,234 ₽", plain.copy(numbers = NumberFormat.COMMA_DECIMAL), "1.234")
        complete("Pay 1 234,50 ₽", plain, "1234.5")
        review("Pay 12,500.00 ₽", plain, Reason.INVALID_NUMBER)
        complete("Pay 12.500,00 ₽", plain.copy(numbers = NumberFormat.COMMA_DECIMAL), "12500")
        complete("Pay 12,500.00 ₽", plain.copy(numbers = NumberFormat.DOT_DECIMAL), "12500")
    }

    @Test
    fun signsAndCurrencies() {
        val plain = rule("Pay {booked}")
        review("Pay -100 ₽", plain, Reason.SIGN)
        complete("Pay -100 ₽", plain.copy(signGivesType = true), "100")
        review("Salary - 100 ₽", rule("Salary {booked}").copy(signGivesType = true), Reason.SIGN)
        complete("Salary - 100 ₽", rule("Salary - {booked}").copy(signGivesType = true), "100")
        val transfer = Values(TransactionType.TRANSFER, account = Bank.black, toAccount = Bank.blackCard)
        val moving = rule("Move {booked}", values = transfer).copy(signGivesType = true, sameAmountOnBothSides = true)
        review("Move -100 ₽", moving, Reason.CONFLICT)
        complete("Move -100 ₽", moving.copy(reads = rule("Move -{booked}").reads), "100")
        review("Pay 100 €", plain, Reason.UNKNOWN_CURRENCY)
        complete("Pay 100 RUB", plain, "100")
        review("Pay 100", plain, Reason.NO_CURRENCY)
        complete("Pay 100", plain.copy(assumedCurrency = Bank.rub), "100")
    }

    // Accounts and cards.

    @Test
    fun aCardLeadsToTheAccountInTheCurrencyOfTheAmount() {
        val card = rule("Card {card}. Pay {booked}", values = Values(TransactionType.EXPENSE))
        val result = complete("Card flex. Pay 1 000 AMD", card, "1000")
        assertEquals(Bank.dram, result.proposal!!.primary.accountId)
        review("Card flex. Pay 1 000", card, Reason.NOT_ONE_ACCOUNT_FOR_CARD)
        review("Card *0007. Pay 200 RUB", card, Reason.AMBIGUOUS_NAME)
    }

    @Test
    fun twoDefaultAccountsThatApply() {
        val paying = rule("Pay {booked}", values = Values(TransactionType.EXPENSE))
        for (other in listOf(Bank.dram, Bank.blackCard)) {
            val both = listOf(Bank.default(), Bank.default(other))
            review("Pay 100 ₽", paying.copy(defaults = both), Reason.CONFLICTING_DEFAULTS)
        }
        review("Pay 100 AMD", paying.copy(defaults = listOf(Bank.default())), Reason.DEFAULT_IN_OTHER_CURRENCY)
    }

    // Advice.

    @Test
    fun moreThanOneShortWordBeforeTheAmount() {
        val text = "Кафе на 5 этаже. Оплата на 250 ₽"
        review(text, rule("на {booked}"), Reason.SEVERAL_OPERATIONS)
        complete(text, rule("Оплата на {booked}"), "250")
    }

    @Test
    fun whatFollowsTheShopIsNamed() {
        val text = "Pay 100 ₽ at Coffee House. Balance 3 000 ₽"
        review(text, rule("Pay {booked} at {merchant}"), Reason.SEVERAL_OPERATIONS)
        val named = complete(text, rule("Pay {booked} at {merchant}. Balance {any}"), "100")
        assertEquals("Coffee House", named.shop())
    }

    @Test
    fun aShopBehindTheAmount() {
        review("Pay 250 ₽ TOP SHOP", rule("Pay {booked}"), Reason.TWO_CURRENCIES)
        assertEquals("TOP SHOP", complete("Pay 250 ₽ TOP SHOP", rule("Pay {booked} {merchant}"), "250").shop())
    }

    @Test
    fun theMaskOfACardStaysInThePlaceholder() {
        val oneCard = Bank.catalog.without(cards = listOf(Bank.subs))
        val text = "Pay 100 ₽. Card *0007"
        complete(text, rule("Pay {booked}. Card {card}"), "100", oneCard)
        assertEquals(Outcome.REVIEW, run(rule("Pay {booked}. Card *{card}"), text, oneCard).outcome)
    }

    @Test
    fun aBalanceIsNamedOrSkipped() {
        val text = "Topped up by 500 ₽. Balance 900 ₽"
        val income = Values(TransactionType.INCOME, account = Bank.black)
        review(text, rule("Topped up by {booked}", values = income), Reason.SEVERAL_OPERATIONS)
        complete(text, rule("Topped up by {booked}. Balance {any}", values = income), "500")
        val lines = "Topped up by 500 ₽\nBalance 900 ₽"
        val skipping = rule("Topped up by {booked}", values = income).copy(ignoredLines = listOf("Balance"))
        complete(lines, skipping, "500")
    }

    @Test
    fun aSecondLineThatLooksLikeAPurchase() {
        val text = "Pay 100 ₽ at Coffee House\nMIR *0007 · 12 340 ₽"
        review(text, rule("{booked}"), Reason.SEVERAL_OPERATIONS)
        complete(text, rule("{booked}").copy(ignoredLines = listOf("MIR")), "100")
    }

    @Test
    fun aSpaceAtTheEndOfAConditionCounts() {
        val unless = rule("Pay {booked}").copy(none = listOf(Bank.contains("declined ")))
        assertEquals(Outcome.COMPLETE, run(unless, "Pay 100 ₽ declined.").outcome)
        assertEquals(Outcome.UNMATCHED, run(unless, "Pay 100 ₽ declined").outcome)
        assertEquals(Outcome.UNMATCHED, run(unless, "Pay 100 ₽ declined\nBalance").outcome)

        fun met(test: ConditionTest, words: String): Boolean {
            val only = rule("Pay {booked}").copy(all = listOf(Bank.contains(words).copy(test = test)))
            return run(only, "Pay 100 ₽").outcome != Outcome.UNMATCHED
        }
        assertTrue(met(ConditionTest.STARTS_WITH, " Pay "))
        assertEquals(false, met(ConditionTest.STARTS_WITH, "Pay 1 "))
        assertTrue(met(ConditionTest.EQUALS, " Pay 100 ₽ "))
    }

    // Saved as complete, although a person would read it differently.

    @Test
    fun aRegularExpressionThatRunsOverTheRest() {
        val text = "Pay 100 ₽ at One. Pay 200 ₽ at Two"
        complete(text, regexRule(""".*Pay (?P<booked>\d+ ₽)"""), "200")
        complete(text, regexRule("""Pay (?P<booked>\d+ ₽) at .+"""), "100")
    }

    @Test
    fun whatAnyTakesIsNotSearched() {
        complete("100 ₽. Pay 200 ₽", rule("{booked}. Pay {any}"), "100")
        complete("540,50 USD в COFFEE. Итого 900 ₽", rule("{any}. Итого {booked}"), "900")
        review("540,50 USD в COFFEE 900 ₽", rule("{any} {booked}"), Reason.SEVERAL_OPERATIONS)
    }

    @Test
    fun whatALineToSkipHoldsIsNotSearched() {
        val balance = rule("Topped up by {booked}. Balance {any}")
        complete("Topped up by 500 ₽. Balance 900 ₽. Fee 30 ₽", balance, "500")
        val skipping = rule("Topped up by {booked}").copy(ignoredLines = listOf("Balance"))
        complete("Topped up by 500 ₽\nBalance 900 ₽. Fee 30 ₽", skipping, "500")
    }

    @Test
    fun aSecondAmountWithoutACurrencyWithAnAssumedOne() {
        complete("Перевод 1 000. Комиссия 30", rule("Перевод {booked}").copy(assumedCurrency = Bank.rub), "1000")
    }

    @Test
    fun aNumberWithoutCentsBehindTheAmountInAShop() {
        complete("Карта 1234 RUB 540 SHOP", rule("{any} {booked} {merchant}"), "1234")
    }

    @Test
    fun aSmallAmountThatPassesForADate() {
        complete("SHOP 24 ₽ 5.10", rule("{merchant} {booked}"), "24")
        complete("SHOP 24 RUB 5.10 14:05", rule("{merchant} {booked} {any}"), "24")
    }

    @Test
    fun anAmountThatPassesForTheDate() {
        val result = complete("5.10 RUB OZON. Balance 9 000 ₽", rule("{date} {merchant} {booked}"), "9000")
        assertEquals("RUB OZON. Balance", result.shop())
        review("Pay 250 ₽ at OZON. Fee 5.10 ₽", rule("Pay {booked} at {merchant} {date}"), Reason.SEVERAL_OPERATIONS)
    }

    @Test
    fun aCurrencyBesideADate() {
        val rule = rule("{date} {merchant} {booked}").copy(currencyTokens = mapOf("₽" to Bank.rub, "$" to Bank.usd))
        for (text in listOf("22.12 $ STORE 900 ₽", "Account RUB 22.12 OZON 900 ₽")) review(text, rule, Reason.SEVERAL_OPERATIONS)
        assertEquals("EURO SPAR", complete("22.12 EURO SPAR 900 ₽", rule, "900").shop())
        assertEquals("OZON", complete("Account RUB 22.12.2026 OZON 900 ₽", rule, "900").shop())
    }

    @Test
    fun aDateThatPassesForTheAmount() {
        complete("22.12 RUB 250 OZON", rule("{booked} {merchant}"), "22.12")
        complete("22.12 RUB 250 OZON", rule("{date} {booked} {merchant}"), "250")
    }

    @Test
    fun aNumberBehindAColonCommaOrBracket() {
        complete("COFFEE 1234 RUB: 540.50", rule("{merchant} {booked} {any}"), "1234")
        complete("SHOP 24 RUB (250)", rule("{merchant} {booked}"), "24")
        review("Pay 12\uFE0F34 ₽ at Cafe", rule("{booked} at {merchant}"), Reason.MALFORMED_NUMBER)
        review("Pay RUB 12\uFE0F34", rule("Pay {booked}"), Reason.MALFORMED_NUMBER)
    }

    @Test
    fun aWordingThatBeginsWithTheAmount() {
        complete("SHOP 24 250 ₽", rule("{booked}"), "24250")
        val wordings = Bank.read(Bank.template("{booked}"), Bank.template("{merchant} {booked}"))
        complete("SHOP 24 250 ₽", rule("{booked}").copy(reads = listOf(wordings)), "24250")
    }

    @Test
    fun aShopThatBeginsWithDigitsBehindACurrencyInFront() {
        val text = "Pay RUB 540 220 VOLT"
        complete(text, rule("Pay {booked}"), "540220")
        assertEquals("VOLT", complete(text, rule("Pay {booked} {merchant}"), "540220").shop())
    }

    @Test
    fun aShopWithTheMarkThatEndsIt() {
        val text = "Pay 250 ₽ at OZON.RU."
        assertEquals("OZON", complete(text, rule("Pay {booked} at {merchant}."), "250").shop())
        val named = rule("Pay {booked} at {merchant}. Balance {any}")
        assertEquals("OZON.RU", complete("$text Balance 90 ₽", named, "250").shop())
    }

    @Test
    fun aCardWhoseNameBeginsWithThatOfAnother() {
        val visa = CardId("41000000-0000-0000-0000-000000000009")
        val catalog = Bank.catalog.copy(
            cards = Bank.catalog.cards + (visa to Bank.catalog.cards.getValue(Bank.mir).copy(id = visa, name = "Visa")),
        )
        val directly = rule("Pay {booked} {card} {merchant}")
        val text = "Pay 250 ₽ Visa Platinum OZON"
        val result = complete(text, directly, "250", catalog)
        assertEquals(visa, result.proposal!!.primary.cardId)
        assertEquals("Platinum OZON", result.shop())
        val longer = catalog.cards.getValue(visa).copy(id = Bank.subs, name = "Visa Platinum")
        review(text, directly, Reason.AMBIGUOUS_NAME, catalog.copy(cards = catalog.cards + (Bank.subs to longer)))
        review("Pay 250 ₽ Visa Platinum, OZON", rule("Pay {booked} {card}, {merchant}"), Reason.UNKNOWN_NAME, catalog)
    }

    @Test
    fun aShopThatIsCutOff() {
        val cut = complete("Pay 100 ₽ at Coffee Hou…", rule("Pay {booked} at {merchant}"), "100")
        assertEquals("Coffee Hou…", cut.shop())
    }

    @Test
    fun thousandsApartOrInSlang() {
        for ((text, amount) in listOf("Pay ₽5 k" to "5", "Pay ₽2 лям" to "2", "Pay ₽2 lakh" to "2")) {
            complete(text, rule("Pay {booked}"), amount)
        }
    }

    @Test
    fun anAmountWithoutACurrencyBesideTheReadOne() {
        val paying = rule("Pay {booked}").copy(currencyTokens = mapOf("₽" to Bank.rub, "руб" to Bank.rub))
        for (text in listOf(
            "Pay 100 ₽ x 3", "Pay 100 ₽ 50", "Pay 100 руб 50к", "Pay 100 ₽ One, 200 Two",
            "Pay 100 ₽ at One. Then 200", "Pay 100 ₽. Pay: 200",
        )) {
            complete(text, paying, "100")
        }
    }

    @Test
    fun aSecondAmountInASpellingThatIsNotKnown() {
        val paying = rule("Pay {booked}")
        complete("Pay 100 ₽, fee 30 zł", paying, "100")
        val named = paying.copy(currencyTokens = mapOf("₽" to Bank.rub, "zł" to Bank.kzt))
        review("Pay 100 ₽, fee 30 zł", named, Reason.SEVERAL_OPERATIONS)
        for (fee in listOf("30 USD", "30 $", "30 руб", "30 dollars", "30 драм")) {
            review("Pay 100 ₽, fee $fee", paying, Reason.SEVERAL_OPERATIONS)
        }
    }

    @Test
    fun aSecondAmountApartFromItsCurrency() {
        complete("Pay 100 ₽. Fee 30 (RUB)", rule("Pay {booked}"), "100")
        val assumed = rule("Сумма, руб.: {booked}").copy(assumedCurrency = Bank.rub)
        complete("Сумма, руб.: 1000. Комиссия, руб.: 30", assumed, "1000")
    }

    @Test
    fun aSecondCurrencyThatIsNotSeen() {
        val inUsd = withAccount(Bank.usd)
        val dollars = rule("Pay {booked}", values = Values(TransactionType.EXPENSE, account = extra))
            .copy(currencyTokens = mapOf("$" to Bank.usd))
        for (text in listOf("Pay 100 $, CAD", "Pay 100 $ - CAD", "Pay 100 $ (в CAD)", "Pay 100 $ (cad)")) {
            assertEquals(text, Bank.usd, complete(text, dollars, "100", inUsd).proposal!!.primary.money.currencyId)
        }
        complete("Pay 100 $ CAD SHOP", dollars.copy(reads = rule("Pay {booked} {merchant}").reads), "100", inUsd)
        fun assumed(wording: String) = rule(wording).copy(assumedCurrency = Bank.rub)
        for ((text, amount) in listOf(
            "Pay 250 (в USD)" to "250", "Pay 25, валюта: USD" to "25", "Pay 100, в долларах" to "100", "Pay 100\nUSD" to "100",
        )) {
            complete(text, assumed("Pay {booked}"), amount)
        }
        complete("В долларах США: 100", assumed("{any}: {booked}"), "100")
        complete("USDT 540.50", assumed("{booked}"), "540.5")
        complete("Pay USDT 540.50", assumed("{any} {booked}"), "540.5")
        assertEquals("SHOP USDT", complete("SHOP USDT 540.50", assumed("{merchant} {booked}"), "540.5").shop())
        review("Pay USDT 540.50", assumed("Pay {booked}"), Reason.UNKNOWN_CURRENCY)
    }

    @Test
    fun aCurrencyThatIsNotKnownBehindAMark() {
        val usdt = CurrencyId("21000000-0000-0000-0000-000000000006")
        val added = Bank.catalog.copy(
            currencies = Bank.catalog.currencies + (usdt to Currency(usdt, "USDT", "Tether", precision = 2)),
        )
        fun assumed(wording: String) = rule(wording).copy(assumedCurrency = Bank.rub)
        for ((text, wording) in listOf(
            "Pay 100 (USDT)" to "Pay {booked}", "Pay 100, zł" to "Pay {booked}", "Amount (USDT): 100" to "Amount (USDT): {booked}",
        )) {
            complete(text, assumed(wording), "100")
            val told = assumed(wording).copy(currencyTokens = mapOf("zł" to Bank.kzt))
            assertEquals(text, Outcome.REVIEW, run(told, text, added).outcome)
        }
        review("Pay 100 USDT", assumed("Pay {booked}"), Reason.UNKNOWN_CURRENCY)
    }

    @Test
    fun aDayThatNoMonthHas() {
        complete("31.02.26 Pay 100 ₽", rule("{date} Pay {booked}"), "100")
    }

    @Test
    fun aDefaultBesideACardThatNoWordingReads() {
        val paying = rule("Card {card}.", "Pay {booked}", values = Values(TransactionType.EXPENSE))
            .copy(defaults = listOf(Bank.default()))
        val result = complete("С карты *9999. Pay 100 ₽", paying, "100")
        assertEquals(Bank.black, result.proposal!!.primary.accountId)

        val fixed = rule("Card {card}.", "Pay {booked}")
        assertEquals(Bank.black, complete("С карты *9999. Pay 100 ₽", fixed, "100").proposal!!.primary.accountId)
    }

    @Test
    fun conditionsCompareLettersExactly() {
        val unless = rule("Pay {booked}").copy(none = listOf(Bank.contains("отклонен")))
        assertEquals(Outcome.UNMATCHED, run(unless, "Pay 100 ₽ отклонен").outcome)
        complete("Pay 100 ₽ отклонён", unless, "100")
        // The second "о" is a Latin one.
        complete("Pay 100 ₽ отклoнен", unless, "100")
    }

    // Asks for review, although the text is clear.

    @Test
    fun aShopThatLooksLikeMoney() {
        val behind = rule("Pay {booked} {merchant}")
        review("Pay 100 ₽ МИЛЛИОН РОЗ", behind, Reason.MALFORMED_NUMBER)
        review("Pay 100 ₽ 5 КОПЕЕК", behind, Reason.PARTIAL_NUMBER)
        for (shop in listOf("SHOP 24 TOP", "Кафе Сом 24", "Кафе 5 Сом")) {
            review("Pay 100 ₽ at $shop", rule("Pay {booked} at {merchant}"), Reason.SEVERAL_OPERATIONS)
        }
        review("Pay 250 ₽ (TOP) SHOP", rule("Pay {booked} {merchant}"), Reason.TWO_CURRENCIES)
        assertEquals(Outcome.REVIEW, run(rule("Pay {booked} at {merchant}"), "Pay 100 ₽ at SHOP TOP 200").outcome)
    }

    @Test
    fun aLargeAmountBehindAShop() {
        review("MARKET 1 250 ₽", rule("{merchant} {booked}"), Reason.AMBIGUOUS_NAME_END)
        complete("SHOP 24 000 ₽", rule("{merchant} {booked}"), "24000")
        review("Оплата: 1 250 ₽", rule("{any} {booked}"), Reason.AMBIGUOUS_NAME_END)
        complete("Оплата: 1 250 ₽", rule("Оплата: {booked}"), "1250")
        val worded = complete("MARKET на 1 250 ₽", rule("{merchant} на {booked}"), "1250")
        assertEquals("MARKET", worded.shop())
    }

    @Test
    fun aShopThatEndsInADigitBeforeTheAmount() {
        review("Tele2 500 ₽", rule("{merchant} {booked}"), Reason.AMBIGUOUS_NAME_END)
        assertEquals("Tele2", complete("Tele2 на 500 ₽", rule("{merchant} на {booked}"), "500").shop())
    }

    @Test
    fun aWordingThatEndsInDigitsBeforeTheAmount() {
        review("SHOP 24 250 ₽", rule("SHOP 24 {booked}"), Reason.PARTIAL_NUMBER)
    }

    @Test
    fun aDateBehindAnAmountWithItsCurrencyInFront() {
        review("Pay RUB 1500 22.12.2026", rule("Pay {booked}"), Reason.INVALID_NUMBER)
        complete("Pay RUB 1500 22.12.2026", rule("Pay {booked} {date}"), "1500")
    }

    @Test
    fun twoAmountsDirectlyBehindAShop() {
        val wording = "{merchant} {original} {booked}"
        assertEquals(Outcome.REVIEW, run(rule(wording), "OZON 10 USD 900 RUB").outcome)
        assertEquals("OZON", complete("OZON: 10 USD 900 RUB", rule("{merchant}: {original} {booked}"), "900").shop())
    }

    @Test
    fun twoAmountsWithOnlyASpaceBetweenTheirNumbers() {
        fun signs(wording: String) = rule(wording).copy(currencyTokens = mapOf("₽" to Bank.rub, "$" to Bank.usd))
        val rule = signs("Pay {original} {booked}")
        for (text in listOf("Pay $12.30 540.50 ₽", "Pay $10 900 ₽")) review(text, rule, Reason.PARTIAL_NUMBER)
        for ((text, reading) in listOf(
            "Pay $12.30 ₽540.50" to rule, "Pay 12.30 $ 540.50 ₽" to rule, "Pay $12.30, 540.50 ₽" to signs("Pay {original}, {booked}"),
        )) {
            same("12.30", complete(text, reading, "540.50").proposal!!.original.amount)
        }
    }

    @Test
    fun aNumberBehindTheCurrency() {
        val shop = rule("{merchant} {booked}")
        for (text in listOf("SHOP 250 ₽ 1234", "SHOP 250 ₽ 22 дек", "SHOP 250 RUB 22.12")) {
            review(text, shop, Reason.AMBIGUOUS_NAME_END)
        }
        complete("SHOP 250 RUB 22.12", rule("{merchant} {booked} {date}"), "250")
        review("SHOP 250 ₽ 1234", rule("{merchant} {booked} {any}"), Reason.AMBIGUOUS_NAME_END)
        review("Visa 250 ₽ 1234", rule("{card} {booked}"), Reason.AMBIGUOUS_NAME_END)
    }

    @Test
    fun aWordingWithoutWordsThatFitsASecondTime() {
        review("OZON 250 ₽ Card 1234", rule("{merchant} {booked}"), Reason.SEVERAL_OPERATIONS)
        assertEquals("OZON", complete("OZON 250 ₽ Card 1234", rule("{merchant} {booked} {any}"), "250").shop())
        val account = Values(TransactionType.EXPENSE)
        review("Black 250 ₽ SHOP 24", rule("{account} {booked}", values = account), Reason.SEVERAL_OPERATIONS)
        val named = complete("Black 250 ₽ SHOP 24", rule("{account} {booked} {merchant}", values = account), "250")
        assertEquals("SHOP 24", named.shop())
    }

    @Test
    fun aCardThatIsNotNamedBesideTheAmount() {
        val both = Bank.read(Bank.template("Оплата {card} {booked}"), Bank.template("Оплата {booked}"))
        for (reads in listOf(both, Bank.read("Оплата {card} {booked}"))) {
            review("Оплата 1 250 ₽", rule().copy(reads = listOf(reads)), Reason.AMBIGUOUS_NAME_END)
        }
        complete("Оплата 1 250 ₽", rule("Оплата {booked}"), "1250")
    }

    @Test
    fun aCardOfSeveralWordsDirectlyBeforeAShop() {
        val visa = Card(CardId("41000000-0000-0000-0000-000000000004"), Bank.id, "Visa Gold", accountIds = setOf(Bank.black))
        val catalog = Bank.catalog.copy(cards = Bank.catalog.cards + (visa.id to visa))
        review("Pay 250 ₽ Visa Gold OZON", rule("Pay {booked} {card} {merchant}"), Reason.UNKNOWN_NAME, catalog)
        val marked = complete("Pay 250 ₽ Visa Gold, OZON", rule("Pay {booked} {card}, {merchant}"), "250", catalog)
        assertEquals(visa.id, marked.proposal!!.primary.cardId)
        val chosen = rule("Pay {booked} Visa Gold {merchant}", values = expense.copy(card = visa.id))
        assertEquals("OZON", complete("Pay 250 ₽ Visa Gold OZON", chosen, "250", catalog).shop())
    }

    @Test
    fun aCardDirectlyBehindAShopOfSeveralWords() {
        val rule = rule("Покупка {booked} {merchant} {card}")
        val one = Bank.catalog.copy(cards = Bank.catalog.cards - Bank.subs)
        assertEquals("OZON", complete("Покупка 250 ₽ OZON *0007", rule, "250", one).shop())
        val text = "Покупка 250 ₽ COFFEE HOUSE *0007"
        review(text, rule, Reason.UNKNOWN_NAME, one)
        val chosen = rule("Покупка {booked} {merchant} *{any}", values = expense.copy(card = Bank.mir))
        assertEquals("COFFEE HOUSE", complete(text, chosen, "250").shop())
    }

    @Test
    fun aDescriptionThatTakesTheAmountOfAnotherField() {
        val title = Read(setOf(SourceField.TITLE), listOf(Bank.template("Покупка {booked}")))
        val event = Bank.event(fields = NotificationText(title = "Покупка 540 ₽", text = "540 ₽ в OZON"))
        fun reading(message: String) = Bank.evaluate(event, rule().copy(reads = listOf(title, Bank.read(message))))
        assertEquals(Outcome.REVIEW, reading("{description}").outcome)
        val named = reading("{any} в {description}")
        assertEquals("${named.openPoints}", Outcome.COMPLETE, named.outcome)
        assertEquals("OZON", named.proposal!!.description)
    }

    @Test
    fun anAccountNumberBesideACurrency() {
        val text = "Списание 250 ₽. Счёт *0007 RUB"
        review(text, rule("Списание {booked}"), Reason.SEVERAL_OPERATIONS)
        complete(text, rule("Списание {booked}. Счёт {any}"), "250")
    }

    @Test
    fun wordsBesideTheNumberWithAnAssumedCurrency() {
        val assumed = rule("Pay {booked}").copy(assumedCurrency = Bank.rub, currencyTokens = emptyMap())
        for (text in listOf("Pay 100, TOP SHOP", "Pay 100. ALL done", "Pay 100 · TOP SHOP")) {
            assertEquals(text, Outcome.REVIEW, run(assumed, text).outcome)
        }
        val shop = assumed.copy(reads = rule("Pay {booked}, {merchant}").reads)
        assertEquals("TOP SHOP", complete("Pay 100, TOP SHOP", shop, "100").shop())
    }

    @Test
    fun anExpandedTextThatGoesOnWithAnotherWord() {
        val event = Bank.event(
            fields = NotificationText(text = "Покупка 250 в OZON", bigText = "Покупка 250 с карты *1234 в OZON"),
        )
        fun reading(vararg wordings: String): Evaluation {
            val options = Bank.read(*wordings.map { Bank.template(it) }.toTypedArray())
            return Bank.evaluate(event, rule().copy(reads = listOf(options), assumedCurrency = Bank.rub))
        }
        assertEquals(Outcome.REVIEW, reading("Покупка {booked} в {merchant}").outcome)
        val both = reading("Покупка {booked} в {merchant}", "Покупка {booked} с {any} в {merchant}")
        assertEquals("${both.openPoints}", Outcome.COMPLETE, both.outcome)
        assertEquals("OZON", both.shop())
    }

    @Test
    fun theLeadingWordAgainBeforeANumber() {
        review("Bought for 100 ₽, gift for 2", rule("for {booked}"), Reason.SEVERAL_OPERATIONS)
        complete("Bought for 100 ₽, gift for 2", rule("Bought for {booked}, gift"), "100")
    }

    @Test
    fun minorUnits() {
        review("Pay 1 000 руб 00 коп", rule("Pay {booked}").copy(currencyTokens = mapOf("руб" to Bank.rub)), Reason.PARTIAL_NUMBER)
    }

    @Test
    fun aCurrencyWordOfSeveralCountries() {
        val cad = CurrencyId("21000000-0000-0000-0000-000000000005")
        val catalog = withAccount(cad).let {
            it.copy(currencies = it.currencies + (cad to Currency(cad, "CAD", "Canadian dollar", precision = 2)))
        }
        val assumed = rule("Amount in {any}: {booked}", values = Values(TransactionType.EXPENSE, account = extra))
            .copy(assumedCurrency = cad, currencyTokens = emptyMap())
        val text = "Amount in dollars: 100"
        assertEquals(Outcome.REVIEW, run(assumed, text, catalog).outcome)
        val own = complete(text, assumed.copy(currencyTokens = mapOf("dollars" to cad)), "100", catalog)
        assertEquals(cad, own.proposal!!.primary.money.currencyId)
        for ((code, word) in listOf("TRY" to "лирах", "AED" to "дирхамах")) {
            val called = catalog.copy(currencies = catalog.currencies + (cad to Currency(cad, code, code, precision = 2)))
            complete("Amount in $word: 100", assumed, "100", called)
            assertEquals(word, Outcome.REVIEW, run(assumed, "Amount in $word: 100", catalog).outcome)
        }
    }

    @Test
    fun onlyIfBookedInWithoutABookedAmount() {
        val only = rule().copy(reads = listOf(Bank.read(Bank.template("Pay {original}", onlyBookedIn = Bank.rub))))
        val result = run(only, "Pay 100 ₽")
        assertEquals(Outcome.REVIEW, result.outcome)
        assertNull(result.proposal!!.original.amount)
    }

    // Regular expressions.

    @Test
    fun regularExpressions() {
        val regex = regexRule("""\p{L}+ (?P<booked>[0-9 ,]+ ₽) в (?P<merchant>.+)""")
        val result = complete("Оплата 1\u00a0200 ₽ в ПЕКАРНЯ", regex, "1200")
        assertEquals("ПЕКАРНЯ", result.shop())
        // \w knows ASCII only, \p{L} every letter.
        assertEquals(Outcome.UNMATCHED, run(regex.copy(all = listOf(matching("""^\w+ 1"""))), "Оплата 1 200 ₽ в X").outcome)
        complete("Info\nPay 100 ₽", regex.copy(all = listOf(matching("(?m)^Pay")), reads = rule("Pay {booked}").reads), "100")
        val anchored = rule("Pay {booked}").copy(all = listOf(matching("^Pay")))
        assertEquals(Outcome.UNMATCHED, run(anchored, "Info\nPay 100 ₽").outcome)
        fun shopBy(letters: String, text: String) =
            complete(text, regexRule("""Pay (?P<booked>\d+ ₽) at (?P<merchant>$letters+)"""), "100").shop()
        val lines = "Pay 100 ₽ at Coffee House\nThank you"
        assertEquals("Coffee House\nThank you", shopBy("""[\p{L}\s]""", lines))
        assertEquals("Coffee House", shopBy("""[\p{L} ]""", lines))
        assertEquals("Caf", shopBy("""\w""", "Pay 100 ₽ at Café"))
        for (unsupported in listOf("(?=a)", "(?<=a)", """(a)\1""", "a++", "a{1001}")) {
            assertTrue(unsupported, SafePattern.compile(unsupported, true) is SafePattern.Compiled.Refused)
        }
    }

    private fun matching(regex: String) = Condition(Bank.BODY, ConditionTest.PATTERN, listOf(regex))

    // Broken, unreadable and switched-off rules.

    @Test
    fun brokenUnreadableAndSwitchedOffRules() {
        val off = rule("Pay {booked}").copy(enabled = false)
        assertEquals(Outcome.UNMATCHED, run(off, "Pay 100 ₽").outcome)

        val gone = Bank.catalog.without(accounts = listOf(Bank.black))
        review("Pay 100 ₽", rule("Pay {booked}"), Reason.BROKEN_REFERENCE, gone)

        val unreadable = evaluate(
            Bank.event("Pay 100 ₽"), CompiledRules.of(listOf(rule("Pay {booked}")), listOf(Bank.id)),
            Bank.catalog, true, LookupState.NotConfigured,
        )
        assertEquals(ErrorReason.UNREADABLE_RULE, unreadable.error)
    }

    // A second amount under anything, and the emoji mark before an amount.

    @Test
    fun aBalanceUnderTheAnythingThatTakesTheAmount() {
        val text = "Покупка: 250 ₽. Баланс 5 000 ₽\nSHOP"
        review(text, rule("Покупка: {booked}", "{any}\n{merchant}"), Reason.ADDITIONAL_AMOUNT)
        complete(text, rule("Покупка: {booked}", "Баланс {any}\n{merchant}"), "250")
    }

    @Test
    fun whatTheAnythingDoesNotTakeForMoney() {
        val rule = rule("Покупка: {booked}", "{any}\n{merchant}")
        for (fee in listOf("fee 30 коп.", "30 (₽)", "30 zł")) complete("Покупка: 250 ₽, $fee\nSHOP", rule, "250")
        for (shop in listOf("SHOP 24 TOP", "BAR 5 ALL")) {
            review("Покупка: 250 ₽ $shop\nSHOP", rule, Reason.ADDITIONAL_AMOUNT)
        }
    }

    @Test
    fun aMaskedCardWithACurrencyUnderTheAnything() {
        val rule = rule("Покупка: {booked}", "{any}\n{merchant}")
        review("Покупка: 250 ₽, карта *1234 RUB\nSHOP", rule, Reason.ADDITIONAL_AMOUNT)
    }

    @Test
    fun anEmojiMarkBeforeOtherSignsAndATime() {
        val rule = rule("{booked} {any}")
        for (sign in listOf("=", "(")) complete("12\uFE0F${sign}34 ₽", rule, "34")
        review("250 ₽\uFE0F 14:05", rule, Reason.MALFORMED_NUMBER)
    }

    @Test
    fun anAnythingOverAnotherFieldThanTheOneRead() {
        val rule = rule("Pay {booked}").let { rule ->
            val title = Read(setOf(SourceField.TITLE), listOf(Bank.template("Pay {booked}")))
            rule.copy(reads = listOf(title, Bank.read("{any}")))
        }
        val event = Bank.event(fields = NotificationText(title = "Pay 250 ₽", text = "250 ₽, fee 30 ₽"))
        val result = Bank.evaluate(event, rule)
        assertEquals("${result.openPoints}", Outcome.COMPLETE, result.outcome)
        same("250", result.proposal!!.primary.money.amount)
    }

    @Test
    fun aDigitWithAnEmojiMarkBeforeTheAmount() {
        review("Pay 12\uFE0F:34 ₽ at Cafe", rule("{booked} at {merchant}"), Reason.MALFORMED_NUMBER)
        review("Room 1\uFE0F, 250 ₽", rule("Room 1\uFE0F, {booked}"), Reason.MALFORMED_NUMBER)
    }
}

private fun FinanceCatalog.without(cards: List<CardId> = emptyList(), accounts: List<AccountId> = emptyList()) =
    copy(cards = this.cards - cards.toSet(), accounts = this.accounts - accounts.toSet())
