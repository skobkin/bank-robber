package skobkin.bankrobber.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.transactions.CategoryDirection
import skobkin.bankrobber.finance.transactions.LookupItem
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupSnapshot
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.NotificationText

/** The row "Wrong COMPLETE" of the test plan, and other ways to one. */
class WrongCompleteTest {
    private fun assertReview(result: Evaluation, reason: Reason, value: Value? = null) {
        assertEquals("${result.openPoints} ${result.error}", Outcome.REVIEW, result.outcome)
        assertTrue("${result.openPoints}", result.openPoints.any { it.reason == reason && it.value == value })
    }

    private val purchase = listOf(
        Bank.template("Buy: {original} ({booked})", Bank.kzt),
        Bank.template("Buy: {booked}", Bank.kzt),
        Bank.template("Buy: {original}"),
    )

    private fun purchaseRule(options: List<Option>) = Bank.rule(values = Values(TransactionType.EXPENSE, account = Bank.gold))
        .copy(reads = listOf(Bank.read(*options.toTypedArray())), currencyTokens = mapOf("₸" to Bank.kzt))

    @Test
    fun `two operations in two formats are not one, in any order of lines and options`() {
        val lines = listOf("Buy: 9 120 AMD (12 084,72 ₸)", "Buy: 1 200,00 ₸")
        for (text in listOf(lines, lines.reversed())) {
            for (options in listOf(purchase, purchase.reversed(), listOf(purchase[1], purchase[2], purchase[0]))) {
                val result = Bank.evaluate(text.joinToString("\n"), purchaseRule(options))
                assertEquals("${result.openPoints}", Outcome.REVIEW, result.outcome)
                assertNull(result.proposal!!.primary.money.amount)
                assertNull(result.proposal.original.amount)
            }
        }
    }

    @Test
    fun `equal amounts twice in one field are two operations`() {
        val result = Bank.evaluate("Pay 100 ₽\nPay 100 ₽", Bank.rule("Pay {booked}"))
        assertReview(result, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
    }

    private fun shop(result: Evaluation): String? {
        assertEquals("${result.openPoints}", Outcome.COMPLETE, result.outcome)
        return result.proposal!!.merchant
    }

    private fun amount(result: Evaluation): String {
        assertEquals("${result.openPoints}", Outcome.COMPLETE, result.outcome)
        return result.proposal!!.primary.money.amount!!.stripTrailingZeros().toPlainString()
    }

    /** One place to read, with several wordings for it. */
    private fun wordings(vararg options: Option, values: Values = Values(TransactionType.EXPENSE, account = Bank.black)) =
        Bank.rule(values = values).copy(reads = listOf(Bank.read(*options)))

    @Test
    fun `a word beside the amount that the wording lacks keeps it from fitting`() {
        for ((template, text) in listOf(
            "Pay {booked} at {merchant}" to "Pay RUB 250 declined at SHOP",
            "Pay {booked} at {merchant}" to "Pay ₽1 250.50 returned at SHOP",
            "{date} {booked} at {merchant}" to "22.12.26 REFUND 250 ₽ at SHOP",
            "{time} {booked}" to "12:30 ВОЗВРАТ 250 ₽",
            "Pay {booked}\n{merchant}" to "Pay ₽250 declined\nSHOP",
            "{merchant}\n{booked}" to "SHOP\nRETURNED 250 ₽",
        )) {
            val result = Bank.evaluate(text, Bank.rule(template))
            assertEquals("$text ${result.openPoints}", Outcome.REVIEW, result.outcome)
            assertNull(text, result.proposal!!.primary.money.amount)
        }
    }

    @Test
    fun `a wording with that word gets its turn`() {
        val rule = Bank.rule(values = Values(account = Bank.black)).copy(
            reads = listOf(
                Bank.read(
                    Bank.template("Pay {booked} at {merchant}").copy(type = TransactionType.EXPENSE),
                    Bank.template("Pay {booked} returned at {merchant}").copy(type = TransactionType.INCOME),
                ),
            ),
        )
        for ((text, type) in listOf(
            "Pay RUB 250 at SHOP" to TransactionType.EXPENSE,
            "Pay RUB 250 returned at SHOP" to TransactionType.INCOME,
        )) {
            val result = Bank.evaluate(text, rule)
            assertEquals(text, "SHOP", shop(result))
            assertEquals(text, type, result.proposal!!.type)
        }
    }

    @Test
    fun `a mark behind the currency is neither a shop nor its beginning`() {
        for (wording in listOf("Pay {booked} {merchant}", "Pay {booked} {description}")) {
            val rule = Bank.rule(wording).copy(currencyTokens = mapOf("₽" to Bank.rub, "руб" to Bank.rub))
            for (text in listOf("Pay 100 ₽.", "Pay 100 ₽!", "Pay 100 ₽,", "Pay 100 руб.")) {
                val result = Bank.evaluate(text, rule)
                assertEquals(text, "100", amount(result))
                assertNull(text, result.proposal!!.merchant)
                assertNull(text, result.proposal.description)
            }
        }
        val rule = wordings(Bank.template("Pay {booked} {merchant}"), Bank.template("Pay {booked}, {merchant}"))
        for (text in listOf("Pay 100 ₽, OZON", "Pay ₽100, OZON", "Pay 100 ₽ OZON")) {
            assertEquals(text, "OZON", shop(Bank.evaluate(text, rule)))
        }
        for ((template, text) in listOf("Pay {booked} {merchant}" to "Pay 100 ₽, OZON", "{merchant} {booked}" to "OZON:₽ 100")) {
            val result = Bank.evaluate(text, Bank.rule(template))
            assertEquals("$text ${result.openPoints}", Outcome.REVIEW, result.outcome)
            assertNull(text, result.proposal!!.merchant)
        }
    }

    @Test
    fun `a wording whose shop found nothing gives way to a later one that fits`() {
        val shop = wordings(Bank.template("Pay {booked} {merchant}"), Bank.template("Pay {booked}\n{merchant}"))
        for (text in listOf("Pay 1 250 ₽\nSHOP", "Pay ₽1250\nSHOP", "Pay 1 250 ₽ SHOP")) {
            assertEquals(text, "SHOP", shop(Bank.evaluate(text, shop)))
        }
        val type = wordings(
            Bank.template("{booked} {merchant}").copy(type = TransactionType.EXPENSE),
            Bank.template("Refund {booked}").copy(type = TransactionType.INCOME),
            values = Values(account = Bank.black),
        )
        val account = wordings(
            Bank.template("{booked} {merchant}"),
            Bank.template("From {account} taken {booked}"),
            values = Values(TransactionType.EXPENSE),
        )
        for (sum in listOf("5 000 ₽", "₽5000")) {
            val refund = Bank.evaluate("Refund $sum", type)
            assertEquals(sum, "5000", amount(refund))
            assertEquals(sum, TransactionType.INCOME, refund.proposal!!.type)
            val taken = Bank.evaluate("From Black Card taken $sum", account)
            assertEquals(sum, "5000", amount(taken))
            assertEquals(sum, Bank.blackCard, taken.proposal!!.primary.accountId)
        }
    }

    @Test
    fun `a later wording for everything does not decide for one whose shop found nothing`() {
        val rule = wordings(
            Bank.template("Pay {booked} {merchant}").copy(type = TransactionType.EXPENSE),
            Bank.template("{booked}").copy(type = TransactionType.INCOME),
            values = Values(account = Bank.black),
        )
        for ((text, type) in listOf("Pay 250 ₽" to TransactionType.EXPENSE, "250 ₽" to TransactionType.INCOME)) {
            val result = Bank.evaluate(text, rule)
            assertEquals(text, "250", amount(result))
            assertEquals(text, type, result.proposal!!.type)
        }
    }

    @Test
    fun `what a wording whose shop found nothing says otherwise than the one that fits asks for review`() {
        fun rule(second: TransactionType) = wordings(
            Bank.template("Card {card}. Pay {booked} {merchant}").copy(type = TransactionType.EXPENSE),
            Bank.template("Pay {booked}\n{merchant}").copy(type = second),
            values = Values(),
        )
        val same = Bank.evaluate("Card flex. Pay 250 ₽\nSHOP", rule(TransactionType.EXPENSE))
        assertEquals("SHOP", shop(same))
        assertEquals(Bank.flex, same.proposal!!.primary.cardId)
        assertReview(Bank.evaluate("Card flex. Pay 250 ₽\nSHOP", rule(TransactionType.INCOME)), Reason.CONFLICT, Value.TYPE)
    }

    @Test
    fun `the rest of a number is no shop`() {
        for ((text, amount) in listOf(
            "Pay RUB 12 300.00" to "12300",
            "Pay RUB 1 250.50" to "1250.5",
            "Pay 12 300 ₽" to "12300",
        )) {
            for (rule in listOf(
                Bank.rule("Pay {booked} {merchant}"),
                wordings(Bank.template("Pay {booked} {merchant}"), Bank.template("Pay {booked}")),
            )) {
                val result = Bank.evaluate(text, rule)
                assertEquals(text, amount, amount(result))
                assertNull(text, result.proposal!!.merchant)
            }
        }
    }

    @Test
    fun `a shop ends at the same mark whether the currency is in front or behind`() {
        for ((template, text) in listOf(
            "Pay {booked} {merchant}. {any}" to "Pay %s SHOP. Card *0007. Balance unknown",
            "Pay {booked} {merchant} card {card}. {any}" to "Pay %s SHOP card flex. Lost card MIR. Call us",
            "Pay {booked} {any} in {merchant} at {time}" to "Pay %s today in SHOP at 14:05",
        )) {
            for (sum in listOf("₽500", "RUB 500", "500 ₽")) {
                val result = Bank.evaluate(text.format(sum), Bank.rule(template))
                assertEquals("$template with $sum", "SHOP", shop(result))
                assertEquals("500", amount(result))
            }
        }
    }

    @Test
    fun `text that stands directly before the amount hides none`() {
        val rule = Bank.rule("Pay {any} {booked}")
        for (text in listOf("Pay 540 ₽ 22.12 at 14:05", "Pay 540 ₽ 1 pcs")) {
            val result = Bank.evaluate(text, rule)
            assertReview(result, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
            assertNull(text, result.proposal!!.primary.money.amount)
        }
        for (text in listOf("Pay by card 540 ₽", "Pay *0007 RUB 540", "Pay card *0007 RUB 540")) {
            assertEquals(text, "540", amount(Bank.evaluate(text, rule)))
        }
    }

    @Test
    fun `two wordings of one text do not take words from each other`() {
        val rule = Bank.rule().copy(reads = listOf(Bank.read("Pay {booked}"), Bank.read("at {merchant}")))
        assertEquals("SHOP", shop(Bank.evaluate("Pay RUB 250 at SHOP", rule)))
    }

    @Test
    fun `a name behind an amount keeps its first word`() {
        val rule = Bank.rule("Move {booked} {account}", values = Values(TransactionType.EXPENSE))
        for ((text, account) in listOf(
            "Move ₽500 Black" to Bank.black,
            "Move ₽500 Black Card" to Bank.blackCard,
            "Move 500 ₽ Black Card" to Bank.blackCard,
        )) {
            val result = Bank.evaluate(text, rule)
            assertEquals("$text ${result.openPoints}", Outcome.COMPLETE, result.outcome)
            assertEquals(text, account, result.proposal!!.primary.accountId)
        }
        val unknown = Bank.evaluate("Move ₽500 Joint Black", rule)
        assertReview(unknown, Reason.UNKNOWN_NAME, Value.ACCOUNT)
        assertNull(unknown.proposal!!.primary.accountId)
    }

    @Test
    fun `spaces behind a name change nothing`() {
        fun evaluate(template: String, text: String) =
            Bank.evaluate(text, Bank.rule(template, values = Values(TransactionType.EXPENSE)))
        for (spaces in 0..4) {
            for (amount in listOf("₽500", "500 ₽")) {
                val end = " ".repeat(spaces)
                for (template in listOf("Move {booked} {account}", "Move {booked}{account}")) {
                    val result = evaluate(template, "Move $amount Black$end")
                    assertEquals("$amount $spaces ${result.openPoints}", Outcome.COMPLETE, result.outcome)
                    assertEquals(Bank.black, result.proposal!!.primary.accountId)
                }
                val shop = "Move {booked} {account} {merchant}"
                assertEquals("$amount $spaces", "SHOP", shop(evaluate(shop, "Move $amount Black ${end}SHOP")))
                assertNull("$amount $spaces", evaluate(shop, "Move $amount Black$end").proposal?.merchant)
            }
        }
    }

    @Test
    fun `a shop between an amount and a date keeps all its words`() {
        val rule = Bank.rule("Pay {booked} {merchant} {date}")
        for (text in listOf("Pay RUB 250 TEA ROOM EAST 22.12.26", "Pay 250 ₽ TEA ROOM EAST 22.12.26")) {
            assertEquals(text, "TEA ROOM EAST", shop(Bank.evaluate(text, rule)))
        }
    }

    @Test
    fun `the place of the currency does not change what the texts and names behind an amount are`() {
        val card = AccountId("31000000-0000-0000-0000-000000000009")
        val catalog = Bank.catalog.copy(
            accounts = Bank.catalog.accounts + (card to Account(card, Bank.id, "Card", Bank.rub)),
        )
        for ((template, text) in listOf(
            "Pay {booked} {merchant} {account}" to "Pay %s SHOP Black Card",
            "Pay {booked} {account} {merchant}" to "Pay %s Gold SHOP EAST",
            "Pay {booked} {account} {merchant}" to "Pay %s Black Card SHOP",
            "Pay {booked} {any} {merchant}" to "Pay %s at TEA ROOM",
            "Pay {booked} {any} {merchant} {account}" to "Pay %s at SHOP Black Card",
            "Pay {booked} {merchant} {description}" to "Pay %s SHOP two teas",
        )) {
            val rule = Bank.rule(template, values = Values(TransactionType.EXPENSE))
            val (front, behind) = listOf("₽250", "250 ₽").map { amount ->
                val result = Bank.evaluate(text.format(amount), rule, catalog = catalog)
                val proposal = result.proposal!!
                listOf(
                    result.outcome, result.openPoints.map { it.reason to it.value },
                    proposal.primary.accountId, proposal.primary.money.amount, proposal.merchant, proposal.description,
                )
            }
            assertEquals("$template | $text", behind, front)
        }
    }

    @Test
    fun `a shop that only spaces part from another text is left open`() {
        for ((template, text) in listOf(
            "Pay {booked} {merchant} {any}" to "Pay 250 ₽ COFFEE HOUSE *0007",
            "Pay {booked} {merchant} {any}" to "Pay 250 ₽ SHOP",
            "Pay {booked} {merchant}{any}" to "Pay 250 ₽ SHOP",
            "Pay {booked} {merchant} {description}" to "Pay 250 ₽ Ivan Petrov for lunch",
            "Pay {booked} {any} {merchant}" to "Pay 250 ₽ in the shop TEA ROOM",
            "{merchant} {any}\n{booked}" to "TEA ROOM East\n3 200 ₽",
        )) {
            val result = Bank.evaluate(text, Bank.rule(template))
            assertReview(result, Reason.AMBIGUOUS_NAME_END, Value.MERCHANT)
            assertNull(text, result.proposal!!.merchant)
        }
        for ((template, text) in listOf(
            "Pay {booked} {merchant} *{any}" to "Pay 250 ₽ COFFEE HOUSE *0007",
            "Pay {booked} {merchant}\n{any}" to "Pay 250 ₽ COFFEE HOUSE\nBalance 90 ₽",
        )) {
            assertEquals(text, "COFFEE HOUSE", shop(Bank.evaluate(text, Bank.rule(template))))
        }
    }

    @Test
    fun `a shop beside a name that is not known is left open`() {
        val before = Bank.rule("Pay {booked} {merchant} {card}")
        val behind = Bank.rule("Pay {booked} card {card} {merchant}")
        assertEquals("SHOP", shop(Bank.evaluate("Pay 250 ₽ SHOP MIR", before)))
        assertEquals("TEA ROOM", shop(Bank.evaluate("Pay 250 ₽ card MIR TEA ROOM", behind)))
        for ((text, rule) in listOf(
            "Pay 250 ₽ TEA ROOM MIR" to before,
            "Pay 250 ₽ card Visa Gold SHOP" to behind,
        )) {
            val result = Bank.evaluate(text, rule)
            assertReview(result, Reason.UNKNOWN_NAME, Value.CARD)
            assertReview(result, Reason.AMBIGUOUS_NAME_END, Value.MERCHANT)
            assertNull(text, result.proposal!!.merchant)
        }
        // A mask ends by itself, whoever's card it is.
        for ((text, rule) in listOf(
            "Pay 250 ₽ SHOP *0099" to before,
            "Pay 250 ₽ card *0099 SHOP" to behind,
            "Pay ₽250 *0099 SHOP" to Bank.rule("Pay {booked} {card} {merchant}"),
        )) {
            val result = Bank.evaluate(text, rule)
            assertReview(result, Reason.UNKNOWN_NAME, Value.CARD)
            assertEquals(text, "SHOP", result.proposal!!.merchant)
        }
    }

    @Test
    fun `a shop behind the start of a longer name is left open`() {
        val rule = Bank.rule("From {account} {merchant}: {booked}", values = Values(TransactionType.EXPENSE))
        val result = Bank.evaluate("From Black Card SHOP: 250 ₽", rule)
        assertReview(result, Reason.AMBIGUOUS_NAME, Value.ACCOUNT)
        assertReview(result, Reason.AMBIGUOUS_NAME_END, Value.MERCHANT)
        assertNull(result.proposal!!.merchant)
        assertEquals("SHOP", shop(Bank.evaluate("From Black SHOP: 250 ₽", rule)))
    }

    @Test
    fun `a longer name that begins in the text before it is seen`() {
        val card = AccountId("31000000-0000-0000-0000-000000000009")
        val catalog = Bank.catalog.copy(
            accounts = Bank.catalog.accounts + (card to Account(card, Bank.id, "Card", Bank.rub)),
        )
        fun run(template: String, text: String) =
            Bank.evaluate(text, Bank.rule(template, values = Values(TransactionType.EXPENSE)), catalog = catalog)
        for (sum in listOf("250 ₽", "₽250")) {
            val result = run("Pay {booked} {merchant} {account}", "Pay $sum Black Card")
            assertReview(result, Reason.AMBIGUOUS_NAME, Value.ACCOUNT)
            assertReview(result, Reason.AMBIGUOUS_NAME_END, Value.MERCHANT)
            assertNull(result.proposal!!.primary.accountId)
            assertNull(result.proposal.merchant)
            for ((name, account) in listOf("Card" to card, "Black Card" to Bank.blackCard)) {
                val whole = run("Pay {booked} {merchant} {account}", "Pay $sum SHOP $name")
                assertEquals("$sum $name", "SHOP", shop(whole))
                assertEquals("$sum $name", account, whole.proposal!!.primary.accountId)
            }
        }
        assertReview(run("From {any} {account}: {booked}", "From Black Card: 250 ₽"), Reason.AMBIGUOUS_NAME, Value.ACCOUNT)
        val regex = Bank.rule(values = Values(TransactionType.EXPENSE))
            .copy(reads = listOf(Bank.read(Bank.regex("(?P<account>\\p{L}+): (?P<booked>[0-9]+ ₽)"))))
        assertReview(Bank.evaluate("From Black Card: 250 ₽", regex, catalog = catalog), Reason.AMBIGUOUS_NAME, Value.ACCOUNT)
        val clear = Bank.evaluate("From my Card: 250 ₽", regex, catalog = catalog)
        assertEquals("250", amount(clear))
        assertEquals(card, clear.proposal!!.primary.accountId)
    }

    @Test
    fun `the digits behind the name of a card have to be its own`() {
        val rule = Bank.rule("Pay {booked} at {merchant}\n{card} {any}", values = Values(TransactionType.EXPENSE))
        for (card in listOf("MIR *0007", "MIR •••• 0007", "MIR **0007", "MIR (**0007)")) {
            val right = Bank.evaluate("Pay 100 ₽ at SHOP\n$card · 900 ₽", rule)
            assertEquals(card, "SHOP", shop(right))
            assertEquals(card, Bank.mir, right.proposal!!.primary.cardId)
            val last = Bank.evaluate("₽250 with $card", Bank.rule("{booked} with {card}"))
            assertEquals("$card ${last.openPoints}", Outcome.COMPLETE, last.outcome)
            assertEquals(card, Bank.mir, last.proposal!!.primary.cardId)
        }
        for (card in listOf("MIR *0008", "MIR •• 0008", "MIR (*0008)", "flex *0008")) {
            val result = Bank.evaluate("Pay 100 ₽ at SHOP\n$card · 900 ₽", rule)
            assertReview(result, Reason.UNKNOWN_NAME, Value.CARD)
            assertNull(card, result.proposal!!.primary.accountId)
        }
        val shop = Bank.rule("Pay {booked} {card} {merchant}", values = Values(TransactionType.EXPENSE))
        assertEquals("SHOP 1234", shop(Bank.evaluate("Pay 100 ₽ MIR *0007 SHOP 1234", shop)))
        assertReview(Bank.evaluate("Pay 100 ₽ MIR *0008 SHOP 1234", shop), Reason.UNKNOWN_NAME, Value.CARD)
    }

    @Test
    fun `a name may end in stars`() {
        val mir = Bank.catalog.cards.getValue(Bank.mir)
        val catalog = Bank.catalog.copy(cards = Bank.catalog.cards + (Bank.mir to mir.copy(aliases = listOf("4276*"))))
        val named = Bank.evaluate("Card 4276*: 100 ₽", Bank.rule("Card {card}: {booked}"), catalog = catalog)
        assertEquals("100", amount(named))
        assertEquals(Bank.mir, named.proposal!!.primary.cardId)
        for (card in listOf("427600******", "4276 **** ****", "4276 **** **** 1234")) {
            val result = Bank.evaluate("Card $card 100 ₽", Bank.rule("Card {card} {booked}"))
            assertReview(result, Reason.UNKNOWN_NAME, Value.CARD)
            assertEquals(card, 100, result.proposal!!.primary.money.amount!!.toInt())
        }
    }

    @Test
    fun `a shop takes nothing of the amount beside it or of another line`() {
        for ((template, text) in listOf(
            "Pay: {booked}\n{merchant}" to "Pay: 1 200 ₽.\nTEA ROOM",
            "Pay: {booked}\n{merchant}" to "Pay: 1 200 руб.\nTEA ROOM",
            "Pay: {booked} {merchant}" to "Pay: 1 200 руб. TEA ROOM",
            "Pay: {booked} {merchant}" to "Pay: RUB 1 200 TEA ROOM",
            "{merchant}\n{booked}" to "TEA ROOM\n1 200 ₽",
        )) {
            val rule = Bank.rule(template).copy(currencyTokens = mapOf("₽" to Bank.rub, "руб" to Bank.rub))
            assertEquals(text, "TEA ROOM", shop(Bank.evaluate(text, rule)))
        }
    }

    @Test
    fun `a wording that is not used hides no amount`() {
        val rule = Bank.rule("Pay {booked}", "Pay {booked} at {merchant}")
        val result = Bank.evaluate("Pay 100 ₽ at SHOP. Fee 30 ₽", rule)
        assertReview(result, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        assertNull(result.proposal!!.primary.money.amount)
        for ((template, text) in listOf(
            "Pay {booked} at {merchant}" to "Pay 100 ₽ at SHOP. Fee 30 ₽",
            "Pay {booked} from {account}" to "Pay 100 ₽ from Black. Fee 30 ₽",
            "Pay {booked} by {card}" to "Pay 100 ₽ by flex. Fee 30 ₽",
        )) {
            val other = Bank.evaluate(text, wordings(Bank.template("Pay {booked}"), Bank.template(template)))
            assertReview(other, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
            assertNull(text, other.proposal!!.primary.money.amount)
        }
        // The one for the amount alone also fits on the date, up to the next amount.
        val dated = wordings(Bank.template("Pay {booked} at {merchant} {date}"), Bank.template("{booked}"))
        assertEquals("OZON", shop(Bank.evaluate("Pay 100 ₽ at OZON 22.12.2026", dated)))
        val left = Bank.evaluate("Pay 100 ₽ at OZON 22.12.2026. 900 ₽ left", dated)
        assertReview(left, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
    }

    @Test
    fun `an amount with one decimal is no date`() {
        for (text in listOf("Pay 25.9 ₽. Balance 900 ₽", "Pay 1 000 ₽. Fee 30.5 ₽", "Ride 28.5 ₽ 22.12")) {
            assertReview(Bank.evaluate(text, Bank.rule("{booked}")), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        }
        assertEquals("28.5", amount(Bank.evaluate("Ride 28.5 ₽ 22.12.2026 14:05", Bank.rule("{booked}"))))
        val dated = wordings(Bank.template("Ride {booked} {date}"), Bank.template("{booked}"))
        assertEquals("28.5", amount(Bank.evaluate("Ride 28.5 ₽ 22.12", dated)))
    }

    @Test
    fun `a match on a time hides none of the amounts in it`() {
        val rule = Bank.rule("{booked} {any}", values = Values(TransactionType.EXPENSE, account = Bank.dram))
        val result = Bank.evaluate("12:30 AMD 5 400.00 SAS MARKET\nAvailable 120 000.00 AMD", rule)
        assertReview(result, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        assertNull(result.proposal!!.primary.money.amount)
    }

    @Test
    fun `a number like a day and month behind the word of the wording is an amount`() {
        val rule = Bank.rule("Pay {booked} at {merchant}").copy(assumedCurrency = Bank.rub)
        for (text in listOf("Pay 5.10 to KFC\nPay 100 at OZON", "Pay 9.30 to KFC. Pay 12.40 at OZON")) {
            assertReview(Bank.evaluate(text, rule), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        }
        val fields = NotificationText(title = "t", text = "Pay 100 at OZON", bigText = "Pay 5.10 to KFC")
        assertReview(Bank.evaluate(Bank.event(fields = fields), rule), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        // Unless a wording reads it as a date.
        val dated = wordings(Bank.template("Pay {date}: {booked}"), Bank.template("Pay {booked}"))
            .copy(assumedCurrency = Bank.rub)
        assertEquals("250", amount(Bank.evaluate("Pay 22.12: 250", dated)))
    }

    @Test
    fun `an amount in the place of a date asks for review`() {
        for ((template, text) in listOf(
            "Pay {booked} at {merchant} {date}" to "Pay 250 ₽ at OZON. Fee 5.10 ₽",
            "Pay {booked} at {merchant} {date}" to "Pay 250 ₽ at OZON. Fee RUB 5.10",
            "{date} {merchant} {booked}" to "Pay 5.10 ₽ at OZON. Balance 9 000 ₽",
        )) {
            val result = Bank.evaluate(text, Bank.rule(template))
            assertReview(result, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
            assertNull(text, result.proposal!!.primary.money.amount)
            assertTrue(text, result.openPoints.first().raw.any { "5.10" in it })
        }
        // So does the payment itself, whatever else reads it, if the shop has its currency.
        val payment = Bank.evaluate("Pay 5.10 ₽. OZON", Bank.rule("Pay {booked}", "{date} {merchant}"))
        assertReview(payment, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        // The currency is that of the amount in front, or ends a sentence, or a time tells what the date is.
        for ((template, text) in listOf(
            "Pay {booked} {date} {merchant}" to "Pay 250 ₽ 22.12 OZON",
            "{date} {merchant} {booked}" to "Account RUB. 22.12 OZON 250 ₽",
            "{date} {time} {merchant} {booked}" to "Account RUB 22.12 14:05 OZON 250 ₽",
            // {any} would have the bonus too if it went on to the date.
            "Pay {booked} at {merchant}. {any} {date}" to "Pay 250 ₽ at OZON. Bonus of 5.10 ₽ 22.12.2026",
        )) {
            assertEquals(text, "OZON", shop(Bank.evaluate(text, Bank.rule(template))))
        }
    }

    @Test
    fun `a word for a currency beside a date can be of the shop`() {
        val title = Read(setOf(SourceField.TITLE), listOf(Bank.template("Pay {booked}")))
        fun run(text: String, wording: String) = Bank.evaluate(
            Bank.event(fields = NotificationText(title = "Pay 900 ₽", text = text)),
            Bank.rule(values = Values(TransactionType.EXPENSE)).copy(
                currencyTokens = mapOf("₽" to Bank.rub, "р" to Bank.rub),
                reads = listOf(title, Bank.read(wording)),
                defaults = listOf(Bank.default(Bank.blackCard)),
            ),
        )
        val wording = "{date} {merchant}. Card {card}"
        for (name in listOf("OZON", "TOP SHOP", "EURO SPAR", "Рубль Бум", "Лира", "KZT TRAVEL", "Р. Иванов", "р-н Южный")) {
            val result = run("22.12 $name. Card MIR", wording)
            assertEquals(name, shop(result))
            assertEquals(name, Bank.black, result.proposal!!.primary.accountId)
        }
        assertEquals("ОБМЕН USD", shop(run("ОБМЕН USD 22.12", "{merchant} {date}")))
        // If it can be an amount the result asks, with all that the wording reads.
        for (name in listOf("RUB", "₽ OZON", "р. OZON", "RUB at OZON")) {
            val result = run("5.10 $name. Card MIR", wording)
            assertReview(result, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
            assertEquals(name, result.proposal!!.merchant)
            assertEquals(name, Bank.black, result.proposal.primary.accountId)
        }
    }

    @Test
    fun `a date that can be an amount does not leave the text to a later wording`() {
        val rule = wordings(
            Bank.template("Pay {booked}. {any} {date} {merchant} card {card}"),
            Bank.template("Pay {booked}. {any}"),
        ).copy(values = Values(TransactionType.EXPENSE), defaults = listOf(Bank.default(Bank.blackCard)))
        for ((text, outcome) in listOf(
            "Pay 540 ₽. Account ₽ 22.12 OZON card MIR" to Outcome.REVIEW,
            "Pay 540 ₽. Account ₽ 22.12.2026 OZON card MIR" to Outcome.COMPLETE,
        )) {
            val result = Bank.evaluate(text, rule)
            assertEquals("$text ${result.openPoints}", outcome, result.outcome)
            assertEquals(text, "OZON", result.proposal!!.merchant)
            assertEquals(text, Bank.black, result.proposal.primary.accountId)
        }
    }

    @Test
    fun `a wording that begins with a date is looked for behind an amount like one`() {
        val rule = Bank.rule("Pay {booked}", "{date} {merchant} card {card}", values = Values(TransactionType.EXPENSE))
            .copy(defaults = listOf(Bank.default(Bank.blackCard)))
        for (sum in listOf("900", "915.10", "1 205.10")) {
            val result = Bank.evaluate("Pay $sum ₽. 22.12 OZON card MIR", rule)
            assertEquals(sum, "OZON", shop(result))
            assertEquals(sum, Bank.black, result.proposal!!.primary.accountId)
        }
        assertReview(Bank.evaluate("Pay 5.10 ₽. 22.12 OZON card MIR", rule), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
    }

    @Test
    fun `a date or time does not begin inside a number of the shop`() {
        fun shopOf(wording: String, line: String) =
            shop(Bank.evaluate("$line\nTotal 250 ₽", Bank.rule(wording, "Total {booked}")))
        for (name in listOf("BAR 7.77", "LENINA 12/345", "MTS 8-800-250-0890")) {
            for (date in listOf("22.12", "22.12.2026")) {
                assertEquals(name, name, shopOf("{merchant} {date}", "$name $date"))
            }
        }
        assertEquals("MODELI 1:144", shopOf("{merchant} {time}", "MODELI 1:144 14:05"))
        // A letter may follow it.
        assertEquals("OZON", shopOf("{date}{merchant}", "22.12.2026OZON"))
        assertEquals("250", amount(Bank.evaluate("22.12T14:05 250 ₽", Bank.rule("{date}T{time} {booked}"))))
    }

    @Test
    fun `a shop on the line above the amount keeps its words before and behind a number`() {
        for (name in listOf("MAGNIT 1234 MOSKVA RUS", "KFC 24", "WOK 24 HOURS BAR", "OZON")) {
            assertEquals(name, shop(Bank.evaluate("Purchase\n$name\n739 ₽", Bank.rule("{merchant}\n{booked}"))))
        }
        val before = Bank.evaluate("Balance 5 000 ₽\n739 ₽", Bank.rule("{merchant}\n{booked}"))
        assertReview(before, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
    }

    @Test
    fun `a shop does not begin with the mark that parts it from the amount`() {
        for (mark in listOf("-", "—", "·", ",", "|")) {
            val text = "Pay 100 ₽ $mark OZON"
            val plain = Bank.evaluate(text, Bank.rule("Pay {booked} {merchant}"))
            assertEquals("$text ${plain.openPoints}", Outcome.REVIEW, plain.outcome)
            assertNull(text, plain.proposal!!.merchant)
            val both = wordings(Bank.template("Pay {booked} {merchant}"), Bank.template("Pay {booked} $mark {merchant}"))
            assertEquals(text, "OZON", shop(Bank.evaluate(text, both)))
        }
        for (mark in listOf("-", "·", "***", "!")) {
            assertNull(mark, shop(Bank.evaluate("Pay 100 ₽ $mark", Bank.rule("Pay {booked} {merchant}"))))
        }
        for (name in listOf(".kz SHOP", "*0007", "«OZON»", "-20% SHOP")) {
            assertEquals(name, shop(Bank.evaluate("Pay 100 ₽ $name", Bank.rule("Pay {booked} {merchant}"))))
        }
    }

    @Test
    fun `the dot of an abbreviation is not the start of a shop`() {
        val abbreviated = mapOf("руб" to Bank.rub, "$" to Bank.usd)
        for (option in listOf(Bank.template("Pay {booked}{merchant}"), Bank.regex("Pay (?P<booked>\\d+) (?P<merchant>.+)"))) {
            val rule = wordings(option).copy(currencyTokens = abbreviated)
            assertEquals("АЗС 77", shop(Bank.evaluate("Pay 5 руб. АЗС 77", rule)))
            assertNull(shop(Bank.evaluate("Pay 5 руб.", rule)))
        }
        val unclear = Bank.evaluate(
            "Pay $12.50 250 руб. SPAR", Bank.rule("{booked} {merchant}").copy(currencyTokens = abbreviated),
        )
        assertReview(unclear, Reason.INVALID_NUMBER, Value.BOOKED)
        assertEquals("SPAR", unclear.proposal!!.merchant)
    }

    @Test
    fun `a second amount with a letter for thousands is seen`() {
        for (fee in listOf("3K RUB", "3К ₽", "2M ₽")) {
            val result = Bank.evaluate("Pay 100 ₽. Fee $fee", Bank.rule("Pay {booked}"))
            assertReview(result, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        }
        assertEquals("100", amount(Bank.evaluate("Pay 100 ₽ at SHOP 24M", Bank.rule("Pay {booked}"))))
    }

    @Test
    fun `a name behind an amount without a currency is looked up`() {
        val card = Bank.evaluate("Pay 100 MIR", Bank.rule("Pay {booked} {card}", values = Values(TransactionType.EXPENSE)))
        assertReview(card, Reason.UNKNOWN_CURRENCY, Value.BOOKED)
        assertEquals(Bank.mir, card.proposal!!.primary.cardId)
        assertEquals(Bank.black, card.proposal.primary.accountId)
        val account = Bank.evaluate(
            "Pay 100 Black Card", Bank.rule("Pay {booked} {account}", values = Values(TransactionType.EXPENSE)),
        )
        assertReview(account, Reason.UNKNOWN_CURRENCY, Value.BOOKED)
        assertEquals(Bank.blackCard, account.proposal!!.primary.accountId)
    }

    @Test
    fun `an empty place for a name quotes nothing`() {
        val rule = Bank.rule("Pay {booked} {card} at {merchant}", values = Values(TransactionType.EXPENSE))
        val point = Bank.evaluate("Pay 100 ₽  at SHOP", rule).openPoints.single { it.value == Value.CARD }
        assertEquals(Reason.UNKNOWN_NAME, point.reason)
        assertEquals(emptyList<String>(), point.raw)
    }

    @Test
    fun `a word that only the group of an amount holds does not join two operations`() {
        fun assertTwo(text: String, vararg reads: Read) {
            val result = Bank.evaluate(text, Bank.rule().copy(reads = reads.toList()))
            assertReview(result, Reason.SEVERAL_OPERATIONS, Value.BOOKED)
            assertReview(result, Reason.SEVERAL_OPERATIONS, Value.ORIGINAL)
        }
        for (text in listOf("Pay RUB 900 Refund 10 USD", "Pay 900 RUB Refund 10 USD", "Refund USD 10 Pay 900 RUB")) {
            assertTwo(text, Bank.read("Pay {booked}"), Bank.read("Refund {original}"))
            assertTwo(text, Bank.read(Bank.template("Pay {booked}"), Bank.template("Refund {original}")))
        }
        assertTwo("Pay 900 ₽ CASH 10 USD back", Bank.read("Pay {booked} CASH"), Bank.read("{original} back"))
    }

    @Test
    fun `a field that no wording fits may only repeat what another one gives`() {
        val rule = Bank.rule("Pay {booked} at {merchant}. Balance {any}")
        fun outcome(short: String) = Bank.evaluate(
            Bank.event(
                fields = NotificationText(title = "t", text = short, bigText = "Pay 200 ₽ at SHOP. Balance 900 ₽"),
            ),
            rule,
        )
        for (short in listOf(
            "Pay 100 ₽", "Pay 100 ₽, card *0007", "Pay 200 $", "Pay 200 ₽. Fee 30 ₽", "Pay 200 ₽. Pay 200 ₽",
            "Pay 200 ₽. Balance 800 ₽",
        )) {
            assertReview(outcome(short), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        }
        for (short in listOf(
            "Pay 200 ₽", "Pay RUB 200.00", "Pay 200 ₽, card *0007", "Pay 200 ₽. Balance 900 ₽", "Pay 200 ₽ on 22.12",
        )) {
            assertEquals(short, "SHOP", shop(outcome(short)))
        }
    }

    @Test
    fun `a word behind the amount is no currency in a field that no wording fits`() {
        val rule = Bank.rule("Pay {booked} at {merchant}. Balance {any}").copy(assumedCurrency = Bank.rub)
        fun outcome(long: String) = Bank.evaluate(
            Bank.event(
                fields = NotificationText(title = "t", text = "Pay 250 at SHOP. Balance 1 250", bigText = "$long\nBalance 1 250"),
            ),
            rule,
        )
        assertEquals("SHOP", shop(outcome("Pay 250 at SHOP")))
        for (long in listOf("Pay 300 at SHOP", "Pay 250 GEL", "Pay 250 zł")) {
            assertReview(outcome(long), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        }
    }

    @Test
    fun `an amount like a day and month before a date is seen in a field that no wording fits`() {
        fun outcome(long: String) = Bank.evaluate(
            Bank.event(fields = NotificationText(title = "t", text = "Pay 5.10 ₽ at SHOP", bigText = long)),
            Bank.rule("Pay {booked} at {merchant}"),
        )
        assertReview(outcome("Pay 7.10 ₽ 22.12 SHOP"), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        assertEquals("SHOP", shop(outcome("Pay 5.10 ₽ 22.12 SHOP")))
    }

    @Test
    fun `a field that no wording fits may not name another currency than the assumed one`() {
        val rule = Bank.rule("Pay {booked} at {merchant}").copy(assumedCurrency = Bank.rub)
        fun outcome(short: String) = Bank.evaluate(
            Bank.event(fields = NotificationText(title = "t", text = short, bigText = "Card *0007. Pay 200 at SHOP")), rule,
        )
        assertReview(outcome("Pay USD 200"), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        for (short in listOf("Pay 200", "Pay RUB 200", "Pay 200 ₽")) assertEquals(short, "SHOP", shop(outcome(short)))
    }

    @Test
    fun `a second payment without a currency is seen in a field that no wording fits`() {
        val rule = Bank.rule("Pay {booked} at {merchant}")
        fun outcome(short: String) = Bank.evaluate(
            Bank.event(fields = NotificationText(title = "t", text = short, bigText = "Pay 1 250 ₽ at SHOP")), rule,
        )
        assertReview(outcome("Pay 1 250 ₽, pay 300"), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        assertEquals("SHOP", shop(outcome("Pay 1 250 ₽, pay")))
    }

    @Test
    fun `a date is no other amount in a field that no wording fits`() {
        val rule = Bank.rule("Pay {booked} {date} {merchant}")
        fun outcome(short: String) = Bank.evaluate(
            Bank.event(
                fields = NotificationText(title = "t", text = short, bigText = "Card *0007\nPay RUB 250.00 22.12.26 SHOP"),
            ),
            rule,
        )
        for (short in listOf("Pay RUB 250.00 22.12.26", "Pay RUB 250.00 22.12", "Pay 250.00 RUB 22.12.26", "Pay 22.12.2026")) {
            assertEquals(short, "SHOP", shop(outcome(short)))
        }
        for (short in listOf("Pay RUB 251.00 22.12.26", "Pay USD 250.00 22.12.26", "Pay RUB 250.00 22.12.26. Fee RUB 5")) {
            assertReview(outcome(short), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        }
    }

    @Test
    fun `spaces in a name count as in a wording`() {
        val rule = Bank.rule("From {account}: {booked}", values = Values(TransactionType.EXPENSE))
        val result = Bank.evaluate("From Black  Card: 100 ₽", rule)
        assertEquals("${result.openPoints}", Outcome.COMPLETE, result.outcome)
        assertEquals(Bank.blackCard, result.proposal!!.primary.accountId)
    }

    @Test
    fun `a longer name is seen behind more spaces and where it holds the next word of the wording`() {
        for ((template, text) in listOf(
            "From {account} {merchant}: {booked}" to "From Black  Card SHOP: 100 ₽",
            "From {account} card {merchant}: {booked}" to "From Black Card SHOP: 100 ₽",
        )) {
            val result = Bank.evaluate(text, Bank.rule(template, values = Values(TransactionType.EXPENSE)))
            assertReview(result, Reason.AMBIGUOUS_NAME, Value.ACCOUNT)
            assertNull(text, result.proposal!!.primary.accountId)
        }
    }

    @Test
    fun `a longer name that ends before the wording goes on or on another line is not meant`() {
        for ((template, text) in listOf(
            "From {account} card: {booked}" to "From Black card: 100 ₽",
            "From {account}\n{merchant}: {booked}" to "From Black\nCard Shop: 100 ₽",
            "From {account}\nCard {card}: {booked}" to "From Black\nCard flex: 100 ₽",
        )) {
            val result = Bank.evaluate(text, Bank.rule(template, values = Values(TransactionType.EXPENSE)))
            assertEquals("$text ${result.openPoints}", Outcome.COMPLETE, result.outcome)
            assertEquals(text, Bank.black, result.proposal!!.primary.accountId)
        }
    }

    @Test
    fun `spaces at the end of a wording also fit the end of the line`() {
        for (template in listOf("Pay {booked} at {merchant} ", "Pay {booked} at {merchant}  ")) {
            assertEquals("Tea Room", shop(Bank.evaluate("Pay 100 ₽ at Tea Room", Bank.rule(template))))
        }
        for (space in listOf(" ", "  ", "\u00a0")) {
            val marked = Bank.rule("Pay {booked} at {merchant}.$space")
            for (text in listOf("Pay 100 ₽ at Tea Room.", "Pay 100 ₽ at Tea Room. Thanks", "Pay 100 ₽ at Tea Room.\nThanks")) {
                assertEquals(text, "Tea Room", shop(Bank.evaluate(text, marked)))
            }
            // The space says that the first stop is not meant.
            assertEquals("OZON.RU", shop(Bank.evaluate("Pay 100 ₽ at OZON.RU. Thanks", marked)))
            val result = Bank.evaluate("Refund 100 ₽ done", wordings(
                Bank.template("Refund {booked} done$space").copy(type = TransactionType.INCOME),
                Bank.template("{booked}").copy(type = TransactionType.EXPENSE),
                values = Values(account = Bank.black),
            ))
            assertEquals(TransactionType.INCOME, result.proposal!!.type)
        }
    }

    @Test
    fun `a line to skip may have more spaces than its words`() {
        val rule = Bank.rule("{booked}").copy(ignoredLines = listOf("Balance  now"))
        for (line in listOf("Balance now 900 ₽", "Balance   now 900 ₽")) {
            val result = Bank.evaluate("Pay 100 ₽\n$line", rule)
            assertEquals("$line ${result.openPoints}", Outcome.COMPLETE, result.outcome)
        }
    }

    @Test
    fun `a line that is skipped despite its spaces gives no amount`() {
        val rule = Bank.rule("{booked}").copy(ignoredLines = listOf("Balance on card"))
        val result = Bank.evaluate("Pay at SHOP\nBalance  on card 900 ₽", rule)
        assertEquals(Outcome.REVIEW, result.outcome)
        assertNull(result.proposal!!.primary.money.amount)
    }

    @Test
    fun `a sign that means two currencies gives none`() {
        val rule = Bank.rule("Pay {booked}").copy(currencyTokens = mapOf("$" to Bank.usd, "$\u200e" to Bank.rub))
        assertReview(Bank.evaluate("Pay 100 $", rule), Reason.UNKNOWN_CURRENCY, Value.BOOKED)
    }

    @Test
    fun `an emoji with a skin tone beside an amount`() {
        for (text in listOf("Pay 250 ₽\uD83D\uDC4D\uD83C\uDFFD", "Pay \uD83D\uDC4B\uD83C\uDFFB250 ₽")) {
            val result = Bank.evaluate(text, Bank.rule("Pay {any}{booked}"))
            assertEquals("$text ${result.openPoints}", Outcome.COMPLETE, result.outcome)
        }
    }

    @Test
    fun `an expense keeps its account if the receiver has the same name`() {
        val rule = Bank.rule("Pay {booked} to {toAccount}")
        val result = Bank.evaluate("Pay 100 ₽ to Black", rule)
        assertReview(result, Reason.NOT_A_TRANSFER, Value.TO_ACCOUNT)
        assertEquals(Bank.black, result.proposal!!.primary.accountId)
    }

    @Test
    fun `a number with a sign behind that of a shop asks for review also with an assumed currency`() {
        val rule = Bank.rule("{merchant} {booked}").copy(assumedCurrency = Bank.rub, signGivesType = true)
        for (text in listOf("COFFEE 1234 -540,50", "COFFEE 1234 −540", "COFFEE 24 +99")) {
            val result = Bank.evaluate(text, rule)
            assertReview(result, Reason.AMBIGUOUS_NAME_END, Value.BOOKED)
            assertNull(text, result.proposal!!.primary.money.amount)
        }
        assertEquals("COFFEE", shop(Bank.evaluate("COFFEE -540,50", rule)))
        assertEquals("COFFEE", shop(Bank.evaluate("COFFEE 540", rule)))
    }

    @Test
    fun `an amount in the own words of a country is seen`() {
        for (fee in listOf("30 դրամ", "30 դր.", "30 др.", "30 ლარი", "30 теңге", "30 р.", "30р", "30 RUR", "30 долл.")) {
            val rule = Bank.rule("Pay {booked}", values = Values(TransactionType.EXPENSE, account = Bank.dram))
            assertReview(Bank.evaluate("Pay 100 AMD. Fee $fee", rule), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        }
        val short = Bank.rule("Перевод {booked} р.").copy(assumedCurrency = Bank.rub)
        assertReview(Bank.evaluate("Перевод 5 000 р. Комиссия 50 р.", short), Reason.SEVERAL_OPERATIONS, Value.BOOKED)
        // The letter means roubles only behind a number, and not as an initial or in another abbreviation.
        for ((template, text) in listOf(
            "Перевод {booked} от {merchant}" to "Перевод 500 ₽ от Мария Р. 22.12.2026",
            "Перевод {booked}" to "Перевод 500 ₽ на карту *0007 Р. Иванов",
            "Перевод {booked}" to "Перевод 500 ₽, основание 15 р/с",
        )) {
            assertEquals(text, "500", amount(Bank.evaluate(text, Bank.rule(template))))
        }
        for (text in listOf("Pay 100 ₽ 50 тетри", "Pay 100 ₽ 50 լումա", "Pay 100 ₽ 50 pence")) {
            assertReview(Bank.evaluate(text, Bank.rule("Pay {booked}")), Reason.PARTIAL_NUMBER, Value.BOOKED)
        }
    }

    @Test
    fun `a second operation in the rest of a line is found`() {
        for (template in listOf("Pay {booked} at {merchant}", "Pay {booked} {any}")) {
            val rule = Bank.rule(template).copy(assumedCurrency = Bank.rub)
            val result = Bank.evaluate("Pay 100 ₽ at One. Pay 200 ₽ at Two", rule)
            assertEquals("$template ${result.openPoints}", Outcome.REVIEW, result.outcome)
            assertNull(result.proposal!!.primary.money.amount)
        }
    }

    @Test
    fun `of two institutions on one app, a default of one fills nothing`() {
        val catalog = Bank.catalog.copy(
            institutions = Bank.catalog.institutions +
                (Bank.other to Institution(Bank.other, "Other Bank", packages = setOf(Bank.APP))),
        )
        val first = Bank.rule("Pay {booked}", values = Values(TransactionType.EXPENSE))
            .copy(defaults = listOf(Bank.default()))
        val second = Bank.rule("Pay {booked}", number = 2, institution = Bank.other, values = Values(TransactionType.EXPENSE))
        val result = Bank.evaluate("Pay 100 ₽", first, second, catalog = catalog)
        assertReview(result, Reason.TWO_INSTITUTIONS)
        assertNull(result.proposal!!.primary.accountId)
        assertEquals(TransactionType.EXPENSE, result.proposal.type)
    }

    @Test
    fun `booked and original amounts from two rules are not put together`() {
        val first = Bank.rule("Paid {booked}")
        val second = Bank.rule("price {original}", number = 2, values = Values())
        val result = Bank.evaluate("Paid 100 ₽, price 100 ₽", first, second)
        assertEquals(Outcome.REVIEW, result.outcome)
        assertNull(result.proposal!!.primary.money.amount)
        val sameLine = Bank.evaluate(
            "Paid 100 ₽ 5 USD",
            Bank.rule("Paid {booked} {any}"),
            Bank.rule("Paid {any} ₽ {original}", number = 2, values = Values()),
        )
        assertReview(sameLine, Reason.MONEY_FROM_SEVERAL_RULES, Value.BOOKED)
    }

    @Test
    fun `another rule may repeat the money`() {
        val result = Bank.evaluate(
            "Pay 100 ₽",
            Bank.rule("Pay {booked}"),
            Bank.rule("{booked}", number = 2, values = Values()),
        )
        assertEquals("${result.openPoints}", Outcome.COMPLETE, result.outcome)
    }

    private val food = LookupItem(LookupKind.CATEGORY, "o", "1", "Food", direction = CategoryDirection.EXPENSE)
    private val fun_ = food.copy(externalId = "2", name = "Fun")
    private val list = LookupSnapshot("test", listOf(food, fun_))

    private fun addition(category: LookupItem) = Rule(
        id = Bank.ruleId(9),
        name = "Category",
        institutionId = Bank.id,
        packageName = Bank.APP,
        purpose = Purpose.ADDITION,
        all = listOf(Condition(setOf(SourceField.FOUND_MERCHANT), ConditionTest.EQUALS, listOf("Cafe"))),
        values = Values(category = list.ref(category)),
    )

    @Test
    fun `an addition does not take a shop in doubt for none`() {
        fun addition(all: Condition, none: List<Condition> = emptyList()) = Bank.rule(
            number = 9, values = Values(description = "Cash"), conditions = listOf(all),
        ).copy(purpose = Purpose.ADDITION, none = none, currencyTokens = emptyMap())
        val shop = setOf(SourceField.FOUND_MERCHANT)
        val absent = addition(Condition(shop, ConditionTest.ABSENT))
        val except = addition(
            Condition(Bank.BODY, ConditionTest.PRESENT),
            listOf(Condition(shop, ConditionTest.CONTAINS, listOf("TEA"))),
        )
        val rule = Bank.rule("Pay {booked} {merchant} {card}")
        for (other in listOf(absent, except)) {
            val doubt = Bank.evaluate("Pay 250 ₽ TEA ROOM *0099", rule, other)
            assertReview(doubt, Reason.AMBIGUOUS_NAME_END, Value.MERCHANT)
            assertNull(doubt.proposal!!.description)
        }
        val none = Bank.evaluate("Pay 250 ₽", Bank.rule("Pay {booked}"), absent)
        assertEquals("250", amount(none))
        assertEquals("Cash", none.proposal!!.description)
    }

    @Test
    fun `an addition gives a category to a found merchant`() {
        val result = Bank.evaluate(
            Bank.event("Pay 100 ₽ at Cafe"),
            Bank.rule("Pay {booked} at {merchant}"),
            addition(food),
            lookups = LookupState.Available(list),
        )
        assertEquals("${result.openPoints}", Outcome.COMPLETE, result.outcome)
        assertEquals("1", result.proposal!!.category!!.externalId)
        assertEquals(listOf(Bank.ruleId(1), Bank.ruleId(9)), result.matched)
    }

    @Test
    fun `a category of the rule against one of an addition is a conflict`() {
        val rule = Bank.rule(
            "Pay {booked} at {merchant}",
            values = Values(TransactionType.EXPENSE, account = Bank.black, category = list.ref(fun_)),
        )
        val result = Bank.evaluate(
            Bank.event("Pay 100 ₽ at Cafe"), rule, addition(food), lookups = LookupState.Available(list),
        )
        assertReview(result, Reason.CONFLICT, Value.CATEGORY)
        assertNull(result.proposal!!.category)
    }

    @Test
    fun `a card with two accounts and no currency takes neither the default nor the amount`() {
        val rule = Bank.rule("Pay {booked}", values = Values(TransactionType.EXPENSE))
            .copy(reads = listOf(Bank.read("Pay {booked}"), Bank.read("Card {card}.")), defaults = listOf(Bank.default()))
        val result = Bank.evaluate("Card flex. Pay 1 000", rule)
        assertReview(result, Reason.NOT_ONE_ACCOUNT_FOR_CARD, Value.ACCOUNT)
        assertNull(result.proposal!!.primary.accountId)
        assertNull(result.proposal.primary.money.amount)
    }

    @Test
    fun `every kind of broken reference asks for review`() {
        val gone = AccountId("39000000-0000-0000-0000-000000000000")
        val goneCard = CardId("49000000-0000-0000-0000-000000000000")
        val goneCurrency = CurrencyId("29000000-0000-0000-0000-000000000000")
        val base = Bank.rule("Pay {booked}")
        val transfer = Values(TransactionType.TRANSFER, account = Bank.black, toAccount = Bank.blackCard)
        val broken = mapOf(
            "account" to base.copy(values = base.values.copy(account = gone)),
            "account elsewhere" to base.copy(values = base.values.copy(account = Bank.elsewhere)),
            "card" to base.copy(values = base.values.copy(card = goneCard)),
            "destination" to base.copy(values = transfer.copy(toAccount = gone), sameAmountOnBothSides = true),
            "destination card" to base.copy(values = transfer.copy(toCard = goneCard), sameAmountOnBothSides = true),
            "default" to base.copy(defaults = listOf(Bank.default(gone))),
            "default condition" to base.copy(defaults = listOf(Bank.default(Bank.black, onlyIfDestination = gone))),
            "currency sign" to base.copy(currencyTokens = base.currencyTokens + ("x" to goneCurrency)),
            "assumed currency" to base.copy(assumedCurrency = goneCurrency),
            "booked condition" to base.copy(reads = listOf(Bank.read(Bank.template("Pay {booked}", goneCurrency)))),
        )
        for ((name, rule) in broken) {
            val result = Bank.evaluate("Pay 100 ₽", rule)
            assertEquals(name, Outcome.REVIEW, result.outcome)
            assertTrue("$name ${result.openPoints}", result.openPoints.any { it.reason == Reason.BROKEN_REFERENCE })
        }
    }

    @Test
    fun `a broken currency condition never lets a later option take its place`() {
        val goneCurrency = CurrencyId("29000000-0000-0000-0000-000000000000")
        val rule = Bank.rule("unused").copy(
            reads = listOf(
                Bank.read(Bank.template("Pay {booked}", goneCurrency), Bank.template("Pay {original}")),
            ),
        )
        val result = Bank.evaluate("Pay 100 ₽", rule)
        assertEquals(Outcome.REVIEW, result.outcome)
        assertNull(result.proposal!!.original.amount)
    }

    @Test
    fun `an archived target asks for review`() {
        fun archived(change: FinanceCatalog.() -> FinanceCatalog) = Bank.evaluate(
            "Pay 100 ₽", Bank.rule("Pay {booked}"), catalog = Bank.catalog.change(),
        )
        assertReview(archived { setAccountArchived(Bank.black, true) }, Reason.BROKEN_REFERENCE, Value.ACCOUNT)
    }

    @Test
    fun `the only rule unreadable is an error`() {
        val rules = CompiledRules.of(emptyList(), listOf(Bank.id))
        val result = evaluate(Bank.event("Pay 100 ₽"), rules, Bank.catalog, true, LookupState.NotConfigured)
        assertEquals(Outcome.ERROR, result.outcome)
        assertEquals(ErrorReason.UNREADABLE_RULE, result.error)
    }

    @Test
    fun `an unreadable rule stops its own institution and one of no known institution all`() {
        fun outcome(unreadable: List<skobkin.bankrobber.finance.InstitutionId?>) = evaluate(
            Bank.event("Pay 100 ₽"), CompiledRules.of(listOf(Bank.rule("Pay {booked}")), unreadable),
            Bank.catalog, true, LookupState.NotConfigured,
        ).outcome
        assertEquals(Outcome.COMPLETE, outcome(listOf(Bank.other)))
        assertEquals(Outcome.ERROR, outcome(listOf(null)))
    }

    @Test
    fun `an unreadable rule of an institution the catalog lacks may be an exclusion of any`() {
        val exclusion = Rule(
            id = Bank.ruleId(3), name = "Declined", institutionId = Bank.id, packageName = Bank.APP,
            purpose = Purpose.EXCLUSION, all = listOf(Bank.contains("declined")),
        )
        val pay = Bank.rule("Pay {booked}")
        assertEquals(Outcome.EXCLUDED, Bank.evaluate("Pay 100 ₽ declined", pay, exclusion).outcome)
        // The same exclusion, unreadable and with a damaged ID that still looks like one.
        val damaged = skobkin.bankrobber.finance.InstitutionId("11000000-0000-0000-0000-00000000000f")
        val rules = CompiledRules.of(listOf(pay), listOf(damaged))
        val result = evaluate(Bank.event("Pay 100 ₽ declined"), rules, Bank.catalog, true, LookupState.NotConfigured)
        assertEquals(ErrorReason.UNREADABLE_RULE, result.error)
    }

    @Test
    fun `an incomplete catalog is an error even without any rule`() {
        val result = evaluate(
            Bank.event("Pay 100 ₽"), CompiledRules.of(emptyList()), Bank.catalog, false, LookupState.NotConfigured,
        )
        assertEquals(ErrorReason.INCOMPLETE_CATALOG, result.error)
    }

    @Test
    fun `an exclusion of one institution against an operation of another asks for review`() {
        val catalog = Bank.catalog.copy(
            institutions = Bank.catalog.institutions +
                (Bank.other to Institution(Bank.other, "Other Bank", packages = setOf(Bank.APP))),
        )
        val exclusion = Rule(
            id = Bank.ruleId(3), name = "Declined", institutionId = Bank.other, packageName = Bank.APP,
            purpose = Purpose.EXCLUSION, all = listOf(Bank.contains("declined")),
        )
        val result = Bank.evaluate("Pay 100 ₽ declined", Bank.rule("Pay {booked}"), exclusion, catalog = catalog)
        assertReview(result, Reason.EXCLUDED_BY_OTHER_INSTITUTION)
        assertEquals(listOf(Bank.ruleId(3)), result.excluding)
    }

    @Test
    fun `absent holds only if none of the fields has text`() {
        val absent = Condition(setOf(SourceField.TEXT, SourceField.SUB_TEXT), ConditionTest.ABSENT)
        val rule = Bank.rule(
            conditions = listOf(Condition(setOf(SourceField.TITLE), ConditionTest.PRESENT), absent),
        )
        fun outcome(fields: NotificationText) = Bank.evaluate(Bank.event(fields = fields), rule).outcome
        assertEquals(Outcome.UNMATCHED, outcome(NotificationText(title = "t", subText = "s")))
        assertEquals(Outcome.UNMATCHED, outcome(NotificationText(title = "t", text = "s")))
        assertEquals(Outcome.REVIEW, outcome(NotificationText(title = "t", text = " ", subText = "")))
    }

    @Test
    fun `any mark or form of the word leaves a currency beside the amount one`() {
        val rule = Bank.rule("{merchant} · {booked}").copy(assumedCurrency = Bank.rub)
        for (text in listOf("SHOP · 25 · USD", "SHOP · 25 | USD", "SHOP · 25 — USD", "SHOP · 25 «USD»", "SHOP · 25 • $")) {
            val result = Bank.evaluate(text, rule)
            assertReview(result, Reason.NO_CURRENCY, Value.BOOKED)
            assertNull(text, result.proposal!!.primary.money.amount)
        }
        assertEquals("SHOP", shop(Bank.evaluate("SHOP · 25", rule)))
        // A word behind it can be the start of a shop, but not all of one.
        val behind = Bank.rule("{booked} · {merchant}").copy(assumedCurrency = Bank.rub)
        assertEquals("TOP SHOP", shop(Bank.evaluate("25 · TOP SHOP", behind)))
        for (name in listOf("TOP", "TOP, SHOP", "USD", "USD SHOP", "EUR", "EUR · SHOP", "EUR, 22.12.2026", "EUR SHOP")) {
            assertReview(Bank.evaluate("25 · $name", behind), Reason.NO_CURRENCY, Value.BOOKED)
        }
        assertReview(Bank.evaluate("25 (EUR) SHOP", behind.copy(reads = Bank.rule("{booked} ({merchant})").reads)),
            Reason.NO_CURRENCY, Value.BOOKED)
        val word = Bank.rule(": {booked}").copy(assumedCurrency = Bank.rub)
        for (name in listOf("долларах", "драмах", "фунтах", "юанях", "гривнах", "лирах", "дирхамах")) {
            assertReview(Bank.evaluate("Сумма в $name: 25", word), Reason.NO_CURRENCY, Value.BOOKED)
        }
        assertEquals("25", amount(Bank.evaluate("Сумма в рублях: 25", word)))
        // Words that only look like one.
        val plain = Bank.rule("{booked}").copy(assumedCurrency = Bank.rub)
        for (text in listOf("Сума: 25", "Оплата ЖКХ и др. 25", "Театр драмы 25")) {
            assertEquals(text, "25", amount(Bank.evaluate(text, plain)))
        }
    }

    @Test
    fun `a currency in a bracket beside the amount keeps the assumed one out`() {
        for (text in listOf("Pay 100 (USD)", "Sum USD: 100")) {
            val rule = Bank.rule("{any} {booked}").copy(assumedCurrency = Bank.rub)
            val result = Bank.evaluate(text, rule)
            assertEquals(text, Outcome.REVIEW, result.outcome)
            assertNull(result.proposal!!.primary.money.amount)
        }
    }
}
