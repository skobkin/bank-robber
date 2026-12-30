package skobkin.bankrobber.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import skobkin.bankrobber.AppContainer
import skobkin.bankrobber.storage.FinanceStore
import skobkin.bankrobber.ui.about.AboutScreen
import skobkin.bankrobber.ui.about.LicenceScreen
import skobkin.bankrobber.ui.apps.AppSelectionScreen
import skobkin.bankrobber.ui.apps.AppSelectionViewModel
import skobkin.bankrobber.ui.dashboard.DashboardScreen
import skobkin.bankrobber.ui.dashboard.DashboardViewModel
import skobkin.bankrobber.ui.detail.CommentDraftsViewModel
import skobkin.bankrobber.ui.detail.EventDetailScreen
import skobkin.bankrobber.ui.detail.EventDetailViewModel
import skobkin.bankrobber.ui.detail.TransactionActions
import skobkin.bankrobber.ui.export.ExportScreen
import skobkin.bankrobber.ui.export.ExportViewModel
import skobkin.bankrobber.ui.finance.FINANCE_ROUTE
import skobkin.bankrobber.ui.finance.financeGraph
import skobkin.bankrobber.ui.finance.processing.EventProcessing
import skobkin.bankrobber.ui.finance.processing.PROCESSING_ROUTE
import skobkin.bankrobber.ui.finance.rules.editRuleRoute
import skobkin.bankrobber.ui.finance.rules.RULE_EDITOR_ROUTE
import skobkin.bankrobber.ui.finance.rules.ruleCheckGraph
import skobkin.bankrobber.ui.finance.rules.ruleCheckRoute
import skobkin.bankrobber.ui.finance.rules.ruleGraph
import skobkin.bankrobber.ui.finance.rules.rulesRoute
import skobkin.bankrobber.ui.finance.transactions.TRANSACTIONS_ROUTE
import skobkin.bankrobber.ui.finance.transactions.linkTransactionRoute
import skobkin.bankrobber.ui.finance.transactions.newTransactionRoute
import skobkin.bankrobber.ui.finance.transactions.transactionGraph
import skobkin.bankrobber.ui.finance.transactions.transactionRoute
import skobkin.bankrobber.ui.history.HistoryScreen
import skobkin.bankrobber.ui.history.HistoryViewModel

private object Route {
    const val DASHBOARD = "dashboard"
    const val APPS = "apps"
    const val HISTORY = "history"
    const val EVENT = "event/{id}"
    const val EXPORT = "export?filtered={filtered}"
    const val ABOUT = "about"
    const val LICENCE = "licence/{key}"

    fun event(id: String) = "event/$id"
    fun licence(key: String) = "licence/$key"
    fun export(filtered: Boolean) = "export?filtered=$filtered"
}

/** Set on a notification screen opened while another screen of the same notification was below it. */
private const val OVER_ANOTHER = "overAnother"

@Composable
fun AppNavigation(container: AppContainer) {
    val nav = rememberNavController()
    val context = LocalContext.current.applicationContext
    // Activity scoped, so all screens share one decrypted history and one filter.
    val history: HistoryViewModel = viewModel(
        factory = viewModelFactory { initializer { HistoryViewModel(container, createSavedStateHandle()) } },
    )
    val drafts: CommentDraftsViewModel = viewModel(
        factory = viewModelFactory {
            initializer { CommentDraftsViewModel(container.events, createSavedStateHandle()) }
        },
    )

    NavHost(nav, startDestination = Route.DASHBOARD) {
        composable(Route.DASHBOARD) { entry ->
            val model: DashboardViewModel = viewModel(
                factory = viewModelFactory { initializer { DashboardViewModel(container, FinanceStore.databaseFile(context)) } },
            )
            DashboardScreen(
                model = model,
                onApps = { nav.from(entry) { navigate(Route.APPS) } },
                onHistory = { nav.from(entry) { navigate(Route.HISTORY) } },
                onExport = { nav.from(entry) { navigate(Route.export(false)) } },
                onFinance = { nav.from(entry) { navigate(FINANCE_ROUTE) } },
                onTransactions = { nav.from(entry) { navigate(TRANSACTIONS_ROUTE) } },
                onRules = { nav.from(entry) { navigate(rulesRoute()) } },
                onProcessing = { nav.from(entry) { navigate(PROCESSING_ROUTE) } },
                onAbout = { nav.from(entry) { navigate(Route.ABOUT) } },
            )
        }
        composable(Route.APPS) { entry ->
            val model: AppSelectionViewModel = viewModel(
                factory = viewModelFactory {
                    initializer { AppSelectionViewModel(container.settings, context.packageManager, context.packageName) }
                },
            )
            AppSelectionScreen(model, onBack = { nav.from(entry) { popBackStack() } })
        }
        composable(Route.HISTORY) { entry ->
            HistoryScreen(
                model = history,
                onBack = { nav.from(entry) { popBackStack() } },
                onOpen = { id -> nav.from(entry) { openEvent(id) } },
                onExport = { nav.from(entry) { navigate(Route.export(true)) } },
            )
        }
        // Declared, because an entry is only looked for by the values of declared arguments: see openEvent.
        composable(Route.EVENT, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
            val id = requireNotNull(entry.arguments?.getString("id"))
            val model: EventDetailViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        EventDetailViewModel(
                            id,
                            container.events,
                            container.finance,
                            container.transactions,
                            onDeleted = { drafts.edit(id, null) },
                        )
                    }
                },
            )
            val actions = TransactionActions(
                open = { nav.from(entry) { navigate(transactionRoute(it)) } },
                create = { shown ->
                    nav.from(entry) {
                        container.proposals.show(id, shown)
                        navigate(newTransactionRoute(id))
                    }
                },
                link = { nav.from(entry) { navigate(linkTransactionRoute(id)) } },
                check = { nav.from(entry) { navigate(ruleCheckRoute(id)) } },
            )
            EventDetailScreen(
                model,
                drafts,
                history,
                actions,
                processing = {
                    EventProcessing(id, container) { nav.from(entry) { navigate(editRuleRoute(it)) } }
                },
                overAnother = entry.savedStateHandle.get<Boolean>(OVER_ANOTHER) == true,
                onBack = { nav.from(entry) { popBackStack() } },
            )
        }
        composable(
            Route.EXPORT,
            arguments = listOf(navArgument("filtered") { type = NavType.BoolType; defaultValue = false }),
        ) { entry ->
            val filtered = entry.arguments?.getBoolean("filtered") == true
            val model: ExportViewModel = viewModel(
                factory = viewModelFactory {
                    initializer { ExportViewModel(context.contentResolver, filtered, createSavedStateHandle()) }
                },
            )
            ExportScreen(
                model = model,
                history = history,
                onBack = { nav.from(entry) { popBackStack() } },
                onOpen = { id -> nav.from(entry) { openEvent(id) } },
            )
        }
        composable(Route.ABOUT) { entry ->
            AboutScreen(
                onBack = { nav.from(entry) { popBackStack() } },
                onLicence = { nav.from(entry) { navigate(Route.licence(it.key)) } },
            )
        }
        composable(Route.LICENCE) { entry ->
            LicenceScreen(entry.arguments?.getString("key"), onBack = { nav.from(entry) { popBackStack() } })
        }
        financeGraph(nav, container, context)
        ruleGraph(nav, container) { nav.openEvent(it) }
        ruleCheckGraph(nav, container)
        transactionGraph(
            nav,
            container,
            onEvent = { nav.openEvent(it) },
            // Not a screen over another one of the notification: the lower one keeps the draft.
            keepsDraft = { entry ->
                // Whether something was typed into a rule only its screen knows.
                entry.destination.route == RULE_EDITOR_ROUTE ||
                    entry.destination.route == Route.EVENT &&
                    entry.savedStateHandle.get<Boolean>(OVER_ANOTHER) != true &&
                    drafts.isUnsaved(requireNotNull(entry.arguments?.getString("id")))
            },
            eventPicker = { linked, onPick, onBack ->
                HistoryScreen(history, onBack = onBack, onOpen = onPick, onExport = {}, linked = linked)
            },
        )
    }
}

private fun NavController.openEvent(id: String) {
    // Throws if no screen of this notification is on the stack.
    val overAnother = runCatching { getBackStackEntry(Route.event(id)) }.isSuccess
    navigate(Route.event(id))
    if (overAnother) checkNotNull(currentBackStackEntry).savedStateHandle[OVER_ANOTHER] = true
}

// Ignores taps that arrive while the screen is already animating away (double taps).
internal fun NavController.from(entry: NavBackStackEntry, action: NavController.() -> Unit) {
    if (currentBackStackEntry?.id == entry.id) action()
}
