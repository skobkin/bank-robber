package skobkin.bankrobber.model

import kotlinx.serialization.Serializable

/** A place in the insertion order. A recreated database has another [lifetime]. */
@Serializable
data class EventPosition(val lifetime: String, val seq: Long)
