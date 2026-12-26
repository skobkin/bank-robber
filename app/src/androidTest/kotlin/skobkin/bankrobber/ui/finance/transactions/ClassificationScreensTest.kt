package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.LookupTestApp
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.transactions.LookupFixtures
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.PartialMoney
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionLimits
import skobkin.bankrobber.finance.transactions.TransactionType

/** Classifications on the real activity and storage, with the lists of the specification's fixtures. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ClassificationScreensTest : TransactionUiTestBase() {
    private fun lists(state: LookupState) {
        (app as LookupTestApp).lookups.state.value = state
        rule.waitForIdle()
    }

    private val available = LookupState.Available(LookupFixtures.baseline)

    private fun ref(externalId: String) = LookupFixtures.ref(externalId)

    private fun entry() = purchase().copy(merchant = RAW_MERCHANT)

    private fun classified() = entry().copy(
        category = ref("c01"),
        payee = ref("p01"),
        budgetTag = ref("b01"),
        labels = listOf(ref("l01"), ref("l02")),
    )

    private fun Transaction.references(): String = listOfNotNull(category, payee, budgetTag)
        .plus(labels).joinToString("\n") { Json.encodeToString(LookupRef.serializer(), it) }

    private fun openEntry() {
        openTransactions()
        tap(row(RAW_MERCHANT))
        awaitText("Edit")
    }

    private fun showClassifications() = tap(SHOW)

    private fun choose(button: String, item: String) {
        tap(hasText(button, substring = true) and hasClickAction() and !hasAnyAncestor(isDialog()))
        tapInDialog(item)
        awaitGone(isDialog())
    }

    @Test
    fun whatIsChosenInThePickersStaysThroughSavingRecreationAndAnEdit() {
        lists(available)
        val entry = entry()
        store(entry)
        openEntry()
        tap("Edit")
        showClassifications()

        choose("Category:", "Groceries \u00b7 team-a")
        choose("Payee:", "Example Market \u00b7 team-a")
        choose("Budget tag:", "Daily spending")
        choose("Add label", "Travel")
        choose("Add label", "Foreign currency")
        rule.activityRule.scenario.recreate()
        awaitText("Category: Groceries \u00b7 team-a")
        tap("Save")
        awaitText("Edit")
        assertEquals(classified().references(), stored(entry).references())

        rule.activityRule.scenario.recreate()
        awaitText("Groceries \u00b7 team-a")
        tap("Edit")
        type("Description", "Weekly")
        rule.activityRule.scenario.recreate()
        node(field("Description")).assertTextContains("Weekly")
        tap("Save")
        awaitText("Edit")

        val result = stored(entry)
        assertEquals("Weekly", result.description)
        assertEquals(RAW_MERCHANT, result.merchant)
        assertEquals(classified().references(), result.references())
    }

    @Test
    fun theDetailScreenSaysWhatBecameOfAReferenceAndKeepsIt() {
        lists(available)
        val entry = classified()
        store(entry)
        openEntry()
        awaitText("Example Market \u00b7 team-a")

        lists(LookupState.Available(LookupFixtures.renamed("p01", "Example Foods")))
        awaitText("Example Foods")

        lists(LookupState.Available(LookupFixtures.archived("c01")))
        awaitText("Groceries \u00b7 team-a (archived)")

        lists(LookupState.Available(LookupFixtures.removed("c01")))
        awaitText("Groceries \u00b7 team-a (no longer in the list)")

        lists(LookupState.Unavailable(LookupFixtures.baseline))
        awaitText("Groceries \u00b7 team-a")

        lists(LookupState.Unavailable(null))
        awaitText("Groceries (cannot be checked now)")

        lists(LookupState.Available(LookupFixtures.otherSource))
        awaitText("Groceries (from another source)")
        rule.onNode(hasText("Utilities", substring = true)).assertDoesNotExist()

        lists(LookupState.NotConfigured)
        awaitText("Groceries")
        rule.onNode(hasText("cannot be checked", substring = true)).assertDoesNotExist()
        assertEquals(entry.references(), stored(entry).references())
    }

    @Test
    fun aChangeOfTheSourceUnderAnOpenPickerLosesNothing() {
        lists(available)
        val entry = classified()
        store(entry)
        openEntry()
        tap("Edit")
        type("Description", "Typed")
        tap(hasText("Category:", substring = true) and hasClickAction())
        awaitText("Choose a category")

        lists(LookupState.Available(LookupFixtures.otherSource))
        awaitText("Utilities")
        lists(LookupState.Unavailable(null))
        awaitText("The lists are not available now.")
        rule.activityRule.scenario.recreate()
        awaitText("Choose a category")
        tapIcon("Close the list")

        node(field("Description")).assertTextContains("Typed")
        node(hasText("Category: Groceries (cannot be checked now)")).assertExists()
        lists(LookupState.Available(LookupFixtures.otherSource))
        awaitText("Category: Groceries (from another source)")
        tap("Save")
        awaitText("Edit")
        assertEquals(entry.references(), stored(entry).references())
    }

    @Test
    fun anOutOfDateListIsOfferedAndSaysSo() {
        lists(LookupState.Unavailable(LookupFixtures.baseline))
        store(entry())
        openEntry()
        tap("Edit")
        showClassifications()
        awaitText(OUTDATED)

        tap(hasText("Payee:", substring = true) and hasClickAction())

        await(hasText(OUTDATED) and hasAnyAncestor(isDialog()))
        tapInDialog("Example Market \u00b7 team-b")
        awaitText("Payee: Example Market \u00b7 team-b")
    }

    @Test
    fun withoutASourceAnEntryIsApprovedWithoutClassification() {
        val entry = entry()
        store(entry)
        openEntry()
        tap("Edit")
        showClassifications()
        awaitText(NOT_CONFIGURED)
        rule.onNode(hasText("Category:", substring = true)).assertDoesNotExist()
        rule.onNode(hasText("Add label")).assertDoesNotExist()

        tap("Approve")

        awaitText("Return to review")
        assertEquals(Review.APPROVED, stored(entry).review)
        assertNull(stored(entry).category)
    }

    @Test
    fun withoutASourceStoredReferencesAreShownAndCanBeRemoved() {
        val entry = classified()
        store(entry)
        openEntry()
        tap("Edit")
        awaitText(NOT_CONFIGURED)
        awaitText("Category: Groceries")

        tap("Remove category")
        tapIcon("Remove label Travel")
        tap("Save")

        awaitText("Edit")
        val result = stored(entry)
        assertNull(result.category)
        assertEquals(listOf(ref("l02")), result.labels)
        assertEquals(ref("p01"), result.payee)
    }

    @Test
    fun aSwitchToIncomeAsksAboutTheCategoryAndOffersTheIncomeOneOnly() {
        lists(available)
        val entry = classified()
        store(entry, SaveAs.DRAFT)
        openEntry()
        tap("Edit")

        tap(hasText("Income") and hasClickAction())
        await(hasText("Category: Groceries \u00b7 team-a", substring = true) and hasAnyAncestor(isDialog()))
        tapInDialog("Change")
        awaitGone(isDialog())
        tap(hasText("Category:", substring = true) and hasClickAction())

        await(hasText("Rewards") and hasAnyAncestor(isDialog()))
        rule.onNode(hasText("Groceries", substring = true) and hasAnyAncestor(isDialog())).assertDoesNotExist()
    }

    @Test
    fun anArchivedItemIsNotOffered() {
        lists(available)
        store(entry())
        openEntry()
        tap("Edit")
        showClassifications()

        tap(hasText("Category:", substring = true) and hasClickAction())

        await(hasText("Groceries \u00b7 team-b") and hasAnyAncestor(isDialog()))
        rule.onNode(hasText("Retired category")).assertDoesNotExist()
    }

    @Test
    fun aFullListOfLabelsSaysSoAndTakesNoMore() {
        lists(available)
        val labels = (1..TransactionLimits.LABELS).map { ref("l01").copy(externalId = "x$it", name = "Label $it") }
        store(entry().copy(labels = labels))
        openEntry()
        tap("Edit")

        node(hasText("A transaction can have at most 50 labels."))
        node(hasText("Add label") and hasClickAction()).assertIsNotEnabled()
    }

    @Test
    fun theConflictViewNamesReferencesLikeTheOtherScreens() {
        lists(available)
        val entry = classified()
        val revision = store(entry).revision
        openEntry()
        tap("Edit")
        choose("Payee:", "Example Market \u00b7 team-b")
        store(entry.copy(payee = ref("p03")), SaveAs.KEEP, base = revision)

        tap("Save")
        awaitText("This transaction changed in the meantime")
        tapInDialog("Keep my changes on the new version")

        await(hasText("Mine: Example Market \u00b7 team-b") and isSelectable())
        await(hasText("Stored: Former shop (archived)") and isSelectable())
    }

    @Test
    fun theMergePreviewNamesReferencesLikeTheOtherScreens() {
        val savings = AccountId.random()
        seed { it.account(savings, institution, "Savings", "KZT") }
        lists(LookupState.Available(LookupFixtures.archived("c01")))
        store(classified())
        store(purchase(savings).copy(type = TransactionType.INCOME, original = PartialMoney.NONE, merchant = null))
        openEntry()

        tap("Change to transfer")
        tapInDialog("Combine with another transaction")
        awaitText("Combine with")
        tap(row(shown("10072.38", "KZT")))

        awaitText("Merge into a transfer")
        awaitPart("From: Category: Groceries \u00b7 team-a (archived)")
        awaitPart("From: Payee: Example Market \u00b7 team-a")
    }

    private companion object {
        const val RAW_MERCHANT = "EXAMPLE MKT 05"
        const val SHOW = "Category, payee, budget tag and labels"
        const val NOT_CONFIGURED = "No source of classifications is set up, so there is nothing to choose from."
        const val OUTDATED = "The lists could not be updated and may be out of date."
    }
}
