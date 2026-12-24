package skobkin.bankrobber.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.Locale

class FinanceCatalogValidationTest {
    private val account = AccountId.random()
    private val card = CardId.random()
    private val custom = CurrencyId.random()
    private val catalog = baseCatalog().withAccount(account).withCard(card)

    private fun tether(code: String = "USDT", name: String = "Tether", symbol: String? = null, precision: Int = 6) =
        CurrencyDetails(code, name, symbol, precision)

    /** Every way to save a name, for all four kinds of entity. */
    private fun nameSavers(name: String): List<() -> FinanceCatalog> = listOf(
        { catalog.addInstitution(InstitutionId.random(), name, null) },
        { catalog.editInstitution(bank, name, null) },
        { catalog.addAccount(AccountId.random(), bank, AccountDetails(name, euro)) },
        { catalog.editAccount(account, AccountDetails(name, euro)) },
        { catalog.addCard(CardId.random(), bank, CardDetails(name)) },
        { catalog.editCard(card, CardDetails(name)) },
        { catalog.addCustomCurrency(custom, tether(name = name)) },
        { catalog.editCurrency(euro, CurrencyDetails("EUR", name, null, 2)) },
    )

    private fun notesSavers(notes: String): List<() -> FinanceCatalog> = listOf(
        { catalog.addInstitution(InstitutionId.random(), "Name", notes) },
        { catalog.editInstitution(bank, "Name", notes) },
        { catalog.addAccount(AccountId.random(), bank, AccountDetails("Name", euro, notes = notes)) },
        { catalog.editAccount(account, AccountDetails("Name", euro, notes = notes)) },
        { catalog.addCard(CardId.random(), bank, CardDetails("Name", notes = notes)) },
        { catalog.editCard(card, CardDetails("Name", notes = notes)) },
    )

    private fun aliasSavers(aliases: List<String>): List<() -> FinanceCatalog> = listOf(
        { catalog.addAccount(AccountId.random(), bank, AccountDetails("Name", euro, aliases)) },
        { catalog.editAccount(account, AccountDetails("Name", euro, aliases)) },
        { catalog.addCard(CardId.random(), bank, CardDetails("Name", aliases = aliases)) },
        { catalog.editCard(card, CardDetails("Name", aliases = aliases)) },
    )

    private fun assertRefused(expected: Violation, savers: List<() -> FinanceCatalog>) =
        savers.forEach { save -> assertEquals(expected, violation { save() }) }

    @Test
    fun namesAreTrimmed() {
        val saved = catalog.editInstitution(bank, "  Example \u00a0Bank \n", null)
        assertEquals("Example \u00a0Bank", saved.institutions.getValue(bank).name)
        val currency = catalog.addCustomCurrency(custom, tether(name = " Tether ", symbol = " ₮ "))
        assertEquals("Tether", currency.currencies.getValue(custom).name)
        assertEquals("₮", currency.currencies.getValue(custom).symbol)
    }

    @Test
    fun blankNamesAreRefused() {
        for (blank in listOf("", "  ", "\n\t")) assertRefused(Violation.NameBlank, nameSavers(blank))
    }

    @Test
    fun namesWithoutAVisibleCharacterAreRefused() {
        for (invisible in listOf("\u200B", "\uFEFF\u200D", "\u0000", " \u202E \u0007 ", "\uDB40\uDC41")) {
            assertRefused(Violation.NameBlank, nameSavers(invisible))
        }
    }

    /** Unicode calls them letters, marks or symbols, but nothing of them is seen. */
    @Test
    fun fillersAreInvisibleWhateverTheirCategory() {
        val fillers = listOf(
            "\u3164", "\uFFA0", "\u115F\u1160", "\u2800", "\u034F", "\u17B4", "\u17B5", "\u180B", "\uFE0F",
            "\uDB40\uDD00",
        )
        for (filler in fillers) {
            assertRefused(Violation.NameBlank, nameSavers(filler))
            assertRefused(Violation.AliasBlank, aliasSavers(listOf("a", filler)))
            assertEquals(Violation.CodeInvalid, violation { catalog.addCustomCurrency(custom, tether("USD$filler")) })
        }
        val heart = "\u2764\uFE0F"
        assertEquals(heart, catalog.editInstitution(bank, heart, null).institutions.getValue(bank).name)
    }

    @Test
    fun otherTextWithoutAVisibleCharacterIsBlankToo() {
        for (invisible in listOf("\u200B", "\uFEFF\u200D", " \u202E \u0007 ")) {
            val currency = catalog.addCustomCurrency(custom, tether(symbol = invisible))
            assertNull(currency.currencies.getValue(custom).symbol)
            assertNull(catalog.editInstitution(bank, "Name", invisible).institutions.getValue(bank).notes)
            assertRefused(Violation.AliasBlank, aliasSavers(listOf("a", invisible)))
        }
    }

    @Test
    fun invisibleCharactersBesideVisibleOnesStayInNames() {
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69 bank"
        for (name in listOf(family, "a\u200Bb", "a\u0000b")) {
            assertEquals(name, catalog.editInstitution(bank, name, null).institutions.getValue(bank).name)
        }
    }

    @Test
    fun namesHaveALimit() {
        val longest = "n".repeat(Limits.NAME)
        nameSavers(longest).forEach { it() }
        nameSavers(" $longest ").forEach { it() }
        assertRefused(Violation.TooLong(TextField.NAME, 200), nameSavers(longest + "n"))
    }

    @Test
    fun notesAreKeptAsTypedAndBlankOnesDropped() {
        val saved = catalog.editInstitution(bank, "Name", "  two\nlines  ")
        assertEquals("  two\nlines  ", saved.institutions.getValue(bank).notes)
        for (blank in listOf("", " \n ")) {
            assertNull(catalog.editInstitution(bank, "Name", blank).institutions.getValue(bank).notes)
            val edited = catalog.editAccount(account, AccountDetails("Name", euro, notes = blank))
            assertNull(edited.accounts.getValue(account).notes)
        }
    }

    @Test
    fun notesHaveALimit() {
        val longest = "n".repeat(Limits.NOTES)
        notesSavers(longest).forEach { it() }
        assertRefused(Violation.TooLong(TextField.NOTES, 10_000), notesSavers(longest + "n"))
    }

    @Test
    fun aliasesAreNeverAltered() {
        val aliases = listOf(" *1234 ", "*1234", "Card", "card")
        val saved = catalog.editCard(card, CardDetails("Card", aliases = aliases))
        assertEquals(aliases, saved.cards.getValue(card).aliases)
    }

    @Test
    fun blankAndRepeatedAliasesAreRefused() {
        assertRefused(Violation.AliasBlank, aliasSavers(listOf("a", " ")))
        assertRefused(Violation.AliasBlank, aliasSavers(listOf("")))
        assertRefused(Violation.AliasRepeated("*1234"), aliasSavers(listOf("*1234", "a", "*1234")))
    }

    @Test
    fun aliasesHaveLimits() {
        val longest = "a".repeat(Limits.ALIAS)
        aliasSavers(listOf(longest)).forEach { it() }
        assertRefused(Violation.TooLong(TextField.ALIAS, 200), aliasSavers(listOf(longest + "a")))
        val most = List(Limits.ALIASES) { "alias $it" }
        aliasSavers(most).forEach { it() }
        assertRefused(Violation.TooManyAliases(100), aliasSavers(most + "one more"))
    }

    @Test
    fun lastFourDigitsKeepLeadingZeros() {
        val saved = catalog.editCard(card, CardDetails("Card", "0042"))
        assertEquals("0042", saved.cards.getValue(card).lastFour)
        assertNull(saved.editCard(card, CardDetails("Card")).cards.getValue(card).lastFour)
    }

    @Test
    fun lastFourIsExactlyFourAsciiDigits() {
        val wrong = listOf("", "    ", "123", "12345", "12a4", " 1234", "1234 ", "-123", "١٢٣٤", "１２３４", "4111111111111111")
        for (value in wrong) {
            assertRefused(
                Violation.LastFourInvalid,
                listOf(
                    { catalog.addCard(CardId.random(), bank, CardDetails("Card", value)) },
                    { catalog.editCard(card, CardDetails("Card", value)) },
                ),
            )
        }
    }

    @Test
    fun packageNamesAreCheckedForShapeOnly() {
        val longest = "p".repeat(Limits.PACKAGE)
        assertEquals(setOf(longest), catalog.linkPackage(bank, longest).institutions.getValue(bank).packages)
        for (wrong in listOf("", " ", longest + "p", "com.example bank", " com.example.bank", "com.example\nbank", "a\u00a0b")) {
            assertEquals(Violation.PackageInvalid, violation { catalog.linkPackage(bank, wrong) })
        }
    }

    @Test
    fun usingATemplateCopiesItOnce() {
        val yen = CurrencyId.random()
        val saved = catalog.useTemplate(template("JPY"), yen)
        assertEquals(Currency(yen, "JPY", template("JPY").name, null, 0), saved.currencies[yen])
        assertEquals(saved, saved.useTemplate(template("JPY"), CurrencyId.random()))
        assertEquals(yen, saved.currencyByCode(" jpy ")?.id)
        assertNull(catalog.currencyByCode("JPY"))
    }

    @Test
    fun customCodesAreStoredNormalized() {
        for (code in listOf("USDT", "1INCH", "A", "C".repeat(Limits.CODE))) {
            val saved = catalog.addCustomCurrency(custom, tether(code = " ${code.lowercase(Locale.ROOT)} "))
            assertEquals(code, saved.currencies.getValue(custom).code)
        }
    }

    @Test
    fun malformedCodesAreRefused() {
        for (code in listOf("", "  ", "C".repeat(Limits.CODE + 1), "US DT", "US\tDT", "US\u00a0DT", "US\u0000DT", "US\u007fDT")) {
            assertEquals(Violation.CodeInvalid, violation { catalog.addCustomCurrency(custom, tether(code)) })
        }
    }

    @Test
    fun codesWithInvisibleOrUnusableCharactersAreRefused() {
        val codes = listOf(
            "USD\u200B", "\uFEFFUSD", "\u202EDSU", "US\uD800", "\uDC00USD", "US\uE000", "US\u2028D", "US\u2029D",
            "US\u00a0D", "US\u202FD", "US\u0085D", "US\uDB40\uDC41", "USD\u034F", "USD\u20DD",
        )
        for (code in codes) {
            assertEquals(Violation.CodeInvalid, violation { catalog.addCustomCurrency(custom, tether(code)) })
        }
    }

    @Test
    fun codesMayUseCharactersOutsideTheBasicPlane() {
        val code = "\uD83E\uDE99"
        assertEquals(code, catalog.addCustomCurrency(custom, tether(code)).currencies.getValue(custom).code)
    }

    @Test
    fun theCodeLimitAppliesAfterUpperCasing() {
        val saved = catalog.addCustomCurrency(custom, tether("\u00df".repeat(10)))
        assertEquals("S".repeat(20), saved.currencies.getValue(custom).code)
        assertEquals(
            Violation.CodeInvalid,
            violation { catalog.addCustomCurrency(custom, tether("\u00df".repeat(11))) },
        )
    }

    @Test
    fun onlyAnEntryOfTheListIsATemplate() {
        val euroEntry = template("EUR")
        val others = listOf(
            euroEntry.copy(code = "eur "),
            euroEntry.copy(precision = -5),
            euroEntry.copy(name = " "),
            CurrencyTemplate("USDT", "000", "Tether", 6),
        )
        for (other in others) {
            for (start in listOf(FinanceCatalog(), catalog)) {
                val error = assertThrows(IllegalArgumentException::class.java) { start.useTemplate(other, custom) }
                assertFalse(error is RuleViolation)
            }
        }
    }

    @Test
    fun anAccountTakesItsCurrencyIdFromTheCodeAfterUsingATemplate() {
        val yen = template("JPY")
        val stored = CurrencyId.random()
        for ((start, expected) in listOf(catalog to custom, catalog.useTemplate(yen, stored) to stored)) {
            val next = start.useTemplate(yen, custom)
            val currencyId = next.currencyByCode(yen.code)!!.id
            assertEquals(expected, currencyId)
            val id = AccountId.random()
            val saved = next.addAccount(id, bank, AccountDetails("Yen", currencyId))
            assertEquals(currencyId, saved.accounts.getValue(id).currencyId)
        }
    }

    @Test
    fun anIsoCodeIsReservedForItsListEntry() {
        val empty = FinanceCatalog()
        assertEquals(
            Violation.CodeReserved(template("EUR")),
            violation { empty.addCustomCurrency(custom, tether("eur")) },
        )
        val saved = catalog.addCustomCurrency(custom, tether())
        assertEquals(
            Violation.CodeReserved(template("JPY")),
            violation { saved.editCurrency(custom, tether("jpy")) },
        )
    }

    @Test
    fun codesAreUnique() {
        val saved = catalog.addCustomCurrency(custom, tether())
        assertEquals(
            Violation.CodeTaken(custom),
            violation { saved.addCustomCurrency(CurrencyId.random(), tether(" usdt ")) },
        )
        assertEquals(Violation.CodeTaken(euro), violation { saved.addCustomCurrency(CurrencyId.random(), tether("eur")) })
        assertEquals(Violation.CodeTaken(euro), violation { saved.editCurrency(custom, tether("EUR")) })
        val other = CurrencyId.random()
        val two = saved.addCustomCurrency(other, tether("OTHER"))
        assertEquals(Violation.CodeTaken(custom), violation { two.editCurrency(other, tether("usdt")) })
    }

    @Test
    fun aCustomCurrencyIsFullyEditable() {
        val saved = catalog.addCustomCurrency(custom, tether())
            .editCurrency(custom, CurrencyDetails("usdc", "USD Coin", "$", 8))
        assertEquals(Currency(custom, "USDC", "USD Coin", "$", 8), saved.currencies[custom])
        assertEquals(
            saved,
            saved.editCurrency(custom, CurrencyDetails("usdc", "USD Coin", "$", 8)),
        )
        assertEquals(Violation.CodeInvalid, violation { saved.editCurrency(custom, tether("a b")) })
    }

    @Test
    fun anIsoCurrencyKeepsItsCodeOnly() {
        val saved = catalog.editCurrency(euro, CurrencyDetails(" eur ", "My euro", "€", 3))
        assertEquals(Currency(euro, "EUR", "My euro", "€", 3), saved.currencies[euro])
        for (code in listOf("USDT", "USD", "", "a b")) {
            assertEquals(Violation.CodeFixed, violation { catalog.editCurrency(euro, tether(code)) })
        }
    }

    @Test
    fun symbolsAreOptionalAndLimited() {
        assertNull(catalog.addCustomCurrency(custom, tether(symbol = "  ")).currencies.getValue(custom).symbol)
        val longest = "s".repeat(Limits.SYMBOL)
        catalog.addCustomCurrency(custom, tether(symbol = longest))
        assertEquals(
            Violation.TooLong(TextField.SYMBOL, 20),
            violation { catalog.addCustomCurrency(custom, tether(symbol = longest + "s")) },
        )
        assertEquals(
            Violation.TooLong(TextField.SYMBOL, 20),
            violation { catalog.editCurrency(euro, CurrencyDetails("EUR", "Euro", longest + "s", 2)) },
        )
    }

    @Test
    fun precisionIsBetweenZeroAndThirty() {
        for (precision in listOf(0, Limits.PRECISION)) {
            catalog.addCustomCurrency(custom, tether(precision = precision))
        }
        for (precision in listOf(-1, 31)) {
            assertEquals(
                Violation.PrecisionInvalid,
                violation { catalog.addCustomCurrency(custom, tether(precision = precision)) },
            )
            assertEquals(
                Violation.PrecisionInvalid,
                violation { catalog.editCurrency(euro, CurrencyDetails("EUR", "Euro", null, precision)) },
            )
        }
    }

    @Test
    fun codesDoNotDependOnTheDefaultLocale() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("tr-TR"))
        try {
            val saved = catalog.addCustomCurrency(custom, tether("fiat"))
            assertEquals("FIAT", saved.currencies.getValue(custom).code)
            assertEquals(custom, saved.currencyByCode("Fiat")?.id)
            assertEquals(
                Violation.CodeTaken(custom),
                violation { saved.addCustomCurrency(CurrencyId.random(), tether("FIAT")) },
            )
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun aViolationMessageCarriesNoUserData() {
        val error = runCatching {
            catalog.editCard(card, CardDetails("Card", aliases = listOf("secret", "secret")))
        }.exceptionOrNull()!!
        assertFalse(error.toString().contains("secret"))
    }
}
