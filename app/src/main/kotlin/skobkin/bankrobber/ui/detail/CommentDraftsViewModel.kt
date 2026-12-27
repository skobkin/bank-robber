package skobkin.bankrobber.ui.detail

import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import skobkin.bankrobber.storage.EventRepository

private const val DRAFT = "commentDraft:"

/**
 * The comments being typed, one per notification and not one per screen: a notification can be opened
 * again above itself, and an older draft below would overwrite what was saved above it.
 */
class CommentDraftsViewModel(
    private val events: EventRepository,
    private val saved: SavedStateHandle,
) : ViewModel() {
    // Put into saved state, because losing typing on process recreation is worse than the system holding
    // it in memory. That includes the text of a stored comment while it is being edited. Captured
    // content never goes there.
    private val texts = mutableStateMapOf<String, String>().apply {
        for (key in saved.keys()) {
            if (key.startsWith(DRAFT)) saved.get<String>(key)?.let { put(key.removePrefix(DRAFT), it) }
        }
    }
    private val saving = mutableStateMapOf<String, Boolean>()
    private val failures = mutableStateMapOf<String, Boolean>()

    /** The last text of each notification that reached storage. */
    private val written = mutableMapOf<String, String>()

    /** The comment being typed, null while untouched. */
    fun text(eventId: String): String? = texts[eventId]

    /** True while a comment is on its way to storage, where it can no longer be held back. */
    fun isSaving(eventId: String): Boolean = eventId in saving

    fun failed(eventId: String): Boolean = eventId in failures

    fun clearFailure(eventId: String) {
        failures.remove(eventId)
    }

    /** True while there is typing that would be lost with the draft. */
    fun isUnsaved(eventId: String): Boolean = texts[eventId].let { it != null && it != written[eventId] }

    fun edit(eventId: String, text: String?) {
        if (text == null) {
            texts.remove(eventId)
            saved.remove<String>(DRAFT + eventId)
        } else {
            texts[eventId] = text
            saved[DRAFT + eventId] = text
        }
    }

    fun save(eventId: String) {
        val text = texts[eventId] ?: return
        if (eventId in saving) return
        saving[eventId] = true
        failures.remove(eventId)
        viewModelScope.launch {
            try {
                events.setComment(eventId, text.ifEmpty { null })
                written[eventId] = text
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The exception is dropped on purpose: its message may quote user data.
                failures[eventId] = true
            } finally {
                saving.remove(eventId)
            }
        }
    }
}
