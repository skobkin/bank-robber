package skobkin.bankrobber.ui.finance.transactions

import org.junit.Assert.assertEquals
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.transactions.RelationKind
import skobkin.bankrobber.finance.transactions.TransactionId

class RelationChoiceTest {
    private val shown = TransactionId("00000000-0000-0000-0000-000000000001")
    private val other = TransactionId("00000000-0000-0000-0000-000000000002")

    @Test
    fun aRelationPointsFromTheAdjustmentWhicheverSideItWasSaidFrom() {
        val cases = mapOf(
            RelationChoice.FEE_FOR to Relation(shown, other, RelationKind.FEE),
            RelationChoice.HAS_FEE to Relation(other, shown, RelationKind.FEE),
            RelationChoice.REFUND_OF to Relation(shown, other, RelationKind.REFUND),
            RelationChoice.HAS_REFUND to Relation(other, shown, RelationKind.REFUND),
            RelationChoice.REVERSAL_OF to Relation(shown, other, RelationKind.REVERSAL),
            RelationChoice.HAS_REVERSAL to Relation(other, shown, RelationKind.REVERSAL),
            RelationChoice.RELATED_TO to Relation(shown, other, RelationKind.RELATED),
        )
        assertEquals(RelationChoice.entries.toSet(), cases.keys)
        for ((choice, relation) in cases) {
            assertEquals(choice.name, relation, choice.relation(shown, other))
            assertEquals(choice.name, choice, RelationChoice.of(relation, shown))
        }
    }

    @Test
    fun theOtherEntrySaysTheSameRelationFromItsSide() {
        val opposite = mapOf(
            RelationChoice.FEE_FOR to RelationChoice.HAS_FEE,
            RelationChoice.REFUND_OF to RelationChoice.HAS_REFUND,
            RelationChoice.REVERSAL_OF to RelationChoice.HAS_REVERSAL,
            RelationChoice.RELATED_TO to RelationChoice.RELATED_TO,
        )
        for ((choice, seen) in opposite) {
            assertEquals(seen, RelationChoice.of(choice.relation(shown, other), other))
            assertEquals(choice, RelationChoice.of(seen.relation(shown, other), other))
        }
    }

    @Test
    fun eachChoiceHasItsOwnWords() {
        assertEquals(R.string.transaction_relation_has_reversal, RelationChoice.HAS_REVERSAL.line)
        assertEquals(RelationChoice.entries.size, RelationChoice.entries.map { it.label }.distinct().size)
        assertEquals(RelationChoice.entries.size, RelationChoice.entries.map { it.statement }.distinct().size)
        assertEquals(RelationChoice.entries.size, RelationChoice.entries.map { it.line }.distinct().size)
    }

    @Test
    fun aRelatedPairIsSaidAlikeWhicheverIdIsLower() {
        val relation = RelationChoice.RELATED_TO.relation(other, shown)

        assertEquals(Relation(shown, other, RelationKind.RELATED), relation)
        assertEquals(RelationChoice.RELATED_TO, RelationChoice.of(relation, other))
    }
}
