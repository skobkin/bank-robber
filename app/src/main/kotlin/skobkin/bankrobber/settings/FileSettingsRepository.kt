package skobkin.bankrobber.settings

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import skobkin.bankrobber.diagnostics.IssueKind
import skobkin.bankrobber.diagnostics.IssueLog
import skobkin.bankrobber.model.LosslessJson
import skobkin.bankrobber.storage.writeAtomically
import java.io.File

class FileSettingsRepository(
    private val file: File,
    private val issues: IssueLog,
    scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : SettingsRepository {
    private val mutex = Mutex()
    private val mutableSettings = MutableStateFlow<AppSettings?>(null)
    override val settings: StateFlow<AppSettings?> = mutableSettings.asStateFlow()

    init {
        scope.launch(io) { mutex.withLock { loaded() } }
    }

    override suspend fun update(transform: (AppSettings) -> AppSettings): Boolean =
        withContext(NonCancellable + io) {
            mutex.withLock {
                val old = loaded()
                val new = transform(old)
                if (new == old) return@withLock true
                try {
                    writeAtomically(file, LosslessJson.encode(AppSettings.serializer(), new))
                    mutableSettings.value = new
                    true
                } catch (e: Exception) {
                    issues.report(IssueKind.SETTINGS_NOT_SAVED, e)
                    false
                }
            }
        }

    private fun loaded(): AppSettings = mutableSettings.value ?: read().also { mutableSettings.value = it }

    private fun read(): AppSettings = try {
        if (file.exists()) {
            LosslessJson.decode(AppSettings.serializer(), file.readText())
        } else {
            AppSettings()
        }
    } catch (e: Exception) {
        issues.report(IssueKind.SETTINGS_UNREADABLE, e)
        // The next update overwrites the file, so keep what was there.
        try {
            file.copyTo(File(file.path + ".corrupt"), overwrite = true)
        } catch (copyFailure: Exception) {
            // Already reported; there is nothing more to do.
        }
        AppSettings()
    }
}
