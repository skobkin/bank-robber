package skobkin.bankrobber.ui.finance.sources

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.Limits
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.settings.AppSettings
import skobkin.bankrobber.settings.SettingsRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.apps.AppEntry
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.LinkedAppCollection
import skobkin.bankrobber.ui.finance.MainDispatcherRule

private const val OWN = "com.example.robber"
private const val BANK = "com.example.bank"
private const val WALLET = "com.example.wallet"
private const val MISSING = "com.example.missing"

class LinkedAppsViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private class Settings(initial: AppSettings) : SettingsRepository {
        override val settings = MutableStateFlow<AppSettings?>(initial)
        var updates = 0

        override suspend fun update(transform: (AppSettings) -> AppSettings): Boolean {
            updates++
            settings.value = transform(checkNotNull(settings.value))
            return true
        }
    }

    private val bank = InstitutionId.random()
    private val catalog = FinanceCatalog().addInstitution(bank, "Example Bank", null)
    private val installed = listOf(AppEntry(BANK, "Example Bank"), AppEntry(WALLET, "Example Wallet"))
    private val repository = FakeFinanceRepository(catalog)
    private val before = AppSettings(collectionEnabled = true, selectedPackages = setOf(WALLET))
    private val settings = Settings(before)

    private fun model(apps: suspend () -> List<AppEntry> = { installed }) =
        LinkedAppsViewModel(repository, bank, settings, OWN, apps)

    private val linked get() = repository.catalog.institutions.getValue(bank).packages
    private val LinkedAppsViewModel.listed get() = checkNotNull(picker.value).apps.map { it.packageName }

    @Test
    fun namesTheInstitution() {
        assertEquals("Example Bank", model().picker.value?.institution?.name)
    }

    @Test
    fun linksAndUnlinksAtOnceWithoutTouchingTheSettings() {
        val model = model()
        model.setLinked(BANK, true)
        assertEquals(setOf(BANK), linked)
        assertEquals(setOf(BANK), model.picker.value?.linked)
        assertTrue(model.addPackage(" $MISSING "))
        model.setLinked(WALLET, true)
        model.setLinked(BANK, false)
        assertEquals(setOf(MISSING, WALLET), linked)
        assertEquals(0, settings.updates)
        assertEquals(before, settings.settings.value)
    }

    @Test
    fun packageAddedByHandStaysListed() {
        val model = model()
        assertTrue(model.addPackage(MISSING))
        assertEquals(MISSING, model.listed.first())
        model.setLinked(MISSING, false)
        assertEquals(emptySet<String>(), linked)
        assertTrue(MISSING in model.listed)
    }

    @Test
    fun linkedPackageThatIsNotInstalledIsListed() {
        repository.replace(catalog.linkPackage(bank, MISSING))
        repository.stored = repository.state.value
        assertEquals(listOf(MISSING, BANK, WALLET), model().listed)
    }

    @Test
    fun invalidAndOwnPackageNamesAreRefused() {
        val model = model()
        for (input in listOf("", "bank", "com.example bank", OWN, "a." + "b".repeat(300))) {
            assertFalse(input, model.addPackage(input))
        }
        assertEquals(0, repository.updates)
    }

    @Test
    fun packageLimitIsReported() {
        var full = catalog
        repeat(Limits.PACKAGES) { full = full.linkPackage(bank, "com.example.app$it") }
        repository.replace(full)
        repository.stored = repository.state.value
        val model = model()
        model.setLinked(BANK, true)
        assertEquals(Violation.TooManyPackages(Limits.PACKAGES), model.violation)
        assertEquals(Limits.PACKAGES, linked.size)
        model.clearViolation()
        assertNull(model.violation)
    }

    @Test
    fun linkedAppsCarryTheirCollectionState() {
        val model = model()
        model.setLinked(BANK, true)
        model.setLinked(WALLET, true)
        fun note(packageName: String) = checkNotNull(model.picker.value).collection(packageName)
        assertEquals(LinkedAppCollection.NOT_SELECTED, note(BANK))
        assertEquals(LinkedAppCollection.COLLECTED, note(WALLET))
        settings.settings.value = before.copy(collectionEnabled = false)
        assertEquals(LinkedAppCollection.COLLECTION_OFF, note(WALLET))
        assertEquals(LinkedAppCollection.NOT_SELECTED, note(BANK))
        model.setLinked(BANK, false)
        assertNull(note(BANK))
    }

    @Test
    fun failedAppListStillShowsTheLinks() {
        repository.replace(catalog.linkPackage(bank, BANK))
        repository.stored = repository.state.value
        val model = model { throw IllegalStateException() }
        assertEquals(R.string.failed_app_list, model.error)
        assertEquals(listOf(BANK), model.listed)
    }

    @Test
    fun failedSaveIsReportedAndCanBeRepeated() {
        val model = model()
        repository.updateFailure = IllegalStateException()
        model.setLinked(BANK, true)
        assertEquals(R.string.linked_apps_failed_save, model.error)
        assertEquals(emptySet<String>(), linked)
        repository.updateFailure = null
        model.setLinked(BANK, true)
        assertEquals(setOf(BANK), linked)
    }

    @Test
    fun institutionThatDisappearsClosesTheScreenOnce() {
        val model = model()
        assertFalse(model.takeGone(FinanceState.Ready(catalog)))
        val without = catalog.deleteInstitution(bank)
        repository.replace(without)
        model.setLinked(BANK, true)
        assertNull(model.violation)
        assertNull(model.error)
        assertTrue(model.takeGone(FinanceState.Ready(without)))
        assertFalse(model.takeGone(FinanceState.Ready(without)))
    }

    @Test
    fun missingInstitutionOfAReadOnlyCatalogKeepsTheScreenOpen() {
        val without = catalog.deleteInstitution(bank)
        repository.stored = FinanceState.Ready(without, unreadable = 1)
        val model = model()
        assertFalse(model.takeGone(repository.stored as FinanceState.Ready))
        assertNull(model.picker.value)
        // Readable again: the rows are ordered by what is linked then.
        repository.replace(catalog.linkPackage(bank, WALLET))
        assertEquals(listOf(WALLET, BANK), model.listed)
        assertFalse(model.takeGone(repository.state.value as FinanceState.Ready))
    }

    @Test
    fun tapsWhileAChangeRunsAreIgnored() {
        val model = model()
        val gate = CompletableDeferred<Unit>()
        repository.gate = gate
        model.setLinked(BANK, true)
        model.setLinked(WALLET, true)
        model.addPackage(MISSING)
        gate.complete(Unit)
        assertEquals(1, repository.updates)
        assertEquals(setOf(BANK), linked)
        assertEquals(setOf(BANK), model.picker.value?.linked)
    }

    @Test
    fun readOnlyCatalogIsNotChanged() {
        repository.stored = FinanceState.Ready(catalog, unreadable = 1)
        val model = model()
        assertFalse(model.canChange(model.state.value as FinanceState.Ready))
        model.setLinked(BANK, true)
        assertEquals(R.string.finance_failed_read_only, model.error)
        assertEquals(emptySet<String>(), linked)
    }
}
