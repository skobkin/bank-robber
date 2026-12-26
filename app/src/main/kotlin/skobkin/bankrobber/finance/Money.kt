package skobkin.bankrobber.finance

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.math.BigDecimal

private const val MAX_INTEGER_DIGITS = 40
private const val MAX_FRACTION_DIGITS = 30

/** An exact amount in one currency: at most 40 integer and 30 fraction digits, without trailing zeros. */
@Serializable
class Money private constructor(
    // The serializer normalizes too, so decoding cannot get around [of].
    @Serializable(with = AmountSerializer::class) val amount: BigDecimal,
    val currencyId: CurrencyId,
) {
    operator fun plus(other: Money): Money = of(amount + sameCurrency(other), currencyId)

    operator fun minus(other: Money): Money = of(amount - sameCurrency(other), currencyId)

    operator fun unaryMinus(): Money = of(amount.negate(), currencyId)

    operator fun compareTo(other: Money): Int = amount.compareTo(sameCurrency(other))

    private fun sameCurrency(other: Money): BigDecimal {
        require(currencyId == other.currencyId) { "Amounts in different currencies" }
        return other.amount
    }

    // The normal form makes BigDecimal's scale-sensitive equality an equality of values.
    override fun equals(other: Any?): Boolean =
        other is Money && amount == other.amount && currencyId == other.currencyId

    override fun hashCode(): Int = 31 * amount.hashCode() + currencyId.hashCode()

    /** Without the amount, so that it cannot reach a log by accident. */
    override fun toString(): String = "Money(currencyId=${currencyId.value})"

    companion object {
        fun of(amount: BigDecimal, currencyId: CurrencyId): Money = Money(normalizeAmount(amount), currencyId)
    }
}

internal fun normalizeAmount(amount: BigDecimal): BigDecimal {
    if (amount.signum() == 0) return BigDecimal.ZERO
    // Checked first: writing out a huge exponent would exhaust memory, and stripping it can overflow.
    require(amount.precision().toLong() - amount.scale() <= MAX_INTEGER_DIGITS) { "Amount out of range" }
    val stripped = amount.stripTrailingZeros()
    require(stripped.scale() <= MAX_FRACTION_DIGITS) { "Amount out of range" }
    return if (stripped.scale() < 0) stripped.setScale(0) else stripped
}

/** A plain decimal string, never a JSON number and never with an exponent. */
internal object AmountSerializer : KSerializer<BigDecimal> {
    private const val MAX_LENGTH = MAX_INTEGER_DIGITS + MAX_FRACTION_DIGITS + 2
    private val PLAIN = Regex("-?[0-9]+(\\.[0-9]+)?")

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("skobkin.bankrobber.finance.Amount", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: BigDecimal) =
        encoder.encodeString(normalizeAmount(value).toPlainString())

    override fun deserialize(decoder: Decoder): BigDecimal {
        val text = decoder.decodeString()
        if (text.length > MAX_LENGTH || !PLAIN.matches(text)) throw SerializationException("Not a decimal amount")
        return normalizeAmount(BigDecimal(text))
    }
}
