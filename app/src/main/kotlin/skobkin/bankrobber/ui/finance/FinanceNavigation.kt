package skobkin.bankrobber.ui.finance

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.apps.InstalledApps
import skobkin.bankrobber.ui.finance.currencies.CurrencyFormScreen
import skobkin.bankrobber.ui.finance.currencies.CurrencyFormViewModel
import skobkin.bankrobber.ui.finance.currencies.CurrencyListScreen
import skobkin.bankrobber.ui.finance.currencies.CurrencyListViewModel
import skobkin.bankrobber.ui.finance.currencies.CurrencyPickerDialog
import skobkin.bankrobber.ui.finance.institutions.AccountFormScreen
import skobkin.bankrobber.ui.finance.institutions.AccountFormViewModel
import skobkin.bankrobber.ui.finance.institutions.AccountTarget
import skobkin.bankrobber.ui.finance.institutions.CardFormScreen
import skobkin.bankrobber.ui.finance.institutions.CardFormViewModel
import skobkin.bankrobber.ui.finance.institutions.CardTarget
import skobkin.bankrobber.ui.finance.institutions.InstitutionDetailScreen
import skobkin.bankrobber.ui.finance.institutions.InstitutionDetailViewModel
import skobkin.bankrobber.ui.finance.institutions.InstitutionFormScreen
import skobkin.bankrobber.ui.finance.institutions.InstitutionFormViewModel
import skobkin.bankrobber.ui.finance.institutions.InstitutionListScreen
import skobkin.bankrobber.ui.finance.institutions.InstitutionListViewModel
import skobkin.bankrobber.ui.finance.processing.PROCESSING_ROUTE
import skobkin.bankrobber.ui.finance.processing.processingGraph
import skobkin.bankrobber.ui.finance.rules.newRuleRoute
import skobkin.bankrobber.ui.finance.rules.rulesRoute
import skobkin.bankrobber.ui.finance.sources.LinkedAppsScreen
import skobkin.bankrobber.ui.finance.sources.LinkedAppsViewModel
import skobkin.bankrobber.ui.finance.transactions.EDITOR_ROUTE
import skobkin.bankrobber.ui.from

/** Where the finance screens start. */
const val FINANCE_ROUTE = "finance"

// Route arguments share the saved state of a screen's view model with its drafts, hence the prefix.
private const val INSTITUTION_ID = "routeInstitution"
private const val ACCOUNT_ID = "routeAccount"
private const val CARD_ID = "routeCard"
private const val CURRENCY_ID = "routeCurrency"

private const val INSTITUTION = "finance/institution/{$INSTITUTION_ID}"
private const val INSTITUTION_FORM = "finance/institution-form?$INSTITUTION_ID={$INSTITUTION_ID}"
private const val ACCOUNT_FORM = "finance/account-form?$INSTITUTION_ID={$INSTITUTION_ID}&$ACCOUNT_ID={$ACCOUNT_ID}"
private const val CARD_FORM = "finance/card-form?$INSTITUTION_ID={$INSTITUTION_ID}&$CARD_ID={$CARD_ID}"
private const val APPS = "finance/institution/{$INSTITUTION_ID}/apps"
private const val CURRENCIES = "finance/currencies"
private const val CURRENCY_FORM = "finance/currency-form?$CURRENCY_ID={$CURRENCY_ID}"

internal const val NEW_CURRENCY_ROUTE = "finance/currency-form"

/** A currency made from the account form or the transaction editor, on its way back there. */
internal const val PICKED_CURRENCY = "pickedCurrency"

private fun institutionRoute(id: InstitutionId) = "finance/institution/${id.value}"
private fun institutionFormRoute(id: InstitutionId) = "finance/institution-form?$INSTITUTION_ID=${id.value}"
internal fun appsRoute(id: InstitutionId) = "finance/institution/${id.value}/apps"

/** The institution list and everything reached from it. */
fun NavGraphBuilder.financeGraph(nav: NavController, container: AppContainer, context: Context) {
    composable(FINANCE_ROUTE) { entry ->
        val model = model { InstitutionListViewModel(container.finance, it) }
        InstitutionListScreen(
            model = model,
            onBack = { nav.back(entry) },
            onOpen = { nav.from(entry) { navigate(institutionRoute(it)) } },
            onAdd = { nav.from(entry) { navigate("finance/institution-form") } },
            onCurrencies = { nav.from(entry) { navigate(CURRENCIES) } },
        )
    }
    composable(INSTITUTION) { entry ->
        val id = InstitutionId(checkNotNull(entry.argument(INSTITUTION_ID)))
        val model = model { InstitutionDetailViewModel(container.finance, container.settings, it, id) }
        val rules by container.rules.state.collectAsStateWithLifecycle()
        val processing by container.processing.state.collectAsStateWithLifecycle()
        LaunchedEffect(Unit) { container.processing.open() }
        InstitutionDetailScreen(
            model = model,
            onBack = { nav.back(entry) },
            onEdit = { nav.from(entry) { navigate(institutionFormRoute(id)) } },
            onAddAccount = { nav.from(entry) { navigate("finance/account-form?$INSTITUTION_ID=${id.value}") } },
            onOpenAccount = { nav.from(entry) { navigate("finance/account-form?$ACCOUNT_ID=${it.value}") } },
            onAddCard = { nav.from(entry) { navigate("finance/card-form?$INSTITUTION_ID=${id.value}") } },
            onOpenCard = { nav.from(entry) { navigate("finance/card-form?$CARD_ID=${it.value}") } },
            onApps = { nav.from(entry) { navigate(appsRoute(id)) } },
            onRules = { nav.from(entry) { navigate(rulesRoute(id)) } },
            onNewRule = { nav.from(entry) { navigate(newRuleRoute(id)) } },
            rules = rules,
            processing = processing,
            onProcessing = { nav.from(entry) { navigate(PROCESSING_ROUTE) } },
        )
    }
    composable(INSTITUTION_FORM, arguments = optional(INSTITUTION_ID)) { entry ->
        val existing = entry.argument(INSTITUTION_ID)?.let(::InstitutionId)
        val model = model { InstitutionFormViewModel(container.finance, it, existing) }
        InstitutionFormScreen(
            model = model,
            onBack = { nav.back(entry) },
            onSaved = { id ->
                nav.from(entry) {
                    // A new institution is shown in place of its form.
                    popBackStack()
                    if (existing == null) navigate(institutionRoute(id))
                }
            },
        )
    }
    composable(ACCOUNT_FORM, arguments = optional(INSTITUTION_ID, ACCOUNT_ID)) { entry ->
        val target = entry.argument(ACCOUNT_ID)?.let { AccountTarget.Existing(AccountId(it)) }
            ?: AccountTarget.New(InstitutionId(checkNotNull(entry.argument(INSTITUTION_ID))))
        val model = model { AccountFormViewModel(container.finance, it, target) }
        val picked by entry.savedStateHandle.getStateFlow<String?>(PICKED_CURRENCY, null)
            .collectAsStateWithLifecycle()
        LaunchedEffect(picked) {
            picked?.let {
                model.pickCurrency(CurrencyChoice.Stored(CurrencyId(it)))
                entry.savedStateHandle[PICKED_CURRENCY] = null
            }
        }
        val rules by container.rules.state.collectAsStateWithLifecycle()
        AccountFormScreen(
            model = model,
            onBack = { nav.back(entry) },
            onNewCurrency = { nav.from(entry) { navigate("finance/currency-form") } },
            onDone = { nav.back(entry) },
            rules = rules,
            currencyPicker = { selected, onPick, onNewCurrency, onDismiss ->
                val state by model.state.collectAsStateWithLifecycle()
                (state as? FinanceState.Ready)?.let {
                    CurrencyPickerDialog(it.catalog, selected, onPick, onNewCurrency, onDismiss)
                }
            },
        )
    }
    composable(CARD_FORM, arguments = optional(INSTITUTION_ID, CARD_ID)) { entry ->
        val target = entry.argument(CARD_ID)?.let { CardTarget.Existing(CardId(it)) }
            ?: CardTarget.New(InstitutionId(checkNotNull(entry.argument(INSTITUTION_ID))))
        val model = model { CardFormViewModel(container.finance, it, target) }
        val rules by container.rules.state.collectAsStateWithLifecycle()
        CardFormScreen(model, onBack = { nav.back(entry) }, onDone = { nav.back(entry) }, rules = rules)
    }
    composable(APPS) { entry ->
        val id = InstitutionId(checkNotNull(entry.argument(INSTITUTION_ID)))
        val model = model {
            LinkedAppsViewModel(
                container.finance,
                id,
                container.settings,
                context.packageName,
                InstalledApps(context.packageManager, context.packageName)::load,
            )
        }
        LinkedAppsScreen(model, onBack = { nav.back(entry) })
    }
    composable(CURRENCIES) { entry ->
        val model = model { CurrencyListViewModel(container.finance) }
        val rules by container.rules.state.collectAsStateWithLifecycle()
        CurrencyListScreen(
            model = model,
            onBack = { nav.back(entry) },
            onOpen = { nav.from(entry) { navigate("finance/currency-form?$CURRENCY_ID=${it.value}") } },
            onAdd = { nav.from(entry) { navigate("finance/currency-form") } },
            rules = rules,
        )
    }
    composable(CURRENCY_FORM, arguments = optional(CURRENCY_ID)) { entry ->
        val existing = entry.argument(CURRENCY_ID)?.let(::CurrencyId)
        val model = model { CurrencyFormViewModel(container.finance, existing, it) }
        CurrencyFormScreen(
            model = model,
            onBack = { nav.back(entry) },
            onSaved = { id ->
                nav.from(entry) {
                    val previous = previousBackStackEntry
                    val route = previous?.destination?.route
                    if (previous != null && (route == ACCOUNT_FORM || route == EDITOR_ROUTE)) {
                        previous.savedStateHandle[PICKED_CURRENCY] = id.value
                    }
                    popBackStack()
                }
            },
        )
    }
    processingGraph(nav, container)
}

private fun NavController.back(entry: NavBackStackEntry) = from(entry) { popBackStack() }

private fun NavBackStackEntry.argument(name: String): String? = arguments?.getString(name)

private fun optional(vararg names: String) = names.map { name -> navArgument(name) { nullable = true } }

@Composable
private inline fun <reified T : ViewModel> model(crossinline create: (SavedStateHandle) -> T): T =
    viewModel(factory = viewModelFactory { initializer { create(createSavedStateHandle()) } })
