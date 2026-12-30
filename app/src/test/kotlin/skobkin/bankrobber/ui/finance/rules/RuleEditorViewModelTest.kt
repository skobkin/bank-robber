package skobkin.bankrobber.ui.finance.rules

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.capture.FakeEvents
import skobkin.bankrobber.finance.Limits
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.rules.NumberFormat
import skobkin.bankrobber.finance.rules.Outcome as Evaluated
import skobkin.bankrobber.finance.rules.RuleError
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.RulePlace
import skobkin.bankrobber.finance.rules.RuleProblem
import skobkin.bankrobber.finance.transactions.LookupItem
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.finance.transactions.LookupSnapshot
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.NoLookupSource
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.storage.UnreadableRule
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.institutions.Outcome
import skobkin.bankrobber.ui.finance.institutions.restored

@OptIn(ExperimentalCoroutinesApi::class)
class RuleEditorViewModelTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val finance = FakeFinanceRepository(Bank.catalog)
    private val rules = FakeRuleRepository().also { it.catalog = { finance.catalog } }
    private val saved = SavedStateHandle()
    private val rule = Bank.rule("Pay {booked}")

    private val found = mutableMapOf<String, EventLookup>()
    /** Holds back the read of an event. */
    private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
    private val events = object : EventRepository by FakeEvents() {
        override suspend fun find(eventId: String): EventLookup {
            gates[eventId]?.await()
            return found[eventId] ?: EventLookup.Missing
        }
    }

    private fun sample(id: String, text: String, comment: String? = null) {
        found[id] = EventLookup.Found(StoredEvent(1, Bank.event(text, id = id), comment))
    }

    private fun model(
        target: RuleTarget = RuleTarget.Existing(rule.id),
        handle: SavedStateHandle = saved,
        lookups: LookupSource = NoLookupSource,
        work: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Unconfined,
    ) = RuleEditorViewModel(finance, rules, events, lookups, handle, target, work)

    private val RuleEditorViewModel.name get() = editing!!.draft.name

    private fun RuleEditorViewModel.rename(name: String) = edit { it.copy(name = name) }

    /** Lets the pause before a preview pass. */
    private fun TestScope.previewed(model: RuleEditorViewModel): PreviewResult? {
        advanceUntilIdle()
        return model.preview.value
    }

    @Test
    fun aRuleIsLoadedAndSavedOnTopOfItsRevision() {
        rules.add(rule, revision = 4)
        val model = model()
        assertFalse(model.isDirty())

        model.rename("Renamed")
        assertTrue(model.isDirty())
        model.save()

        assertEquals(listOf("save 4"), rules.calls)
        assertEquals("Renamed", rules.stored.single().rule.name)
        assertEquals(Outcome.SAVED, model.outcome)
        assertNull(model.elsewhere)
    }

    @Test
    fun aRuleThatIsNotThereIsSaidToBeGone() {
        val model = model()

        assertTrue(model.gone)
        assertNull(model.editing)
    }

    @Test
    fun aNewRuleIsSavedAsNewOne() {
        val model = model(RuleTarget.New(Bank.id))
        model.edit { RuleDraft.of(rule).copy(id = it.id) }

        model.save()

        assertEquals(listOf("save null"), rules.calls)
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun aDraftThatMakesNoRuleIsNotSavedAndSaysWhy() {
        val model = model(RuleTarget.New(Bank.id))

        model.save()

        assertEquals(emptyList<String>(), rules.calls)
        assertTrue(DraftError.OfRule(RuleError(RulePlace.Name, RuleProblem.Blank)) in model.refusedFor)
        assertEquals(1, model.refusals)
        model.rename("x")
        assertEquals(emptyList<DraftError>(), model.refusedFor)
    }

    @Test
    fun onlyARefusedSaveCountsAsOneNotARefusedLink() {
        finance.stored = FinanceState.Ready(
            (1..Limits.PACKAGES).fold(Bank.catalog) { all, number ->
                all.linkPackage(Bank.other, "com.example.app$number")
            },
        )
        val model = model(RuleTarget.New(Bank.other))
        model.edit { it.copy(packageName = Bank.APP) }

        model.askLink(true)
        model.link()

        assertEquals(Violation.TooManyPackages(Limits.PACKAGES), model.violation)
        assertFalse(model.saveRefused)

        model.save()

        assertTrue(model.saveRefused)
    }

    @Test
    fun inputSurvivesRecreationWithoutAnyTextOfTheSample() {
        rules.add(rule)
        sample("s", "Pay 100 \u20bd at Secretshop", comment = "Privatenote")
        val model = model()
        model.pickSample("s")
        model.rename("Renamed")

        val everything = saved.keys().joinToString { "$it=${saved.get<Any>(it)}" }
        assertFalse(everything.contains("Secretshop"))
        assertFalse(everything.contains("Privatenote"))
        assertFalse(everything.contains("100 "))

        val restored = model(handle = saved.restored())
        assertEquals("Renamed", restored.name)
        assertEquals("s", restored.sampleId)
        assertTrue(restored.isDirty())
        assertTrue(restored.sample is EventLookup.Found)
    }

    @Test
    fun savedInputThatCannotBeReadIsReportedAndLoadedAnew() {
        rules.add(rule)
        saved["editing"] = "{"

        val model = model()

        assertTrue(model.inputLost)
        assertEquals("Rule 1", model.name)
    }

    @Test
    fun aMissingOrUnreadableSampleIsSaid() {
        rules.add(rule)
        found["u"] = EventLookup.Unreadable
        val model = model()

        model.pickSample("gone")
        assertEquals(EventLookup.Missing, model.sample)
        model.pickSample("u")
        assertEquals(EventLookup.Unreadable, model.sample)
    }

    @Test
    fun thePreviewShowsTheSampleThatIsChosen() = runTest {
        rules.add(rule)
        sample("a", "Pay 100 \u20bd", comment = "note")
        sample("b", "Hello")
        val model = model(work = StandardTestDispatcher(testScheduler))

        model.pickSample("a")
        assertEquals(Evaluated.COMPLETE, previewed(model)!!.alone!!.outcome)
        assertEquals("note", model.preview.value!!.input.comment)

        model.pickSample("b")
        assertNull(model.preview.value)
        assertEquals(Evaluated.REVIEW, previewed(model)!!.alone!!.outcome)

        model.pickSample("gone")
        assertNull(previewed(model)!!.alone)
    }

    @Test
    fun thePreviewFollowsTheDraftTheRulesAndTheCatalog() = runTest {
        rules.add(rule)
        sample("a", "Pay 100 \u20bd")
        val model = model(work = StandardTestDispatcher(testScheduler))
        model.pickSample("a")
        previewed(model)

        model.edit { it.copy(reads = listOf(Bank.read("Paid {booked}"))) }
        assertNull(model.preview.value)
        assertEquals(Evaluated.REVIEW, previewed(model)!!.alone!!.outcome)

        rules.add(rule.copy(id = Bank.ruleId(2)))
        assertNull(model.preview.value)
        assertEquals(Evaluated.COMPLETE, previewed(model)!!.together!!.outcome)

        finance.replace(Bank.catalog.setInstitutionArchived(Bank.id, true))
        assertNull(model.preview.value)
        assertEquals(Evaluated.UNMATCHED, previewed(model)!!.together!!.outcome)
    }

    @Test
    fun aRuleChangedElsewhereCanBeDiscarded() {
        rules.add(rule)
        val model = model()
        model.rename("Mine")

        changeElsewhere("Theirs")
        assertEquals(Elsewhere.CHANGED, model.elsewhere)
        model.save()
        assertEquals(emptyList<String>(), rules.calls)

        model.discardMine()
        assertEquals("Theirs", model.name)
        assertNull(model.elsewhere)
        assertFalse(model.isDirty())
    }

    @Test
    fun aRuleChangedElsewhereCanBeSavedAsANewOne() {
        rules.add(rule)
        val model = model()
        model.rename("Mine")
        changeElsewhere("Theirs")

        model.saveAsNew()

        assertEquals(listOf("save null"), rules.calls)
        assertEquals(listOf("Theirs", "Mine"), rules.stored.map { it.rule.name })
        assertNotEquals(rule.id, rules.stored.last().rule.id)
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun aRuleDeletedElsewhereKeepsTheInput() {
        rules.add(rule)
        val model = model()
        model.rename("Mine")

        rules.stored.clear()
        rules.publish()

        assertEquals(Elsewhere.DELETED, model.elsewhere)
        assertNull(model.outcome)
        assertEquals("Mine", model.name)
        model.discardMine()
        assertEquals(Outcome.CLOSED, model.outcome)
    }

    @Test
    fun anUntouchedEditorFollowsWhatHappensElsewhere() {
        rules.add(rule)
        val model = model()

        changeElsewhere("Theirs")
        assertEquals("Theirs", model.name)
        assertNull(model.elsewhere)

        rules.stored.clear()
        rules.publish()
        assertEquals(Outcome.CLOSED, model.outcome)
    }

    @Test
    fun aStaleSaveKeepsTheInput() {
        rules.add(rule)
        val model = model()
        model.rename("Mine")
        // Changed in a way that has not reached this editor yet.
        rules.stored[0] = rules.stored[0].copy(revision = 2)

        model.save()

        assertEquals(Elsewhere.CHANGED, model.elsewhere)
        assertNull(model.error)
        assertEquals("Mine", model.name)
        assertNull(model.outcome)
        rules.publish()
        assertEquals(Elsewhere.CHANGED, model.elsewhere)
    }

    @Test
    fun aStaleSaveOfWhatIsStoredAlreadyIsNoConflict() {
        rules.add(rule)
        val model = model()
        model.rename("Mine")
        rules.gate = CompletableDeferred()

        model.save()
        rules.stored[0] = rules.stored[0].copy(rule = rules.stored[0].rule.copy(name = "Mine"), revision = 2)
        rules.publish()
        rules.gate!!.complete(Unit)

        assertNull(model.elsewhere)
        assertNull(model.error)
        assertFalse(model.isDirty())
    }

    @Test
    fun onlyAnInputThatIsTooLongIsSaidToBe() {
        rules.add(rule)
        val model = model()

        assertFalse(model.rename("x".repeat(70_000)))
        assertTrue(model.tooLong)
        assertTrue(model.rename("Mine"))
        assertFalse(model.tooLong)

        rules.gate = CompletableDeferred()
        model.save()
        assertFalse(model.rename("Later"))
        assertFalse(model.tooLong)
        rules.gate!!.complete(Unit)
    }

    @Test
    fun aRuleThatCannotBeReadAnyMoreCountsAsDeleted() {
        rules.add(rule)
        val model = model()
        model.rename("Mine")

        rules.stored.clear()
        rules.unreadable[UnreadableRule(1, Bank.id)] = rule.id
        rules.publish()

        assertEquals(Elsewhere.DELETED, model.elsewhere)
    }

    @Test
    fun aFailedSaveKeepsTheInput() {
        rules.add(rule)
        val model = model()
        model.rename("Mine")
        rules.failure = NotWritableException(IllegalStateException())

        model.save()

        assertEquals(R.string.finance_failed_not_writable, model.error)
        assertEquals("Mine", model.name)
        assertNull(model.outcome)
        assertTrue(model.isDirty())
    }

    @Test
    fun nothingIsChangedWhileASaveRuns() {
        rules.add(rule)
        val model = model()
        model.rename("Mine")
        rules.gate = CompletableDeferred()

        model.save()

        assertFalse(model.rename("Later"))
        model.save()
        rules.gate!!.complete(Unit)
        assertEquals(listOf("save 1"), rules.calls)
        assertEquals("Mine", rules.stored.single().rule.name)
    }

    @Test
    fun typingGoesOnWhileTheRecordsAreReadAgainOrTheAppIsLinked() {
        rules.add(rule.copy(institutionId = Bank.other))
        val model = model()
        for (work in listOf<() -> Unit>({ model.retry() }, { model.askLink(true); model.link() })) {
            finance.gate = CompletableDeferred()
            work()
            assertTrue(model.busy)

            assertTrue(model.rename("Typed"))
            finance.gate!!.complete(Unit)
            assertEquals("Typed", model.name)

            model.rename("Before")
        }
        assertEquals(1, finance.updates)
    }

    @Test
    fun aSaveWhoseEndWasNotSeenIsNotAConflict() {
        rules.add(rule)
        val model = model()
        model.rename("Mine")
        val before = saved.restored()
        model.save()

        val restored = model(handle = before)

        assertNull(restored.elsewhere)
        assertFalse(restored.isDirty())
    }

    @Test
    fun aRuleFoundGoneOnSaveGetsTheChoicesOfADeletedOne() {
        rules.add(rule)
        val model = model()
        model.rename("Mine")
        rules.stored.clear()

        model.save()

        assertEquals(Elsewhere.DELETED, model.elsewhere)
        assertNull(model.error)
    }

    @Test
    fun aSaveThatArrivedUnseenIsNotAConflictThoughTheInputWasTidied() {
        rules.add(rule)
        val model = model()
        model.rename("Mine ")
        val before = saved.restored()
        model.save()

        val restored = model(handle = before)

        assertNull(restored.elsewhere)
        assertFalse(restored.isDirty())
        assertEquals("Mine", restored.name)
    }

    @Test
    fun aNewRuleSavedUnseenIsNotSavedTwice() {
        val model = model(RuleTarget.New(Bank.id))
        model.edit { RuleDraft.of(rule).copy(id = it.id, name = "Mine ") }
        val before = saved.restored()
        model.save()

        val restored = model(RuleTarget.New(Bank.id), before)

        assertNull(restored.elsewhere)
        assertFalse(restored.isDirty())
        restored.save()
        assertEquals(1, rules.stored.size)
    }

    @Test
    fun anUnfinishedRowIsNotLostByTakingOverWhatIsStored() {
        rules.add(rule)
        val model = model()
        model.edit { it.copy(signs = it.signs + DraftSign("x")) }

        rules.stored[0] = rules.stored[0].copy(revision = 2)
        rules.publish()

        assertEquals(Elsewhere.CHANGED, model.elsewhere)
    }

    @Test
    fun theLinkUsesThePackageWithoutOuterSpaces() {
        rules.add(rule.copy(institutionId = Bank.other))
        val model = model()
        model.edit { it.copy(packageName = " ${Bank.APP} ") }

        model.askLink(true)
        model.link()

        assertNull(model.violation)
        assertEquals(setOf(Bank.APP), finance.catalog.institutions.getValue(Bank.other).packages)
    }

    @Test
    fun aRefusedLinkIsKeptToBeShownUntilItIsDismissed() {
        val full = (1..Limits.PACKAGES).fold(Bank.catalog) { all, number ->
            all.linkPackage(Bank.other, "com.example.app$number")
        }
        finance.stored = FinanceState.Ready(full)
        rules.add(rule.copy(institutionId = Bank.other))
        val model = model()

        model.askLink(true)
        model.link()

        assertEquals(Violation.TooManyPackages(Limits.PACKAGES), model.violation)
        model.dismissViolation()
        assertNull(model.violation)
    }

    @Test
    fun nothingIsLinkedWithoutTheQuestion() {
        rules.add(rule.copy(institutionId = Bank.other))
        val model = model()

        model.link()

        assertEquals(0, finance.updates)
    }

    @Test
    fun aSecondTapWhileLinkingOrSavingAsNewIsIgnored() {
        rules.add(rule.copy(institutionId = Bank.other))
        val model = model()
        finance.gate = CompletableDeferred()
        model.askLink(true)
        model.link()
        model.askLink(true)
        model.link()
        finance.gate!!.complete(Unit)
        assertEquals(1, finance.updates)

        model.rename("Mine")
        changeElsewhere("Theirs")
        rules.gate = CompletableDeferred()
        model.saveAsNew()
        model.saveAsNew()
        model.save()
        rules.gate!!.complete(Unit)

        assertEquals(listOf("save null"), rules.calls)
    }

    @Test
    fun aSlowReadOfAnEarlierSampleDoesNotReplaceTheLaterOne() {
        rules.add(rule)
        sample("a", "Pay 100 \u20bd")
        sample("b", "Pay 200 \u20bd")
        val slow = CompletableDeferred<Unit>().also { gates["a"] = it }
        val model = model()

        model.pickSample("a")
        model.pickSample("b")
        slow.complete(Unit)

        assertEquals("b", (model.sample as EventLookup.Found).event.event.id)
    }

    @Test
    fun aSampleThatWasDeletedMeanwhileIsNotShownAnyMore() = runTest {
        rules.add(rule)
        sample("a", "Pay 100 \u20bd")
        val model = model(work = StandardTestDispatcher(testScheduler))
        model.pickSample("a")
        val before = previewed(model)

        model.refreshSample()
        assertEquals(before, model.preview.value)

        val slow = CompletableDeferred<Unit>().also { gates["a"] = it }
        found.clear()
        model.refreshSample()
        assertTrue(model.sample is EventLookup.Found)
        slow.complete(Unit)

        assertEquals(EventLookup.Missing, model.sample)
        assertNull(previewed(model)!!.alone)
    }

    @Test
    fun aPreviewKnowsThatTheCatalogIsIncomplete() = runTest {
        finance.stored = FinanceState.Ready(Bank.catalog, unreadable = 1)
        rules.add(rule)
        sample("a", "Pay 100 \u20bd")
        val model = model(work = StandardTestDispatcher(testScheduler))

        model.pickSample("a")

        assertEquals(Evaluated.ERROR, previewed(model)!!.together!!.outcome)
    }

    @Test
    fun thePreviewFollowsTheListsOfClassifications() = runTest {
        val ref = LookupRef("example", LookupKind.CATEGORY, null, "1", "Food")
        rules.add(rule.copy(values = rule.values.copy(category = ref)))
        sample("a", "Pay 100 \u20bd")
        val lists = MutableStateFlow<LookupState>(LookupState.NotConfigured)
        val source = object : LookupSource {
            override val state = lists
        }
        val model = model(lookups = source, work = StandardTestDispatcher(testScheduler))
        model.pickSample("a")
        assertEquals(Evaluated.REVIEW, previewed(model)!!.together!!.outcome)

        lists.value = LookupState.Available(
            LookupSnapshot("example", listOf(LookupItem(LookupKind.CATEGORY, null, "1", "Food"))),
        )

        assertNull(model.preview.value)
        assertEquals(Evaluated.COMPLETE, previewed(model)!!.together!!.outcome)
    }

    @Test
    fun anAppIsLinkedToTheInstitutionOnlyAfterAsking() {
        rules.add(rule.copy(institutionId = Bank.other))
        val model = model()

        model.askLink(true)
        assertTrue(model.linkAsked)
        assertEquals(0, finance.updates)

        model.link()
        assertFalse(model.linkAsked)
        assertEquals(setOf(Bank.APP), finance.catalog.institutions.getValue(Bank.other).packages)
    }

    @Test
    fun aNewRuleTakesNumbersAndSignsUntilTheyAreTouched() {
        val dot = rule.copy(numbers = NumberFormat.DOT_DECIMAL, editedAt = 5)
        rules.add(dot)
        val model = model(RuleTarget.New(Bank.id))

        model.edit { it.copy(packageName = Bank.APP) }
        assertEquals(NumberFormat.DOT_DECIMAL, model.editing!!.draft.numbers)
        assertEquals(listOf(DraftSign("\u20bd", Bank.rub)), model.editing!!.draft.signs)

        model.edit { it.copy(numbers = NumberFormat.COMMA_DECIMAL) }
        model.edit { it.copy(institutionId = Bank.other) }
        assertEquals(NumberFormat.COMMA_DECIMAL, model.editing!!.draft.numbers)
    }

    @Test
    fun aNewRuleForAnAppWaitsForTheInstitutionOfTheApp() {
        finance.stored = FinanceState.Loading
        rules.add(rule.copy(numbers = NumberFormat.DOT_DECIMAL))
        val model = model(RuleTarget.New(packageName = Bank.APP))
        assertNull(model.editing)

        finance.replace(Bank.catalog)

        assertEquals(Bank.id, model.editing!!.draft.institutionId)
        assertEquals(NumberFormat.DOT_DECIMAL, model.editing!!.draft.numbers)
        assertFalse(model.isDirty())
    }

    @Test
    fun whatIsTakenOverAfterASaveIsPreviewed() = runTest {
        rules.add(rule)
        sample("a", "Pay 100 \u20bd")
        val model = model(work = StandardTestDispatcher(testScheduler))
        model.pickSample("a")
        model.rename("Mine ")
        rules.gate = CompletableDeferred()
        model.save()
        advanceUntilIdle()
        rules.stored[0] = rules.stored[0].copy(rule = rules.stored[0].rule.copy(name = "Mine"), revision = 2)
        rules.publish()
        advanceUntilIdle()

        rules.gate!!.complete(Unit)
        advanceUntilIdle()

        assertNull(model.elsewhere)
        assertEquals(model.editing!!.draft, model.preview.value!!.input.draft)
    }

    @Test
    fun errorsOfAnEarlierSaveGoWithTheInputThatHadThem() {
        rules.add(rule.copy(name = " "))
        val model = model()
        model.save()
        assertEquals(1, model.refusedFor.size)

        changeElsewhere("Theirs")

        assertEquals("Theirs", model.name)
        assertEquals(emptyList<DraftError>(), model.refusedFor)
    }

    @Test
    fun aHugePasteIsNotTakenOver() {
        rules.add(rule)
        val model = model()

        assertFalse(model.rename("x".repeat(70_000)))

        assertEquals("Rule 1", model.name)
    }

    private fun changeElsewhere(name: String) {
        val old = rules.stored.single()
        rules.stored[0] = old.copy(rule = old.rule.copy(name = name), revision = old.revision + 1)
        rules.publish()
    }
}
