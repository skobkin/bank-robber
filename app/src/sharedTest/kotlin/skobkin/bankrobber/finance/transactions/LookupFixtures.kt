package skobkin.bankrobber.finance.transactions

import skobkin.bankrobber.finance.transactions.CategoryDirection.EXPENSE
import skobkin.bankrobber.finance.transactions.CategoryDirection.INCOME
import skobkin.bankrobber.finance.transactions.LookupKind.BUDGET_TAG
import skobkin.bankrobber.finance.transactions.LookupKind.CATEGORY
import skobkin.bankrobber.finance.transactions.LookupKind.LABEL
import skobkin.bankrobber.finance.transactions.LookupKind.PAYEE

/** The synthetic lists of the specification's fixture file, and its changes to them. */
object LookupFixtures {
    val baseline = LookupSnapshot(
        "test-source-a",
        listOf(
            LookupItem(CATEGORY, "team-a", "c01", "Groceries", direction = EXPENSE),
            LookupItem(CATEGORY, "team-a", "c02", "Rewards", direction = INCOME),
            LookupItem(CATEGORY, "team-b", "c03", "Groceries", direction = EXPENSE),
            LookupItem(CATEGORY, "team-a", "c04", "Retired category", archived = true, direction = EXPENSE),
            LookupItem(PAYEE, "team-a", "p01", "Example Market"),
            LookupItem(PAYEE, "team-b", "p02", "Example Market"),
            LookupItem(PAYEE, "team-a", "p03", "Former shop", archived = true),
            LookupItem(BUDGET_TAG, "team-a", "b01", "Daily spending"),
            LookupItem(LABEL, "team-a", "l01", "Travel"),
            LookupItem(LABEL, "team-a", "l02", "Foreign currency"),
            LookupItem(LABEL, "team-a", "l03", "Legacy", archived = true),
        ),
    )

    /** Another source, whose `c01` is something else. */
    val otherSource = LookupSnapshot(
        "test-source-b",
        listOf(LookupItem(CATEGORY, "team-a", "c01", "Utilities", direction = EXPENSE)),
    )

    fun item(externalId: String): LookupItem = baseline.items.single { it.externalId == externalId }

    /** The reference a selection of the baseline's item stores. */
    fun ref(externalId: String): LookupRef = baseline.ref(item(externalId))

    fun renamed(externalId: String, name: String) = changed(externalId) { it.copy(name = name) }

    fun archived(externalId: String) = changed(externalId) { it.copy(archived = true) }

    fun removed(externalId: String) = baseline.copy(items = baseline.items.filter { it.externalId != externalId })

    private fun changed(externalId: String, change: (LookupItem) -> LookupItem) =
        baseline.copy(items = baseline.items.map { if (it.externalId == externalId) change(it) else it })
}
