package skobkin.bankrobber.ui.finance.rules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.ui.AttentionCard
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.apps.InstalledApps
import skobkin.bankrobber.ui.finance.FinanceContent
import skobkin.bankrobber.ui.finance.problemTitle

@Composable
fun RuleListScreen(model: RuleListViewModel, onBack: () -> Unit, onNew: () -> Unit, onEdit: (RuleId) -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val rulesState by model.rulesState.collectAsStateWithLifecycle()
    val list by model.list.collectAsStateWithLifecycle()
    val ready = state as? FinanceState.Ready
    val institution = model.institutionId?.let { ready?.catalog?.institutions?.get(it) }
    val context = LocalContext.current
    val apps = remember { InstalledApps(context.packageManager, context.packageName) }

    Screen(
        title = institution?.let { stringResource(R.string.rules_title_of, it.name) }
            ?: stringResource(R.string.rules_title),
        onBack = onBack,
    ) { padding ->
        FinanceContent(model, padding, R.string.rules_read_only_body) { current ->
            val shown = list
            val problem = (rulesState as? RulesState.Unavailable)?.problem
            when {
                problem != null -> Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    AttentionCard(problemTitle(problem), R.string.rules_unavailable_body) {
                        TextButton(onClick = model::retryRules, enabled = !model.busy) {
                            Text(stringResource(R.string.retry))
                        }
                    }
                }
                shown == null -> Text(stringResource(R.string.finance_loading), Modifier.padding(16.dp))
                shown.isEmpty -> Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    Text(stringResource(R.string.rules_empty))
                    NewRule(onNew)
                }
                else -> Rules(model, current, shown, apps, onNew, onEdit)
            }
        }
    }

    val loaded = rulesState as? RulesState.Ready
    if (ready == null || loaded == null) return
    model.deleteAsked?.let { id ->
        val rule = loaded.rules.find { it.rule.id == id }?.rule ?: return@let
        ConfirmDialog(
            title = stringResource(R.string.rules_delete_title),
            text = stringResource(R.string.rules_delete_body, rule.name),
            confirm = stringResource(R.string.rules_delete),
            onConfirm = model::delete,
            onDismiss = { model.askDelete(null) },
            enabled = model.canChangeRules,
        )
    }
    if (model.deleteRowAsked != null && loaded.unreadable.any { it.row == model.deleteRowAsked }) {
        ConfirmDialog(
            title = stringResource(R.string.rules_delete_unreadable_title),
            text = stringResource(R.string.rules_delete_unreadable_body),
            confirm = stringResource(R.string.rules_delete),
            onConfirm = model::deleteUnreadable,
            onDismiss = { model.askDeleteRow(null) },
            enabled = model.canChangeRules,
        )
    }
}

@Composable
private fun NewRule(onNew: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(onClick = dropUnlessStarted(block = onNew), modifier = modifier) {
        Text(stringResource(R.string.rules_new))
    }
}

@Composable
private fun Rules(
    model: RuleListViewModel,
    ready: FinanceState.Ready,
    list: RuleList,
    apps: InstalledApps,
    onNew: () -> Unit,
    onEdit: (RuleId) -> Unit,
) {
    val canChange = model.canChangeRules
    LazyColumn(Modifier.fillMaxSize()) {
        item(key = "new") { NewRule(onNew, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        items(list.unreadable, key = { "row ${it.row}" }) { entry ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    entry.institutionName?.let { stringResource(R.string.rules_unreadable_of, it) }
                        ?: stringResource(R.string.rules_unreadable_any),
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = { model.askDeleteRow(entry.row) }, enabled = canChange) {
                    Text(stringResource(R.string.rules_delete))
                }
            }
            HorizontalDivider()
        }
        for (group in list.groups) {
            item(key = "${group.institutionId.value} ${group.packageName}") {
                GroupHeader(group, ready.readOnly, apps)
            }
            items(group.rules, key = { it.stored.rule.id.value }) { row ->
                Rule(model, row, model.canDuplicate(ready.catalog, row.stored.rule), ready.readOnly, onEdit)
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun GroupHeader(group: RuleGroup, readOnly: Boolean, apps: InstalledApps) {
    val label by produceState<String?>(null, group.packageName) { value = apps.label(group.packageName) }
    val institution = group.institutionName ?: stringResource(
        if (readOnly) R.string.rules_institution_not_found else R.string.rules_institution_deleted,
    )
    Text(
        stringResource(R.string.rules_group, institution, label ?: group.packageName),
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)
            .semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun Rule(
    model: RuleListViewModel,
    row: RuleRow,
    canDuplicate: Boolean,
    readOnly: Boolean,
    onEdit: (RuleId) -> Unit,
) {
    val rule = row.stored.rule
    val canChange = model.canChangeRules
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .toggleable(
                    value = rule.enabled,
                    enabled = canChange,
                    role = Role.Switch,
                    onValueChange = { model.setEnabled(row.stored, it) },
                )
                .heightIn(min = 48.dp)
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(rule.name, style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(purposeText(rule.purpose)), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = rule.enabled, onCheckedChange = null, enabled = canChange)
        }
        for (problem in row.problems) {
            Text(
                problemText(problem, readOnly),
                Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.error,
            )
        }
        FlowRow(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val edit = stringResource(R.string.rules_edit_named, rule.name)
            TextButton(
                onClick = dropUnlessStarted { onEdit(rule.id) },
                modifier = Modifier.semantics { contentDescription = edit },
            ) {
                Text(stringResource(R.string.rules_edit))
            }
            val copyName = stringResource(R.string.rules_copy_name)
            val duplicate = stringResource(R.string.rules_duplicate_named, rule.name)
            TextButton(
                onClick = { model.duplicate(row.stored, copyName) },
                enabled = canDuplicate,
                modifier = Modifier.semantics { contentDescription = duplicate },
            ) {
                Text(stringResource(R.string.rules_duplicate))
            }
            val delete = stringResource(R.string.rules_delete_named, rule.name)
            TextButton(
                onClick = { model.askDelete(rule.id) },
                enabled = canChange,
                modifier = Modifier.semantics { contentDescription = delete },
            ) {
                Text(stringResource(R.string.rules_delete))
            }
        }
    }
}

private fun purposeText(purpose: Purpose): Int = when (purpose) {
    Purpose.OPERATION -> R.string.rules_purpose_operation
    Purpose.EXCLUSION -> R.string.rules_purpose_exclusion
    Purpose.ADDITION -> R.string.rules_purpose_addition
}

/** [readOnly]: what is not there may only be unreadable. */
@Composable
private fun problemText(problem: RuleListProblem, readOnly: Boolean): String = when (problem) {
    RuleListProblem.NotLinked -> stringResource(R.string.rules_not_linked)
    RuleListProblem.ArchivedInstitution -> stringResource(R.string.rules_institution_archived)
    RuleListProblem.InvalidPattern -> stringResource(R.string.rules_invalid_pattern)
    RuleListProblem.CardNotLinked -> stringResource(R.string.rules_card_not_linked)
    is RuleListProblem.NoUsableAccount -> stringResource(R.string.rules_card_no_account, problem.card)
    RuleListProblem.SameAccount -> stringResource(R.string.rules_same_account)
    RuleListProblem.ClassificationNotForType -> stringResource(R.string.rules_classification_not_for_type)
    is RuleListProblem.OtherInstitution ->
        stringResource(R.string.rules_uses_other_institution, kindText(problem.kind), problem.name)
    is RuleListProblem.Unverifiable -> stringResource(R.string.rules_uses_unverifiable, kindText(problem.kind))
    is RuleListProblem.Broken -> {
        val kind = kindText(problem.kind)
        val archived = problem.archivedName
        when {
            archived != null -> stringResource(R.string.rules_uses_archived, kind, archived)
            readOnly -> stringResource(R.string.rules_uses_not_found, kind)
            else -> stringResource(R.string.rules_uses_deleted, kind)
        }
    }
}

@Composable
private fun kindText(kind: ReferenceKind): String = stringResource(
    when (kind) {
        ReferenceKind.INSTITUTION -> R.string.rules_kind_institution
        ReferenceKind.ACCOUNT -> R.string.rules_kind_account
        ReferenceKind.CARD -> R.string.rules_kind_card
        ReferenceKind.CURRENCY -> R.string.rules_kind_currency
        ReferenceKind.PAYEE -> R.string.rules_kind_payee
        ReferenceKind.CATEGORY -> R.string.rules_kind_category
        ReferenceKind.BUDGET_TAG -> R.string.rules_kind_budget_tag
        ReferenceKind.LABEL -> R.string.rules_kind_label
    },
)
