package skobkin.bankrobber.finance

import kotlinx.serialization.Serializable
import java.util.UUID

/** IDs are random UUIDs made by the app. IDs of external services never take their place. */
@Serializable
@JvmInline
value class InstitutionId(val value: String) {
    init {
        requireUuid(value)
    }

    companion object {
        fun random() = InstitutionId(UUID.randomUUID().toString())
    }
}

@Serializable
@JvmInline
value class AccountId(val value: String) {
    init {
        requireUuid(value)
    }

    companion object {
        fun random() = AccountId(UUID.randomUUID().toString())
    }
}

@Serializable
@JvmInline
value class CardId(val value: String) {
    init {
        requireUuid(value)
    }

    companion object {
        fun random() = CardId(UUID.randomUUID().toString())
    }
}

@Serializable
@JvmInline
value class CurrencyId(val value: String) {
    init {
        requireUuid(value)
    }

    companion object {
        fun random() = CurrencyId(UUID.randomUUID().toString())
    }
}

internal fun requireUuid(value: String) = require(isUuid(value)) { "Not a canonical UUID" }

internal fun isUuid(value: String): Boolean = value.length == 36 && try {
    UUID.fromString(value).toString() == value
} catch (_: IllegalArgumentException) {
    false
}

@Serializable
data class Institution(
    val id: InstitutionId,
    val name: String,
    val notes: String? = null,
    /** Package names of linked source apps. Says nothing about whether they are being collected. */
    val packages: Set<String> = emptySet(),
    val archived: Boolean = false,
)

@Serializable
data class Account(
    val id: AccountId,
    val institutionId: InstitutionId,
    val name: String,
    val currencyId: CurrencyId,
    val aliases: List<String> = emptyList(),
    val notes: String? = null,
    /** The account's own flag; see [FinanceCatalog.isArchived] for the effective state. */
    val archived: Boolean = false,
)

@Serializable
data class Card(
    val id: CardId,
    val institutionId: InstitutionId,
    val name: String,
    val aliases: List<String> = emptyList(),
    /** Four ASCII digits kept as text because of leading zeros. Not unique. */
    val lastFour: String? = null,
    /** Accounts this card may draw on. A possibility, not a statement about any payment. */
    val accountIds: Set<AccountId> = emptySet(),
    val notes: String? = null,
    val archived: Boolean = false,
)

@Serializable
data class Currency(
    val id: CurrencyId,
    /** In the form given by [normalizeCurrencyCode], unique in the catalog. */
    val code: String,
    val name: String,
    val symbol: String? = null,
    /** Fraction digits shown by default. Never limits or rounds an amount. */
    val precision: Int,
)
