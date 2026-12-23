package skobkin.bankrobber.model

/** A captured event as held in storage. [seq] grows with insertion order and breaks timestamp ties. */
data class StoredEvent(
    val seq: Long,
    val event: CapturedEvent,
    val comment: String?,
)
