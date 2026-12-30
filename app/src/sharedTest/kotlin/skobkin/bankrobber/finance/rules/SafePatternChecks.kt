package skobkin.bankrobber.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.rules.SafePattern.Problem

/** Run on the JVM and on a device, whose RE2/J folds case and counts with its own code. */
abstract class SafePatternChecks {
    @Test
    fun givesEveryMatchWithThePositionsOfItsNamedGroups() {
        val pattern = compiled("(?P<n>\\d+)(?<unit> ₸)?")
        assertEquals(setOf("n", "unit"), pattern.groupNames)
        assertEquals(
            listOf(
                PatternMatch(Span(3, 7), mapOf("n" to Span(3, 5), "unit" to Span(5, 7))),
                PatternMatch(Span(8, 9), mapOf("n" to Span(8, 9))),
            ),
            pattern.found("😀 12 ₸ 3"),
        )
        assertEquals(emptyList<PatternMatch>(), pattern.found("none"))
    }

    @Test
    fun ignoresCaseOnlyWhenAsked() {
        assertEquals(1, compiled("покупка", ignoreCase = true).found("ПОКУПКА").size)
        assertEquals(0, compiled("покупка", ignoreCase = false).found("ПОКУПКА").size)
    }

    @Test
    fun namesWhatIsWrongWithAPattern() {
        assertEquals(Problem.INVALID, problem("(a"))
        assertEquals(Problem.INVALID, problem("a(?=b)"))
        assertEquals(Problem.TOO_LARGE, problem("(a{1000}){1000}"))
        assertEquals(Problem.TOO_LARGE, problem("((a{0,100}){0,100})"))
    }

    @Test
    fun takesAPatternOfTheLargestLengthAndSize() {
        compiled("a".repeat(500))
        assertEquals(Problem.TOO_LONG, problem("a".repeat(501)))
        // A literal costs one instruction a character, and every pattern two more.
        assertEquals(2_000, compiled("a{1000}a{998}").programSize)
        assertEquals(Problem.TOO_LARGE, problem("a{1000}a{999}"))
    }

    @Test
    fun givesNothingRatherThanACutListOfMatches() {
        val pattern = compiled("a")
        assertEquals(3, pattern.found("aaa", atMost = 3).size)
        assertEquals(Matches.TooMany, pattern.find("aaaa", atMost = 3))
    }

    @Test
    fun refusesASearchTheBudgetDoesNotCover() {
        // Each search for the next a first tries the whole rest of the text for the x.
        val pattern = compiled("(?:a*){495}x|a")
        var searches = 0
        assertEquals(Matches.TooMuchWork, pattern.find("a".repeat(10_000)) { searches++ })
        assertTrue("$searches", searches in 2..15)
    }

    @Test
    fun chargesEachSearchForTheRestOfTheTextFromOneBudget() {
        val pattern = compiled("a")
        val size = pattern.programSize.toLong()
        // Searches from 0, 1 and 2 of "aa": the last one finds nothing.
        val exact = MatchBudget(size * (3 + 2 + 1))
        assertEquals(2, pattern.found("aa", budget = exact).size)
        assertEquals(Matches.TooMuchWork, pattern.find("", budget = exact))
        assertEquals(Matches.TooMuchWork, pattern.find("aa", budget = MatchBudget(size * (3 + 2 + 1) - 1)))
    }

    @Test
    fun matchesOfNoLengthComeToAnEnd() {
        assertEquals(listOf(Span(0, 0), Span(1, 1), Span(2, 2)), compiled("x*").found("ab").map { it.span })
        assertEquals(1, compiled("").found("").size)
    }

    @Test
    fun dropsWhatStartsOrEndsInsideASurrogatePair() {
        assertEquals(listOf(PatternMatch(Span(0, 0), emptyMap())), compiled("^|(?P<n>[^a])").found("😀"))
        // Before it counts: of the matches at 0, 1 and 2 two remain.
        assertEquals(listOf(Span(0, 0), Span(2, 2)), compiled("x*").found("😀", atMost = 2).map { it.span })
    }

    @Test
    fun anchorsSeeTheTextBeforeTheSearch() {
        assertEquals(listOf(Span(0, 1)), compiled("^a").found("aaa").map { it.span })
        assertEquals(listOf(Span(0, 1), Span(3, 4)), compiled("\\ba").found("aa a").map { it.span })
    }

    @Test
    fun checksForCancellationBeforeEachMatch() {
        var checks = 0
        assertThrows(IllegalStateException::class.java) {
            compiled("a").find("aaaa") { check(++checks < 3) }
        }
        assertEquals(3, checks)
    }

    @Test
    fun textFormsHideThePatternAndTheMatch() {
        val pattern = compiled("(?P<secret>Example)")
        val shown = "$pattern ${pattern.find("Example")} ${SafePattern.compile("(Example", false)}"
        assertFalse(shown, shown.contains("Example") || shown.contains("secret"))
    }

    private fun compiled(regex: String, ignoreCase: Boolean = false) =
        (SafePattern.compile(regex, ignoreCase) as SafePattern.Compiled.Ready).pattern

    private fun problem(regex: String) = (SafePattern.compile(regex, false) as SafePattern.Compiled.Refused).problem

    private fun SafePattern.find(
        text: String,
        atMost: Int = 50,
        budget: MatchBudget = MatchBudget(),
        check: () -> Unit = {},
    ) = matches(text, atMost, budget, check)

    private fun SafePattern.found(text: String, atMost: Int = 50, budget: MatchBudget = MatchBudget()) =
        (find(text, atMost, budget) as Matches.Found).matches
}
