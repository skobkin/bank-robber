package skobkin.bankrobber.ui.finance

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyDetails
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.settings.AppSettings
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.SqliteFinanceRepository
import skobkin.bankrobber.ui.apps.queryLaunchableApps

@RunWith(AndroidJUnit4::class)
class FinanceSetupTest : FinanceUiTest() {
    @Test
    fun basicSetupNeedsNoOptionalEntities() {
        val other = queryLaunchableApps(app.packageManager, app.packageName).first { it.packageName == SETTINGS_APP }

        openFinance()
        tap("Add institution")
        type("Name", "Example Bank")
        tap("Save")
        awaitText("Accounts")

        tap("Add account")
        type("Name", "Everyday")
        tap("Choose currency")
        type("Search currency", "EUR")
        tap(hasText("EUR") and isSelectable())
        awaitText("Currency: EUR \u00b7 Euro")
        tap("Save")
        awaitText("Accounts")
        awaitText("Everyday")

        tap("Choose apps")
        type("Search by name or package", SETTINGS_APP)
        val row = hasText(SETTINGS_APP) and isToggleable()
        tap(row)
        await(row and isOn())
        tapIcon("Back")

        awaitText("Accounts")
        awaitText("Everyday")
        awaitText("EUR")
        awaitText(checkNotNull(other.label))
        awaitText("Not selected for collection, so its notifications are not recorded.")

        val institution = catalog.institutions.values.single()
        assertEquals("Example Bank", institution.name)
        assertEquals(setOf(SETTINGS_APP), institution.packages)
        val account = catalog.accounts.values.single()
        assertEquals("Everyday", account.name)
        assertEquals(emptyList<String>(), account.aliases)
        assertEquals("EUR", catalog.currencies.values.single().code)
        assertEquals(0, catalog.cards.size)
        assertEquals(AppSettings(), container.settings.settings.value)
    }

    @Test
    fun appThatIsNotInstalledIsLinkedByItsPackageNameAndStaysListed() {
        val institution = InstitutionId.random()
        seed { it.addInstitution(institution, "Example Bank", null) }
        val row = hasText(MISSING_APP) and isToggleable()

        openInstitution("Example Bank")
        tap("Choose apps")
        tapIcon("Add package name")
        type("Package name", MISSING_APP)
        tapInDialog("Add")
        await(row and isOn())
        assertEquals(setOf(MISSING_APP), catalog.institutions.getValue(institution).packages)
        tapIcon("Back")
        awaitText(MISSING_APP)

        tap("Choose apps")
        await(row and isOn())
        tap(row)
        await(row and isOff())
        assertEquals(emptySet<String>(), catalog.institutions.getValue(institution).packages)
    }

    @Test
    fun catalogSurvivesRecreationAndRereading() {
        val institution = InstitutionId.random()
        val account = AccountId.random()
        seed {
            it.addInstitution(institution, "Example Bank", "Synthetic notes")
                .linkPackage(institution, "com.example.bank")
                .account(account, institution, "Everyday", "EUR")
                .addCustomCurrency(CurrencyId.random(), CurrencyDetails("TST", "Test coin", "T", 8))
                .addCard(
                    CardId.random(),
                    institution,
                    CardDetails("Travel", "0042", setOf(account), listOf("*0042"), "Card notes"),
                )
        }
        val saved = catalog
        openInstitution("Example Bank")

        rule.activityRule.scenario.recreate()

        awaitText("Synthetic notes")
        awaitText("Everyday")
        awaitText("ends in 0042")
        awaitText("com.example.bank")
        runBlocking {
            val other = SqliteFinanceRepository(app)
            try {
                other.open()
                val read = other.state.value as FinanceState.Ready
                assertEquals(0, read.unreadable)
                assertEquals(saved, read.catalog)
            } finally {
                other.close()
            }
        }
    }

    private companion object {
        const val SETTINGS_APP = "com.android.settings"
        const val MISSING_APP = "com.example.bank.missing"
    }
}
