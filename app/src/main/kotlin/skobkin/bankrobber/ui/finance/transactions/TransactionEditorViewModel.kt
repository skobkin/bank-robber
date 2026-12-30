package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.rules.Value
import skobkin.bankrobber.finance.transactions.AmountReading
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.isUuid
import skobkin.bankrobber.finance.transactions.AccountChange
import skobkin.bankrobber.finance.transactions.AccountOption
import skobkin.bankrobber.finance.transactions.AmountField
import skobkin.bankrobber.finance.transactions.AmountSlot
import skobkin.bankrobber.finance.transactions.FormAmounts
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.finance.transactions.Occurrence
import skobkin.bankrobber.finance.transactions.Pick
import skobkin.bankrobber.finance.transactions.Rebase
import skobkin.bankrobber.finance.transactions.RebaseField
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.SelectionProblem
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.Side
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionLimits
import skobkin.bankrobber.finance.transactions.TransactionRefused
import skobkin.bankrobber.finance.transactions.TransactionText
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.TransactionViolation
import skobkin.bankrobber.finance.transactions.TypeChange
import skobkin.bankrobber.finance.transactions.changeType
import skobkin.bankrobber.finance.transactions.checkSelections
import skobkin.bankrobber.finance.transactions.chooseAccount
import skobkin.bankrobber.finance.transactions.confirm
import skobkin.bankrobber.finance.transactions.copyAmount
import skobkin.bankrobber.finance.transactions.isClassified
import skobkin.bankrobber.finance.transactions.issues
import skobkin.bankrobber.finance.transactions.localOccurrence
import skobkin.bankrobber.finance.transactions.occurrenceOf
import skobkin.bankrobber.finance.transactions.rebase
import skobkin.bankrobber.finance.transactions.sameFinancialFacts
import skobkin.bankrobber.finance.transactions.suits
import skobkin.bankrobber.finance.transactions.with
import skobkin.bankrobber.finance.transactions.withNormalTexts
import skobkin.bankrobber.finance.transactions.withReadableAmounts
import skobkin.bankrobber.finance.transactions.withoutAmounts
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.EventTakenException
import skobkin.bankrobber.storage.NewEvidence
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.storage.ReadOnlyCatalogException
import skobkin.bankrobber.storage.SelectionRefused
import skobkin.bankrobber.storage.StaleTransactionException
import skobkin.bankrobber.storage.TransactionEdit
import skobkin.bankrobber.storage.TransactionGoneException
import skobkin.bankrobber.storage.TransactionLookup
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.storage.UnreadableTransactionException
import skobkin.bankrobber.ui.finance.CurrencyChoice
import skobkin.bankrobber.ui.finance.institutions.EntityViewModel
import skobkin.bankrobber.ui.finance.institutions.Outcome
import skobkin.bankrobber.ui.finance.institutions.draft
import skobkin.bankrobber.ui.finance.lineInput
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/** The answer of the store to a save that would have added a transaction to a notification unnoticed. */
class TakenEvent(
    val eventId: String,
    val links: Set<String>,
    /** One for each of [links], as unreadable where nothing can be shown of it. */
    val entries: List<TransactionEntry>,
    /** False where the list of them could not be loaded. */
    val loaded: Boolean,
    /** An earlier question about the notification named other transactions. */
    val repeated: Boolean,
    /** The one to be opened, while it is asked whether the input may be discarded for that. */
    val opening: String? = null,
) {
    override fun toString(): String = "TakenEvent"
}

/** What the editor was opened for. */
sealed interface EditorTarget {
    /** With [toTransfer] it opens with the change to a transfer made but not saved. */
    data class Existing(val id: TransactionId, val toTransfer: Boolean = false) : EditorTarget

    /**
     * A new entry, from a notification if [eventId] is given. With a [token] it starts with what a check of
     * that notification proposed.
     */
    data class New(val eventId: String? = null, val token: String? = null) : EditorTarget
}

/** The values in the folded sections of the editor. */
private val DETAILS = setOf(Value.CARD, Value.TO_CARD, Value.ORIGINAL, Value.MERCHANT, Value.DESCRIPTION)
private val CLASSIFICATIONS = setOf(Value.PAYEE, Value.CATEGORY, Value.BUDGET_TAG, Value.LABELS)

enum class EditorStatus { LOADING, FAILED, GONE, UNREADABLE, READY }

/** An input that was too long to be taken over. */
data class Refused(val field: Any, val limit: Int)

internal const val AMOUNT_INPUT = 100

class TransactionEditorViewModel(
    finance: FinanceRepository,
    private val transactions: TransactionRepository,
    private val events: EventRepository,
    saved: SavedStateHandle,
    private val target: EditorTarget,
    private val separator: Char,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    proposals: Proposals = Proposals(),
) : EntityViewModel(finance) {
    var status: EditorStatus by mutableStateOf(EditorStatus.LOADING)
        private set

    var editing: Editing? by mutableStateOf(null)
        private set

    /** Why the store refused the last save. */
    var refused: TransactionViolation? by mutableStateOf(null)
        private set

    var selectionProblems: List<SelectionProblem> by mutableStateOf(emptyList())
        private set

    var tooLong: Refused? by mutableStateOf(null)
        private set

    /** The side whose card was to be linked when the catalog last refused. */
    var violationRole: SideRole? by mutableStateOf(null)
        private set

    /** The amount field that stopped the last action. */
    var attention: AmountSlot? by mutableStateOf(null)
        private set

    /** Something to tell that is not a failure. */
    var notice: Int? by mutableStateOf(null)
        private set

    var evidence: List<Evidence> by mutableStateOf(emptyList())
        private set

    /** What [Ask.Taken] asks about. */
    var taken: TakenEvent? by mutableStateOf(null)
        private set

    /** The transaction to show in place of this editor, after it was closed for that. */
    var openInstead: String? = null
        private set

    private var kept: String? by saved.draft("editing")

    /** The ID under which a new entry is stored, the same in every process. */
    private var newId: String? by saved.draft(NEW_ID)

    /** Saved input was there and could not be read. */
    private var inputLost = false

    /** The value of changes after the last failed load, which may have caused it itself. */
    private var failedAt: Long? = null

    private var reading: Job? = null

    /** Taken at once, so that nothing else can; saved input has it already. */
    private val proposal: Proposal? = (target as? EditorTarget.New)?.let { new ->
        new.token?.let { proposals.take(it, checkNotNull(new.eventId)) }
    }

    /** For each notification the transactions the user has seen beside it. In memory only. */
    private val accepted = HashMap<String, Set<String>>().apply {
        (target as? EditorTarget.New)?.eventId?.let { put(it, proposals.takeShown(it)) }
    }

    /** For each notification the transactions that were named when it was last asked about. */
    private val asked = HashMap<String, Set<String>>()

    init {
        if (newId == null) newId = TransactionId.random().value
        // Saved state comes first: it is what the user was working on, with the record it started from.
        kept?.let {
            try {
                val restored = Json.decodeFromString(Editing.serializer(), it)
                // Its links went with the process. Saving asks again.
                editing = if (restored.ask is Ask.Taken) restored.copy(ask = null) else restored
                status = EditorStatus.READY
            } catch (_: Exception) {
                // Neither logged nor shown: the message of the decoder quotes the saved input.
                kept = null
                inputLost = true
            }
        }
        load()
        // The storage may have been opened again.
        viewModelScope.launch {
            transactions.changes.collect { if (status == EditorStatus.FAILED && it != failedAt) load() }
        }
    }

    fun isDirty(): Boolean {
        val current = editing ?: return false
        if (ending) return false
        val (form, start) = current.form to current.start
        return current.ticked.isNotEmpty() ||
            form.values.withNormalTexts() != start.values.withNormalTexts() ||
            AmountSlot.entries.any { slot ->
                val (now, was) = form.amount(slot) to start.amount(slot)
                // An answer to a proposed amount may leave its text as it was.
                now.text != was.text || now != was && was.read() is AmountReading.Unresolved
            }
    }

    /** Also the retry after a failed load. */
    fun load() {
        if (editing != null) {
            refreshEvidence()
            return
        }
        status = EditorStatus.LOADING
        viewModelScope.launch {
            try {
                open()
                refreshEvidence()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failedAt = transactions.changes.value
                status = EditorStatus.FAILED
            }
        }
    }

    private suspend fun open() {
        val opened = when (target) {
            // Without the input it is not known whether this entry was stored already: the store is asked.
            is EditorTarget.New ->
                (if (inputLost) transactions.find(currentNewId()) as? TransactionLookup.Found else null)
                    ?.let(::loaded) ?: proposal?.let(::filled) ?: started(target)
            is EditorTarget.Existing -> when (val found = transactions.find(target.id)) {
                is TransactionLookup.Found -> loaded(found)
                TransactionLookup.Missing -> null.also { status = EditorStatus.GONE }
                TransactionLookup.Unreadable -> null.also { status = EditorStatus.UNREADABLE }
            }
        } ?: return
        // A second load may have finished first.
        if (editing == null) {
            set(opened)
            if ((target as? EditorTarget.Existing)?.toTransfer == true) {
                setType(TransactionType.TRANSFER)
                (editing?.ask as? Ask.Clear)?.let { ask(it.copy(closes = true)) }
            }
        }
        if (inputLost) notice = R.string.transaction_input_lost
        status = EditorStatus.READY
    }

    /** The form as a check proposed it, with what has content opened so that nothing is saved unseen. */
    private fun filled(proposal: Proposal): Editing {
        val values = proposal.values.copy(id = currentNewId())
        var form = EditorForm.of(values, separator)
        for ((slot, grouped) in proposal.ambiguous) {
            // As pasted text, so that the editor asks which of the two it is.
            val digits = grouped.toBigIntegerExact().toString()
            val text = digits.dropLast(3) + separator + digits.takeLast(3)
            form = form.withAmount(slot, form.amount(slot).edited(text, 0))
        }
        return Editing(
            form,
            form,
            base = null,
            revision = null,
            events = setOf(proposal.eventId),
            // Also where a point is about a field that would be out of sight.
            expanded = values.hasDetails || form.original.text.isNotEmpty() ||
                proposal.points.any { it.value in DETAILS },
            classified = values.isClassified || proposal.points.any { it.value in CLASSIFICATIONS },
            proposed = form,
            points = proposal.points,
        )
    }

    /** A notification gives its time and the link. Nothing else is guessed. */
    private suspend fun started(target: EditorTarget.New): Editing {
        val eventId = target.eventId
        val occurrence = if (eventId == null) {
            val time = now()
            val current = zone()
            Occurrence(time, current.rules.getOffset(Instant.ofEpochMilli(time)).totalSeconds, current.id)
        } else {
            val found = events.find(eventId) as? EventLookup.Found
            if (found == null) notice = R.string.transaction_event_unread
            // The proposal was made and is gone, as after the death of the process.
            if (found != null && target.token != null) notice = R.string.transaction_proposal_lost
            found?.let { occurrenceOf(it.event.event) }
        }
        val values = Transaction(currentNewId(), occurrence = occurrence, createdAt = 0, editedAt = 0, review = Review.DRAFT)
        val form = EditorForm.of(values, separator)
        return Editing(form, form, base = null, revision = null, events = setOfNotNull(eventId))
    }

    private fun currentNewId() = TransactionId(checkNotNull(newId))

    private fun loaded(found: TransactionLookup.Found): Editing {
        val record = found.stored.transaction
        val form = EditorForm.of(record, separator)
        return Editing(
            form,
            form,
            base = record,
            revision = found.stored.revision,
            linked = found.events,
            expanded = record.hasDetails,
            classified = record.isClassified,
        )
    }

    private fun set(next: Editing) {
        editing = next
        kept = Json.encodeToString(Editing.serializer(), next)
    }

    private fun update(change: (Editing) -> Editing) {
        editing?.let { set(change(it)) }
    }

    /** Null while nothing may be changed: after the end and during a save. */
    private fun changeable(): Editing? = editing?.takeUnless { ending || busy }

    /** Captured content is read again by every process and never put into saved state. */
    fun refreshEvidence() {
        val current = editing ?: return
        val ids = (current.linked + current.events).sorted()
        // An older read that finishes last would show what is no longer linked.
        reading?.cancel()
        reading = viewModelScope.launch {
            try {
                evidence = events.evidenceOf(ids)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                evidence = ids.map { Evidence(it, EventLookup.Unavailable) }
            }
        }
    }

    fun amount(slot: AmountSlot, text: String, replaced: Int): Boolean {
        val current = changeable() ?: return false
        val field = current.form.amount(slot)
        if (text == field.text) return true
        if (!fits(slot, text, field.text, AMOUNT_INPUT)) return false
        set(current.copy(form = current.form.withAmount(slot, field.edited(text, replaced))))
        edited(slot)
        return true
    }

    fun answer(slot: AmountSlot, grouped: Boolean) {
        val current = changeable() ?: return
        set(current.copy(form = current.form.withAmount(slot, current.form.amount(slot).answered(grouped))))
        edited(slot)
    }

    /** Refuses the whole change instead of cutting it. */
    private fun fits(field: Any, next: String, old: String, limit: Int): Boolean {
        val fits = next.length <= limit || next.length <= old.length
        tooLong = if (fits) tooLong?.takeUnless { it.field == field } else Refused(field, limit)
        return fits
    }

    private fun edited(slot: AmountSlot) {
        if (attention == slot) attention = null
        if (tooLong?.field == slot) tooLong = null
        refused = null
    }

    fun text(which: TransactionText, value: String): Boolean {
        val current = changeable() ?: return false
        val values = current.form.values
        val old = when (which) {
            TransactionText.MERCHANT -> values.merchant
            TransactionText.DESCRIPTION -> values.description
            TransactionText.NOTES -> values.notes
        }.orEmpty()
        val limit = when (which) {
            TransactionText.MERCHANT -> TransactionLimits.MERCHANT
            TransactionText.DESCRIPTION -> TransactionLimits.DESCRIPTION
            TransactionText.NOTES -> TransactionLimits.NOTES
        }
        // Single lines get their line breaks turned into spaces; the length given to it cuts nothing.
        val next = if (which == TransactionText.NOTES) value else lineInput(value, old, value.length)
        if (!fits(which, next, old, limit)) return false
        val stored = next.ifEmpty { null }
        val changed = when (which) {
            TransactionText.MERCHANT -> values.copy(merchant = stored)
            TransactionText.DESCRIPTION -> values.copy(description = stored)
            TransactionText.NOTES -> values.copy(notes = stored)
        }
        set(current.copy(form = current.form.copy(values = changed)))
        refused = null
        return true
    }

    /**
     * The gate of every action that uses amounts: the form as a transaction, or null after pointing at
     * the field that has a question or an error.
     */
    private fun confirmed(): Transaction? {
        val form = changeable()?.form ?: return null
        return when (val amounts = confirm(form.primary, form.destination, form.original)) {
            is FormAmounts.Blocked -> {
                attention = amounts.slots.first()
                countRefusal()
                if (attention == AmountSlot.ORIGINAL) update { it.copy(expanded = true) }
                null
            }
            is FormAmounts.Confirmed -> {
                attention = null
                form.values.with(amounts)
            }
        }
    }

    /**
     * Takes over [next], made of [old]. An amount that was moved or copied counts as confirmed. [moved] says
     * that the sides have changed places.
     */
    private fun apply(old: Transaction, next: Transaction, moved: Boolean = false) {
        update { current ->
            var form = current.form.copy(values = next.withoutAmounts())
            for (slot in AmountSlot.entries) {
                if (next.amountOf(slot) != old.amountOf(slot)) {
                    form = form.withAmount(slot, AmountField.of(next.amountOf(slot), separator))
                    edited(slot)
                }
            }
            current.copy(form = form, ask = null, moved = current.moved != moved)
        }
        refused = null
        selectionProblems = emptyList()
        clearViolation()
        showUnlinkedCards()
    }

    fun setType(to: TransactionType) {
        val before = confirmed() ?: return
        if (before.type == to) return
        when (val change = changeType(before, to)) {
            TypeChange.NeedsSide -> ask(Ask.WhichSide(to))
            is TypeChange.Applied ->
                if (change.cleared.isEmpty()) apply(before, change.result, change.moved) else ask(Ask.Clear(to, null))
        }
    }

    fun answerSide(role: SideRole) {
        val asked = editing?.ask as? Ask.WhichSide ?: return
        val before = confirmed() ?: return
        val change = changeType(before, asked.to, role) as? TypeChange.Applied ?: return
        if (change.cleared.isEmpty()) apply(before, change.result, change.moved) else ask(Ask.Clear(asked.to, role))
    }

    fun confirmClear() {
        val asked = editing?.ask as? Ask.Clear ?: return
        val before = confirmed() ?: return
        val change = changeType(before, asked.to, asked.filled) as? TypeChange.Applied ?: return
        apply(before, change.result, change.moved)
    }

    private fun ask(next: Ask?) {
        if (changeable() != null) update { it.copy(ask = next) }
    }

    fun openAccount(role: SideRole) {
        if (confirmed() != null) ask(Ask.PickAccount(role))
    }

    /** Null takes the account off; the amount and its currency stay. */
    fun pickAccount(role: SideRole, id: AccountId?) {
        val before = confirmed() ?: return
        // A second row can still be tapped while the picker fades.
        if (editing?.ask != Ask.PickAccount(role)) return
        if (id == null) {
            apply(before, before.withSide(role) { it.copy(accountId = null) })
            return
        }
        val account = currentCatalog()?.accounts?.get(id) ?: return
        when (val change = chooseAccount(before, role, account)) {
            is AccountChange.Applied -> apply(before, change.result)
            is AccountChange.NeedsChoice -> ask(Ask.AccountCurrency(role, id))
        }
    }

    fun chooseAccountOption(option: AccountOption) {
        val before = confirmed() ?: return
        val asked = editing?.ask as? Ask.AccountCurrency ?: return
        val account = currentCatalog()?.accounts?.get(asked.account) ?: return ask(null)
        val change = chooseAccount(before, asked.role, account)
        if (change !is AccountChange.NeedsChoice || option !in change.options) return ask(null)
        apply(before, chooseAccount(before, asked.role, account, option))
        // The amount is in the details now, where it would vanish unseen.
        if (option == AccountOption.MOVE_TO_ORIGINAL || option == AccountOption.REPLACE_ORIGINAL) expand(true)
    }

    fun openCard(role: SideRole) = ask(Ask.PickCard(role))

    fun pickCard(role: SideRole, id: CardId?) {
        if (editing?.ask == Ask.PickCard(role)) setCard(role, id)
    }

    fun removeCard(role: SideRole) = setCard(role, null)

    private fun setCard(role: SideRole, id: CardId?) {
        if (changeable() == null) return
        update { current ->
            val values = current.form.values.withSide(role) { it.copy(cardId = id) }
            current.copy(form = current.form.copy(values = values), ask = null)
        }
        selectionProblems = emptyList()
        clearViolation()
        showUnlinkedCards()
    }

    private fun showUnlinkedCards() {
        val catalog = currentCatalog() ?: return
        if (unlinkedCards(catalog).isNotEmpty()) update { it.copy(expanded = true) }
    }

    fun askLinkCard(role: SideRole) = ask(Ask.LinkCard(role))

    /** A change of the catalog like any other, made only after its own confirmation. */
    fun linkCard() {
        val asked = editing?.ask as? Ask.LinkCard ?: return
        val values = changeable()?.form?.values ?: return
        val side = if (asked.role == SideRole.PRIMARY) values.primary else values.destination
        val accountId = side.accountId ?: return
        val cardId = side.cardId ?: return
        clearViolation()
        violationRole = asked.role
        val close = { update { it.copy(ask = null) } }
        change(
            R.string.transaction_failed_link_card,
            { close(); report(it) },
            { close(); selectionProblems = emptyList() },
        ) { catalog ->
            val card = catalog.cards.getValue(cardId)
            val details = CardDetails(card.name, card.lastFour, card.accountIds + accountId, card.aliases, card.notes)
            catalog.editCard(cardId, details)
        }
    }

    /** A side with an account has its currency; only the others and the original are chosen. */
    private fun hasFixedCurrency(values: Transaction, slot: AmountSlot): Boolean = when (slot) {
        AmountSlot.PRIMARY -> values.primary.accountId != null
        AmountSlot.DESTINATION -> values.destination.accountId != null
        AmountSlot.ORIGINAL -> false
    }

    fun openCurrency(slot: AmountSlot) {
        val before = confirmed() ?: return
        if (!hasFixedCurrency(before, slot)) ask(Ask.PickCurrency(slot))
    }

    fun pickCurrency(choice: CurrencyChoice) {
        val slot = (editing?.ask as? Ask.PickCurrency)?.slot ?: return
        confirmed() ?: return
        when (choice) {
            is CurrencyChoice.Stored -> setCurrency(slot, choice.id)
            is CurrencyChoice.Template -> {
                violationRole = null
                change(
                R.string.transaction_failed_currency,
                { report(it) },
                { currentCatalog()?.currencyByCode(choice.template.code)?.let { setCurrency(slot, it.id) } },
            ) { it.useTemplate(choice.template, CurrencyId.random()) }
            }
        }
    }

    /** False if no picker is open or another change runs: then nothing would wait for the new currency. */
    fun leaveForNewCurrency(): Boolean {
        val slot = (changeable()?.ask as? Ask.PickCurrency)?.slot ?: return false
        update { it.copy(ask = null, newCurrencyFor = slot) }
        return true
    }

    fun currencyCreated(id: CurrencyId) {
        val slot = editing?.newCurrencyFor ?: return
        setCurrency(slot, id)
    }

    private fun setCurrency(slot: AmountSlot, id: CurrencyId?) {
        if (ending) return
        update { current ->
            val values = current.form.values
            val changed = when {
                hasFixedCurrency(values, slot) -> values
                slot == AmountSlot.ORIGINAL -> values.copy(original = values.original.copy(currencyId = id))
                else -> values.withSide(if (slot == AmountSlot.PRIMARY) SideRole.PRIMARY else SideRole.DESTINATION) {
                    it.copy(money = it.money.copy(currencyId = id))
                }
            }
            current.copy(form = current.form.copy(values = changed), ask = null, newCurrencyFor = null)
        }
        refused = null
    }

    fun clearCurrency(slot: AmountSlot) {
        val before = confirmed() ?: return
        if (!hasFixedCurrency(before, slot)) setCurrency(slot, null)
    }

    fun copyAmount() {
        val before = confirmed() ?: return
        val copied = copyAmount(before)
        if (copied == null) {
            notice = R.string.transaction_copy_needs_currency
            return
        }
        apply(before, copied)
        // Also where the amounts were equal already and nothing was replaced.
        edited(AmountSlot.DESTINATION)
    }

    fun showClassifications(shown: Boolean) = update { it.copy(classified = shown) }

    fun openReference(kind: LookupKind) = ask(Ask.PickReference(kind))

    /**
     * A choice of the item already there keeps the stored reference with its name. A category of the
     * other direction is not taken.
     */
    fun pickReference(ref: LookupRef) {
        val current = changeable() ?: return
        if (current.ask != Ask.PickReference(ref.kind)) return
        if (!ref.direction.suits(current.form.values.type)) return
        changeClassification { values ->
            fun chosen(old: LookupRef?) = old?.takeIf { it.isSameItem(ref) } ?: ref
            when (ref.kind) {
                LookupKind.CATEGORY -> values.copy(category = chosen(values.category))
                LookupKind.PAYEE -> values.copy(payee = chosen(values.payee))
                LookupKind.BUDGET_TAG -> values.copy(budgetTag = chosen(values.budgetTag))
                LookupKind.LABEL -> if (
                    values.labels.size >= TransactionLimits.LABELS || values.labels.any { it.isSameItem(ref) }
                ) {
                    values
                } else {
                    values.copy(labels = values.labels + ref)
                }
            }
        }
    }

    fun removeReference(ref: LookupRef) {
        val current = changeable() ?: return
        if (current.ask != null) return
        changeClassification { values ->
            fun left(old: LookupRef?) = old?.takeUnless { it.isSameItem(ref) }
            when (ref.kind) {
                LookupKind.CATEGORY -> values.copy(category = left(values.category))
                LookupKind.PAYEE -> values.copy(payee = left(values.payee))
                LookupKind.BUDGET_TAG -> values.copy(budgetTag = left(values.budgetTag))
                LookupKind.LABEL -> values.copy(labels = values.labels.filterNot { it.isSameItem(ref) })
            }
        }
    }

    /** No financial fact either. Also closes the picker. */
    private fun changeClassification(change: (Transaction) -> Transaction) {
        update { it.copy(form = it.form.copy(values = change(it.form.values)), ask = null) }
        refused = null
    }

    fun openDate() = ask(Ask.PickDate)

    fun openTime() {
        if (editing?.form?.values?.occurrence != null) ask(Ask.PickTime(null))
    }

    /** The day in the zone the time was recorded in. */
    fun pickDate(day: Long) {
        if (editing?.ask != Ask.PickDate) return
        val time = editing?.form?.values?.occurrence
        if (time == null) {
            ask(Ask.PickTime(day))
        } else {
            setTime(LocalDateTime.of(LocalDate.ofEpochDay(day), time.local().toLocalTime()), time)
        }
    }

    fun pickTime(hour: Int, minute: Int) {
        val asked = editing?.ask as? Ask.PickTime ?: return
        val time = editing?.form?.values?.occurrence
        val date = asked.day?.let(LocalDate::ofEpochDay) ?: time?.local()?.toLocalDate() ?: return
        setTime(LocalDateTime.of(date, LocalTime.of(hour, minute)), time.takeIf { asked.day == null })
    }

    private fun Occurrence.local(): LocalDateTime =
        Instant.ofEpochMilli(at).atOffset(ZoneOffset.ofTotalSeconds(offsetSeconds)).toLocalDateTime()

    /** In the zone of [old], or without it in the one the phone is in. */
    private fun setTime(local: LocalDateTime, old: Occurrence?) {
        fun toMinutes(time: LocalDateTime) = time.truncatedTo(ChronoUnit.MINUTES)
        val next = when {
            // Without an offset to keep, a time that comes twice is the first one.
            old == null -> zone().let { localOccurrence(local, it.id, it.rules.getOffset(local).totalSeconds) }
            // The dialogs show no seconds, so this was confirmed and not changed.
            toMinutes(local) == toMinutes(old.local()) -> old
            else -> localOccurrence(local, old.zone, old.offsetSeconds)
        }
        setOccurrence(next)
    }

    fun clearTime() = setOccurrence(null)

    private fun setOccurrence(occurrence: Occurrence?) {
        if (changeable() == null) return
        update {
            val values = it.form.values.copy(occurrence = occurrence)
            it.copy(form = it.form.copy(values = values), ask = null)
        }
        refused = null
    }

    /** No financial fact, so it asks neither about amounts nor about the approval. */
    fun setSettlement(settlement: Settlement) {
        if (changeable() == null) return
        update { it.copy(form = it.form.copy(values = it.form.values.copy(settlement = settlement))) }
        refused = null
    }

    fun expand(expanded: Boolean) = update { it.copy(expanded = expanded) }

    fun expandSource(expanded: Boolean) = update { it.copy(sourceExpanded = expanded) }

    /** A point the user has checked, or takes back. */
    fun tick(point: PointToCheck, ticked: Boolean) {
        if (changeable() == null) return
        update { it.copy(ticked = if (ticked) it.ticked + point else it.ticked - point) }
    }

    /** The answer to [Ask.Unstored]. */
    fun saveWithoutPoints() {
        val asked = editing?.ask as? Ask.Unstored ?: return
        ask(null)
        save(asked.saveAs, unstoredAccepted = true)
    }

    fun save(saveAs: SaveAs) = save(saveAs, unstoredAccepted = false)

    /**
     * The answer to [Ask.Taken] that covers the transactions named in [question], and no others. One to an
     * earlier question, as of a second tap, is none.
     */
    fun saveAsAnother(question: TakenEvent) {
        if (changeable() == null || question !== taken) return
        val open = editing?.ask as? Ask.Taken ?: return
        accepted[question.eventId] = question.links
        ask(null)
        // The points were answered for before the store was asked.
        save(open.saveAs, unstoredAccepted = true)
    }

    fun openSaved(id: String) {
        val shown = taken ?: return
        if (changeable()?.ask !is Ask.Taken || id !in shown.links) return
        if (!isDirty()) return leaveFor(id)
        taken = TakenEvent(shown.eventId, shown.links, shown.entries, shown.loaded, shown.repeated, opening = id)
    }

    fun discardAndOpen() {
        if (changeable()?.ask !is Ask.Taken) return
        leaveFor(taken?.opening ?: return)
    }

    private fun leaveFor(id: String) {
        openInstead = id
        finish(Outcome.CLOSED)
    }

    private suspend fun askTaken(found: EventTakenException, saveAs: SaveAs) {
        val listed = try {
            transactions.ofEvent(found.eventId).filter { it.id in found.links }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        var others = found.links - listed.orEmpty().mapTo(HashSet()) { it.id }
        // Of a list that was read, a UUID that is not in it is gone. A stand-in is of a link to nothing.
        if (listed != null) others = others.filterNot(::isUuid).toSet()
        val entries = listed.orEmpty() + others.map { TransactionEntry.Unreadable(it, null) }
        if (entries.isEmpty()) {
            notice = R.string.transaction_taken_gone
            return
        }
        val links = entries.mapTo(HashSet()) { it.id }
        val before = asked.put(found.eventId, links)
        val repeated = before != null && before != links
        taken = TakenEvent(found.eventId, links, entries, loaded = listed != null, repeated = repeated)
        update { it.copy(ask = Ask.Taken(saveAs)) }
    }

    private fun save(saveAs: SaveAs, unstoredAccepted: Boolean) {
        val current = changeable() ?: return
        if (current.ask != null && current.ask != Ask.Missing) return
        val mine = confirmed() ?: return
        refused = null
        selectionProblems = emptyList()
        clearViolation()
        val catalog = currentCatalog() ?: return
        val approve = saveAs == SaveAs.APPROVED
        if (approve && (current.openPoints().isNotEmpty() || issues(mine, catalog).isNotEmpty())) {
            ask(Ask.Missing)
            return
        }
        // None of the points is stored, ticked or not.
        if (!approve && !unstoredAccepted && current.listedPoints().isNotEmpty()) {
            ask(Ask.Unstored(saveAs))
            return
        }
        set(current.copy(ask = null, sent = mine.withNormalTexts()))
        // For every refusal that leaves nothing stored: what may be is from before this attempt.
        fun notSent() = update { it.copy(sent = current.sent) }
        exclusive(R.string.transaction_failed_change) {
            try {
                val added = current.events.mapTo(HashSet()) { NewEvidence(it, accepted[it].orEmpty()) }
                transactions.save(TransactionEdit(mine, current.revision, saveAs, evidence = added))
                finish(Outcome.SAVED)
            } catch (e: EventTakenException) {
                // What was sent stays: the store looks for the own ID first, so nothing is stored under it.
                askTaken(e, saveAs)
            } catch (_: StaleTransactionException) {
                notSent()
                stale(mine, saveAs)
            } catch (e: TransactionGoneException) {
                notSent()
                if (e.id == mine.id) update { it.copy(ask = Ask.Gone) } else error = R.string.transaction_other_gone
            } catch (_: UnreadableTransactionException) {
                notSent()
                error = R.string.transaction_unreadable_save
            } catch (e: TransactionRefused) {
                notSent()
                refused = e.violation
                countRefusal()
                pointAtAmount(e.violation)
                if (e.violation is TransactionViolation.NotApprovable) update { it.copy(ask = Ask.Missing) }
                if (e.violation is TransactionViolation.TooLong) update { it.copy(expanded = true) }
            } catch (e: SelectionRefused) {
                notSent()
                selectionProblems = e.problems
                countRefusal()
                if (e.problems.any { it.isAboutCard() }) update { it.copy(expanded = true) }
            } catch (_: NotWritableException) {
                // A commit that failed and could not be read back leaves the storage unavailable.
                if (state.value is FinanceState.Ready) notSent()
                error = R.string.finance_failed_not_writable
            } catch (_: ReadOnlyCatalogException) {
                notSent()
                error = R.string.finance_failed_read_only
            }
        }
    }

    private fun pointAtAmount(violation: TransactionViolation) {
        val slot = when (violation) {
            is TransactionViolation.AmountNotPositive -> violation.slot
            is TransactionViolation.CurrencyMissing -> violation.slot
            else -> return
        }
        attention = slot
        if (slot == AmountSlot.ORIGINAL) update { it.copy(expanded = true) }
    }

    /**
     * The stored entry may be what this very edit saved before its process died, or a commit that
     * could not be verified: then there is nothing left to do.
     */
    private suspend fun stale(mine: Transaction, saveAs: SaveAs) {
        when (val found = transactions.find(mine.id)) {
            is TransactionLookup.Found -> {
                val wanted = when (saveAs) {
                    SaveAs.KEEP -> null
                    else -> Review.valueOf(saveAs.name)
                }
                val record = found.stored.transaction
                val holds = record.content() == mine.withNormalTexts().content() &&
                    (wanted == null || record.review == wanted) &&
                    found.events.containsAll(editing?.events.orEmpty())
                if (holds) finish(Outcome.SAVED) else update { it.copy(ask = Ask.Stale) }
            }
            TransactionLookup.Missing -> update { it.copy(ask = Ask.Gone) }
            TransactionLookup.Unreadable -> error = R.string.transaction_unreadable_save
        }
    }

    /** What the user can have put into a record. */
    private fun Transaction.content() =
        copy(createdAt = 0, editedAt = 0, review = Review.DRAFT, mergedFrom = emptySet())

    /** Reads the stored version of the edited entry for the answer to a stale save. */
    private fun withStored(block: (TransactionLookup.Found) -> Unit) {
        val current = changeable() ?: return
        if (current.ask != Ask.Stale) return
        exclusive(R.string.transaction_failed_change) {
            when (val found = transactions.find(current.form.values.id)) {
                is TransactionLookup.Found -> block(found)
                TransactionLookup.Missing -> update { it.copy(ask = Ask.Gone) }
                TransactionLookup.Unreadable -> {
                    update { it.copy(ask = null) }
                    error = R.string.transaction_unreadable_save
                }
            }
        }
    }

    fun keepMine() {
        val mine = confirmed()
        if (mine == null) {
            ask(null)
            return
        }
        withStored { found ->
            val theirs = found.stored.transaction
            update {
                it.copy(
                    linked = found.events,
                    events = it.events - found.events,
                    ask = Ask.Conflicts(theirs, found.stored.revision),
                )
            }
            val moved = rebaseOf(mine) ?: return@withStored
            if (moved.conflicts.isEmpty()) adopt(mine, checkNotNull(moved.result(emptyMap())))
            refreshEvidence()
        }
    }

    /** The input moved onto the stored version that is being asked about, null without that question. */
    fun rebaseOf(): Rebase? {
        val form = editing?.form ?: return null
        val amounts = confirm(form.primary, form.destination, form.original)
        return rebaseOf(form.values.with(amounts as? FormAmounts.Confirmed ?: return null))
    }

    /** Without a record the edit started from, what was last sent to the store takes its place. */
    private fun rebaseOf(mine: Transaction): Rebase? {
        val current = editing ?: return null
        val asked = current.ask as? Ask.Conflicts ?: return null
        val base = current.base ?: current.sent
            ?: Transaction(mine.id, createdAt = 0, editedAt = 0, review = Review.DRAFT)
        return rebase(base, mine, asked.theirs)
    }

    fun discardMine() {
        withStored { found ->
            val current = checkNotNull(editing)
            set(loaded(found).copy(sourceExpanded = current.sourceExpanded))
            attention = null
            tooLong = null
            refreshEvidence()
        }
    }

    fun choose(field: RebaseField, pick: Pick) {
        val asked = editing?.ask as? Ask.Conflicts ?: return
        ask(asked.copy(choices = asked.choices + (field to pick)))
    }

    fun confirmConflicts() {
        val asked = editing?.ask as? Ask.Conflicts ?: return
        val mine = confirmed() ?: return
        adopt(mine, rebaseOf(mine)?.result(asked.choices) ?: return)
    }

    /** The result of a rebase, as unsaved input on top of the stored version. */
    private fun adopt(mine: Transaction, result: Transaction) {
        val asked = editing?.ask as? Ask.Conflicts ?: return
        apply(mine, result)
        // Every field comes from the rebase now.
        tooLong = null
        update {
            it.copy(
                base = asked.theirs,
                revision = asked.revision,
                start = EditorForm.of(asked.theirs, separator),
                // What the newer version brought must not be saved unseen.
                expanded = it.expanded || result.hasDetails,
                classified = it.classified || result.isClassified,
            )
        }
        notice = R.string.transaction_rebased
    }

    /** Only on request: the entry was deleted elsewhere, and its input becomes a new one. */
    fun saveAsNew() {
        val current = changeable() ?: return
        if (current.ask != Ask.Gone) return
        val values = current.form.values.copy(
            id = TransactionId.random(),
            createdAt = 0,
            editedAt = 0,
            review = Review.DRAFT,
            mergedFrom = emptySet(),
        )
        newId = values.id.value
        set(
            current.copy(
                form = current.form.copy(values = values),
                base = null,
                revision = null,
                events = current.events + current.linked,
                linked = emptySet(),
                sent = null,
                ask = null,
            ),
        )
    }

    /** The new entry that was saved in place of the deleted one this was opened for. */
    val savedInstead: TransactionId?
        get() = editing?.form?.values?.id
            ?.takeIf { outcome == Outcome.SAVED && target is EditorTarget.Existing && it != target.id }

    fun dismiss() {
        if ((editing?.ask as? Ask.Clear)?.closes == true) discard() else ask(null)
    }

    fun clearNotice() {
        notice = null
    }

    fun discard() {
        if (!busy) finish(Outcome.CLOSED)
    }

    /** The form as far as it can be read, to show it in dialogs. */
    fun preview(): Transaction? {
        val form = editing?.form ?: return null
        return form.values.withReadableAmounts(form.primary, form.destination, form.original)
    }

    /** Whether the type, time, accounts, cards or amounts differ from the stored record. */
    fun factsChanged(): Boolean {
        val current = editing ?: return false
        val base = current.base ?: return false
        val form = current.form
        val amounts = confirm(form.primary, form.destination, form.original)
        return amounts !is FormAmounts.Confirmed || !sameFinancialFacts(base, form.values.with(amounts))
    }

    fun unlinkedCards(catalog: FinanceCatalog): List<SideRole> {
        val current = editing ?: return emptyList()
        return checkSelections(current.form.values, current.known, catalog)
            .filterIsInstance<SelectionProblem.CardNotLinked>().map { it.role }
    }

    private companion object {
        const val NEW_ID = "newId"
    }
}

internal fun SelectionProblem.isAboutCard() = this is SelectionProblem.CardMissing ||
    this is SelectionProblem.CardArchived || this is SelectionProblem.CardNotLinked

/** Whether it has anything that the collapsed section of the editor hides. */
private val Transaction.hasDetails: Boolean
    get() = primary.cardId != null || destination.cardId != null || !original.isEmpty ||
        listOf(merchant, description, notes).any { it != null }

internal fun Transaction.amountOf(slot: AmountSlot): BigDecimal? = when (slot) {
    AmountSlot.PRIMARY -> primary.money.amount
    AmountSlot.DESTINATION -> destination.money.amount
    AmountSlot.ORIGINAL -> original.amount
}

private fun Transaction.withSide(role: SideRole, change: (Side) -> Side): Transaction =
    if (role == SideRole.PRIMARY) copy(primary = change(primary)) else copy(destination = change(destination))
