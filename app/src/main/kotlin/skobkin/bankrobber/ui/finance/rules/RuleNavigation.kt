package skobkin.bankrobber.ui.finance.rules

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import skobkin.bankrobber.AppContainer
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.ui.from

// Route arguments share the saved state of a screen's view model with its drafts, hence the prefix.
private const val INSTITUTION_ID = "routeInstitution"
private const val RULE_ID = "routeRule"
private const val PACKAGE = "routePackage"
private const val SAMPLE = "routeSample"

/** The editor of the rule with the ID, or of a new one of the institution. */
internal const val RULE_EDITOR_ROUTE = "finance/rule-editor?$RULE_ID={$RULE_ID}&$INSTITUTION_ID={$INSTITUTION_ID}" +
    "&$PACKAGE={$PACKAGE}&$SAMPLE={$SAMPLE}"

/** Over the editor, whose model it uses. */
private const val RULE_COMPARISON_ROUTE = "finance/rule-comparison"

/** All rules, or those of one institution. */
const val RULES_ROUTE = "finance/rules?$INSTITUTION_ID={$INSTITUTION_ID}"

fun rulesRoute(institution: InstitutionId? = null): String =
    if (institution == null) "finance/rules" else "finance/rules?$INSTITUTION_ID=${institution.value}"

internal fun editRuleRoute(id: RuleId) = "finance/rule-editor?$RULE_ID=${id.value}"

internal fun newRuleRoute(institution: InstitutionId?): String =
    "finance/rule-editor" + if (institution == null) "" else "?$INSTITUTION_ID=${institution.value}"

/** A new rule for the app of a notification, tried on that one. */
internal fun newRuleForRoute(packageName: String, eventId: String) =
    "finance/rule-editor?$PACKAGE=$packageName&$SAMPLE=$eventId"

fun NavGraphBuilder.ruleGraph(nav: NavController, container: AppContainer, onEvent: (String) -> Unit) {
    composable(RULES_ROUTE, arguments = listOf(navArgument(INSTITUTION_ID) { nullable = true })) { entry ->
        val institution = entry.arguments?.getString(INSTITUTION_ID)?.let(::InstitutionId)
        val model: RuleListViewModel = viewModel(
            factory = viewModelFactory {
                initializer {
                    RuleListViewModel(
                        container.finance,
                        container.rules,
                        container.lookups,
                        createSavedStateHandle(),
                        institution,
                    )
                }
            },
        )
        RuleListScreen(
            model,
            onBack = { nav.from(entry) { popBackStack() } },
            onNew = { nav.from(entry) { navigate(newRuleRoute(institution)) } },
            onEdit = { id -> nav.from(entry) { navigate(editRuleRoute(id)) } },
        )
    }
    composable(
        RULE_EDITOR_ROUTE,
        arguments = listOf(RULE_ID, INSTITUTION_ID, PACKAGE, SAMPLE)
            .map { name -> navArgument(name) { nullable = true } },
    ) { entry ->
        val model = editorModel(entry, container)
        RuleEditorScreen(
            model,
            isNew = entry.arguments?.getString(RULE_ID) == null,
            onCompare = { nav.from(entry) { navigate(RULE_COMPARISON_ROUTE) } },
            onDone = { nav.from(entry) { popBackStack() } },
        )
    }
    composable(RULE_COMPARISON_ROUTE) { entry ->
        val editor = remember(entry) { nav.getBackStackEntry(RULE_EDITOR_ROUTE) }
        ComparisonScreen(
            editorModel(editor, container),
            onOpen = { id -> nav.from(entry) { onEvent(id) } },
            onBack = { nav.from(entry) { popBackStack() } },
        )
    }
}

/** The model of the editor of [entry]. */
@Composable
private fun editorModel(entry: NavBackStackEntry, container: AppContainer): RuleEditorViewModel {
    val target = entry.arguments?.getString(RULE_ID)?.let { RuleTarget.Existing(RuleId(it)) }
        ?: RuleTarget.New(
            entry.arguments?.getString(INSTITUTION_ID)?.let(::InstitutionId),
            entry.arguments?.getString(PACKAGE).orEmpty(),
            entry.arguments?.getString(SAMPLE),
        )
    return viewModel(
        entry,
        factory = viewModelFactory {
            initializer {
                RuleEditorViewModel(
                    container.finance,
                    container.rules,
                    container.events,
                    container.lookups,
                    createSavedStateHandle(),
                    target,
                )
            }
        },
    )
}
