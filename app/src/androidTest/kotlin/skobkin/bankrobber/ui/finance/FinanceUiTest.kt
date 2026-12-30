package skobkin.bankrobber.ui.finance

import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import androidx.activity.BackEventCompat
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import skobkin.bankrobber.BankRobberApp
import skobkin.bankrobber.LookupTestApp
import skobkin.bankrobber.MainActivity
import skobkin.bankrobber.finance.AccountDetails
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.IsoCurrencies
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.settings.AppSettings
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.SqliteFinanceRepository

/** Drives the real activity of the device test build, starting from an empty finance storage. */
@OptIn(ExperimentalTestApi::class)
abstract class FinanceUiTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    protected val app =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BankRobberApp
    protected val container get() = app.container

    init {
        // Never erase the data of a collecting install.
        check(app.packageName.endsWith(".devicetest")) { "Not the device test build" }
    }

    @Before
    fun emptyStorage() = clear()

    @After
    fun removeData() = clear()

    private fun clear() = runBlocking {
        // A test that filled the source of the classifications must not leave it to the next one.
        (app as LookupTestApp).lookups.state.value = LookupState.NotConfigured
        container.finance.reset()
        assertTrue(container.settings.update { AppSettings() })
    }

    protected val catalog: FinanceCatalog
        get() = (container.finance.state.value as FinanceState.Ready).catalog

    protected fun seed(transform: (FinanceCatalog) -> FinanceCatalog) = runBlocking {
        container.finance.update(transform)
    }

    protected fun FinanceCatalog.account(
        id: AccountId,
        institution: InstitutionId,
        name: String,
        code: String,
    ): FinanceCatalog {
        val next = useTemplate(checkNotNull(IsoCurrencies.find(code)), CurrencyId.random())
        return next.addAccount(id, institution, AccountDetails(name, checkNotNull(next.currencyByCode(code)).id))
    }

    protected fun await(matcher: SemanticsMatcher) = rule.waitUntilAtLeastOneExists(matcher, TIMEOUT)

    protected fun awaitText(text: String) = await(hasText(text))

    protected fun awaitGone(matcher: SemanticsMatcher) = rule.waitUntilDoesNotExist(matcher, TIMEOUT)

    protected fun awaitThat(condition: () -> Boolean) = rule.waitUntil(TIMEOUT) { condition() }

    /** The only node that matches, scrolled into view where something can scroll. */
    protected fun node(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        await(matcher)
        val found = rule.onNode(matcher)
        if (rule.onAllNodes(matcher and hasAnyAncestor(hasScrollAction())).fetchSemanticsNodes().isNotEmpty()) {
            found.performScrollTo()
        }
        return found
    }

    protected fun tap(matcher: SemanticsMatcher) {
        var target = node(matcher)
        awaitStill(target)
        // The keyboard may have come up late and covered it: a tap there would go to the keyboard.
        var tries = 0
        while (!isWhole(target) && tries++ < COVERED_TRIES) {
            target = node(matcher)
            awaitStill(target)
        }
        target.performClick()
        rule.waitForIdle()
    }

    /**
     * Waits until the node stands still. What follows the keyboard moves for a while after the screen is
     * idle, and a tap aimed at where it was is lost.
     */
    private fun awaitStill(node: SemanticsNodeInteraction) {
        var last: Rect? = null
        var since = 0L
        rule.waitUntil(TIMEOUT) {
            val bounds = node.fetchSemanticsNode().boundsInWindow
            val now = SystemClock.uptimeMillis()
            if (bounds != last) {
                last = bounds
                since = now
            }
            now - since >= STILL
        }
    }

    /** Not cut off by the window or by what it scrolls in, so that its middle can be tapped. */
    private fun isWhole(node: SemanticsNodeInteraction): Boolean {
        val found = node.fetchSemanticsNode()
        val shown = found.boundsInWindow
        return shown.height >= found.size.height - 1f && shown.width >= found.size.width - 1f
    }

    /** A button or row, outside of dialogs. */
    protected fun tap(text: String) = tap(hasText(text) and hasClickAction() and !hasAnyAncestor(isDialog()))

    protected fun tapInDialog(text: String) =
        tap(hasText(text) and hasClickAction() and hasAnyAncestor(isDialog()))

    protected fun tapIcon(description: String) = tap(hasContentDescription(description))

    protected fun field(label: String) = hasText(label) and hasSetTextAction()

    protected fun type(label: String, text: String) {
        node(field(label)).performTextReplacement(text)
        rule.waitForIdle()
    }

    protected val anyError = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)

    protected fun hasError(message: String) = SemanticsMatcher.expectValue(SemanticsProperties.Error, message)

    protected fun systemBack() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    /** A back gesture as of Android 16: the screen below shows before it is known whether this one goes. */
    protected fun systemBackGesture() {
        val back = rule.activity.onBackPressedDispatcher
        rule.runOnUiThread { back.dispatchOnBackStarted(backEvent(0f)) }
        rule.waitForIdle()
        rule.runOnUiThread { back.dispatchOnBackProgressed(backEvent(0.5f)) }
        rule.waitForIdle()
        systemBack()
    }

    private fun backEvent(progress: Float) = BackEventCompat(0f, 0f, progress, BackEventCompat.EDGE_LEFT)

    protected fun openFinance() = tap(FINANCE)

    protected fun openInstitution(name: String) {
        openFinance()
        tap(name)
        awaitText("Accounts")
    }

    protected companion object {
        const val FINANCE = "Institutions and accounts"
        const val TIMEOUT = 15_000L
        private const val STILL = 100L
        private const val COVERED_TRIES = 3
    }

    /** Changes the last byte of the payload of [id], so that it no longer authenticates. */
    protected fun damage(file: File, table: String, id: String) = runBlocking {
        val finance = container.finance as SqliteFinanceRepository
        finance.close()
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            val payload = db.rawQuery("SELECT payload FROM $table WHERE id = ?", arrayOf(id)).use {
                check(it.moveToFirst())
                it.getBlob(0)
            }
            payload[payload.lastIndex] = (payload.last().toInt() xor 1).toByte()
            db.execSQL("UPDATE $table SET payload = ? WHERE id = ?", arrayOf<Any>(payload, id))
        }
        finance.retry()
    }
}
