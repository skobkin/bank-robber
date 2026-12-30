package skobkin.bankrobber.ui.finance.rules

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.rules.CompiledRules
import skobkin.bankrobber.finance.rules.ErrorReason
import skobkin.bankrobber.finance.rules.NumberFormat
import skobkin.bankrobber.finance.rules.Option
import skobkin.bankrobber.finance.rules.OriginKind
import skobkin.bankrobber.finance.rules.Pattern
import skobkin.bankrobber.finance.rules.PatternProblem
import skobkin.bankrobber.finance.rules.Placeholder
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Read
import skobkin.bankrobber.finance.rules.Reason
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.RuleError
import skobkin.bankrobber.finance.rules.RulePlace
import skobkin.bankrobber.finance.rules.RuleProblem
import skobkin.bankrobber.finance.rules.SkipReason
import skobkin.bankrobber.finance.rules.SourceField
import skobkin.bankrobber.finance.rules.UnusedReason
import skobkin.bankrobber.finance.rules.Value
import skobkin.bankrobber.finance.rules.ValuePart
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.finance.rules.evaluate
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.HistorySnapshot
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.StoredRule

class RuleTextTest {
    private val texts: Map<String, String> = Regex("<string name=\"([a-z0-9_]+)\">(.*?)</string>")
        .findAll(File("src/main/res/values/strings_rules.xml").readText())
        .associate { it.groupValues[1] to it.groupValues[2] }

    private val names: Map<Int, String> = R.string::class.java.fields.associate { it.getInt(null) to it.name }

    private fun text(id: Int): String? = texts[names[id]]

    private fun <T> assertEachHasText(values: Iterable<T>, id: (T) -> Int) {
        val found = values.map { value ->
            val text = text(id(value))
            assertNotNull("No text for $value", text)
            assertTrue("Blank text for $value", text!!.isNotBlank())
            // No enum name or internal term.
            assertFalse("$value: $text", Regex("\\b[A-Z]{2,}_[A-Z_]+\\b").containsMatchIn(text))
            text
        }
        assertEquals("Two share a text", found.size, found.toSet().size)
    }

    private fun sealedValues(type: Class<*>): List<Class<*>> = type.declaredClasses.filter(type::isAssignableFrom)

    @Test
    fun everyReasonOriginAndOutcomeHasItsOwnText() {
        assertEachHasText(Reason.entries, ::reasonText)
        assertEachHasText(UnusedReason.entries, ::unusedText)
        assertEachHasText(OriginKind.entries) { originText(it, Value.BOOKED) }
        assertEachHasText(ErrorReason.entries, ::errorReasonText)
        assertEachHasText(SkipReason.entries, ::skipText)
        assertEachHasText(PatternProblem.entries, ::patternText)
    }

    @Test
    fun everyRuleErrorHasItsOwnText() {
        val problems = sealedValues(RuleProblem::class.java)
        assertEquals(problems.size, ruleProblemSamples.size)
        assertEquals(problems.toSet(), ruleProblemSamples.map { it.javaClass }.toSet())
        assertEachHasText(ruleProblemSamples) { problemWords(RulePlace.Whole, it).id }
    }

    private val ruleProblemSamples = listOf(
        RuleProblem.TooMany(1), RuleProblem.TooLong(1), RuleProblem.TooLarge, RuleProblem.Missing, RuleProblem.Blank,
        RuleProblem.Untrimmed, RuleProblem.Repeated, RuleProblem.TextsNotUsed, RuleProblem.InvalidPackage,
        RuleProblem.InvalidReference, RuleProblem.NotForPurpose, RuleProblem.FoundMerchantOutsideAddition,
        RuleProblem.DestinationConditionNotPrimary, RuleProblem.OnlyForTransfer,
    )

    private fun reportOf(rule: Rule, text: String, vararg others: Rule): Report {
        val compiled = CompiledRules.of(others.toList() + rule)
        val event = Bank.event(text)
        val evaluation = evaluate(event, compiled, Bank.catalog, true, LookupState.NotConfigured)
        return report(evaluation, rule.id, alone = others.isEmpty(), others.associate { it.id to it.name })
    }

    private fun Report.value(label: Int) = values.single { it.label.id == label }

    @Test
    fun aValueIsNamedWithWhereItComesFrom() {
        val report = reportOf(Bank.rule("Pay {booked}"), "Pay 100 \u20bd")

        assertEquals(R.string.rules_outcome_complete, report.headline.id)
        assertEquals(listOf(R.string.rules_origin_text), report.value(R.string.rules_value_amount).origins.map { it.id })
        assertEquals(listOf(R.string.rules_origin_rule), report.value(R.string.rules_value_account).origins.map { it.id })
        assertEquals(listOf(Shown.Account(Bank.black)), report.value(R.string.rules_value_account).shown)
        assertTrue(report.points.isEmpty())
    }

    @Test
    fun anAmountThatNeedsAnAnswerShowsBothReadings() {
        val report = reportOf(Bank.rule("Pay {booked}"), "Pay 1,234 \u20bd")

        val point = report.points.single { it.text.id == R.string.rules_reason_ambiguous_number }
        assertEquals(listOf("1.234", "1234"), point.found.map { (it as Shown.Reading).amount!!.toPlainString() })
        assertEquals(R.string.rules_hint_number_format, point.hint?.id)
        // The amount is not also listed as merely missing.
        assertFalse(report.missing.contains(R.string.transaction_issue_amount))
    }

    @Test
    fun amountsThatDoNotFitEachOtherAreNotSaidToBeMissing() {
        val rule = Bank.rule("From {account} to {toAccount} {booked}, got {received}", values = Values(TransactionType.TRANSFER))

        val report = reportOf(rule, "From Black to Black Card 100 \u20bd, got 200 \u20bd")
        assertEquals(emptyList<Int>(), report.missing)
        assertEquals(listOf(R.string.transaction_issue_unequal), report.unfit)

        val lacking = reportOf(Bank.rule("Pay {original}"), "Pay 100 \u20bd")
        assertEquals(listOf(R.string.transaction_issue_amount), lacking.missing)
        assertEquals(emptyList<Int>(), lacking.unfit)
    }

    @Test
    fun anAmountWrittenWithBothSeparatorsPointsAtTheNumberFormat() {
        val report = reportOf(Bank.rule("Pay {booked}"), "Pay 12,500.00 \u20bd")

        assertTrue(report.points.any { it.hint?.id == R.string.rules_hint_number_format })
    }

    @Test
    fun aCopiedAmountSaysFromWhichSide() {
        val rule = Bank.rule("Moved {received}", values = Values(TransactionType.TRANSFER, account = Bank.black, toAccount = Bank.blackCard))
            .copy(sameAmountOnBothSides = true)

        val report = reportOf(rule, "Moved 100 \u20bd")

        assertEquals(
            listOf(R.string.rules_origin_copied_received),
            report.value(R.string.rules_value_amount_sent).origins.map { it.id },
        )
        assertEquals(
            R.string.rules_origin_copied_sent,
            originText(OriginKind.COPIED, Value.RECEIVED),
        )
    }

    @Test
    fun otherRulesAreNamedWhereTheyDecide() {
        val exclusion = Bank.rule(number = 2).copy(
            purpose = Purpose.EXCLUSION,
            values = Values(),
            currencyTokens = emptyMap(),
            all = listOf(Bank.contains("Pay")),
        )
        val rule = Bank.rule("Pay {booked}")

        val report = reportOf(rule, "Pay 100 \u20bd", exclusion, Bank.rule("Got {booked}", number = 3, conditions = listOf(Bank.contains("Got"))))

        assertEquals(R.string.rules_outcome_excluded, report.headline.id)
        assertEquals(listOf(Words(R.string.rules_named, listOf("Rule 2"))), report.excluding)
        assertEquals(
            listOf(Words(R.string.rules_named, listOf("Rule 3")) to R.string.rules_unused_conditions),
            report.unused.map { it.rule to it.reason.id },
        )
    }

    @Test
    fun aRuleThatIsOnlyUnfinishedIsNotSaidToHaveMarkedMistakes() {
        val draft = RuleDraft.of(Bank.rule("Pay {booked}")).copy(all = emptyList(), name = "")
        val errors = (draft.toRule() as DraftResult.Refused).errors

        assertTrue(unfinished(errors, tried = false))
        assertFalse(unfinished(errors, tried = true))
        assertFalse(unfinished(emptyList(), tried = false))
        val preview = preview(input(draft, "Pay 100 \u20bd")) {}
        assertEquals(
            R.string.rules_outcome_unfinished,
            report(preview.alone!!, draft.id, true, emptyMap(), unfinished = true).headline.id,
        )
        assertEquals(R.string.rules_status_unfinished, status(preview, draft).id)
        assertEquals(R.string.rules_status_line, status(preview, draft, tried = true).id)
    }

    @Test
    fun aWordingOrSignThatIsStillEmptyIsUnfinishedAndNoMistake() {
        val draft = RuleDraft.of(Bank.rule("Pay {booked}"))
        fun errors(draft: RuleDraft) = (draft.toRule() as DraftResult.Refused).errors
        for (pattern in listOf(Pattern(template = ""), Pattern(regex = ""))) {
            val waiting = errors(draft.copy(reads = draft.reads + Read(Bank.BODY, listOf(Option(pattern)))))

            assertEquals(1, waiting.size)
            assertEquals(emptyList<DraftError>(), shownErrors(waiting, tried = false))
            assertTrue(unfinished(waiting, tried = false))
        }
        val signs = errors(draft.copy(signs = listOf(DraftSign("", Bank.rub), DraftSign("", Bank.usd))))
        assertEquals(emptyList<DraftError>(), shownErrors(signs, tried = false))

        val wrong = errors(draft.copy(reads = listOf(Bank.read("Pay"))))
        assertEquals(wrong, shownErrors(wrong, tried = false))
        val twice = errors(draft.copy(signs = listOf(DraftSign("\u20bd", Bank.rub), DraftSign("\u20bd", Bank.usd))))
        assertEquals(twice, shownErrors(twice, tried = false))
    }

    @Test
    fun aRowThatHasLostItsPlaceToLookInIsMarkedAtOnce() {
        val draft = RuleDraft.of(Bank.rule("Pay {booked}"))
        for (lost in listOf(
            draft.copy(all = draft.all.map { it.copy(fields = emptySet()) }),
            draft.copy(reads = draft.reads.map { it.copy(fields = emptySet()) }),
        )) {
            val errors = (lost.toRule() as DraftResult.Refused).errors

            assertEquals(errors, shownErrors(errors, tried = false))
            assertFalse(unfinished(errors, tried = false))
        }
    }

    @Test
    fun aValueThatAnotherRuleFixesIsNotSaidToBeFixedByThisOne() {
        val draft = Bank.rule("Pay {booked}", values = Values())
        val other = Bank.rule(number = 2, values = Values(TransactionType.EXPENSE, account = Bank.black))

        val report = reportOf(draft, "Pay 100 \u20bd", other)

        val origin = report.value(R.string.rules_value_account).origins.single()
        assertEquals(R.string.rules_origin_rule_by, origin.id)
        assertEquals(listOf(Words(R.string.rules_named, listOf("Rule 2"))), origin.args)
    }

    @Test
    fun oneThingThatIsWrongIsListedOnce() {
        val catalog = Bank.catalog.setAccountArchived(Bank.black, true)
        val rule = Bank.rule("Pay {booked}")
        val evaluation =
            evaluate(Bank.event("Pay 100 \u20bd"), CompiledRules.of(listOf(rule)), catalog, true, LookupState.NotConfigured)

        val points = report(evaluation, rule.id, true, emptyMap()).points

        assertEquals(points.map { it.value to it.text }.distinct(), points.map { it.value to it.text })
        assertTrue(points.none { it.alternatives })
    }

    @Test
    fun onlyWhatIsAmbiguousOrContradictoryIsOfferedAsWhatItCouldBe() {
        val ambiguous = reportOf(Bank.rule("Pay {booked}"), "Pay 1,234 \u20bd")

        assertTrue(ambiguous.points.single { it.text.id == R.string.rules_reason_ambiguous_number }.alternatives)
    }

    @Test
    fun theOtherAmountIsNotToldToAssumeACurrency() {
        assertEquals(R.string.rules_reason_no_currency_original, reasonText(Reason.NO_CURRENCY, Value.ORIGINAL))
        assertEquals(R.string.rules_reason_no_currency, reasonText(Reason.NO_CURRENCY, Value.BOOKED))
    }

    @Test
    fun theLimitOfRulesOfAnAppIsSaidInWords() {
        assertEquals(R.string.rules_failed_limit, problemWords(RulePlace.Whole, RuleProblem.TooMany(100)).id)
    }

    @Test
    fun theStatusSaysWhyARuleIsNotUsedAndWhetherAnAdditionWas() {
        val rule = Bank.rule("Pay {booked}")
        val draft = RuleDraft.of(rule)
        val made = preview(input(draft, "Pay 100 \u20bd")) {}
        val elsewhere = draft.copy(packageName = "com.example.other")
        assertEquals(R.string.rules_notice_other_app, status(preview(input(elsewhere, "Pay 100 \u20bd")) {}, elsewhere).id)
        val unlinked = preview(input(draft, "Pay 100 \u20bd").copy(catalog = Bank.catalog.unlinkPackage(Bank.id, Bank.APP))) {}
        assertEquals(R.string.rules_notice_not_linked, status(unlinked, draft).id)
        assertEquals(R.string.rules_status_elsewhere, statusWords(made, draft, true, false, true).id)

        val addition = draft.copy(
            id = Bank.ruleId(9),
            all = listOf(Bank.contains("Pay")),
            purpose = Purpose.ADDITION,
            values = Values(description = "Coffee"),
            reads = emptyList(),
            signs = emptyList(),
        )
        fun added(text: String) = status(preview(input(addition, text, rule)) {}, addition).id
        assertEquals(R.string.rules_status_addition_used, added("Pay 100 \u20bd"))
        assertEquals(R.string.rules_status_addition_unused, added("Got 100 \u20bd"))
    }

    @Test
    fun errorsOfRowsThatMovedOrWentAreDropped() {
        val first = Bank.contains("One")
        val before = RuleDraft.of(Bank.rule("Pay {booked}")).copy(all = listOf(first, Bank.contains("Two")))
        fun at(place: RulePlace) = DraftError.OfRule(RuleError(place, RuleProblem.Blank))
        val errors = listOf(at(RulePlace.ConditionAt(false, 1, 0)), at(RulePlace.Name))

        assertEquals(errors, stillPlaced(errors, before, before.copy(all = before.all + Bank.contains("Three"))))
        assertEquals(errors, stillPlaced(errors, before, before.copy(all = listOf(first, Bank.contains("Too")))))
        assertEquals(errors.drop(1), stillPlaced(errors, before, before.copy(all = before.all.reversed())))
        assertEquals(errors.drop(1), stillPlaced(errors, before, before.copy(all = before.all.drop(1))))
    }

    @Test
    fun anOpenPanelStaysWithItsWording() {
        val opened = listOf("way 0 0", "more 0 2", "way 1 1", "details")

        assertEquals(listOf("way 0 1", "more 0 2", "way 1 1", "details"), opened.waysSwapped(0, 0, 1))
        assertEquals(listOf("way 0 0", "more 0 1", "way 1 1", "details"), opened.wayRemoved(0, 1))
        assertEquals(listOf("way 0 1", "details"), opened.readRemoved(0))
    }

    @Test
    fun aLineOfTheChannelBecomesACondition() {
        val draft = RuleDraft.of(Bank.rule("Pay {booked}"))

        val used = draft.withLine("payments", listOf(SourceField.CHANNEL_ID))!!

        assertEquals(draft.reads, used.reads)
        assertEquals(setOf(SourceField.CHANNEL_ID), used.all.last().fields)
    }

    @Test
    fun aLineThatIsAlsoTheChannelIsNotReadFromIt() {
        val draft = RuleDraft.of(Bank.rule()).copy(reads = emptyList())

        val used = draft.withLine("Coffee House", listOf(SourceField.SUB_TEXT, SourceField.CHANNEL_ID))!!

        assertEquals(setOf(SourceField.SUB_TEXT), used.reads.single().fields)
    }

    @Test
    fun aLineOfAnotherPlaceGoesToAReadOfItsOwn() {
        val waiting = Bank.template("").copy(type = TransactionType.INCOME)
        val message = Bank.read("Pay {booked}").copy(fields = FieldGroup.MESSAGE.fields)
        val draft = RuleDraft.of(Bank.rule()).copy(reads = listOf(message.copy(options = message.options + waiting)))

        val used = draft.withLine("Coffee House", listOf(SourceField.TITLE))!!

        assertEquals(message, used.reads.first())
        assertEquals(FieldGroup.TITLE.fields, used.reads.last().fields)
        assertEquals(Bank.template("Coffee House").copy(type = waiting.type), used.reads.last().options.single())

        val same = draft.withLine("Got 7", listOf(SourceField.TEXT))!!.reads.single()
        assertEquals(message.fields, same.fields)
        assertEquals(listOf("Pay {booked}", "Got 7"), same.options.map { it.pattern.template })
    }

    @Test
    fun thePanelsOfAWordingThatALineTakesToAnotherPlaceGoWithIt() {
        val message = Bank.read(Bank.template("Pay {booked}"), Bank.template(""), Bank.template("Got {booked}"))
            .copy(fields = FieldGroup.MESSAGE.fields)
        val draft = RuleDraft.of(Bank.rule()).copy(reads = listOf(message))
        val opened = listOf("way 0 0", "way 0 1", "way 0 2", "details")

        val away = draft.withLine("Coffee House", listOf(SourceField.TITLE))!!
        assertEquals(listOf("way 0 0", "way 1 0", "way 0 1", "details"), opened.lineUsed(draft, away))
        val here = draft.withLine("Fee 7", listOf(SourceField.TEXT))!!
        assertEquals(opened, opened.lineUsed(draft, here))
    }

    @Test
    fun aLineOverTheLimitIsNotCut() {
        val draft = RuleDraft.of(Bank.rule("Pay {booked}"))

        assertNull(draft.copy(purpose = Purpose.EXCLUSION).withLine("x".repeat(201), listOf(SourceField.TEXT)))
        assertNull(draft.withLine("x".repeat(501), listOf(SourceField.TEXT)))
        assertNotNull(draft.withLine("x".repeat(500), listOf(SourceField.TEXT)))
    }

    @Test
    fun theLastMarksStayForTheSameSampleUntilTheNextResult() {
        val draft = RuleDraft.of(Bank.rule("Pay {booked}"))
        val old = preview(input(draft, "Pay 100 \u20bd")) {}
        val next = preview(input(draft, "Pay 200 \u20bd")) {}

        assertEquals(old, markSource(null, old, "event"))
        assertEquals(next, markSource(next, old, "event"))
        assertNull(markSource(null, old, "another"))
    }

    @Test
    fun anUnclearAmountIsMarkedToo() {
        val draft = RuleDraft.of(Bank.rule("Pay {booked}"))
        val made = preview(input(draft, "Pay 1,234 \u20bd")) {}

        val marks = unclearMarks(made.alone, draft)

        assertEquals(listOf(Value.BOOKED), marks.map { it.second })
        val fragment = marks.single().first
        assertEquals("1,234 \u20bd", made.input.event!!.text.text!!.substring(fragment.start, fragment.end))
    }

    @Test
    fun anAmountInAnUnknownCurrencyIsMarkedWhole() {
        val draft = RuleDraft.of(Bank.rule("Pay {booked} at {merchant}"))
        val text = "Pay 100 GEL at Coffee House"

        val (fragment, value) = unclearMarks(preview(input(draft, text)) {}.alone, draft).single()

        assertEquals(Value.BOOKED, value)
        assertEquals("100 GEL", text.substring(fragment.start, fragment.end))
    }

    @Test
    fun aSampleThatCannotBeShownSaysWhy() {
        val texts = listOf(null, EventLookup.Missing, EventLookup.Unavailable, EventLookup.Unreadable).map(::noSampleText)

        assertEquals(listOf(R.string.history_loading, R.string.rules_sample_deleted), texts.take(2))
        assertEquals(texts.size, texts.toSet().size)
        // That is for when none is chosen.
        assertFalse(R.string.rules_result_no_sample in texts)
    }

    @Test
    fun aChooserSaysWhyItIsShort() {
        val loading = HistorySnapshot()
        val stored = StoredEvent(1, Bank.event("x", id = "a"), null)

        assertEquals(listOf(R.string.history_loading), chooserNotes(loading, true, ""))
        assertEquals(listOf(R.string.rules_history_stopped), chooserNotes(loading.copy(stopped = true), true, ""))
        assertEquals(listOf(R.string.rules_sample_none), chooserNotes(loading.copy(loading = false), true, Bank.APP))
        val others = HistorySnapshot(listOf(stored), loading = false)
        assertEquals(listOf(R.string.rules_sample_none_of_app), chooserNotes(others, true, "com.example.other"))
        assertEquals(emptyList<Int>(), chooserNotes(others, false, ""))
    }

    @Test
    fun aDefaultThatSavingDropsIsNotShown() {
        val defaults = listOf(DraftDefault(SideRole.DESTINATION, Bank.elsewhere), DraftDefault(accountId = Bank.black))
        val draft = RuleDraft.of(Bank.rule("Pay {booked}", values = Values(TransactionType.EXPENSE)))
            .copy(defaults = defaults)

        assertEquals(listOf(1), draft.shownDefaults().map { it.index })
        assertEquals(emptySet<Section>(), draft.foreignSections(Bank.catalog))
    }

    @Test
    fun aSecondCardThatSavingDropsIsNotNamed() {
        fun held(type: TransactionType?) =
            RuleDraft.of(Bank.rule("Pay {booked}", values = Values(type, toCard = Bank.mir))).detailSummary()

        assertEquals(emptyList<Int>(), held(TransactionType.EXPENSE))
        assertEquals(emptyList<Int>(), held(TransactionType.INCOME))
        assertEquals(listOf(R.string.rules_value_card), held(TransactionType.TRANSFER))
        assertEquals(listOf(R.string.rules_value_card), held(null))
    }

    @Test
    fun aClearedAccountOfAnotherInstitutionIsNotAskedForAgain() {
        val values = Values(TransactionType.EXPENSE, account = Bank.elsewhere)
        val draft = RuleDraft.of(Bank.rule("Pay {booked}", values = values))
        val cleared = draft.copy(values = draft.values.copy(account = null))

        assertEquals(setOf(Section.OPERATION), draft.foreignSections(Bank.catalog))
        assertEquals(emptySet<Section>(), cleared.foreignSections(Bank.catalog))
        assertTrue(cleared.toRule() is DraftResult.Ready)
    }

    @Test
    fun anUnclearAmountIsMarkedWhereItWasRead() {
        fun marked(text: String, vararg templates: String, title: String? = null, skip: List<String> = emptyList()): List<String> {
            val draft = RuleDraft.of(Bank.rule(*templates).copy(ignoredLines = skip))
            val event = Bank.event(fields = NotificationText(title = title, text = text), id = "event")
            val made = preview(input(draft, "").copy(event = event)) {}
            return unclearMarks(made.alone, draft).map { (at, _) ->
                assertEquals(SourceField.TEXT, at.field)
                text.substring(0, at.start) + "[" + text.substring(at.start, at.end) + "]" + text.substring(at.end)
            }
        }

        // The same digits inside the balance are another number.
        // The balance is an amount that the rule does not explain, so it is marked as well.
        assertEquals(
            listOf("Balance 12,345 \u20bd\nPay [2,345 \u20bd]", "Balance [12,345 \u20bd]\nPay 2,345 \u20bd"),
            marked("Balance 12,345 \u20bd\nPay 2,345 \u20bd", "Pay {booked}"),
        )
        assertEquals(
            listOf("Pay [1,234 \u20bd], fee 1,234 \u20bd", "Pay 1,234 \u20bd, fee [1,234 \u20bd]"),
            marked("Pay 1,234 \u20bd, fee 1,234 \u20bd", "Pay {booked}"),
        )
        // Behind the digits of a card or a time, and not where no wording reads it.
        assertEquals(
            listOf("Card *0007 [1,234 \u20bd]. Total 1,234 \u20bd"),
            marked("Card *0007 1,234 \u20bd. Total 1,234 \u20bd", "Card {card} {booked}. Total {any}"),
        )
        assertEquals(listOf("12:30 [1,234 \u20bd]"), marked("12:30 1,234 \u20bd", "{time} {booked}"))
        assertEquals(
            listOf("Pay [1,234 \u20bd]\nTotal 1,234 \u20bd"),
            marked("Pay 1,234 \u20bd\nTotal 1,234 \u20bd", "Pay {booked}", title = "1,234 \u20bd at Shop", skip = listOf("Total")),
        )
    }

    @Test
    fun anErrorOfARemovedWordDoesNotStayAtAnother() {
        val condition = Bank.contains("a").copy(texts = listOf("a", "", "c"))
        val before = RuleDraft.of(Bank.rule("Pay {booked}")).copy(all = listOf(condition))
        val errors: List<DraftError> =
            listOf(DraftError.OfRule(RuleError(RulePlace.ConditionAt(false, 0, 1), RuleProblem.Blank)))
        fun after(vararg texts: String) = before.copy(all = listOf(condition.copy(texts = texts.toList())))

        assertEquals(errors, stillPlaced(errors, before, after("a", "b", "c")))
        assertEquals(errors, stillPlaced(errors, before, after("a", "", "c", "d")))
        assertEquals(emptyList<DraftError>(), stillPlaced(errors, before, after("", "c")))
    }

    @Test
    fun anArchivedInstitutionIsSaidInTheBar() {
        val draft = RuleDraft.of(Bank.rule("Pay {booked}"))
        val catalog = Bank.catalog.setInstitutionArchived(Bank.id, true)
        val made = preview(input(draft, "Pay 100 \u20bd").copy(catalog = catalog)) {}

        assertEquals(R.string.rules_institution_archived, status(made, draft).id)
    }

    @Test
    fun aFieldComesBackOnFocusAndAsTheKeyboardGrowsButNotAsItCloses() {
        assertTrue(comesBack(focused = true, keyboard = 0, before = 0))
        assertTrue(comesBack(focused = true, keyboard = 900, before = 400))
        assertFalse(comesBack(focused = true, keyboard = 400, before = 900))
        assertFalse(comesBack(focused = false, keyboard = 900, before = 0))
    }

    private fun input(draft: RuleDraft, text: String, vararg others: Rule) = PreviewInput(
        draft,
        Bank.event(text, id = "event"),
        null,
        RulesState.Ready(others.map { StoredRule(it, 1) }, emptyList()),
        Bank.catalog,
        true,
        LookupState.NotConfigured,
    )

    private fun status(preview: PreviewResult, draft: RuleDraft, tried: Boolean = false) =
        statusWords(preview, draft, sampled = true, tried = tried, elsewhere = false)

    @Test
    fun aRuleWithMistakesSaysSoInPlaceOfAResult() {
        val report = reportOf(Bank.rule("Pay {nothing}"), "Pay 100 \u20bd")

        assertEquals(R.string.rules_outcome_own_mistakes, report.headline.id)
    }

    @Test
    fun thePurposeDecidesWhichSectionsThereAre() {
        assertEquals(Section.entries, sectionsOf(Purpose.OPERATION))
        assertEquals(listOf(Section.SOURCE, Section.NAME, Section.CONDITIONS), sectionsOf(Purpose.EXCLUSION))
        assertEquals(
            listOf(Section.SOURCE, Section.NAME, Section.CONDITIONS, Section.DETAILS, Section.READS, Section.IGNORED),
            sectionsOf(Purpose.ADDITION),
        )
    }

    @Test
    fun anErrorBelongsToTheSectionThatShowsItsField() {
        fun of(place: RulePlace) = sectionOf(DraftError.OfRule(RuleError(place, RuleProblem.Missing)))

        assertEquals(Section.SOURCE, sectionOf(DraftError.NoInstitution))
        assertEquals(Section.OPERATION, of(RulePlace.Value(ValuePart.ACCOUNT)))
        assertEquals(Section.DETAILS, of(RulePlace.Value(ValuePart.CARD)))
        assertEquals(Section.DEFAULTS, of(RulePlace.DefaultAt(0)))
        assertEquals(Section.NUMBERS, of(RulePlace.AssumedCurrency))
        assertEquals(Section.SIGNS, of(RulePlace.CurrencySignAt(0)))
    }

    @Test
    fun whatIsNotYetFilledInIsOnlyMarkedAfterASave() {
        val missing = DraftError.OfRule(RuleError(RulePlace.Name, RuleProblem.Blank))
        val wrong = DraftError.OfRule(RuleError(RulePlace.Name, RuleProblem.TooLong(100)))

        assertEquals(listOf(wrong), shownErrors(listOf(missing, wrong), tried = false))
        assertEquals(listOf(missing, wrong), shownErrors(listOf(missing, wrong), tried = true))
    }

    @Test
    fun theOrderButtonsMoveByOnePlace() {
        assertEquals(listOf("b", "a", "c"), listOf("a", "b", "c").moved(1, -1))
        assertEquals(listOf("a", "c", "b"), listOf("a", "b", "c").moved(1, 1))
        assertEquals(listOf("a", "b", "c"), listOf("a", "b", "c").moved(0, -1))
        assertEquals(listOf("a", "b", "c"), listOf("a", "b", "c").moved(2, 1))
    }

    @Test
    fun aFieldGroupIsSwitchedAsAWhole() {
        val body = FieldGroup.MESSAGE.fields

        assertEquals(body, setOf(SourceField.TITLE).toggled(FieldGroup.MESSAGE, true) - SourceField.TITLE)
        assertEquals(emptySet<SourceField>(), setOf(SourceField.TEXT).toggled(FieldGroup.MESSAGE, false))
    }

    @Test
    fun theSampleShowsEqualFieldsOnceWithTheirMarks() {
        val event = Bank.event(fields = NotificationText(title = "Bank", text = "Pay 5\nBalance 7", bigText = "Pay 5\nBalance 7"))
        val fragment = skobkin.bankrobber.finance.rules.Fragment(SourceField.BIG_TEXT, null, 10, 13)

        val blocks = sampleBlocks(event, listOf(fragment to Value.BOOKED))

        assertEquals(listOf(listOf(SourceField.TITLE), listOf(SourceField.TEXT, SourceField.BIG_TEXT)), blocks.map { it.fields })
        assertEquals(listOf("Pay 5", "Balance 7"), blocks[1].lines.map { it.text })
        assertEquals(emptyList<Mark>(), blocks[1].lines[0].marks)
        assertEquals(listOf(Mark(4, 7, Value.BOOKED)), blocks[1].lines[1].marks)
    }

    @Test
    fun aLineOfTheSampleFillsAnEmptyWayToReadOrAddsOne() {
        val draft = RuleDraft.of(Bank.rule()).copy(reads = emptyList())

        val added = draft.withLine("Pay {5} \u20bd", listOf(SourceField.BIG_TEXT))!!
        assertEquals("Pay {{5}} \u20bd", added.reads.single().options.single().pattern.template)
        assertEquals(FieldGroup.MESSAGE.fields, added.reads.single().fields)

        val blank = added.copy(reads = listOf(Bank.read("")))
        assertEquals("Got 7", blank.withLine("Got 7", listOf(SourceField.TEXT))!!.reads.single().options.single().pattern.template)
    }

    @Test
    fun aLineOfTheSampleBecomesAConditionOfAnExclusion() {
        val draft = RuleDraft.of(Bank.rule()).copy(purpose = Purpose.EXCLUSION, all = emptyList())

        val next = draft.withLine(" Declined ", listOf(SourceField.TEXT))!!

        assertEquals(listOf("Declined"), next.all.single().texts)
    }

    @Test
    fun whatBelongsToAnotherInstitutionIsFoundInItsSection() {
        val values = Values(account = Bank.elsewhere, card = Bank.mir)
        val draft = RuleDraft.of(Bank.rule("Pay {booked}", values = values))
        assertEquals(setOf(Section.OPERATION), draft.foreignSections(Bank.catalog))

        val moved = draft.copy(institutionId = Bank.other, defaults = listOf(DraftDefault(accountId = Bank.black)))
        assertEquals(setOf(Section.DETAILS, Section.DEFAULTS), moved.foreignSections(Bank.catalog))
    }

    @Test
    fun aRuleForMoneyThatMovesOneWayIsOfferedNothingOfATransfer() {
        val forTransfer = listOf(Placeholder.RECEIVED, Placeholder.TO_ACCOUNT, Placeholder.TO_CARD)
        fun all(type: TransactionType?) =
            placeholderChoices(Purpose.OPERATION, type, "").let { it.common + it.more }

        for (type in listOf(TransactionType.EXPENSE, TransactionType.INCOME)) {
            assertEquals(Placeholder.entries - forTransfer.toSet(), all(type).sorted())
            assertEquals(listOf("{toCard}"), transferOnly(Purpose.OPERATION, type, "Pay {booked} to {toCard}"))
        }
        assertEquals(Placeholder.entries, all(null).sorted())
        assertEquals(emptyList<String>(), transferOnly(Purpose.OPERATION, null, "{received}"))
        assertEquals(listOf("{received}"), transferOnly(Purpose.OPERATION, TransactionType.EXPENSE, "(?P<received>x)"))
    }

    @Test
    fun onlyTheUsualPlaceholdersAreShownAtFirstAndEachOnlyOnce() {
        val purchase = placeholderChoices(Purpose.OPERATION, TransactionType.EXPENSE, "Pay {booked}")
        assertEquals(listOf(Placeholder.CARD, Placeholder.MERCHANT, Placeholder.ANY), purchase.common)
        assertFalse(Placeholder.BOOKED in purchase.more)

        val addition = placeholderChoices(Purpose.ADDITION, null, "")
        assertEquals(
            listOf(Placeholder.MERCHANT, Placeholder.DESCRIPTION, Placeholder.DATE, Placeholder.TIME, Placeholder.ANY),
            (addition.common + addition.more).sorted(),
        )
    }

    @Test
    fun onlyPostedNotificationsOfTheChosenAppCanBeTried() {
        fun stored(id: String, type: EventType = EventType.POSTED, summary: Boolean = false, app: String = Bank.APP) =
            StoredEvent(1, Bank.event("x", id = id).copy(type = type, isGroupSummary = summary, packageName = app), null)
        val events = listOf(
            stored("posted"),
            stored("removed", type = EventType.REMOVED),
            stored("summary", summary = true),
            stored("other", app = "com.example.other"),
        )

        assertEquals(listOf("posted"), sampleChoices(events, Bank.APP).map { it.event.id })
        assertEquals(listOf("posted", "other"), sampleChoices(events, "").map { it.event.id })
    }

    @Test
    fun aPlaceholderGoesWhereTheCursorIsButNotIntoAnother() {
        assertEquals("Pay {booked}", insertPlaceholder("Pay ", 4, Placeholder.BOOKED))
        assertEquals("{card}{booked}", insertPlaceholder("{booked}", 0, Placeholder.CARD))
        // Behind a brace that was typed to begin one, but not behind one that means itself.
        assertEquals("Pay {booked} at", insertPlaceholder("Pay { at", 5, Placeholder.BOOKED))
        assertEquals("Pay {{{booked}", insertPlaceholder("Pay {{", 6, Placeholder.BOOKED))
        assertNull(insertPlaceholder("{booked}", 3, Placeholder.CARD))
    }
}
