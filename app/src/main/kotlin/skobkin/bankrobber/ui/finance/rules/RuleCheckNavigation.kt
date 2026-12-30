package skobkin.bankrobber.ui.finance.rules

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import skobkin.bankrobber.AppContainer
import skobkin.bankrobber.R
import skobkin.bankrobber.ui.finance.processing.UNCERTAIN_ROUTE
import skobkin.bankrobber.ui.finance.processing.UncertainScreen
import skobkin.bankrobber.ui.finance.processing.UncertainViewModel
import skobkin.bankrobber.ui.finance.transactions.ListFilter
import skobkin.bankrobber.ui.finance.transactions.TransactionListScreen
import skobkin.bankrobber.ui.finance.transactions.TransactionListViewModel
import skobkin.bankrobber.ui.finance.transactions.newTransactionRoute
import skobkin.bankrobber.ui.finance.transactions.transactionRoute
import skobkin.bankrobber.ui.from

private const val EVENT_ID = "routeEvent"
private const val CHECK_ROUTE = "finance/rule-check/{$EVENT_ID}"

/** The list of all transactions, to pick the one that an item belongs to. */
private const val PICK_ROUTE = "finance/rule-check/pick-target"
private const val PICKED = "pickedTransaction"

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
                        processing = container.processing,
                        saved = createSavedStateHandle(),
                    )
                }
            },
        )
        val picked by entry.savedStateHandle.getStateFlow<String?>(PICKED, null).collectAsStateWithLifecycle()
        LaunchedEffect(picked) {
            picked?.let {
                model.pick(it)
                entry.savedStateHandle[PICKED] = null
            }
        }
        RuleCheckScreen(
            model,
            onBack = { nav.from(entry) { popBackStack() } },
            onEditor = { token -> nav.from(entry) { navigate(newTransactionRoute(model.editorEvent, token)) } },
            onNewRule = { app -> nav.from(entry) { navigate(newRuleForRoute(app, eventId)) } },
            onEditRule = { id -> nav.from(entry) { navigate(editRuleRoute(id)) } },
            onOpen = { id -> nav.from(entry) { navigate(transactionRoute(id)) } },
            onPickTarget = { nav.from(entry) { navigate(PICK_ROUTE) } },
        )
    }
    composable(UNCERTAIN_ROUTE) { entry ->
        val model: UncertainViewModel = viewModel(
            factory = viewModelFactory {
                initializer {
                    UncertainViewModel(
                        container.finance,
                        container.processing,
                        container.events,
                        container.transactions.changes,
                    )
                }
            },
        )
        UncertainScreen(
            model,
            onBack = { nav.from(entry) { popBackStack() } },
            onOpen = { id -> nav.from(entry) { navigate(ruleCheckRoute(id)) } },
        )
    }
    composable(PICK_ROUTE) { entry ->
        val list: TransactionListViewModel = viewModel(
            factory = viewModelFactory {
                initializer {
                    TransactionListViewModel(
                        container.finance,
                        container.transactions,
                        createSavedStateHandle(),
                        ListFilter.ALL,
                    )
                }
            },
        )
        TransactionListScreen(
            model = list,
            onBack = { nav.from(entry) { popBackStack() } },
            onOpen = { id ->
                nav.from(entry) {
                    previousBackStackEntry?.savedStateHandle?.set(PICKED, id)
                    popBackStack()
                }
            },
            linked = emptySet(),
            pickTitle = R.string.review_pick_title,
        )
    }
}
