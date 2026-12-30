package skobkin.bankrobber.finance.rules

import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.transactions.AmountFault
import skobkin.bankrobber.finance.transactions.Issue
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionType
import java.math.BigDecimal

// What a screen needs to explain an evaluation. Nothing here is stored, and no text form carries an
// amount, a text or a name.

enum class Outcome { COMPLETE, REVIEW, EXCLUDED, UNMATCHED, SKIPPED, ERROR }

enum class SkipReason { REMOVAL, GROUP_SUMMARY }

enum class ErrorReason {
    INCOMPLETE_CATALOG,
    UNREADABLE_RULE,
    INVALID_RULE,
    TOO_MANY_RULES,
    TEXT_TOO_LONG,
    TOO_MANY_MATCHES,
    TOO_MUCH_WORK,

    /** The proposal does not pass the checks of a transaction. */
    REFUSED,
}

/** A value of the proposed transaction. */
enum class Value {
    TYPE,
    SETTLEMENT,
    BOOKED,
    RECEIVED,
    ORIGINAL,
    ACCOUNT,
    CARD,
    TO_ACCOUNT,
    TO_CARD,
    MERCHANT,
    DESCRIPTION,
    PAYEE,
    CATEGORY,
    BUDGET_TAG,
    LABELS,
}

enum class OriginKind {
    /** Read where [Origin.fragments] say. */
    TEXT,

    /** Said by the rule, or by the option of it that fitted. */
    RULE,
    SIGN,
    DEFAULT,

    /** The amount of the other side of a transfer. */
    COPIED,

    /** The only account the card can draw on. */
    CARD,
}

data class Origin(
    val rule: RuleId,
    val kind: OriginKind,
    val fragments: List<Fragment> = emptyList(),
    /** A classification found only in the list that was read last, as the source is unavailable. */
    val lastKnownList: Boolean = false,
)

/** One of the things a value could be. */
sealed interface Candidate {
    data class Amount(val amount: BigDecimal?, val currencyId: CurrencyId?) : Candidate {
        override fun toString(): String = "Amount"
    }

    data class OfAccount(val id: AccountId) : Candidate
    data class OfCard(val id: CardId) : Candidate
    data class Text(val text: String) : Candidate {
        override fun toString(): String = "Text"
    }

    data class OfType(val type: TransactionType) : Candidate
    data class OfSettlement(val settlement: Settlement) : Candidate
    data class Item(val ref: LookupRef) : Candidate
    data class Labels(val refs: List<LookupRef>) : Candidate
}

enum class Reason {
    CONFLICT,
    SEVERAL_OPERATIONS,

    /** An amount beside the one that is read, under the same {any}. The one read is kept. */
    ADDITIONAL_AMOUNT,

    MONEY_FROM_SEVERAL_RULES,
    TWO_INSTITUTIONS,
    EXCLUDED_BY_OTHER_INSTITUTION,

    INVALID_NUMBER,
    PARTIAL_NUMBER,
    MALFORMED_NUMBER,
    TRUNCATED_NUMBER,
    AMBIGUOUS_NUMBER,
    SIGN,
    TWO_CURRENCIES,
    UNKNOWN_CURRENCY,
    NO_CURRENCY,

    /** A name directly before an amount can end at several places. */
    AMBIGUOUS_NAME_END,
    UNKNOWN_NAME,
    AMBIGUOUS_NAME,
    ARCHIVED_NAME,

    /** A rule refers to something deleted or archived. */
    BROKEN_REFERENCE,
    NOT_ONE_ACCOUNT_FOR_CARD,
    CONFLICTING_DEFAULTS,
    DEFAULT_IN_OTHER_CURRENCY,

    SAME_ACCOUNT,
    ACCOUNT_IN_OTHER_CURRENCY,
    CARD_NOT_LINKED,
    NOT_A_TRANSFER,
    CLASSIFIED_TRANSFER,
    CATEGORY_DIRECTION,
    UNVERIFIABLE_CLASSIFICATION,
    ARCHIVED_CLASSIFICATION,
    MISSING_CLASSIFICATION,
    TEXT_TOO_LONG,

    /** What [OpenPoint.issue] says, found by the checks of a transaction. */
    ISSUE,
}

/** Why the proposal is not complete. */
data class OpenPoint(
    val reason: Reason,
    val value: Value? = null,
    val candidates: List<Candidate> = emptyList(),
    /** The parts of the notification that could not be used. */
    val raw: List<String> = emptyList(),
    val rules: List<RuleId> = emptyList(),
    val issue: Issue? = null,
    val fault: AmountFault? = null,
    /** Where [raw] stands, and in a conflict what is said twice. */
    val places: List<Fragment> = emptyList(),
) {
    override fun toString(): String = "OpenPoint($reason, $value)"
}

enum class UnusedReason {
    DISABLED,
    INSTITUTION_MISSING,
    INSTITUTION_ARCHIVED,
    NOT_LINKED,
    INVALID,
    CONDITIONS_NOT_MET,

    /** An addition without a recognized operation of its institution to add to. */
    NO_OPERATION,

    /** An exclusion of its institution matched. */
    EXCLUDED,
}

data class UnusedRule(val rule: RuleId, val reason: UnusedReason)

/** [proposal] is there for [Outcome.COMPLETE] and [Outcome.REVIEW] only, and only for checking them. */
data class Evaluation(
    val outcome: Outcome,
    val proposal: Transaction? = null,
    val origins: Map<Value, List<Origin>> = emptyMap(),
    val openPoints: List<OpenPoint> = emptyList(),
    /** Operation and addition rules whose conditions hold. */
    val matched: List<RuleId> = emptyList(),
    /** Exclusion rules whose conditions hold. */
    val excluding: List<RuleId> = emptyList(),
    val unused: List<UnusedRule> = emptyList(),
    val skipped: SkipReason? = null,
    val error: ErrorReason? = null,
) {
    override fun toString(): String = "Evaluation($outcome)"
}
