package skobkin.bankrobber.ui.finance.sources

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.settings.AppSettings
import skobkin.bankrobber.settings.SettingsRepository
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.apps.AppEntry
import skobkin.bankrobber.ui.apps.arrangeApps
import skobkin.bankrobber.ui.apps.packageToAdd
import skobkin.bankrobber.ui.finance.FinanceViewModel
import skobkin.bankrobber.ui.finance.LinkedAppCollection
import skobkin.bankrobber.ui.finance.linkedAppCollection

/** The institution, the rows of the picker and what is being collected. */
data class LinkedAppsState(val institution: Institution, val apps: List<AppEntry>, val settings: AppSettings) {
    val linked: Set<String> get() = institution.packages

    /** Null for an app that is not linked: there is nothing to say about its collection. */
    fun collection(packageName: String): LinkedAppCollection? =
        if (packageName in linked) linkedAppCollection(packageName, settings) else null
}

/** Links apps to one institution. The settings are only read: linking never changes what is collected. */
class LinkedAppsViewModel(
    finance: FinanceRepository,
    val institutionId: InstitutionId,
    settings: SettingsRepository,
    private val ownPackage: String,
    loadApps: suspend () -> List<AppEntry>,
) : FinanceViewModel(finance) {
    private val installed = MutableStateFlow<List<AppEntry>?>(null)
    private val initiallyLinked = MutableStateFlow<Set<String>?>(null)
    private val seen = MutableStateFlow(emptySet<String>())
    private var closed = false

    /** A refused change, such as one link too many. */
    var violation: Violation? by mutableStateOf(null)
        private set

    /** Null while loading, and without the institution. */
    val picker = combine(installed, initiallyLinked, seen, state, settings.settings) {
            apps, initial, seen, current, currentSettings ->
        val institution = (current as? FinanceState.Ready)?.catalog?.institutions?.get(institutionId)
        if (apps == null || initial == null || institution == null || currentSettings == null) {
            null
        } else {
            val rows = arrangeApps(apps, initial, seen + institution.packages)
            LinkedAppsState(institution, rows, currentSettings)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        action(R.string.finance_failed_open) {
            // Waits for the institution: it may be unreadable at first.
            initiallyLinked.value = state.filterIsInstance<FinanceState.Ready>()
                .mapNotNull { it.catalog.institutions[institutionId]?.packages }
                .first()
        }
        action(R.string.failed_app_list) {
            // A failed query still has to show the links so that they can be edited.
            try {
                installed.value = loadApps()
            } catch (e: RuntimeException) {
                installed.value = emptyList()
                throw e
            }
        }
    }

    fun setLinked(packageName: String, linked: Boolean) {
        // Keeps a package without metadata listed after it is unlinked.
        seen.update { it + packageName }
        change(
            R.string.linked_apps_failed_save,
            onViolation = { if (it !is Violation.NotFound) violation = it },
        ) {
            if (linked) {
                it.linkPackage(institutionId, packageName)
            } else {
                it.unlinkPackage(institutionId, packageName)
            }
        }
    }

    /** Returns false for a name that cannot be added. */
    fun addPackage(input: String): Boolean {
        val name = packageToAdd(input, ownPackage) ?: return false
        setLinked(name, true)
        return true
    }

    fun clearViolation() {
        violation = null
    }

    /**
     * True once when the institution does not exist (any longer), so that the screen closes. In a
     * read-only catalog it may only be unreadable.
     */
    fun takeGone(ready: FinanceState.Ready): Boolean {
        if (closed || ready.readOnly || institutionId in ready.catalog.institutions) return false
        closed = true
        return true
    }
}
