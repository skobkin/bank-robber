package skobkin.bankrobber.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventPosition
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.LosslessJson
import skobkin.bankrobber.model.NotificationText

class ProcessingRecordTest {
    private val a = InstitutionId("00000000-0000-0000-0000-00000000000a")
    private val b = InstitutionId("00000000-0000-0000-0000-00000000000b")
    private val app = "com.example.bank"
    private val other = "com.example.wallet"
    private val banks = listOf(
        Institution(a, "Demo Bank", packages = setOf(app)),
        Institution(b, "Demo Wallet", packages = setOf(other)),
    )

    private val none: (String) -> Existing = { Existing.NONE }

    private fun at(seq: Long, lifetime: String = "one") = EventPosition(lifetime, seq)

    private fun id(number: Long) = "00000000-0000-0000-0000-%012d".format(number)

    private fun on(ids: List<InstitutionId> = listOf(a)) =
        ProcessingSettings(institutions = ids.associateWith { ProcessingMode.PREPARE })

    private fun event(
        number: Long,
        packageName: String = app,
        key: String = "key$number",
        type: EventType = EventType.POSTED,
        summary: Boolean = false,
        time: Long = number,
    ) = CapturedEvent(
        id = id(number), type = type, capturedAt = 0, timezoneId = "UTC", utcOffsetSeconds = 0,
        packageName = packageName, appLabel = null, key = key, notificationId = 1, tag = null, groupKey = null,
        group = null, isGroupSummary = summary, channelId = null, flags = 0, category = null, postTime = time,
        notificationWhen = time, removalReason = null, template = null, text = NotificationText(), extras = emptyList(),
    )

    private fun seen(event: CapturedEvent, seq: Long) = Seen(at(seq), event.id, event)

    private fun unread(seq: Long, id: String? = id(seq)) = Seen(at(seq), id, null)

    /** A on from behind 10, with the cursor there. */
    private fun started() =
        ProcessingRecord().switched(on(), banks, true, at(10)).let {
            it.copy(eligibility = it.eligibility.complete(at(10)), cursor = at(10))
        }

    @Test
    fun aSwitchThatChangesNothingLeavesTheRecordAsItIs() {
        val record = started()
        assertEquals(record, record.switched(on(), banks, true, at(20)))
        assertEquals(ProcessingRecord(), ProcessingRecord().switched(ProcessingSettings(), banks, true, at(20)))
    }

    @Test
    fun settingsThatTurnNothingOnOrOffAreStillKept() {
        val paused = ProcessingSettings(paused = true)
        val record = ProcessingRecord().switched(paused, banks, true, null)
        assertEquals(paused, record.eligibility.settings)
        assertTrue(record.eligibility.spans.isEmpty())
    }

    @Test
    fun withoutAPositionTheCursorOrElseTheFirstStartStandsForIt() {
        val off = started().switched(ProcessingSettings(), banks, true, null)
        assertEquals(at(10), off.eligibility.spans.single().end?.before)
        val beforeTheWalk = started().copy(cursor = null).switched(ProcessingSettings(), banks, true, null)
        assertEquals(at(10), beforeTheWalk.eligibility.spans.single().end?.before)
    }

    @Test
    fun aSwitchThatCannotNameAnyPositionMakesNoSpan() {
        val record = ProcessingRecord().switched(on(), banks, true, null)
        assertEquals(on(), record.eligibility.settings)
        assertTrue(record.eligibility.spans.isEmpty())
        assertTrue(record.switchPending(banks, true))
    }

    @Test
    fun aSwitchIsPendingWhileItIsOpenOrTheSpansDifferFromWhatIsOn() {
        assertFalse(ProcessingRecord().switchPending(banks, true))
        assertFalse(started().switchPending(banks, true))
        assertTrue(ProcessingRecord().switched(on(), banks, true, at(10)).switchPending(banks, true))
        assertTrue(started().switchPending(listOf(banks[0].copy(packages = emptySet()), banks[1]), true))
    }

    @Test
    fun theWalkJudgesEachEventByWhatWasOnWhenItWasRecorded() {
        val step = started().walked(
            listOf(seen(event(11), 11), seen(event(12, other), 12), seen(event(9), 9)),
            at(12),
            none,
        )
        assertEquals(setOf(id(11)), step.rows.keys)
        val row = step.rows.getValue(id(11))!!
        assertEquals(DecisionState.WAITING, row.state)
        assertEquals(Decision(eligible = setOf(a), byWalk = true, position = at(11), app = app), row.decision)
        assertEquals(at(12), step.record.cursor)
        assertEquals("only apps of a bank that is on", listOf(app), step.record.updates.keys.map { it.packageName })
    }

    @Test
    fun anEventOfAnUnclearSwitchIsUncertain() {
        val record = ProcessingRecord().switched(on(), banks, true, at(10))
            .let { it.copy(eligibility = it.eligibility.complete(at(12)), cursor = at(10)) }
        val row = record.walked(listOf(seen(event(11), 11)), at(11), none).rows.getValue(id(11))!!
        assertEquals(DecisionState.UNCERTAIN, row.state)
        assertEquals(setOf(a), row.decision.uncertain)
        assertTrue(row.decision.eligible.isEmpty())
    }

    @Test
    fun removalsAndSummariesAreDoneAtOnce() {
        val step = started().walked(
            listOf(
                seen(event(11, key = "k"), 11),
                seen(event(12, key = "k", type = EventType.REMOVED), 12),
                seen(event(13, summary = true), 13),
            ),
            at(13),
            none,
        )
        assertEquals(DecisionState.DONE, step.rows.getValue(id(12))!!.state)
        assertEquals(listOf("REMOVAL"), step.rows.getValue(id(12))!!.decision.reasons)
        assertEquals(DecisionState.DONE, step.rows.getValue(id(13))!!.state)
        assertEquals(listOf("GROUP_SUMMARY"), step.rows.getValue(id(13))!!.decision.reasons)
        assertTrue(step.record.updates.keys.isEmpty())
    }

    @Test
    fun whatTheOpenKeysSayIsKeptInTheRow() {
        val step = started().walked(
            listOf(seen(event(11, key = "k", time = 5), 11), seen(event(12, key = "k", time = 5), 12)),
            at(12),
            none,
        )
        assertEquals(listOf(id(11)), step.rows.getValue(id(12))!!.decision.related)
    }

    @Test
    fun aDecidedEventKeepsItsRowAndStillCountsForItsKey() {
        val step = started().walked(listOf(seen(event(11), 11)), at(11)) { Existing.DECIDED }
        assertTrue(step.rows.isEmpty())
        assertEquals(1, step.record.updates.keys.size)
    }

    @Test
    fun anUnreadableEventLeavesAGapAndAProblemIfItsIdIsKnown() {
        val step = started().walked(listOf(unread(11), unread(12, null), unread(10)), at(12), none)
        assertEquals(listOf(Gap(at(11), id(11)), Gap(at(12))), step.record.gaps)
        val row = step.rows.getValue(id(11))!!
        assertEquals(DecisionState.PROBLEM, row.state)
        assertEquals(listOf(Decision.UNREADABLE_EVENT), row.decision.reasons)
        assertEquals(setOf(id(11)), step.rows.keys)
    }

    @Test
    fun aRepairedEventIsJudgedByItsOwnPositionAsAnyOther() {
        val gap = started().walked(listOf(unread(11)), at(11), none).record
        val off = gap.switched(ProcessingSettings(), banks, true, at(20))
            .let { it.copy(eligibility = it.eligibility.complete(at(20))) }
        val step = off.repaired(at(11), id(11), seen(event(11), 11), emptySet()) { Existing.UNREAD }
        val row = step.rows.getValue(id(11))!!
        assertEquals(DecisionState.WAITING, row.state)
        assertEquals(setOf(a), row.decision.eligible)
        assertFalse(row.decision.marked)
        assertTrue(step.record.gaps.isEmpty())
    }

    @Test
    fun aRepairedEventOfNoBankLosesItsPlaceholder() {
        val gap = started().walked(listOf(unread(11)), at(11), none).record
        val step = gap.repaired(at(11), id(11), seen(event(11, other), 11), emptySet()) { Existing.UNREAD }
        assertEquals(mapOf<String, Judged?>(id(11) to null), step.rows)
    }

    @Test
    fun aRepairedEventWhoseGapWasLostIsUncertain() {
        val step = started().repaired(at(11), id(11), seen(event(11), 11), linkedSources(banks)) { Existing.UNREAD }
        assertEquals(DecisionState.UNCERTAIN, step.rows.getValue(id(11))!!.state)
        assertTrue(step.rows.getValue(id(11))!!.decision.marked)
    }

    @Test
    fun aGapOfADeletedOrStillUnreadableEventIsHandled() {
        val gap = started().walked(listOf(unread(11, null)), at(11), none).record
        assertTrue(gap.repaired(at(11), null, null, emptySet(), none).record.gaps.isEmpty())
        val named = gap.repaired(at(11), null, unread(11), emptySet(), none)
        assertEquals(listOf(Gap(at(11), id(11))), named.record.gaps)
        assertEquals(DecisionState.PROBLEM, named.rows.getValue(id(11))!!.state)
    }

    @Test
    fun aDecidedEventOnlyLosesItsGap() {
        val gap = started().walked(listOf(unread(11)), at(11), none).record
        val step = gap.repaired(at(11), id(11), seen(event(11), 11), emptySet()) { Existing.DECIDED }
        assertTrue(step.rows.isEmpty())
        assertTrue(step.record.gaps.isEmpty())
    }

    @Test
    fun aSpanIsKeptAsLongAsAGapLiesInIt() {
        val gap = started().walked(listOf(unread(11)), at(11), none).record
        val off = gap.switched(ProcessingSettings(), banks, true, at(12))
            .let { it.copy(eligibility = it.eligibility.complete(at(12))) }
        val passed = off.walked(listOf(seen(event(13), 13)), at(13), none).record
        assertEquals(1, passed.eligibility.spans.size)
        val repaired = passed.repaired(at(11), id(11), seen(event(11), 11), emptySet()) { Existing.UNREAD }.record
        assertTrue(repaired.eligibility.spans.isEmpty())
    }

    @Test
    fun aNewLifetimeStartsTheCursorAnewAndKeepsTheKeys() {
        val record = started().walked(listOf(seen(event(11), 11), unread(12)), at(12), none).record
        val entered = record.enteredLifetime("two")
        assertEquals(at(0, "two"), entered.cursor)
        assertEquals(listOf("one", "two"), entered.eligibility.lifetimes)
        assertEquals(record.updates, entered.updates)
        assertTrue("the events are gone", entered.gaps.isEmpty())
    }

    @Test
    fun aResetMakesWhatFollowsTheBoundaryUncertainForAllLinkedApps() {
        val record = resetRecord(banks, true, at(100), at(103), 500)
        assertEquals(ProcessingSettings(), record.eligibility.settings)
        assertFalse(record.eligibility.open)
        assertNull(record.missed)
        assertEquals(at(100), record.cursor)
        assertEquals(AtRecording(emptySet(), emptySet()), record.eligibility.atRecording(app, at(100)))
        assertEquals(AtRecording(emptySet(), setOf(a)), record.eligibility.atRecording(app, at(101)))
        assertEquals(AtRecording(emptySet(), setOf(b)), record.eligibility.atRecording(other, at(103)))
        assertEquals(AtRecording(emptySet(), emptySet()), record.eligibility.atRecording(app, at(104)))
        assertEquals(Updates.reset(listOf(app, other), 500), record.updates)
    }

    @Test
    fun aResetWithoutAProvenBoundaryOnlySaysThatSomeMayBeMissed() {
        val record = resetRecord(banks, true, null, at(103), 500)
        assertEquals(Missed(at(103)), record.missed)
        assertTrue(record.eligibility.spans.isEmpty())
        assertNull(record.eligibility.readFrom(record.cursor))
    }

    @Test
    fun theSearchListsEventsWithoutARowOfLinkedAppsUpToTheReset() {
        val record = resetRecord(banks, true, null, at(12), 500).let { it.copy(missed = Missed(at(12), at(0))) }
        val step = record.searched(
            listOf(
                seen(event(8), 8),
                seen(event(9, "com.example.chat"), 9),
                seen(event(10), 10),
                seen(event(11, type = EventType.REMOVED), 11),
                unread(12),
                seen(event(13), 13),
            ),
            at(13),
            more = true,
            linkedSources(banks),
            { if (it == id(10)) Existing.DECIDED else Existing.NONE },
        )
        assertEquals(setOf(id(8), id(11), id(12)), step.rows.keys)
        assertEquals(DecisionState.UNCERTAIN, step.rows.getValue(id(8))!!.state)
        assertFalse("proves nothing to a later reset", step.rows.getValue(id(8))!!.decision.byWalk)
        assertEquals(DecisionState.DONE, step.rows.getValue(id(11))!!.state)
        assertEquals(DecisionState.PROBLEM, step.rows.getValue(id(12))!!.state)
        assertNull("the reset is passed", step.record.missed)
    }

    @Test
    fun theSearchKeepsItsPlaceUntilItIsThrough() {
        val record = resetRecord(banks, true, null, at(100), 500).let { it.copy(missed = Missed(at(100), at(0))) }
        val step = record.searched(listOf(seen(event(8), 8)), at(8), more = true, linkedSources(banks), none)
        assertEquals(Missed(at(100), at(8)), step.record.missed)
        assertNull(step.record.searched(emptyList(), at(8), false, linkedSources(banks), none).record.missed)
    }

    @Test
    fun theRecordSurvivesStorageAndSaysNothingAboutItself() {
        val record = started().walked(listOf(seen(event(11, key = "k\uD83D"), 11), unread(12)), at(12), none).record
            .copy(missed = Missed(at(3), at(1)))
        val json = LosslessJson.encode(ProcessingRecord.serializer(), record)
        assertEquals(record, LosslessJson.decode(ProcessingRecord.serializer(), json))
        assertEquals("ProcessingRecord", record.toString())
        assertEquals("Gap", record.gaps.single().toString())
        assertEquals("Missed", record.missed.toString())
        assertEquals("Decision", Decision(related = listOf(id(1))).toString())
    }

    /** Bank A on from behind 10, the cursor at 10, and the app unlinked without a switch. */
    private val unlinked = listOf(banks[0].copy(packages = emptySet()), banks[1])

    @Test
    fun aChangeThatWasNotSwitchedGoesBackToTheCursor() {
        val record = started().reconciled(unlinked, true, at(13))
        assertFalse(record.switchPending(unlinked, true))
        assertEquals(AtRecording(emptySet(), setOf(a)), record.eligibility.atRecording(app, at(11)))
        assertEquals(AtRecording(emptySet(), setOf(a)), record.eligibility.atRecording(app, at(13)))
        assertNull(record.missed)
        val linked = listOf(banks[0].copy(packages = setOf(app, "com.example.second")), banks[1])
        val added = started().reconciled(linked, true, at(13))
        assertEquals(setOf(a), added.eligibility.atRecording("com.example.second", at(11)).uncertain)
        assertEquals(setOf(a), added.eligibility.atRecording(app, at(11)).eligible)
    }

    @Test
    fun withoutAPositionTheRepairStaysOpen() {
        val record = started().reconciled(unlinked, true, null)
        assertTrue(record.eligibility.open)
        assertEquals(at(10), record.eligibility.spans.single().end?.before)
        assertEquals(record, record.reconciled(unlinked, true, null))
        assertFalse(record.reconciled(unlinked, true, at(13)).eligibility.open)
    }

    @Test
    fun withNothingToGoBackToTheRepairStartsNowAndSaysSo() {
        val pending = ProcessingRecord().switched(on(), banks, true, null)
        val record = pending.reconciled(banks, true, at(13))
        assertEquals(Missed(at(13)), record.missed)
        assertEquals(setOf(a), record.eligibility.atRecording(app, at(14)).eligible)
        assertTrue(record.eligibility.atRecording(app, at(13)).eligible.isEmpty())
        assertEquals(pending, pending.reconciled(banks, true, null))
        val older = pending.copy(missed = Missed(at(20), at(5))).reconciled(banks, true, at(13))
        assertEquals(Missed(at(20), at(5)), older.missed)
        val anew = pending.copy(missed = Missed(at(20), at(5))).reconciled(banks, true, at(3, "two"))
        assertEquals(Missed(at(3, "two"), at(0, "two")), anew.missed)
    }

    @Test
    fun aChangeRepairsFirstAndThenSwitchesAtThePositionReadNow() {
        val record = started().changedTo(ProcessingSettings(), unlinked, true, unlinked, at(13), null)
        assertEquals(setOf(a), record.eligibility.atRecording(app, at(11)).uncertain)
        val nameless = ProcessingRecord().switched(on(), banks, true, null)
        val off = nameless.changedTo(on().copy(default = ProcessingMode.PREPARE), banks, true, banks, null, at(9))
        assertTrue("no span without a repair", off.eligibility.spans.isEmpty())
    }

    @Test
    fun aBankThatCannotBeReadStaysAsTheSettingsSay() {
        val rest = listOf(banks[1])
        val record = started()
        assertFalse(record.switchPending(rest, complete = false))
        assertEquals(record, record.reconciled(rest, false, at(20)))
        assertEquals(setOf(Source(a, app)), record.switched(on(listOf(a, b)), rest, false, at(20)).eligibility.openSources
            .filter { it.institutionId == a }.toSet())
        for (off in listOf(ProcessingSettings(), on().copy(paused = true))) {
            assertTrue(record.switched(off, rest, false, at(20)).eligibility.openSources.isEmpty())
        }
        assertTrue("a complete catalog says it is gone", record.switchPending(rest, complete = true))
    }

    @Test
    fun rowsMadeWhileSomeAreMissedProveNothing() {
        val record = started().copy(missed = Missed(at(10)))
        val rows = record.walked(listOf(seen(event(11), 11), unread(12)), at(12), none).rows
        assertEquals(listOf(false, false), rows.values.map { it!!.decision.byWalk })
        val gap = record.walked(listOf(unread(11)), at(11), none).record
        val step = gap.repaired(at(11), id(11), seen(event(11), 11), emptySet()) { Existing.UNREAD }
        assertFalse(step.rows.getValue(id(11))!!.decision.byWalk)
    }

    @Test
    fun aResetThatCannotReadEveryBankAlsoSaysThatSomeMayBeMissed() {
        val record = resetRecord(banks, false, at(100), at(103), 500)
        assertEquals(Missed(at(103)), record.missed)
        assertEquals(setOf(a), record.eligibility.atRecording(app, at(101)).uncertain)
    }

    @Test
    fun aDeletedEventTakesItsPlaceholderWithItAndNeverADecision() {
        val gap = started().walked(listOf(unread(11)), at(11), none).record
        val step = gap.repaired(at(11), id(11), null, emptySet()) { Existing.UNREAD }
        assertEquals(mapOf<String, Judged?>(id(11) to null), step.rows)
        assertTrue(step.record.gaps.isEmpty())
        assertTrue(gap.repaired(at(11), id(11), null, emptySet()) { Existing.DECIDED }.rows.isEmpty())
    }

    // A change of the catalog that was stored without its switch

    private fun ProcessingRecord.stateOf(seq: Long) =
        walked(listOf(seen(event(seq), seq)), at(seq), none).rows[id(seq)]?.state

    @Test
    fun afterAnUnmadeSwitchWhatFollowedTheCursorIsUncertainAlsoForABankThatLooksUnchanged() {
        val record = started().reconciled(banks, true, at(20), unmade = true)
        assertFalse(record.switchPending(banks, true))
        assertEquals(DecisionState.UNCERTAIN, record.stateOf(11))
        assertEquals(DecisionState.UNCERTAIN, record.stateOf(20))
        assertEquals(DecisionState.WAITING, record.stateOf(21))
    }

    @Test
    fun anUnmadeSwitchIsRepairedAlsoBeforeAPositionCanBeRead() {
        val record = started().reconciled(banks, true, null, unmade = true)
        assertTrue(record.switchPending(banks, true))
        val later = record.reconciled(banks, true, at(20))
        assertEquals(DecisionState.UNCERTAIN, later.stateOf(11))
        assertEquals(DecisionState.WAITING, later.stateOf(21))
    }

    @Test
    fun anUnmadeSwitchCountsFromTheFirstStartWithoutACursor() {
        val record = started().copy(cursor = null).reconciled(banks, true, at(20), unmade = true)
        assertEquals(DecisionState.UNCERTAIN, record.stateOf(11))
        assertEquals(DecisionState.WAITING, record.stateOf(21))
    }

    @Test
    fun anUnmadeSwitchTurnsNothingOn() {
        val off = started().switched(ProcessingSettings(), banks, true, at(12))
        val record = off.copy(eligibility = off.eligibility.complete(at(12)))
        assertEquals(record, record.reconciled(banks, true, at(20), unmade = true))
    }

    @Test
    fun aSearchThatCouldNotSeeEveryBankKeepsSayingThatSomeAreMissed() {
        val record = ProcessingRecord(missed = Missed(at(8), at(0)))
        val step = record.searched(listOf(seen(event(8), 8)), at(8), false, linkedSources(banks), none, false)
        assertEquals(Missed(at(8)), step.record.missed)
        assertEquals(setOf(id(8)), step.rows.keys)
    }

    // A repaired event among the posts of its key

    private fun post(number: Long, key: String = "k", time: Long = 5) = event(number, key = key, time = time)

    private fun removal(number: Long, key: String = "k") = event(number, key = key, type = EventType.REMOVED)

    private fun ProcessingRecord.walk(vararg seen: Seen, existing: (String) -> Existing = none) =
        walked(seen.toList(), at(seen.maxOf { it.position.seq }), existing)

    private fun ProcessingRecord.repair(event: CapturedEvent, seq: Long, existing: Existing = Existing.UNREAD) =
        repaired(at(seq), event.id, seen(event, seq), emptySet()) { existing }

    private fun Step.decisionOf(number: Long) = rows.getValue(id(number))!!.decision

    @Test
    fun aRepairedEventNamesThePostsOfItsKeyBeforeAndAfterIt() {
        val walked = started().walk(seen(post(11), 11), unread(12), seen(post(13), 13)).record
        val step = walked.repair(post(12), 12)
        assertEquals(listOf(id(11), id(13)), step.decisionOf(12).related)
        assertFalse(step.decisionOf(12).marked)
        val later = step.record.walk(seen(post(14), 14))
        assertTrue("it is among the posts of its key", id(12) in later.decisionOf(14).related)
    }

    @Test
    fun aKeyRemovedWhileThereIsAGapIsStillCompared() {
        val walked = started().walk(unread(11), seen(post(12), 12), seen(removal(13), 13)).record
        val step = walked.repair(post(11), 11)
        assertEquals(listOf(id(12)), step.decisionOf(11).related)
        // It may have been posted after the removal, so it is open now: a question too many, never one too few.
        assertEquals(listOf(id(11)), step.record.walk(seen(post(14), 14)).decisionOf(14).related)
    }

    @Test
    fun anEventPostedAfterTheRemovalIsAmongTheOpenPostsOnceRepaired() {
        val walked = started().walk(unread(11), seen(post(12), 12), seen(removal(13), 13), unread(14)).record
        val repaired = walked.repair(post(14, time = 7), 14).record
        assertEquals(listOf(id(14)), repaired.walk(seen(post(15, time = 7), 15)).decisionOf(15).related)
    }

    @Test
    fun theMarksOfTheAppAreAskedAlsoForAKeyThatIsOnlyKnownClosed() {
        val others = (1..Updates.MAX_KEYS).map { seen(post(20L + it, "other$it", 0), 20L + it) }
        val walked = started()
            .walk(unread(11), seen(post(12), 12), seen(removal(13), 13), seen(post(14, time = 100), 14), *others.toTypedArray())
            .record
        assertTrue(walked.repair(post(11, time = 100), 11).decisionOf(11).marked)
    }

    @Test
    fun aRemovalStillEndsItsKeyForOrdinaryPostsWhileThereIsAGap() {
        val step = started().walk(unread(11), seen(post(12), 12), seen(removal(13), 13), seen(post(14), 14))
        assertEquals(emptyList<String>(), step.decisionOf(14).related)
        assertFalse(step.decisionOf(14).marked)
    }

    @Test
    fun aKeyClosedBeforeTheGapIsNotCompared() {
        val walked = started().walk(seen(post(11), 11), seen(removal(12), 12), unread(13)).record
        val step = walked.repair(post(13), 13)
        assertEquals(emptyList<String>(), step.decisionOf(13).related)
        assertFalse(step.decisionOf(13).marked)
    }

    @Test
    fun twoRepairedEventsOfAClosedKeyFindEachOther() {
        val walked = started().walk(unread(11), seen(post(12), 12), unread(13), seen(removal(14), 14)).record
        val first = walked.repair(post(11), 11)
        val second = first.record.repair(post(13), 13)
        assertEquals(listOf(id(12)), first.decisionOf(11).related)
        assertEquals(listOf(id(12), id(11)), second.decisionOf(13).related)
    }

    @Test
    fun aClosedKeyThatHadToBeDroppedMarksWhatIsRepaired() {
        for (closed in listOf(Updates.MAX_KEYS, Updates.MAX_KEYS + 1)) {
            val seen = (0 until closed).flatMap { number ->
                val seq = 12L + 2 * number
                listOf(seen(post(seq, "key$number", 0), seq), seen(removal(seq + 1, "key$number"), seq + 1))
            }
            val walked = started().walk(unread(11), *seen.toTypedArray()).record
            assertEquals("$closed", closed > Updates.MAX_KEYS, walked.repair(post(11), 11).decisionOf(11).marked)
        }
    }

    @Test
    fun aRepairedEventUnderTheMarksOfItsAppIsMarked() {
        val seen = (0..Updates.MAX_KEYS).map { seen(post(12L + it, "key$it", 100), 12L + it) }
        val walked = started().walk(unread(11), *seen.toTypedArray()).record
        assertTrue(walked.repair(post(11, "gone", 100), 11).decisionOf(11).marked)
    }

    // A decided event and the rows that may be about the same notification

    @Test
    fun aDoneEventIsToldToTheOpenRowsThatItMayRepeat() {
        val done = { it: String -> if (it == id(12)) Existing.DONE else Existing.NONE }
        val together = started().walk(seen(post(11), 11), seen(post(12), 12), existing = done)
        assertEquals(listOf(id(12)), together.decisionOf(11).related)
        val first = started().walk(seen(post(11), 11)).record
        val later = first.walk(seen(post(12), 12), existing = done)
        assertEquals(mapOf(id(11) to setOf(id(12))), later.related)
    }

    @Test
    fun anEventThatIsNotDoneIsNeverAddedToAnOlderRow() {
        val open = { it: String -> if (it == id(12)) Existing.DECIDED else Existing.NONE }
        val step = started().walk(seen(post(11), 11), seen(post(12), 12), existing = open)
        assertEquals(emptyList<String>(), step.decisionOf(11).related)
        assertTrue(step.related.isEmpty())
    }

    @Test
    fun aRepairedEventThatIsDoneAlreadyIsToldToTheOthers() {
        val walked = started().walk(seen(post(11), 11), unread(12), seen(post(13), 13)).record
        val step = walked.repair(post(12), 12, Existing.DONE)
        assertEquals(mapOf(id(11) to setOf(id(12)), id(13) to setOf(id(12))), step.related)
        assertTrue(step.rows.isEmpty())
    }

    @Test
    fun onlyARowStillToBeDecidedTakesAnother() {
        fun row(state: DecisionState, vararg reasons: String) =
            Judged(state, Decision(reasons = reasons.toList())).knowing(id(1))?.decision?.related
        assertEquals(listOf(id(1)), row(DecisionState.WAITING))
        assertEquals(listOf(id(1)), row(DecisionState.PROBLEM, "TOO_MUCH_WORK"))
        assertEquals(null, row(DecisionState.PROBLEM, Decision.UNREADABLE_EVENT))
        for (state in listOf(DecisionState.TASK, DecisionState.UNCERTAIN, DecisionState.DONE, DecisionState.UNMATCHED)) {
            assertEquals(null, row(state))
        }
    }

    @Test
    fun `every row that is still open or waits for the owner learns of a done event`() {
        fun told(state: DecisionState) = Judged(state, Decision()).knowing("done")?.decision?.related

        for (state in listOf(DecisionState.WAITING, DecisionState.TASK, DecisionState.UNCERTAIN)) {
            assertEquals(state.name, listOf("done"), told(state))
        }
        assertEquals(listOf("done"), told(DecisionState.PROBLEM))
        assertNull(told(DecisionState.DONE))
        assertNull(told(DecisionState.UNMATCHED))
    }
}
