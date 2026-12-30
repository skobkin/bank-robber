package skobkin.bankrobber.ui.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Test
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.finance.transactions.CategoryDirection
import skobkin.bankrobber.finance.transactions.LookupItem
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.finance.transactions.LookupSnapshot
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.StoredRule
import skobkin.bankrobber.storage.UnreadableRule

class RuleListTest {
    private val gone = InstitutionId.random()

    private fun list(
        state: RulesState.Ready,
        only: InstitutionId? = null,
        catalog: FinanceCatalog = Bank.catalog,
        lookups: LookupState = LookupState.NotConfigured,
    ) = ruleList(state, catalog, lookups, only)

    private fun stored(vararg rules: Rule) =
        RulesState.Ready(rules.map { StoredRule(it, 1) })

    private fun problems(
        rule: Rule,
        catalog: FinanceCatalog = Bank.catalog,
        lookups: LookupState = LookupState.NotConfigured,
    ) = list(stored(rule), catalog = catalog, lookups = lookups).groups.single().rules.single().problems

    @Test
    fun rulesAreGroupedByInstitutionAndAppAndListedByName() {
        val second = Bank.rule("Pay {booked}", number = 1).copy(name = "Withdrawal")
        val first = Bank.rule("Pay {booked}", number = 2).copy(name = "card purchase")
        val otherApp = first.copy(id = Bank.ruleId(3), packageName = "com.example.wallet")
        val otherBank = Bank.rule("Pay {booked}", number = 4, institution = Bank.other)

        val groups = list(stored(second, otherBank, first, otherApp)).groups

        assertEquals(
            listOf(
                "Example Bank" to Bank.APP,
                "Example Bank" to "com.example.wallet",
                "Other Bank" to Bank.APP,
            ),
            groups.map { it.institutionName to it.packageName },
        )
        assertEquals(listOf("card purchase", "Withdrawal"), groups.first().rules.map { it.stored.rule.name })
    }

    @Test
    fun lettersWithAnAccentAreListedWhereTheOtherListsHaveThem() {
        val renamed = Bank.catalog.institutions.getValue(Bank.other).copy(name = "Écho Bank")
        val catalog = Bank.catalog.copy(institutions = Bank.catalog.institutions + (Bank.other to renamed))
        val rules = listOf("Zoo", "École", "Elan").mapIndexed { index, name ->
            Bank.rule("Pay {booked}", number = index + 1).copy(name = name)
        }
        val otherBank = Bank.rule("Pay {booked}", number = 4, institution = Bank.other)

        val groups = list(stored(*rules.toTypedArray(), otherBank), catalog = catalog).groups

        assertEquals(listOf("Écho Bank", "Example Bank"), groups.map { it.institutionName })
        assertEquals(listOf("École", "Elan", "Zoo"), groups.last().rules.map { it.stored.rule.name })
    }

    @Test
    fun aSoundRuleHasNoProblems() {
        assertEquals(emptyList<RuleListProblem>(), problems(Bank.rule("Pay {booked}")))
    }

    @Test
    fun anUnlinkedAppAnArchivedAndAMissingInstitutionAreNamed() {
        val rule = Bank.rule("Pay {booked}", institution = Bank.other, values = Values())
        assertEquals(listOf(RuleListProblem.NotLinked), problems(rule))

        val archived = Bank.catalog.setInstitutionArchived(Bank.other, true)
        assertEquals(
            listOf(RuleListProblem.ArchivedInstitution, RuleListProblem.NotLinked),
            problems(rule, archived),
        )

        assertEquals(
            listOf(RuleListProblem.Broken(ReferenceKind.INSTITUTION)),
            problems(rule.copy(institutionId = gone)),
        )
    }

    @Test
    fun brokenReferencesSayToWhat() {
        val catalog = Bank.catalog.setAccountArchived(Bank.black, true)
        val rule = Bank.rule(
            "Pay {booked}",
            values = Values(type = TransactionType.EXPENSE, account = Bank.black, card = Bank.mir),
        ).copy(assumedCurrency = CurrencyId.random())

        assertEquals(
            listOf(
                RuleListProblem.Broken(ReferenceKind.ACCOUNT, "Black"),
                RuleListProblem.NoUsableAccount("MIR"),
                RuleListProblem.Broken(ReferenceKind.CURRENCY),
            ),
            problems(rule, catalog),
        )
        assertEquals(
            listOf(
                RuleListProblem.Broken(ReferenceKind.ACCOUNT),
                RuleListProblem.Broken(ReferenceKind.CARD),
                RuleListProblem.Broken(ReferenceKind.CURRENCY),
            ),
            problems(rule, Bank.catalog.copy(accounts = emptyMap(), cards = emptyMap())),
        )
    }

    @Test
    fun anAccountOrCardOfAnotherInstitutionIsSaidToBeOne() {
        val values = Values(type = TransactionType.EXPENSE, account = Bank.elsewhere)

        assertEquals(
            listOf(RuleListProblem.OtherInstitution(ReferenceKind.ACCOUNT, "Elsewhere")),
            problems(Bank.rule("Pay {booked}", values = values)),
        )
        assertEquals(
            listOf(RuleListProblem.OtherInstitution(ReferenceKind.CARD, "MIR")),
            problems(Bank.rule("Pay {booked}", values = Values(card = Bank.mir), institution = Bank.other))
                .filterNot { it == RuleListProblem.NotLinked },
        )
        assertEquals(
            listOf(RuleListProblem.OtherInstitution(ReferenceKind.ACCOUNT, "Elsewhere")),
            problems(
                Bank.rule("Pay {booked}", values = Values())
                    .copy(defaults = listOf(Bank.default(Bank.black, onlyIfDestination = Bank.elsewhere))),
            ),
        )
    }

    @Test
    fun fixedValuesThatNeverGoTogetherAreReported() {
        val unlinked = Values(type = TransactionType.EXPENSE, account = Bank.gold, card = Bank.mir)
        assertEquals(listOf(RuleListProblem.CardNotLinked), problems(Bank.rule("Pay {booked}", values = unlinked)))

        val same = Values(type = TransactionType.TRANSFER, account = Bank.black, toAccount = Bank.black)
        assertEquals(listOf(RuleListProblem.SameAccount), problems(Bank.rule("Pay {booked}", values = same)))

        val ref = LookupRef("example", LookupKind.CATEGORY, null, "1", "Salary", CategoryDirection.INCOME)
        val item = LookupItem(LookupKind.CATEGORY, null, "1", "Salary", direction = CategoryDirection.INCOME)
        val lists = LookupState.Available(LookupSnapshot("example", listOf(item)))
        for (type in listOf(TransactionType.EXPENSE, TransactionType.TRANSFER)) {
            val rule = Bank.rule("Pay {booked}", values = Values(type = type, category = ref))
            assertEquals(listOf(RuleListProblem.ClassificationNotForType), problems(rule, lookups = lists))
        }
    }

    @Test
    fun aCardWithoutAUsableAccountIsReported() {
        val rule = Bank.rule("Pay {booked}", values = Values(card = Bank.mir))
        val problem = listOf(RuleListProblem.NoUsableAccount("MIR"))

        assertEquals(problem, problems(rule, Bank.catalog.setAccountArchived(Bank.black, true)))
        assertEquals(problem, problems(rule, Bank.catalog.copy(accounts = Bank.catalog.accounts - Bank.black)))
        val moved = Bank.catalog.accounts.getValue(Bank.black).copy(institutionId = Bank.other)
        assertEquals(problem, problems(rule, Bank.catalog.copy(accounts = Bank.catalog.accounts + (Bank.black to moved))))
    }

    @Test
    fun whetherACategoryFitsIsJudgedByTheCurrentList() {
        fun problemsWith(stored: CategoryDirection, current: CategoryDirection): List<RuleListProblem> {
            val ref = LookupRef("example", LookupKind.CATEGORY, null, "1", "Salary", stored)
            val item = LookupItem(LookupKind.CATEGORY, null, "1", "Salary", direction = current)
            val rule = Bank.rule("Pay {booked}", values = Values(type = TransactionType.EXPENSE, category = ref))
            return problems(rule, lookups = LookupState.Available(LookupSnapshot("example", listOf(item))))
        }

        assertEquals(emptyList<RuleListProblem>(), problemsWith(CategoryDirection.INCOME, CategoryDirection.EXPENSE))
        assertEquals(
            listOf(RuleListProblem.ClassificationNotForType),
            problemsWith(CategoryDirection.EXPENSE, CategoryDirection.INCOME),
        )
    }

    @Test
    fun aMissingCategoryIsOnlyBrokenIfACurrentListLacksIt() {
        val ref = LookupRef("example", LookupKind.CATEGORY, null, "1", "Food")
        val rule = Bank.rule("Pay {booked}", values = Values(category = ref))

        // Without a list it is not known to be there, so the rule cannot give a complete operation.
        assertEquals(listOf(RuleListProblem.Unverifiable(ReferenceKind.CATEGORY)), problems(rule))
        assertEquals(
            listOf(RuleListProblem.Broken(ReferenceKind.CATEGORY)),
            problems(rule, lookups = LookupState.Available(LookupSnapshot("example", emptyList()))),
        )
    }

    @Test
    fun anInvalidPatternIsReported() {
        assertEquals(listOf(RuleListProblem.InvalidPattern), problems(Bank.rule("Pay {booked")))
    }

    @Test
    fun unreadableRulesNameTheInstitutionWhereItIsKnown() {
        val state = RulesState.Ready(
            emptyList(),
            listOf(UnreadableRule(1, Bank.id), UnreadableRule(2, null), UnreadableRule(3, gone)),
        )

        assertEquals(
            listOf(UnreadableEntry(1, "Example Bank"), UnreadableEntry(2, null), UnreadableEntry(3, null)),
            list(state).unreadable,
        )
    }

    @Test
    fun theListOfOneInstitutionKeepsTheUnreadableRulesThatMayBeItsOwn() {
        val rules = stored(
            Bank.rule("Pay {booked}", number = 1),
            Bank.rule("Pay {booked}", number = 2, institution = Bank.other),
        )
        val state = rules.copy(
            unreadable = listOf(UnreadableRule(1, Bank.id), UnreadableRule(2, null), UnreadableRule(3, Bank.other)),
        )

        val shown = list(state, only = Bank.other)

        assertEquals(listOf("Other Bank"), shown.groups.map { it.institutionName })
        assertEquals(listOf(2L, 3L), shown.unreadable.map { it.row })
    }
}
