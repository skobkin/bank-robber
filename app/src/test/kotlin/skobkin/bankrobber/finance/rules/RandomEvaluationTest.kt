package skobkin.bankrobber.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.transactions.Associations
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.checkSelections
import skobkin.bankrobber.finance.transactions.checked
import skobkin.bankrobber.finance.transactions.issues
import skobkin.bankrobber.model.NotificationText
import java.math.BigDecimal
import kotlin.random.Random

/** Invariants over random rules and texts, not values. */
class RandomEvaluationTest {
    private val pieces = listOf(
        "Покупка:", "Pay", "Card", "Balance:", "Black", "Black Card", "Black 2", "subs", "*0007", "flex", "MIR",
        "₽", "₸", "$", "€", "RUB", "AMD", "USD", "EUR", "руб.", "(", ")", "-", "+", "→", ".", ",", ":", "…", "*", "%",
        "SHOP", "22.12.26", "12:30", "1 000", "250", "0", "00", "'", "😀", "\u00a0", "\u200b", "\r\n", "\n",
    )

    private val templates = listOf(
        "Покупка: {original} ({booked})", "Покупка: {booked}", "Покупка: {original}", "Pay {booked}",
        "Pay {booked} at {merchant}", "{any} {booked}", "{booked}", "{booked} {merchant}", "{merchant} {booked}", "Card {card}.",
        "Card {card} {booked}", "{account} {booked}", "{time} {booked}", "{date} {booked}", "Pay {booked}\n{merchant}",
        "Pay {booked} → {received}", "{account} → {toAccount}: {booked}", "Pay {booked} {merchant}", "{booked}{any}",
    )

    /** Expressions that name whatever they take, so what they swallow is looked at. */
    private val regexes = listOf(
        "Pay (?P<booked>[0-9]+ ₽)",
        "Pay (?P<booked>[0-9]+ ₽) at (?P<merchant>.+)",
        "Pay (?P<booked>[0-9]+ ₽)(?P<any> at (?P<merchant>.+))?",
        "(?P<booked>[0-9 ]+ ₽) (?P<merchant>.+)",
        "Покупка: (?P<booked>[0-9 ,]+ ₸)",
        "(?P<account>Black) (?P<booked>[0-9]+ RUB)",
    )

    private val catalog = Bank.catalog.copy(
        institutions = Bank.catalog.institutions.mapValues { it.value.copy(packages = setOf(Bank.APP)) },
    )

    /** Lines of the fixtures, so that many texts get far. */
    private val lines = listOf(
        "Pay 100 ₽", "Pay 250 ₽ at SHOP", "Покупка: 9 120 AMD (12 084,72 ₸)", "Покупка: 1 200,00 ₸",
        "Card subs. Pay 1 000 ₽", "Black 500 RUB", "SHOP 24", "Balance: 9 000 ₽", "Pay ₽250 SHOP", "Pay RUB 1 000 at SHOP",
    )

    private fun Random.text(): String = if (nextInt(3) != 0) line() else noise()

    private fun Random.line(): String {
        var line = lines.random(this)
        // One change of a space or a digit, if any.
        val at = nextInt(line.length)
        when (nextInt(6)) {
            0 -> line = line.substring(0, at) + " " + line.substring(at)
            1 -> line = line.substring(0, at) + nextInt(10) + line.substring(at)
            2 -> line = line.substring(0, at) + "\n" + line.substring(at)
            3 -> line = line + "\n" + lines.random(this)
        }
        return line
    }

    private fun Random.noise(): String = buildString {
        repeat(nextInt(1, 14)) {
            if (nextBoolean()) append(' ')
            if (nextInt(5) == 0) append(nextInt(100_000)) else append(pieces.random(this@noise))
        }
    }

    private fun Random.rule(number: Int): Rule {
        val options = List(nextInt(1, 4)) {
            if (nextInt(5) == 0) {
                Bank.regex(regexes.random(this))
            } else {
                Bank.template(templates.random(this), listOf(null, null, Bank.rub, Bank.kzt).random(this))
            }
        }
        val type = listOf(TransactionType.EXPENSE, TransactionType.INCOME, TransactionType.TRANSFER).random(this)
        return Bank.rule(
            number = number,
            institution = if (nextInt(6) == 0) Bank.other else Bank.id,
            values = Values(type = type, account = listOf(null, Bank.black, Bank.gold).random(this)),
        ).copy(
            reads = listOf(Read(Bank.BODY, options)),
            defaults = if (nextBoolean()) listOf(Bank.default()) else emptyList(),
            assumedCurrency = listOf(null, Bank.rub).random(this),
            numbers = NumberFormat.entries.random(this),
            signGivesType = nextBoolean(),
            sameAmountOnBothSides = type == TransactionType.TRANSFER && nextBoolean(),
            currencyTokens = mapOf("₽" to Bank.rub, "₸" to Bank.kzt, "$" to Bank.usd),
        )
    }

    private fun Random.fields(): NotificationText = NotificationText(
        title = if (nextInt(6) == 0) text() else null,
        text = text(),
        bigText = if (nextInt(4) == 0) text() else null,
        textLines = if (nextInt(6) == 0) List(nextInt(1, 3)) { text() } else emptyList(),
    )

    private fun evaluated(fields: NotificationText, rules: List<Rule>) = evaluate(
        Bank.event(fields = fields), CompiledRules.of(rules), catalog, true, LookupState.NotConfigured,
    )

    private fun sourceOf(fields: NotificationText, fragment: Fragment): String = when (fragment.field) {
        SourceField.TITLE -> fields.title!!
        SourceField.TEXT -> fields.text!!
        SourceField.BIG_TEXT -> fields.bigText!!
        else -> fields.textLines!![fragment.line!!]!!
    }

    /** A number beside one of the currencies that the random rules know. */
    private val priced = Regex("(?:[₽₸$] ?[0-9])|(?:[0-9] ?(?:[₽₸$]|(?:RUB|AMD|USD)(?![A-Za-z])))")

    @Test
    fun `random rules and texts keep the promises of an evaluation`() {
        val random = Random(20261228)
        var complete = 0
        var repeated = 0
        repeat(18_000) { round ->
            val rules = List(if (random.nextBoolean()) 1 else random.nextInt(2, 4)) { random.rule(it + 1) }
            val fields = random.fields()
            val result = evaluated(fields, rules)
            assertEquals("round $round", result, evaluated(fields, rules.shuffled(random)))
            if (result.outcome != Outcome.COMPLETE) return@repeat
            complete++
            val proposal = result.proposal!!
            checked(proposal, catalog)
            assertEquals(emptyList<Any>(), checkSelections(proposal, Associations.of(), catalog))
            assertEquals(emptyList<Any>(), issues(proposal, catalog))
            val merchant = proposal.merchant.orEmpty()
            assertTrue("round $round $merchant $fields", !priced.containsMatchIn(merchant))
            for ((value, amount) in listOf(
                Value.BOOKED to proposal.primary.money.amount,
                Value.RECEIVED to proposal.destination.money.amount,
                Value.ORIGINAL to proposal.original.amount,
            )) {
                if (amount == null) continue
                val origin = result.origins.getValue(value).first()
                val fragment = origin.fragments.first()
                val format = rules.single { it.id == origin.rule }.numbers
                assertWholeNumber("round $round $value", sourceOf(fields, fragment), fragment, format, amount)
            }
            if (again(round, fields, rules, result)) repeated++
            unexplained(round, fields, rules, result)
        }
        // The invariants of COMPLETE mean nothing if nothing gets there.
        assertTrue("$complete", complete > 200)
        assertTrue("$repeated", repeated > 100)
    }

    /**
     * The same operation with another amount on a further line: whatever read the first one reads it
     * too, so the result must not stay complete.
     */
    private fun again(round: Int, fields: NotificationText, rules: List<Rule>, result: Evaluation): Boolean {
        val origin = result.origins[Value.BOOKED]?.firstOrNull { it.kind == OriginKind.TEXT } ?: return false
        val fragment = origin.fragments.single().takeIf { it.field == SourceField.TEXT } ?: return false
        if (fields.bigText != null || !fields.textLines.isNullOrEmpty()) return false
        val text = fields.text!!
        val digit = (fragment.start until fragment.end).lastOrNull { text[it] in '1'..'8' } ?: return false
        val other = text.substring(0, digit) + (text[digit] + 1) + text.substring(digit + 1)
        val doubled = fields.copy(text = "$text\n$other")
        val twice = evaluated(doubled, rules)
        assertTrue("round $round ${doubled.text} ${rules.map { rule -> rule.reads.single().options.map { it.pattern.template ?: it.pattern.regex } }}", twice.outcome != Outcome.COMPLETE)
        return true
    }

    /**
     * A complete result leaves no amount unexplained. The matches are not part of a result, so this is
     * tried from outside: none of the templates and expressions above takes a line "Fee 7 ₽" as its own
     * text without it being looked at, so with such a line the result must not stay complete.
     */
    private fun unexplained(round: Int, fields: NotificationText, rules: List<Rule>, result: Evaluation) {
        val origin = result.origins[Value.BOOKED]?.firstOrNull { it.kind == OriginKind.TEXT } ?: return
        if (origin.fragments.single().field != SourceField.TEXT) return
        if (fields.bigText != null || !fields.textLines.isNullOrEmpty()) return
        for (text in listOf("${fields.text}\nFee 7 ₽", "Fee 7 ₽\n${fields.text}")) {
            val with = evaluated(fields.copy(text = text), rules)
            assertTrue("round $round $text", with.outcome != Outcome.COMPLETE)
        }
    }

    /** The amount is the number written in the fragment, with nothing of a number left around it. */
    private fun assertWholeNumber(
        message: String,
        source: String,
        fragment: Fragment,
        format: NumberFormat,
        amount: BigDecimal,
    ) {
        val part = source.substring(fragment.start, fragment.end)
        // What may stand before the cents. Any other mark or space only groups the digits.
        val decimal = when (format) {
            NumberFormat.ASK -> ".,"
            NumberFormat.DOT_DECIMAL -> "."
            NumberFormat.COMMA_DECIMAL -> ","
        }
        val written = part.filter { it in '0'..'9' || it in decimal }.trim('.', ',').replace(',', '.')
        assertEquals("$message $source", BigDecimal(written).stripTrailingZeros().toPlainString(), amount.toPlainString())
        val before = source.substring(0, fragment.start)
        val after = source.substring(fragment.end)
        assertTrue("$message $source", before.lastOrNull()?.isDigit() != true || part.first() !in '0'..'9')
        assertTrue("$message $source", after.firstOrNull()?.isDigit() != true || part.last() !in '0'..'9')
    }
}
