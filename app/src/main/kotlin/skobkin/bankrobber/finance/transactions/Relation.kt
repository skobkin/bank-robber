package skobkin.bankrobber.finance.transactions

/** FEE, REFUND and REVERSAL point from the adjustment to the original. RELATED has no direction. */
enum class RelationKind { FEE, REFUND, REVERSAL, RELATED }

data class Relation(val from: TransactionId, val to: TransactionId, val kind: RelationKind) {
    init {
        require(from != to) { "A relation to itself" }
        require(kind != RelationKind.RELATED || from.value < to.value) { "A symmetric relation out of order" }
    }

    companion object {
        fun of(from: TransactionId, to: TransactionId, kind: RelationKind): Relation =
            if (kind == RelationKind.RELATED && from.value > to.value) Relation(to, from, kind) else Relation(from, to, kind)
    }
}
