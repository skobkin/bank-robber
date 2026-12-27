package skobkin.bankrobber.finance.transactions

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class AmountFieldTest {
    private val empty = AmountField.of(null, '.')
    private val wide = BigDecimal("9".repeat(40) + "." + "9".repeat(30))

    private fun exact(amount: String) = AmountReading.Exact(BigDecimal(amount))
    private val asked = AmountReading.Unresolved(BigDecimal("1.234"), BigDecimal("1234"))

    private fun AmountField.typed(text: String): AmountField =
        text.fold(this) { field, char -> field.edited(field.text + char, replaced = 0) }

    private fun pasted(text: String) = empty.edited(text, replaced = 0)

    /** As after the process was recreated. */
    private fun AmountField.restored() =
        Json.decodeFromString(AmountField.serializer(), Json.encodeToString(AmountField.serializer(), this))

    @Test
    fun dotAndCommaSeparateDecimalsAndSpacesGroup() {
        val values = mapOf(
            "7 620" to "7620", "10 072,38" to "10072.38", "10080.01" to "10080.01", "2 103,10" to "2103.1",
            "20\u00a0000" to "20000", "1\u202f234\u00a0567.5" to "1234567.5", " 5 " to "5", "\u00a05\n" to "5",
            "1\u2009234,5" to "1234.5", "12\u2007345" to "12345", "1\u205f234\u205f567" to "1234567",
            "007" to "7", "1234,567" to "1234.567", "0,123" to "0.123", "1 234,567" to "1234.567",
        )
        for ((text, amount) in values) assertEquals(text, exact(amount), parseAmount(text))
        assertEquals(AmountReading.Empty, parseAmount(""))
        assertEquals(AmountReading.Empty, parseAmount("  "))
    }

    @Test
    fun anythingElseIsInvalidWithAReason() {
        val faults = mapOf(
            AmountFault.SEVERAL_SEPARATORS to listOf("1,234.56", "1.234,56", "1,234,567", "1..2"),
            AmountFault.SIGN to listOf("-5", "+5", "-0", "\u22125"),
            AmountFault.NOT_A_NUMBER to listOf("1e3", "1E+3", "abc", "5 AMD", "\u0661", "\uff11", "1'000"),
            AmountFault.MISSING_DIGIT to listOf(".5", ",5", "5.", "5,", "."),
            AmountFault.WRONG_GROUPS to
                listOf("12 34", "1234 567", "1  234", "1 2345", "0 123", "1,234 567", "12\u200934"),
            AmountFault.NOT_POSITIVE to listOf("0", "0,00", "000"),
            AmountFault.OUT_OF_RANGE to listOf("1" + "0".repeat(40), "0." + "0".repeat(30) + "1", "1".repeat(100_000)),
        )
        for ((fault, texts) in faults) {
            for (text in texts) assertEquals(text.take(50), AmountReading.Invalid(fault), parseAmount(text))
        }
    }

    @Test
    fun onlyOneSeparatorBeforeThreeDigitsIsAmbiguous() {
        for (text in listOf("1,234", "1.234", "12,000", "123.456", " 1,234 ")) assertTrue(text, isAmbiguous(text))
        val clear = listOf("0,123", "1234,567", "1 234,567", "1,23", "1,2345", "01,234", "1234", "", "1,234,567")
        for (text in clear) assertFalse(text, isAmbiguous(text))
    }

    @Test
    fun typedInputIsAlwaysDecimal() {
        for (text in listOf("1,234", "1.234")) assertEquals(exact("1.234"), empty.typed(text).read())
    }

    @Test
    fun pastedInputThatCouldMeanTwoAmountsIsAsked() {
        for (text in listOf("1,234", "1.234")) assertEquals(asked, pasted(text).read())
        assertEquals(exact("1.234"), pasted("1,234").answered(grouped = false).read())
        val grouped = pasted("1,234").answered(grouped = true)
        assertEquals(exact("1234"), grouped.read())
        assertEquals("1234", grouped.text)
        for (text in listOf("0,123", "1234,567", "1 234,567")) {
            assertTrue(text, pasted(text).read() is AmountReading.Exact)
        }
    }

    @Test
    fun thePasteMarkAndTheAnswerSurviveRecreation() {
        assertEquals(asked, pasted("1,234").restored().read())
        assertEquals(exact("1.234"), pasted("1,234").answered(false).restored().read())
    }

    @Test
    fun anAnswerLapsesWithAnyChange() {
        val answered = pasted("1,234").answered(grouped = false)
        assertEquals(asked, answered.edited("1,23", replaced = 0).typed("4").read())
        val retyped = answered.edited("1,23", replaced = 0).typed("5")
        assertEquals(exact("1.235"), retyped.edited("1,235", replaced = 0).run {
            assertEquals(AmountReading.Unresolved(BigDecimal("1.235"), BigDecimal("1235")), read())
            answered(false).read()
        })
        assertEquals(exact("1.234"), answered.edited("1,234", replaced = 0).read())
    }

    @Test
    fun thePasteMarkStaysUntilEverythingIsReplacedByTyping() {
        assertEquals(asked, pasted("1,23").typed("4").read())
        assertEquals(asked, pasted("11,234").edited("1,234", replaced = 0).read())
        assertEquals(exact("1.234"), pasted("55").edited("", replaced = 0).typed("1,234").read())
        assertEquals(exact("1.234"), pasted("55").edited("1", replaced = 0).typed(",234").read())
        assertEquals(asked, empty.typed("14").edited("1,234", replaced = 0).read())
    }

    /** Selects the whole text and pastes [text] over it. */
    private fun AmountField.pastedOver(text: String) = edited(text, replaced = this.text.length)

    @Test
    fun aPasteOverASelectionIsAskedEvenWhenItResemblesTheOldText() {
        fun stored(amount: String, separator: Char) = AmountField.of(BigDecimal(amount), separator)
        val rows = listOf(
            stored("1234", ',') to "1,234",
            stored("1.23", ',') to "1,234",
            empty.typed("1,23") to "1,234",
            empty.typed("5,234") to "6,234",
            stored("1.234", '.') to "1,234",
        )
        for ((field, text) in rows) {
            val reading = field.pastedOver(text).read()
            assertTrue("${field.text} <- $text: $reading", reading is AmountReading.Unresolved)
        }
    }

    @Test
    fun typingAndDeletingOverASelectionAsksNothing() {
        val stored = AmountField.of(BigDecimal("1234"), ',')
        // A comma typed into the stored amount.
        assertEquals(exact("1.234"), stored.edited("1,234", replaced = 0).read())
        assertEquals(exact("154"), stored.edited("154", replaced = 2).read())
        assertEquals(exact("14"), stored.edited("14", replaced = 2).read())
        assertEquals(exact("123"), stored.edited("123", replaced = 0).read())
        assertEquals(exact("5"), stored.edited("5", replaced = 4).read())
    }

    @Test
    fun aSingleCharacterTypedOverEverythingRemovesThePasteMark() {
        assertEquals(exact("1.234"), pasted("12").edited("1", replaced = 2).typed(",234").read())
    }

    @Test
    fun anyLengthOfTheSelectionIsSafe() {
        for (replaced in listOf(Int.MIN_VALUE, -1, 0, 3, Int.MAX_VALUE)) {
            empty.edited("5", replaced).edited("55", replaced).edited("", replaced).read()
        }
    }

    @Test
    fun answeringWithoutAQuestionChangesNothing() {
        val typed = empty.typed("1,234")
        assertEquals(typed, typed.answered(grouped = true))
    }

    @Test
    fun aStoredAmountIsShownAndKeptExactly() {
        for (amount in listOf(BigDecimal("1.234"), wide, BigDecimal("1234"))) {
            for (separator in listOf('.', ',')) {
                val field = AmountField.of(amount, separator)
                assertEquals(amount.toPlainString().replace('.', separator), field.text)
                assertEquals(AmountReading.Exact(amount), field.read())
                assertEquals(AmountReading.Exact(amount), field.restored().read())
                // Retyped and pasted identically, it is still the stored amount.
                assertEquals(AmountReading.Exact(amount), field.edited("", replaced = 0).typed(field.text).read())
                val pastedAgain = field.edited("", replaced = 0).edited(field.text, replaced = 0)
                assertEquals(AmountReading.Exact(amount), pastedAgain.read())
            }
        }
        assertEquals(AmountReading.Empty, empty.read())
        assertEquals("", empty.text)
    }

    @Test
    fun anotherPasteOverAStoredAmountIsAsked() {
        val field = AmountField.of(BigDecimal("1.234"), ',')
        assertEquals(
            AmountReading.Unresolved(BigDecimal("5.678"), BigDecimal("5678")),
            field.edited("5,678", replaced = 0).read(),
        )
    }

    @Test
    fun invalidInputStaysInvalidAndCanBeCleared() {
        val field = pasted("-1")
        assertEquals(AmountReading.Invalid(AmountFault.SIGN), field.read())
        assertEquals(AmountReading.Empty, field.edited("", replaced = 0).read())
    }

    @Test
    fun textFormsHideTheAmount() {
        val shown = listOf(pasted("1,234"), pasted("1,234").read(), empty.typed("987").read()).joinToString()
        for (secret in listOf("234", "987")) assertFalse(shown.contains(secret))
    }
}
