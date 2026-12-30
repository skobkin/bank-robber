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
        ProcessingRecord().switched(on(), banks, at(10)).let {
            it.copy(eligibility = it.eligibility.complete(at(10)), cursor = at(10))
        }

    @Test
    fun aSwitchThatChangesNothingLeavesTheRecordAsItIs() {
        val record = started()
        assertEquals(record, record.switched(on(), banks, at(20)))
        assertEquals(ProcessingRecord(), ProcessingRecord().switched(ProcessingSettings(), banks, at(20)))
    }

    @Test
    fun settingsThatTurnNothingOnOrOffAreStillKept() {
        val paused = ProcessingSettings(paused = true)
        val record = ProcessingRecord().switched(paused, banks, null)
        assertEquals(paused, record.eligibility.settings)
        assertTrue(record.eligibility.spans.isEmpty())
    }

    @Test
    fun withoutAPositionTheCursorOrElseTheFirstStartStandsForIt() {
        val off = started().switched(ProcessingSettings(), banks, null)
        assertEquals(at(10), off.eligibility.spans.single().end?.before)
        val beforeTheWalk = started().copy(cursor = null).switched(ProcessingSettings(), banks, null)
        assertEquals(at(10), beforeTheWalk.eligibility.spans.single().end?.before)
    }

    @Test
    fun aSwitchThatCannotNameAnyPositionMakesNoSpan() {
        val record = ProcessingRecord().switched(on(), banks, null)
        assertEquals(on(), record.eligibility.settings)
        assertTrue(record.eligibility.spans.isEmpty())
        assertTrue(record.switchPending(banks))
    }

    @Test
    fun aSwitchIsPendingWhileItIsOpenOrTheSpansDifferFromWhatIsOn() {
        assertFalse(ProcessingRecord().switchPending(banks))
        assertFalse(started().switchPending(banks))
        assertTrue(ProcessingRecord().switched(on(), banks, at(10)).switchPending(banks))
        assertTrue(started().switchPending(listOf(banks[0].copy(packages = emptySet()), banks[1])))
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
        assertEquals(Decision(eligible = setOf(a), byWalk = true, position = at(11)), row.decision)
        assertEquals(at(12), step.record.cursor)
        assertEquals("only apps of a bank that is on", listOf(app), step.record.updates.keys.map { it.packageName })
    }

    @Test
    fun anEventOfAnUnclearSwitchIsUncertain() {
        val record = ProcessingRecord().switched(on(), banks, at(10))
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
        assertEquals(listOf(id(11)), step.rows.getValue(id(12))!!.decision.earlier)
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
    fun aRepairedEventIsJudgedByItsOwnPositionAndCountsAsMarked() {
        val gap = started().walked(listOf(unread(11)), at(11), none).record
        val off = gap.switched(ProcessingSettings(), banks, at(20))
            .let { it.copy(eligibility = it.eligibility.complete(at(20))) }
        val step = off.repaired(at(11), seen(event(11), 11), emptySet()) { Existing.UNREAD }
        val row = step.rows.getValue(id(11))!!
        assertEquals(DecisionState.WAITING, row.state)
        assertEquals(setOf(a), row.decision.eligible)
        assertTrue(row.decision.marked)
        assertTrue(step.record.gaps.isEmpty())
    }

    @Test
    fun aRepairedEventOfNoBankLosesItsPlaceholder() {
        val gap = started().walked(listOf(unread(11)), at(11), none).record
        val step = gap.repaired(at(11), seen(event(11, other), 11), emptySet()) { Existing.UNREAD }
        assertEquals(mapOf<String, Judged?>(id(11) to null), step.rows)
    }

    @Test
    fun aRepairedEventWhoseGapWasLostIsUncertain() {
        val step = started().repaired(at(11), seen(event(11), 11), linkedSources(banks)) { Existing.UNREAD }
        assertEquals(DecisionState.UNCERTAIN, step.rows.getValue(id(11))!!.state)
    }

    @Test
    fun aGapOfADeletedOrStillUnreadableEventIsHandled() {
        val gap = started().walked(listOf(unread(11, null)), at(11), none).record
        assertTrue(gap.repaired(at(11), null, emptySet(), none).record.gaps.isEmpty())
        val named = gap.repaired(at(11), unread(11), emptySet(), none)
        assertEquals(listOf(Gap(at(11), id(11))), named.record.gaps)
        assertEquals(DecisionState.PROBLEM, named.rows.getValue(id(11))!!.state)
    }

    @Test
    fun aDecidedEventOnlyLosesItsGap() {
        val gap = started().walked(listOf(unread(11)), at(11), none).record
        val step = gap.repaired(at(11), seen(event(11), 11), emptySet()) { Existing.DECIDED }
        assertTrue(step.rows.isEmpty())
        assertTrue(step.record.gaps.isEmpty())
    }

    @Test
    fun aSpanIsKeptAsLongAsAGapLiesInIt() {
        val gap = started().walked(listOf(unread(11)), at(11), none).record
        val off = gap.switched(ProcessingSettings(), banks, at(12))
            .let { it.copy(eligibility = it.eligibility.complete(at(12))) }
        val passed = off.walked(listOf(seen(event(13), 13)), at(13), none).record
        assertEquals(1, passed.eligibility.spans.size)
        val repaired = passed.repaired(at(11), seen(event(11), 11), emptySet()) { Existing.UNREAD }.record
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
        val record = resetRecord(banks, at(100), at(103), 500)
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
        val record = resetRecord(banks, null, at(103), 500)
        assertEquals(Missed(at(103)), record.missed)
        assertTrue(record.eligibility.spans.isEmpty())
        assertNull(record.eligibility.readFrom(record.cursor))
    }

    @Test
    fun theSearchListsEventsWithoutARowOfLinkedAppsUpToTheReset() {
        val record = resetRecord(banks, null, at(12), 500).let { it.copy(missed = Missed(at(12), at(0))) }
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
        ) { if (it == id(10)) Existing.DECIDED else Existing.NONE }
        assertEquals(setOf(id(8), id(11), id(12)), step.rows.keys)
        assertEquals(DecisionState.UNCERTAIN, step.rows.getValue(id(8))!!.state)
        assertFalse("proves nothing to a later reset", step.rows.getValue(id(8))!!.decision.byWalk)
        assertEquals(DecisionState.DONE, step.rows.getValue(id(11))!!.state)
        assertEquals(DecisionState.PROBLEM, step.rows.getValue(id(12))!!.state)
        assertNull("the reset is passed", step.record.missed)
    }

    @Test
    fun theSearchKeepsItsPlaceUntilItIsThrough() {
        val record = resetRecord(banks, null, at(100), 500).let { it.copy(missed = Missed(at(100), at(0))) }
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
        assertEquals("Decision", Decision(earlier = listOf(id(1))).toString())
    }
}
