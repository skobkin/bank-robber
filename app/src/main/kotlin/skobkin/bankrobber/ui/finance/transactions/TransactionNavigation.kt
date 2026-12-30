package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import skobkin.bankrobber.AppContainer
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.ui.MessageDialog
import skobkin.bankrobber.ui.finance.NEW_CURRENCY_ROUTE
import skobkin.bankrobber.ui.finance.PICKED_CURRENCY
import skobkin.bankrobber.ui.finance.institutions.LeaveEffect
import skobkin.bankrobber.ui.finance.processing.ReviewSources
import skobkin.bankrobber.ui.finance.rules.ruleCheckRoute
import skobkin.bankrobber.ui.from

const val TRANSACTIONS_ROUTE = "transactions"

// Route arguments share the saved state of a screen's view model, hence the prefix.
private const val TRANSACTION_ID = "routeTransaction"
internal const val DETAIL_ROUTE = "transaction/{$TRANSACTION_ID}"
private const val EVENT_ID = "routeEvent"
private const val TO_TRANSFER = "routeToTransfer"
private const val PROPOSAL = "routeProposal"

/** The editor: of a stored transaction, or of a new one, which may start from a notification. */
internal const val EDITOR_ROUTE =
    "transaction-editor?$TRANSACTION_ID={$TRANSACTION_ID}&$EVENT_ID={$EVENT_ID}&$TO_TRANSFER={$TO_TRANSFER}" +
        "&$PROPOSAL={$PROPOSAL}"

private const val ATTACH = "attach-notification/{$TRANSACTION_ID}"
private const val LINK = "link-transaction/{$EVENT_ID}"
private const val RELATION = "routeRelation"
private const val RELATE = "relate-transaction/{$TRANSACTION_ID}/{$RELATION}"

private fun editorRoute(id: String) = "transaction-editor?$TRANSACTION_ID=$id"

internal fun linkTransactionRoute(eventId: String) = "link-transaction/$eventId"

internal fun transactionRoute(id: String) = "transaction/$id"

@Composable
private fun linkModel(container: AppContainer, target: LinkTarget): LinkViewModel = viewModel(
    factory = viewModelFactory {
        initializer { LinkViewModel(container.finance, container.transactions, target) }
    },
)

private fun reviewSources(container: AppContainer) = ReviewSources(
    container.processing,
    container.events,
    container.finance,
    container.rules,
    container.lookups,
)

/** The editor of a new transaction; [token] is that of a proposal for [eventId]. */
internal fun newTransactionRoute(eventId: String? = null, token: String? = null) =
    "transaction-editor" + if (eventId == null) {
        ""
    } else {
        "?$EVENT_ID=$eventId" + if (token == null) "" else "&$PROPOSAL=$token"
    }

/** The transaction list and the screens of one transaction. */
fun NavGraphBuilder.transactionGraph(
    nav: NavController,
    container: AppContainer,
    onEvent: (String) -> Unit,
    /** True of a screen with typed text that popping it would lose. */
    keepsDraft: (NavBackStackEntry) -> Boolean,
    /** The history as a picker: it shows what is linked already and hands back the picked one. */
    eventPicker: @Composable (linked: Set<String>, onPick: (String) -> Unit, onBack: () -> Unit) -> Unit,
) {
    composable(TRANSACTIONS_ROUTE) { entry ->
        val model: TransactionListViewModel = viewModel(
            factory = viewModelFactory {
                initializer {
                    TransactionListViewModel(
                        container.finance,
                        container.transactions,
                        createSavedStateHandle(),
                        review = reviewSources(container),
                    )
                }
            },
        )
        TransactionListScreen(
            model = model,
            onBack = { nav.from(entry) { popBackStack() } },
            onOpen = { id -> nav.from(entry) { navigate(transactionRoute(id)) } },
            onNew = { nav.from(entry) { navigate(newTransactionRoute()) } },
            onOpenItem = { eventId -> nav.from(entry) { navigate(ruleCheckRoute(eventId)) } },
        )
    }
    composable(DETAIL_ROUTE) { entry ->
        val id = TransactionId(checkNotNull(entry.arguments?.getString(TRANSACTION_ID)))
        val model: TransactionDetailViewModel = viewModel(
            factory = viewModelFactory {
                initializer {
                    TransactionDetailViewModel(
                        container.finance,
                        container.transactions,
                        container.events,
                        id,
                        reviewSources(container),
                    )
                }
            },
        )
        TransactionDetailScreen(
            model = model,
            onBack = { nav.from(entry) { popBackStack() } },
            onOpenEvent = { event -> nav.from(entry) { onEvent(event) } },
            onEdit = { nav.from(entry) { navigate(editorRoute(id.value)) } },
            onAttach = { nav.from(entry) { navigate("attach-notification/${id.value}") } },
            onOpenRelated = { other -> nav.from(entry) { navigate(transactionRoute(other)) } },
            onRelate = { choice -> nav.from(entry) { navigate("relate-transaction/${id.value}/${choice.name}") } },
            onAddOtherSide = { nav.from(entry) { navigate(editorRoute(id.value) + "&$TO_TRANSFER=true") } },
            onCombine = { nav.from(entry) { navigate(combineRoute(id.value)) } },
        )
    }
    composable(RELATE) { entry ->
        val id = TransactionId(checkNotNull(entry.arguments?.getString(TRANSACTION_ID)))
        val choice = RelationChoice.valueOf(checkNotNull(entry.arguments?.getString(RELATION)))
        val relate: RelateViewModel = viewModel(
            factory = viewModelFactory {
                initializer { RelateViewModel(container.finance, container.transactions, id, choice) }
            },
        )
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
        LeaveEffect(relate) { nav.from(entry) { popBackStack() } }
        TransactionListScreen(
            model = list,
            onBack = { nav.from(entry) { popBackStack() } },
            onOpen = relate::pick,
            linked = setOf(id.value),
            pickTitle = choice.label,
            takenNote = R.string.transaction_relation_this_entry,
        )
        ReplaceRelationDialog(relate)
        MessageDialog(relate.error, relate::clearError)
    }
    mergeGraph(nav, container, keepsDraft)
    composable(ATTACH) { entry ->
        val id = TransactionId(checkNotNull(entry.arguments?.getString(TRANSACTION_ID)))
        val link = linkModel(container, LinkTarget.Entry(id))
        LeaveEffect(link) { nav.from(entry) { popBackStack() } }
        eventPicker(link.marked, link::link) { nav.from(entry) { popBackStack() } }
        MessageDialog(link.error, link::clearError)
    }
    composable(LINK) { entry ->
        val eventId = checkNotNull(entry.arguments?.getString(EVENT_ID))
        val link = linkModel(container, LinkTarget.Event(eventId))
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
        LeaveEffect(link) { nav.from(entry) { popBackStack() } }
        TransactionListScreen(
            model = list,
            onBack = { nav.from(entry) { popBackStack() } },
            onOpen = link::link,
            linked = link.marked,
        )
        MessageDialog(link.error, link::clearError)
    }
    composable(
        EDITOR_ROUTE,
        arguments = listOf(TRANSACTION_ID, EVENT_ID, PROPOSAL).map { navArgument(it) { nullable = true } } +
            navArgument(TO_TRANSFER) {
                type = NavType.BoolType
                defaultValue = false
            },
    ) { entry ->
        val target = entry.arguments?.getString(TRANSACTION_ID)?.let {
            EditorTarget.Existing(TransactionId(it), toTransfer = entry.arguments?.getBoolean(TO_TRANSFER) == true)
        } ?: EditorTarget.New(entry.arguments?.getString(EVENT_ID), entry.arguments?.getString(PROPOSAL))
        val locale = currentLocale()
        val model: TransactionEditorViewModel = viewModel(
            factory = viewModelFactory {
                initializer {
                    TransactionEditorViewModel(
                        container.finance,
                        container.transactions,
                        container.events,
                        createSavedStateHandle(),
                        target,
                        decimalSeparator(locale),
                        proposals = container.proposals,
                    )
                }
            },
        )
        val picked by entry.savedStateHandle.getStateFlow<String?>(PICKED_CURRENCY, null)
            .collectAsStateWithLifecycle()
        LaunchedEffect(picked) {
            picked?.let {
                model.currencyCreated(CurrencyId(it))
                entry.savedStateHandle[PICKED_CURRENCY] = null
            }
        }
        TransactionEditorScreen(
            model = model,
            isNew = target is EditorTarget.New,
            onDone = {
                nav.from(entry) {
                    popBackStack()
                    (model.openInstead ?: model.savedInstead?.value)?.let {
                        // The screen below is that of the deleted entry.
                        if (target is EditorTarget.Existing) popBackStack()
                        navigate(transactionRoute(it))
                    }
                }
            },
            onNewCurrency = { nav.from(entry) { navigate(NEW_CURRENCY_ROUTE) } },
        )
    }
}
