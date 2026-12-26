package skobkin.bankrobber.finance.transactions

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchTextTest {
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
