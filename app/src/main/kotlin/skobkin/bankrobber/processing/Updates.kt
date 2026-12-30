package skobkin.bankrobber.processing

import kotlinx.serialization.Serializable
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType

/**
 * The highest timestamps of posts that are not kept any more, each kind on its own. A later post at or
 * below either of them may equal one of those. Zero is no timestamp.
 */
@Serializable
data class Marks(val notificationWhen: Long? = null, val postTime: Long? = null) {
    fun covers(post: Post): Boolean = covers(notificationWhen, post.notificationWhen) || covers(postTime, post.postTime)

    fun raised(post: Post) = raised(Marks(post.notificationWhen.stamp(), post.postTime.stamp()))

    fun raised(other: Marks) =
        Marks(higher(notificationWhen, other.notificationWhen), higher(postTime, other.postTime))

    private fun covers(mark: Long?, time: Long) = time != 0L && mark != null && time <= mark

    private fun higher(a: Long?, b: Long?) = listOfNotNull(a, b).maxOrNull()

    override fun toString(): String = "Marks"
}

private fun Long.stamp() = takeIf { it != 0L }

@Serializable
data class Post(val eventId: String, val notificationWhen: Long, val postTime: Long) {
    fun sharesTimestamp(other: Post): Boolean =
        (notificationWhen != 0L && notificationWhen == other.notificationWhen) ||
            (postTime != 0L && postTime == other.postTime)

    override fun toString(): String = "Post($eventId)"
}

/** A notification that was posted and not removed, with its last posts and [marks] for the older ones. */
@Serializable
data class OpenKey(
    val packageName: String,
    val key: String,
    val posts: List<Post>,
    val marks: Marks = Marks(),
) {
    override fun toString(): String = "OpenKey"
}

/** What an event means for the open keys: [earlier] are event IDs, oldest first. */
data class Recorded(val updates: Updates, val earlier: List<String> = emptyList(), val marked: Boolean = false) {
    override fun toString(): String = "Recorded"
}

/**
 * The open notification keys, the one posted longest ago first, and by app the marks of the keys that
 * were pushed out. Events are to be recorded in insertion order.
 */
@Serializable
data class Updates(val keys: List<OpenKey> = emptyList(), val marks: Map<String, Marks> = emptyMap()) {
    fun record(event: CapturedEvent): Recorded {
        val open = keys.find { it.packageName == event.packageName && it.key == event.key }
        if (event.type == EventType.REMOVED) {
            return Recorded(if (open == null) this else copy(keys = keys - open))
        }
        if (event.isGroupSummary) return Recorded(this)

        val post = Post(event.id, event.notificationWhen, event.postTime)
        // A key that is not open may have been pushed out, so it takes over the marks of its app, and
        // its later posts are held against them too.
        val entry = open ?: OpenKey(event.packageName, event.key, emptyList(), marks[event.packageName] ?: Marks())
        val posts = entry.posts + post
        val dropped = posts.dropLast(MAX_POSTS)
        val updated = entry.copy(posts = posts.takeLast(MAX_POSTS), marks = dropped.fold(entry.marks, Marks::raised))

        var kept = if (open == null) keys + updated else keys - open + updated
        var appMarks = marks
        if (kept.size > MAX_KEYS) {
            val out = kept.first()
            val raised = out.posts.fold(out.marks.raised(appMarks[out.packageName] ?: Marks()), Marks::raised)
            if (raised != Marks()) appMarks = appMarks + (out.packageName to raised)
            kept = kept.drop(1)
        }
        return Recorded(
            Updates(kept, appMarks),
            earlier = entry.posts.filter(post::sharesTimestamp).map { it.eventId },
            marked = entry.marks.covers(post),
        )
    }

    override fun toString(): String = "Updates"

    companion object {
        const val MAX_KEYS = 200
        const val MAX_POSTS = 16

        /** What is left when the keys are lost: every post up to [time] may then update an earlier one. */
        fun reset(packageNames: Collection<String>, time: Long): Updates =
            Updates(marks = packageNames.associateWith { Marks(time.stamp(), time.stamp()) })
    }
}
