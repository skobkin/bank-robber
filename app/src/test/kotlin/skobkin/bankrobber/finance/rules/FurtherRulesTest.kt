package skobkin.bankrobber.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.transactions.Issue
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.NotificationText
import java.math.BigDecimal

/** The row "Further rules" of the test plan. */
class FurtherRulesTest {
    private val pay = Bank.rule("Pay {booked}")
    private val byCard = Bank.rule(values = Values(TransactionType.EXPENSE))
        .copy(reads = listOf(Bank.read("Pay {booked}"), Bank.read("Card {card}.")))

    private fun assertOpen(result: Evaluation, reason: Reason, value: Value? = null) {
        assertEquals("${result.openPoints} ${result.error}", Outcome.REVIEW, result.outcome)
        assertTrue("${result.openPoints}", result.openPoints.any { it.reason == reason && it.value == value })
    }

    private fun shared() = Bank.catalog.copy(
        institutions = Bank.catalog.institutions +
            (Bank.other to Institution(Bank.other, "Other Bank", packages = setOf(Bank.APP))),
    )

    @Test
    fun `a rule of another package does not match`() {
        val result = Bank.evaluate("Pay 100 ₽", pay.copy(packageName = "com.example.other"))
        assertEquals(Outcome.UNMATCHED, result.outcome)
        assertNull(result.proposal)
    }

    @Test
    fun `a package shared by two institutions works for the one whose rule matches`() {
        assertEquals(Outcome.COMPLETE, Bank.evaluate("Pay 100 ₽", pay, catalog = shared()).outcome)
    }

    @Test
    fun `two institutions keep only what both say`() {
        val other = Bank.rule(
            "Pay {booked}", number = 2, institution = Bank.other,
            values = Values(TransactionType.EXPENSE, account = Bank.elsewhere),
        )
        val result = Bank.evaluate("Pay 100 ₽", pay, other, catalog = shared())
        assertOpen(result, Reason.TWO_INSTITUTIONS)
        assertNull(result.proposal!!.primary.accountId)
        assertEquals(0, BigDecimal(100).compareTo(result.proposal.primary.money.amount))
    }

    @Test
    fun `an unlinked, disabled or archived scope does not take part`() {
        val unlinked = Bank.evaluate("Pay 100 ₽", pay, catalog = Bank.catalog.unlinkPackage(Bank.id, Bank.APP))
        assertEquals(UnusedReason.NOT_LINKED, unlinked.unused.single().reason)
        val archived = Bank.evaluate("Pay 100 ₽", pay, catalog = Bank.catalog.setInstitutionArchived(Bank.id, true))
        assertEquals(UnusedReason.INSTITUTION_ARCHIVED, archived.unused.single().reason)
        val disabled = Bank.evaluate("Pay 100 ₽", pay.copy(enabled = false))
        assertEquals(UnusedReason.DISABLED, disabled.unused.single().reason)
        val gone = Bank.evaluate("Pay 100 ₽", pay, catalog = Bank.catalog.copy(institutions = emptyMap()))
        assertEquals(UnusedReason.INSTITUTION_MISSING, gone.unused.single().reason)
        for (result in listOf(unlinked, archived, disabled, gone)) assertEquals(Outcome.UNMATCHED, result.outcome)
    }

    @Test
    fun `an archived card named in the text is not used and blocks the default`() {
        val result = Bank.evaluate(
            "Card subs. Pay 100 ₽", byCard.copy(defaults = listOf(Bank.default())),
            catalog = Bank.catalog.setCardArchived(Bank.subs, true),
        )
        assertOpen(result, Reason.ARCHIVED_NAME, Value.CARD)
        assertNull(result.proposal!!.primary.accountId)
    }

    @Test
    fun `a name of an active and an archived card is ambiguous`() {
        val catalog = Bank.catalog.setCardArchived(Bank.subs, true)
        assertOpen(Bank.evaluate("Card *0007. Pay 100 ₽", byCard, catalog = catalog), Reason.AMBIGUOUS_NAME, Value.CARD)
    }

    @Test
    fun `relinking a card changes the account it gives`() {
        fun account(catalog: skobkin.bankrobber.finance.FinanceCatalog) =
            Bank.evaluate("Card subs. Pay 100 ₽", byCard, catalog = catalog).proposal!!.primary.accountId
        assertEquals(Bank.black, account(Bank.catalog))
        val card = Bank.catalog.cards.getValue(Bank.subs).copy(accountIds = setOf(Bank.blackCard))
        assertEquals(Bank.blackCard, account(Bank.catalog.copy(cards = Bank.catalog.cards + (card.id to card))))
    }

    @Test
    fun `a card and a fixed account that are not linked are both left out`() {
        val rule = byCard.copy(values = Values(TransactionType.EXPENSE, account = Bank.blackCard))
        val result = Bank.evaluate("Card subs. Pay 100 ₽", rule)
        assertOpen(result, Reason.CARD_NOT_LINKED, Value.ACCOUNT)
        assertNull(result.proposal!!.primary.accountId)
        assertNull(result.proposal.primary.cardId)
    }

    @Test
    fun `an alias of two accounts is ambiguous`() {
        val accounts = Bank.catalog.accounts.values.map {
            if (it.id == Bank.black || it.id == Bank.blackCard) it.copy(aliases = listOf("main")) else it
        }
        val catalog = Bank.catalog.copy(accounts = accounts.associateBy(Account::id))
        val rule = Bank.rule("From {account}: {booked}", values = Values(TransactionType.EXPENSE))
        assertOpen(Bank.evaluate("From MAIN: 100 ₽", rule, catalog = catalog), Reason.AMBIGUOUS_NAME, Value.ACCOUNT)
    }

    @Test
    fun `an unknown currency keeps its text and is not guessed`() {
        val result = Bank.evaluate("Pay 100 GBP", pay)
        assertOpen(result, Reason.UNKNOWN_CURRENCY, Value.BOOKED)
        assertEquals(listOf("GBP"), result.openPoints.first().raw)
        assertNull(result.proposal!!.primary.money.amount)
        // Of several amounts each is quoted whole.
        val both = Bank.evaluate("Pay 100 GBP\nPay 200 GBP", pay)
        assertOpen(both, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        assertEquals(listOf("100 GBP", "200 GBP"), both.openPoints.first().raw)
    }

    @Test
    fun `where two fields disagree is known`() {
        val event = Bank.event(fields = NotificationText(text = "Pay 100 ₽", bigText = "Pay 200 ₽"))
        val point = Bank.evaluate(event, pay).openPoints.single { it.reason == Reason.CONFLICT }
        assertEquals(Value.BOOKED, point.value)
        assertEquals(
            listOf(SourceField.TEXT to 4..8, SourceField.BIG_TEXT to 4..8),
            point.places.map { it.field to it.start..<it.end },
        )
    }

    @Test
    fun `an amount in another currency than the account leaves the account out`() {
        val result = Bank.evaluate("Pay 100 USD", pay)
        assertOpen(result, Reason.ACCOUNT_IN_OTHER_CURRENCY, Value.ACCOUNT)
        assertEquals(Bank.usd, result.proposal!!.primary.money.currencyId)
        assertNull(result.proposal.primary.accountId)
    }

    @Test
    fun `a default in another currency than written is named and not used`() {
        val rule = pay.copy(values = Values(TransactionType.EXPENSE), defaults = listOf(Bank.default()))
        assertOpen(Bank.evaluate("Pay 100 USD", rule), Reason.DEFAULT_IN_OTHER_CURRENCY, Value.ACCOUNT)
    }

    @Test
    fun `two different defaults are not chosen from`() {
        val values = Values(TransactionType.EXPENSE)
        val first = pay.copy(values = values, defaults = listOf(Bank.default()))
        val second = Bank.rule("Pay {booked}", number = 2, values = values)
            .copy(defaults = listOf(Bank.default(Bank.blackCard)))
        assertOpen(Bank.evaluate("Pay 100 ₽", first, second), Reason.CONFLICTING_DEFAULTS, Value.ACCOUNT)
    }

    @Test
    fun `the same account on both sides leaves both out`() {
        val values = Values(TransactionType.TRANSFER, account = Bank.black, toAccount = Bank.black)
        val result = Bank.evaluate("Pay 100 ₽", pay.copy(values = values, sameAmountOnBothSides = true))
        assertOpen(result, Reason.SAME_ACCOUNT, Value.ACCOUNT)
        assertNull(result.proposal!!.destination.accountId)
    }

    @Test
    fun `an amount is copied only between accounts of its currency`() {
        val values = Values(TransactionType.TRANSFER, account = Bank.black, toAccount = Bank.dram)
        val result = Bank.evaluate("Pay 100 ₽", pay.copy(values = values, sameAmountOnBothSides = true))
        assertEquals(Outcome.REVIEW, result.outcome)
        assertNull(result.proposal!!.destination.money.amount)
        assertTrue(result.openPoints.any { it.issue == Issue.MissingAmount(SideRole.DESTINATION) })
    }

    @Test
    fun `a transfer keeps no classification`() {
        val source = skobkin.bankrobber.finance.transactions.LookupSnapshot(
            "test",
            listOf(
                skobkin.bankrobber.finance.transactions.LookupItem(
                    skobkin.bankrobber.finance.transactions.LookupKind.PAYEE, null, "1", "Shop",
                ),
            ),
        )
        val values = Values(
            TransactionType.TRANSFER, account = Bank.black, toAccount = Bank.blackCard,
            payee = source.ref(source.items.single()),
        )
        val result = Bank.evaluate(
            Bank.event("Pay 100 ₽"), pay.copy(values = values, sameAmountOnBothSides = true),
            lookups = skobkin.bankrobber.finance.transactions.LookupState.Available(source),
        )
        assertOpen(result, Reason.CLASSIFIED_TRANSFER, Value.PAYEE)
        assertNull(result.proposal!!.payee)
    }

    @Test
    fun `a balance beside a missing amount is not taken`() {
        val rule = pay.copy(
            all = listOf(Bank.contains("Purchase")),
            reads = listOf(Bank.read("Purchase {booked}")),
            ignoredLines = listOf("Balance:"),
        )
        val result = Bank.evaluate("Purchase\nBalance: 5 000 ₽", rule)
        assertEquals(Outcome.REVIEW, result.outcome)
        assertNull(result.proposal!!.primary.money.amount)
    }

    @Test
    fun `a skipped line is not read`() {
        val rule = pay.copy(reads = listOf(Bank.read("{booked}")), ignoredLines = listOf("balance:"))
        assertEquals(Outcome.COMPLETE, Bank.evaluate("Pay 100 ₽\n Balance: 5 000 ₽", rule).outcome)
    }

    @Test
    fun `hidden and shortened texts do not give an amount`() {
        for (text in listOf("Sensitive notification content hidden", "Pay *** ₽", "Pay 1 2** ₽", "Pay 12…")) {
            val result = Bank.evaluate(text, pay.copy(assumedCurrency = Bank.rub))
            assertEquals(text, Outcome.REVIEW, result.outcome)
            assertNull(text, result.proposal!!.primary.money.amount)
        }
    }

    @Test
    fun `a shortened copy adds nothing to the full text`() {
        for (short in listOf("Pay 1 0", "Pay 1 0…", "Pay 1 000 ₽...")) {
            val fields = NotificationText(text = short, bigText = "Pay 1 000 ₽ at Cafe")
            val result = Bank.evaluate(Bank.event(fields = fields), pay)
            assertEquals("$short ${result.openPoints}", Outcome.COMPLETE, result.outcome)
            assertEquals(listOf(SourceField.BIG_TEXT), result.origins.getValue(Value.BOOKED).map { it.fragments[0].field })
        }
    }

    @Test
    fun `of two texts with the same ellipsis one is read`() {
        val rule = Bank.rule("Pay {booked} at {merchant}. {any}")
        for (other in listOf("Pay 100 ₽ at Cafe. More…", "Pay 100 ₽ at Cafe. More...")) {
            val fields = NotificationText(text = "Pay 100 ₽ at Cafe. More…", bigText = other)
            val result = Bank.evaluate(Bank.event(fields = fields), rule)
            assertEquals("$other ${result.openPoints}", Outcome.COMPLETE, result.outcome)
            assertEquals("Cafe", result.proposal!!.merchant)
        }
        val fee = NotificationText(title = "Pay 100 ₽", text = "Fee 5 ₽…", bigText = "Fee 5 ₽…")
        val title = Read(setOf(SourceField.TITLE), listOf(Bank.template("Pay {booked}")))
        val both = pay.copy(reads = listOf(title, Bank.read("Fee {original}")))
        assertOpen(Bank.evaluate(Bank.event(fields = fee), both), Reason.TRUNCATED_NUMBER, Value.ORIGINAL)
    }

    @Test
    fun `of a text with and without an ellipsis the whole one is read`() {
        val rule = Bank.rule("Pay {booked} at {merchant}")
        val texts = listOf("Pay 100 ₽ at Tea Room", "Pay 100 ₽ at Tea Room…", "Pay 100 ₽ at Tea Room...")
        for (short in texts) for (long in texts) {
            val result = Bank.evaluate(
                Bank.event(fields = NotificationText(title = "t", text = short, bigText = long)), rule,
            )
            if (short == texts[0] || long == texts[0]) assertEquals("$short $long", "Tea Room", result.proposal!!.merchant)
            assertEquals("$short $long", Outcome.COMPLETE, result.outcome)
        }
    }

    @Test
    fun `a wording whose texts overlap or end behind it can stand beside the used one`() {
        fun evaluate(text: String, vararg options: Option) =
            Bank.evaluate(text, Bank.rule().copy(reads = listOf(Bank.read(*options))))
        val inside = Bank.regex("Pay (?P<booked>\\d+ ₽) (?P<description>\\w+ (?P<merchant>\\w+).*)")
        assertEquals(Outcome.COMPLETE, evaluate("Pay 100 ₽ at Coffee", Bank.template("Pay {booked}"), inside).outcome)
        assertOpen(
            evaluate("Pay 100 ₽ at Coffee. Fee 30 ₽", Bank.template("Pay {booked}"), inside),
            Reason.SEVERAL_OPERATIONS, Value.BOOKED,
        )
        for ((templates, text) in listOf(
            listOf("Pay {booked} {merchant}", "{booked}{any}") to "Pay ₽250 SHOP",
            listOf("{booked}", "{booked}{any}") to "RUB 250 SHOP",
            listOf("Pay {booked}", "{booked} {any}") to "Pay ₽250 done \nCard *0007",
            listOf("{booked}", "{booked} {any} {merchant}") to "₽250 SHOP  X",
        )) {
            val result = evaluate(text, *templates.map { Bank.template(it) }.toTypedArray())
            assertEquals("$text ${result.openPoints}", Outcome.COMPLETE, result.outcome)
            assertEquals(text, 250, result.proposal!!.primary.money.amount!!.toInt())
        }
    }

    @Test
    fun `the currency of the other amount leaves the assumed one to this`() {
        for ((template, text) in listOf(
            "Pay {original} ({booked})" to "Pay 10 USD (900)",
            "Pay {original} ({booked})" to "Pay USD 10 (900)",
            "Pay {original} · {booked}" to "Pay 10 USD · 900",
            "Pay {booked}, {original}" to "Pay 900, USD 10",
            "Pay {booked} | {original}" to "Pay 900 | $10",
            "Pay {original} at {booked}" to "Pay AMD 9 120 at 900",
        )) {
            val rule = Bank.rule(template).copy(
                currencyTokens = mapOf("$" to Bank.usd), assumedCurrency = Bank.rub,
            )
            val result = Bank.evaluate(text, rule)
            assertEquals("$text ${result.openPoints}", Outcome.COMPLETE, result.outcome)
            assertEquals(text, 900, result.proposal!!.primary.money.amount!!.toInt())
            assertEquals(text, Bank.rub, result.proposal.primary.money.currencyId)
        }
    }

    @Test
    fun `a number with cents behind the currency is an amount for another wording`() {
        val both = Bank.rule().copy(
            reads = listOf(Bank.read(Bank.template("{booked} {merchant}"), Bank.template("{merchant} {booked}"))),
        )
        assertOpen(Bank.evaluate("1234 RUB 540.50", both), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        assertEquals("7-Eleven", Bank.evaluate("250 RUB 7-Eleven", both).proposal!!.merchant)
    }

    @Test
    fun `a date behind the word before the amount is no second amount`() {
        for (sum in listOf("100 ₽", "₽100")) {
            for ((template, text) in listOf(
                "{merchant} from {booked} from {time}" to "Coffee from $sum from 9:05",
                "{merchant} from {booked} from {date}" to "Coffee from $sum from 5.10",
                "{merchant} from {booked}" to "Coffee from $sum from 9:05",
                "{merchant} from {booked}" to "Coffee from $sum from 22.12.2026",
            )) {
                val result = Bank.evaluate(text, Bank.rule(template))
                assertEquals("$text ${result.openPoints}", Outcome.COMPLETE, result.outcome)
                assertEquals(text, 100, result.proposal!!.primary.money.amount!!.toInt())
            }
            for (second in listOf("5.10", "5.70", "50")) {
                val text = "Coffee from $sum, Tea from $second"
                assertOpen(Bank.evaluate(text, Bank.rule("{merchant} from {booked}")), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
            }
        }
    }

    /** That [text] gives one [amount], and the [shop] that the wordings read. */
    private fun assertRead(amount: String, shop: String?, text: String, rule: Rule) {
        val result = Bank.evaluate(text, rule)
        assertEquals("$text ${result.openPoints}", Outcome.COMPLETE, result.outcome)
        assertEquals(text, 0, BigDecimal(amount).compareTo(result.proposal!!.primary.money.amount))
        assertEquals(text, shop, result.proposal.merchant)
    }

    @Test
    fun `a date with a time behind the amount is no second operation`() {
        val rule = Bank.rule("{merchant} {booked}")
        for (behind in listOf(
            " 22.12.2026 14:05", " 14:05 22.12.2026", " 22.12 14:05", " в 14:05", ", 22.12.2026", " · 2026-12-22 14:05",
            "\n22.12.2026 14:05", " карта MIR в 14:05",
        )) {
            assertRead("250", "OZON", "OZON 250 ₽$behind", rule)
            assertRead("250", null, "OZON 250 ₽$behind", Bank.rule("{booked}"))
            val byCard = Bank.evaluate("MIR 250 ₽$behind", Bank.rule("{card} {booked}"))
            assertEquals("$behind ${byCard.openPoints}", Outcome.COMPLETE, byCard.outcome)
            assertEquals(Bank.mir, byCard.proposal!!.primary.cardId)
        }
        assertRead("250", null, "22.12.2026 14:05 OZON 250 ₽", Bank.rule("{booked}"))
        // The shop would be ":05 OZON".
        assertOpen(Bank.evaluate("22.12.2026 14:05 OZON 250 ₽", rule), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        for (behind in listOf(" KFC 5.10", " KFC 30", ", 14:05 KFC 30 ₽")) {
            assertOpen(Bank.evaluate("OZON 250 ₽$behind", rule), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        }
    }

    @Test
    fun `a mark at the end of a wording is not the one inside a number`() {
        val rule = Bank.rule("Topped up by {booked}. Balance {any}.")
        for (balance in listOf("900 ₽.", "900.50 ₽.", "1 060.48 ₽.", "1.060.480,50 ₽.", "900.50.", "900.50 ₽", "RUB 900.50.")) {
            assertRead("500", null, "Topped up by 500 ₽. Balance $balance", rule)
            val fee = Bank.evaluate("Topped up by 500 ₽. Balance $balance Fee 30 ₽", rule)
            assertOpen(fee, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        }
        val comma = Bank.rule("Purchase {booked}, balance {any},").copy(numbers = NumberFormat.DOT_DECIMAL)
        assertRead("5200", null, "Purchase 5,200.00 ₽, balance 120,340 ₽, SAS MARKET", comma)
        // It is the next one, behind whatever else has such a mark in it.
        for (balance in listOf("on 22.12.2026 is 900.50 ₽.", "900.50 ₽, of it yours 1 060.48 ₽.")) {
            assertRead("500", null, "Topped up by 500 ₽. Balance $balance", rule)
            for (behind in listOf(" Fee 30 ₽", "\nFee 30 ₽.")) {
                val fee = Bank.evaluate("Topped up by 500 ₽. Balance $balance$behind", rule)
                assertOpen(fee, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
            }
        }
        val again = Bank.evaluate("Topped up by 500 ₽. Balance 900.50 ₽, Topped up by 200 ₽.", rule)
        assertOpen(again, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
    }

    @Test
    fun `a word in capitals before the amount leaves the currency behind the number to it`() {
        val sign = mapOf("руб" to Bank.rub)
        assertRead("498", "OZON", "ПОКУПКА 498 руб. OZON", Bank.rule("{booked} {merchant}").copy(currencyTokens = sign))
        assertRead(
            "250", "COFFEE HOUSE", "COFFEE HOUSE 250 руб. MIR",
            Bank.rule("{merchant} {booked} {card}").copy(currencyTokens = sign),
        )
        assertRead("250", "COFFEE SHOP", "COFFEE SHOP 250 ₽ 22.12", Bank.rule("{merchant} {booked}"))
        val both = Bank.evaluate("PURCHASE 9.50 USD 735.20 ₽", Bank.rule("{original} {booked}"))
        assertEquals("${both.openPoints}", Outcome.COMPLETE, both.outcome)
        assertEquals(0, BigDecimal("9.5").compareTo(both.proposal!!.original.amount))
    }

    @Test
    fun `a date, a time or a mask before the currency of the amount is no other amount`() {
        val rule = Bank.rule("Purchase {any} {booked} at {merchant}")
        for (text in listOf("22.12.2026", "22.12.2026 14:05", "14:05", "*0007", "MIR •• 0007", "22 дек")) {
            for (amount in listOf("RUB 250.00", "₽ 250")) assertRead("250", "OZON", "Purchase $text $amount at OZON", rule)
            assertRead("250", "OZON", "$text ₽250 at OZON", Bank.rule("{booked} at {merchant}"))
        }
        // Beside a number with cents this is the date.
        assertRead("250", "OZON", "Purchase 22.12 RUB 250.00 at OZON", rule)
        for (text in listOf("540 ₽ 250", "22.12 ₽ 250", "1234 RUB 250.00")) {
            assertOpen(Bank.evaluate("Purchase $text at OZON", rule), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        }
        val wordings = Bank.read(Bank.template("{booked} в {any}"), Bank.template("{card} {booked}"))
        assertRead("58.47", null, "MIR *0007 RUB 58.47 в OZON", Bank.rule().copy(reads = listOf(wordings)))
    }

    @Test
    fun `the same words with other line breaks say nothing new`() {
        val rule = Bank.rule("Pay {booked}\n{original}")
            .copy(currencyTokens = mapOf("$" to Bank.usd), assumedCurrency = Bank.rub)
        fun evaluate(short: String, long: String) =
            Bank.evaluate(Bank.event(fields = NotificationText(title = "t", text = short, bigText = long)), rule)
        val same = evaluate("Pay 900 $ 10", "Pay 900\n$ 10")
        assertEquals("${same.openPoints}", Outcome.COMPLETE, same.outcome)
        assertOpen(evaluate("Pay 900 $ 12", "Pay 900\n$ 10"), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
    }

    @Test
    fun `a shop keeps the start of its first word behind the number`() {
        val rule = Bank.rule("{booked} {merchant}").copy(assumedCurrency = Bank.rub)
        for (name in listOf("OZON.RU", "H&M", "DNS-Shop")) {
            val result = Bank.evaluate("554 $name", rule)
            assertOpen(result, Reason.MALFORMED_NUMBER, Value.BOOKED)
            assertEquals(name, result.proposal!!.merchant)
        }
    }

    @Test
    fun `a number like a date is a part of the shop in front of the date`() {
        for ((template, text) in listOf(
            "Pay {booked} {merchant} {date}" to "Pay 540 ₽ APTEKA 36.6 22.12.2026",
            "Pay {booked} {merchant} {time}" to "Pay 540 ₽ APTEKA 36.6 23:59",
        )) {
            val result = Bank.evaluate(text, Bank.rule(template))
            assertEquals("$text ${result.openPoints}", Outcome.COMPLETE, result.outcome)
            assertEquals("APTEKA 36.6", result.proposal!!.merchant)
        }
    }

    @Test
    fun `a wording for the amount alone takes nothing that the used one reads for another amount`() {
        fun evaluate(text: String, vararg templates: String, assumed: Boolean = false) = Bank.evaluate(
            text,
            Bank.rule(values = Values(TransactionType.EXPENSE)).copy(
                reads = listOf(Bank.read(*templates.map { Bank.template(it) }.toTypedArray())),
                defaults = listOf(Bank.default()),
                assumedCurrency = Bank.rub.takeIf { assumed },
            ),
        )
        for ((template, text) in listOf(
            "Pay {booked} {date}" to "Pay 250 ₽ 22.12.26",
            "Pay {booked} {date} {time} {merchant}" to "Pay RUB 250 22.12.26 14:05 SHOP",
            "Pay {booked} {merchant}" to "Pay 250 ₽ 7-Eleven",
            "Pay {booked} {merchant}" to "Pay 250 ₽ 220 VOLT",
        )) {
            val result = evaluate(text, template, "{booked}")
            assertEquals("$text ${result.openPoints}", Outcome.COMPLETE, result.outcome)
        }
        val named = evaluate("Card flex. Pay 250", "Card {card}. Pay {booked}", "{booked}", assumed = true)
        assertEquals("${named.openPoints}", Outcome.COMPLETE, named.outcome)
        for ((template, text) in listOf(
            "Pay {booked} {merchant}" to "Pay 250 ₽ SHOP 30 ₽",
            "{any} {booked} {merchant}" to "Card 1234 RUB 540 SHOP",
        )) {
            val result = evaluate(text, template, "{booked}")
            assertEquals("$text ${result.openPoints}", Outcome.REVIEW, result.outcome)
            assertNull(text, result.proposal!!.primary.money.amount)
        }
    }

    @Test
    fun `a match only in the sub text counts`() {
        val rule = pay.copy(
            all = listOf(Bank.contains("Pay", setOf(SourceField.SUB_TEXT))),
            reads = listOf(Read(setOf(SourceField.SUB_TEXT), listOf(Bank.template("Pay {booked}")))),
        )
        val result = Bank.evaluate(Bank.event(fields = NotificationText(title = "t", subText = "Pay 100 ₽")), rule)
        assertEquals(Outcome.COMPLETE, result.outcome)
        val origin = result.origins.getValue(Value.BOOKED).single()
        assertEquals(listOf(Fragment(SourceField.SUB_TEXT, null, 4, 9)), origin.fragments)
    }

    @Test
    fun `wrong and missing group names make a rule invalid`() {
        for ((regex, problem) in listOf(
            "(?P<total>[0-9]+)" to PatternProblem.UNKNOWN_PLACEHOLDER,
            "([0-9]+)" to PatternProblem.NO_PLACEHOLDER,
            "(?P<booked>[0-9]+" to PatternProblem.INVALID,
        )) {
            val rule = pay.copy(reads = listOf(Bank.read(Bank.regex(regex))))
            assertEquals(regex, problem, CompiledRules.of(listOf(rule)).faults(rule.id)!!.patterns.single().error.problem)
            val result = Bank.evaluate("Pay 100 ₽", rule)
            assertEquals(ErrorReason.INVALID_RULE, result.error)
            assertEquals(listOf(UnusedRule(rule.id, UnusedReason.INVALID)), result.unused)
        }
    }

    @Test
    fun `an addition looks at the shop that another one reads`() {
        fun addition(number: Int, vararg wordings: String) = Bank.rule(*wordings, number = number, values = Values())
            .copy(purpose = Purpose.ADDITION, currencyTokens = emptyMap())
        fun byShop(test: ConditionTest, vararg texts: String) =
            listOf(Condition(setOf(SourceField.FOUND_MERCHANT), test, texts.toList()))
        val shop = addition(2, "at {merchant}")
        val told = addition(3).copy(values = Values(description = "Groceries"))
        for ((addition, description) in listOf(
            told.copy(all = byShop(ConditionTest.CONTAINS, "MARKET")) to "Groceries",
            told.copy(all = byShop(ConditionTest.PRESENT)) to "Groceries",
            told.copy(all = byShop(ConditionTest.ABSENT)) to null,
            told.copy(none = byShop(ConditionTest.CONTAINS, "MARKET")) to null,
        )) {
            for (rules in listOf(arrayOf(pay, shop, addition), arrayOf(addition, shop, pay))) {
                val result = Bank.evaluate("Pay 100 ₽ at EXAMPLE MARKET", *rules)
                assertEquals("${result.openPoints}", Outcome.COMPLETE, result.outcome)
                assertEquals("EXAMPLE MARKET", result.proposal!!.merchant)
                assertEquals(description, result.proposal.description)
            }
        }
    }

    @Test
    fun `an addition of an excluded institution says so`() {
        val addition = Bank.rule(number = 2, values = Values(description = "Groceries"))
            .copy(purpose = Purpose.ADDITION, currencyTokens = emptyMap())
        val exclusion = Bank.rule(number = 3, values = Values(), conditions = listOf(Bank.contains("Fee")))
            .copy(purpose = Purpose.EXCLUSION, currencyTokens = emptyMap())
        fun reason(text: String, vararg rules: Rule) =
            Bank.evaluate(text, *rules).unused.single { it.rule == addition.id }.reason
        assertEquals(UnusedReason.EXCLUDED, reason("Pay 100 ₽. Fee 30 ₽", pay, addition, exclusion))
        assertEquals(UnusedReason.NO_OPERATION, reason("Pay 100 ₽", addition, exclusion))
    }

    @Test
    fun `an addition may not read money`() {
        val addition = pay.copy(purpose = Purpose.ADDITION, values = Values(), currencyTokens = emptyMap())
        val problem = CompiledRules.of(listOf(addition)).faults(addition.id)!!.patterns.single().error.problem
        assertEquals(PatternProblem.PLACEHOLDER_NOT_FOR_PURPOSE, problem)
    }

    @Test
    fun `an addition may take a text with the amount of the operation, but no other one`() {
        val addition = Bank.rule("{description}", number = 2, values = Values())
            .copy(purpose = Purpose.ADDITION, currencyTokens = emptyMap(), ignoredLines = listOf("Info"))
        for (text in listOf("Pay 100 ₽ at Cafe", "Info\nPay 100 RUB at Cafe")) {
            val result = Bank.evaluate(text, pay, addition)
            assertEquals("$text ${result.openPoints}", Outcome.COMPLETE, result.outcome)
            assertEquals(0, BigDecimal(100).compareTo(result.proposal!!.primary.money.amount))
            assertEquals(text.substringAfter('\n'), result.proposal.description)
        }
        val skipping = pay.copy(ignoredLines = listOf("Fee"))
        assertEquals(Outcome.COMPLETE, Bank.evaluate("Pay 100 ₽\nFee 30 ₽", skipping).outcome)
        val fee = addition.copy(reads = listOf(Bank.read("Fee {description}")))
        assertOpen(Bank.evaluate("Pay 100 ₽\nFee 30 ₽", skipping, fee), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
    }

    @Test
    fun `a second rule without an amount may take a text with the amount of the first`() {
        val note = Bank.rule("{description}", number = 2)
        for (rules in listOf(arrayOf(pay, note), arrayOf(note, pay))) {
            val result = Bank.evaluate("Pay 100 ₽ at Cafe", *rules)
            assertEquals("${result.openPoints}", Outcome.COMPLETE, result.outcome)
            assertEquals("Pay 100 ₽ at Cafe", result.proposal!!.description)
            val fee = Bank.evaluate("Pay 100 ₽ at Cafe. Fee 5 ₽", *rules)
            assertOpen(fee, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        }
    }

    @Test
    fun `a disabled invalid rule stops nothing`() {
        val invalid = Bank.rule("{nothing}", number = 2).copy(enabled = false)
        assertEquals(Outcome.COMPLETE, Bank.evaluate("Pay 100 ₽", pay, invalid).outcome)
    }

    @Test
    fun `an advanced regex reads by its group names`() {
        val rule = pay.copy(
            reads = listOf(Bank.read(Bank.regex("pay (?P<booked>[0-9 ]+ ₽) at (?P<merchant>.+)"))),
        )
        val result = Bank.evaluate("Pay 1 000 ₽ at Cafe", rule)
        assertEquals("${result.openPoints}", Outcome.COMPLETE, result.outcome)
        assertEquals("Cafe", result.proposal!!.merchant)
    }

    @Test
    fun `fragments point into the original line of textLines`() {
        val fields = NotificationText(textLines = listOf("Hello", null, "Pay\u00a0\u200b100 ₽"))
        val result = Bank.evaluate(Bank.event(fields = fields), pay)
        val fragment = result.origins.getValue(Value.BOOKED).single().fragments.single()
        assertEquals(Fragment(SourceField.TEXT_LINES, 2, 5, 10), fragment)
    }

    @Test
    fun `a classification of the last known list counts and says so`() {
        val list = skobkin.bankrobber.finance.transactions.LookupSnapshot(
            "test",
            listOf(
                skobkin.bankrobber.finance.transactions.LookupItem(
                    skobkin.bankrobber.finance.transactions.LookupKind.LABEL, null, "1", "Trip",
                ),
            ),
        )
        val rule = pay.copy(values = pay.values.copy(labels = listOf(list.ref(list.items.single()))))
        val unavailable = skobkin.bankrobber.finance.transactions.LookupState.Unavailable(list)
        val result = Bank.evaluate(Bank.event("Pay 100 ₽"), rule, lookups = unavailable)
        assertEquals(Outcome.COMPLETE, result.outcome)
        assertTrue(result.origins.getValue(Value.LABELS).single().lastKnownList)
        assertOpen(Bank.evaluate("Pay 100 ₽", rule), Reason.UNVERIFIABLE_CLASSIFICATION, Value.LABELS)
    }

    @Test
    fun `no text form of a result carries a text or an amount`() {
        val rule = Bank.rule("Pay {booked} at {merchant}. Card {card}.")
        val result = Bank.evaluate("Pay 987 ₽ at Secret. Card nobody.", rule)
        for (text in listOf("$result", "${result.openPoints}", "${result.proposal}", "${result.origins}")) {
            assertTrue(text, "987" !in text && "Secret" !in text && "nobody" !in text)
        }
    }

    @Test
    fun `removals and group summaries are skipped`() {
        val event = Bank.event("Pay 100 ₽")
        val removed = Bank.evaluate(event.copy(type = skobkin.bankrobber.model.EventType.REMOVED), pay)
        val summary = Bank.evaluate(event.copy(isGroupSummary = true), pay)
        assertEquals(SkipReason.REMOVAL, removed.skipped)
        assertEquals(SkipReason.GROUP_SUMMARY, summary.skipped)
    }

    @Test
    fun `cancelling ends the evaluation`() {
        class Cancelled : RuntimeException()
        val rules = CompiledRules.of(listOf(pay))
        val thrown = runCatching {
            evaluate(
                Bank.event("Pay 100 ₽"), rules, Bank.catalog, true,
                skobkin.bankrobber.finance.transactions.LookupState.NotConfigured,
            ) { throw Cancelled() }
        }.exceptionOrNull()
        assertTrue(thrown is Cancelled)
    }
}
