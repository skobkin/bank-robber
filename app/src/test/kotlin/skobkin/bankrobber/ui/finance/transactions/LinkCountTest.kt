package skobkin.bankrobber.ui.finance.transactions

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkCountTest {
    @Test
    fun aCountThatArrivesInTimeIsKnown() = runTest {
        assertEquals(3, knownCount { delay(500); 3 })
    }

    @Test
    fun aLateOrFailingCountIsNotKnown() = runTest {
        assertNull(knownCount { delay(1_500); 3 })
        assertNull(knownCount { error("The storage fails") })
        assertNull(knownCount { null })
    }
}
