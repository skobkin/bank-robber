package skobkin.bankrobber.ui.finance.currencies

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.CurrencyDetails
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.IsoCurrencies
import skobkin.bankrobber.ui.finance.CurrencyChoice
import java.util.Locale

class CurrencyOptionsTest {
    private val tether = CurrencyId.random()
    private val dollar = CurrencyId.random()
    private val catalog = FinanceCatalog()
        .addCustomCurrency(tether, CurrencyDetails("USDT", "Tether", "₮", 6))
        .useTemplate(checkNotNull(IsoCurrencies.find("USD")), dollar)

    private fun codes(query: String) = currencyOptions(catalog, query).map { it.code }

    @Test
    fun storedComeFirstThenTheIsoListWithoutStoredCodes() {
        val options = currencyOptions(catalog, "")
        assertEquals(listOf("USD", "USDT"), options.take(2).map { it.code })
        assertEquals(CurrencyChoice.Stored(dollar), options[0].choice)
        assertEquals(CurrencyChoice.Stored(tether), options[1].choice)
        assertEquals(IsoCurrencies.all.filter { it.code != "USD" }.map { it.code }, options.drop(2).map { it.code })
        assertTrue(options.drop(2).all { it.choice is CurrencyChoice.Template })
    }

    @Test
    fun searchFindsCodesAndNamesInAnyCase() {
        assertEquals(listOf("USDT"), codes("tether"))
        assertEquals(listOf("USDT"), codes(" usdt "))
        assertTrue("EUR" in codes("eur"))
        assertTrue("CHF" in codes("swiss fr"))
        assertEquals(emptyList<String>(), codes("no such currency"))
    }

    @Test
    fun codeMatchRanksBeforeNameMatch() {
        // "all" is Albania's code and part of no stored entry.
        assertEquals("ALL", codes("all").first())
        // Armenian Dram only matches by name, although its code sorts before ARS.
        val found = codes("ar")
        assertTrue(found.indexOf("ARS") in 0 until found.indexOf("AMD"))
        // The stored ones stay first, even when only their name matches.
        assertEquals("USD", found.first())
    }

    @Test
    fun searchDoesNotDependOnTheDeviceLocale() {
        val before = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("tr-TR"))
        try {
            assertEquals("INR", codes("inr").first())
            assertFalse(codes("indian").isEmpty())
        } finally {
            Locale.setDefault(before)
        }
    }
}
