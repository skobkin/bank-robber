package skobkin.bankrobber.ui.finance.transactions

import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import skobkin.bankrobber.AppContainer
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.ui.from

private const val STARTED = "routeStarted"
private const val CHOSEN = "routeChosen"
private const val PICK = "combine/{$STARTED}"
private const val MERGE = "merge/{$STARTED}/{$CHOSEN}"

internal fun combineRoute(id: String) = "combine/$id"

/** Picking the other side of a transfer, and the preview of the merge. */
internal fun NavGraphBuilder.mergeGraph(
    nav: NavController,
    container: AppContainer,
    keepsDraft: (NavBackStackEntry) -> Boolean,
) {
    composable(PICK) { entry ->
        val id = TransactionId(checkNotNull(entry.arguments?.getString(STARTED)))
        val model: MergePickViewModel = viewModel(
            factory = viewModelFactory {
                initializer { MergePickViewModel(container.finance, container.transactions, id) }
            },
        )
        MergePickScreen(
            model = model,
            onBack = { nav.from(entry) { popBackStack() } },
            onPick = { other -> nav.from(entry) { navigate("merge/${id.value}/$other") } },
        )
    }
    composable(MERGE) { entry ->
        val started = TransactionId(checkNotNull(entry.arguments?.getString(STARTED)))
        val chosen = TransactionId(checkNotNull(entry.arguments?.getString(CHOSEN)))
        val model: MergeViewModel = viewModel(
            factory = viewModelFactory {
                initializer {
                    MergeViewModel(
                        container.finance,
                        container.transactions,
                        container.events,
                        createSavedStateHandle(),
                        started,
                        chosen,
                    )
                }
            },
        )
        MergeScreen(
            model = model,
            onBack = { nav.from(entry) { popBackStack() } },
            onMerged = {
                nav.from(entry) {
                    // No screen of an entry may stay below, as one of them may be of the absorbed one. Only
                    // a screen with input ends that, which would be lost unasked: so each one is looked at.
                    while (
                        currentBackStackEntry?.let(keepsDraft) != true &&
                        runCatching { getBackStackEntry(DETAIL_ROUTE) }.isSuccess
                    ) {
                        popBackStack()
                    }
                    navigate(transactionRoute(started.value))
                }
            },
        )
    }
}
