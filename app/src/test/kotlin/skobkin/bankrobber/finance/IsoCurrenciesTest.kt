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
    fun holdsTheWholeList() {
        assertEquals(155, all.size)
    }

    @Test
    fun allButTheNamedCurrenciesHaveTwoMinorUnits() {
        val others = mapOf(
            0 to "BIF CLP DJF GNF ISK JPY KMF KRW PYG RWF UGX VND VUV XAF XOF XPF",
            3 to "BHD IQD JOD KWD LYD OMR TND",
        )
        for ((precision, codes) in others) {
            assertEquals(codes, all.filter { it.precision == precision }.joinToString(" ") { it.code })
        }
        assertEquals(setOf(0, 2, 3), all.map { it.precision }.toSet())
        for (code in "CHF CNY EUR GBP HUF MGA MRU RSD RUB USD VED XCG ZWG".split(" ")) {
            assertEquals(code, 2, IsoCurrencies.find(code)?.precision)
        }
    }

    /** The JDK is a reference only: it has its own release schedule and overrides. */
    @Test
    fun mostlyAgreesWithTheJdkWhereBothKnowACode() {
        val jdk = JdkCurrency.getAvailableCurrencies().associateBy { it.currencyCode }
        val shared = all.mapNotNull { entry -> jdk[entry.code]?.let { entry to it } }
        val differing = shared.filterNot { (entry, theirs) ->
            entry.numericCode == theirs.numericCodeAsString && entry.precision == theirs.defaultFractionDigits
        }
        assertTrue(differing.joinToString { it.first.code }, differing.size * 20 <= shared.size)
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
