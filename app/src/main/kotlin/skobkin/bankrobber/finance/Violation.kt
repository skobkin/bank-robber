package skobkin.bankrobber.finance

enum class TextField { NAME, NOTES, ALIAS, SYMBOL }

enum class EntityKind { INSTITUTION, ACCOUNT, CARD, CURRENCY }

/** Why a change to the catalog was refused. */
sealed interface Violation {
    data object NameBlank : Violation
    data class TooLong(val field: TextField, val limit: Int) : Violation
    data class TooManyAliases(val limit: Int) : Violation
    data object AliasBlank : Violation
    data class AliasRepeated(val alias: String) : Violation
    data object LastFourInvalid : Violation
    data object CodeInvalid : Violation
    data class CodeTaken(val by: CurrencyId) : Violation
    data class CodeReserved(val template: CurrencyTemplate) : Violation
    data object CodeFixed : Violation
    data object PrecisionInvalid : Violation
    data object PackageInvalid : Violation
    data class TooManyPackages(val limit: Int) : Violation
    data class NotFound(val kind: EntityKind) : Violation
    data object InstitutionArchived : Violation
    data class AccountArchived(val account: AccountId) : Violation
    data class AccountElsewhere(val account: AccountId) : Violation

    /** Blockers of a deletion, archived ones included. */
    data class HasDependents(val accounts: List<AccountId>, val cards: List<CardId>) : Violation
    data class HasCards(val cards: List<CardId>) : Violation
    data class CurrencyInUse(val accounts: List<AccountId>) : Violation

    /** [count] transactions use the [kind], so it cannot be deleted, nor its currency or code changed. */
    data class UsedByTransactions(val kind: EntityKind, val count: Int) : Violation
}

/** The message never names [violation], which may hold user data. */
class RuleViolation(val violation: Violation) : IllegalArgumentException("A catalog rule was violated")
