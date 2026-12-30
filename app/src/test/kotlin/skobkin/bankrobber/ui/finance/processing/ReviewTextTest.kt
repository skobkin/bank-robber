package skobkin.bankrobber.ui.finance.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.rules.ErrorReason
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.OpenPoint
import skobkin.bankrobber.finance.rules.Outcome
import skobkin.bankrobber.finance.rules.Reason
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.UnusedReason
import skobkin.bankrobber.finance.rules.UnusedRule
import skobkin.bankrobber.finance.rules.Value
import skobkin.bankrobber.processing.Decision

class ReviewTextTest {
    private val rule = RuleId("00000000-0000-0000-0000-000000000001")

    private fun evaluation(outcome: Outcome = Outcome.REVIEW, vararg reasons: Reason) = Evaluation(
        outcome,
        matched = listOf(rule),
        openPoints = reasons.map { OpenPoint(it, Value.TO_ACCOUNT) },
    )

    private fun noted(vararg reasons: String, result: String? = "REVIEW") =
        Decision(result = result, reasons = reasons.toList(), rules = listOf(rule.value))

    @Test
    fun `every reason has words and equal words are said once`() {
        assertEquals(
            listOf(R.string.review_reason_update, R.string.review_reason_missing, R.string.review_reason_amount),
            reasonTexts(listOf(Decision.POSSIBLE_UPDATE, "ISSUE", "INVALID_NUMBER", "MALFORMED_NUMBER")),
        )
        for (reason in Reason.entries) assertFalse(reasonTexts(listOf(reason.name)).isEmpty())
        assertEquals(listOf(R.string.review_reason_additional), reasonTexts(listOf(Reason.ADDITIONAL_AMOUNT.name)))
        assertEquals(listOf(R.string.review_reason_other), reasonTexts(listOf("OF_A_LATER_VERSION")))
    }

    @Test
    fun `the same result today is no difference whatever made it a task`() {
        assertFalse(
            differs(noted(Decision.POSSIBLE_UPDATE, "ISSUE"), evaluation(reasons = arrayOf(Reason.ISSUE))),
        )
    }

    @Test
    fun `another outcome another open point or another rule is a difference`() {
        val today = evaluation(reasons = arrayOf(Reason.ISSUE))

        assertTrue(differs(noted("ISSUE", result = "COMPLETE"), today))
        assertTrue(differs(noted("SIGN"), today))
        assertTrue(differs(noted("ISSUE").copy(rules = emptyList()), today))
    }

    @Test
    fun `a noted error is compared by its name and the invalid rules`() {
        val broken = RuleId("00000000-0000-0000-0000-000000000002")
        val noted = Decision(result = "ERROR", reasons = listOf("INVALID_RULE"), rules = listOf(broken.value))
        val today = Evaluation(
            Outcome.ERROR,
            unused = listOf(UnusedRule(broken, UnusedReason.INVALID), UnusedRule(rule, UnusedReason.DISABLED)),
            error = ErrorReason.INVALID_RULE,
        )

        assertFalse(differs(noted, today))
        assertTrue(differs(noted, today.copy(error = ErrorReason.TOO_MANY_RULES)))
        assertTrue(differs(noted, today.copy(unused = emptyList())))
        assertTrue(differs(noted, evaluation()))
    }

    @Test
    fun `without a noted result nothing is compared`() {
        assertFalse(differs(noted(result = null), evaluation()))
        assertFalse(differs(noted(result = Decision.OWNER), evaluation()))
    }

    @Test
    fun `the lines that the earlier alert did not have are marked`() {
        assertEquals(
            listOf("Purchase" to false, "5 045" to true, "Shop" to false),
            changedLines("Purchase\n5 032\nShop", "Purchase\n5 045\nShop"),
        )
        assertEquals(listOf("Purchase" to false), changedLines(null, "Purchase"))
    }

    @Test
    fun `a handled notification says what became of it`() {
        assertEquals(
            R.string.review_done_prepared,
            handledText(Decision(result = "COMPLETE", transactionId = "t")),
        )
        assertEquals(R.string.review_done_owner, handledText(Decision(result = Decision.OWNER, transactionId = "t")))
        assertEquals(R.string.review_done_handled, handledText(Decision(result = Decision.HANDLED)))
        assertEquals(R.string.review_done_dismissed, handledText(noted(Decision.DISMISSED)))
        assertEquals(R.string.review_done_manual, handledText(noted(Decision.LEFT_FOR_MANUAL_USE)))
        assertEquals(R.string.review_done_manual, handledText(Decision()))
        assertEquals(R.string.review_done_bank_off, handledText(noted(Decision.BANK_OFF, result = "COMPLETE")))
        assertEquals(R.string.review_done_source_removed, handledText(noted(Decision.SOURCE_REMOVED, result = null)))
        assertEquals(R.string.review_done_excluded, handledText(noted(result = "EXCLUDED")))
        assertEquals(R.string.review_done_no_purchase, handledText(noted("REMOVAL", result = null)))
    }

    @Test
    fun `lines of the earlier alert that are gone are told`() {
        assertEquals(listOf("two"), goneLines("one\ntwo", "one\nthree"))
        assertEquals(emptyList<String>(), goneLines(null, "one"))
    }
}
