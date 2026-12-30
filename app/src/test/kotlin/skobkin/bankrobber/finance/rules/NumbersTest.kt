package skobkin.bankrobber.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Card
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.NotificationText
import java.math.BigDecimal

private fun Evaluation.assertBooked(amount: String, currency: CurrencyId = Bank.rub) {
    assertEquals("$openPoints", Outcome.COMPLETE, outcome)
    assertEquals(0, BigDecimal(amount).compareTo(proposal!!.primary.money.amount))
    assertEquals(currency, proposal.primary.money.currencyId)
}

private fun Evaluation.assertOpen(reason: Reason, value: Value = Value.BOOKED) {
    assertEquals("$openPoints", Outcome.REVIEW, outcome)
    assertTrue("$openPoints", openPoints.any { it.reason == reason && it.value == value })
}

private fun Evaluation.assertNoAmount(reason: Reason) {
    assertOpen(reason)
    assertNull(proposal!!.primary.money.amount)
}

/** The row "Numbers" of the test plan and what the money section of it says. */
class NumbersTest {
    private val dollars = mapOf("₽" to Bank.rub, "$" to Bank.usd)

    private fun rule(template: String, format: NumberFormat = NumberFormat.ASK, assumed: CurrencyId? = null) =
        Bank.rule(template).copy(numbers = format, assumedCurrency = assumed, currencyTokens = dollars)

    private fun read(text: String, template: String, format: NumberFormat = NumberFormat.ASK) =
        Bank.evaluate(text, rule(template, format))

    @Test
    fun `a dot decimal rule refuses a comma that groups nothing`() {
        read("Pay 12,34 ₽", "Pay {booked}", NumberFormat.DOT_DECIMAL).assertNoAmount(Reason.INVALID_NUMBER)
    }

    @Test
    fun `a dot decimal rule refuses groups that are not of three`() {
        read("Pay 1,23.4 ₽", "Pay {booked}", NumberFormat.DOT_DECIMAL).assertNoAmount(Reason.INVALID_NUMBER)
    }

    @Test
    fun `a separator before three digits asks`() {
        val result = read("Pay 1,234 ₽", "Pay {booked}")
        result.assertNoAmount(Reason.AMBIGUOUS_NUMBER)
        val amounts = result.openPoints.first { it.reason == Reason.AMBIGUOUS_NUMBER }.candidates
        assertEquals(
            listOf("1.234", "1234").map { Candidate.Amount(BigDecimal(it), Bank.rub) },
            amounts,
        )
    }

    @Test
    fun `the format of a rule says what the separator means`() {
        read("Pay 1,234 ₽", "Pay {booked}", NumberFormat.DOT_DECIMAL).assertBooked("1234")
        read("Pay 1,234 ₽", "Pay {booked}", NumberFormat.COMMA_DECIMAL).assertBooked("1.234")
        read("Pay 1,234.56 ₽", "Pay {booked}", NumberFormat.DOT_DECIMAL).assertBooked("1234.56")
        read("Pay 1.234,56 ₽", "Pay {booked}", NumberFormat.COMMA_DECIMAL).assertBooked("1234.56")
    }

    @Test
    fun `a time before an amount fails behind any`() {
        read("12:30 100 ₽", "{any} {booked}").assertNoAmount(Reason.PARTIAL_NUMBER)
    }

    @Test
    fun `a time placeholder takes its own digits`() {
        read("12:30 100 ₽", "{time} {booked}").assertBooked("100")
        read("12:30:15 100 ₽", "{time} {booked}").assertBooked("100")
    }

    @Test
    fun `a date before an amount fails behind any`() {
        read("22.12.26 250 ₽", "{any} {booked}").assertNoAmount(Reason.PARTIAL_NUMBER)
    }

    @Test
    fun `a date placeholder takes its own digits`() {
        read("22.12.26 250 ₽", "{date} {booked}").assertBooked("250")
        read("22.12.2026 250 ₽", "{date} {booked}").assertBooked("250")
        read("22/12 250 ₽", "{date} {booked}").assertBooked("250")
    }

    @Test
    fun `digits right after a date leave the template unfit`() {
        val result = read("22.12.202 ₽", "{date}{booked}")
        assertEquals(Outcome.REVIEW, result.outcome)
        assertNull(result.proposal!!.primary.money.amount)
    }

    @Test
    fun `the longer of two account names before an amount is found`() {
        val rule = rule("на {toAccount} {received}").copy(values = Values(TransactionType.TRANSFER))
        val result = Bank.evaluate("на Black Card 10 000 RUB", rule)
        assertEquals(0, BigDecimal("10000").compareTo(result.proposal!!.destination.money.amount))
        assertEquals(Bank.blackCard, result.proposal.destination.accountId)
    }

    @Test
    fun `a name in capitals before an amount is not taken for a currency`() {
        val id = CardId("41000000-0000-0000-0000-000000000008")
        val card = Card(id, Bank.id, "Black VISA", accountIds = setOf(Bank.black))
        val catalog = Bank.catalog.copy(cards = Bank.catalog.cards + (id to card))
        val result = Bank.evaluate("Card Black VISA 100 ₽", rule("Card {card} {booked}"), catalog = catalog)
        result.assertBooked("100")
        assertEquals(id, result.proposal!!.primary.cardId)
    }

    @Test
    fun `an unknown longer name leaves the amount open`() {
        val result = Bank.evaluate(
            "Into Black Cash 10 000 RUB",
            rule("Into {account} {booked}").copy(values = Values(TransactionType.INCOME)),
        )
        result.assertNoAmount(Reason.AMBIGUOUS_NAME_END)
        result.assertOpen(Reason.UNKNOWN_NAME, Value.ACCOUNT)
    }

    @Test
    fun `a mask of two cards is a known name before an amount`() {
        val result = read("Карта *0007 250 ₽", "Карта {card} {booked}")
        result.assertOpen(Reason.AMBIGUOUS_NAME, Value.CARD)
        assertEquals(0, BigDecimal("250").compareTo(result.proposal!!.primary.money.amount))
        assertNull(result.proposal.primary.cardId)
    }

    @Test
    fun `two names that both leave a valid amount are not told apart`() {
        val second = AccountId("31000000-0000-0000-0000-000000000009")
        val catalog = with(Account(second, Bank.id, "Black 2", Bank.rub)) {
            Bank.catalog.copy(accounts = Bank.catalog.accounts + (second to this))
        }
        val result = Bank.evaluate(
            "Pay Black 2 250 ₽",
            rule("Pay {account} {booked}").copy(values = Values(TransactionType.EXPENSE)),
            catalog = catalog,
        )
        result.assertNoAmount(Reason.AMBIGUOUS_NAME_END)
        result.assertOpen(Reason.AMBIGUOUS_NAME_END, Value.ACCOUNT)
        assertNull(result.proposal!!.primary.accountId)
    }

    @Test
    fun `digits that may belong to an unknown card leave the amount open`() {
        read("Карта Black 2 250 ₽", "Карта {card} {booked}").assertNoAmount(Reason.AMBIGUOUS_NAME_END)
    }

    @Test
    fun `digits of an unknown name beside the amount leave it open`() {
        for (text in listOf("Карта 1 250 ₽", "Карта 25 250 ₽", "Карта 17 999,90 ₽", "Карта 3 050 ₽")) {
            read(text, "Карта {card} {booked}").assertNoAmount(Reason.AMBIGUOUS_NAME_END)
        }
        read("Счёт 1 250 ₽", "Счёт {account} {booked}").assertNoAmount(Reason.AMBIGUOUS_NAME_END)
        read("Pay RUB 1 250", "Pay {booked} {card}").assertNoAmount(Reason.AMBIGUOUS_NAME_END)
        read("Pay RUB 1 250 OZON", "Pay {booked} {card} {merchant}").assertNoAmount(Reason.AMBIGUOUS_NAME_END)
    }

    @Test
    fun `digits of an unknown name with the currency behind them leave the amount open`() {
        for (text in listOf("Карта Visa 1234 RUB 250.00", "Карта Black 2 RUB 250.00")) {
            read(text, "Карта {card} {booked}").assertNoAmount(Reason.AMBIGUOUS_NAME_END)
        }
        // A mask ends the name, also one with a space.
        for (mask in listOf("*0008", "** 0008", "•• 0008", "Visa *0008")) {
            val result = read("Карта $mask RUB 250.00", "Карта {card} {booked}")
            result.assertOpen(Reason.UNKNOWN_NAME, Value.CARD)
            assertEquals(mask, 0, BigDecimal("250").compareTo(result.proposal!!.primary.money.amount))
        }
        // Another amount can stand inside a name that is not known, but not inside a known one.
        read("SHOP 1234 RUB 540.50 Visa", "{merchant} {booked} {card}").assertNoAmount(Reason.AMBIGUOUS_NAME_END)
        val id = CardId("41000000-0000-0000-0000-000000000009")
        val card = Card(id, Bank.id, "1234", accountIds = setOf(Bank.black))
        val catalog = Bank.catalog.copy(cards = Bank.catalog.cards + (id to card))
        Bank.evaluate("SHOP 250 ₽ 1234 05.12.2026", rule("{merchant} {booked} {card} {date}"), catalog = catalog)
            .assertBooked("250")
    }

    @Test
    fun `a name between two amounts can end at two places`() {
        val id = CardId("41000000-0000-0000-0000-000000000009")
        val card = Card(id, Bank.id, "MIR 2", accountIds = setOf(Bank.black))
        val catalog = Bank.catalog.copy(cards = Bank.catalog.cards + (id to card))
        for (original in listOf("AMD 500", "500 AMD")) {
            Bank.evaluate("Pay $original MIR 2 500 ₽", rule("Pay {original} {card} {booked}"), catalog = catalog)
                .assertNoAmount(Reason.AMBIGUOUS_NAME_END)
        }
    }

    @Test
    fun `spaces at the end of a line are no name`() {
        for (sum in listOf("RUB 540", "540 RUB")) {
            for (end in listOf("", " ", "  ", "  \nThanks")) {
                val result = read("Pay $sum flex$end", "Pay {booked} {card}")
                result.assertBooked("540")
                assertEquals("$sum$end", Bank.flex, result.proposal!!.primary.cardId)
            }
        }
    }

    @Test
    fun `digits that cannot begin the amount are those of the unknown name`() {
        for (name in listOf("*0008", "0008", "1234", "Visa", "Visa1")) {
            val result = read("Карта $name 250 ₽", "Карта {card} {booked}")
            result.assertOpen(Reason.UNKNOWN_NAME, Value.CARD)
            assertEquals(name, 0, BigDecimal("250").compareTo(result.proposal!!.primary.money.amount))
        }
    }

    @Test
    fun `digits of a known name leave the amount open if the rest is none`() {
        val id = CardId("41000000-0000-0000-0000-000000000009")
        val card = Card(id, Bank.id, "Numbered", listOf("24"), accountIds = setOf(Bank.black))
        val catalog = Bank.catalog.copy(cards = Bank.catalog.cards + (id to card))
        val rule = rule("Card {card} {booked}")
        Bank.evaluate("Card 24 250 ₽", rule, catalog = catalog).assertBooked("250")
        Bank.evaluate("Card 24 050 ₽", rule, catalog = catalog).assertNoAmount(Reason.AMBIGUOUS_NAME_END)
    }

    @Test
    fun `digits of a known card name are not taken for the amount`() {
        val id = CardId("41000000-0000-0000-0000-000000000009")
        val card = Card(id, Bank.id, "Black 2", accountIds = setOf(Bank.black))
        val catalog = Bank.catalog.copy(cards = Bank.catalog.cards + (id to card))
        val result = Bank.evaluate("Card Black 2 250 ₽", rule("Card {card} {booked}"), catalog = catalog)
        result.assertBooked("250")
        assertEquals(id, result.proposal!!.primary.cardId)
    }

    @Test
    fun `an unknown word behind a number is its currency and not the merchant`() {
        val withoutDollar = Bank.catalog.copy(currencies = Bank.catalog.currencies - Bank.usd)
        val rule = rule("Оплата {booked} {merchant}", assumed = Bank.rub).copy(currencyTokens = mapOf("₽" to Bank.rub))
        val result = Bank.evaluate("Оплата 250 USD MARKET", rule, catalog = withoutDollar)
        result.assertNoAmount(Reason.UNKNOWN_CURRENCY)
        assertEquals("MARKET", result.proposal!!.merchant)
    }

    @Test
    fun `an unknown code in front never takes the assumed currency`() {
        val rule = rule("{any} {booked}", assumed = Bank.rub)
        Bank.evaluate("Pay EUR 250", rule).assertNoAmount(Reason.UNKNOWN_CURRENCY)
        Bank.evaluate("Pay usd 250", rule).assertNoAmount(Reason.UNKNOWN_CURRENCY)
        Bank.evaluate("Pay XQZ 250", rule("Pay {booked}", assumed = Bank.rub))
            .assertNoAmount(Reason.UNKNOWN_CURRENCY)
    }

    @Test
    fun `a capital word before an amount that the template does not name is no currency`() {
        read("TOTAL 250 ₽", "{booked}").assertBooked("250")
        read("SHOP ABC 250 ₽", "{merchant} {booked}").also {
            it.assertBooked("250")
            assertEquals("SHOP ABC", it.proposal!!.merchant)
        }
    }

    @Test
    fun `digits of a shop name before an amount leave the amount open`() {
        read("SHOP 24 250 ₽", "{merchant} {booked}").also {
            it.assertNoAmount(Reason.AMBIGUOUS_NAME_END)
            assertEquals("SHOP", it.proposal!!.merchant)
        }
    }

    @Test
    fun `digits of a year before an amount fail`() {
        read("SHOP 2024 250 ₽", "{merchant} {booked}").assertNoAmount(Reason.INVALID_NUMBER)
    }

    @Test
    fun `a currency sign in front of an amount is read`() {
        read("$ 140 at SHOP", "{booked} at {merchant}").also {
            it.assertOpen(Reason.ACCOUNT_IN_OTHER_CURRENCY, Value.ACCOUNT)
            assertEquals(Bank.usd, it.proposal!!.primary.money.currencyId)
        }
        read("$ 140 at SHOP", "{booked}").also {
            assertEquals(0, BigDecimal("140").compareTo(it.proposal!!.primary.money.amount))
        }
    }

    @Test
    fun `a known currency on both sides fails`() {
        read("Pay $ 100 RUB", "Pay {booked}").assertNoAmount(Reason.TWO_CURRENCIES)
        read("Pay RUB 100 ₽", "Pay {booked}").assertNoAmount(Reason.TWO_CURRENCIES)
    }

    @Test
    fun `a second currency on the other side of the amount or in front of the first fails`() {
        for (text in listOf("Pay $ 100 CAD", "Pay $100 CAD.", "Pay $100 AMD", "Pay CAD $100", "Pay AMD $ 100")) {
            read(text, "{booked}").assertNoAmount(Reason.TWO_CURRENCIES)
        }
        read("Pay ₽100 CAD", "Pay {booked}").assertNoAmount(Reason.TWO_CURRENCIES)
        for (text in listOf("Pay RUB ₽100", "Pay ₽100", "Bank ₽100")) {
            val result = read(text, "{booked}")
            assertEquals("$text ${result.openPoints}", Outcome.COMPLETE, result.outcome)
        }
        for (text in listOf("BAR TOP ₽100", "BAR ₽100")) {
            val result = read(text, "{merchant} {booked}")
            assertEquals("$text ${result.openPoints}", Outcome.COMPLETE, result.outcome)
            assertEquals(text.substringBefore(" ₽"), result.proposal!!.merchant)
        }
    }

    @Test
    fun `two amounts side by side have a currency each`() {
        for ((text, template) in listOf(
            "Pay 10 USD 900 RUB" to "Pay {original} {booked}",
            "Pay 10 $ 900 ₽" to "Pay {original} {booked}",
            "Pay 10.50 USD 900.00 RUB. Balance 5 ₽" to "Pay {original} {booked}. Balance {any}",
            "Pay 900 ₽ 10 $" to "Pay {booked} {original}",
            "Pay USD 10.00 RUB 900.00" to "Pay {original} {booked}",
            "Pay USD10 RUB900" to "Pay {original} {booked}",
            "Pay 10 USD 900 RUB 22.12.26" to "Pay {original} {booked} {date}",
            "Pay 10 USD 900 RUB 7-Eleven" to "Pay {original} {booked} {merchant}",
            "SHOP\n10 USD 900 RUB" to "{merchant}\n{original} {booked}",
            "SHOP: USD 10 RUB 900" to "{merchant}: {original} {booked}",
        )) {
            val result = read(text, template)
            result.assertBooked("900")
            assertEquals(text, Bank.usd, result.proposal!!.original.currencyId)
            assertEquals(text, 0, BigDecimal(if ("10.50" in text) "10.5" else "10").compareTo(result.proposal.original.amount))
        }
    }

    @Test
    fun `two amounts of one text are found again in another one`() {
        fun outcome(short: String, long: String, template: String) = Bank.evaluate(
            Bank.event(fields = NotificationText(title = "t", text = short, bigText = long)), rule(template),
        )
        for (short in listOf("Pay 10 $ 900 ₽", "Pay 10 $, 900 ₽", "Pay 10 USD 900 RUB", "Pay 10 $. 900 ₽", "Pay $10 ₽900")) {
            outcome(short, "Pay 10 $\n900 ₽", "Pay {original}\n{booked}").assertBooked("900")
        }
        for (short in listOf("Pay 10 $ 800 ₽ SHOP", "Pay 10 $ 900 $ SHOP", "Pay 10 $ 900 CAD SHOP", "Pay $10 $900 SHOP")) {
            outcome(short, "Pay 10 $ 900 ₽\nSHOP", "Pay {original} {booked}\n{merchant}")
                .assertNoAmount(Reason.SEVERAL_OPERATIONS)
        }
    }

    @Test
    fun `a currency between two amounts can be that of the last three digits of the first`() {
        read("Pay USD 10 900 RUB 5", "Pay {original} {booked}").assertNoAmount(Reason.MALFORMED_NUMBER)
        read("Pay USD 1 200.00 RUB 90 000.00", "Pay {original} {booked}").assertBooked("90000")
    }

    @Test
    fun `the currency of an amount is not that of another one beside it`() {
        for (assumed in listOf(null, Bank.rub)) {
            val bare = Bank.evaluate("Pay 10 USD 900", rule("Pay {original} {booked}", assumed = assumed))
            bare.assertNoAmount(Reason.NO_CURRENCY)
        }
        // Which of the numbers belong together is open here.
        for (text in listOf("Pay 10 USD 900 RUB 5", "Pay $10 900 ₽", "Pay 10 USD 900 RUB 5 USD")) {
            assertEquals(text, Outcome.REVIEW, read(text, "Pay {original} {booked}").outcome)
        }
        for (text in listOf("SHOP 24 USD 10 900 RUB", "SHOP 24 USD 10 RUB 900", "SHOP 24 10 USD 900 RUB")) {
            assertEquals(text, Outcome.REVIEW, read(text, "{merchant} {original} {booked}").outcome)
        }
    }

    @Test
    fun `of two amounts side by side that can share digits or a currency both are open`() {
        for ((text, template) in listOf(
            "Pay $10 900.00 ₽ 24 часа" to "Pay {original} {booked} {merchant}",
            "Pay $0.99 5 RUB 24 часа" to "Pay {original} {booked} {merchant}",
            "Pay KFC 24 USD 12.50 100 500₽" to "Pay {merchant} {original} {booked}",
        )) {
            val result = read(text, template)
            assertEquals("$text ${result.openPoints}", Outcome.REVIEW, result.outcome)
            assertNull(text, result.proposal!!.primary.money.amount)
            assertNull(text, result.proposal.original.amount)
        }
        val apart = read("Pay $10.50 ₽900.00 OZON", "Pay {original} {booked} {merchant}")
        apart.assertBooked("900")
        assertEquals(0, BigDecimal("10.5").compareTo(apart.proposal!!.original.amount))
    }

    @Test
    fun `a currency at the end of a sentence is not that of the next amount`() {
        for (sum in listOf("5000 RUB", "5000 ₽")) {
            read("Topped up, account RUB. $sum", "Topped up, account RUB. {booked}").assertBooked("5000")
        }
        read("Purchase 10 USD. 900 RUB", "Purchase {any}. {booked}").assertBooked("900")
        val both = read("Purchase 10 USD. 900 RUB", "Purchase {original}. {booked}")
        both.assertBooked("900")
        assertEquals(Bank.usd, both.proposal!!.original.currencyId)
        for (assumed in listOf(null, Bank.rub)) {
            Bank.evaluate("Purchase 10 USD. 900", rule("Purchase {any}. {booked}", assumed = assumed))
                .assertNoAmount(Reason.NO_CURRENCY)
        }
    }

    @Test
    fun `a date before the currency of an amount is not the amount`() {
        read("22.12 RUB 250.00 OZON", "{booked} {merchant}").assertNoAmount(Reason.MALFORMED_NUMBER)
        val dated = read("22.12 RUB 250.00 OZON", "{date} {booked} {merchant}")
        dated.assertBooked("250")
        assertEquals("OZON", dated.proposal!!.merchant)
        read("22.12 RUB OZON", "{booked} {merchant}").assertBooked("22.12")
    }

    @Test
    fun `digits that the wording writes belong to the number too`() {
        read("Pay 1 250 ₽", "Pay 1 {booked} ₽").assertNoAmount(Reason.PARTIAL_NUMBER)
        read("Pay 250.50 RUB", "Pay {booked}.50 RUB").assertNoAmount(Reason.PARTIAL_NUMBER)
        read("Card *0007 100 ₽", "Card *0007 {booked}").assertBooked("100")
        read("At 14:05 100 ₽", "At 14:05 {booked}").assertBooked("100")
        // It says the same.
        Bank.evaluate("Pay 250.00", rule("Pay {booked}.00", assumed = Bank.rub)).assertBooked("250")
    }

    @Test
    fun `a middle dot parts an amount from a date with a year or a time`() {
        for (behind in listOf("22.12.2026 14:05", "22.12.2026", "14:05")) {
            val result = read("OZON · RUB 1500 · $behind", "{merchant} · {booked}")
            result.assertBooked("1500")
            assertEquals("OZON", result.proposal!!.merchant)
        }
        val timed = Bank.regex("[0-9:]+ · (?P<booked>[0-9]+ ₽) · (?P<merchant>.+)")
        val before = Bank.evaluate("14:05 · 1500 ₽ · OZON", Bank.rule().copy(reads = listOf(Bank.read(timed))))
        before.assertBooked("1500")
        assertEquals("OZON", before.proposal!!.merchant)
        // Without one it can group thousands.
        for (text in listOf("Pay 2 · 1500", "Pay 1500 · 22.12")) {
            Bank.evaluate(text, rule("Pay {booked}", assumed = Bank.rub)).assertNoAmount(Reason.PARTIAL_NUMBER)
        }
    }

    @Test
    fun `a date with a year or a time behind two amounts leaves each its currency`() {
        for (behind in listOf("22.12.2026", "14:05", "22.12.2026 14:05")) {
            val result = read("Pay 10 USD 900 RUB $behind", "Pay {original} {booked}")
            result.assertBooked("900")
            assertEquals(behind, Bank.usd, result.proposal!!.original.currencyId)
        }
        for (behind in listOf("5.10", "2026")) {
            read("Pay 10 USD 900 RUB $behind", "Pay {original} {booked}").assertNoAmount(Reason.TWO_CURRENCIES)
        }
    }

    @Test
    fun `a code at the start of a shop is no second currency behind a full stop`() {
        for (amount in listOf("540 RUB", "540 ₽")) {
            val result = read("Pay $amount. TOP SHOP", "Pay {booked}. {merchant}")
            result.assertBooked("540")
            assertEquals("TOP SHOP", result.proposal!!.merchant)
        }
        read("Pay $100 CAD. SHOP", "Pay {booked}. {merchant}").assertNoAmount(Reason.TWO_CURRENCIES)
    }

    @Test
    fun `the digit of a sign is none of the amount`() {
        fun read(text: String, template: String, sign: String) = Bank.evaluate(
            text, Bank.rule(template).copy(currencyTokens = mapOf("₽" to Bank.rub, sign to Bank.rub)),
        )
        for (text in listOf("Pay X5 100", "Pay 100 X5", "Pay X5  100")) read(text, "Pay {booked}", "X5").assertBooked("100")
        read("Pay (X5 100)", "Pay ({booked})", "X5").assertBooked("100")
        read("Pay X5 100 000", "Pay {booked}", "X5").assertBooked("100000")
        for (sum in listOf("1INCH 100", "100 1INCH")) read("Pay $sum", "Pay {booked}", "1INCH").assertBooked("100")
        read("Pay 100 ₽, fee X5 30", "Pay {booked}", "X5").assertNoAmount(Reason.SEVERAL_OPERATIONS)
        read("Pay X5100", "Pay {booked}", "X5").assertNoAmount(Reason.UNKNOWN_CURRENCY)
        val regex = Bank.rule().copy(
            reads = listOf(Bank.read(Bank.regex("Pay X5 (?P<booked>[0-9]+)"))), currencyTokens = mapOf("X5" to Bank.rub),
        )
        Bank.evaluate("Pay X5 100", regex).assertBooked("100")
    }

    @Test
    fun `a percentage is no amount in the assumed currency`() {
        for (text in listOf("Pay 5%", "Pay 5 %", "Pay 5  % back", "Pay 5 ‰")) {
            val rule = Bank.rule("Pay {booked}").copy(assumedCurrency = Bank.rub)
            Bank.evaluate(text, rule).assertNoAmount(Reason.MALFORMED_NUMBER)
        }
    }

    @Test
    fun `an amount is never cut from a longer number`() {
        read("Pay 1 23,40 ₽", "Pay {booked}").assertNoAmount(Reason.INVALID_NUMBER)
        read("Pay 1'234 ₽", "{any} {booked}").assertNoAmount(Reason.INVALID_NUMBER)
        Bank.evaluate("Pay 1 200,00 ₽", Bank.rule().copy(reads = listOf(Bank.read(Bank.regex("(?P<booked>200,00)")))))
            .assertNoAmount(Reason.PARTIAL_NUMBER)
        Bank.evaluate("Pay 250 ₽", Bank.rule().copy(reads = listOf(Bank.read(Bank.regex("(?P<booked>25)")))))
            .assertNoAmount(Reason.PARTIAL_NUMBER)
        // A digit of two characters.
        read("\uD835\uDFCF 250 ₽", "{booked}").assertNoAmount(Reason.PARTIAL_NUMBER)
    }

    @Test
    fun `a number with anything attached fails`() {
        for (text in listOf("Pay 1** ₽", "Pay 250- ₽", "Pay 250% ₽", "Pay 250 ₽-", "Pay ,50 ₽", "Pay №250 ₽")) {
            val result = read(text, "{any} {booked}")
            assertEquals("$text ${result.openPoints}", Outcome.REVIEW, result.outcome)
            assertNull(text, result.proposal!!.primary.money.amount)
        }
    }

    @Test
    fun `a shortened amount fails`() {
        read("Pay 250…", "Pay {booked}").assertNoAmount(Reason.TRUNCATED_NUMBER)
        read("Pay 250 ₽...", "Pay {booked}").assertNoAmount(Reason.TRUNCATED_NUMBER)
    }

    @Test
    fun `a sign fails unless the rule gives it a meaning`() {
        read("Pay -250 ₽", "Pay {booked}").assertNoAmount(Reason.SIGN)
        read("Pay +250 ₽", "Pay {booked}").assertNoAmount(Reason.SIGN)
        read("Pay − $5", "Pay {booked}").assertNoAmount(Reason.SIGN)
        read("Pay \u2796250 ₽", "Pay {booked}").assertNoAmount(Reason.SIGN)
        read("Pay \u2795 250 ₽", "Pay {booked}").assertNoAmount(Reason.SIGN)
        read("\u2796\uFE0F250 ₽", "{booked}").assertNoAmount(Reason.SIGN)
        val signed = rule("Pay {booked}").copy(signGivesType = true, values = Values(account = Bank.black))
        Bank.evaluate("Pay -250 ₽", signed).also {
            it.assertBooked("250")
            assertEquals(TransactionType.EXPENSE, it.proposal!!.type)
            assertEquals(OriginKind.SIGN, it.origins.getValue(Value.TYPE).single().kind)
        }
        for (plus in listOf("+", "\u2795")) {
            Bank.evaluate("Pay ${plus}250 ₽", signed).also { assertEquals(TransactionType.INCOME, it.proposal!!.type) }
        }
        Bank.evaluate("Pay +250 ₽", signed.copy(values = Values(TransactionType.EXPENSE, account = Bank.black)))
            .assertOpen(Reason.CONFLICT, Value.TYPE)
    }

    @Test
    fun `a dash between words and the amount does not decide the type`() {
        val signed = rule("{any} {booked}").copy(signGivesType = true, values = Values(account = Bank.black))
        for (text in listOf("Salary - 250 ₽", "Salary \u2013 250 ₽", "Salary \u2014 250 ₽", "Salary \u2014 ₽250")) {
            Bank.evaluate(text, signed).also {
                it.assertNoAmount(Reason.SIGN)
                assertNull(text, it.proposal!!.type)
            }
        }
        for (text in listOf("Pay -250 ₽", "Pay \u2013250 ₽", "Pay \u2212 250 ₽")) {
            Bank.evaluate(text, signed).also {
                it.assertBooked("250")
                assertEquals(text, TransactionType.EXPENSE, it.proposal!!.type)
            }
        }
        val alone = Bank.evaluate("- 250 ₽", signed.copy(reads = listOf(Bank.read("{booked}"))))
        alone.assertBooked("250")
        assertEquals(TransactionType.EXPENSE, alone.proposal!!.type)
    }

    @Test
    fun `a dash that the template writes is no sign`() {
        read("SHOP - 250 ₽", "{merchant} - {booked}").assertBooked("250")
    }

    @Test
    fun `zero is no amount`() {
        read("Pay 0,00 ₽", "Pay {booked}").assertNoAmount(Reason.INVALID_NUMBER)
    }

    @Test
    fun `forty integer and thirty fraction digits are kept, one more is refused`() {
        val largest = "9".repeat(40) + "." + "9".repeat(30)
        read("Pay $largest ₽", "Pay {booked}").assertBooked(largest)
        read("Pay 1$largest ₽", "Pay {booked}").assertNoAmount(Reason.INVALID_NUMBER)
        read("Pay ${largest}9 ₽", "Pay {booked}").assertNoAmount(Reason.INVALID_NUMBER)
    }

    @Test
    fun `no-break and narrow spaces group thousands`() {
        read("Pay 10\u00a0000,5\u202f₽", "Pay {booked}").assertBooked("10000.5")
    }

    @Test
    fun `look-alikes of the rouble sign are not the sign`() {
        // Cyrillic Er and Latin P.
        for (letter in listOf("\u0420", "P")) {
            val result = read("Pay 250 $letter", "Pay {booked}")
            result.assertNoAmount(Reason.UNKNOWN_CURRENCY)
            assertEquals(listOf(letter), result.openPoints.first().raw)
        }
        val configured = rule("Pay {booked}").copy(currencyTokens = mapOf("\u0440." to Bank.rub))
        Bank.evaluate("Pay 250 \u0440.", configured).assertBooked("250")
    }
}
