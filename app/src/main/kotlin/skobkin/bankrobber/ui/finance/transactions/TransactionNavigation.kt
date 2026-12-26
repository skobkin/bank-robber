package skobkin.bankrobber.ui.finance.transactions

import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import skobkin.bankrobber.AppContainer
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.ui.from

const val TRANSACTIONS_ROUTE = "transactions"

// Route arguments share the saved state of a screen's view model, hence the prefix.
private const val TRANSACTION_ID = "routeTransaction"
private const val DETAIL = "transaction/{$TRANSACTION_ID}"

/** The transaction list and the screens of one transaction. */
fun NavGraphBuilder.transactionGraph(nav: NavController, container: AppContainer, onEvent: (String) -> Unit) {
    composable(TRANSACTIONS_ROUTE) { entry ->
        val model: TransactionListViewModel = viewModel(
            factory = viewModelFactory {
                initializer {
                    TransactionListViewModel(container.finance, container.transactions, createSavedStateHandle())
                }
            },
        )
        TransactionListScreen(
            model = model,
            onBack = { nav.from(entry) { popBackStack() } },
            onOpen = { id -> nav.from(entry) { navigate("transaction/$id") } },
        )
    }
    composable(DETAIL) { entry ->
        val id = TransactionId(checkNotNull(entry.arguments?.getString(TRANSACTION_ID)))
        val model: TransactionDetailViewModel = viewModel(
            factory = viewModelFactory {
                initializer {
                    TransactionDetailViewModel(container.finance, container.transactions, container.events, id)
                }
            },
        )
        TransactionDetailScreen(
            model = model,
            onBack = { nav.from(entry) { popBackStack() } },
            onOpenEvent = { event -> nav.from(entry) { onEvent(event) } },
        )
    }
}
