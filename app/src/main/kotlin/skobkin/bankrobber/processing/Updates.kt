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

/** What an event means for the open keys: [related] are event IDs, oldest first. */
data class Recorded(val updates: Updates, val related: List<String> = emptyList(), val marked: Boolean = false) {
    override fun toString(): String = "Recorded"
}

/**
 * The open notification keys, the one posted longest ago first, and by app the marks of the keys that
 * were pushed out. Events are to be recorded in insertion order.
 *
 * While an event could not be read, the keys [closed] by a removal are kept as well, for [recall] only;
 * [lostClosed] says that there were too many of them.
 */
@Serializable
data class Updates(
    val keys: List<OpenKey> = emptyList(),
    val marks: Map<String, Marks> = emptyMap(),
    val closed: List<OpenKey> = emptyList(),
    val lostClosed: Boolean = false,
) {
    fun record(event: CapturedEvent, keepClosed: Boolean = false): Recorded {
        val open = keys.find { it.isOf(event) }
        if (event.type == EventType.REMOVED) {
            return Recorded(if (open == null) this else close(open, keepClosed))
        }
        if (event.isGroupSummary) return Recorded(this)

        val post = Post(event.id, event.notificationWhen, event.postTime)
        val entry = open ?: entry(event)
        val updated = entry.with(post)
        return Recorded(
            keeping(if (open == null) keys + updated else keys - open + updated),
            related = entry.posts.filter(post::sharesTimestamp).map { it.eventId },
            marked = entry.marks.covers(post),
        )
    }

    /**
     * An event read after others were recorded. It may update, or have been updated by, any post that is
     * known of its key, also of a closed one. It may as well have been posted after the key was closed, so
     * a closed entry never takes a post: without an open one a new one is opened. One that is known already
     * is not taken again.
     */
    fun recall(event: CapturedEvent): Recorded {
        if (event.type == EventType.REMOVED || event.isGroupSummary) return Recorded(this)
        val post = Post(event.id, event.notificationWhen, event.postTime)
        val open = keys.find { it.isOf(event) }
        val mine = closed.filter { it.isOf(event) } + listOfNotNull(open)
        // Without an open entry the key may also have been pushed out, so the marks of its app count too.
        val covered = mine.any { it.marks.covers(post) } ||
            open == null && marks[event.packageName]?.covers(post) == true
        val known = mine.flatMap { it.posts }
        val next = when {
            known.any { it.eventId == event.id } -> this
            open == null -> keeping(keys + entry(event).with(post))
            else -> copy(keys = keys.map { if (it === open) it.with(post) else it })
        }
        return Recorded(
            next,
            related = known.filter { it.eventId != event.id && post.sharesTimestamp(it) }.map { it.eventId },
            marked = lostClosed || covered,
        )
    }

    /** With every event read, the closed keys are of no further use. */
    fun forgetClosed(): Updates = copy(closed = emptyList(), lostClosed = false)

    private fun OpenKey.isOf(event: CapturedEvent) = packageName == event.packageName && key == event.key

    /**
     * A key that is not open may have been pushed out, so it takes over the marks of its app, and its
     * later posts are held against them too.
     */
    private fun entry(event: CapturedEvent) =
        OpenKey(event.packageName, event.key, emptyList(), marks[event.packageName] ?: Marks())

    private fun OpenKey.with(post: Post): OpenKey {
        val all = posts + post
        return copy(posts = all.takeLast(MAX_POSTS), marks = all.dropLast(MAX_POSTS).fold(marks, Marks::raised))
    }

    private fun keeping(open: List<OpenKey>): Updates {
        if (open.size <= MAX_KEYS) return copy(keys = open)
        val out = open.first()
        val raised = out.posts.fold(out.marks.raised(marks[out.packageName] ?: Marks()), Marks::raised)
        val appMarks = if (raised != Marks()) marks + (out.packageName to raised) else marks
        return copy(keys = open.drop(1), marks = appMarks)
    }

    private fun close(open: OpenKey, keep: Boolean): Updates {
        if (!keep) return copy(keys = keys - open)
        val all = closed + open
        return copy(keys = keys - open, closed = all.takeLast(MAX_KEYS), lostClosed = lostClosed || all.size > MAX_KEYS)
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
