package skobkin.bankrobber.ui.finance.rules

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.finance.transactions.suggestedInstitution
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.InvalidRuleException
import skobkin.bankrobber.storage.RuleGoneException
import skobkin.bankrobber.storage.RuleRepository
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.StaleRuleException
import skobkin.bankrobber.storage.StoredRule
import skobkin.bankrobber.storage.UnreadableRuleException
import skobkin.bankrobber.ui.finance.institutions.EntityViewModel
import skobkin.bankrobber.ui.finance.institutions.Outcome
import skobkin.bankrobber.ui.finance.institutions.draft

/** What the rule editor was opened for. */
sealed interface RuleTarget {
    data class Existing(val id: RuleId) : RuleTarget

    /** With a [packageName] the rule is for that app, and with a [sampleId] it is tried on that notification. */
    data class New(
        val institutionId: InstitutionId? = null,
        val packageName: String = "",
        val sampleId: String? = null,
    ) : RuleTarget
}

/** What became of the stored rule while it was being edited. */
enum class Elsewhere { CHANGED, DELETED }

/**
 * The input of the editor. [start] is what it was when it was loaded or begun, [revision] that of the stored
 * rule it came from, null for a new one. While [inherits], a new rule takes numbers and signs from the last
 * rule of its source.
 */
@Serializable
data class RuleEditing(
    val draft: RuleDraft,
    val start: RuleDraft,
    val revision: Long? = null,
    val inherits: Boolean = false,
) {
    override fun toString(): String = "RuleEditing"
}

/** About twice what a rule may have as stored: more would not fit into saved state for long. */
private const val INPUT_LIMIT = 64 * 1024

/**
 * The editor of one rule. Saved state holds the input and the ID of the sample, never anything of the
 * sample itself. It does not touch what is collected.
 */
class RuleEditorViewModel(
    finance: FinanceRepository,
    private val rules: RuleRepository,
    private val events: EventRepository,
    private val lookups: LookupSource,
    saved: SavedStateHandle,
    private val target: RuleTarget,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : EntityViewModel(finance) {
    val rulesState: StateFlow<RulesState> = rules.state

    /** Null while loading, and if the rule to edit is not there: then [gone]. */
    var editing: RuleEditing? by mutableStateOf(null)
        private set

    var gone: Boolean by mutableStateOf(false)
        private set

    /** Saved input was there and could not be read. */
    var inputLost: Boolean by mutableStateOf(false)
        private set

    /** Saving is not possible until this is answered with [discardMine] or [saveAsNew]. */
    var elsewhere: Elsewhere? by mutableStateOf(null)
        private set

    /** Why the last save was refused, until the input changes. */
    var refusedFor: List<DraftError> by mutableStateOf(emptyList())
        private set

    /** A save was refused: from then on what is missing is said too. Another refused change says nothing. */
    var saveRefused: Boolean by mutableStateOf(false)
        private set

    /** The last change was not taken over because of its length. */
    var tooLong: Boolean by mutableStateOf(false)
        private set

    private var kept: String? by saved.draft("editing")
    private var sampleDraft: String? by saved.draft("sample")
    private var linkDraft: Boolean? by saved.draft("linkAsked")
    private var resultDraft: Boolean? by saved.draft("resultShown")

    /** The result is shown over the form. */
    val resultShown: Boolean get() = resultDraft == true

    /** What the sample and the app can be chosen from. */
    val history = events.history

    val sampleId: String? get() = sampleDraft

    /** What was found under [sampleId], null while it is read or without one. */
    var sample: EventLookup? by mutableStateOf(null)
        private set

    private var reading: Job? = null

    /** While set, the change of the rules that arrives is the own one. */
    private var saving = false

    /** The confirmation for linking the app to the institution is open. */
    val linkAsked: Boolean get() = linkDraft == true

    private val previews = RulePreview(viewModelScope, dispatcher)
    val preview: StateFlow<PreviewResult?> = previews.result

    private var comparedDraft: Boolean? by saved.draft("compared")

    /** Of the draft with the history; saved state only notes that one was made. */
    val comparison = HistoryComparison(
        viewModelScope,
        events.history,
        dispatcher,
        earlier = comparedDraft == true,
        onDone = { comparedDraft = true },
    )

    init {
        kept?.let {
            try {
                editing = Json.decodeFromString(RuleEditing.serializer(), it)
            } catch (_: Exception) {
                // Neither logged nor shown: the message of the decoder quotes the saved input.
                kept = null
                inputLost = true
            }
        }
        if (sampleDraft == null) sampleDraft = (target as? RuleTarget.New)?.sampleId
        sampleId?.let(::read)
        viewModelScope.launch {
            combine(finance.state, rules.state, lookups.state) { _, _, _ -> }.collect { follow() }
        }
    }

    fun retryRules() = exclusive(R.string.finance_failed_retry) {
        finance.retry()
        check(rules.state.value is RulesState.Ready)
    }

    fun isDirty(): Boolean = !ending && editing?.let { it.draft != it.start } == true

    /** Loads the rule once it is there, and then watches what happens to it. */
    private fun follow() {
        val loaded = rules.state.value as? RulesState.Ready
        if (loaded != null && !ending) {
            if (editing == null) begin(loaded) else compare(loaded)
        }
        refresh()
    }

    private fun begin(loaded: RulesState.Ready) {
        // Without the catalog there is no telling which institution an app belongs to.
        if (currentCatalog() == null) return
        val (draft, revision) = when (target) {
            is RuleTarget.Existing -> {
                val stored = loaded.find(target.id)
                gone = stored == null
                if (stored == null) return
                RuleDraft.of(stored.rule) to stored.revision
            }
            is RuleTarget.New -> newDraft(target, loaded) to null
        }
        set(RuleEditing(draft, draft, revision, inherits = revision == null))
    }

    private fun newDraft(target: RuleTarget.New, loaded: RulesState.Ready): RuleDraft {
        val draft = RuleDraft(RuleId.random(), institutionId = target.institutionId, packageName = target.packageName)
        if (target.packageName.isEmpty()) return draft
        // The one institution the app is linked to, and what its rules read numbers and signs as.
        val institution = target.institutionId
            ?: currentCatalog()?.let { suggestedInstitution(setOf(target.packageName), it) }
        return draft.copy(institutionId = institution).startedFrom(loaded.rules.map { it.rule })
    }

    private fun compare(loaded: RulesState.Ready) {
        // The own change arrives before the save returns.
        if (saving) return
        val current = editing ?: return
        val stored = loaded.find(current.draft.id)
        if (stored == null) {
            elsewhere = Elsewhere.DELETED.takeIf { current.revision != null }
            if (elsewhere != null && !isDirty()) finish(Outcome.CLOSED)
            return
        }
        if (stored.revision == current.revision) {
            elsewhere = null
            return
        }
        val now = RuleDraft.of(stored.rule)
        // Nothing to lose: the input is untouched, or saving it would store what is stored already, as after
        // a save that this process did not live to see the end of.
        if (!isDirty() || current.draft.wouldStore()?.copy(editedAt = 0) == stored.rule.copy(editedAt = 0)) {
            set(RuleEditing(now, now, stored.revision))
            refusedFor = emptyList()
            elsewhere = null
        } else {
            elsewhere = Elsewhere.CHANGED
        }
    }

    private fun RulesState.Ready.find(id: RuleId): StoredRule? = rules.find { it.rule.id == id }

    private fun set(next: RuleEditing) {
        editing = next
        kept = Json.encodeToString(RuleEditing.serializer(), next)
    }

    /** Null while nothing may be changed: before loading, after the end and during a save. */
    private fun changeable(): RuleEditing? = editing?.takeUnless { ending || busy }

    /** False if the change is not taken over because it would make the input far too long for a rule. */
    fun edit(change: (RuleDraft) -> RuleDraft): Boolean {
        // Reading the records again or linking the app takes nothing from the input, so typing goes on meanwhile.
        val current = editing?.takeUnless { ending || saving } ?: return false
        var next = change(current.draft).copy(id = current.draft.id)
        val inherits = current.inherits &&
            next.numbers == current.draft.numbers && next.signs == current.draft.signs
        val source = next.institutionId != current.draft.institutionId ||
            next.packageName != current.draft.packageName
        val loaded = rules.state.value as? RulesState.Ready
        if (inherits && source && loaded != null) next = next.startedFrom(loaded.rules.map { it.rule })
        val length = length(next)
        tooLong = length > INPUT_LIMIT && length > length(current.draft)
        if (tooLong) return false
        set(current.copy(draft = next, inherits = inherits))
        refusedFor = emptyList()
        clearViolation()
        refresh()
        return true
    }

    private fun length(draft: RuleDraft) = Json.encodeToString(RuleDraft.serializer(), draft).length

    fun pickSample(eventId: String) {
        sampleDraft = eventId
        read(eventId)
    }

    /** Also the retry after [EventLookup.Unavailable]. */
    fun loadSample() {
        sampleId?.let(::read)
    }

    /** Whether the sample is still there. What was found before stays until that is known. */
    fun refreshSample() {
        if (sample != null) sampleId?.let { read(it, keep = true) }
    }

    private fun read(eventId: String, keep: Boolean = false) {
        // An older read that finishes last would show another notification.
        reading?.cancel()
        if (!keep) {
            sample = null
            refresh()
        }
        reading = viewModelScope.launch {
            sample = try {
                events.find(eventId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                EventLookup.Unavailable
            }
            refresh()
        }
    }

    /** Starts the storage of the history again, for the comparison that waits for it. */
    fun retryHistory() = exclusive(R.string.failed_retry) {
        events.retry()
        check(events.status.value.problem == null)
    }

    private fun refresh() {
        val current = editing
        val catalog = finance.state.value as? FinanceState.Ready
        val loaded = rules.state.value as? RulesState.Ready
        if (current == null || catalog == null || loaded == null) {
            previews.show(null)
            comparison.show(null)
            return
        }
        comparison.show(
            ComparisonInput(
                current.draft,
                loaded,
                catalog.catalog,
                catalogComplete = catalog.unreadable == 0,
                lookups.state.value,
            ),
        )
        val found = (sample as? EventLookup.Found)?.event
        previews.show(
            PreviewInput(
                current.draft,
                found?.event,
                found?.comment,
                loaded,
                catalog.catalog,
                catalogComplete = catalog.unreadable == 0,
                lookups.state.value,
            ),
        )
    }

    fun dismissViolation() = clearViolation()

    fun showResult(shown: Boolean) {
        resultDraft = shown
    }

    fun askLink(ask: Boolean) {
        linkDraft = ask
    }

    /** Links the app of the rule to its institution, after the user was asked. */
    fun link() {
        val current = changeable()?.draft ?: return
        if (!linkAsked) return
        val institution = current.institutionId ?: return
        linkDraft = null
        clearViolation()
        change(R.string.linked_apps_failed_save, ::report) {
            it.linkPackage(institution, current.packageName.trim())
        }
    }

    fun save() {
        if (elsewhere != null) return
        val current = changeable() ?: return
        store(current)
    }

    /** Takes what is stored now, or closes the editor if there is nothing stored any more. */
    fun discardMine() {
        val current = changeable() ?: return
        if (elsewhere == null) return
        val stored = (rules.state.value as? RulesState.Ready)?.find(current.draft.id)
        elsewhere = null
        if (stored == null) {
            finish(Outcome.CLOSED)
            return
        }
        val draft = RuleDraft.of(stored.rule)
        set(RuleEditing(draft, draft, stored.revision))
        refusedFor = emptyList()
        refresh()
    }

    fun saveAsNew() {
        val current = changeable() ?: return
        if (elsewhere == null) return
        elsewhere = null
        val next = current.copy(draft = current.draft.copy(id = RuleId.random()), revision = null)
        set(next)
        refresh()
        store(next)
    }

    private fun store(current: RuleEditing) = exclusive(R.string.rules_failed_save) {
        refusedFor = emptyList()
        saving = true
        // What the store found instead of the rule that was edited.
        var found: Elsewhere? = null
        try {
            when (val result = withContext(dispatcher) { current.draft.toRule() }) {
                is DraftResult.Refused -> refuse(result.errors)
                is DraftResult.Ready -> {
                    rules.save(result.rule, current.revision)
                    finish(Outcome.SAVED)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidRuleException) {
            refuse(e.errors.map { DraftError.OfRule(it) })
        } catch (_: StaleRuleException) {
            found = Elsewhere.CHANGED
        } catch (_: RuleGoneException) {
            found = Elsewhere.DELETED
        } catch (_: UnreadableRuleException) {
            found = Elsewhere.DELETED
        } catch (e: Exception) {
            error = ruleFailure(e, R.string.rules_failed_save)
        } finally {
            saving = false
        }
        // What changed in the meantime was not looked at.
        follow()
        // Also if the rules do not show it yet, unless what is stored was taken over just now.
        if (found != null && !ending && editing?.revision == current.revision) elsewhere = elsewhere ?: found
    }

    private fun refuse(errors: List<DraftError>) {
        refusedFor = errors
        saveRefused = true
        countRefusal()
    }
}
