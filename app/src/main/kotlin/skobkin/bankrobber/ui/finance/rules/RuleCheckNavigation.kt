package skobkin.bankrobber.ui.finance.rules

import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import skobkin.bankrobber.AppContainer
import skobkin.bankrobber.ui.finance.transactions.newTransactionRoute
import skobkin.bankrobber.ui.finance.transactions.transactionRoute
import skobkin.bankrobber.ui.from

private const val EVENT_ID = "routeEvent"
private const val CHECK_ROUTE = "finance/rule-check/{$EVENT_ID}"

internal fun ruleCheckRoute(eventId: String) = "finance/rule-check/$eventId"

fun NavGraphBuilder.ruleCheckGraph(nav: NavController, container: AppContainer) {
    composable(CHECK_ROUTE) { entry ->
        val eventId = checkNotNull(entry.arguments?.getString(EVENT_ID))
        val model: RuleCheckViewModel = viewModel(
            factory = viewModelFactory {
                initializer {
                    RuleCheckViewModel(
                        eventId,
                        container.finance,
                        container.rules,
                        container.events,
                        container.transactions,
                        container.lookups,
                        container.proposals,
                    )
                }
            },
        )
        RuleCheckScreen(
            model,
            onBack = { nav.from(entry) { popBackStack() } },
            onEditor = { token -> nav.from(entry) { navigate(newTransactionRoute(eventId, token)) } },
            onNewRule = { app -> nav.from(entry) { navigate(newRuleForRoute(app, eventId)) } },
            onOpen = { id -> nav.from(entry) { navigate(transactionRoute(id)) } },
        )
    }
}
