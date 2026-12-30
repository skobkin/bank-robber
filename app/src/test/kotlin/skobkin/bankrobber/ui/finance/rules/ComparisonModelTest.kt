package skobkin.bankrobber.ui.finance.rules

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.capture.FakeEvents
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.transactions.NoLookupSource
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.HistorySnapshot
import skobkin.bankrobber.storage.StorageProblem
import skobkin.bankrobber.storage.StorageStatus
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.institutions.restored

/** The comparison as the model of the editor feeds and keeps it. */
class ComparisonModelTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val rule = Bank.rule("Pay {booked}")
    private val finance = FakeFinanceRepository(Bank.catalog)
    private val rules = FakeRuleRepository().also { it.add(rule) }
    private val saved = SavedStateHandle()
    private val history = MutableStateFlow(
        HistorySnapshot(listOf(StoredEvent(1, Bank.event("Pay 100 \u20bd at Secretshop"), null)), loading = false),
    )

    private val status = MutableStateFlow(StorageStatus())

    /** What [EventRepository.retry] brings. */
    private var recovered: HistorySnapshot? = null
    private val events = object : EventRepository by FakeEvents() {
        override val history = this@ComparisonModelTest.history
        override val status = this@ComparisonModelTest.status

        override suspend fun retry() {
            recovered?.let { this@ComparisonModelTest.history.value = it }
        }
    }

    private fun model(handle: SavedStateHandle = saved) = RuleEditorViewModel(
        finance, rules, events, NoLookupSource, handle, RuleTarget.Existing(rule.id), Dispatchers.Unconfined,
    )

    private val RuleEditorViewModel.compared get() = comparison.state.value

    @Test
    fun anEditOfTheDraftDiscardsItsComparison() {
        val model = model()
        model.comparison.start()
        assertEquals(1, (model.compared as ComparisonState.Done).result.compared)

        model.edit { it.copy(name = "Renamed") }

        assertEquals(ComparisonState.Idle(Idle.DISCARDED), model.compared)
    }

    @Test
    fun onlyThatItWasMadeSurvivesRecreation() {
        val model = model()
        val before = saved.keys()

        model.comparison.start()

        assertEquals(setOf("compared"), saved.keys() - before)
        assertEquals(true, saved.get<Boolean>("compared"))
        assertTrue(model.compared is ComparisonState.Done)
        assertEquals(ComparisonState.Idle(Idle.LOST), model(saved.restored()).compared)
    }

    @Test
    fun aRunThatWasNotFinishedIsNotSaidToBeLost() {
        history.value = HistorySnapshot()
        val model = model()
        model.comparison.start()
        model.comparison.cancel()

        assertEquals(ComparisonState.Idle(Idle.NONE), model(saved.restored()).compared)
    }

    @Test
    fun retryingAStoppedHistoryLetsTheComparisonGoOn() {
        val loaded = history.value
        history.value = HistorySnapshot(loading = true, stopped = true)
        recovered = loaded
        val model = model()
        model.comparison.start()
        assertEquals(ComparisonState.Stopped, model.compared)

        model.retryHistory()

        assertEquals(1, (model.compared as ComparisonState.Done).result.compared)
        assertNull(model.error)
    }

    @Test
    fun retryingWhileTheProblemStaysSaysSo() {
        history.value = HistorySnapshot(loading = true, stopped = true)
        status.value = StorageStatus(problem = StorageProblem.DATABASE_UNAVAILABLE)
        val model = model()
        model.comparison.start()

        model.retryHistory()

        assertEquals(R.string.failed_retry, model.error)
        assertEquals(ComparisonState.Stopped, model.compared)
    }
}
