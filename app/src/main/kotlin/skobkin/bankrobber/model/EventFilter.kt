package skobkin.bankrobber.model

/** Empty [packages] and null [type] mean "no restriction". */
data class EventFilter(
    val packages: Set<String> = emptySet(),
    val type: EventType? = null,
) {
    fun matches(event: CapturedEvent): Boolean =
        (packages.isEmpty() || event.packageName in packages) && (type == null || event.type == type)
}
