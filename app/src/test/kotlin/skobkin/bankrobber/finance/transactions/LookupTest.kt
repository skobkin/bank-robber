package skobkin.bankrobber.finance.transactions

import org.junit.Assert.assertEquals
import org.junit.Test
import skobkin.bankrobber.finance.transactions.LookupFixtures.baseline
import skobkin.bankrobber.finance.transactions.LookupKind.BUDGET_TAG
import skobkin.bankrobber.finance.transactions.LookupKind.CATEGORY
import skobkin.bankrobber.finance.transactions.LookupKind.LABEL
import skobkin.bankrobber.finance.transactions.LookupKind.PAYEE
import skobkin.bankrobber.finance.transactions.LookupState.Available
import skobkin.bankrobber.finance.transactions.LookupState.NotConfigured
import skobkin.bankrobber.finance.transactions.LookupState.Unavailable
import skobkin.bankrobber.finance.transactions.TransactionType.EXPENSE
import skobkin.bankrobber.finance.transactions.TransactionType.INCOME

class LookupTest {
    private fun ids(kind: LookupKind, type: TransactionType?, state: LookupState = Available(baseline)) =
        choices(kind, type, state).map { it.externalId }

    private fun ref(externalId: String) = LookupFixtures.ref(externalId)

    @Test
    fun withoutASourceNothingIsOfferedAndNothingIsCalledMissing() {
        for (kind in LookupKind.entries) assertEquals(emptyList<String>(), ids(kind, EXPENSE, NotConfigured))
        assertEquals(Resolution.Unknown, resolve(ref("p01"), NotConfigured))
    }

    @Test
    fun theProductionSourceIsNotConfigured() = assertEquals(NotConfigured, NoLookupSource.state.value)

    @Test
    fun aRenamedItemStaysTheChosenOne() {
        val now = resolve(ref("p01"), Available(LookupFixtures.renamed("p01", "Example Foods")))

        assertEquals("Example Foods", (now as Resolution.Current).item.name)
        assertEquals("p01", now.item.externalId)
    }

    @Test
    fun anArchivedItemStaysReadableButIsNotOffered() {
        val state = Available(LookupFixtures.archived("c01"))

        assertEquals("Groceries", (resolve(ref("c01"), state) as Resolution.Archived).item.name)
        assertEquals(listOf("c03"), ids(CATEGORY, EXPENSE, state))
    }

    @Test
    fun aRemovedItemIsMissingAndNoNamesakeTakesItsPlace() {
        assertEquals(Resolution.Missing, resolve(ref("c01"), Available(LookupFixtures.removed("c01"))))
    }

    @Test
    fun anUnavailableSourceKeepsWhatItReadBefore() {
        val state = Unavailable(baseline)

        assertEquals("c01", (resolve(ref("c01"), state) as Resolution.Current).item.externalId)
        assertEquals(listOf("c01", "c03"), ids(CATEGORY, EXPENSE, state))
    }

    @Test
    fun anUnavailableSourceNeverMakesAnItemMissing() {
        assertEquals(Resolution.Unknown, resolve(ref("c01"), Unavailable(null)))
        assertEquals(Resolution.Unknown, resolve(ref("c01"), Unavailable(LookupFixtures.removed("c01"))))
        assertEquals(emptyList<String>(), ids(CATEGORY, EXPENSE, Unavailable(null)))
    }

    @Test
    fun anEqualIdOfAnotherSourceIsAnotherItem() {
        val state = Available(LookupFixtures.otherSource)

        assertEquals(Resolution.Unknown, resolve(ref("c01"), state))
        assertEquals(Resolution.Unknown, resolve(ref("p01"), state))
    }

    @Test
    fun anotherOwnerOrKindIsNeverTaken() {
        val state = Available(baseline)

        assertEquals(Resolution.Missing, resolve(ref("c01").copy(owner = "team-b"), state))
        assertEquals(Resolution.Missing, resolve(ref("c01").copy(owner = null), state))
        assertEquals(Resolution.Missing, resolve(ref("c01").copy(kind = PAYEE), state))
    }

    @Test
    fun categoriesFollowTheTypeOfTheEntry() {
        assertEquals(listOf("c02"), ids(CATEGORY, INCOME))
        assertEquals(listOf("c01", "c03"), ids(CATEGORY, EXPENSE))
        assertEquals(listOf("c01", "c03", "c02"), ids(CATEGORY, null))
    }

    @Test
    fun aCategoryWithoutADirectionIsAlwaysOffered() {
        val state = Available(
            baseline.copy(items = baseline.items + LookupItem(CATEGORY, "team-a", "c09", "Other")),
        )

        assertEquals(listOf("c09", "c02"), ids(CATEGORY, INCOME, state))
        assertEquals(listOf("c01", "c03", "c09"), ids(CATEGORY, EXPENSE, state))
    }

    @Test
    fun otherListsDoNotDependOnTheTypeAndLeaveArchivedItemsOut() {
        assertEquals(listOf("p01", "p02"), ids(PAYEE, INCOME))
        assertEquals(listOf("b01"), ids(BUDGET_TAG, null))
        assertEquals(listOf("l02", "l01"), ids(LABEL, EXPENSE))
    }

    @Test
    fun theOrderDoesNotDependOnTheOrderOfTheList() {
        val items = listOf(
            LookupItem(PAYEE, "b", "1", "Shop"),
            LookupItem(PAYEE, "a", "2", "shop"),
            LookupItem(PAYEE, "a", "1", "Shop"),
            LookupItem(PAYEE, null, "3", "Shop"),
            LookupItem(PAYEE, "a", "4", "Bakery"),
        )
        fun order(list: List<LookupItem>) = choices(PAYEE, null, Available(LookupSnapshot("s", list)))

        val expected = listOf("4", "3", "1", "2", "1")
        assertEquals(expected, order(items).map { it.externalId })
        assertEquals(order(items), order(items.reversed()))
    }
}
