package skobkin.bankrobber.ui.finance.rules

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.rules.CompiledRules
import skobkin.bankrobber.finance.rules.ErrorReason
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.NumberFormat
import skobkin.bankrobber.finance.rules.Outcome
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Read
import skobkin.bankrobber.finance.rules.Reason
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.SourceField
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.finance.rules.evaluate
import skobkin.bankrobber.finance.transactions.CategoryDirection
import skobkin.bankrobber.finance.transactions.LookupItem
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupSnapshot
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.NotificationText

/**
 * What the texts of the editor advise is done here, on one example each, to see that it helps, and that a
 * notification read right before is not read differently after it.
 */
class RuleAdviceTest {
    private val strings = File("src/main/res/values/strings_rules.xml").readText()

    private fun says(name: String, words: String) {
        val text = checkNotNull(Regex("<string name=\"$name\">(.*?)</string>").find(strings)).groupValues[1]
        assertTrue("$name: $text", text.contains(words, ignoreCase = true))
    }

    private val expense = Values(TransactionType.EXPENSE, account = Bank.black)

    private fun run(
        rule: Rule,
        text: String,
        vararg others: Rule,
        catalog: FinanceCatalog = Bank.catalog,
        lookups: LookupState = LookupState.NotConfigured,
    ) = evaluate(Bank.event(text), CompiledRules.of(listOf(rule) + others), catalog, true, lookups)

    private fun rule(vararg templates: String, values: Values = expense) = Bank.rule(*templates, values = values)

    private fun Evaluation.reasons() = openPoints.mapNotNull { it.reason.takeIf { reason -> reason != Reason.ISSUE } }

    private fun Evaluation.shop(rule: Rule) = report(this, rule.id, true, emptyMap()).values
        .firstOrNull { it.label.id == skobkin.bankrobber.R.string.rules_value_merchant }
        ?.shown?.map { (it as Shown.Plain).text }?.single()

    /** The advice led to a result with nothing left to answer. */
    private fun helps(reason: Reason, before: Evaluation, after: Evaluation) {
        assertTrue("$reason expected, got ${before.reasons()} ${before.outcome} ${before.error}", reason in before.reasons())
        assertEquals("${after.reasons()}", emptyList<Reason>(), after.reasons())
        assertEquals(Outcome.COMPLETE, after.outcome)
    }

    /**
     * A notification that [before] read right stays read the same after the advice, or is left to the user.
     * The advice may add a value, but never changes or drops one of a complete result.
     */
    private fun keeps(before: Rule, after: Rule, second: String, catalog: FinanceCatalog = Bank.catalog) {
        fun Evaluation.values(rule: Rule) =
            report(this, rule.id, true, emptyMap()).values.associate { it.label.id to it.shown }
        val was = run(before, second, catalog = catalog)
        assertEquals("$second: ${was.reasons()}", Outcome.COMPLETE, was.outcome)
        val now = run(after, second, catalog = catalog)
        if (now.outcome == Outcome.REVIEW) return
        assertEquals("$second: ${now.reasons()}", Outcome.COMPLETE, now.outcome)
        val read = now.values(after)
        for ((label, shown) in was.values(before)) assertEquals(second, shown, read[label])
    }

    // Hints under the sections.

    @Test
    fun oneWordingHoldsWhatStandsTogether() {
        says("rules_reads_hint", "One wording can hold several placeholders.")
        says("rules_reads_hint", "only for something that stands elsewhere")
        val one = rule("Pay {booked} at {merchant} from {account}")
        assertEquals("Coffee House", run(one, "Pay 100 \u20bd at Coffee House from Black").shop(one))
        for (from in listOf("Black", "Black Card")) {
            keeps(rule("Pay {booked}"), one, "Pay 250 \u20bd at Tea Room from $from")
        }
        // Elsewhere, in the title: a pattern of its own.
        val titled = Read(setOf(SourceField.TITLE), listOf(Bank.template("Payment at {merchant}")))
        val apart = rule("Pay {booked}").let { it.copy(reads = it.reads + titled) }
        val event = Bank.event(fields = NotificationText(title = "Payment at Coffee House", text = "Pay 100 \u20bd"))
        val result = evaluate(event, CompiledRules.of(listOf(apart)), Bank.catalog, true, LookupState.NotConfigured)
        assertEquals("Coffee House", result.shop(apart))
        val other = NotificationText(title = "Payment at Tea Room", text = "Pay 250 \u20bd")
        val second = evaluate(Bank.event(fields = other), CompiledRules.of(listOf(apart)), Bank.catalog, true, LookupState.NotConfigured)
        assertEquals(Outcome.COMPLETE, second.outcome)
        assertEquals("Tea Room", second.shop(apart))
    }

    @Test
    fun theTipsHelp() {
        val short = "Bought for 100 \u20bd, gift for 2"
        helps(Reason.SEVERAL_OPERATIONS, run(rule("for {booked}"), short), run(rule("Bought for {booked}, gift"), short))
        keeps(rule("for {booked}"), rule("Bought for {booked}, gift"), "Bought for 250 \u20bd")

        val balance = "Pay 100 \u20bd at Coffee House. Balance 3 000 \u20bd"
        val withBalance = rule("Pay {booked} at {merchant}. Balance {any}")
        val balanced = run(withBalance, balance)
        assertEquals(Outcome.COMPLETE, balanced.outcome)
        assertEquals("Coffee House", balanced.shop(withBalance))
        keeps(rule("Pay {booked} at {merchant}."), withBalance, "Pay 250 \u20bd at Tea Room.")
        keeps(rule("Pay {booked} {any}"), withBalance, "Pay 250 \u20bd at Tea Room. Balance 90 \u20bd")
        keeps(rule("Pay {booked}"), withBalance, "Pay 250 \u20bd")
        // A wording that ends before the balance leaves that amount unexplained.
        val cut = run(rule("Pay {booked} at {merchant}. Balance"), balance)
        assertTrue(Reason.SEVERAL_OPERATIONS in cut.reasons())

        val shop = "Pay 250 \u20bd TOP SHOP"
        val added = rule("Pay {booked} {merchant}")
        helps(Reason.TWO_CURRENCIES, run(rule("Pay {booked}"), shop), run(added, shop))
        assertEquals("TOP SHOP", run(added, shop).shop(added))
        keeps(rule("Pay {booked}"), added, "Pay 300 \u20bd")
        keeps(rule("Pay {booked}"), added, "Pay 300 \u20bd Cafe 24")

        val card = "Pay 100 \u20bd. Card *0007"
        val oneCard = Bank.catalog.without(cards = listOf(Bank.subs))
        assertEquals(Outcome.COMPLETE, run(rule("Pay {booked}. Card {card}"), card, catalog = oneCard).outcome)
        assertTrue(run(rule("Pay {booked}. Card *{card}"), card, catalog = oneCard).outcome != Outcome.COMPLETE)

        val second = "Pay 100 \u20bd at Coffee House\nMIR *0007 \u00b7 12 340 \u20bd"
        val before = run(rule("{booked}"), second)
        helps(Reason.SEVERAL_OPERATIONS, before, run(rule("Pay {booked} at {merchant}\nMIR *0007 \u00b7 {any}"), second))
        helps(Reason.SEVERAL_OPERATIONS, before, run(rule("{booked}").copy(ignoredLines = listOf("MIR")), second))
        keeps(rule("{booked}"), rule("Pay {booked} at {merchant}\nMIR *0007 \u00b7 {any}"), "Pay 250 \u20bd at Tea Room")
        keeps(rule("{booked}"), rule("{booked}").copy(ignoredLines = listOf("MIR")), "Pay 250 \u20bd at Tea Room")

        val income = Values(TransactionType.INCOME, account = Bank.black)
        val top = "Topped up by 500 \u20bd. Balance 900 \u20bd"
        assertEquals(Outcome.COMPLETE, run(rule("Topped up by {booked}. Balance {any}", values = income), top).outcome)
        keeps(
            rule("Topped up by {booked}", values = income),
            rule("Topped up by {booked}. Balance {any}", values = income),
            "Topped up by 700 \u20bd",
        )
    }

    @Test
    fun theHintsAboutLinesSignsAndRegularExpressionsHelp() {
        val lines = "Pay 100 \u20bd\nBalance 3 000 \u20bd"
        assertEquals(Outcome.COMPLETE, run(rule("Pay {booked}").copy(ignoredLines = listOf("Balance")), lines).outcome)
        keeps(rule("Pay {booked}"), rule("Pay {booked}").copy(ignoredLines = listOf("Balance")), "Pay 250 \u20bd")

        val unsigned = rule("Pay {booked}").copy(currencyTokens = emptyMap())
        val signed = unsigned.copy(currencyTokens = mapOf("pts" to Bank.rub))
        helps(Reason.UNKNOWN_CURRENCY, run(unsigned, "Pay 100 pts"), run(signed, "Pay 100 pts"))
        keeps(unsigned, signed, "Pay 250 RUB")

        fun words(word: String) = Bank.rule(values = expense).copy(
            reads = listOf(Bank.read(Bank.regex("$word (?P<booked>\\d+ \u20bd) at (?P<merchant>.+)"))),
        )
        val regex = words("\\p{L}+")
        keeps(words("[A-Za-z]+"), regex, "Pay 250 \u20bd at Tea Room")
        assertEquals(Outcome.COMPLETE, run(regex, "\u041e\u043f\u043b\u0430\u0442\u0430 100 \u20bd at Coffee House").outcome)
    }

    // Reasons, in the order of their enum.

    @Test
    fun aConflictIsResolvedByKeepingOneOrByMoreWords() {
        says("rules_reason_conflict", "If the wording fits at two places, write more of the words around it.")
        val text = "Pay 100 \u20bd from Black"
        val both = rule("Pay {booked} from {account}", values = expense.copy(account = Bank.blackCard))
        helps(Reason.CONFLICT, run(both, text), run(both.copy(values = Values(TransactionType.EXPENSE)), text))
        keeps(both, both.copy(values = Values(TransactionType.EXPENSE)), "Pay 250 \u20bd from Black Card")

        val twice = "Pay 100 \u20bd at A; then at B;"
        helps(
            Reason.CONFLICT,
            run(rule("Pay {booked}", "at {merchant};"), twice),
            run(rule("Pay {booked}", "\u20bd at {merchant};"), twice),
        )
        keeps(
            rule("Pay {booked}", "at {merchant};"),
            rule("Pay {booked}", "\u20bd at {merchant};"),
            "Pay 250 \u20bd at Tea Room;",
        )
    }

    @Test
    fun aBalanceIsNamedOrItsOwnLineSkipped() {
        says("rules_reason_several_operations", "if it is on a line of its own, add that line under Lines to skip")
        val same = "Pay 100 \u20bd at Coffee House. Balance 3 000 \u20bd"
        val plain = rule("Pay {booked} at {merchant}")
        helps(Reason.SEVERAL_OPERATIONS, run(plain, same), run(rule("Pay {booked} at {merchant}. Balance {any}"), same))
        keeps(plain, rule("Pay {booked} at {merchant}. Balance {any}"), "Pay 250 \u20bd at Tea Room.")
        keeps(rule("Pay {booked} {any}"), rule("Pay {booked} at {merchant}. Balance {any}"), "Pay 250 \u20bd at Tea Room. Balance 90 \u20bd")
        val apart = "Pay 100 \u20bd at Coffee House\nBalance 3 000 \u20bd"
        val any = rule("{booked}")
        helps(Reason.SEVERAL_OPERATIONS, run(any, apart), run(any.copy(ignoredLines = listOf("Balance")), apart))
        keeps(any, any.copy(ignoredLines = listOf("Balance")), "Pay 250 \u20bd")
        // Skipping the word does nothing on one line, as the text says.
        assertTrue(Reason.SEVERAL_OPERATIONS in run(plain.copy(ignoredLines = listOf("Balance")), same).reasons())
        // Digits that are no amount are enough for this reason if no wording fits.
        says("rules_reason_several_operations", "If there is no other amount, the wording does not fit: check the words around")
        val card = "Card *0007. Pay 100 \u20bd in Coffee House"
        helps(Reason.SEVERAL_OPERATIONS, run(plain, card), run(rule("Pay {booked} in {merchant}"), card))
    }

    @Test
    fun amountsOfTwoRulesAreReadByOne() {
        says("rules_reason_money_from_several_rules", "Let one rule read all amounts.")
        val text = "Pay 100 \u20bd (2 USD)"
        val booked = rule("Pay {booked} ({any})")
        val original = Bank.rule("Pay {any} ({original})", number = 2, values = Values())
        val both = rule("Pay {booked} ({original})")
        helps(Reason.MONEY_FROM_SEVERAL_RULES, run(booked, text, original), run(both, text))
        keeps(booked, both, "Pay 250 \u20bd (3 USD)")
        keeps(rule("Pay {booked}"), both, "Pay 250 \u20bd")
    }

    @Test
    fun amountsOfTwoFieldsAreReadByOneRule() {
        val titled = Read(setOf(SourceField.TITLE), listOf(Bank.template("Purchase {original}")))
        val event = Bank.event(fields = NotificationText(title = "Purchase 2 USD", text = "Pay 100 \u20bd at Coffee House"))
        fun result(vararg rules: Rule) =
            evaluate(event, CompiledRules.of(rules.toList()), Bank.catalog, true, LookupState.NotConfigured)
        val booked = rule("Pay {booked} at {merchant}")
        val original = Bank.rule(number = 2, values = Values()).copy(reads = listOf(titled))
        helps(Reason.MONEY_FROM_SEVERAL_RULES, result(booked, original), result(booked.copy(reads = booked.reads + titled)))
    }

    @Test
    fun aNumberThatCannotBeReadIsEnteredByHand() {
        for (name in listOf("invalid", "partial", "malformed", "truncated")) {
            says("rules_reason_${name}_number", "enter the amount by hand")
        }
        // No wording takes these: the text itself is the trouble.
        val plain = rule("Pay {booked}")
        for ((reason, text) in listOf(
            Reason.INVALID_NUMBER to "Pay 0 \u20bd",
            Reason.PARTIAL_NUMBER to "Pay 100 \u20bd 50 \u043a\u043e\u043f.",
            Reason.MALFORMED_NUMBER to "Pay 5 \u0442\u044b\u0441. \u20bd",
            Reason.TRUNCATED_NUMBER to "Pay 12\u2026",
        )) {
            val found = run(plain, text).reasons()
            assertTrue("$text: $found", reason in found)
        }
    }

    @Test
    fun anAmbiguousNumberAndASignAreSettledUnderNumberFormat() {
        val plain = rule("Pay {booked}")
        helps(
            Reason.AMBIGUOUS_NUMBER,
            run(plain, "Pay 1,234 \u20bd"),
            run(plain.copy(numbers = NumberFormat.DOT_DECIMAL), "Pay 1,234 \u20bd"),
        )
        for (second in listOf("Pay 250,50 \u20bd", "Pay 1 234,5 \u20bd")) {
            keeps(plain, plain.copy(numbers = NumberFormat.DOT_DECIMAL), second)
        }
        keeps(plain, plain.copy(numbers = NumberFormat.COMMA_DECIMAL), "Pay 250.50 \u20bd")
        assertEquals(
            Outcome.COMPLETE,
            run(plain.copy(numbers = NumberFormat.DOT_DECIMAL), "Pay 12,500.00 \u20bd").outcome,
        )
        says("rules_reason_sign", "enter the amount by hand")
        helps(Reason.SIGN, run(plain, "Pay -100 \u20bd"), run(plain.copy(signGivesType = true), "Pay -100 \u20bd"))
        keeps(plain, plain.copy(signGivesType = true), "Pay 250 \u20bd")
        // The type of a transfer is no matter of the sign.
        says("rules_reason_sign", "For a transfer, or if it is a dash with spaces around it, copy it into the wording.")
        fun move(template: String) = rule(
            template, values = Values(TransactionType.TRANSFER, account = Bank.black, toAccount = Bank.blackCard),
        ).copy(sameAmountOnBothSides = true)
        val moved = "Move -100 \u20bd"
        helps(Reason.SIGN, run(move("Move {booked}"), moved), run(move("Move -{booked}"), moved))
        assertTrue(Reason.CONFLICT in run(move("Move {booked}").copy(signGivesType = true), moved).reasons())
        val dash = "Salary - 100 \u20bd"
        helps(Reason.SIGN, run(rule("Salary {booked}"), dash), run(rule("Salary - {booked}"), dash))
    }

    @Test
    fun aCurrencyIsNamedPutAsideByTheShopOrEnteredByHand() {
        says("rules_reason_unknown_currency", "If it is not, enter the amount by hand.")
        val plain = rule("Pay {booked}")
        for (text in listOf("Pay 100 Coffee House", "Pay 100 TOP SHOP")) {
            assertTrue(Reason.UNKNOWN_CURRENCY in run(plain, text).reasons())
        }
        val shop = "Pay 250 \u20bd TOP SHOP"
        helps(Reason.TWO_CURRENCIES, run(plain, shop), run(rule("Pay {booked} {merchant}"), shop))
        keeps(plain, rule("Pay {booked} {merchant}"), "Pay 300 \u20bd")

        val none = plain.copy(currencyTokens = emptyMap())
        helps(Reason.NO_CURRENCY, run(none, "Pay 100"), run(none.copy(assumedCurrency = Bank.rub), "Pay 100"))
        keeps(none, none.copy(assumedCurrency = Bank.rub), "Pay 5 RUB")
        // One is assumed, but the word behind the amount is the code of another one.
        says("rules_reason_no_currency", "If a shop name begins with that word, put {merchant} there.")
        val behind = none.copy(assumedCurrency = Bank.rub)
        val named = behind.copy(reads = rule("Pay {booked}, {merchant}").reads)
        helps(Reason.NO_CURRENCY, run(behind, "Pay 100, TOP SHOP"), run(named, "Pay 100, TOP SHOP"))
        keeps(behind, named, "Pay 250, Coffee House")
        // An amount in that currency is still not taken for one in the chosen currency.
        assertTrue(Reason.UNKNOWN_CURRENCY in run(named, "Pay 250 TOP, Hotel").reasons())
        // "dollars" can be those of another country than the word stands for.
        says("rules_reason_no_currency", "If the word means the chosen currency, add it under Currency signs as the chosen currency")
        val told = behind.copy(currencyTokens = mapOf("dollars" to Bank.rub))
        helps(Reason.NO_CURRENCY, run(behind, "Pay 100, dollars"), run(told, "Pay 100, dollars"))
        keeps(behind, told, "Pay 250, Coffee House")
        val other = "Pay 100 \u20bd, 2"
        val original = rule("Pay {booked}, {original}")
        assertTrue(Reason.NO_CURRENCY in run(original, other).reasons())
        assertTrue(Reason.NO_CURRENCY !in run(rule("Pay {booked}, {any}"), other).reasons())
        // Taking {original} out also drops it where it was read with its currency: not checked here.
    }

    @Test
    fun namesAreToldApartOrChosenInTheRule() {
        says("rules_reason_ambiguous_name_end", "If there are none, enter them by hand.")
        val digits2 = Bank.catalog.renamed(Bank.blackCard, "Black 2")
        val nameless = Values(TransactionType.EXPENSE)
        val before = run(rule("From {account} {booked}", values = nameless), "From Black 2 250 \u20bd", catalog = digits2)
        val between = rule("From {account}, sum {booked}", values = nameless)
        helps(Reason.AMBIGUOUS_NAME_END, before, run(between, "From Black 2, sum 250 \u20bd", catalog = digits2))
        keeps(rule("From {account} {booked}", values = nameless), between, "From Black 250 \u20bd")
        // The same for a shop that only a space parts from another text.
        says("rules_reason_ambiguous_name_end", "Put some words or a sign of the text between them.")
        val cups = "Pay 100 \u20bd Coffee House: two cups"
        helps(
            Reason.AMBIGUOUS_NAME_END,
            run(rule("Pay {booked} {merchant} {description}"), cups),
            run(rule("Pay {booked} {merchant}: {description}"), cups),
        )

        val free = Values(TransactionType.EXPENSE)
        val named = Bank.catalog.renamed(Bank.blackCard, "Travel")
        val byName = rule("Pay {booked}. From {account}", values = free)
        helps(
            Reason.UNKNOWN_NAME,
            run(byName, "Pay 100 \u20bd. From Travel"),
            run(byName, "Pay 100 \u20bd. From Travel", catalog = named),
        )

        // A longer name begins the same way: the words that follow it end it.
        says("rules_reason_ambiguous_name", "If it still fits several, enter it by hand.")
        val longer = "Pay 100 \u20bd from Black Card today"
        val open = rule("Pay {booked} from {account} {any}", values = free)
        val ended = rule("Pay {booked} from {account} today", values = free)
        helps(Reason.AMBIGUOUS_NAME, run(open, longer), run(ended, longer))
        for (second in listOf("Pay 250 \u20bd from Black today", "Pay 250 \u20bd from Black yesterday")) {
            keeps(open, ended, second)
        }

        // Or it begins before this one, where {any} takes its first word.
        says("rules_reason_ambiguous_name", "Write the words before and after the name into the wording.")
        val joint = Bank.catalog.renamed(Bank.blackCard, "Joint Black")
        val loose = rule("Pay {booked} {any} {account}", values = free)
        val led = rule("Pay {booked} {account}", values = free)
        val fromJoint = "Pay 100 \u20bd Joint Black"
        helps(Reason.AMBIGUOUS_NAME, run(loose, fromJoint, catalog = joint), run(led, fromJoint, catalog = joint))
        keeps(loose, led, "Pay 250 \u20bd from Black", catalog = joint)

        // Only a rule for one card alone may stop reading the name.
        says("rules_reason_ambiguous_name", "Only if this rule is for one account or card alone")
        val digits = "Pay 100 \u20bd. Card *0007"
        // One card, however a notification names it.
        val one = listOf(Bank.contains("*0007").copy(texts = listOf("*0007", "MIR")))
        val twoCards = rule("Pay {booked}. Card {card}").copy(all = one)
        val chosen = rule("Pay {booked}. Card {any}", values = expense.copy(card = Bank.mir)).copy(all = one)
        helps(Reason.AMBIGUOUS_NAME, run(twoCards, digits), run(chosen, digits))
        keeps(twoCards, chosen, "Pay 250 \u20bd. Card MIR")
        says("rules_reason_ambiguous_name", "Between a shop and {any}, keep a word or sign of the text.")
        val behindShop = rule("Pay {booked} {merchant} *{any}", values = expense.copy(card = Bank.mir)).copy(all = one)
        helps(
            Reason.AMBIGUOUS_NAME,
            run(rule("Pay {booked} {merchant} {card}").copy(all = one), "Pay 100 \u20bd Coffee *0007"),
            run(behindShop, "Pay 100 \u20bd Coffee *0007"),
        )
        assertEquals("Tea Room", run(behindShop, "Pay 250 \u20bd Tea Room *0007").shop(behindShop))

        says("rules_reason_archived_name", "Restore it, or enter the operation by hand.")
        val archived = Bank.catalog.setAccountArchived(Bank.blackCard, true)
        assertTrue(Reason.ARCHIVED_NAME in run(byName, "Pay 100 \u20bd. From Black Card", catalog = archived).reasons())
    }

    @Test
    fun accountsThatDoNotGoTogetherAreChosenAnewInTheRule() {
        val text = "Pay 100 \u20bd"
        val good = rule("Pay {booked}")
        fun with(values: Values) = rule("Pay {booked}", values = values)
        fun otherwise(accounts: List<AccountId>) =
            with(Values(TransactionType.EXPENSE)).copy(defaults = accounts.map { Bank.default(it) })

        helps(Reason.BROKEN_REFERENCE, run(with(expense.copy(account = Bank.elsewhere)), text), run(good, text))
        val card = with(Values(TransactionType.EXPENSE, card = Bank.flex))
        val shared = Bank.catalog.linked(Bank.flex, setOf(Bank.black, Bank.blackCard))
        helps(
            Reason.NOT_ONE_ACCOUNT_FOR_CARD,
            run(card, text, catalog = shared),
            run(with(Values(TransactionType.EXPENSE, account = Bank.black, card = Bank.flex)), text, catalog = shared),
        )
        val moved = Bank.catalog.linked(Bank.mir, setOf(Bank.blackCard))
        val byCard = rule("Pay {booked}. Card {card}", values = Values(TransactionType.EXPENSE))
        keeps(byCard, rule("Pay {booked}. Card {card}"), "Pay 250 \u20bd. Card MIR", catalog = moved)
        helps(Reason.CONFLICTING_DEFAULTS, run(otherwise(listOf(Bank.black, Bank.blackCard)), text), run(otherwise(listOf(Bank.black)), text))
        helps(Reason.DEFAULT_IN_OTHER_CURRENCY, run(otherwise(listOf(Bank.dram)), text), run(otherwise(listOf(Bank.black)), text))
        // Of two, the one in the currency of the amount is not taken either.
        says("rules_reason_default_in_other_currency", "do not add a second account: make a rule for each currency")
        assertTrue(Reason.CONFLICTING_DEFAULTS in run(otherwise(listOf(Bank.dram, Bank.black)), text).reasons())
        fun inCurrency(number: Int, sign: String, account: AccountId) = otherwise(listOf(account))
            .copy(id = Bank.ruleId(number), all = listOf(Bank.contains(sign)))
        val rubles = inCurrency(1, "\u20bd", Bank.black)
        val drams = inCurrency(2, "AMD", Bank.dram)
        for ((paid, account) in listOf(text to Bank.black, "Pay 100 AMD" to Bank.dram)) {
            val result = run(rubles, paid, drams)
            assertEquals("$paid: ${result.reasons()}", Outcome.COMPLETE, result.outcome)
            assertEquals(account, result.proposal!!.primary.accountId)
        }
        fun named(accounts: List<AccountId>) =
            otherwise(accounts).copy(reads = listOf(Bank.read(Bank.template("Pay {booked} from {account}"))))
        keeps(named(listOf(Bank.black, Bank.blackCard)), named(listOf(Bank.black)), "Pay 250 \u20bd from Black Card")
        keeps(otherwise(listOf(Bank.dram)), otherwise(listOf(Bank.black)), "Pay 250 AMD")
        helps(Reason.ACCOUNT_IN_OTHER_CURRENCY, run(with(expense.copy(account = Bank.dram)), text), run(good, text))
        says("rules_reason_account_in_other_currency", "enter the operation by hand")
        keeps(with(expense.copy(account = Bank.dram)), good, "Pay 250 AMD")
        val move = Values(TransactionType.TRANSFER, account = Bank.black, toAccount = Bank.black)
        val both = with(move).copy(sameAmountOnBothSides = true)
        helps(Reason.SAME_ACCOUNT, run(both, text), run(both.copy(values = move.copy(toAccount = Bank.blackCard)), text))
        val wrong = with(Values(TransactionType.EXPENSE, account = Bank.blackCard, card = Bank.mir))
        helps(
            Reason.CARD_NOT_LINKED,
            run(wrong, text),
            run(wrong, text, catalog = Bank.catalog.linked(Bank.mir, setOf(Bank.black, Bank.blackCard))),
        )
    }

    @Test
    fun whatOnlyATransferHasIsNotReadOtherwise() {
        val text = "Pay 100 \u20bd to Black Card"
        val read = rule("Pay {booked} to {toAccount}", values = Values(account = Bank.black))
        val transfer = read.copy(values = expense.copy(type = TransactionType.TRANSFER), sameAmountOnBothSides = true)
        helps(Reason.NOT_A_TRANSFER, run(read, text), run(transfer, text))
        helps(Reason.NOT_A_TRANSFER, run(read, text), run(rule("Pay {booked} to {any}"), text))
    }

    @Test
    fun whatDoesNotFitTheTypeOfTheListIsRemovedOrChosenAgain() {
        val food = LookupItem(LookupKind.CATEGORY, "o", "1", "Food", direction = CategoryDirection.EXPENSE)
        val salary = food.copy(externalId = "2", name = "Salary", direction = CategoryDirection.INCOME)
        val trip = LookupItem(LookupKind.LABEL, null, "3", "Trip")
        val list = LookupSnapshot("test", listOf(food, salary, trip))
        val there = LookupState.Available(list)
        val text = "Pay 100 \u20bd"
        // The type of a wording: what does not fit it can be saved, unlike beside a fixed type.
        fun with(values: Values) = rule("Pay {booked}", values = values).copy(
            reads = listOf(Bank.read(Bank.template("Pay {booked}").copy(type = values.type ?: TransactionType.EXPENSE))),
            sameAmountOnBothSides = values.type == TransactionType.TRANSFER,
        )
        fun result(values: Values, lookups: LookupState = there) = run(with(values), text, lookups = lookups)

        val move = Values(TransactionType.TRANSFER, account = Bank.black, toAccount = Bank.blackCard)
        helps(Reason.CLASSIFIED_TRANSFER, result(move.copy(labels = listOf(list.ref(trip)))), result(move))
        helps(
            Reason.CATEGORY_DIRECTION,
            result(Values(account = Bank.black, category = list.ref(salary))),
            result(Values(account = Bank.black, category = list.ref(food))),
        )
        val labelled = expense.copy(labels = listOf(list.ref(trip)))
        helps(Reason.UNVERIFIABLE_CLASSIFICATION, result(labelled, LookupState.NotConfigured), result(expense))
        val without = LookupState.Available(LookupSnapshot("test", listOf(food)))
        helps(Reason.MISSING_CLASSIFICATION, result(labelled, without), result(expense, without))
        val old = LookupState.Available(LookupSnapshot("test", listOf(trip.copy(archived = true))))
        helps(Reason.ARCHIVED_CLASSIFICATION, result(labelled, old), result(expense, old))
    }

    @Test
    fun aTextThatIsTooLongIsReadInPartOrEnteredByHand() {
        says("rules_reason_text_too_long", "enter it by hand")
        val text = "Pay 100 \u20bd at Cafe. " + "x".repeat(600)
        helps(
            Reason.TEXT_TOO_LONG,
            run(rule("Pay {booked} at {merchant}"), text),
            run(rule("Pay {booked} at {merchant}. {any}"), text),
        )
        keeps(rule("Pay {booked} at {merchant}"), rule("Pay {booked} at {merchant}. {any}"), "Pay 250 \u20bd at Tea Room")
    }

    @Test
    fun rulesThatContradictEachOtherAreNarrowed() {
        val linked = Bank.catalog.linkPackage(Bank.other, Bank.APP)
        val text = "Pay 100 \u20bd"
        val first = rule("Pay {booked}")
        val second = Bank.rule("Pay {booked}", number = 2, institution = Bank.other, values = Values(TransactionType.EXPENSE, account = Bank.elsewhere))
        val narrowed = second.copy(all = listOf(Bank.contains("Elsewhere")))
        helps(Reason.TWO_INSTITUTIONS, run(first, text, second, catalog = linked), run(first, text, narrowed, catalog = linked))
        val exclusion = second.copy(purpose = Purpose.EXCLUSION, reads = emptyList(), values = Values(), currencyTokens = emptyMap(), all = listOf(Bank.contains("Pay")))
        val spared = exclusion.copy(all = listOf(Bank.contains("Elsewhere")))
        helps(Reason.EXCLUDED_BY_OTHER_INSTITUTION, run(first, text, exclusion, catalog = linked), run(first, text, spared, catalog = linked))
    }

    // Errors that say what to do.

    @Test
    fun aPatternErrorIsGoneWhenItsAdviceIsTaken() {
        assertEquals(Outcome.COMPLETE, run(rule("Pay {booked} {{x}}"), "Pay 100 \u20bd {x}").outcome)

        val many = "a".repeat(2000)
        val broad = Bank.rule(values = expense).copy(reads = listOf(Bank.read(Bank.regex("(?P<merchant>a)"))))
        val narrow = Bank.rule(values = expense).copy(reads = listOf(Bank.read(Bank.regex("^(?P<merchant>a)"))))
        assertEquals(ErrorReason.TOO_MANY_MATCHES, run(broad, many).error)
        assertEquals(null, run(narrow, many).error)
    }

    private fun FinanceCatalog.without(cards: List<skobkin.bankrobber.finance.CardId>) =
        copy(cards = this.cards - cards.toSet())

    private fun FinanceCatalog.linked(card: skobkin.bankrobber.finance.CardId, accounts: Set<AccountId>) =
        copy(cards = cards + (card to cards.getValue(card).copy(accountIds = accounts)))

    private fun FinanceCatalog.renamed(account: AccountId, name: String) =
        copy(accounts = accounts + (account to accounts.getValue(account).copy(name = name)))
}
