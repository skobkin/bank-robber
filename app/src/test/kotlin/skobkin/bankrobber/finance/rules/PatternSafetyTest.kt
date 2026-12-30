package skobkin.bankrobber.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.transactions.LookupState

/** The row "Pattern safety" of the test plan, and every limit of an evaluation. */
class PatternSafetyTest {
    private fun matching(regex: String, number: Int = 1) = Bank.rule(
        number = number,
        conditions = listOf(Condition(Bank.BODY, ConditionTest.PATTERN, listOf(regex))),
    )

    /** Patterns that find nothing: a condition is searched once if it matches. */
    private fun expensive(number: Int) = Bank.rule(
        number = number,
        conditions = listOf(
            Condition(Bank.BODY, ConditionTest.PATTERN, "bcdefg".map { "(?:a*){495}x|$it" }),
        ),
    )

    private fun assertError(reason: ErrorReason, result: Evaluation) {
        assertEquals(Outcome.ERROR, result.outcome)
        assertEquals(reason, result.error)
    }

    private val long = "a".repeat(EvaluationLimits.FIELD)

    @Test
    fun `nested repetition on a long line finishes`() {
        for (regex in listOf("(a+)+$", "((a{0,10}){0,10})$", "(a|a)*b")) {
            val result = Bank.evaluate(long, matching(regex))
            assertTrue(regex, result.outcome != Outcome.COMPLETE)
        }
    }

    @Test
    fun `ten expensive patterns end in an error after a bounded number of searches`() {
        val rules = (1..10).map(::expensive)
        var searches = 0
        val result = evaluate(
            Bank.event(long), CompiledRules.of(rules), Bank.catalog, true, LookupState.NotConfigured,
        ) { searches++ }
        assertError(ErrorReason.TOO_MUCH_WORK, result)
        assertTrue("$searches", searches in 2..40)
    }

    @Test
    fun `the limit that is exceeded does not depend on the order of the rules`() {
        val rules = (1..5).map(::expensive) + matching("a", 6)
        val results = listOf(rules, rules.reversed()).map {
            evaluate(Bank.event(long), CompiledRules.of(it), Bank.catalog, true, LookupState.NotConfigured)
        }
        assertError(ErrorReason.TOO_MUCH_WORK, results[0])
        assertEquals(results[0], results[1])
    }

    @Test
    fun `a hundred rules of one app are taken and one more is an error`() {
        val rules = (1..RuleLimits.RULES_PER_SOURCE).map { Bank.rule("Pay {booked}", number = it) }
        assertEquals(Outcome.COMPLETE, Bank.evaluate("Pay 100 ₽", *rules.toTypedArray()).outcome)
        val more = rules + Bank.rule("Pay {booked}", number = 101)
        assertError(ErrorReason.TOO_MANY_RULES, Bank.evaluate("Pay 100 ₽", *more.toTypedArray()))
    }

    @Test
    fun `a field of ten thousand characters is read and a longer one is an error`() {
        val rule = Bank.rule("Pay {booked}")
        val fits = "Pay 100 ₽\n".padEnd(EvaluationLimits.FIELD, '.')
        assertEquals(Outcome.COMPLETE, Bank.evaluate(fits, rule).outcome)
        assertError(ErrorReason.TEXT_TOO_LONG, Bank.evaluate("$fits.", rule))
    }

    /** A notification can come from any app, and a thread of a phone has less stack than one of the tests. */
    @Test
    fun `a field full of numbers is read on a small stack`() {
        val rules = listOf("Pay {booked}", "Pay {booked} {merchant}", "{merchant}: {booked}", "Card {card} {booked}")
        val texts = listOf("1 " to "", "1 " to "Pay ", ",000" to "Pay 1", "1." to "x ")
            .map { (part, head) -> (head + part.repeat(EvaluationLimits.FIELD)).take(EvaluationLimits.FIELD) }
        var failure: Throwable? = null
        var evaluated = 0
        val thread = Thread(null, {
            for (format in NumberFormat.entries) {
                for (template in rules) {
                    val rule = Bank.rule(template).copy(numbers = format)
                    for (text in texts) {
                        assertTrue(template, Bank.evaluate(text, rule).outcome != Outcome.COMPLETE)
                        evaluated++
                    }
                }
            }
        }, "small stack", 256L * 1024)
        thread.setUncaughtExceptionHandler { _, error -> failure = error }
        thread.start()
        thread.join()
        assertEquals(null, failure)
        assertEquals(NumberFormat.entries.size * rules.size * texts.size, evaluated)
    }

    @Test
    fun `more matches than the limit are an error`() {
        val rule = Bank.rule("Pay {booked}")
        val result = Bank.evaluate("Pay 1 ₽\n".repeat(EvaluationLimits.MATCHES + 1), rule)
        assertError(ErrorReason.TOO_MANY_MATCHES, result)
    }

    @Test
    fun `a pattern that is too long or too large makes its rule invalid`() {
        for (regex in listOf("a".repeat(501), "((a{0,100}){0,100})", "(")) {
            assertError(ErrorReason.INVALID_RULE, Bank.evaluate("a", matching(regex)))
        }
    }

    @Test
    fun `a rule beyond its own limits is invalid`() {
        val conditions = List(RuleLimits.CONDITIONS + 1) { Bank.contains("a") }
        assertError(ErrorReason.INVALID_RULE, Bank.evaluate("a", Bank.rule(conditions = conditions)))
        val options = Array(RuleLimits.OPTIONS + 1) { Bank.template("Pay {booked}") }
        val rule = Bank.rule().copy(reads = listOf(Bank.read(*options)))
        assertError(ErrorReason.INVALID_RULE, Bank.evaluate("a", rule))
    }

    @Test
    fun `the longest template the model allows compiles`() {
        val words = "word ".repeat(90)
        val template = "$words{booked}".take(RuleLimits.PATTERN)
        val compiled = CompiledRules.of(listOf(Bank.rule(template)))
        assertTrue(compiled.faults(Bank.ruleId(1))!!.isEmpty)
    }

    /** The sizes of the programs and what two cases of the fixtures take of the budget, for the report. */
    @Test
    fun `the patterns of the plan stay far below the budget`() {
        fun cost(text: String, vararg templates: String): Pair<List<Int>, Long> {
            val budget = MatchBudget()
            val patterns = templates.map { compileRead(Pattern(template = it), listOf("₸", "$")).pattern!! }
            var work = 0L
            for (pattern in patterns) {
                // Each search is charged at most this, whatever it starts at.
                pattern.safe.matches(text, 50, budget, { work += pattern.safe.programSize.toLong() * (text.length + 1) })
            }
            return patterns.map { it.safe.programSize } to work
        }
        val kaspi = cost(
            "Покупка: 9 120 AMD (12 084,72 ₸)\nEXAMPLE MARKET\nДоступно: 99 999,99 ₸",
            "Покупка: {original} ({booked})", "Покупка: {booked}", "Покупка: {original}",
            "Покупка: {any}\n{merchant}",
        )
        val transfer = cost("Перевод между счетами на Black 10 000 RUB", "Перевод между счетами на {toAccount} {received}")
        println("K01 programs ${kaspi.first}, work ${kaspi.second}; T06 programs ${transfer.first}, work ${transfer.second}")
        assertTrue(kaspi.second < MatchBudget.LIMIT / 100)
        assertTrue(transfer.second < MatchBudget.LIMIT / 100)
    }
}
