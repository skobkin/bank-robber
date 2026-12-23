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
     * Comment text being typed, null while untouched. It is the only free text put into saved
     * state: losing typing on process recreation is worse than the system holding it in memory,
     * and the stored comment and captured content never go there.
     */
    var draft: String? by mutableStateOf(saved.get<String>(DRAFT))
        private set

    var deleted by mutableStateOf(false)
        private set

    fun edit(text: String?) {
        draft = text
        saved[DRAFT] = text
    }

    fun save() {
        val text = draft ?: return
        action(R.string.failed_comment) { events.setComment(eventId, text.ifEmpty { null }) }
    }

    fun delete() = action(R.string.failed_delete) {
        events.delete(eventId)
        edit(null)
        deleted = true
    }
}
