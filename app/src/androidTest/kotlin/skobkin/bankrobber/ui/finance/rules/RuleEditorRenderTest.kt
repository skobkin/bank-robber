package skobkin.bankrobber.ui.finance.rules

import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isHeading
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.Limits
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.BankRobberTheme
import skobkin.bankrobber.ui.finance.transactions.ProvideLookups

/** Renders and reads only: no taps, typing or scrolling. */
@RunWith(AndroidJUnit4::class)
class RuleEditorRenderTest : RuleEditorUiTest() {
    private fun show(target: RuleTarget): RuleEditorViewModel {
        lateinit var model: RuleEditorViewModel
        rule.runOnUiThread {
            model = RuleEditorViewModel(
                container.finance,
                container.rules,
                container.events,
                container.lookups,
                SavedStateHandle(),
                target,
            )
        }
        content { RuleEditorScreen(model, isNew = target is RuleTarget.New) {} }
        return model
    }

    private fun content(shown: @Composable () -> Unit) {
        rule.runOnUiThread {
            rule.activity.setContent { BankRobberTheme { ProvideLookups(container.lookups) { shown() } } }
        }
    }

    private fun tried(rule: Rule, text: String): RuleEditorViewModel {
        val id = record(text)
        val model = show(RuleTarget.Existing(save(rule)))
        awaitThat { model.editing != null }
        this.rule.runOnUiThread { model.pickSample(id) }
        awaitThat { model.preview.value?.alone != null }
        return model
    }

    @Test
    fun aNewRuleShowsItsSectionsAsHeadings() {
        seedBank()

        show(RuleTarget.New(institution))

        for (heading in listOf("Where it comes from", "The rule", "When it applies", "What it is", "What to read")) {
            await(hasText(heading) and isHeading())
        }
        await(hasText("Institution: Example Bank"))
        await(hasContentDescription("Choose a notification to try the rule."))
        awaitGone(anyError)
    }

    @Test
    fun aRuleThatReadsItsSampleMarksAndNamesWhatItRead() {
        seedBank()

        val model = tried(cardPurchase(), PURCHASE)

        await(hasText("Amount: \u201c1 250,50 \u20bd\u201d"))
        await(hasText("Shop or person: \u201cCoffee House\u201d"))
        await(hasContentDescription("Result: ", substring = true))
        rule.runOnUiThread { model.showResult(true) }
        await(hasText("This rule alone") and isHeading())
        await(hasText("from the text", substring = true))
    }

    @Test
    fun aRefusedSaveMarksTheNameAndAsksForACondition() {
        seedBank()
        val model = show(RuleTarget.New(institution))
        // Only a form that is on screen moves to what is at fault.
        await(hasText("Name"))

        rule.runOnUiThread { model.save() }

        await(anyError and hasSetTextAction() and isFocused())
        // The messages further down must not scroll it away. The pause lets their scrolls end.
        // Waiting through the rule lets the clock of the composition run, as it does in the app.
        val until = SystemClock.uptimeMillis() + 3000
        rule.waitUntil(8000) { SystemClock.uptimeMillis() > until }
        rule.onNode(anyError and hasSetTextAction() and isFocused()).assertIsDisplayed()
        await(hasText("Add at least one thing that has to be true.", substring = true))
    }

    @Test
    fun aRuleNotFinishedYetIsNotSaidToHaveMarkedMistakes() {
        seedBank()
        val id = record(PURCHASE)
        val model = show(RuleTarget.New(institution))
        awaitThat { model.editing != null }

        rule.runOnUiThread {
            model.edit { it.copy(packageName = APP) }
            model.pickSample(id)
        }

        await(hasContentDescription("Not finished: add a condition", substring = true))
        rule.runOnUiThread { model.showResult(true) }
        await(hasText("This rule is not finished yet.", substring = true))
        awaitGone(hasText("marked at their fields", substring = true))
    }

    @Test
    fun anUnclearAmountIsMarkedAsUnclear() {
        seedBank()

        tried(cardPurchase(), "Purchase 1,234 \u20bd at Coffee House. Balance 3 000 \u20bd")

        await(hasText("Amount: unclear, \u201c1,234 \u20bd\u201d"))
    }

    @Test
    fun aRuleChangedElsewhereIsSaidInTheBarAndAtTheTop() {
        seedBank()
        val saved = cardPurchase()
        save(saved)
        val model = show(RuleTarget.Existing(saved.id))
        awaitThat { model.editing != null }

        rule.runOnUiThread { model.edit { it.copy(name = "Mine") } }
        runBlocking { container.rules.save(saved.copy(name = "Theirs"), 1) }

        await(hasText("Discard mine"))
        await(hasContentDescription("Not saved: the rule changed elsewhere", substring = true))
    }

    @Test
    fun aRefusedLinkIsSaid() {
        seedBank()
        seed { catalog ->
            (1..Limits.PACKAGES).fold(catalog.unlinkPackage(institution, APP)) { all, number ->
                all.linkPackage(institution, "com.example.app$number")
            }
        }
        val model = show(RuleTarget.Existing(save(cardPurchase())))
        awaitThat { model.editing != null }

        rule.runOnUiThread {
            model.askLink(true)
            model.link()
        }

        awaitThat { model.violation != null }
        await(hasText("OK"))
    }

    @Test
    fun aReadOnlyCatalogIsSaidAboveTheRule() {
        seedBank()
        val id = save(cardPurchase())
        damage(File(app.noBackupFilesDir, "finance.db"), "accounts", account.value)

        show(RuleTarget.Existing(id))

        await(hasText("Some financial records cannot be read.", substring = true))
    }

    @Test
    fun theSampleChooserListsTheNotificationsOfTheApp() {
        seedBank()
        record(PURCHASE)
        val model = show(RuleTarget.Existing(save(cardPurchase())))
        awaitThat { model.editing != null }

        content { SampleDialog(model) {} }

        await(hasText("Coffee House", substring = true))
    }

    @Test
    fun theAppChooserListsTheAppsOfTheInstitution() {
        seedBank()
        val model = show(RuleTarget.Existing(save(cardPurchase())))
        awaitThat { model.editing != null }

        content {
            val ready = model.state.collectAsStateWithLifecycle().value as? FinanceState.Ready
            val draft = model.editing?.draft
            if (ready != null && draft != null) AppDialog(model, ready, draft) {}
        }

        await(hasText(APP, substring = true))
    }

    private fun exclusion() = cardPurchase()
        .copy(purpose = Purpose.EXCLUSION, reads = emptyList(), values = Values(), currencyTokens = emptyMap())

    @Test
    fun anExclusionHasNoSectionsForValues() {
        seedBank()

        show(RuleTarget.Existing(save(exclusion())))

        await(hasText("When it applies"))
        awaitGone(hasText("What it is"))
        awaitGone(hasText("What to read"))
    }
}
