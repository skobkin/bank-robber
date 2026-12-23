package skobkin.bankrobber.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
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
import java.io.IOException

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

    private suspend fun loaded(): AppSettings = mutableSettings.value ?: read().also { mutableSettings.value = it }

    private suspend fun read(): AppSettings = try {
        readWithRetries()
    } catch (e: CancellationException) {
        throw e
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

    /** What is read here applies until the process ends, so a passing error must not decide it. */
    private suspend fun readWithRetries(): AppSettings {
        var attempt = 1
        while (true) {
            try {
                if (!file.exists()) return AppSettings()
                return LosslessJson.decode(AppSettings.serializer(), file.readText())
            } catch (e: IOException) {
                if (attempt == ATTEMPTS) throw e
                delay(RETRY_BACKOFF_MILLIS * attempt++)
            }
        }
    }

    private companion object {
        const val ATTEMPTS = 3
        const val RETRY_BACKOFF_MILLIS = 100L
    }
}
