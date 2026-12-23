package skobkin.bankrobber.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.Currency as JdkCurrency

class IsoCurrenciesTest {
    private val all = IsoCurrencies.all

    @Test
    fun codesAreThreeNormalizedLettersInOrderWithoutRepeats() {
        for (entry in all) {
            assertTrue(entry.code, entry.code.matches(Regex("[A-Z]{3}")))
            assertEquals(entry.code, normalizeCurrencyCode(entry.code))
        }
        assertEquals(all.map { it.code }.distinct().sorted(), all.map { it.code })
    }

    @Test
    fun numericCodesAreThreeDigitsWithoutRepeats() {
        for (entry in all) assertTrue(entry.code, entry.numericCode.matches(Regex("[0-9]{3}")))
        assertEquals(all.size, all.map { it.numericCode }.toSet().size)
    }

    @Test
    fun entriesHaveNamesAndAUsablePrecision() {
        for (entry in all) {
            assertTrue(entry.code, entry.name.isNotBlank() && entry.name == entry.name.trim())
            assertTrue(entry.code, entry.precision in 0..4)
        }
    }

    @Test
    fun leavesOutFundsMetalsAndTestCodes() {
        val excluded = listOf(
            "BOV", "CHE", "CHW", "CLF", "COU", "MXV", "USN", "UYI", "UYW",
            "XAD", "XAU", "XAG", "XDR", "XTS", "XXX",
        )
        for (code in excluded) assertNull(code, IsoCurrencies.find(code))
        for (code in listOf("XAF", "XCD", "XCG", "XOF", "XPF")) assertEquals(code, IsoCurrencies.find(code)?.code)
    }

    @Test
    fun agreesWithTheJdkWhereBothKnowACode() {
        // The JDK has its own release schedule and overrides, so neither list has to contain the other.
        // Codes allowed to differ, each with the reason. JDK 27 needs none.
        val differences = emptyMap<String, String>()
        val jdk = JdkCurrency.getAvailableCurrencies().associateBy { it.currencyCode }
        val found = all.mapNotNull { entry ->
            val theirs = jdk[entry.code] ?: return@mapNotNull null
            val ours = "${entry.numericCode}/${entry.precision}"
            val reference = "${theirs.numericCodeAsString}/${theirs.defaultFractionDigits}"
            if (ours == reference) null else entry.code to "$ours, JDK $reference"
        }.toMap()
        assertEquals(emptyMap<String, String>(), found - differences.keys)
    }

    @Test
    fun codesAreNormalizedTheSameInEveryLocale() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("FIAT", normalizeCurrencyCode(" fiat "))
        } finally {
            Locale.setDefault(before)
        }
    }
}
