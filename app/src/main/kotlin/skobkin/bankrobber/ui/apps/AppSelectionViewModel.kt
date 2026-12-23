package skobkin.bankrobber.ui.apps

import android.content.pm.PackageManager
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import skobkin.bankrobber.R
import skobkin.bankrobber.settings.SettingsRepository
import skobkin.bankrobber.ui.ActionViewModel

data class AppSelectionState(val apps: List<AppEntry>, val selected: Set<String>)

class AppSelectionViewModel(
    private val settings: SettingsRepository,
    private val packageManager: PackageManager,
    private val ownPackage: String,
) : ActionViewModel() {
    private val installed = MutableStateFlow<List<AppEntry>?>(null)
    private val initiallySelected = MutableStateFlow<Set<String>?>(null)
    private val seen = MutableStateFlow(emptySet<String>())
    private val icons = LruCache<String, ImageBitmap>(200)

    /** Null while loading. */
    val state = combine(installed, initiallySelected, seen, settings.settings) { apps, initial, seen, current ->
        if (apps == null || initial == null || current == null) {
            null
        } else {
            AppSelectionState(arrangeApps(apps, initial, seen + current.selectedPackages), current.selectedPackages)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        action(R.string.failed_app_list) {
            initiallySelected.value = settings.settings.filterNotNull().first().selectedPackages
        }
        action(R.string.failed_app_list) {
            // A failed query still has to show the selection so that it can be edited.
            try {
                installed.value = withContext(Dispatchers.IO) { queryLaunchableApps(packageManager, ownPackage) }
            } catch (e: RuntimeException) {
                installed.value = emptyList()
                throw e
            }
        }
    }

    fun setSelected(packageName: String, selected: Boolean) {
        seen.update { it + packageName }
        action(R.string.failed_selection) {
            val saved = settings.update {
                val packages = if (selected) it.selectedPackages + packageName else it.selectedPackages - packageName
                it.copy(selectedPackages = packages)
            }
            check(saved)
        }
    }

    /** Returns false for a name that cannot be added. */
    fun addPackage(input: String): Boolean {
        val name = input.trim()
        if (!isValidPackageName(name) || name == ownPackage) return false
        setSelected(name, true)
        return true
    }

    fun cachedIcon(packageName: String): ImageBitmap? = icons.get(packageName)

    suspend fun loadIcon(packageName: String, sizePx: Int): ImageBitmap? =
        icons.get(packageName) ?: withContext(Dispatchers.IO) {
            try {
                packageManager.getApplicationIcon(packageName).toBitmap(sizePx, sizePx).asImageBitmap()
                    .also { icons.put(packageName, it) }
            } catch (_: PackageManager.NameNotFoundException) {
                null
            } catch (_: RuntimeException) {
                null
            }
        }
}
