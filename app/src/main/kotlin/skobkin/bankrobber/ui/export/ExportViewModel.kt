package skobkin.bankrobber.ui.export

import android.content.ContentResolver
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import skobkin.bankrobber.export.JsonlExporter
import skobkin.bankrobber.model.EventFilter
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.storage.HistorySnapshot

private const val SCOPE = "scope"
private const val APPS = "apps"
private const val CUTOFF = "cutoff"
private const val EXCLUDED = "excluded"
private const val CONFIRMED_DIGEST = "confirmedDigest"

sealed interface ExportResult {
    data object Writing : ExportResult
    data class Done(val count: Int, val incomplete: Boolean = false) : ExportResult
    data object Failed : ExportResult
    data object NoPicker : ExportResult

    /** The confirmed list was lost with the process and could not be safely rebuilt. */
    data object ReviewLost : ExportResult
}

/** The list as the user reviewed it, fixed when they asked to export it. */
class PendingExport(
    val records: List<StoredEvent>,
    /** Taken from a load that a database error had stopped, so records are missing. */
    val incomplete: Boolean,
    val unreadableCount: Int,
)

/** Review choices are saved state (ids only) so that exclusions survive process recreation. */
class ExportViewModel(
    private val resolver: ContentResolver,
    startFiltered: Boolean,
    private val saved: SavedStateHandle,
) : ViewModel() {
    var scope by mutableStateOf(
        saved.get<String>(SCOPE)?.let(ExportScope::valueOf)
            ?: if (startFiltered) ExportScope.FILTER else ExportScope.ALL,
    )
        private set
    var apps by mutableStateOf(saved.get<Array<String>>(APPS).orEmpty().toSet())
        private set
    var cutoffSeq by mutableStateOf(saved.get<Long>(CUTOFF))
        private set
    var excludedIds by mutableStateOf(saved.get<Array<String>>(EXCLUDED).orEmpty().toSet())
        private set
    var result by mutableStateOf<ExportResult?>(null)
        private set

    /** Shown in the warning dialog. In memory only, like [confirmed]: it holds decrypted content. */
    var pending by mutableStateOf<PendingExport?>(null)
        private set

    /** Confirmed in the dialog, waiting for a destination. */
    private var confirmed: PendingExport? = null

    fun chooseScope(value: ExportScope) {
        scope = value
        saved[SCOPE] = value.name
        clearResult()
    }

    fun chooseApp(packageName: String, chosen: Boolean) {
        apps = if (chosen) apps + packageName else apps - packageName
        saved[APPS] = apps.toTypedArray()
        clearResult()
    }

    fun include(id: String, include: Boolean) {
        excludedIds = if (include) excludedIds - id else excludedIds + id
        saved[EXCLUDED] = excludedIds.toTypedArray()
        clearResult()
    }

    fun reviewUpTo(seq: Long) {
        cutoffSeq = seq
        saved[CUTOFF] = seq
        clearResult()
    }

    fun review(historyFilter: EventFilter): ExportReview? =
        cutoffSeq?.let { ExportReview(scope, apps, historyFilter, it, excludedIds) }

    /** What an export taken from [snapshot] now would write; empty while none may be taken. */
    fun exportable(snapshot: HistorySnapshot, historyFilter: EventFilter): List<StoredEvent> {
        if (snapshot.loading && !snapshot.stopped) return emptyList()
        return review(historyFilter)?.included(snapshot.events).orEmpty()
    }

    fun freeze(snapshot: HistorySnapshot, historyFilter: EventFilter) {
        val records = exportable(snapshot, historyFilter)
        pending = if (records.isEmpty()) {
            null
        } else {
            PendingExport(records, snapshot.stopped, snapshot.unreadableCount)
        }
        result = null
    }

    fun discard() {
        pending = null
    }

    fun confirm() {
        confirmed = pending
        pending = null
        // Recognises the reviewed set should it have to be rebuilt in a new process.
        saved[CONFIRMED_DIGEST] = confirmed?.let { digest(it.records) }
    }

    /** No destination could be asked for. */
    fun pickerUnavailable() {
        confirmed = null
        saved.remove<String>(CONFIRMED_DIGEST)
        result = ExportResult.NoPicker
    }

    private fun clearResult() {
        if (result != ExportResult.Writing) result = null
    }

    fun export(uri: Uri?, history: Flow<HistorySnapshot>, historyFilter: EventFilter) {
        val frozen = confirmed
        val reviewedDigest = saved.remove<String>(CONFIRMED_DIGEST)
        confirmed = null
        if (uri == null) return
        result = ExportResult.Writing
        viewModelScope.launch {
            result = try {
                // [frozen] is null if the process was recreated while the file picker was open.
                val records = frozen?.records ?: rebuild(history, historyFilter, reviewedDigest)
                if (records == null) {
                    ExportResult.ReviewLost
                } else {
                    withContext(Dispatchers.IO) {
                        val stream = resolver.openOutputStream(uri, "wt") ?: throw IOException()
                        stream.buffered().use { JsonlExporter.write(JsonlExporter.select(records), it) }
                    }
                    ExportResult.Done(records.size, frozen?.incomplete == true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ExportResult.Failed
            }
        }
    }

    /**
     * The confirmed list, from the saved review choices. Null unless the whole history loads and
     * yields exactly the reviewed records: anything else would write what the user never saw.
     */
    private suspend fun rebuild(
        history: Flow<HistorySnapshot>,
        historyFilter: EventFilter,
        reviewedDigest: String?,
    ): List<StoredEvent>? {
        val snapshot = history.first { !it.loading || it.stopped }
        if (snapshot.loading) return null
        return review(historyFilter)?.included(snapshot.events)?.takeIf { digest(it) == reviewedDigest }
    }

    private fun digest(records: List<StoredEvent>): String {
        val sha = MessageDigest.getInstance("SHA-256")
        records.map { it.event.id }.sorted().forEach { sha.update("$it\n".toByteArray()) }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }
}
