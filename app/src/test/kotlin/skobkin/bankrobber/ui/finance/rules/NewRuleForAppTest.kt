package skobkin.bankrobber.ui.finance.rules

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.capture.FakeEvents
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.rules.NumberFormat
import skobkin.bankrobber.finance.transactions.NoLookupSource
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule

/** The rule that the check of a notification starts for its app. */
class NewRuleForAppTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val finance = FakeFinanceRepository(Bank.catalog)
    private val rules = FakeRuleRepository()

    private fun model(target: RuleTarget, saved: SavedStateHandle = SavedStateHandle()) =
        RuleEditorViewModel(finance, rules, FakeEvents(), NoLookupSource, saved, target, Dispatchers.Unconfined)

    @Test
    fun `it has the app, its institution, how its numbers are read and the notification to try`() {
        rules.add(Bank.rule("Pay {booked}").copy(numbers = NumberFormat.COMMA_DECIMAL))

        val model = model(RuleTarget.New(packageName = Bank.APP, sampleId = "event"))

        val draft = checkNotNull(model.editing).draft
        assertEquals(Bank.APP, draft.packageName)
        assertEquals(Bank.id, draft.institutionId)
        assertEquals(NumberFormat.COMMA_DECIMAL, draft.numbers)
        assertEquals(listOf("₽"), draft.signs.map { it.sign })
        assertEquals("event", model.sampleId)
        assertEquals(false, model.isDirty())
    }

    @Test
    fun `an app of no institution leaves it open`() {
        val model = model(RuleTarget.New(packageName = "com.example.unknown", sampleId = "event"))

        assertNull(checkNotNull(model.editing).draft.institutionId)
    }

    @Test
    fun `another notification chosen to try it stays chosen after recreation`() {
        val saved = SavedStateHandle()
        val target = RuleTarget.New(packageName = Bank.APP, sampleId = "event")
        model(target, saved).pickSample("another")

        assertEquals("another", model(target, saved).sampleId)
    }
}
