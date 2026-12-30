package skobkin.bankrobber.ui.finance.processing

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import skobkin.bankrobber.AppContainer
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.ui.finance.appsRoute
import skobkin.bankrobber.ui.finance.rules.editRuleRoute
import skobkin.bankrobber.ui.finance.rules.ruleCheckRoute
import skobkin.bankrobber.ui.finance.rules.rulesRoute
import skobkin.bankrobber.ui.from

/** The screen of background processing and its lists. */
fun NavGraphBuilder.processingGraph(nav: NavController, container: AppContainer) {
    composable(PROCESSING_ROUTE) { entry ->
        val model: ProcessingViewModel = viewModel(
            factory = viewModelFactory {
                initializer {
                    ProcessingViewModel(
                        container.finance,
                        container.processing,
                        container.settings,
                        container.processor.state,
                    )
                }
            },
        )
        fun go(route: String) = nav.from(entry) { navigate(route) }
        ProcessingScreen(
            model,
            onBack = { nav.from(entry) { popBackStack() } },
            links = ProcessingLinks(
                unrecognized = { go(UNRECOGNIZED_ROUTE) },
                problems = { go(PROBLEMS_ROUTE) },
                waiting = { go(WAITING_ROUTE) },
                uncertain = { go(UNCERTAIN_ROUTE) },
                linkedApps = { go(appsRoute(it)) },
            ),
        )
    }
    composable(UNRECOGNIZED_ROUTE) { Notifications(nav, it, container, DecisionState.UNMATCHED) }
    composable(PROBLEMS_ROUTE) { Notifications(nav, it, container, DecisionState.PROBLEM) }
    composable(WAITING_ROUTE) { Notifications(nav, it, container, DecisionState.WAITING) }
}

@Composable
private fun Notifications(nav: NavController, entry: NavBackStackEntry, container: AppContainer, shown: DecisionState) {
    val model: NotificationListViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                NotificationListViewModel(
                    container.finance,
                    container.processing,
                    container.events,
                    container.transactions.changes,
                    shown,
                )
            }
        },
    )
    NotificationListScreen(
        model,
        onBack = { nav.from(entry) { popBackStack() } },
        onCheck = { nav.from(entry) { navigate(ruleCheckRoute(it)) } },
        onRule = { nav.from(entry) { navigate(editRuleRoute(it)) } },
        onRules = { nav.from(entry) { navigate(rulesRoute()) } },
    )
}
