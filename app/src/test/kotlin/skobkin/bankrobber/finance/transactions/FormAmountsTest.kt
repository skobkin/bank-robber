package skobkin.bankrobber.finance.transactions

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal

/** No action can get a [Transaction] from a form with an open question or with invalid input. */
class FormAmountsTest {
    private val empty = AmountField.of(null, ',')
    private val pasted = empty.edited("1,234", replaced = 0)
    private val invalid = empty.edited("-1", replaced = 0)

    private fun AmountField.restored() =
        Json.decodeFromString(AmountField.serializer(), Json.encodeToString(AmountField.serializer(), this))

    private fun confirm(slot: AmountSlot, field: AmountField) = confirm(
        primary = if (slot == AmountSlot.PRIMARY) field else empty,
        destination = if (slot == AmountSlot.DESTINATION) field else empty,
        original = if (slot == AmountSlot.ORIGINAL) field else empty,
    )

    private fun Transaction.amount(slot: AmountSlot) = when (slot) {
        AmountSlot.PRIMARY -> primary.money
        AmountSlot.DESTINATION -> destination.money
        AmountSlot.ORIGINAL -> original
    }.amount

    private val transfer = transaction(
        TransactionType.TRANSFER, side(null, null, kzt), side(null, null, kzt), money(null, amd),
    )

    @Test
    fun anOpenQuestionOrInvalidInputBlocksEverySlot() {
        for (slot in AmountSlot.entries) {
            for (field in listOf(pasted, pasted.restored(), invalid, invalid.restored())) {
                assertEquals(FormAmounts.Blocked(listOf(slot)), confirm(slot, field))
            }
        }
        assertEquals(FormAmounts.Blocked(AmountSlot.entries.toList()), confirm(pasted, invalid, pasted))
    }

    @Test
    fun afterEitherAnswerExactlyThatAmountIsUsed() {
        for (slot in AmountSlot.entries) {
            for ((grouped, amount) in listOf(false to BigDecimal("1.234"), true to BigDecimal("1234"))) {
                val answered = pasted.answered(grouped)
                for (field in listOf(answered, answered.restored())) {
                    val confirmed = confirm(slot, field) as FormAmounts.Confirmed
                    assertEquals(amount, transfer.with(confirmed).amount(slot))
                }
            }
        }
    }

    @Test
    fun emptyFieldsClearTheAmountsAndKeepTheCurrencies() {
        val filled = transaction(primary = side(tenge, "1", kzt), original = money("2", amd))
        val result = filled.with(confirm(empty, empty, empty) as FormAmounts.Confirmed)
        assertEquals(side(tenge, null, kzt), result.primary)
        assertEquals(money(null, amd), result.original)
        assertEquals(Side.EMPTY, result.destination)
    }

    @Test
    fun everyActionWorksOnTheConfirmedAmount() {
        val amount = BigDecimal("1234")
        val catalog = catalog()
        val confirmed = confirm(pasted.answered(grouped = true), empty, empty) as FormAmounts.Confirmed
        val draft = transaction(primary = side(null, null, kzt)).with(confirmed)

        val same = chooseAccount(draft, SideRole.PRIMARY, catalog.accounts.getValue(tenge)) as AccountChange.Applied
        assertEquals(amount, same.result.primary.money.amount)
        val moved = chooseAccount(
            draft, SideRole.PRIMARY, catalog.accounts.getValue(drams), AccountOption.MOVE_TO_ORIGINAL,
        )
        assertEquals(amount, moved.original.amount)
        for (type in TransactionType.entries) {
            val changed = (changeType(draft, type) as TypeChange.Applied).result
            assertEquals(amount, changed.primary.money.amount)
        }
        for (type in listOf(TransactionType.EXPENSE, TransactionType.INCOME)) {
            val from = transaction(TransactionType.TRANSFER, draft.primary, draft.primary)
            assertEquals(amount, (changeType(from, type) as TypeChange.Applied).result.primary.money.amount)
        }
        val copied = copyAmount((changeType(draft, TransactionType.TRANSFER) as TypeChange.Applied).result.copy(
            destination = side(null, null, kzt),
        ))!!
        assertEquals(amount, copied.destination.money.amount)
        assertEquals(amount, checked(same.result, catalog).primary.money.amount)
    }

    @Test
    fun thePaidAmountIsCopiedOverTheReceivedOneOfTheSameCurrency() {
        val differing = transfer.copy(primary = side(null, "10", kzt), destination = side(tenge, "9", kzt))
        assertEquals(side(tenge, "10", kzt), copyAmount(differing)!!.destination)
        assertEquals(differing.primary, copyAmount(differing)!!.primary)
    }

    @Test
    fun nothingIsCopiedWithoutAPaidAmountOfTheSameCurrencyInATransfer() {
        val paid = side(null, "10", kzt)
        val cases = listOf(
            transaction(primary = paid),
            transfer,
            transfer.copy(primary = paid, destination = side(null, null, amd)),
            transfer.copy(primary = paid, destination = Side.EMPTY),
            transfer.copy(primary = side(null, "10"), destination = Side.EMPTY),
        )
        for (one in cases) assertNull(copyAmount(one))
    }

    @Test
    fun theTextFormHidesTheAmounts() {
        val shown = confirm(empty.edited("987", replaced = 0), empty, empty).toString()
        assertFalse(shown.contains("987"))
    }
}
