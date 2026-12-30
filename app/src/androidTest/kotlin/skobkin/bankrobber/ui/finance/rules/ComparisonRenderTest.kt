package skobkin.bankrobber.ui.finance.rules

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.HistorySnapshot
import skobkin.bankrobber.storage.RuleRepository
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.UnreadableRule
import skobkin.bankrobber.ui.BankRobberTheme
import skobkin.bankrobber.ui.finance.transactions.ProvideLookups
import java.io.File
import kotlin.coroutines.CoroutineContext

/** Renders and reads only: no taps, typing or scrolling. */
@RunWith(AndroidJUnit4::class)
class ComparisonRenderTest : RuleEditorUiTest() {
    @Test
    fun aComparisonShowsItsCountsAndTheNotificationsThatWouldChange() {
        seedBank()
        record(PURCHASE)
        val id = save(cardPurchase())
        lateinit var model: RuleEditorViewModel
        rule.runOnUiThread {
            model = RuleEditorViewModel(
                container.finance,
                container.rules,
                container.events,
                container.lookups,
                SavedStateHandle(),
                RuleTarget.Existing(id),
            )
            rule.activity.setContent {
                BankRobberTheme {
                    ProvideLookups(container.lookups) { ComparisonScreen(model, onOpen = {}, onBack = {}) }
                }
            }
        }
        awaitThat { model.editing != null }
        await(hasText("Nothing is compared yet."))

        rule.runOnUiThread {
            model.edit { it.copy(values = it.values.copy(description = "Card")) }
            model.comparison.start()
        }

        await(hasText("What would change") and isHeading())
        await(hasText("Read differently", substring = true))
        await(hasText("Different: Description"))
        await(hasText("Ready to use"))
    }

    private val bakery = "Purchase 99 \u20bd at Bakery. Balance 2 901 \u20bd"

    @Test
    fun aRunningComparisonSaysHowFarItIs() {
        val event = stored(PURCHASE)
        // A progress that goes on would never let the screen be idle, so the run is held back.
        var held: RuleEditorViewModel? = null
        val holding = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (held?.comparison?.state?.value !is ComparisonState.Running) {
                    Dispatchers.Default.dispatch(context, block)
                }
            }
        }
        val model = shown(HistorySnapshot(List(1_000) { event }, loading = false), dispatcher = holding)
        held = model

        rule.runOnUiThread { model.comparison.start() }

        await(hasText("0 of 1,000 notifications checked"))
        await(hasText("Cancel"))
        screenshot("running")
        rule.runOnUiThread { model.comparison.cancel() }
    }

    @Test
    fun aStoppedHistoryOffersARetry() {
        val model = shown(HistorySnapshot(loading = true, stopped = true))

        rule.runOnUiThread { model.comparison.start() }

        await(hasText("could not all be read", substring = true))
        await(hasText("Retry"))
        screenshot("stopped")
    }

    @Test
    fun unreadableRecordsAreNamedAsOfTheWholeHistory() {
        val model = shown(HistorySnapshot(listOf(stored(PURCHASE)), unreadableCount = 3, loading = false))

        rule.runOnUiThread { model.comparison.start() }

        await(hasText("3 records in the whole history could not be read", substring = true))
        await(hasText("Nothing would change for these notifications."))
        screenshot("unreadable")
    }

    @Test
    fun aLongListIsFoldedUntilItIsOpened() {
        val events = List(40) { stored(bakery, it) }
        val model = shown(HistorySnapshot(events, loading = false))
        rule.runOnUiThread {
            model.edit { it.copy(values = it.values.copy(description = "Card")) }
            model.comparison.start()
        }
        await(hasText("40 notifications"))
        awaitGone(hasText("Different: Description"))
        screenshot("list-folded")

        rule.runOnUiThread { model.comparison.toggle(Change.CHANGED) }

        await(hasText("Different: Description") and hasAnyAncestor(hasScrollAction()))
        screenshot("list-open")
    }

    @Test
    fun whatCannotBeCheckedIsSaidBeforeAnythingAboutChanges() {
        val model = shown(
            HistorySnapshot(listOf(stored(PURCHASE), stored(bakery, 1)), loading = false),
            unreadableRule = true,
        )

        rule.runOnUiThread { model.comparison.start() }

        await(hasText("2 notifications cannot be checked", substring = true))
        awaitGone(hasText("Nothing would change for these notifications."))
        screenshot("unchecked")
    }

    @Test
    fun aRuleMovedToAnotherAppSaysWhatIsNotCompared() {
        val model = shown(HistorySnapshot(listOf(stored(PURCHASE)), loading = false))

        rule.runOnUiThread {
            model.edit { it.copy(packageName = "com.example.other") }
            model.comparison.start()
        }

        await(hasText("This rule is saved for another app.", substring = true))
        await(hasText("No notifications of this app are recorded", substring = true))
        screenshot("other-app")
    }

    @Test
    fun theSameComparisonIsThereAfterANotificationWasOpened() {
        seedBank()
        record(PURCHASE)
        val id = save(cardPurchase())
        lateinit var nav: NavHostController
        rule.runOnUiThread {
            rule.activity.setContent {
                nav = rememberNavController()
                BankRobberTheme {
                    ProvideLookups(container.lookups) {
                        NavHost(nav, startDestination = "start") {
                            composable("start") {}
                            composable("event") { Text("The notification") }
                            ruleGraph(nav, container) { nav.navigate("event") }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.runOnUiThread { nav.navigate("finance/rule-editor?routeRule=${id.value}") }
        await(hasText("Compare with history"))
        lateinit var model: RuleEditorViewModel
        rule.runOnUiThread {
            model = ViewModelProvider(nav.getBackStackEntry(RULE_EDITOR_ROUTE))[RuleEditorViewModel::class.java]
            nav.navigate("finance/rule-comparison")
        }
        await(hasText("Nothing is compared yet."))
        rule.runOnUiThread { model.comparison.start() }
        await(hasText("Nothing would change for these notifications."))
        val made = model.comparison.state.value

        rule.runOnUiThread { nav.navigate("event") }
        await(hasText("The notification"))
        rule.runOnUiThread { nav.popBackStack() }

        await(hasText("Nothing would change for these notifications."))
        assertSame(made, model.comparison.state.value)
    }

    private fun stored(text: String, number: Int = 0): StoredEvent {
        val id = record(text)
        val found = runBlocking { container.events.find(id) } as EventLookup.Found
        return found.event.copy(seq = number.toLong())
            .also { runBlocking { container.events.delete(id) } }
            .let { it.copy(event = it.event.copy(id = "$id-$number")) }
    }

    /** The screen over a history that says [history], with the saved card purchase in the editor. */
    private fun shown(
        history: HistorySnapshot,
        unreadableRule: Boolean = false,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): RuleEditorViewModel {
        seedBank()
        val id = save(cardPurchase())
        val events = object : EventRepository by container.events {
            // Like the real one, it does not end.
            override val history = MutableStateFlow(history)
        }
        val rules = object : RuleRepository by container.rules {
            override val state = if (unreadableRule) {
                val ready = container.rules.state.value as RulesState.Ready
                MutableStateFlow(RulesState.Ready(ready.rules, listOf(UnreadableRule(9, institution))))
            } else {
                container.rules.state
            }
        }
        lateinit var model: RuleEditorViewModel
        rule.runOnUiThread {
            model = RuleEditorViewModel(
                container.finance,
                rules,
                events,
                container.lookups,
                SavedStateHandle(),
                RuleTarget.Existing(id),
                dispatcher,
            )
            rule.activity.setContent {
                BankRobberTheme {
                    ProvideLookups(container.lookups) { ComparisonScreen(model, onOpen = {}, onBack = {}) }
                }
            }
        }
        awaitThat { model.editing != null }
        return model
    }

    /** Kept as a file only when the run asks for it, as `-e screenshots <prefix>`. */
    private fun screenshot(name: String) {
        val prefix = InstrumentationRegistry.getArguments().getString("screenshots") ?: return
        rule.waitForIdle()
        // The frame has to reach the display.
        SystemClock.sleep(1_000)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val folder = File(app.getExternalFilesDir(null), "comparison").apply { mkdirs() }
        File(folder, "$prefix-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
