package skobkin.bankrobber.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FinanceCatalogTest {
    private val first = AccountId.random()
    private val second = AccountId.random()
    private val card = CardId.random()

    @Test
    fun anInstitutionAndOneAccountAreEnough() {
        val catalog = FinanceCatalog()
            .addInstitution(bank, "Example Bank", null)
            .useTemplate(template("EUR"), euro)
            .addAccount(first, bank, AccountDetails("Main", euro))
            .linkPackage(bank, "com.example.bank")
        assertEquals(Account(first, bank, "Main", euro), catalog.accounts[first])
        assertTrue(catalog.cards.isEmpty())
    }

    @Test
    fun accountsOfOneInstitutionMayShareOrDifferInCurrency() {
        val third = AccountId.random()
        val catalog = baseCatalog()
            .withAccount(first)
            .withAccount(second)
            .withAccount(third, currency = dollar)
        assertEquals(setOf(first, second, third), catalog.accountsOf(bank).map { it.id }.toSet())
        assertEquals(setOf(first, second), catalog.accountsIn(euro).map { it.id }.toSet())
        assertEquals(listOf(third), catalog.accountsIn(dollar).map { it.id })
        assertEquals(emptyList<Account>(), catalog.accountsOf(wallet))
    }

    @Test
    fun aCardLinksAccountsOfDifferentCurrencies() {
        val catalog = baseCatalog()
            .withAccount(first)
            .withAccount(second, currency = dollar)
            .withCard(card, setOf(first, second))
        assertEquals(setOf(first, second), catalog.cards.getValue(card).accountIds)
        assertEquals(listOf(card), catalog.cardsOf(bank).map { it.id })
        assertEquals(listOf(card), catalog.cardsLinkedTo(second).map { it.id })
    }

    @Test
    fun aCardNeedsNoAccount() {
        assertEquals(emptySet<AccountId>(), baseCatalog().withCard(card).cards.getValue(card).accountIds)
    }

    @Test
    fun aCardDoesNotLinkAcrossInstitutions() {
        val catalog = baseCatalog().withAccount(first, institution = wallet)
        assertEquals(Violation.AccountElsewhere(first), violation { catalog.withCard(card, setOf(first)) })
        val linked = catalog.withCard(card)
        assertEquals(
            Violation.AccountElsewhere(first),
            violation { linked.editCard(card, CardDetails("Card", accountIds = setOf(first))) },
        )
    }

    @Test
    fun referencesToMissingEntitiesNameWhatIsMissing() {
        val catalog = baseCatalog().withCard(card)
        val institutions = listOf<() -> Unit>(
            { catalog.editInstitution(InstitutionId.random(), "Name", null) },
            { catalog.setInstitutionArchived(InstitutionId.random(), true) },
            { catalog.deleteInstitution(InstitutionId.random()) },
            { catalog.linkPackage(InstitutionId.random(), "com.example.bank") },
            { catalog.unlinkPackage(InstitutionId.random(), "com.example.bank") },
            { catalog.withAccount(first, institution = InstitutionId.random()) },
            { catalog.withCard(CardId.random(), institution = InstitutionId.random()) },
        )
        val accounts = listOf<() -> Unit>(
            { catalog.editAccount(first, AccountDetails("Main", euro)) },
            { catalog.setAccountArchived(first, true) },
            { catalog.deleteAccount(first) },
            { catalog.withCard(CardId.random(), setOf(first)) },
        )
        val cards = listOf<() -> Unit>(
            { catalog.editCard(CardId.random(), CardDetails("Card")) },
            { catalog.setCardArchived(CardId.random(), true) },
            { catalog.deleteCard(CardId.random()) },
        )
        val currencies = listOf<() -> Unit>(
            { catalog.withAccount(first, currency = CurrencyId.random()) },
            { catalog.editCurrency(CurrencyId.random(), CurrencyDetails("USDT", "Tether", null, 6)) },
            { catalog.deleteCurrency(CurrencyId.random()) },
        )
        val expected = mapOf(
            EntityKind.INSTITUTION to institutions,
            EntityKind.ACCOUNT to accounts,
            EntityKind.CARD to cards,
            EntityKind.CURRENCY to currencies,
        )
        for ((kind, changes) in expected) {
            changes.forEach { assertEquals(Violation.NotFound(kind), violation(it)) }
        }
    }

    @Test
    fun editingAnAccountTellsAMissingCurrencyFromAMissingAccount() {
        val catalog = baseCatalog().withAccount(first)
        assertEquals(
            Violation.NotFound(EntityKind.CURRENCY),
            violation { catalog.editAccount(first, AccountDetails("Main", CurrencyId.random())) },
        )
        assertEquals(
            Violation.NotFound(EntityKind.ACCOUNT),
            violation { catalog.editAccount(second, AccountDetails("Main", CurrencyId.random())) },
        )
    }

    @Test
    fun aMissingLinkedAccountIsNamedWhenACardIsEdited() {
        val catalog = baseCatalog().withAccount(first).withCard(card, setOf(first))
        assertEquals(
            Violation.NotFound(EntityKind.ACCOUNT),
            violation { catalog.editCard(card, CardDetails("Card", accountIds = setOf(first, second))) },
        )
    }

    @Test
    fun addingAnExistingIdIsTheCallersMistake() {
        val catalog = baseCatalog().withAccount(first).withCard(card)
        val custom = CurrencyId.random()
        val withCustom = catalog.addCustomCurrency(custom, CurrencyDetails("USDT", "Tether", null, 6))
        listOf<() -> Unit>(
            { catalog.addInstitution(bank, "Again", null) },
            { catalog.withAccount(first) },
            { catalog.withCard(card) },
            { withCustom.addCustomCurrency(custom, CurrencyDetails("OTHER", "Other", null, 2)) },
            { catalog.useTemplate(template("JPY"), euro) },
        ).forEach { block ->
            val error = assertThrows(IllegalArgumentException::class.java) { block() }
            assertFalse(error is RuleViolation)
        }
    }

    @Test
    fun namesAndAliasesMayRepeatAcrossEntities() {
        val catalog = baseCatalog()
            .addInstitution(InstitutionId.random(), "Example Bank", null)
            .addAccount(first, bank, AccountDetails("Main", euro, listOf("*1234")))
            .addAccount(second, bank, AccountDetails("Main", euro, listOf("*1234")))
            .withCard(card, name = "Main")
            .addCard(CardId.random(), bank, CardDetails("Main", "1234", aliases = listOf("*1234")))
        assertEquals(2, catalog.accounts.size)
        assertEquals(2, catalog.cards.size)
    }

    @Test
    fun editsKeepWhatTheirDetailsDoNotName() {
        val catalog = baseCatalog()
            .linkPackage(bank, "com.example.bank")
            .withAccount(first)
            .withCard(card, setOf(first))
            .setAccountArchived(first, true)
            .setCardArchived(card, true)
            .setInstitutionArchived(bank, true)
            .editInstitution(bank, "Renamed", "note")
            .editAccount(first, AccountDetails("Renamed", dollar))
            .editCard(card, CardDetails("Renamed", accountIds = setOf(first)))
        assertEquals(
            Institution(bank, "Renamed", "note", setOf("com.example.bank"), archived = true),
            catalog.institutions[bank],
        )
        assertEquals(Account(first, bank, "Renamed", dollar, archived = true), catalog.accounts[first])
        assertEquals(
            Card(card, bank, "Renamed", accountIds = setOf(first), archived = true),
            catalog.cards[card],
        )
    }

    @Test
    fun archivingAnInstitutionKeepsEachChildsOwnFlag() {
        val archivedCard = CardId.random()
        val before = baseCatalog()
            .withAccount(first)
            .withAccount(second)
            .setAccountArchived(second, true)
            .withCard(card)
            .withCard(archivedCard)
            .setCardArchived(archivedCard, true)
        val archived = before.setInstitutionArchived(bank, true)
        assertTrue(archived.accounts.values.all(archived::isArchived))
        assertTrue(archived.cards.values.all(archived::isArchived))
        assertEquals(before.accounts, archived.accounts)
        assertEquals(before.cards, archived.cards)

        val restored = archived.setInstitutionArchived(bank, false)
        assertEquals(before, restored)
        assertFalse(restored.isArchived(restored.accounts.getValue(first)))
        assertTrue(restored.isArchived(restored.accounts.getValue(second)))
        assertTrue(restored.isArchived(restored.cards.getValue(archivedCard)))
    }

    @Test
    fun nothingIsAddedArchivedOrRestoredInAnArchivedInstitution() {
        val catalog = baseCatalog()
            .withAccount(first)
            .withAccount(second)
            .setAccountArchived(second, true)
            .withCard(card)
            .setInstitutionArchived(bank, true)
        listOf<() -> Unit>(
            { catalog.withAccount(AccountId.random()) },
            { catalog.withCard(CardId.random()) },
            { catalog.setAccountArchived(first, true) },
            { catalog.setAccountArchived(second, false) },
            { catalog.setCardArchived(card, true) },
        ).forEach { assertEquals(Violation.InstitutionArchived, violation(it)) }
    }

    @Test
    fun archivingToTheCurrentStateChangesNothing() {
        val active = baseCatalog().withAccount(first).withCard(card)
        assertEquals(active, active.setInstitutionArchived(bank, false))
        assertEquals(active, active.setAccountArchived(first, false))
        assertEquals(active, active.setCardArchived(card, false))
        val archived = active.setAccountArchived(first, true).setInstitutionArchived(bank, true)
        assertEquals(archived, archived.setInstitutionArchived(bank, true))
        assertEquals(archived, archived.setAccountArchived(first, true))
        assertEquals(archived, archived.setCardArchived(card, false))
    }

    @Test
    fun aCardKeepsItsLinkToAnArchivedAccountButGetsNoNewOne() {
        val catalog = baseCatalog()
            .withAccount(first)
            .withAccount(second)
            .withCard(card, setOf(first))
            .setAccountArchived(first, true)
            .setAccountArchived(second, true)
        val kept = catalog.editCard(card, CardDetails("Renamed", accountIds = setOf(first)))
        assertEquals(setOf(first), kept.cards.getValue(card).accountIds)
        assertEquals(
            Violation.AccountArchived(second),
            violation { catalog.editCard(card, CardDetails("Card", accountIds = setOf(first, second))) },
        )
        assertEquals(Violation.AccountArchived(first), violation { catalog.withCard(CardId.random(), setOf(first)) })
        val unlinked = catalog.editCard(card, CardDetails("Card"))
        assertEquals(
            Violation.AccountArchived(first),
            violation { unlinked.editCard(card, CardDetails("Card", accountIds = setOf(first))) },
        )
    }

    @Test
    fun accountsOfAnArchivedInstitutionCountAsArchivedForNewLinks() {
        val catalog = baseCatalog().withAccount(first).withCard(card).setInstitutionArchived(bank, true)
        assertEquals(
            Violation.AccountArchived(first),
            violation { catalog.editCard(card, CardDetails("Card", accountIds = setOf(first))) },
        )
    }

    @Test
    fun anInstitutionWithAccountsOrCardsIsNotDeletedEvenIfTheyAreArchived() {
        val catalog = baseCatalog()
            .withAccount(first)
            .setAccountArchived(first, true)
            .withCard(card)
            .setCardArchived(card, true)
        assertEquals(Violation.HasDependents(listOf(first), listOf(card)), violation { catalog.deleteInstitution(bank) })
        assertEquals(
            Violation.HasDependents(emptyList(), listOf(card)),
            violation { catalog.deleteAccount(first).deleteInstitution(bank) },
        )
        assertEquals(
            Violation.HasDependents(listOf(first), emptyList()),
            violation { catalog.deleteCard(card).deleteInstitution(bank) },
        )
    }

    @Test
    fun deletingAnEmptyInstitutionTakesItsAppLinksOnly() {
        val catalog = baseCatalog()
            .linkPackage(bank, "com.example.bank")
            .linkPackage(wallet, "com.example.bank")
            .setInstitutionArchived(bank, true)
            .deleteInstitution(bank)
        assertEquals(setOf(wallet), catalog.institutions.keys)
        assertEquals(setOf("com.example.bank"), catalog.institutions.getValue(wallet).packages)
        assertEquals(2, catalog.currencies.size)
    }

    @Test
    fun anAccountWithLinkedCardsIsNotDeleted() {
        val catalog = baseCatalog().withAccount(first).withCard(card, setOf(first)).setCardArchived(card, true)
        assertEquals(Violation.HasCards(listOf(card)), violation { catalog.deleteAccount(first) })
        assertTrue(catalog.editCard(card, CardDetails("Card")).deleteAccount(first).accounts.isEmpty())
    }

    @Test
    fun deletingACardLeavesAccountsAlone() {
        val catalog = baseCatalog().withAccount(first).withCard(card, setOf(first))
        val deleted = catalog.deleteCard(card)
        assertTrue(deleted.cards.isEmpty())
        assertEquals(catalog.accounts, deleted.accounts)
    }

    @Test
    fun childrenOfAnArchivedInstitutionCanBeDeleted() {
        val catalog = baseCatalog()
            .withAccount(first)
            .withCard(card, setOf(first))
            .setInstitutionArchived(bank, true)
            .deleteCard(card)
            .deleteAccount(first)
        assertTrue(catalog.accounts.isEmpty())
    }

    @Test
    fun theCurrencyOfAnAccountCanBeChanged() {
        val catalog = baseCatalog().withAccount(first).editAccount(first, AccountDetails("Main", dollar))
        assertEquals(dollar, catalog.accounts.getValue(first).currencyId)
    }

    @Test
    fun aCurrencyInUseIsNotDeleted() {
        val catalog = baseCatalog().withAccount(first).setAccountArchived(first, true)
        assertEquals(Violation.CurrencyInUse(listOf(first)), violation { catalog.deleteCurrency(euro) })
        assertEquals(setOf(euro), catalog.deleteCurrency(dollar).currencies.keys)
    }

    @Test
    fun appsAreLinkedToAnyNumberOfInstitutions() {
        val catalog = baseCatalog()
            .linkPackage(bank, "com.example.bank")
            .linkPackage(bank, "com.example.bank.business")
            .linkPackage(wallet, "com.example.bank")
        assertEquals(
            setOf("com.example.bank", "com.example.bank.business"),
            catalog.institutions.getValue(bank).packages,
        )
        assertEquals(catalog, catalog.linkPackage(bank, "com.example.bank"))
        assertEquals(catalog, catalog.unlinkPackage(wallet, "com.example.other"))
        val unlinked = catalog.unlinkPackage(bank, "com.example.bank")
        assertEquals(setOf("com.example.bank.business"), unlinked.institutions.getValue(bank).packages)
        assertEquals(setOf("com.example.bank"), unlinked.institutions.getValue(wallet).packages)
    }

    @Test
    fun appsAreLinkedAndUnlinkedInAnArchivedInstitution() {
        val catalog = baseCatalog().setInstitutionArchived(bank, true).linkPackage(bank, "com.example.bank")
        assertEquals(setOf("com.example.bank"), catalog.institutions.getValue(bank).packages)
        assertEquals(
            emptySet<String>(),
            catalog.unlinkPackage(bank, "com.example.bank").institutions.getValue(bank).packages,
        )
    }

    @Test
    fun anInstitutionHasALimitedNumberOfApps() {
        var catalog = baseCatalog()
        repeat(Limits.PACKAGES) { catalog = catalog.linkPackage(bank, "com.example.bank$it") }
        assertEquals(500, catalog.institutions.getValue(bank).packages.size)
        assertEquals(catalog, catalog.linkPackage(bank, "com.example.bank0"))
        assertEquals(
            Violation.TooManyPackages(500),
            violation { catalog.linkPackage(bank, "com.example.other") },
        )
        catalog.linkPackage(wallet, "com.example.other")
        catalog.unlinkPackage(bank, "com.example.bank0").linkPackage(bank, "com.example.other")
    }

    @Test
    fun aChangeLeavesTheOriginalCatalogAsItWas() {
        val catalog = baseCatalog()
        val aliases = mutableListOf("*1234")
        val accounts = mutableSetOf(first)
        val changed = catalog
            .addAccount(first, bank, AccountDetails("Main", euro, aliases))
            .addCard(card, bank, CardDetails("Card", accountIds = accounts))
        aliases += "other"
        accounts.clear()
        assertEquals(baseCatalog(), catalog)
        assertEquals(listOf("*1234"), changed.accounts.getValue(first).aliases)
        assertEquals(setOf(first), changed.cards.getValue(card).accountIds)
    }
}
