package skobkin.bankrobber.ui.detail

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import skobkin.bankrobber.R
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.ui.ActionViewModel

private const val DRAFT = "commentDraft"

class EventDetailViewModel(
    val eventId: String,
    private val events: EventRepository,
    private val saved: SavedStateHandle,
) : ActionViewModel() {
    /**
     * Comment text being typed, null while untouched. It is put into saved state, because losing
     * typing on process recreation is worse than the system holding it in memory. That includes the
     * text of a stored comment while it is being edited. Captured content never goes there.
     */
    var draft: String? by mutableStateOf(saved.get<String>(DRAFT))
        private set

    /** True while a comment is on its way to storage, where it can no longer be held back. */
    var saving by mutableStateOf(false)
        private set

    var deleted by mutableStateOf(false)
        private set

    fun edit(text: String?) {
        draft = text
        saved[DRAFT] = text
    }

    fun save() {
        val text = draft ?: return
        saving = true
        action(R.string.failed_comment) {
            try {
                events.setComment(eventId, text.ifEmpty { null })
            } finally {
                saving = false
            }
        }
    }

    fun delete() = action(R.string.failed_delete) {
        events.delete(eventId)
        edit(null)
        deleted = true
    }
}
