package skobkin.bankrobber.finance.rules

import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.transactions.Associations
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.PartialMoney
import skobkin.bankrobber.finance.transactions.Resolution
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.Side
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionLimits
import skobkin.bankrobber.finance.transactions.TransactionRefused
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.checkSelections
import skobkin.bankrobber.finance.transactions.checked
import skobkin.bankrobber.finance.transactions.issues
import skobkin.bankrobber.finance.transactions.occurrenceOf
import skobkin.bankrobber.finance.transactions.resolve
import skobkin.bankrobber.finance.transactions.snapshot
import skobkin.bankrobber.finance.transactions.suits
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import java.util.UUID

/** Exceeding one of these is an error: nothing is cut to fit. */
object EvaluationLimits {
    /** Characters of one source field. */
    const val FIELD = 10_000

    /** Of one pattern in one field. */
    const val MATCHES = 50
}

/** What keeps a rule from being used: its shape or one of its patterns. */
data class PatternFault(val place: RulePlace, val error: PatternError)

data class RuleFaults(val structure: List<RuleError>, val patterns: List<PatternFault>) {
    val isEmpty: Boolean get() = structure.isEmpty() && patterns.isEmpty()
}

internal class CompiledRule(
    val rule: Rule,
    /** The patterns of the [ConditionTest.PATTERN] conditions. */
    val conditions: Map<Condition, List<SafePattern>>,
    /** The texts of the other conditions as they are compared. */
    val texts: Map<Condition, List<String>>,
    /** For each read the pattern of each option; complete if there are no [faults]. */
    val reads: List<List<ReadPattern?>>,
    val faults: RuleFaults,
)

/** Rules made ready for evaluating any number of events. */
class CompiledRules private constructor(
    internal val rules: List<CompiledRule>,
    /** The institution of each rule that could not be read, null if that is not known either. */
    internal val unreadable: List<InstitutionId?>,
) {
    fun faults(id: RuleId): RuleFaults? = rules.find { it.rule.id == id }?.faults

    override fun toString(): String = "CompiledRules"

    companion object {
        fun of(rules: Collection<Rule>, unreadable: Collection<InstitutionId?> = emptyList()) =
            CompiledRules(rules.sortedBy { it.id.value }.map(::compile), unreadable.toList())

        private fun compile(rule: Rule): CompiledRule {
            val faults = ArrayList<PatternFault>()
            val conditions = HashMap<Condition, List<SafePattern>>()
            for ((negated, list) in listOf(false to rule.all, true to rule.none)) {
                list.forEachIndexed { index, condition ->
                    if (condition.test != ConditionTest.PATTERN) return@forEachIndexed
                    conditions[condition] = condition.texts.mapIndexedNotNull { at, text ->
                        when (val compiled = SafePattern.compile(normalizedText(text), !condition.caseSensitive)) {
                            is SafePattern.Compiled.Ready -> compiled.pattern
                            is SafePattern.Compiled.Refused -> {
                                val place = RulePlace.ConditionAt(negated, index, at)
                                faults += PatternFault(place, PatternError(compiled.problem.asPatternProblem()))
                                null
                            }
                        }
                    }
                }
            }
            val reads = rule.reads.mapIndexed { index, read ->
                read.options.mapIndexed { at, option ->
                    val compiled = compileRead(option.pattern, rule.currencyTokens.keys)
                    val place = RulePlace.ReadAt(index, at)
                    compiled.errors.forEach { faults += PatternFault(place, it) }
                    val beyond = rule.purpose == Purpose.ADDITION &&
                        compiled.pattern?.placeholders.orEmpty().any { it.isMoney || it.isName }
                    if (beyond) {
                        faults += PatternFault(place, PatternError(PatternProblem.PLACEHOLDER_NOT_FOR_PURPOSE))
                    }
                    compiled.pattern
                }
            }
            val texts = (rule.all + rule.none).filter { it.test != ConditionTest.PATTERN }
                .associateWith { condition -> condition.texts.map { spaced(normalizedText(it)) } }
            return CompiledRule(rule, conditions, texts, reads, RuleFaults(structureErrors(rule), faults))
        }
    }
}

/**
 * What [rules] make of [event]. The result depends on nothing but the arguments, and not on the order of
 * the rules. [checkpoint] runs between searches and rules and may throw to cancel.
 *
 * [catalogComplete] is false if the catalog has records that cannot be read: a name could then look
 * unique although it is not.
 */
fun evaluate(
    event: CapturedEvent,
    rules: CompiledRules,
    catalog: FinanceCatalog,
    catalogComplete: Boolean,
    lookups: LookupState,
    checkpoint: () -> Unit = {},
): Evaluation {
    if (event.type == EventType.REMOVED) return Evaluation(Outcome.SKIPPED, skipped = SkipReason.REMOVAL)
    if (event.isGroupSummary) return Evaluation(Outcome.SKIPPED, skipped = SkipReason.GROUP_SUMMARY)
    return try {
        Run(event, rules, catalog, lookups, checkpoint).evaluate(catalogComplete)
    } catch (failure: Failure) {
        Evaluation(Outcome.ERROR, unused = failure.unused, error = failure.reason)
    }
}

internal class Failure(val reason: ErrorReason, val unused: List<UnusedRule> = emptyList()) : RuntimeException()

internal val MONEY = listOf(Value.BOOKED, Value.ORIGINAL, Value.RECEIVED)
private val CLASSIFICATIONS = listOf(Value.PAYEE, Value.CATEGORY, Value.BUDGET_TAG, Value.LABELS)

private fun sortKey(ref: LookupRef) = "${ref.source}\u0000${ref.owner}\u0000${ref.externalId}"

/** The values of one institution. */
private class Draft(
    val type: TransactionType?,
    val settlement: Settlement?,
    val primary: Side,
    val destination: Side,
    val original: PartialMoney,
    val merchant: String?,
    val description: String?,
    val payee: LookupRef?,
    val category: LookupRef?,
    val budgetTag: LookupRef?,
    val labels: List<LookupRef>,
    val origins: Map<Value, List<Origin>>,
)

private class Run(
    private val event: CapturedEvent,
    private val compiled: CompiledRules,
    private val catalog: FinanceCatalog,
    private val lookups: LookupState,
    private val checkpoint: () -> Unit,
) {
    private val budget = MatchBudget()
    private val reader = Reader(catalog, budget, checkpoint, ::source)
    private val sources = HashMap<SourceField, SourceText?>()
    private val codes: Map<String, CurrencyId> = catalog.currencies.values.associate { it.code to it.id }
    private val open = ArrayList<OpenPoint>()

    private fun source(field: SourceField): SourceText? = sources.getOrPut(field) {
        SourceText.raw(field, event)?.let { SourceText.of(field, it) }
    }

    fun evaluate(catalogComplete: Boolean): Evaluation {
        if (!catalogComplete) throw Failure(ErrorReason.INCOMPLETE_CATALOG)
        val linked = catalog.institutions.values.filter { event.packageName in it.packages }.map { it.id }
        // An ID that names no institution may be damaged, so it says nothing about where the rule belongs.
        if (compiled.unreadable.any { it !in catalog.institutions || it in linked }) {
            throw Failure(ErrorReason.UNREADABLE_RULE)
        }

        val ofApp = compiled.rules.filter { it.rule.packageName == event.packageName }
        val invalid = ofApp.filter { it.rule.enabled && !it.faults.isEmpty }
        if (invalid.isNotEmpty()) {
            throw Failure(ErrorReason.INVALID_RULE, invalid.map { UnusedRule(it.rule.id, UnusedReason.INVALID) })
        }
        if (ofApp.groupBy { it.rule.institutionId }.any { it.value.size > RuleLimits.RULES_PER_SOURCE }) {
            throw Failure(ErrorReason.TOO_MANY_RULES)
        }
        val unused = ArrayList<UnusedRule>()
        val scope = ofApp.filter { candidate ->
            val rule = candidate.rule
            val institution = catalog.institutions[rule.institutionId]
            val reason = when {
                !rule.enabled -> UnusedReason.DISABLED
                institution == null -> UnusedReason.INSTITUTION_MISSING
                institution.archived -> UnusedReason.INSTITUTION_ARCHIVED
                event.packageName !in institution.packages -> UnusedReason.NOT_LINKED
                else -> null
            }
            if (reason != null) unused += UnusedRule(rule.id, reason)
            reason == null
        }
        checkLengths(scope)

        fun matching(purpose: Purpose) = scope.filter { it.rule.purpose == purpose }.filter { candidate ->
            checkpoint()
            holds(candidate, null).also {
                if (!it) unused += UnusedRule(candidate.rule.id, UnusedReason.CONDITIONS_NOT_MET)
            }
        }
        val exclusions = matching(Purpose.EXCLUSION)
        val operations = matching(Purpose.OPERATION)
        val excluding = exclusions.map { it.rule.id }
        val excludedInstitutions = exclusions.map { it.rule.institutionId }.toSet()
        val remaining = operations.filter { it.rule.institutionId !in excludedInstitutions }
        val recognized = remaining.map { it.rule.institutionId }.toSet()
        val additions = scope.filter { it.rule.purpose == Purpose.ADDITION }
        for (addition in additions.filter { it.rule.institutionId !in recognized }) {
            val excluded = addition.rule.institutionId in excludedInstitutions
            unused += UnusedRule(addition.rule.id, if (excluded) UnusedReason.EXCLUDED else UnusedReason.NO_OPERATION)
        }

        fun nothing(outcome: Outcome) = Evaluation(
            outcome,
            matched = operations.map { it.rule.id },
            excluding = excluding,
            unused = unused.sortedBy { it.rule.value },
        )
        if (exclusions.isNotEmpty() && remaining.isEmpty()) return nothing(Outcome.EXCLUDED)
        if (remaining.isEmpty()) return nothing(Outcome.UNMATCHED)
        if (exclusions.isNotEmpty()) {
            open += OpenPoint(Reason.EXCLUDED_BY_OTHER_INSTITUTION, rules = excluding)
            operations.filter { it !in remaining }.forEach { unused += UnusedRule(it.rule.id, UnusedReason.EXCLUDED) }
        }

        val matched = remaining.map { it.rule.id }.toMutableList()
        val drafts = remaining.groupBy { it.rule.institutionId }.toSortedMap(compareBy { it.value })
            .map { (institution, rules) ->
                draft(institution, rules, additions.filter { it.rule.institutionId == institution }, matched, unused)
            }
        if (drafts.size > 1) open += OpenPoint(Reason.TWO_INSTITUTIONS)
        return finish(
            merged(drafts),
            matched.sortedBy { it.value },
            excluding,
            unused.sortedBy { it.rule.value },
        )
    }

    private fun checkLengths(scope: List<CompiledRule>) {
        val fields = scope.flatMapTo(HashSet()) { candidate ->
            val rule = candidate.rule
            (rule.all + rule.none).flatMap { it.fields } + rule.reads.flatMap { it.fields }
        }
        for (field in fields) {
            val parts = SourceText.raw(field, event) ?: continue
            if (parts.sumOf { it.length.toLong() + 1 } - 1 > EvaluationLimits.FIELD) {
                throw Failure(ErrorReason.TEXT_TOO_LONG)
            }
        }
    }

    // Conditions.

    /** With [doubtful] a shop was found, but not which one: nothing that depends on it can be told then. */
    private fun holds(candidate: CompiledRule, merchant: SourceText?, doubtful: Boolean = false): Boolean {
        fun untold(condition: Condition) = doubtful && SourceField.FOUND_MERCHANT in condition.fields
        fun test(condition: Condition): Boolean {
            val texts = condition.fields.sorted().mapNotNull {
                if (it == SourceField.FOUND_MERCHANT) merchant else source(it)
            }
            val ignoreCase = !condition.caseSensitive
            return when (condition.test) {
                ConditionTest.PRESENT -> texts.any { it.hasText }
                ConditionTest.ABSENT -> !untold(condition) && texts.none { it.hasText }
                ConditionTest.PATTERN -> texts.any { text ->
                    candidate.conditions.getValue(condition).any {
                        it.occurs(text.text, budget, checkpoint) ?: throw Failure(ErrorReason.TOO_MUCH_WORK)
                    }
                }
                ConditionTest.EQUALS, ConditionTest.CONTAINS, ConditionTest.STARTS_WITH -> texts.any { source ->
                    candidate.texts.getValue(condition).any { wanted ->
                        // The edges of a text count as a space.
                        val text = source.compared
                        when (condition.test) {
                            ConditionTest.EQUALS -> text.equals(wanted.trim(), ignoreCase)
                            ConditionTest.STARTS_WITH -> "$text ".startsWith(wanted.trimStart(), ignoreCase)
                            else -> " $text ".contains(wanted, ignoreCase)
                        }
                    }
                }
            }
        }
        return candidate.rule.all.all(::test) &&
            candidate.rule.none.none { test(it) || untold(it) && it.test != ConditionTest.ABSENT }
    }

    /** Of an addition: first those that do not look at the found shop, then those that do and may read one too. */
    private fun turn(addition: CompiledRule): Int {
        val rule = addition.rule
        val fields = (rule.all + rule.none).flatMap { it.fields } + rule.reads.flatMap { it.fields }
        return when {
            SourceField.FOUND_MERCHANT !in fields -> 0
            addition.reads.flatten().any { Placeholder.MERCHANT in it?.placeholders.orEmpty() } -> 1
            else -> 2
        }
    }

    private fun moneyRules(rule: Rule) =
        MoneyRules(rule.currencyTokens, codes, rule.numbers, rule.assumedCurrency, rule.signGivesType)

    // What the rule says by itself, and whether what it refers to is still there.

    private fun usableAccount(id: AccountId, institution: InstitutionId): Account? =
        catalog.accounts[id]?.takeIf { it.institutionId == institution && !catalog.isArchived(it) }

    private fun usableCard(id: CardId, institution: InstitutionId): Boolean =
        catalog.cards[id]?.let { it.institutionId == institution && !catalog.isArchived(it) } == true

    private fun checkReferences(rule: Rule) {
        fun broken(place: Value?) {
            open += OpenPoint(Reason.BROKEN_REFERENCE, place, rules = listOf(rule.id))
        }
        fun account(id: AccountId?, value: Value) {
            if (id != null && usableAccount(id, rule.institutionId) == null) broken(value)
        }
        val values = rule.values
        account(values.account, Value.ACCOUNT)
        account(values.toAccount, Value.TO_ACCOUNT)
        if (values.card?.let { usableCard(it, rule.institutionId) } == false) broken(Value.CARD)
        if (values.toCard?.let { usableCard(it, rule.institutionId) } == false) broken(Value.TO_CARD)
        for (default in rule.defaults) {
            val value = if (default.role == SideRole.PRIMARY) Value.ACCOUNT else Value.TO_ACCOUNT
            account(default.accountId, value)
            account(default.onlyIfDestination, Value.TO_ACCOUNT)
        }
        val currencies = rule.currencyTokens.values + listOfNotNull(rule.assumedCurrency) +
            rule.reads.flatMap { read -> read.options.mapNotNull { it.onlyBookedIn } }
        if (currencies.any { it !in catalog.currencies }) broken(null)
    }

    private fun fixed(rule: Rule): List<Claim> = buildList {
        val values = rule.values
        val origin = Origin(rule.id, OriginKind.RULE)
        fun claim(value: Value, candidate: Candidate, fault: Reason? = null) {
            add(Claim(value, origin, listOf(candidate), fault))
        }
        values.type?.let { claim(Value.TYPE, Candidate.OfType(it)) }
        values.settlement?.let { claim(Value.SETTLEMENT, Candidate.OfSettlement(it)) }
        for ((value, id) in listOf(Value.ACCOUNT to values.account, Value.TO_ACCOUNT to values.toAccount)) {
            if (id == null) continue
            val gone = usableAccount(id, rule.institutionId) == null
            claim(value, Candidate.OfAccount(id), Reason.BROKEN_REFERENCE.takeIf { gone })
        }
        for ((value, id) in listOf(Value.CARD to values.card, Value.TO_CARD to values.toCard)) {
            if (id == null) continue
            claim(value, Candidate.OfCard(id), Reason.BROKEN_REFERENCE.takeIf { !usableCard(id, rule.institutionId) })
        }
        values.description?.let { claim(Value.DESCRIPTION, Candidate.Text(it)) }
        for ((value, ref) in listOf(
            Value.PAYEE to values.payee,
            Value.CATEGORY to values.category,
            Value.BUDGET_TAG to values.budgetTag,
        )) {
            if (ref == null) continue
            val (current, fault) = current(ref)
            val listed = origin.copy(lastKnownList = fault == null && lookups !is LookupState.Available)
            add(Claim(value, listed, listOf(Candidate.Item(current)), fault))
        }
        if (values.labels.isNotEmpty()) {
            val labels = values.labels.map(::current)
            val fault = labels.firstNotNullOfOrNull { it.second }
            val listed = origin.copy(lastKnownList = fault == null && lookups !is LookupState.Available)
            val refs = labels.map { it.first }.sortedBy(::sortKey)
            add(Claim(Value.LABELS, listed, listOf(Candidate.Labels(refs)), fault))
        }
    }

    /** [ref] as its list has it now, or why it cannot be used. */
    private fun current(ref: LookupRef): Pair<LookupRef, Reason?> = when (val found = resolve(ref, lookups)) {
        is Resolution.Current -> lookups.snapshot!!.ref(found.item) to null
        is Resolution.Archived -> ref to Reason.ARCHIVED_CLASSIFICATION
        Resolution.Missing -> ref to Reason.MISSING_CLASSIFICATION
        Resolution.Unknown -> ref to Reason.UNVERIFIABLE_CLASSIFICATION
    }

    // Combining.

    /** Where the raw texts of [claims] stand. */
    private fun places(claims: List<Claim>): List<Fragment> =
        claims.filterNot { it.raw.isNullOrBlank() }.flatMap { it.origin.fragments }.distinct()

    /** The one thing all [claims] about a value say; null with an open point if they do not. */
    private fun agreed(claims: List<Claim>): Candidate? {
        if (claims.isEmpty()) return null
        val value = claims.first().value
        val candidates = claims.flatMap { it.candidates }.distinct()
        val failed = claims.filter { it.fault != null }
        if (failed.isNotEmpty()) {
            failed.groupBy { it.fault!! to it.numberFault }.forEach { (kind, same) ->
                open += OpenPoint(
                    kind.first,
                    value,
                    candidates,
                    same.mapNotNull { it.raw }.distinct(),
                    same.map { it.origin.rule }.distinct(),
                    fault = kind.second,
                    places = places(same),
                )
            }
            return null
        }
        if (candidates.size > 1) {
            val rules = claims.map { it.origin.rule }.distinct()
            open += OpenPoint(Reason.CONFLICT, value, candidates, rules = rules, places = places(claims))
            return null
        }
        return candidates.single()
    }

    /** Why the amounts cannot be taken together, whatever each of them says. */
    private fun apart(claims: List<Claim>): Reason? {
        if (claims.any { it.beyond }) return Reason.SEVERAL_OPERATIONS
        val places = claims.mapNotNull { claim -> claim.place?.let { claim.value to it } }
        val several = places.any { (value, place) ->
            places.any { (otherValue, other) ->
                place.field == other.field &&
                    (place.to <= other.from || value == otherValue && place.number != other.number)
            }
        }
        if (several) return Reason.SEVERAL_OPERATIONS
        val values = claims.map { it.value }.toSet()
        val byRule = claims.groupBy { it.origin.rule }.values
        return Reason.MONEY_FROM_SEVERAL_RULES.takeIf {
            claims.isNotEmpty() && byRule.none { own -> own.map { it.value }.toSet() == values }
        }
    }

    // Accounts, defaults and amounts for one institution.

    private fun draft(
        institution: InstitutionId,
        operations: List<CompiledRule>,
        additions: List<CompiledRule>,
        matched: MutableList<RuleId>,
        unused: MutableList<UnusedRule>,
    ): Draft {
        val claims = ArrayList<Claim>()
        val anything = ArrayList<Anything>()
        fun amounts() = claims.filter { it.value in MONEY && !it.beyond }.flatMap { it.origin.fragments }
        fun read(candidate: CompiledRule, merchant: SourceText?, amounts: List<Fragment>) {
            checkpoint()
            checkReferences(candidate.rule)
            claims += fixed(candidate.rule)
            claims += reader.read(candidate, moneyRules(candidate.rule), merchant, amounts, anything)
        }
        // A rule that reads no amount itself may have those of the others in its texts.
        val (withMoney, withoutMoney) = operations.partition { candidate ->
            candidate.reads.flatten().any { pattern -> pattern?.placeholders.orEmpty().any { it.isMoney } }
        }
        for (candidate in withMoney) read(candidate, null, emptyList())
        val ofOperations = amounts()
        for (candidate in withoutMoney) read(candidate, null, ofOperations)

        // An addition can be what reads the shop, so those that look at it have their turn behind that one.
        for (sameTurn in additions.groupBy(::turn).toSortedMap().values) {
            val merchants = claims.filter { it.value == Value.MERCHANT }
            val merchant = merchants.takeIf { list -> list.all { it.fault == null } }
                ?.flatMap { it.candidates }?.distinct()?.singleOrNull() as Candidate.Text?
            val found = merchant?.let { SourceText.of(SourceField.FOUND_MERCHANT, listOf(it.text)) }
            for (candidate in sameTurn) {
                checkpoint()
                if (!holds(candidate, found, doubtful = merchants.isNotEmpty() && found == null)) {
                    unused += UnusedRule(candidate.rule.id, UnusedReason.CONDITIONS_NOT_MET)
                    continue
                }
                matched += candidate.rule.id
                read(candidate, found, ofOperations)
            }
        }

        val by = claims.groupBy { it.value }
        fun of(value: Value) = by[value].orEmpty()
        val origins = HashMap<Value, List<Origin>>()
        fun settled(value: Value): Candidate? = agreed(of(value))?.also { agreed ->
            origins[value] = of(value).filter { agreed in it.candidates }.map { it.origin }.distinct()
        }

        val type = (settled(Value.TYPE) as Candidate.OfType?)?.type
        val settlement = (settled(Value.SETTLEMENT) as Candidate.OfSettlement?)?.settlement
        val moneyClaims = MONEY.flatMap(::of)
        val apart = apart(moneyClaims)
        val money = HashMap<Value, Candidate.Amount>()
        if (apart == null) {
            MONEY.forEach { value -> (settled(value) as Candidate.Amount?)?.let { money[value] = it } }
        } else {
            for (value in MONEY) {
                val own = of(value)
                if (own.isEmpty()) continue
                open += OpenPoint(
                    apart,
                    value,
                    own.flatMap { it.candidates }.distinct(),
                    own.mapNotNull { it.written }.distinct(),
                    own.map { it.origin.rule }.distinct(),
                    places = places(own),
                )
            }
        }
        // All rules have read by now. One point, also for what several fields or rules say.
        // What a hit reads is where it says; an amount that is only beyond has no number there.
        val read = claims.filter { it.value in MONEY && it.stated != null }.flatMap { it.origin.fragments }
        val additional = reader.additional(anything, read)
        if (additional.isNotEmpty()) {
            open += OpenPoint(
                Reason.ADDITIONAL_AMOUNT,
                raw = additional.flatMap { it.raw }.distinct(),
                rules = additional.flatMap { it.rules }.distinct(),
                places = additional.flatMap { it.places }.distinct(),
            )
        }
        /** The currencies the text gives an amount, also one that cannot be used. */
        fun written(value: Value): Set<CurrencyId> =
            of(value).flatMap { it.candidates }.mapNotNullTo(HashSet()) { (it as Candidate.Amount).currencyId }

        // Accounts and cards of both sides.
        val cards = HashMap<SideRole, CardId>()
        val accounts = HashMap<SideRole, AccountId>()
        val claimed = HashSet<SideRole>()
        for ((role, account, card, amount) in SIDES) {
            if (of(account).isNotEmpty() || of(card).isNotEmpty()) claimed += role
            val cardId = (settled(card) as Candidate.OfCard?)?.id
            cardId?.let { cards[role] = it }
            (settled(account) as Candidate.OfAccount?)?.let { accounts[role] = it.id }
            // An account from the card, never chosen by the original currency.
            if (cardId == null || of(account).isNotEmpty()) continue
            val currencies = written(amount)
            val linked = catalog.cards.getValue(cardId).accountIds
                .mapNotNull { usableAccount(it, institution) }
                .filter { currencies.isEmpty() || it.currencyId in currencies }
                .sortedBy { it.id.value }
            val only = linked.singleOrNull()
            if (only == null) {
                open += OpenPoint(Reason.NOT_ONE_ACCOUNT_FOR_CARD, account, linked.map { Candidate.OfAccount(it.id) })
            } else {
                accounts[role] = only.id
                origins[account] = origins[card].orEmpty().map { it.copy(kind = OriginKind.CARD) }
            }
        }

        // Defaults, the destination first, as a default of the source may depend on it.
        if (type != null) {
            for ((role, account, _, amount) in SIDES.asReversed()) {
                if (role in claimed || role == SideRole.DESTINATION && type != TransactionType.TRANSFER) continue
                val applicable = operations.flatMap { candidate ->
                    candidate.rule.defaults
                        .filter { it.role == role }
                        .filter { default ->
                            default.onlyIfDestination == null ||
                                default.onlyIfDestination == accounts[SideRole.DESTINATION]
                        }
                        .map { candidate.rule.id to it.accountId }
                }
                val ids = applicable.map { it.second }.distinct().sortedBy { it.value }
                if (ids.size > 1) {
                    open += OpenPoint(Reason.CONFLICTING_DEFAULTS, account, ids.map { Candidate.OfAccount(it) })
                    continue
                }
                val chosen = ids.singleOrNull()?.let { usableAccount(it, institution) } ?: continue
                if (written(amount).any { it != chosen.currencyId }) {
                    val candidates = listOf(Candidate.OfAccount(chosen.id))
                    open += OpenPoint(Reason.DEFAULT_IN_OTHER_CURRENCY, account, candidates)
                    continue
                }
                accounts[role] = chosen.id
                origins[account] = applicable.map { Origin(it.first, OriginKind.DEFAULT) }.distinct()
            }
        }

        // One amount for both sides of a transfer in one currency.
        val sides = listOf(SideRole.PRIMARY, SideRole.DESTINATION).map { accounts[it]?.let(catalog.accounts::get) }
        if (type == TransactionType.TRANSFER && sides.all { it != null } && sides[0]!!.id != sides[1]!!.id) {
            for ((from, to) in listOf(Value.BOOKED to Value.RECEIVED, Value.RECEIVED to Value.BOOKED)) {
                val amount = money[from] ?: continue
                if (of(to).isNotEmpty() || sides.any { it!!.currencyId != amount.currencyId }) continue
                val allowing = operations.map { it.rule }.filter { it.sameAmountOnBothSides }.map { it.id }.toSet()
                val source = of(from).map { it.origin.rule }.firstOrNull { it in allowing } ?: continue
                money[to] = amount
                origins[to] = listOf(Origin(source, OriginKind.COPIED, origins[from].orEmpty().flatMap { it.fragments }))
            }
        }

        // What does not go together is left out.
        fun leftOut(reason: Reason, value: Value, candidates: List<Candidate> = emptyList()) {
            open += OpenPoint(reason, value, candidates)
            origins.remove(value)
        }
        for ((role, account, card, amount) in SIDES) {
            val chosen = accounts[role]?.let(catalog.accounts::get) ?: continue
            // A copied amount has no text of its own.
            val currencies = written(amount) + listOfNotNull(money[amount]?.currencyId)
            if (currencies.any { it != chosen.currencyId }) {
                accounts.remove(role)
                leftOut(Reason.ACCOUNT_IN_OTHER_CURRENCY, account, listOf(Candidate.OfAccount(chosen.id)))
                continue
            }
            val cardId = cards[role] ?: continue
            if (chosen.id !in catalog.cards.getValue(cardId).accountIds) {
                accounts.remove(role)
                cards.remove(role)
                leftOut(Reason.CARD_NOT_LINKED, account, listOf(Candidate.OfAccount(chosen.id)))
                leftOut(Reason.CARD_NOT_LINKED, card, listOf(Candidate.OfCard(cardId)))
            }
        }
        if (type != TransactionType.TRANSFER) {
            for (value in listOf(Value.TO_ACCOUNT, Value.TO_CARD, Value.RECEIVED)) {
                if (of(value).isNotEmpty()) leftOut(Reason.NOT_A_TRANSFER, value)
            }
            accounts.remove(SideRole.DESTINATION)
            cards.remove(SideRole.DESTINATION)
            money.remove(Value.RECEIVED)
        }
        val both = accounts[SideRole.PRIMARY]
        if (both != null && both == accounts[SideRole.DESTINATION]) {
            accounts.clear()
            leftOut(Reason.SAME_ACCOUNT, Value.ACCOUNT, listOf(Candidate.OfAccount(both)))
            leftOut(Reason.SAME_ACCOUNT, Value.TO_ACCOUNT, listOf(Candidate.OfAccount(both)))
        }

        fun limited(value: Value, limit: Int): String? {
            val text = (settled(value) as Candidate.Text?)?.text ?: return null
            if (text.length <= limit) return text
            leftOut(Reason.TEXT_TOO_LONG, value)
            return null
        }
        val classified = CLASSIFICATIONS.associateWith(::settled).toMutableMap()
        for (value in CLASSIFICATIONS) {
            if (type == TransactionType.TRANSFER && of(value).isNotEmpty()) {
                leftOut(Reason.CLASSIFIED_TRANSFER, value)
                classified[value] = null
            }
        }
        var category = (classified[Value.CATEGORY] as Candidate.Item?)?.ref
        if (category != null && !category.direction.suits(type)) {
            leftOut(Reason.CATEGORY_DIRECTION, Value.CATEGORY, listOf(Candidate.Item(category)))
            category = null
        }

        fun side(role: SideRole, value: Value): Side {
            val accountId = accounts[role]
            val amount = money[value]
            val currency = amount?.currencyId ?: accountId?.let { catalog.accounts.getValue(it).currencyId }
            return Side(accountId, cards[role], PartialMoney(amount?.amount, currency))
        }
        val original = money[Value.ORIGINAL]
        return Draft(
            type = type,
            settlement = settlement,
            primary = side(SideRole.PRIMARY, Value.BOOKED),
            destination = side(SideRole.DESTINATION, Value.RECEIVED),
            original = PartialMoney(original?.amount, original?.currencyId),
            merchant = limited(Value.MERCHANT, TransactionLimits.MERCHANT),
            description = limited(Value.DESCRIPTION, TransactionLimits.DESCRIPTION),
            payee = (classified[Value.PAYEE] as Candidate.Item?)?.ref,
            category = category,
            budgetTag = (classified[Value.BUDGET_TAG] as Candidate.Item?)?.ref,
            labels = (classified[Value.LABELS] as Candidate.Labels?)?.refs.orEmpty(),
            origins = origins,
        )
    }

    /** Of two institutions only what both say is kept, and nothing is filled across them. */
    private fun merged(drafts: List<Draft>): Draft {
        drafts.singleOrNull()?.let { return it }
        fun <T> same(of: (Draft) -> T): T? = drafts.map(of).distinct().singleOrNull()
        fun side(of: (Draft) -> Side) = Side(
            same { of(it).accountId },
            same { of(it).cardId },
            same { of(it).money } ?: PartialMoney.NONE,
        )
        return Draft(
            type = same { it.type },
            settlement = same { it.settlement },
            primary = side { it.primary },
            destination = side { it.destination },
            original = same { it.original } ?: PartialMoney.NONE,
            merchant = same { it.merchant },
            description = same { it.description },
            payee = same { it.payee },
            category = same { it.category },
            budgetTag = same { it.budgetTag },
            labels = same { it.labels }.orEmpty(),
            origins = drafts.flatMap { it.origins.entries }.groupBy({ it.key }, { it.value })
                .mapValues { (_, lists) -> lists.flatten().distinct() },
        )
    }

    // The checks of a transaction.

    private fun finish(
        draft: Draft,
        matched: List<RuleId>,
        excluding: List<RuleId>,
        unused: List<UnusedRule>,
    ): Evaluation {
        val proposal = try {
            checked(
                Transaction(
                    id = TransactionId(UUID.nameUUIDFromBytes("rules:${event.id}".toByteArray()).toString()),
                    type = draft.type,
                    occurrence = occurrenceOf(event),
                    createdAt = event.capturedAt,
                    editedAt = event.capturedAt,
                    review = Review.DRAFT,
                    settlement = draft.settlement ?: Settlement.UNKNOWN,
                    primary = draft.primary,
                    destination = draft.destination,
                    original = draft.original,
                    merchant = draft.merchant,
                    description = draft.description,
                    payee = draft.payee,
                    category = draft.category,
                    budgetTag = draft.budgetTag,
                    labels = draft.labels,
                ),
                catalog,
            )
        } catch (_: TransactionRefused) {
            throw Failure(ErrorReason.REFUSED)
        }
        issues(proposal, catalog).forEach { open += OpenPoint(Reason.ISSUE, issue = it) }
        if (checkSelections(proposal, Associations.of(), catalog).isNotEmpty()) throw Failure(ErrorReason.REFUSED)
        return Evaluation(
            if (open.isEmpty()) Outcome.COMPLETE else Outcome.REVIEW,
            proposal,
            draft.origins.filterKeys { proposal.holds(it) },
            open.distinct(),
            matched,
            excluding,
            unused,
        )
    }

    private fun Transaction.holds(value: Value): Boolean = when (value) {
        Value.TYPE -> type != null
        Value.SETTLEMENT -> settlement != Settlement.UNKNOWN
        Value.BOOKED -> primary.money.amount != null
        Value.RECEIVED -> destination.money.amount != null
        Value.ORIGINAL -> original.amount != null
        Value.ACCOUNT -> primary.accountId != null
        Value.CARD -> primary.cardId != null
        Value.TO_ACCOUNT -> destination.accountId != null
        Value.TO_CARD -> destination.cardId != null
        Value.MERCHANT -> merchant != null
        Value.DESCRIPTION -> description != null
        Value.PAYEE -> payee != null
        Value.CATEGORY -> category != null
        Value.BUDGET_TAG -> budgetTag != null
        Value.LABELS -> labels.isNotEmpty()
    }

    private data class SideValues(val role: SideRole, val account: Value, val card: Value, val amount: Value)

    private companion object {
        val SIDES = listOf(
            SideValues(SideRole.PRIMARY, Value.ACCOUNT, Value.CARD, Value.BOOKED),
            SideValues(SideRole.DESTINATION, Value.TO_ACCOUNT, Value.TO_CARD, Value.RECEIVED),
        )
    }
}
