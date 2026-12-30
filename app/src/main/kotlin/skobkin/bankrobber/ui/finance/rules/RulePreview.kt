package skobkin.bankrobber.ui.finance.rules

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.rules.CompiledRules
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.evaluate
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.storage.RulesState

/** A typing pause after which a preview is made. */
private const val PAUSE_MILLIS = 300L

/**
 * Everything a preview is made from. [comment] is the one saved with [event]; it is only there to be shown
 * beside the result and never reaches the evaluator.
 */
data class PreviewInput(
    val draft: RuleDraft,
    val event: CapturedEvent?,
    val comment: String?,
    val rules: RulesState.Ready,
    val catalog: FinanceCatalog,
    val catalogComplete: Boolean,
    val lookups: LookupState,
) {
    override fun toString(): String = "PreviewInput"
}

/**
 * [errors] are what keeps the draft from being saved. The evaluations are there with a sample and an
 * institution: [alone] by the draft only, [together] by the draft in the place of its saved version among
 * the other rules. [failed] says that they could not be made.
 */
data class PreviewResult(
    val input: PreviewInput,
    val errors: List<DraftError>,
    val alone: Evaluation? = null,
    val together: Evaluation? = null,
    val failed: Boolean = false,
) {
    override fun toString(): String = "PreviewResult"
}

/** [checkpoint] throws once the result is no longer wanted. */
internal fun preview(input: PreviewInput, checkpoint: () -> Unit): PreviewResult {
    val errors = (input.draft.toRule() as? DraftResult.Refused)?.errors.orEmpty()
    val rule = input.draft.previewRule()
    val event = input.event
    if (rule == null || event == null) return PreviewResult(input, errors)
    checkpoint()
    fun evaluated(rules: CompiledRules) =
        evaluate(event, rules, input.catalog, input.catalogComplete, input.lookups, checkpoint)
    val alone = evaluated(CompiledRules.of(listOf(rule)))
    checkpoint()
    val others = input.rules.rules.map { it.rule }.filter { it.id != rule.id }
    val together = evaluated(CompiledRules.of(others + rule, input.rules.unreadable.map { it.institutionId }))
    return PreviewResult(input, errors, alone, together)
}

/**
 * Makes previews on [dispatcher] after a pause. [result] is only ever that of the input shown last: a new
 * input drops the result and cancels the run before it. Used from the thread of [scope] only.
 */
class RulePreview(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val run: (PreviewInput, () -> Unit) -> PreviewResult = ::preview,
) {
    private val mutable = MutableStateFlow<PreviewResult?>(null)
    val result: StateFlow<PreviewResult?> = mutable.asStateFlow()

    private var shown: PreviewInput? = null
    private var job: Job? = null

    fun show(input: PreviewInput?) {
        if (input == shown) return
        shown = input
        job?.cancel()
        mutable.value = null
        if (input == null) return
        job = scope.launch {
            delay(PAUSE_MILLIS)
            val made = withContext(dispatcher) {
                val running = currentCoroutineContext()
                try {
                    run(input) { running.ensureActive() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Dropped: its message may quote the notification.
                    PreviewResult(input, emptyList(), failed = true)
                }
            }
            mutable.value = made
        }
    }
}
