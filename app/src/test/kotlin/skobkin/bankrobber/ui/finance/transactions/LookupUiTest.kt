package skobkin.bankrobber.ui.finance.transactions

import org.junit.Assert.assertEquals
import org.junit.Test
import skobkin.bankrobber.finance.transactions.LookupFixtures
import skobkin.bankrobber.finance.transactions.LookupState

class LookupUiTest {
    private fun shown(id: String, state: LookupState) = shownReference(LookupFixtures.ref(id), state)

    private val available = LookupState.Available(LookupFixtures.baseline)

    @Test
    fun theCurrentNameIsShownForAResolvedReference() {
        val state = LookupState.Available(LookupFixtures.renamed("p01", "Example Foods"))

        assertEquals(ShownReference("Example Foods", null, null), shown("p01", state))
    }

    @Test
    fun namesakesAreToldApartByOwner() {
        assertEquals(ShownReference("Example Market", "team-a", null), shown("p01", available))
        assertEquals(ShownReference("Example Market", "team-b", null), shown("p02", available))
        assertEquals(ShownReference("Daily spending", null, null), shown("b01", available))
    }

    @Test
    fun archivedMissingAndUnknownReferencesSayWhatTheyAre() {
        val archived = LookupState.Available(LookupFixtures.archived("b01"))
        val removed = LookupState.Available(LookupFixtures.removed("c01"))

        assertEquals(ReferenceMark.ARCHIVED, shown("b01", archived).mark)
        // The namesake that is left shows that the owner matters.
        assertEquals(ShownReference("Groceries", "team-a", ReferenceMark.MISSING), shown("c01", removed))
        assertEquals(
            ShownReference("Groceries", null, ReferenceMark.UNCHECKED),
            shown("c01", LookupState.Unavailable(null)),
        )
        assertEquals(
            ShownReference("Groceries", null, ReferenceMark.UNCHECKED),
            shown("c01", LookupState.Available(LookupFixtures.otherSource)),
        )
    }

    @Test
    fun anOutOfDateListStillNamesItsItems() {
        assertEquals(ShownReference("Daily spending", null, null), shown("b01", LookupState.Unavailable(LookupFixtures.baseline)))
    }

    @Test
    fun withoutASourceNoReferenceIsWarnedAbout() {
        assertEquals(ShownReference("Groceries", null, null), shown("c01", LookupState.NotConfigured))
    }
}
