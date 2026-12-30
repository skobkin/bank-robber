package skobkin.bankrobber.ui.finance.processing

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.ProcessingMode
import skobkin.bankrobber.processing.ProcessingSettings
import skobkin.bankrobber.processing.ProcessorState
import skobkin.bankrobber.settings.AppSettings
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.ui.AttentionCard
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.apps.InstalledApps
import skobkin.bankrobber.ui.finance.FinanceContent
import skobkin.bankrobber.ui.finance.institutions.SectionTitle
import skobkin.bankrobber.ui.finance.linkedAppCollection
import skobkin.bankrobber.ui.finance.linkedAppNote
import skobkin.bankrobber.ui.finance.problemTitle

/** Where the lists of the screen are reached. */
class ProcessingLinks(
    val unrecognized: () -> Unit,
    val problems: () -> Unit,
    val waiting: () -> Unit,
    val uncertain: () -> Unit,
    val linkedApps: (InstitutionId) -> Unit,
)

@Composable
fun ProcessingScreen(model: ProcessingViewModel, onBack: () -> Unit, links: ProcessingLinks) {
    val state by model.processingState.collectAsStateWithLifecycle()
    val processor by model.processor.collectAsStateWithLifecycle()
    val appSettings by model.appSettings.collectAsStateWithLifecycle()
    var resetAsked by rememberSaveable { mutableStateOf(false) }
    var ignoreAsked by rememberSaveable { mutableStateOf(false) }

    Screen(title = stringResource(R.string.processing_title), onBack = onBack) { padding ->
        FinanceContent(model, padding, R.string.processing_read_only_body) { finance ->
            Column(Modifier.fillMaxSize()) {
                // Above what scrolls and always as high, so that nothing moves when work starts.
                Box(Modifier.fillMaxWidth().height(4.dp)) {
                    if (model.busy) {
                        val saving = stringResource(R.string.processing_saving)
                        LinearProgressIndicator(Modifier.fillMaxSize().semantics { stateDescription = saving })
                    }
                }
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val inset = Modifier.padding(horizontal = 16.dp)
                    when (val current = state) {
                        ProcessingState.Loading -> CircularProgressIndicator(inset)
                        is ProcessingState.Unavailable -> AttentionCard(
                            problemTitle(current.problem),
                            R.string.processing_unavailable_body,
                            inset,
                        ) {
                            TextButton(onClick = model::retryProcessing, enabled = !model.busy) {
                                Text(stringResource(R.string.retry))
                            }
                        }
                        ProcessingState.Damaged -> AttentionCard(
                            R.string.processing_damaged_title,
                            R.string.processing_damaged_body,
                            inset,
                        ) {
                            TextButton(onClick = { resetAsked = true }, enabled = !model.busy) {
                                Text(stringResource(R.string.processing_reset))
                            }
                        }
                        is ProcessingState.Ready -> {
                            if (current.missed) Missed(model, inset) { ignoreAsked = true }
                            Default(model, current.settings)
                            PauseAll(model, current.settings.paused)
                            HorizontalDivider()
                            Banks(model, finance.catalog, current.settings, appSettings, links.linkedApps)
                            HorizontalDivider()
                            Work(model, finance, current, processor)
                            HorizontalDivider()
                            Lists(current, links)
                        }
                    }
                }
            }
        }
    }

    // A question goes away with its subject, and does not come back with it.
    LaunchedEffect(state) {
        val current = state
        if (current != ProcessingState.Loading && current != ProcessingState.Damaged) resetAsked = false
        if (current is ProcessingState.Ready && !current.missed) ignoreAsked = false
    }
    if (resetAsked && state == ProcessingState.Damaged) {
        ConfirmDialog(
            title = stringResource(R.string.processing_reset_title),
            text = stringResource(R.string.processing_reset_body),
            confirm = stringResource(R.string.processing_reset),
            onConfirm = {
                resetAsked = false
                model.resetToOff()
            },
            onDismiss = { resetAsked = false },
            enabled = !model.busy,
        )
    }
    if (ignoreAsked && (state as? ProcessingState.Ready)?.missed == true) {
        ConfirmDialog(
            title = stringResource(R.string.processing_missed_ignore_title),
            text = stringResource(R.string.processing_missed_ignore_body),
            confirm = stringResource(R.string.processing_missed_ignore),
            onConfirm = {
                ignoreAsked = false
                model.ignoreMissed()
            },
            onDismiss = { ignoreAsked = false },
            enabled = !model.busy,
        )
    }
}

@Composable
private fun Missed(model: ProcessingViewModel, modifier: Modifier, onIgnore: () -> Unit) {
    AttentionCard(
        R.string.processing_missed_title,
        R.string.processing_missed_body,
        modifier,
        extra = stringResource(R.string.processing_missed_looking).takeIf { model.looking },
    ) {
        FlowRow {
            TextButton(onClick = model::lookForMissed, enabled = !model.busy) {
                Text(stringResource(R.string.processing_missed_look))
            }
            TextButton(onClick = onIgnore, enabled = !model.busy) {
                Text(stringResource(R.string.processing_missed_ignore))
            }
        }
    }
}

@Composable
private fun Default(model: ProcessingViewModel, settings: ProcessingSettings) {
    val inset = Modifier.padding(horizontal = 16.dp)
    val title = stringResource(R.string.processing_default_title)
    SectionTitle(title, inset)
    Text(stringResource(R.string.processing_default_body), inset)
    Column(Modifier.selectableGroup()) {
        for (mode in ProcessingMode.entries) {
            Choice(title, modeText(mode), settings.default == mode, !model.busy) { model.setDefault(mode) }
        }
    }
}

@Composable
private fun modeText(mode: ProcessingMode): String = stringResource(
    when (mode) {
        ProcessingMode.OFF -> R.string.processing_mode_off
        ProcessingMode.PREPARE -> R.string.processing_mode_prepare
    },
)

/** One of the choices of [of], which screen readers name with it. */
@Composable
private fun Choice(of: String, label: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    val description = stringResource(R.string.processing_choice, of, label)
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .semantics { contentDescription = description }
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label, Modifier.weight(1f))
    }
}

@Composable
private fun PauseAll(model: ProcessingViewModel, paused: Boolean) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = paused, enabled = !model.busy, role = Role.Switch, onValueChange = model::setPaused)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.processing_pause), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(if (paused) R.string.processing_pause_on else R.string.processing_pause_off))
        }
        Switch(checked = paused, onCheckedChange = null, enabled = !model.busy)
    }
}

@Composable
private fun Banks(
    model: ProcessingViewModel,
    catalog: FinanceCatalog,
    settings: ProcessingSettings,
    appSettings: AppSettings?,
    onLinkedApps: (InstitutionId) -> Unit,
) {
    val inset = Modifier.padding(horizontal = 16.dp)
    SectionTitle(stringResource(R.string.processing_banks_title), inset)
    val context = LocalContext.current
    val apps = remember { InstalledApps(context.packageManager, context.packageName) }
    // An archived institution is shown only for its override.
    val banks = catalog.institutions.values
        .filter { !it.archived || it.id in settings.institutions }
        .sortedWith(compareBy({ it.archived }, { it.name.lowercase() }))
    if (banks.isEmpty()) Text(stringResource(R.string.processing_banks_empty), inset)
    for (bank in banks) {
        key(bank.id) { Bank(model, bank, settings, appSettings, apps, onLinkedApps) }
    }
}

@Composable
private fun Bank(
    model: ProcessingViewModel,
    bank: Institution,
    settings: ProcessingSettings,
    appSettings: AppSettings?,
    apps: InstalledApps,
    onLinkedApps: (InstitutionId) -> Unit,
) {
    val inset = Modifier.padding(horizontal = 16.dp)
    SectionTitle(bank.name, inset)
    Text(stringResource(R.string.processing_effective, effectiveText(effective(settings, bank))), inset)
    Column(Modifier.selectableGroup()) {
        val override = settings.institutions[bank.id]
        for (mode in listOf(null) + ProcessingMode.entries) {
            val label = if (mode == null) stringResource(R.string.processing_mode_inherit) else modeText(mode)
            Choice(bank.name, label, override == mode, !model.busy) { model.setOverride(bank.id, mode) }
        }
    }
    if (bank.packages.isEmpty()) Text(stringResource(R.string.processing_no_apps), inset)
    for (packageName in bank.packages.sorted()) {
        key(packageName) {
            val label by produceState<String?>(null, packageName) { value = apps.label(packageName) }
            val name = label ?: packageName
            val collection = appSettings?.let { linkedAppCollection(packageName, it) }
            val note = collection?.let { linkedAppNote(it) }
            Column(inset) {
                Text(if (note == null) name else stringResource(R.string.processing_app_not_collected, name))
                if (note != null) Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    val description = stringResource(R.string.processing_linked_apps_named, bank.name)
    TextButton(
        onClick = dropUnlessStarted { onLinkedApps(bank.id) },
        modifier = Modifier.padding(horizontal = 4.dp).semantics { contentDescription = description },
    ) {
        Text(stringResource(R.string.processing_linked_apps))
    }
}

@Composable
private fun Work(
    model: ProcessingViewModel,
    finance: FinanceState.Ready,
    state: ProcessingState.Ready,
    processor: ProcessorState,
) {
    val inset = Modifier.padding(horizontal = 16.dp)
    SectionTitle(stringResource(R.string.processing_work_title), inset)
    val off = !state.settings.isOn(finance)
    val on = !off && !state.settings.paused
    if (processor.running) Text(stringResource(R.string.processing_running), inset)
    if (state.switching) {
        val switching = if (on) R.string.processing_switch_starting else R.string.processing_switch_stopping
        Text(stringResource(switching), inset)
    }
    if (state.settings.paused) Text(stringResource(R.string.processing_status_paused), inset)
    val waiting = state.counts[DecisionState.WAITING] ?: 0
    if (waiting == 0) {
        Text(stringResource(R.string.processing_nothing_waits), inset)
    } else {
        Text(pluralStringResource(R.plurals.processing_waiting_count, waiting, waiting), inset)
        val unlinked = state.settings.lacksApps(finance)
        val why = when {
            // Before all else: the button would end what waits, instead of continuing it.
            unlinked -> stringResource(R.string.processing_waits_unlinked)
            state.settings.paused -> pluralStringResource(R.plurals.processing_waits_paused, waiting)
            off -> pluralStringResource(R.plurals.processing_waits_off, waiting)
            else -> stringResource(R.string.processing_waits_button)
        }
        Text(why, inset)
        if (unlinked && state.settings.paused) {
            Text(stringResource(R.string.processing_waits_unlinked_paused), inset)
        }
    }
    if (processor.retryUnavailable) {
        Text(stringResource(R.string.processing_retry_unavailable), inset, color = MaterialTheme.colorScheme.error)
    }
    if (waiting > 0 || state.problems > 0) Text(stringResource(R.string.processing_button_ends), inset)
    Button(onClick = model::processPending, enabled = !model.busy, modifier = inset) {
        Text(stringResource(R.string.processing_process))
    }
}

@Composable
private fun Lists(state: ProcessingState.Ready, links: ProcessingLinks) {
    SectionTitle(stringResource(R.string.processing_lists_title), Modifier.padding(horizontal = 16.dp))
    fun count(of: DecisionState) = state.counts[of] ?: 0
    Column {
        ListLink(R.string.processing_list_unrecognized, count(DecisionState.UNMATCHED), links.unrecognized)
        ListLink(R.string.processing_list_problems, state.problems, links.problems)
        ListLink(R.string.processing_list_waiting, count(DecisionState.WAITING), links.waiting)
        ListLink(R.string.processing_list_uncertain, count(DecisionState.UNCERTAIN), links.uncertain)
    }
}

@Composable
private fun ListLink(title: Int, count: Int, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = dropUnlessStarted(block = onClick))
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.processing_list_count, stringResource(title), count))
    }
}
