package skobkin.bankrobber.ui.finance.rules

import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.CompiledRules
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.Resolution
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.resolve
import skobkin.bankrobber.finance.transactions.suits
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.StoredRule
import skobkin.bankrobber.ui.finance.institutions.sortedByName

/** What a rule refers to by ID. */
enum class ReferenceKind { INSTITUTION, ACCOUNT, CARD, CURRENCY, PAYEE, CATEGORY, BUDGET_TAG, LABEL }

sealed interface RuleListProblem {
    /** [archivedName] is null if what is referred to is not there. */
    data class Broken(val kind: ReferenceKind, val archivedName: String? = null) : RuleListProblem {
        override fun toString(): String = "Broken($kind)"
    }

    data class OtherInstitution(val kind: ReferenceKind, val name: String) : RuleListProblem {
        override fun toString(): String = "OtherInstitution($kind)"
    }

    /** No list is there to say whether the item still is. */
    data class Unverifiable(val kind: ReferenceKind) : RuleListProblem

    data object CardNotLinked : RuleListProblem

    data class NoUsableAccount(val card: String) : RuleListProblem {
        override fun toString(): String = "NoUsableAccount"
    }
    data object SameAccount : RuleListProblem
    data object ClassificationNotForType : RuleListProblem
    data object NotLinked : RuleListProblem
    data object ArchivedInstitution : RuleListProblem
    data object InvalidPattern : RuleListProblem
}

data class RuleRow(val stored: StoredRule, val problems: List<RuleListProblem>)

/** The rules of one app at one institution. [institutionName] is null if the institution is not there. */
data class RuleGroup(
    val institutionId: InstitutionId,
    val institutionName: String?,
    val packageName: String,
    val rules: List<RuleRow>,
) {
    override fun toString(): String = "RuleGroup"
}

/** A rule that cannot be read. Without an [institutionName] it can belong to any institution. */
data class UnreadableEntry(val row: Long, val institutionName: String?) {
    override fun toString(): String = "UnreadableEntry($row)"
}

data class RuleList(val unreadable: List<UnreadableEntry>, val groups: List<RuleGroup>) {
    val isEmpty: Boolean get() = unreadable.isEmpty() && groups.isEmpty()
}

/**
 * Grouped by institution and app, rules by name. With [only], the rules of that institution and the
 * unreadable ones that may be its own.
 */
fun ruleList(
    state: RulesState.Ready,
    catalog: FinanceCatalog,
    lookups: LookupState,
    only: InstitutionId?,
): RuleList {
    val shown = state.rules.filter { only == null || it.rule.institutionId == only }
    val compiled = CompiledRules.of(shown.map { it.rule })
    val groups = shown.groupBy { it.rule.institutionId to it.rule.packageName }.map { (source, rules) ->
        val rows = rules
            .sortedByName({ it.rule.name }, { it.rule.id.value })
            .map { stored ->
                val invalid = compiled.faults(stored.rule.id)?.patterns.orEmpty().isNotEmpty()
                val problems = problemsOf(stored.rule, catalog, lookups) +
                    listOfNotNull(RuleListProblem.InvalidPattern.takeIf { invalid })
                RuleRow(stored, problems)
            }
        RuleGroup(source.first, catalog.institutions[source.first]?.name, source.second, rows)
    }.sortedBy { it.packageName }.sortedByName({ it.institutionName.orEmpty() }, { it.institutionId.value })
    val unreadable = state.unreadable
        // An ID that names no institution may be damaged, so it says nothing about where the rule belongs.
        .filter { only == null || it.institutionId == only || it.institutionId !in catalog.institutions }
        .map { UnreadableEntry(it.row, catalog.institutions[it.institutionId]?.name) }
    return RuleList(unreadable, groups)
}

private fun problemsOf(rule: Rule, catalog: FinanceCatalog, lookups: LookupState): List<RuleListProblem> = buildList {
    val institution = catalog.institutions[rule.institutionId]
    if (institution == null) {
        add(RuleListProblem.Broken(ReferenceKind.INSTITUTION))
    } else {
        if (institution.archived) add(RuleListProblem.ArchivedInstitution)
        if (rule.packageName !in institution.packages) add(RuleListProblem.NotLinked)
    }
    for (id in rule.accountRefs()) {
        val account = catalog.accounts[id]
        when {
            account == null -> add(RuleListProblem.Broken(ReferenceKind.ACCOUNT))
            account.institutionId != rule.institutionId ->
                add(RuleListProblem.OtherInstitution(ReferenceKind.ACCOUNT, account.name))
            account.archived -> add(RuleListProblem.Broken(ReferenceKind.ACCOUNT, account.name))
        }
    }
    for (id in rule.cardRefs()) {
        val card = catalog.cards[id]
        when {
            card == null -> add(RuleListProblem.Broken(ReferenceKind.CARD))
            card.institutionId != rule.institutionId ->
                add(RuleListProblem.OtherInstitution(ReferenceKind.CARD, card.name))
            card.archived -> add(RuleListProblem.Broken(ReferenceKind.CARD, card.name))
            card.accountIds.mapNotNull(catalog.accounts::get)
                .none { it.institutionId == rule.institutionId && !catalog.isArchived(it) } ->
                add(RuleListProblem.NoUsableAccount(card.name))
        }
    }
    val values = rule.values
    for ((accountId, cardId) in listOf(values.account to values.card, values.toAccount to values.toCard)) {
        val card = catalog.cards[cardId] ?: continue
        if (accountId != null && accountId in catalog.accounts && accountId !in card.accountIds) {
            add(RuleListProblem.CardNotLinked)
        }
    }
    if (values.account != null && values.account == values.toAccount) add(RuleListProblem.SameAccount)
    val classifiedTransfer = values.type == TransactionType.TRANSFER && rule.lookupRefs().isNotEmpty()
    if (classifiedTransfer) add(RuleListProblem.ClassificationNotForType)
    if (rule.currencyRefs().any { it !in catalog.currencies }) add(RuleListProblem.Broken(ReferenceKind.CURRENCY))
    for (ref in rule.lookupRefs()) {
        val kind = when (ref.kind) {
            LookupKind.PAYEE -> ReferenceKind.PAYEE
            LookupKind.CATEGORY -> ReferenceKind.CATEGORY
            LookupKind.BUDGET_TAG -> ReferenceKind.BUDGET_TAG
            LookupKind.LABEL -> ReferenceKind.LABEL
        }
        when (val found = resolve(ref, lookups)) {
            Resolution.Missing -> add(RuleListProblem.Broken(kind))
            is Resolution.Archived -> add(RuleListProblem.Broken(kind, found.item.name))
            Resolution.Unknown -> add(RuleListProblem.Unverifiable(kind))
            // As the evaluator: what the list says now, not what was stored when it was chosen.
            is Resolution.Current -> if (ref.kind == LookupKind.CATEGORY && !found.item.direction.suits(values.type)) {
                add(RuleListProblem.ClassificationNotForType)
            }
        }
    }
}.distinct()
