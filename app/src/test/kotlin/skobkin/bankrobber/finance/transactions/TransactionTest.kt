package skobkin.bankrobber.finance.transactions

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.model.LosslessJson

class TransactionTest {
    /** A stored payload of version 0.3.0. It has to keep decoding: never edit, only add samples. */
    private val frozen = """
        {"id":"50000000-0000-0000-0000-000000000001","type":"EXPENSE",
        "occurrence":{"at":1780000000000,"offsetSeconds":14400,"zone":"Asia/Yerevan"},
        "createdAt":1000,"editedAt":2000,"review":"APPROVED","settlement":"PENDING",
        "primary":{"accountId":"30000000-0000-0000-0000-000000000002","cardId":"40000000-0000-0000-0000-000000000001",
        "money":{"amount":"10072.38","currencyId":"20000000-0000-0000-0000-000000000002"}},
        "destination":{"accountId":null,"cardId":null,"money":{"amount":null,"currencyId":null}},
        "original":{"amount":"7620","currencyId":"20000000-0000-0000-0000-000000000001"},
        "merchant":"EXAMPLE MKT 05","description":"Groceries","notes":"line\nline",
        "payee":{"source":"test-source-a","kind":"PAYEE","owner":"team-a","externalId":"p01","name":"Example Market","direction":null},
        "category":{"source":"test-source-a","kind":"CATEGORY","owner":"team-a","externalId":"c01","name":"Groceries","direction":"EXPENSE"},
        "budgetTag":{"source":"test-source-a","kind":"BUDGET_TAG","owner":null,"externalId":"b01","name":"Daily spending","direction":null},
        "labels":[{"source":"test-source-a","kind":"LABEL","owner":"team-a","externalId":"l01","name":"Travel","direction":null}],
        "mergedFrom":["50000000-0000-0000-0000-000000000002"]}
    """.trimIndent()

    private val sample = Transaction(
        id = TransactionId("50000000-0000-0000-0000-000000000001"),
        type = TransactionType.EXPENSE,
        occurrence = noon,
        createdAt = 1_000,
        editedAt = 2_000,
        review = Review.APPROVED,
        settlement = Settlement.PENDING,
        primary = side(tenge, "10072.38", kzt, card),
        original = money("7620", amd),
        merchant = "EXAMPLE MKT 05",
        description = "Groceries",
        notes = "line\nline",
        payee = market,
        category = groceries,
        budgetTag = daily.copy(owner = null),
        labels = listOf(travel),
        mergedFrom = setOf(TransactionId("50000000-0000-0000-0000-000000000002")),
    )

    @Test
    fun aStoredTransactionKeepsDecoding() {
        assertEquals(sample, Json.decodeFromString(Transaction.serializer(), frozen))
        assertEquals(sample, Json.decodeFromString(Transaction.serializer(), LosslessJson.encode(Transaction.serializer(), sample)))
    }

    @Test
    fun unpairedSurrogatesSurviveStorage() {
        val awkward = sample.copy(merchant = "half \uD83D", description = "\uDE00", notes = "\uD83D\uDE00 \u0000")
        val bytes = LosslessJson.encode(Transaction.serializer(), awkward).toByteArray(Charsets.UTF_8)
        assertEquals(awkward, Json.decodeFromString(Transaction.serializer(), bytes.toString(Charsets.UTF_8)))
    }

    @Test
    fun textFormsHideAmountsTextsAndRemoteIds() {
        val shown = listOf(sample, sample.primary, sample.original, market)
            .joinToString()
        for (secret in listOf("10072", "7620", "EXAMPLE", "Groceries", "line", "Market", "p01", "Travel")) {
            assertFalse(secret, shown.contains(secret))
        }
    }

    @Test
    fun amountsAreNormalizedLikeMoney() {
        assertEquals(money("10", amd), money("10.00", amd))
        assertThrows(IllegalArgumentException::class.java) { money("1E+40", amd) }
        assertThrows(IllegalArgumentException::class.java) { money("1E-31", amd) }
        assertTrue(PartialMoney.NONE.isEmpty)
        assertFalse(money(null, amd).isEmpty)
    }

    @Test
    fun theDayIsTheRecordedLocalDay() {
        // 2026-01-01T22:00Z is the next day at +04:00 and the same day at -04:00.
        val at = 1_767_304_800_000
        assertEquals(20_455, Occurrence(at, 14_400, null).localDay)
        assertEquals(20_454, Occurrence(at, -14_400, null).localDay)
        assertEquals(-1, Occurrence(-1, 0, null).localDay)
        Occurrence(Long.MAX_VALUE, 64_800, null).localDay
        Occurrence(Long.MIN_VALUE, -64_800, null).localDay
    }

    @Test
    fun undatedOnesSortAboveEveryDay() {
        assertEquals(SortKey(noon.localDay, noon.at), transaction().sortKey)
        val undated = transaction(occurrence = null).sortKey
        assertEquals(SortKey(SortKey.UNDATED_DAY, 1_000), undated)
        assertTrue(undated.day > Occurrence(Long.MAX_VALUE, 0, null).localDay)
    }

    @Test
    fun lookupItemsAreIdentifiedByNeverTheName() {
        assertTrue(market.isSameItem(market.copy(name = "Example Foods")))
        assertFalse(market.isSameItem(market.copy(owner = "team-b")))
        assertFalse(market.isSameItem(market.copy(source = "test-source-b")))
        assertFalse(market.isSameItem(market.copy(externalId = "p02")))
        assertFalse(market.isSameItem(market.copy(kind = LookupKind.LABEL)))
    }

    @Test
    fun relationsHaveOneForm() {
        val first = TransactionId("50000000-0000-0000-0000-000000000001")
        val second = TransactionId("50000000-0000-0000-0000-000000000002")
        assertEquals(Relation(first, second, RelationKind.RELATED), Relation.of(second, first, RelationKind.RELATED))
        assertEquals(second, Relation.of(second, first, RelationKind.FEE).from)
        assertThrows(IllegalArgumentException::class.java) { Relation(second, first, RelationKind.RELATED) }
        assertThrows(IllegalArgumentException::class.java) { Relation.of(first, first, RelationKind.FEE) }
    }
}
