package skobkin.bankrobber.ui.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.rules.Outcome
import skobkin.bankrobber.finance.rules.Placeholder
import skobkin.bankrobber.finance.rules.parseTemplate

class TemplateEditingTest {
    private fun replace(template: String, selected: String, placeholder: Placeholder = Placeholder.MERCHANT): String? {
        val start = template.indexOf(selected)
        return replaceSelection(template, start, start + selected.length, placeholder)
    }

    @Test
    fun aLineBecomesATemplateThatFitsIt() {
        val line = "  Pay 100 \u20bd at {Shop} }  "
        val template = templateOfLine(line)

        assertEquals("Pay 100 \u20bd at {{Shop}} }}", template)
        val withAmount = replace(template, "100 \u20bd", Placeholder.BOOKED)!!
        assertEquals("Pay {booked} at {{Shop}} }}", withAmount)
        assertEquals(Outcome.COMPLETE, Bank.evaluate(line.trim(), Bank.rule(withAmount)).outcome)
    }

    @Test
    fun aSelectedPartBecomesAPlaceholder() {
        assertEquals("Pay at {merchant}", replace("Pay at Example Shop", "Example Shop"))
        assertEquals("{merchant} paid", replaceSelection("Shop paid", 4, 0, Placeholder.MERCHANT))
    }

    @Test
    fun aHalfOfAWrittenBraceTakesTheOtherHalf() {
        val replaced = replaceSelection("a {{b}} c", 3, 6, Placeholder.ANY)

        assertEquals("a {any} c", replaced)
        assertEquals(emptyList<Any>(), parseTemplate(replaced!!).errors)
    }

    @Test
    fun aBraceTypedBeforeTheSelectedPartBecomesThatOfThePlaceholder() {
        assertEquals("Pay {merchant} at", replaceSelection("Pay {5 at", 5, 6, Placeholder.MERCHANT))
        assertEquals("Pay {{{merchant} at", replaceSelection("Pay {{5 at", 6, 7, Placeholder.MERCHANT))
    }

    @Test
    fun nothingIsReplacedWithoutASelectionOrAcrossAPlaceholder() {
        assertNull(replaceSelection("Pay {booked}", 1, 1, Placeholder.ANY))
        assertNull(replace("Pay {booked} now", "{booked}"))
        assertNull(replace("Pay {booked} now", "ed} n"))
        assertNull(replaceSelection("Pay", 5, 9, Placeholder.ANY))
    }

    @Test
    fun aPlaceholderGoesBackToItsText() {
        assertEquals(
            "Pay {{1}} at {merchant}",
            placeholderToText("Pay {booked} at {merchant}", Placeholder.BOOKED, "{1}"),
        )
        assertEquals("a {{booked}}", placeholderToText("a {{booked}}", Placeholder.BOOKED, "x"))
        assertEquals("Pay {any}", placeholderToText("Pay {any}", Placeholder.BOOKED, "x"))
    }
}
