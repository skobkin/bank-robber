package skobkin.bankrobber.ui.finance.transactions

import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The dark theme with the largest common font size. */
@RunWith(AndroidJUnit4::class)
class TransactionDisplayTest : TransactionUiTestBase() {
    @After
    fun restoreDisplay() {
        shell("settings put system font_scale 1.0")
        shell("cmd uimode night no")
    }

    @Test
    fun actionsAreNotCutOffInTheDarkWithALargeFont() {
        store(purchase(), events = setOf(record()))
        shell("settings put system font_scale 2.0")
        shell("cmd uimode night yes")
        awaitThat { rule.activity.resources.configuration.fontScale == 2f }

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

    private fun shell(command: String) {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        val ignored = ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }
}
