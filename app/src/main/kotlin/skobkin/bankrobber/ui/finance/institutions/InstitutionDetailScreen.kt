package skobkin.bankrobber.ui.finance.institutions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.settings.AppSettings
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.apps.AppIcon
import skobkin.bankrobber.ui.apps.InstalledApps
import skobkin.bankrobber.ui.finance.BlockedDialog
import skobkin.bankrobber.ui.finance.FinanceContent
import skobkin.bankrobber.ui.finance.describeAccount
import skobkin.bankrobber.ui.finance.describeCard
import skobkin.bankrobber.ui.finance.distinction
import skobkin.bankrobber.ui.finance.distinctionText
import skobkin.bankrobber.ui.finance.linkedAppCollection
import skobkin.bankrobber.ui.finance.linkedAppNote
import skobkin.bankrobber.ui.finance.processing.Effective
import skobkin.bankrobber.ui.finance.processing.dashboardStatus
import skobkin.bankrobber.ui.finance.processing.dashboardText
import skobkin.bankrobber.ui.finance.processing.effective
import skobkin.bankrobber.ui.finance.processing.effectiveText
import skobkin.bankrobber.ui.finance.rules.RuleTargetEntry
import skobkin.bankrobber.ui.finance.rules.withRuleUse

private const val SHORT_NOTES_LINES = 4

@Composable
fun InstitutionDetailScreen(
    model: InstitutionDetailViewModel,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onAddAccount: () -> Unit,
    onOpenAccount: (AccountId) -> Unit,
    onAddCard: () -> Unit,
    onOpenCard: (CardId) -> Unit,
    onApps: () -> Unit,
    onRules: () -> Unit,
    onNewRule: () -> Unit,
    rules: RulesState,
    processing: ProcessingState,
    onProcessing: () -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val icons = remember { InstalledApps(context.packageManager, context.packageName) }
    val ready = state as? FinanceState.Ready
    val institution = ready?.catalog?.institutions?.get(model.institutionId)
    LeaveEffect(model) { onBack() }

    Screen(
        title = stringResource(R.string.institutions_detail_title),
        onBack = onBack,
        actions = {
            TextButton(onClick = onEdit, enabled = ready != null && institution != null && model.canChange(ready)) {
                Text(stringResource(R.string.institutions_edit))
            }
        },
    ) { padding ->
        FinanceContent(model, padding) { current ->
            val shown = current.catalog.institutions[model.institutionId] ?: return@FinanceContent
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                InstitutionBody(
                    model, current, shown, settings, icons,
                    onAddAccount, onOpenAccount, onAddCard, onOpenCard, onApps, onRules, onNewRule,
                    processing, onProcessing,
                )
            }
        }
    }

    if (ready == null || institution == null) return
    if (model.archiveAsked) {
        ConfirmDialog(
            title = stringResource(R.string.institutions_archive_title),
            text = stringResource(R.string.institutions_archive_body),
            confirm = stringResource(R.string.institutions_archive),
            onConfirm = { model.setArchived(true) },
            onDismiss = { model.askArchive(false) },
            enabled = model.canChange(ready),
        )
    }
    if (model.deleteAsked) DeleteInstitution(model, ready, institution, rules)
}

@Composable
private fun DeleteInstitution(
    model: InstitutionDetailViewModel,
    ready: FinanceState.Ready,
    institution: Institution,
    rules: RulesState,
) {
    val catalog: FinanceCatalog = ready.catalog
    if (model.hasDependents(catalog)) {
        BlockedDialog(
            title = stringResource(R.string.institutions_blocked_title),
            reason = stringResource(R.string.finance_has_dependents),
            names = accountsShown(catalog, institution.id, archivedToo = true).map { describeAccount(it, catalog) } +
                cardsShown(catalog, institution.id, archivedToo = true).map { describeCard(it, catalog) },
            onDismiss = { model.askDelete(false) },
        )
    } else {
        ConfirmDialog(
            title = stringResource(R.string.institutions_delete_institution_title),
            text = withRuleUse(
                stringResource(R.string.institutions_delete_institution_body),
                rules,
                catalog,
                RuleTargetEntry.OfInstitution(institution.id),
            ),
            confirm = stringResource(R.string.institutions_delete),
            onConfirm = model::delete,
            onDismiss = { model.askDelete(false) },
            enabled = model.canChange(ready),
        )
    }
}

@Composable
private fun InstitutionBody(
    model: InstitutionDetailViewModel,
    ready: FinanceState.Ready,
    institution: Institution,
    settings: AppSettings?,
    icons: InstalledApps,
    onAddAccount: () -> Unit,
    onOpenAccount: (AccountId) -> Unit,
    onAddCard: () -> Unit,
    onOpenCard: (CardId) -> Unit,
    onApps: () -> Unit,
    onRules: () -> Unit,
    onNewRule: () -> Unit,
    processing: ProcessingState,
    onProcessing: () -> Unit,
) {
    val catalog = ready.catalog
    val canChange = model.canChange(ready)
    val inset = Modifier.padding(horizontal = 16.dp)
    val accounts = accountsShown(catalog, institution.id, model.showArchived)
    val cards = cardsShown(catalog, institution.id, model.showArchived)
    val anyArchived = catalog.accountsOf(institution.id).any { it.archived } ||
        catalog.cardsOf(institution.id).any { it.archived }

    Text(institution.name, inset, style = MaterialTheme.typography.headlineSmall)
    if (institution.archived) Text(stringResource(R.string.institutions_is_archived), inset)
    institution.notes?.let { Notes(it, model.notesExpanded, model::expandNotes, inset) }
    if (anyArchived) {
        Row(
            Modifier.fillMaxWidth()
                .toggleable(value = model.showArchived, role = Role.Switch, onValueChange = model::showArchived)
                .heightIn(min = 48.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.institutions_show_archived), Modifier.weight(1f))
            Switch(checked = model.showArchived, onCheckedChange = null)
        }
    }

    HorizontalDivider()
    SectionTitle(stringResource(R.string.institutions_accounts_title), inset)
    if (accounts.isEmpty()) Text(stringResource(emptyAccountsText(catalog, institution.id, ready.readOnly)), inset)
    for (account in accounts) {
        val currency = catalog.currencies[account.currencyId]?.code
        val details = joined(currency, distinctionText(distinction(account, catalog)))
        EntityRow(account.name, marked(details, account.archived), onClick = { onOpenAccount(account.id) })
    }
    OutlinedButton(onClick = onAddAccount, enabled = canChange && !institution.archived, modifier = inset) {
        Text(stringResource(R.string.institutions_add_account))
    }

    HorizontalDivider()
    SectionTitle(stringResource(R.string.institutions_cards_title), inset)
    if (cards.isEmpty()) Text(stringResource(emptyCardsText(catalog, institution.id, ready.readOnly)), inset)
    for (card in cards) {
        val digits = card.lastFour?.let { stringResource(R.string.finance_card_ending, it) }
        val details = joined(digits, distinctionText(distinction(card, catalog)))
        EntityRow(card.name, marked(details, card.archived), onClick = { onOpenCard(card.id) })
    }
    OutlinedButton(onClick = onAddCard, enabled = canChange && !institution.archived, modifier = inset) {
        Text(stringResource(R.string.institutions_add_card))
    }

    HorizontalDivider()
    SectionTitle(stringResource(R.string.institutions_apps_title), inset)
    if (institution.packages.isEmpty()) Text(stringResource(R.string.institutions_apps_empty), inset)
    for (packageName in institution.packages.sorted()) {
        // Its label and icon belong to the app, not to the place in the list.
        key(packageName) { LinkedApp(packageName, settings, icons) }
    }
    OutlinedButton(onClick = onApps, enabled = canChange, modifier = inset) {
        Text(stringResource(R.string.institutions_choose_apps))
    }
    FlowRow(inset, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onRules) { Text(stringResource(R.string.rules_show)) }
        // A rule of an archived institution is not used.
        OutlinedButton(onClick = onNewRule, enabled = !institution.archived) {
            Text(stringResource(R.string.rules_new))
        }
    }

    HorizontalDivider()
    Row(
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClick = dropUnlessStarted(block = onProcessing))
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.processing_institution_row, processingText(processing, institution)))
    }

    HorizontalDivider()
    Column(inset) {
        EntityActions(
            archived = institution.archived,
            canArchive = canChange,
            canDelete = canChange,
            onArchive = { if (institution.archived) model.setArchived(false) else model.askArchive(true) },
            onDelete = { model.askDelete(true) },
        )
    }
}

/** What the settings of [institution] come to, or what keeps them from being known. */
@Composable
private fun processingText(processing: ProcessingState, institution: Institution): String = when (processing) {
    is ProcessingState.Ready -> {
        val effective = effective(processing.settings, institution)
        // "Prepares" would promise what cannot happen.
        if (institution.packages.isEmpty() && (effective == Effective.PREPARES || effective == Effective.PAUSED)) {
            stringResource(R.string.processing_no_apps)
        } else {
            effectiveText(effective)
        }
    }
    // The catalog matters only while the state is ready.
    else -> dashboardText(dashboardStatus(processing, FinanceState.Loading))
}

/** A few lines of the notes, and all of them on request, so that they do not push the rest away. */
@Composable
private fun Notes(notes: String, expanded: Boolean, onExpand: (Boolean) -> Unit, modifier: Modifier) {
    var foldable by remember(notes) { mutableStateOf(expanded) }
    Text(
        notes,
        modifier,
        maxLines = if (expanded) Int.MAX_VALUE else SHORT_NOTES_LINES,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { foldable = if (expanded) it.lineCount > SHORT_NOTES_LINES else it.hasVisualOverflow },
    )
    if (foldable) {
        TextButton(onClick = { onExpand(!expanded) }, modifier = modifier) {
            Text(stringResource(if (expanded) R.string.institutions_show_less else R.string.institutions_show_more))
        }
    }
}

private fun joined(vararg parts: String?): String? =
    parts.filterNotNull().takeIf { it.isNotEmpty() }?.joinToString(" \u00b7 ")

/** [text] with the archived mark, or the mark alone. */
@Composable
private fun marked(text: String?, archived: Boolean): String? = when {
    !archived -> text
    text == null -> stringResource(R.string.institutions_archived)
    else -> stringResource(R.string.finance_archived_mark, text)
}

@Composable
private fun LinkedApp(packageName: String, settings: AppSettings?, icons: InstalledApps) {
    val label by produceState<String?>(null, packageName) { value = icons.label(packageName) }
    val note = settings?.let { linkedAppNote(linkedAppCollection(packageName, it)) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(packageName, icons)
        Column(Modifier.weight(1f)) {
            Text(label ?: packageName)
            if (note != null) Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
