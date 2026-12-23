package skobkin.bankrobber.settings

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
data class AppSettings(
    val collectionEnabled: Boolean = false,
    val selectedPackages: Set<String> = emptySet(),
) {
    /** The allowlist decision. Must pass before any notification content is looked at. */
    fun accepts(packageName: String): Boolean = collectionEnabled && packageName in selectedPackages
}

interface SettingsRepository {
    /** Null until the first load from disk finishes. */
    val settings: StateFlow<AppSettings?>

    /**
     * Applies and durably saves a change. If saving fails, the previous settings stay in effect, the
     * problem is reported to the issue log and false is returned.
     */
    suspend fun update(transform: (AppSettings) -> AppSettings): Boolean
}
