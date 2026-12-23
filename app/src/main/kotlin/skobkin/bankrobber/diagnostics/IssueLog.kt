package skobkin.bankrobber.diagnostics

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
enum class IssueKind {
    /** An event was captured but could not be saved. */
    EVENT_NOT_SAVED,

    /** An event from a selected app could not be read from the system callback. */
    CAPTURE_FAILED,
    SETTINGS_UNREADABLE,
    SETTINGS_NOT_SAVED,
}

@Serializable
data class Issue(
    val kind: IssueKind,
    val count: Int,
    val lastOccurredAt: Long,
    /** Exception class names only. Messages may quote user data, so they must never get here. */
    val detail: String?,
)

/**
 * Past problems the user should know about, kept until dismissed. Persisted as soon as the file can be
 * written, so that a failure which happened with the UI closed is still visible after the process was
 * restarted.
 */
interface IssueLog {
    val issues: StateFlow<List<Issue>>

    /** Never throws and never blocks on I/O; callable from any thread. */
    fun report(kind: IssueKind, error: Throwable? = null)

    fun dismiss(kind: IssueKind)
}
