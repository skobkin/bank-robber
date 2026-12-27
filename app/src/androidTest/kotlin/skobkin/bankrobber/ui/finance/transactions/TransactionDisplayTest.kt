package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The dark theme with the largest common font size. */
@RunWith(AndroidJUnit4::class)
class TransactionDisplayTest : TransactionUiTestBase() {
    @Test
    fun actionsAreNotCutOffInTheDarkWithALargeFont() {
        store(purchase(), events = setOf(record()))
        useDarkTheme()
        useLargeFont()

        openTransactions()
        for (chip in listOf("Needs review (1)", "Drafts (0)", "Approved", "Ignored", "All")) {
            assertWhole(hasText(chip) and isSelectable())
        }
        tap(row())
        for (action in listOf("Approve", "Ignore", "Delete")) assertWhole(hasText(action) and hasClickAction())
        for (chip in listOf("Unknown", "Pending", "Settled")) assertWhole(hasText(chip) and isSelectable())

        tap("Delete")
        for (action in listOf("Delete", "Cancel")) {
            rule.onNode(
                hasText(action) and hasClickAction() and
                    hasAnyAncestor(isDialog()),
            ).assertIsDisplayed()
        }
    }

    private fun assertWhole(matcher: SemanticsMatcher) {
        val found = node(matcher)
        found.assertIsDisplayed()
        val semantics = found.fetchSemanticsNode()
        assertEquals(semantics.size.width.toFloat(), semantics.boundsInRoot.width, 1f)
        assertEquals(semantics.size.height.toFloat(), semantics.boundsInRoot.height, 1f)
    }
}
