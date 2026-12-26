package skobkin.bankrobber.ui.finance.transactions

import org.junit.Assert.assertEquals
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.LookupFixtures
import skobkin.bankrobber.finance.transactions.LookupItem
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupSnapshot
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.TransactionType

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
    }

    @Test
    fun aReferenceOfAnotherSourceSaysSoWhileThatSourceIsTheActiveOne() {
        val expected = ShownReference("Groceries", null, ReferenceMark.OTHER_SOURCE)

        assertEquals(expected, shown("c01", LookupState.Available(LookupFixtures.otherSource)))
        assertEquals(expected, shown("c01", LookupState.Unavailable(LookupFixtures.otherSource)))
    }

    @Test
    fun anOutOfDateListStillNamesItsItems() {
        assertEquals(ShownReference("Daily spending", null, null), shown("b01", LookupState.Unavailable(LookupFixtures.baseline)))
    }

    private fun rows(
        kind: LookupKind,
        state: LookupState = available,
        chosen: List<String> = emptyList(),
        query: String = "",
        type: TransactionType = TransactionType.EXPENSE,
    ) = pickerRows(state, kind, type, chosen.map(LookupFixtures::ref), query)
        .map { Triple(it.ref.externalId, it.owner, it.chosen) }

    @Test
    fun aPickerRowNamesTheOwnerExactlyWhereTheFieldWill() {
        val items = LookupFixtures.baseline.items + LookupItem(LookupKind.LABEL, "team-b", "l09", "Travel")
        val state = LookupState.Available(LookupFixtures.baseline.copy(items = items))

        // The namesake of team-a is on the entry already and not offered.
        assertEquals(
            listOf(Triple("l02", null, false), Triple("l09", "team-b", false)),
            rows(LookupKind.LABEL, state, chosen = listOf("l01")),
        )
        // Archived namesakes count too.
        val archived = LookupState.Available(LookupFixtures.archived("p02"))
        assertEquals(listOf(Triple("p01", "team-a", false)), rows(LookupKind.PAYEE, archived))
    }

    @Test
    fun thePickerMarksTheChosenItemAndSearchesWithoutSurroundingSpaces() {
        assertEquals(
            listOf(Triple("p01", "team-a", true), Triple("p02", "team-b", false)),
            rows(LookupKind.PAYEE, chosen = listOf("p01"), query = "  market "),
        )
        assertEquals(emptyList<Any>(), rows(LookupKind.PAYEE, query = "former"))
        assertEquals(emptyList<Any>(), rows(LookupKind.PAYEE, LookupState.NotConfigured))
    }

    private fun emptyText(chosen: List<String>, query: String = "", state: LookupState = available) =
        emptyPickerText(state, LookupKind.LABEL, TransactionType.EXPENSE, chosen.map(LookupFixtures::ref), query)

    @Test
    fun anEmptyLabelPickerSaysWhetherAllAreOnAlreadyOrNothingMatches() {
        val both = listOf("l01", "l02")

        assertEquals(R.string.lookup_all_labels_on, emptyText(both))
        assertEquals(R.string.lookup_no_match, emptyText(both, "nothing like it"))
        assertEquals(R.string.lookup_no_match, emptyText(listOf("l01"), "nothing like it"))
        // The one that matches is on already, another one is not.
        assertEquals(R.string.lookup_matching_labels_on, emptyText(listOf("l01"), "travel"))
        assertEquals(R.string.lookup_empty, emptyText(emptyList(), state = LookupState.Available(LookupSnapshot("s", emptyList()))))
    }

    @Test
    fun withoutASourceNoReferenceIsWarnedAbout() {
        assertEquals(ShownReference("Groceries", null, null), shown("c01", LookupState.NotConfigured))
    }
}
