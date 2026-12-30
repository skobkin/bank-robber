package skobkin.bankrobber.ui.finance.rules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.Limits
import skobkin.bankrobber.finance.rules.ConditionTest
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.RulePlace
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.HistorySnapshot
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.ui.AttentionCard
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.apps.InstalledApps
import skobkin.bankrobber.ui.finance.FormScreen
import skobkin.bankrobber.ui.finance.institutions.LeaveEffect
import skobkin.bankrobber.ui.finance.institutions.SectionTitle
import skobkin.bankrobber.ui.finance.lineInput
import skobkin.bankrobber.ui.finance.problemTitle
import skobkin.bankrobber.ui.finance.violationText

/** What the sections of the editor share. */
internal class Form(
    val model: RuleEditorViewModel,
    val ready: FinanceState.Ready,
    val draft: RuleDraft,
    /** What is wrong with the draft, as far as it is to be said now. */
    val errors: List<DraftError>,
    private val opened: List<String>,
    private val onOpen: (List<String>) -> Unit,
    /** Regular expressions are offered. */
    val advanced: Boolean,
    val onAdvanced: (Boolean) -> Unit,
    val pick: (Pick) -> Unit,
    private val clearFocus: () -> Unit,
) {
    val catalog get() = ready.catalog
    private val foreign = draft.foreignSections(ready.catalog)

    fun edit(change: (RuleDraft) -> RuleDraft) {
        model.edit(change)
    }

    /** A part with something to correct in it cannot be folded away, and it stays open once that is done. */
    @Composable
    fun isOpen(key: String, section: Section? = null, byDefault: Boolean = false): Boolean {
        val open = (key in opened) != byDefault
        val wrong = section != null && (section in foreign || errors.any { sectionOf(it) == section })
        // Another part may have been opened at the same time from the same list, so not only once.
        if (wrong && !open) LaunchedEffect(opened) { toggle(key) }
        return open || wrong
    }

    fun toggle(key: String) = onOpen(if (key in opened) opened - key else opened + key)

    /**
     * Before rows move or go: the cursor would stay in its place, where another row comes. What is open goes
     * by position too, and has to follow its row.
     */
    fun rearrange(change: (List<String>) -> List<String> = { it }) {
        clearFocus()
        onOpen(change(opened))
    }

    fun errorAt(place: RulePlace) = errors.filter { it.place() == place }
}

@Composable
fun RuleEditorScreen(
    model: RuleEditorViewModel,
    isNew: Boolean,
    onCompare: () -> Unit = {},
    onDone: () -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val rulesState by model.rulesState.collectAsStateWithLifecycle()
    val preview by model.preview.collectAsStateWithLifecycle()
    val ready = state as? FinanceState.Ready
    // Without the rules there is neither a form nor a result.
    val problem = (rulesState as? RulesState.Unavailable)?.problem
    val editing = model.editing
    LeaveEffect(model) { onDone() }
    // The notification may have been deleted in the meantime.
    LifecycleResumeEffect(model) {
        model.refreshSample()
        onPauseOrDispose {}
    }

    // The errors stay while the next preview is made. A failed one says nothing about them.
    val last = remember { arrayOfNulls<PreviewResult>(1) }
    preview?.takeUnless { it.failed }?.let { last[0] = it }
    val errors = model.refusedFor.ifEmpty {
        val checked = last[0]
        val now = editing?.draft
        if (checked == null || now == null) emptyList() else stillPlaced(checked.errors, checked.input.draft, now)
    }
    val shown = shownErrors(errors, tried = model.saveRefused)
    // The marks of the last result stay while the next is made.
    val marked = remember { arrayOfNulls<PreviewResult>(1) }
    preview?.let { marked[0] = it }

    var opened by rememberSaveable { mutableStateOf(listOf<String>()) }
    var advancedChosen by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var choosingSample by rememberSaveable { mutableStateOf(false) }
    var choosingApp by rememberSaveable { mutableStateOf(false) }
    var pick by remember { mutableStateOf<Pick?>(null) }
    val focus = LocalFocusManager.current
    // A focused field would open the keyboard again when the dialog closes.
    fun cover(open: () -> Unit) {
        focus.clearFocus()
        open()
    }

    FormScreen(
        title = stringResource(if (isNew) R.string.rules_editor_new else R.string.rules_editor_edit),
        model = model,
        dirty = model.isDirty(),
        onBack = onDone,
        bottomBar = {
            if (editing != null && ready != null && problem == null) {
                ResultBar(model, preview, onResult = { cover { model.showResult(true) } })
            }
        },
        readOnlyBody = R.string.rules_read_only_body,
    ) { current ->
        when {
            problem != null -> AttentionCard(problemTitle(problem), R.string.rules_unavailable_body) {
                TextButton(onClick = model::retryRules) { Text(stringResource(R.string.retry)) }
            }
            model.gone -> Text(stringResource(R.string.rules_editor_gone))
            editing == null -> {
                val loading = stringResource(R.string.finance_loading)
                CircularProgressIndicator(Modifier.semantics { stateDescription = loading })
            }
            else -> {
                val draft = editing.draft
                val form = Form(
                    model,
                    current,
                    draft,
                    shown,
                    opened,
                    { opened = it },
                    advancedChosen ?: draft.usesRegex(),
                    { advancedChosen = it },
                    { next -> cover { pick = next } },
                    { focus.clearFocus() },
                )
                val fitting = markSource(preview, marked[0], model.sampleId)
                if (model.inputLost) Text(stringResource(R.string.rules_editor_input_lost))
                ElsewhereCard(model)
                SourceSection(form, onApp = { cover { choosingApp = true } })
                SampleSection(
                    form,
                    marksOf(fitting, draft.id),
                    fitting?.let { unclearMarks(it.alone, it.input.draft) }.orEmpty(),
                    // As in the result, which can have its type from a wording.
                    transfer = fitting?.alone?.proposal?.type == TransactionType.TRANSFER,
                    onChoose = { cover { choosingSample = true } },
                )
                CompareSection {
                    focus.clearFocus()
                    model.comparison.startIfNew()
                    onCompare()
                }
                for (section in sectionsOf(draft.purpose)) {
                    when (section) {
                        Section.SOURCE -> Unit
                        Section.NAME -> NameSection(form)
                        Section.CONDITIONS -> ConditionSection(form)
                        Section.OPERATION -> OperationSection(form)
                        Section.DETAILS -> DetailSection(form)
                        Section.READS -> ReadSection(form)
                        Section.IGNORED -> IgnoredSection(form)
                        Section.DEFAULTS -> DefaultSection(form)
                        Section.SIGNS -> SignSection(form)
                        Section.NUMBERS -> NumberSection(form)
                    }
                }
            }
        }
    }

    val draft = editing?.draft ?: return
    if (ready == null || model.outcome != null) return
    if (problem == null) pick?.let { PickDialog(it) { pick = null } }
    if (choosingSample) SampleDialog(model) { choosingSample = false }
    if (choosingApp && problem == null) AppDialog(model, ready, draft) { choosingApp = false }
    if (model.resultShown && problem == null) {
        ResultDialog(
            preview,
            noSample = when {
                model.sampleId == null -> R.string.rules_result_no_sample
                model.sample is EventLookup.Found -> null
                else -> noSampleText(model.sample)
            },
            missingInstitution = draft.institutionId == null,
            tried = model.saveRefused,
            onDismiss = { model.showResult(false) },
        )
    }
    model.violation?.let {
        AlertDialog(
            onDismissRequest = model::dismissViolation,
            text = { Text(violationText(it)) },
            confirmButton = { TextButton(onClick = model::dismissViolation) { Text(stringResource(R.string.ok)) } },
        )
    }
    val institution = draft.institutionId?.let(ready.catalog.institutions::get)
    if (model.linkAsked && institution != null) {
        ConfirmDialog(
            title = stringResource(R.string.rules_link_title),
            text = stringResource(R.string.rules_link_body, draft.packageName, institution.name),
            confirm = stringResource(R.string.rules_link),
            onConfirm = model::link,
            onDismiss = { model.askLink(false) },
            enabled = model.canChange(ready),
        )
    }
}

private fun RuleDraft.usesRegex(): Boolean = (all + none).any { it.test == ConditionTest.PATTERN } ||
    reads.any { read -> read.options.any { it.pattern.regex != null } }

/** Always in view: where the draft stands with the sample, the way to the result, and saving. */
@Composable
private fun ResultBar(model: RuleEditorViewModel, preview: PreviewResult?, onResult: () -> Unit) {
    // Of what the keyboard leaves free, or the field being typed in has no room at a large font.
    val density = LocalDensity.current
    val free = LocalWindowInfo.current.containerSize.height - WindowInsets.ime.getBottom(density)
    val height = with(density) { free.toDp() } / 3
    val draft = model.editing?.draft ?: return
    val last = remember { arrayOfNulls<String>(1) }
    val visible = say(
        statusWords(
            preview,
            draft,
            sampled = model.sampleId != null,
            tried = model.saveRefused,
            elsewhere = model.elsewhere != null,
        ),
    )
    // Only what a finished preview says is announced, not every pause in typing.
    if (preview != null || model.sampleId == null || model.elsewhere != null) last[0] = visible
    val announced = last[0] ?: visible
    Surface(tonalElevation = 3.dp) {
        Column(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                )
                .heightIn(max = height)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            if (model.tooLong) {
                Text(
                    stringResource(R.string.rules_too_long),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                visible,
                Modifier.padding(top = 4.dp).clearAndSetSemantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = announced
                },
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = dropUnlessStarted(block = onResult)) {
                    Text(stringResource(R.string.rules_result_show))
                }
                Button(
                    onClick = dropUnlessStarted { model.save() },
                    enabled = !model.busy && model.elsewhere == null,
                ) {
                    Text(stringResource(R.string.finance_save))
                }
            }
        }
    }
}

@Composable
private fun ElsewhereCard(model: RuleEditorViewModel) {
    val elsewhere = model.elsewhere ?: return
    val changed = elsewhere == Elsewhere.CHANGED
    AttentionCard(
        if (changed) R.string.rules_changed_title else R.string.rules_deleted_title,
        if (changed) R.string.rules_changed_body else R.string.rules_deleted_body,
    ) {
        FlowRow {
            TextButton(onClick = model::discardMine, enabled = !model.busy) {
                Text(stringResource(R.string.rules_discard_mine))
            }
            TextButton(onClick = model::saveAsNew, enabled = !model.busy) {
                Text(stringResource(R.string.rules_save_as_new))
            }
        }
    }
}

/** The app's label, else its package name; null without a name. */
@Composable
private fun appLabel(packageName: String, apps: InstalledApps): String? {
    // Another app does not have the label of the last one until its own is read.
    val label by key(packageName) {
        produceState<String?>(null) { value = if (packageName.isBlank()) null else apps.label(packageName) }
    }
    return label ?: packageName.ifBlank { null }
}

@Composable
private fun installedApps(): InstalledApps {
    val context = LocalContext.current
    return remember { InstalledApps(context.packageManager, context.packageName) }
}

@Composable
private fun SourceSection(form: Form, onApp: () -> Unit) {
    val draft = form.draft
    val catalog = form.catalog
    SectionTitle(stringResource(R.string.rules_section_source))
    val institution = draft.institutionId?.let(catalog.institutions::get)
    val title = stringResource(R.string.rules_institution)
    val none = stringResource(R.string.rules_choose)
    val noInstitutions = stringResource(R.string.rules_no_institutions)
    val choices = catalog.institutions.values
        .filter { !it.archived || it.id == draft.institutionId }
        .sortedBy { it.name.lowercase() }
    val value = institution?.name
        ?: if (draft.institutionId != null) stringResource(R.string.rules_institution_not_found) else none
    PickButton(title, value, messages(form.errors) { it == DraftError.NoInstitution }) {
        form.pick(
            Pick(
                title,
                choices.map { choice ->
                    PickOption(choice.name, choice.id == draft.institutionId) {
                        form.edit { it.copy(institutionId = choice.id) }
                    }
                },
                noInstitutions,
            ),
        )
    }
    PickButton(
        stringResource(R.string.rules_app),
        appLabel(draft.packageName, installedApps()) ?: none,
        messages(form.errorAt(RulePlace.PackageName)) { true },
        onApp,
    )
    if (institution != null && draft.packageName.isNotBlank() && draft.packageName.trim() !in institution.packages) {
        Text(stringResource(R.string.rules_app_not_linked, institution.name))
        OutlinedButton(onClick = { form.model.askLink(true) }, enabled = form.model.canChange(form.ready)) {
            Text(stringResource(R.string.rules_link))
        }
    }
}

/** The apps of the institution and those that notifications were recorded from. */
@Composable
internal fun AppDialog(
    model: RuleEditorViewModel,
    ready: FinanceState.Ready,
    draft: RuleDraft,
    onDismiss: () -> Unit,
) {
    val history by model.history.collectAsStateWithLifecycle(HistorySnapshot())
    val apps = installedApps()
    val linked = draft.institutionId?.let(ready.catalog.institutions::get)?.packages.orEmpty()
    // The newest come first: an app may have been called something else before.
    val recorded = remember(history) {
        history.events.distinctBy { it.event.packageName }.associate { it.event.packageName to it.event.appLabel }
    }
    val names = (linked + recorded.keys + draft.packageName).filter { it.isNotBlank() }.distinct()
    val options = names.map { name ->
        val label = recorded[name]?.takeIf { it.isNotBlank() } ?: appLabel(name, apps) ?: name
        name to if (label == name) name else stringResource(R.string.rules_app_named, label, name)
    }.sortedBy { it.second.lowercase() }
    PickDialog(
        Pick(
            stringResource(R.string.rules_app),
            options.map { (name, label) ->
                PickOption(label, name == draft.packageName) { model.edit { it.copy(packageName = name) } }
            },
            // Until the history is read, an empty list does not say that there is none.
            stringResource(R.string.rules_no_apps).takeIf { !history.loading },
            chooserNotes(history, nothing = false, app = "").map { stringResource(it) },
        ),
        onDismiss,
    )
}

@Composable
private fun NameSection(form: Form) {
    val draft = form.draft
    SectionTitle(stringResource(R.string.rules_section_name))
    RuleField(
        draft.name,
        { next -> form.edit { it.copy(name = lineInput(next, it.name, Limits.NAME)) } },
        stringResource(R.string.rules_name),
        messages(form.errorAt(RulePlace.Name) + form.errorAt(RulePlace.Whole)) { true },
        keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    )
    SwitchRow(stringResource(R.string.rules_enabled), draft.enabled) { on -> form.edit { it.copy(enabled = on) } }
    Column {
        Text(stringResource(R.string.rules_purpose), style = MaterialTheme.typography.labelMedium)
        for (purpose in Purpose.entries) {
            val (title, explanation) = when (purpose) {
                Purpose.OPERATION -> R.string.rules_purpose_operation to R.string.rules_purpose_operation_hint
                Purpose.EXCLUSION -> R.string.rules_purpose_exclusion to R.string.rules_purpose_exclusion_hint
                Purpose.ADDITION -> R.string.rules_purpose_addition to R.string.rules_purpose_addition_hint
            }
            RadioRow(stringResource(title), stringResource(explanation), purpose == draft.purpose) {
                form.edit { it.copy(purpose = purpose) }
            }
        }
    }
}
