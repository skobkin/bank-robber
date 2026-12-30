package skobkin.bankrobber.finance.rules

import org.junit.Assert.assertEquals
import org.junit.Test
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.rules.RulePlace.ConditionAt
import skobkin.bankrobber.finance.rules.RulePlace.ReadAt
import skobkin.bankrobber.finance.rules.RulePlace.Value
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.LosslessJson

class RuleCheckTest {
    private val card = CardId("40000000-0000-0000-0000-000000000001")
    private val condition = Condition(setOf(SourceField.TEXT), ConditionTest.CONTAINS, listOf("paid"))
    private val option = Option(Pattern(template = "paid {booked}"))
    private val read = Read(setOf(SourceField.TEXT), listOf(option))
    private val rule = Rule(
        id = purchase.id,
        name = "Purchase",
        institutionId = purchase.institutionId,
        packageName = "com.example.bank",
        purpose = Purpose.OPERATION,
        all = listOf(condition),
    )

    private fun ref(kind: LookupKind, id: String = "1", name: String = "Name") =
        LookupRef("test-source-a", kind, null, id, name)

    private fun assertErrors(rule: Rule, vararg expected: Pair<RulePlace, RuleProblem>) =
        assertEquals(expected.map { RuleError(it.first, it.second) }, saveErrors(rule))

    @Test
    fun theExamplesOfThePlanHaveNothingWrong() {
        assertErrors(purchase)
        assertErrors(transfer)
        assertErrors(rule)
    }

    @Test
    fun namesAndPackagesAreChecked() {
        assertErrors(rule.copy(name = " "), RulePlace.Name to RuleProblem.Blank)
        assertErrors(rule.copy(name = "Purchase "), RulePlace.Name to RuleProblem.Untrimmed)
        assertErrors(rule.copy(name = "a".repeat(200)))
        assertErrors(rule.copy(name = "a".repeat(201)), RulePlace.Name to RuleProblem.TooLong(200))
        assertErrors(rule.copy(packageName = "a".repeat(255)))
        for (bad in listOf("", "com.example bank", "a".repeat(256))) {
            assertErrors(rule.copy(packageName = bad), RulePlace.PackageName to RuleProblem.InvalidPackage)
        }
    }

    @Test
    fun everyPurposeNeedsAConditionThatMustHold() {
        for (purpose in Purpose.entries) {
            for (none in listOf(emptyList(), listOf(condition))) {
                assertErrors(
                    rule.copy(purpose = purpose, all = emptyList(), none = none),
                    RulePlace.Conditions to RuleProblem.Missing,
                )
            }
        }
    }

    @Test
    fun aTestForPresenceTakesNoTexts() {
        for (test in listOf(ConditionTest.PRESENT, ConditionTest.ABSENT)) {
            val bare = Condition(setOf(SourceField.TITLE), test)
            assertErrors(rule.copy(all = listOf(bare), none = listOf(bare)))
            assertErrors(
                rule.copy(all = listOf(bare.copy(texts = listOf("Скидка")))),
                ConditionAt(false, 0) to RuleProblem.TextsNotUsed,
            )
        }
    }

    @Test
    fun conditionsNeedFieldsAndTextsWhereTheyUseThem() {
        assertErrors(
            rule.copy(all = listOf(condition.copy(fields = emptySet()))),
            ConditionAt(false, 0) to RuleProblem.Missing,
        )
        assertErrors(
            rule.copy(none = listOf(condition.copy(texts = emptyList()))),
            ConditionAt(true, 0) to RuleProblem.Missing,
        )
        assertErrors(
            rule.copy(all = listOf(condition, condition.copy(texts = listOf("a", " ")))),
            ConditionAt(false, 1, 1) to RuleProblem.Blank,
        )
        // Outer spaces can be part of what is looked for.
        assertErrors(rule.copy(all = listOf(condition.copy(texts = listOf(" paid ")))))
    }

    @Test
    fun theCountsHaveLimits() {
        assertErrors(rule.copy(all = List(12) { condition }, none = List(8) { condition }))
        assertErrors(
            rule.copy(all = List(12) { condition }, none = List(9) { condition }),
            RulePlace.Conditions to RuleProblem.TooMany(20),
        )
        assertErrors(rule.copy(all = listOf(condition.copy(texts = List(20) { "a" }))))
        assertErrors(
            rule.copy(all = listOf(condition.copy(texts = List(21) { "a" }))),
            ConditionAt(false, 0) to RuleProblem.TooMany(20),
        )
        assertErrors(rule.copy(reads = List(10) { read }))
        assertErrors(rule.copy(reads = List(11) { read }), RulePlace.Reads to RuleProblem.TooMany(10))
        assertErrors(rule.copy(reads = listOf(read.copy(options = List(10) { option }))))
        assertErrors(
            rule.copy(reads = listOf(read.copy(options = List(11) { option }))),
            ReadAt(0) to RuleProblem.TooMany(10),
        )
        assertErrors(rule.copy(ignoredLines = List(20) { "a" }))
        assertErrors(rule.copy(ignoredLines = List(21) { "a" }), RulePlace.IgnoredLines to RuleProblem.TooMany(20))
        assertErrors(rule.copy(currencyTokens = (1..20).associate { "s$it" to kzt }))
        assertErrors(
            rule.copy(currencyTokens = (1..21).associate { "s$it" to kzt }),
            RulePlace.CurrencySigns to RuleProblem.TooMany(20),
        )
        val default = Default(SideRole.PRIMARY, gold)
        assertErrors(rule.copy(defaults = List(20) { default }))
        assertErrors(rule.copy(defaults = List(21) { default }), RulePlace.Defaults to RuleProblem.TooMany(20))
        val labels = List(51) { ref(LookupKind.LABEL, "$it") }
        assertErrors(rule.copy(values = Values(labels = labels.take(50))))
        assertErrors(rule.copy(values = Values(labels = labels)), RulePlace.Labels to RuleProblem.TooMany(50))
    }

    @Test
    fun readsNeedFieldsOptionsAndPatterns() {
        assertErrors(rule.copy(reads = listOf(read.copy(fields = emptySet()))), ReadAt(0) to RuleProblem.Missing)
        assertErrors(rule.copy(reads = listOf(read, read.copy(options = emptyList()))), ReadAt(1) to RuleProblem.Missing)
        assertErrors(
            rule.copy(reads = listOf(read.copy(options = listOf(option, Option(Pattern(regex = "")))))),
            ReadAt(0, 1) to RuleProblem.Blank,
        )
    }

    @Test
    fun textsAndPatternsHaveLimits() {
        fun containing(length: Int, test: ConditionTest = ConditionTest.CONTAINS) =
            rule.copy(all = listOf(condition.copy(test = test, texts = listOf("a".repeat(length)))))
        assertErrors(containing(200))
        assertErrors(containing(201), ConditionAt(false, 0, 0) to RuleProblem.TooLong(200))
        assertErrors(containing(500, ConditionTest.PATTERN))
        assertErrors(containing(501, ConditionTest.PATTERN), ConditionAt(false, 0, 0) to RuleProblem.TooLong(500))

        fun reading(pattern: Pattern) = rule.copy(reads = listOf(read.copy(options = listOf(Option(pattern)))))
        assertErrors(reading(Pattern(template = "a".repeat(500))))
        assertErrors(reading(Pattern(template = "a".repeat(501))), ReadAt(0, 0) to RuleProblem.TooLong(500))
        assertErrors(reading(Pattern(regex = "a".repeat(501))), ReadAt(0, 0) to RuleProblem.TooLong(500))

        assertErrors(rule.copy(ignoredLines = listOf("a".repeat(200))))
        assertErrors(
            rule.copy(ignoredLines = listOf("a".repeat(201))),
            RulePlace.IgnoredLineAt(0) to RuleProblem.TooLong(200),
        )
        assertErrors(rule.copy(ignoredLines = listOf("")), RulePlace.IgnoredLineAt(0) to RuleProblem.Blank)
        assertErrors(rule.copy(currencyTokens = mapOf("a".repeat(200) to kzt)))
        assertErrors(
            rule.copy(currencyTokens = mapOf("a".repeat(201) to kzt)),
            RulePlace.CurrencySignAt(0) to RuleProblem.TooLong(200),
        )
        assertErrors(rule.copy(values = Values(description = "a".repeat(500))))
        assertErrors(
            rule.copy(values = Values(description = "a".repeat(501))),
            Value(ValuePart.DESCRIPTION) to RuleProblem.TooLong(500),
        )
        assertErrors(
            rule.copy(values = Values(description = " a")),
            Value(ValuePart.DESCRIPTION) to RuleProblem.Untrimmed,
        )
    }

    @Test
    fun aCurrencySignCountsOnceWhateverTheSpacesAroundIt() {
        assertErrors(
            rule.copy(currencyTokens = mapOf("₸" to kzt, "₸ " to usd)),
            RulePlace.CurrencySignAt(1) to RuleProblem.Untrimmed,
            RulePlace.CurrencySignAt(1) to RuleProblem.Repeated,
        )
        assertErrors(rule.copy(currencyTokens = mapOf(" " to kzt)), RulePlace.CurrencySignAt(0) to RuleProblem.Blank)
    }

    @Test
    fun aCurrencySignThatOnlyLooksDifferentCannotBeSavedAgain() {
        for (same in listOf("₸\u200e", "₸\u200b")) {
            val twice = rule.copy(currencyTokens = mapOf("₸" to kzt, same to usd))
            assertErrors(twice, RulePlace.CurrencySignAt(1) to RuleProblem.Repeated)
            // A rule that was stored before that was checked can still be read.
            assertEquals(emptyList<RuleError>(), structureErrors(twice))
        }
        val spaced = rule.copy(currencyTokens = mapOf("US $" to usd, "US\u00a0$" to kzt))
        assertErrors(spaced, RulePlace.CurrencySignAt(1) to RuleProblem.Repeated)
    }

    @Test
    fun classificationsAreOfTheirKindAndLabelsAreNotRepeated() {
        val label = ref(LookupKind.LABEL)
        for ((part, values) in listOf(
            ValuePart.PAYEE to Values(payee = label),
            ValuePart.CATEGORY to Values(category = label),
            ValuePart.BUDGET_TAG to Values(budgetTag = label),
        )) {
            assertErrors(rule.copy(values = values), Value(part) to RuleProblem.InvalidReference)
        }
        val long = ref(LookupKind.LABEL, "2", "a".repeat(201))
        assertErrors(
            rule.copy(values = Values(labels = listOf(label, long))),
            RulePlace.LabelAt(1) to RuleProblem.InvalidReference,
        )
        assertErrors(
            rule.copy(values = Values(labels = listOf(label, label.copy(name = "Renamed")))),
            RulePlace.LabelAt(1) to RuleProblem.Repeated,
        )
    }

    @Test
    fun foundMerchantIsForAdditions() {
        val merchant = setOf(SourceField.FOUND_MERCHANT)
        assertErrors(
            rule.copy(all = listOf(condition.copy(fields = merchant)), reads = listOf(read.copy(fields = merchant))),
            ConditionAt(false, 0) to RuleProblem.FoundMerchantOutsideAddition,
            ReadAt(0) to RuleProblem.FoundMerchantOutsideAddition,
        )
        assertErrors(rule.copy(purpose = Purpose.ADDITION, all = listOf(condition.copy(fields = merchant))))
    }

    @Test
    fun aDestinationConditionBelongsToTheDefaultOfThePayingSide() {
        assertErrors(
            rule.copy(defaults = listOf(Default(SideRole.DESTINATION, gold, onlyIfDestination = black))),
            RulePlace.DefaultAt(0) to RuleProblem.DestinationConditionNotPrimary,
        )
    }

    @Test
    fun whatOnlyATransferHasNeedsATypeThatCanBeOne() {
        val values = Values(toAccount = black, toCard = card)
        val withParts = rule.copy(
            values = values,
            sameAmountOnBothSides = true,
            defaults = listOf(Default(SideRole.PRIMARY, gold), Default(SideRole.DESTINATION, black)),
        )
        assertErrors(withParts)
        assertErrors(withParts.copy(values = values.copy(type = TransactionType.TRANSFER)))
        for (type in listOf(TransactionType.EXPENSE, TransactionType.INCOME)) {
            assertErrors(
                withParts.copy(values = values.copy(type = type)),
                Value(ValuePart.TO_ACCOUNT) to RuleProblem.OnlyForTransfer,
                Value(ValuePart.TO_CARD) to RuleProblem.OnlyForTransfer,
                RulePlace.SameAmountOnBothSides to RuleProblem.OnlyForTransfer,
                RulePlace.DefaultAt(1) to RuleProblem.OnlyForTransfer,
            )
        }
    }

    private val operationOnly = rule.copy(
        values = Values(
            type = TransactionType.TRANSFER,
            settlement = Settlement.PENDING,
            account = gold,
            card = card,
            toAccount = black,
            toCard = card,
        ),
        defaults = listOf(Default(SideRole.DESTINATION, black, onlyIfDestination = gold)),
        numbers = NumberFormat.DOT_DECIMAL,
        currencyTokens = mapOf("₸" to kzt),
        assumedCurrency = kzt,
        signGivesType = true,
        sameAmountOnBothSides = true,
    )

    private val operationOnlyPlaces = listOf(
        Value(ValuePart.TYPE),
        Value(ValuePart.SETTLEMENT),
        Value(ValuePart.ACCOUNT),
        Value(ValuePart.CARD),
        Value(ValuePart.TO_ACCOUNT),
        Value(ValuePart.TO_CARD),
        RulePlace.DefaultAt(0),
        RulePlace.Numbers,
        RulePlace.CurrencySigns,
        RulePlace.AssumedCurrency,
        RulePlace.SignGivesType,
        RulePlace.SameAmountOnBothSides,
    )

    private fun notForPurpose(places: List<RulePlace>) = places.map { RuleError(it, RuleProblem.NotForPurpose) }

    private val texts = Values(
        description = "Food",
        payee = ref(LookupKind.PAYEE),
        category = ref(LookupKind.CATEGORY),
        budgetTag = ref(LookupKind.BUDGET_TAG),
        labels = listOf(ref(LookupKind.LABEL)),
    )

    @Test
    fun anAdditionOnlyAddsTextsAndClassifications() {
        val addition =
            rule.copy(purpose = Purpose.ADDITION, values = texts, reads = listOf(read), ignoredLines = listOf("a"))
        assertErrors(addition)

        val excess = operationOnly.copy(
            purpose = Purpose.ADDITION,
            reads = listOf(
                Read(
                    read.fields,
                    listOf(
                        option,
                        option.copy(onlyBookedIn = kzt),
                        option.copy(type = TransactionType.EXPENSE),
                        option.copy(settlement = Settlement.SETTLED),
                    ),
                ),
            ),
        )
        assertEquals(
            notForPurpose(operationOnlyPlaces + listOf(ReadAt(0, 1), ReadAt(0, 2), ReadAt(0, 3))),
            saveErrors(excess),
        )
    }

    @Test
    fun anExclusionOnlyHasConditions() {
        assertErrors(rule.copy(purpose = Purpose.EXCLUSION, none = listOf(condition)))

        val excess = operationOnly.copy(
            purpose = Purpose.EXCLUSION,
            values = texts.copy(
                type = operationOnly.values.type,
                settlement = operationOnly.values.settlement,
                account = gold,
                card = card,
                toAccount = black,
                toCard = card,
            ),
            reads = listOf(read),
            ignoredLines = listOf("a"),
        )
        val more = listOf(
            RulePlace.Reads,
            RulePlace.IgnoredLines,
            Value(ValuePart.DESCRIPTION),
            Value(ValuePart.PAYEE),
            Value(ValuePart.CATEGORY),
            Value(ValuePart.BUDGET_TAG),
            RulePlace.Labels,
        )
        assertEquals(notForPurpose(operationOnlyPlaces + more), saveErrors(excess))
    }

    @Test
    fun aRuleTakesAtMostThirtyTwoKilobytesAsStored() {
        // Cyrillic takes two bytes a letter: the limit is one of bytes, not of characters.
        val large = rule.copy(
            all = List(10) { condition.copy(test = ConditionTest.PATTERN, texts = List(3) { "ж".repeat(500) }) },
        )
        // The time of saving counts as if it had all its digits.
        val used = LosslessJson.encode(Rule.serializer(), large.copy(editedAt = Long.MAX_VALUE)).toByteArray().size
        // Four more texts in the last condition, each with its comma and quotes.
        val room = 32 * 1024 - used - 4 * 3
        fun filled(bytes: Int): Rule {
            val texts = List(4) { "a".repeat(bytes / 4 + if (it < bytes % 4) 1 else 0) }
            val last = large.all.last()
            return large.copy(all = large.all.dropLast(1) + last.copy(texts = last.texts + texts))
        }
        assertErrors(filled(room))
        assertErrors(filled(room + 1), RulePlace.Whole to RuleProblem.TooLarge)
        // A rule that was saved stays readable when its stored form has grown.
        assertEquals(emptyList<RuleError>(), structureErrors(filled(room + 1)))
    }

    @Test
    fun readingAndSavingAgreeOnTheStructure() {
        val unnamed = rule.copy(name = "")
        assertEquals(listOf(RuleError(RulePlace.Name, RuleProblem.Blank)), structureErrors(unnamed))
        assertEquals(structureErrors(unnamed), saveErrors(unnamed))
    }
}
