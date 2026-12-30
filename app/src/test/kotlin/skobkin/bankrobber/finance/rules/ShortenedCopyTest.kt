package skobkin.bankrobber.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.NotificationText
import java.math.BigDecimal

/** A field that is the beginning of another one, and says another amount. */
class ShortenedCopyTest {
    private val pay = Bank.rule("Pay {booked}")
    private val assumed = pay.copy(assumedCurrency = Bank.rub)
    private val body = listOf(SourceField.TEXT, SourceField.BIG_TEXT, SourceField.TEXT_LINES)

    private fun fields(vararg texts: Pair<SourceField, String>): NotificationText {
        val of = texts.toMap()
        return NotificationText(
            title = "Payment",
            text = of[SourceField.TEXT],
            bigText = of[SourceField.BIG_TEXT],
            textLines = of[SourceField.TEXT_LINES]?.split('\n'),
        )
    }

    /** [first] and [second] in every two fields of the body, each way round. */
    private fun placed(first: String, second: String) = body.flatMap { one ->
        body.filter { it != one }.map { other -> fields(one to first, other to second) }
    }

    private fun evaluate(fields: NotificationText, vararg rules: Rule) = Bank.evaluate(Bank.event(fields = fields), *rules)

    private fun assertConflict(fields: NotificationText, vararg amounts: String, rules: Array<Rule> = arrayOf(pay)) {
        val result = evaluate(fields, *rules)
        val told = "$fields ${result.openPoints.map { "${it.reason} ${it.value}" }}"
        assertEquals(told, Outcome.REVIEW, result.outcome)
        val point = result.openPoints.single { it.reason == Reason.CONFLICT }
        assertEquals(told, Value.BOOKED, point.value)
        assertEquals(
            told,
            amounts.map(::BigDecimal).map { it.stripTrailingZeros() }.toSet(),
            point.candidates.map { (it as Candidate.Amount).amount!!.stripTrailingZeros() }.toSet(),
        )
        val present = listOfNotNull(
            SourceField.TEXT.takeIf { fields.text != null },
            SourceField.BIG_TEXT.takeIf { fields.bigText != null },
            SourceField.TEXT_LINES.takeIf { fields.textLines != null },
        )
        assertEquals(told, present.toSet(), point.places.map { it.field }.toSet())
        assertNull(told, result.proposal!!.primary.money.amount)
    }

    private fun assertRead(fields: NotificationText, amount: String, rule: Rule = pay) {
        val result = evaluate(fields, rule)
        val told = "$fields ${result.openPoints.map { "${it.reason} ${it.value}" }}"
        assertEquals(told, Outcome.COMPLETE, result.outcome)
        assertEquals(told, 0, BigDecimal(amount).compareTo(result.proposal!!.primary.money.amount))
    }

    @Test
    fun `a shorter amount conflicts with the longer one`() {
        for (fields in placed("Pay RUB 10", "Pay RUB 100")) assertConflict(fields, "10", "100")
    }

    @Test
    fun `an amount without cents conflicts with the one with cents`() {
        for (fields in placed("Pay RUB 100", "Pay RUB 100.50")) assertConflict(fields, "100", "100.50")
    }

    @Test
    fun `the same value written with cents is no conflict`() {
        for (fields in placed("Pay RUB 100", "Pay RUB 100.00")) assertRead(fields, "100")
    }

    @Test
    fun `a text cut inside a number says nothing`() {
        for (short in listOf("Pay 1 0…", "Pay 1 0")) {
            for (fields in placed(short, "Pay 1 000 ₽ at Cafe")) {
                assertRead(fields, "1000")
                assertRead(fields, "1000", assumed)
            }
        }
    }

    @Test
    fun `a skipped balance line behind the same words is no conflict`() {
        val rule = pay.copy(ignoredLines = listOf("Balance"))
        for (fields in placed("Pay RUB 100", "Pay RUB 100\nBalance RUB 5 000")) assertRead(fields, "100", rule)
        for (fields in placed("Pay RUB 100\nBal", "Pay RUB 100\nBalance RUB 5 000")) assertRead(fields, "100", rule)
    }

    @Test
    fun `a short copy read by another wording adds nothing`() {
        val rule = Bank.rule(values = Values(TransactionType.EXPENSE, account = Bank.gold)).copy(
            reads = listOf(
                Bank.read(
                    Bank.template("Покупка: {original} ({booked})", onlyBookedIn = Bank.kzt),
                    Bank.template("Покупка: {original}"),
                ),
            ),
            currencyTokens = mapOf("₸" to Bank.kzt),
        )
        for (fields in placed("Покупка: 9 120 AMD", "Покупка: 9 120 AMD (12 084,72 ₸)")) {
            val result = evaluate(fields, rule)
            assertEquals("${result.openPoints.map { it.reason }}", Outcome.COMPLETE, result.outcome)
            assertEquals(0, BigDecimal("12084.72").compareTo(result.proposal!!.primary.money.amount))
            assertEquals(0, BigDecimal("9120").compareTo(result.proposal.original.amount))
            assertEquals(1, result.origins.getValue(Value.ORIGINAL).single().fragments.size)
        }
    }

    @Test
    fun `a short copy disputes a value and never fills one`() {
        val rule = assumed.copy(
            reads = listOf(Bank.read(Bank.template("Pay {original} now"), Bank.template("Pay {booked}"))),
        )
        for (fields in placed("Pay 10", "Pay 100 USD now")) {
            val result = evaluate(fields, rule)
            assertEquals(Outcome.REVIEW, result.outcome)
            assertEquals(Value.ORIGINAL, result.openPoints.single { it.reason == Reason.CONFLICT }.value)
            assertNull(result.proposal!!.primary.money.amount)
            assertNull(result.proposal.original.amount)
        }
    }

    @Test
    fun `a copy cut inside what follows the amount is no conflict`() {
        val copies = listOf(
            "Pay 100 ₽ 22.12" to "Pay 100 ₽ 22.12 14:05",
            "Pay 100 ₽ 22.12" to "Pay 100 ₽ 22.12.2026 14:05",
        )
        for (template in listOf("{booked}", "{any} {booked}")) {
            val rule = Bank.rule(template)
            for ((short, long) in copies) {
                for (fields in placed(short, long)) {
                    assertRead(fields, "100", rule)
                    assertRead(fields, "100", rule.copy(assumedCurrency = Bank.rub))
                }
            }
        }
        for (fields in placed("Pay 100 ₽ 14", "Pay 100 ₽ 14:05")) {
            assertRead(fields, "100", Bank.rule("{booked}"))
            assertRead(fields, "100", Bank.rule("{booked}").copy(assumedCurrency = Bank.rub))
        }
    }

    @Test
    fun `a conflict is told of the value that the longer text gives the number`() {
        val rule = assumed.copy(
            reads = listOf(Bank.read(Bank.template("Pay {original} ({booked})"), Bank.template("Pay {booked}"))),
        )
        for (fields in placed("Pay 1", "Pay 10 USD (900 ₽)")) {
            val result = evaluate(fields, rule)
            val point = result.openPoints.single { it.reason == Reason.CONFLICT }
            assertEquals(Value.ORIGINAL, point.value)
            assertEquals(
                setOf(1, 10),
                point.candidates.map { (it as Candidate.Amount).amount!!.toInt() }.toSet(),
            )
        }
    }

    @Test
    fun `a copy that ends before the currency conflicts only with an assumed one`() {
        for (fields in placed("Pay 10", "Pay 100 ₽")) {
            assertConflict(fields, "10", "100", rules = arrayOf(assumed))
            // Without one the short text has no amount that could be used.
            assertRead(fields, "100")
        }
        for (fields in placed("Pay 100", "Pay 100 ₽")) assertRead(fields, "100", assumed)
        for (fields in placed("Pay 100", "Pay 100 USD")) {
            val result = evaluate(fields, assumed)
            assertEquals(emptyList<OpenPoint>(), result.openPoints.filter { it.reason == Reason.CONFLICT })
            assertEquals(Bank.usd, result.proposal!!.primary.money.currencyId)
        }
    }

    @Test
    fun `two written currencies of the same number conflict`() {
        val rule = pay.copy(currencyTokens = mapOf("R" to Bank.usd))
        for (fields in placed("Pay 100 R", "Pay 100 RUB")) assertConflict(fields, "100", rules = arrayOf(rule))
        for (fields in placed("Pay 100 R…", "Pay 100 RUB")) assertRead(fields, "100", rule)
    }

    @Test
    fun `an amount cut at its decimal point says nothing`() {
        for (short in listOf("Pay RUB 100.…", "Pay RUB 100....", "Pay RUB 100 …")) {
            for (fields in placed(short, "Pay RUB 100.50")) assertRead(fields, "100.50")
        }
    }

    @Test
    fun `of three fields every other amount is told`() {
        val texts = listOf("Pay RUB 10", "Pay RUB 100", "Pay RUB 100.50")
        val orders = listOf("012", "021", "102", "120", "201", "210").map { order -> order.map(Char::digitToInt) }
        for (order in orders) {
            val placed = order.mapIndexed { at, text -> body[at] to texts[text] }.toTypedArray()
            assertConflict(fields(*placed), "10", "100", "100.50")
        }
        // A cut one between does not stand for the whole one.
        val cut = listOf("Pay RUB 100", "Pay RUB 100.…", "Pay RUB 100.50")
        val result = evaluate(fields(*body.zip(cut).toTypedArray()), pay)
        assertEquals(Outcome.REVIEW, result.outcome)
        assertNull(result.proposal!!.primary.money.amount)
    }

    @Test
    fun `a rule without the conflict does not hide the one of another, whichever comes first`() {
        for ((conflicting, other) in listOf(1 to 2, 2 to 1)) {
            val rules = arrayOf(
                Bank.rule("Pay {booked}", number = conflicting),
                Bank.rule(number = other)
                    .copy(reads = listOf(Read(setOf(SourceField.BIG_TEXT), listOf(Bank.template("Pay {booked}"))))),
            )
            for (short in listOf(SourceField.TEXT, SourceField.TEXT_LINES)) {
                val texts = fields(short to "Pay RUB 10", SourceField.BIG_TEXT to "Pay RUB 100")
                assertConflict(texts, "10", "100", rules = rules)
            }
        }
    }

    @Test
    fun `a copy with a hidden character inside its number still disputes another amount`() {
        for ((short, long) in listOf("10" to "100", "100" to "1000", "100" to "100.50")) {
            for (fields in placed("Pay RUB 1\u200B${short.drop(1)}", "Pay RUB $long")) assertConflict(fields, short, long)
        }
        for (fields in placed("Pay RUB 1\u200B000", "Pay RUB 1000 at Cafe")) assertRead(fields, "1000")
    }

    @Test
    fun `the shop still comes from the whole text`() {
        val rule = pay.copy(
            reads = listOf(Bank.read(Bank.template("Pay {booked} at {merchant}"), Bank.template("Pay {booked}"))),
        )
        for (fields in placed("Pay RUB 10", "Pay RUB 100 at Cafe")) {
            assertConflict(fields, "10", "100", rules = arrayOf(rule))
            assertEquals("Cafe", evaluate(fields, rule).proposal!!.merchant)
        }
    }
}
