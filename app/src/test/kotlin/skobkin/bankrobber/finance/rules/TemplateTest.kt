package skobkin.bankrobber.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Test

class TemplateTest {
    private fun errors(template: String) = parseTemplate(template).errors

    private fun found(template: String, text: String, group: Placeholder): String? {
        val pattern = compileRead(Pattern(template = template), listOf("₽")).pattern!!
        val matches = pattern.safe.matches(text, 50, MatchBudget(), {}) as Matches.Found
        return matches.matches.firstOrNull()?.groups?.get(group.key)?.let { text.substring(it.start, it.end) }
    }

    @Test
    fun `errors say what is wrong and where`() {
        fun error(problem: PatternProblem, position: Int?) = listOf(PatternError(problem, position))
        assertEquals(error(PatternProblem.UNKNOWN_PLACEHOLDER, 4), errors("Pay {sum}"))
        assertEquals(error(PatternProblem.UNCLOSED_BRACE, 4), errors("Pay {booked"))
        assertEquals(error(PatternProblem.UNCLOSED_BRACE, 0), errors("{a {booked}"))
        assertEquals(error(PatternProblem.STRAY_BRACE, 3), errors("Pay} {booked}"))
        assertEquals(error(PatternProblem.REPEATED_PLACEHOLDER, 9), errors("{booked} {booked}"))
        assertEquals(error(PatternProblem.NO_PLACEHOLDER, null), errors("Pay"))
    }

    @Test
    fun `doubled braces are braces`() {
        assertEquals("x", found("{{{merchant}}}", "{x}", Placeholder.MERCHANT))
    }

    @Test
    fun `characters of a regex are plain in a template`() {
        assertEquals("Cafe", found("(a+) [b]? * {merchant}", "(a+) [b]? * Cafe", Placeholder.MERCHANT))
        assertEquals(null, found("a.c {merchant}", "abc Cafe", Placeholder.MERCHANT))
    }

    @Test
    fun `a space fits any run of spaces and a line break only a line break`() {
        assertEquals("Cafe", found("At the {merchant}", "At   the  Cafe", Placeholder.MERCHANT))
        assertEquals("Cafe", found("At \n {merchant}", "At\nCafe", Placeholder.MERCHANT))
        assertEquals("Cafe", found("At\n{merchant}", "At  \n  Cafe", Placeholder.MERCHANT)?.trim())
        assertEquals(null, found("At\n{merchant}", "At Cafe", Placeholder.MERCHANT))
        assertEquals(null, found("At {merchant}", "At\nCafe", Placeholder.MERCHANT))
    }

    @Test
    fun `no placeholder crosses a line break`() {
        assertEquals("Cafe", found("At {merchant}", "At Cafe\nLater", Placeholder.MERCHANT))
        assertEquals("100", found("Pay {booked}", "Pay 100\n200", Placeholder.BOOKED))
    }

    @Test
    fun `date and time take the longest form`() {
        assertEquals("22.12.2026", found("{date}", "on 22.12.2026.", Placeholder.DATE))
        assertEquals("1-2-26", found("{date}", "1-2-26", Placeholder.DATE))
        assertEquals("12:30:15", found("{time}", "at 12:30:15", Placeholder.TIME))
    }

    @Test
    fun `templates ignore the case of letters`() {
        assertEquals("100", found("ПОКУПКА {booked}", "Покупка 100", Placeholder.BOOKED))
    }
}
