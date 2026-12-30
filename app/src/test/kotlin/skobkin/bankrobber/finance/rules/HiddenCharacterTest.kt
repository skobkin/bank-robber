package skobkin.bankrobber.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Card
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.NotificationText
import java.math.BigDecimal

/** A character that is not shown, inside a number or beside it. */
class HiddenCharacterTest {
    private val pay = Bank.rule("Pay {booked}")

    /** Zero width space, word joiner, soft hyphen, left to right mark. */
    private val hidden = listOf('\u200B', '\u2060', '\u00AD', '\u200E')

    private fun assertUnusable(result: Evaluation, value: Value) {
        val told = "${result.openPoints.map { "${it.reason} ${it.value}" }}"
        assertEquals(told, Outcome.REVIEW, result.outcome)
        assertEquals(told, 1, result.openPoints.count { it.reason == Reason.MALFORMED_NUMBER && it.value == value })
    }

    @Test
    fun `a hidden character inside a number leaves the amount open`() {
        for (char in hidden) {
            for (text in listOf("Pay 12${char}34 ₽", "Pay 1 2${char}34 ₽", "Pay RUB 12${char}${char}34")) {
                val result = Bank.evaluate(text, pay)
                assertUnusable(result, Value.BOOKED)
                assertNull(result.proposal!!.primary.money.amount)
            }
            val lines = NotificationText(title = "t", textLines = listOf("Hello", "Pay 12${char}34 ₽"))
            assertUnusable(Bank.evaluate(Bank.event(fields = lines), pay), Value.BOOKED)
        }
    }

    /** U+FE0F makes an emoji of the digit before it and is not shown itself; with U+20E3 it is a keycap. */
    @Test
    fun `an emoji mark between two digits leaves the amount open`() {
        val mark = "\uFE0F"
        val key = "\uFE0F\u20E3"
        for (template in listOf("Pay {booked}", "{any} {booked}", "{booked}", "{any}{booked}")) {
            val rule = Bank.rule(template)
            for (text in listOf(
                "Pay RUB 12${mark}34", "Pay RUB 1${mark}000", "Pay RUB 12$mark.50", "Pay RUB 1${key}2$key", "Pay RUB 1$mark 000",
                "Pay 12${mark}34 ₽", "Pay 12${mark}34",
            )) {
                for (used in listOf(rule, rule.copy(assumedCurrency = Bank.rub))) {
                    val result = Bank.evaluate(text, used)
                    val told = "$template $text ${result.openPoints.map { it.reason }}"
                    if (result.outcome != Outcome.UNMATCHED) {
                        assertEquals(told, Outcome.REVIEW, result.outcome)
                        assertNull(told, result.proposal!!.primary.money.amount)
                    }
                }
            }
        }
    }

    @Test
    fun `an emoji beside a complete amount changes nothing`() {
        val check = "\u2714\uFE0F"
        for (text in listOf(
            // The mark belongs to the emoji, not to a digit: unchanged.
            "Pay 250 ₽ $check", "Pay 250 ₽$check", "$check Pay 250 ₽", "Pay RUB 250 $check",
            // The mark stands behind the last digit, and no digit follows it: unchanged.
            "Pay RUB 250\uFE0F", "Pay RUB 250\uFE0F $check",
        )) {
            val result = Bank.evaluate(text, pay)
            assertEquals("$text ${result.openPoints.map { it.reason }}", Outcome.COMPLETE, result.outcome)
            assertEquals(text, 250, result.proposal!!.primary.money.amount!!.toInt())
        }
    }

    @Test
    fun `a hidden character in a name before the amount keeps the doubt where the name ends`() {
        fun named(vararg names: String) = Bank.catalog.copy(
            accounts = Bank.catalog.accounts + names.mapIndexed { at, name ->
                val id = AccountId("31000000-0000-0000-0000-00000000001$at")
                id to Account(id, Bank.id, name, Bank.rub)
            },
            cards = Bank.catalog.cards + names.mapIndexed { at, name ->
                val id = CardId("41000000-0000-0000-0000-00000000001$at")
                id to Card(id, Bank.id, name, accountIds = setOf(Bank.black))
            },
        )
        val expense = Values(TransactionType.EXPENSE)
        // With "Acc 12" alone "Acc 12 250" says it all, as it does without the character.
        val cases = listOf(
            named("Acc", "Acc 12") to listOf("2 250 ₽", "2 050 ₽"),
            named("Acc 12") to listOf("2 050 ₽"),
        )
        for ((catalog, rests) in cases) {
            for (template in listOf(
                "{account} {booked}", "From {account} {booked}", "{any} {account} {booked}", "{card} {booked}",
            )) {
                val rule = Bank.rule(template, values = expense)
                for (rest in rests) {
                    for (char in hidden) {
                        val text = (if (template.startsWith("From")) "From " else "") + "Acc 1$char$rest"
                        val result = Bank.evaluate(text, rule, catalog = catalog)
                        val told = "$template $text ${catalog.accounts.size} ${result.openPoints.map { it.reason }}"
                        assertEquals(told, Outcome.REVIEW, result.outcome)
                        assertNull(told, result.proposal!!.primary.money.amount)
                    }
                }
            }
        }
    }

    @Test
    fun `the other amounts too`() {
        val exchange = Bank.rule("Pay {original} ({booked})")
        val transfer = Bank.rule(
            "Move {received}",
            values = Values(TransactionType.TRANSFER, account = Bank.black, toAccount = Bank.blackCard),
        )
        for (char in hidden) {
            val original = Bank.evaluate("Pay 1${char}0 USD (900 ₽)", exchange)
            assertUnusable(original, Value.ORIGINAL)
            assertNull(original.proposal!!.original.amount)
            val received = Bank.evaluate("Move 12${char}34 ₽", transfer)
            assertUnusable(received, Value.RECEIVED)
            assertNull(received.proposal!!.destination.money.amount)
        }
    }

    @Test
    fun `a hidden character beside a number or in another value changes nothing`() {
        val byCard = Bank.rule("Card {card}. Pay {booked} at {merchant}")
        for (char in hidden) {
            for ((text, amount) in listOf(
                "Pay ${char}100 ₽$char" to 100,
                "Pay 100$char ₽" to 100,
                "Pay 1$char 234 ₽" to 1234,
                "Pay 1 ${char}234 ₽" to 1234,
            )) {
                val result = Bank.evaluate(text, pay)
                assertEquals("${result.openPoints.map { it.reason }}", Outcome.COMPLETE, result.outcome)
                assertEquals(0, BigDecimal(amount).compareTo(result.proposal!!.primary.money.amount))
            }
            val plain = Bank.evaluate("Card *0007. Pay 100 ₽ at Shop 24", byCard)
            val marked = Bank.evaluate("Card *00${char}07. Pay 100 ₽ at Shop 2${char}4", byCard)
            assertEquals(plain.outcome, marked.outcome)
            assertEquals(plain.openPoints.map { it.reason to it.value }, marked.openPoints.map { it.reason to it.value })
            assertEquals("Shop 24", marked.proposal!!.merchant)
        }
    }
}
