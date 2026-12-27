package skobkin.bankrobber.finance.transactions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTextTest {
    private fun found(typed: String, stored: String) = searchFold(typed) in searchFold(stored)

    @Test
    fun caseIsIgnoredWhereALetterHasMoreThanTwoForms() {
        val pairs = listOf(
            // Greek: the small sigma is another one at the end of a word.
            "\u039a\u03a9\u03a3" to "\u039a\u03a9\u03a3\u03a4\u0391\u03a3",
            "\u03ba\u03c9\u03c3\u03c4\u03b1\u03c2 5" to "\u039a\u03a9\u03a3\u03a4\u0391\u03a3 5",
            // Turkish: an I with and one without a dot, each in both cases.
            "istanbul" to "\u0130STANBUL",
            "KAPALI" to "Kapal\u0131",
            // German: the sharp s is written as two capitals.
            "stra\u00dfe" to "STRASSE",
            "STRASSE" to "Stra\u00dfe",
        )
        for ((typed, stored) in pairs) assertTrue("$typed in $stored", found(typed, stored))
    }

    @Test
    fun whatLooksTheSameIsFoundAndAccentsCount() {
        assertTrue("a separate accent", found("caf\u00e9", "CAFE\u0301"))
        assertTrue("a no-break space", found("coffee house", "Coffee\u00a0House"))
        assertTrue("a soft hyphen", found("supermarket", "Super\u00admarket"))
        assertTrue("isolated by an app", found("market 5", "\u2068Market\u2069 5"))
        assertTrue("a mark and a space at the start", found("\u200e coffee", "Coffee"))
        assertTrue("a space and a mark at the end", found("coffee \u200e", "Coffee"))
        assertFalse(found("cafe", "Caf\u00e9"))
        assertFalse(found("\u0435\u043b\u043a\u0430", "\u0401\u041b\u041a\u0410"))
        assertFalse(found("coffeehouse", "Coffee\u00a0House"))
    }

    @Test
    fun armenianCapitalsAreFoundByTheLigature() {
        // As a bank writes it in capitals, and as a keyboard types it.
        assertEquals(searchFold("\u0565\u0580\u0587\u0561\u0576"), searchFold("\u0535\u0550\u0535\u054e\u0531\u0546"))
    }

    @Test
    fun theTwoLetterSpellingOfTheLigatureIsTheSame() {
        assertEquals(searchFold("\u0587"), searchFold("\u0565\u0582"))
        assertEquals(searchFold("\u0587"), searchFold("\u0535\u0552"))
        assertEquals(searchFold("\u0587"), searchFold("\u0535\u054e"))
    }

    @Test
    fun cyrillicIsOnlyLowered() {
        assertEquals("\u0451\u043b\u043a\u0430 \u0435\u043b\u044c", searchFold("\u0401\u041b\u041a\u0410 \u0415\u041b\u042c"))
    }
}
