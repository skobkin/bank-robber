@file:OptIn(ExperimentalSerializationApi::class)

package skobkin.bankrobber.finance.rules

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.requireUuid
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.TransactionType
import java.util.UUID

// Everything serializable here is the at-rest format: names never change, new fields need defaults.
// No text form carries a name, a text or a pattern, so none can reach a log by accident.

@Serializable
@JvmInline
value class RuleId(val value: String) {
    init {
        requireUuid(value)
    }

    companion object {
        fun random() = RuleId(UUID.randomUUID().toString())
    }
}

/** An exclusion only has conditions; an addition adds texts and classifications to an operation. */
@Serializable
enum class Purpose { OPERATION, EXCLUSION, ADDITION }

/** Where in a notification to look. [FOUND_MERCHANT] is the shop that was read, for additions only. */
@Serializable
enum class SourceField { TITLE, TITLE_BIG, TEXT, BIG_TEXT, TEXT_LINES, SUB_TEXT, CHANNEL_ID, FOUND_MERCHANT }

@Serializable
enum class ConditionTest { PRESENT, ABSENT, EQUALS, CONTAINS, STARTS_WITH, PATTERN }

/**
 * A field has text if it holds more than spaces. [ConditionTest.PRESENT] holds if at least one of
 * [fields] has text, [ConditionTest.ABSENT] only if none of them has; neither takes [texts]. Every other
 * test holds if it does in one of [fields] for one of [texts], which are regexes for
 * [ConditionTest.PATTERN].
 */
@Serializable
data class Condition(
    val fields: Set<SourceField>,
    val test: ConditionTest,
    val texts: List<String> = emptyList(),
    val caseSensitive: Boolean = false,
) {
    override fun toString(): String = "Condition($test)"
}

/** A template or, for advanced use, a regular expression. */
@Serializable
data class Pattern(
    @EncodeDefault(EncodeDefault.Mode.NEVER) val template: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val regex: String? = null,
) {
    init {
        require((template == null) != (regex == null)) { "A pattern is either a template or a regex" }
    }

    override fun toString(): String = "Pattern"
}

/** A pattern and what it says about the operation when it is the one that fits. */
@Serializable
data class Option(
    val pattern: Pattern,
    val onlyBookedIn: CurrencyId? = null,
    val type: TransactionType? = null,
    val settlement: Settlement? = null,
) {
    override fun toString(): String = "Option"
}

/** At each place in [fields], the first of [options] that fits is used. */
@Serializable
data class Read(val fields: Set<SourceField>, val options: List<Option>) {
    override fun toString(): String = "Read"
}

/** What the rule says without reading it from the notification. */
@Serializable
data class Values(
    val type: TransactionType? = null,
    val settlement: Settlement? = null,
    val account: AccountId? = null,
    val card: CardId? = null,
    val toAccount: AccountId? = null,
    val toCard: CardId? = null,
    val description: String? = null,
    val payee: LookupRef? = null,
    val category: LookupRef? = null,
    val budgetTag: LookupRef? = null,
    val labels: List<LookupRef> = emptyList(),
) {
    override fun toString(): String = "Values"
}

/** The account of a side for which a notification names neither account nor card. */
@Serializable
data class Default(val role: SideRole, val accountId: AccountId, val onlyIfDestination: AccountId? = null) {
    override fun toString(): String = "Default($role)"
}

/** How `1,234` is read. */
@Serializable
enum class NumberFormat { ASK, DOT_DECIMAL, COMMA_DECIMAL }

/** Recognizes operations of one app of an institution and reads their values. See [saveErrors]. */
@Serializable
data class Rule(
    val id: RuleId,
    val version: Int = 1,
    val name: String,
    val institutionId: InstitutionId,
    val packageName: String,
    val enabled: Boolean = true,
    val purpose: Purpose,
    /** Every one of these holds, and not one of [none]. */
    val all: List<Condition> = emptyList(),
    val none: List<Condition> = emptyList(),
    val reads: List<Read> = emptyList(),
    /** Lines that start with one of these are not read. */
    val ignoredLines: List<String> = emptyList(),
    val values: Values = Values(),
    val defaults: List<Default> = emptyList(),
    val numbers: NumberFormat = NumberFormat.ASK,
    /** Signs as they are written in notifications. */
    val currencyTokens: Map<String, CurrencyId> = emptyMap(),
    val assumedCurrency: CurrencyId? = null,
    val signGivesType: Boolean = false,
    val sameAmountOnBothSides: Boolean = false,
    /** Set by the store; tells which rule was saved last. */
    val editedAt: Long = 0,
) {
    override fun toString(): String = "Rule(id=${id.value})"
}
