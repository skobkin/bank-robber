package skobkin.bankrobber.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.model.EventPosition
import skobkin.bankrobber.model.LosslessJson
import kotlin.random.Random

class EligibilityTest {
    private val a = InstitutionId("00000000-0000-0000-0000-00000000000a")
    private val b = InstitutionId("00000000-0000-0000-0000-00000000000b")
    private val app = "com.example.bank"
    private val banks = listOf(
        Institution(a, "Demo Bank", packages = setOf(app)),
        Institution(b, "Demo Wallet", packages = setOf(app)),
    )

    private fun at(seq: Long, lifetime: String = "one") = EventPosition(lifetime, seq)

    private fun on(first: InstitutionId? = null, second: InstitutionId? = null) =
        ProcessingSettings(institutions = listOfNotNull(first, second).associateWith { ProcessingMode.PREPARE })

    private fun Eligibility.switch(settings: ProcessingSettings, before: Long, after: Long = before) =
        begin(settings, banks, at(before)).complete(at(after))

    private fun Eligibility.eligible(position: EventPosition) = atRecording(app, position).eligible

    private fun Eligibility.uncertain(position: EventPosition) = atRecording(app, position).uncertain

    private fun Eligibility.expect(position: EventPosition, eligible: Set<InstitutionId>, uncertain: Set<InstitutionId>) {
        assertEquals("$position", AtRecording(eligible, uncertain), atRecording(app, position))
    }

    @Test
    fun onlyTheLinkedAppsOfActiveInstitutionsThatPrepareAreOn() {
        val all = setOf(Source(a, app), Source(b, app))
        assertEquals(emptySet<Source>(), ProcessingSettings().sources(banks))
        assertEquals(all, ProcessingSettings(default = ProcessingMode.PREPARE).sources(banks))
        assertEquals(
            setOf(Source(b, app)),
            ProcessingSettings(ProcessingMode.PREPARE, mapOf(a to ProcessingMode.OFF)).sources(banks),
        )
        assertEquals(setOf(Source(a, app)), on(a).sources(banks))
        assertEquals(emptySet<Source>(), ProcessingSettings(ProcessingMode.PREPARE, paused = true).sources(banks))
        val changed = listOf(banks[0].copy(archived = true), banks[1].copy(packages = emptySet()))
        assertEquals(emptySet<Source>(), on(a, b).sources(changed))
    }

    @Test
    fun switchingOnCountsFromAfterAndSwitchingOffUpToBefore() {
        val state = Eligibility().switch(on(a), before = 10, after = 12).switch(on(), before = 20, after = 22)
        state.expect(at(10), emptySet(), emptySet())
        state.expect(at(11), emptySet(), setOf(a))
        state.expect(at(12), emptySet(), setOf(a))
        state.expect(at(13), setOf(a), emptySet())
        state.expect(at(20), setOf(a), emptySet())
        state.expect(at(21), emptySet(), setOf(a))
        state.expect(at(22), emptySet(), setOf(a))
        state.expect(at(23), emptySet(), emptySet())
    }

    @Test
    fun whileASwitchIsOpenAllBehindItsBeforeIsUncertain() {
        val starting = Eligibility().begin(on(a), banks, at(10))
        assertTrue(starting.open)
        starting.expect(at(10), emptySet(), emptySet())
        starting.expect(at(1_000), emptySet(), setOf(a))
        assertFalse(starting.complete(at(10)).open)

        val stopping = starting.complete(at(10)).begin(on(), banks, at(20))
        assertTrue(stopping.open)
        stopping.expect(at(20), setOf(a), emptySet())
        stopping.expect(at(1_000), emptySet(), setOf(a))
    }

    @Test
    fun switchingOffInARunningProcessKeepsTheBacklog() {
        // Events 11 to 13 are unread when the events fail; the last committed one is still known.
        val off = Eligibility().switch(on(a), 10).begin(on(), banks, at(13)).complete(at(15))
        for (seq in 11L..13L) off.expect(at(seq), setOf(a), emptySet())
        off.expect(at(16), emptySet(), emptySet())
    }

    @Test
    fun switchingOffAfterAColdStartLeavesAllBehindTheCursorUncertain() {
        val off = Eligibility().switch(on(a), 10).begin(on(), banks, at(11)).complete(at(15))
        off.expect(at(11), setOf(a), emptySet())
        val again = off.switch(on(a), 20).continued()
        for (seq in 12L..15L) again.expect(at(seq), emptySet(), setOf(a))
    }

    @Test
    fun aCrashWhileSwitchingOnLeavesTheEventsUpToTheLaterAfterUncertain() {
        val restarted = LosslessJson.encode(Eligibility.serializer(), Eligibility().begin(on(a), banks, at(10)))
            .let { LosslessJson.decode(Eligibility.serializer(), it) }
            .complete(at(12))
        restarted.expect(at(11), emptySet(), setOf(a))
        restarted.expect(at(12), emptySet(), setOf(a))
        restarted.expect(at(13), setOf(a), emptySet())
    }

    @Test
    fun aBankSwitchedOnLaterIsNotAmongThoseOfAnEarlierEvent() {
        val state = Eligibility().switch(on(a), 10).switch(on(a, b), 20)
        state.expect(at(11), setOf(a), emptySet())
        state.expect(at(21), setOf(a, b), emptySet())
        val unsure = Eligibility().switch(on(a), 10).switch(on(a, b), 20, 22)
        unsure.expect(at(21), setOf(a), setOf(b))
    }

    @Test
    fun onlyTheCurrentSpanOfTheSameBankLetsAnEventGo() {
        val first = Eligibility().switch(on(a, b), 10)
        assertTrue(first.inCurrentSpanOrContinued(Source(b, app), at(11)))

        val off = first.switch(on(a), 12)
        assertFalse(off.inCurrentSpanOrContinued(Source(b, app), at(11)))

        val again = off.switch(on(a, b), 14)
        assertEquals(setOf(a, b), again.eligible(at(11)))
        assertTrue(again.inCurrentSpanOrContinued(Source(a, app), at(11)))
        assertFalse(again.inCurrentSpanOrContinued(Source(b, app), at(11)))

        val button = again.continued()
        assertTrue(button.inCurrentSpanOrContinued(Source(b, app), at(11)))

        val offAfterButton = button.switch(on(a), 16)
        assertEquals("only a, still on", listOf(true, false, false), offAfterButton.spans.map { it.continued })
        assertFalse(offAfterButton.inCurrentSpanOrContinued(Source(b, app), at(11)))
        assertFalse(offAfterButton.switch(on(a, b), 18).inCurrentSpanOrContinued(Source(b, app), at(11)))
    }

    @Test
    fun pauseAndArchivingEndSpansLikeOff() {
        val started = Eligibility().switch(on(a, b), 10)
        val paused = started.switch(on(a, b).copy(paused = true), 20)
        paused.expect(at(21), emptySet(), emptySet())
        val archived = started.begin(on(a, b), listOf(banks[0].copy(archived = true), banks[1]), at(20))
            .complete(at(20))
        archived.expect(at(21), setOf(b), emptySet())
    }

    @Test
    fun aSecondSwitchOverAnOpenOneKeepsTheEarlierBefore() {
        val offOverOn = Eligibility().begin(on(a), banks, at(10)).begin(on(), banks, at(20))
        assertEquals(Boundary(at(10)), offOverOn.spans.single().end)
        offOverOn.expect(at(10), emptySet(), emptySet())
        offOverOn.expect(at(11), emptySet(), setOf(a))
        val done = offOverOn.complete(at(25))
        done.expect(at(25), emptySet(), setOf(a))
        done.expect(at(26), emptySet(), emptySet())

        val onOverOff = Eligibility().switch(on(a), 5).begin(on(), banks, at(10)).begin(on(a), banks, at(20))
        assertEquals(listOf(Boundary(at(10)), Boundary(at(10))), listOf(onOverOff.spans[0].end, onOverOff.spans[1].start))
        onOverOff.expect(at(10), setOf(a), emptySet())
        onOverOff.expect(at(11), emptySet(), setOf(a))
        val both = onOverOff.complete(at(25))
        both.expect(at(25), emptySet(), setOf(a))
        both.expect(at(26), setOf(a), emptySet())
    }

    @Test
    fun aRecreatedDatabaseFallsUnderTheCurrentSetting() {
        val new = at(1, "two")
        Eligibility().switch(on(a), 10).expect(new, setOf(a), emptySet())
        Eligibility().switch(on(a), 10).switch(on(), 20).expect(new, emptySet(), emptySet())
    }

    @Test
    fun aDatabaseRecreatedDuringASwitchLeavesItsEventsUncertainUpToAfter() {
        val starting = Eligibility().begin(on(a), banks, at(10))
        starting.expect(at(1, "two"), emptySet(), setOf(a))
        val started = starting.complete(at(3, "two"))
        started.expect(at(3, "two"), emptySet(), setOf(a))
        started.expect(at(4, "two"), setOf(a), emptySet())
        // The old file is wholly before the new one, whatever the numbers.
        started.expect(at(9), emptySet(), emptySet())
        started.expect(at(11), emptySet(), setOf(a))

        val stopping = Eligibility().switch(on(a), 10).begin(on(), banks, at(20))
        stopping.expect(at(1, "two"), emptySet(), setOf(a))
        val stopped = stopping.complete(at(3, "two"))
        stopped.expect(at(3, "two"), emptySet(), setOf(a))
        stopped.expect(at(4, "two"), emptySet(), emptySet())
        stopped.expect(at(20), setOf(a), emptySet())
    }

    @Test
    fun aNotedLifetimeIsOlderThanALaterOne() {
        val state = Eligibility().switch(on(a), 100).noted("two")
            .begin(on(), banks, at(5, "three")).complete(at(5, "three"))
        state.expect(at(1_000), setOf(a), emptySet())
        state.expect(at(7, "two"), setOf(a), emptySet())
        state.expect(at(6, "three"), emptySet(), emptySet())
    }

    @Test
    fun spansThatCanNoLongerMatterAreDropped() {
        val state = Eligibility().switch(on(a), 10).switch(on(), 20, 22).switch(on(a), 30)
        assertEquals(2, state.pruned(null, emptyList()).spans.size)
        assertEquals("the cursor is not past it", 2, state.pruned(at(21), emptyList()).spans.size)
        assertEquals("a gap lies in it", 2, state.pruned(at(40), listOf(at(15))).spans.size)
        assertEquals("a gap in its uncertain end", 2, state.pruned(at(40), listOf(at(21))).spans.size)
        val pruned = state.pruned(at(22), listOf(at(5), at(25)))
        assertEquals(1, pruned.spans.size)
        pruned.expect(at(31), setOf(a), emptySet())
        assertEquals(1, pruned.pruned(at(1_000), emptyList()).spans.size)
    }

    @Test
    fun nothingIsDroppedWhileTheLifetimeOfTheCursorIsNotNoted() {
        // The walk reached two/50 without noting "two"; then the database was recreated once more.
        val off = Eligibility().switch(on(a), 10).begin(on(), banks, at(9, "three")).complete(at(9, "three"))
        off.expect(at(5, "three"), setOf(a), emptySet())
        val pruned = off.pruned(at(50, "two"), emptyList())
        assertEquals(off, pruned)
        pruned.expect(at(5, "three"), setOf(a), emptySet())
    }

    /** The naive model knows at each event whether its bank was on, off or between the two. */
    @Test
    fun agreesWithANaiveModelOverRandomSwitches() {
        repeat(500) { seed ->
            val random = Random(seed)
            var state = Eligibility()
            var lifetime = 0
            var seq = 0L
            var wanted = emptySet<InstitutionId>()
            val switching = mutableSetOf<InstitutionId>()
            val events = mutableListOf<Pair<EventPosition, AtRecording>>()
            fun now() = at(seq, "lifetime-$lifetime")
            repeat(60) {
                when (random.nextInt(10)) {
                    0, 1 -> {
                        val next = listOf(a, b).filter { random.nextBoolean() }.toSet()
                        state = state.begin(on(next.elementAtOrNull(0), next.elementAtOrNull(1)), banks, now())
                        switching += (next - wanted) + (wanted - next)
                        wanted = next
                    }

                    2, 3 -> {
                        state = state.complete(now())
                        switching.clear()
                    }

                    4 -> if (random.nextInt(4) == 0) {
                        lifetime++
                        seq = 0
                        events.clear()
                    }

                    else -> {
                        seq++
                        events += now() to AtRecording(wanted - switching, switching.toSet())
                    }
                }
            }
            for ((position, expected) in events) {
                assertEquals("seed $seed at $position", expected, state.atRecording(app, position))
            }
        }
    }

    @Test
    fun survivesSerialization() {
        val state = Eligibility().switch(on(a), 10).begin(on(b), banks, at(20)).continued()
        val json = LosslessJson.encode(Eligibility.serializer(), state)
        assertEquals(state, LosslessJson.decode(Eligibility.serializer(), json))
    }

    @Test
    fun readingGoesOnFromTheCursorWhileASpanGoesOnBehindIt() {
        val state = Eligibility().switch(on(a), before = 10).switch(on(), before = 20).switch(on(a), before = 30)
        assertEquals(at(10), state.readFrom(null))
        assertEquals(at(10), state.readFrom(at(5)))
        assertEquals(at(15), state.readFrom(at(15)))
        assertEquals("what lies between the spans is skipped", at(30), state.readFrom(at(20)))
        assertEquals(at(30), state.readFrom(at(25)))
        assertEquals(at(99), state.readFrom(at(99)))
    }

    @Test
    fun nothingIsLeftToReadBehindTheLastEndedSpan() {
        assertEquals(null, Eligibility().readFrom(null))
        val state = Eligibility().switch(on(a), before = 10).switch(on(), before = 20, after = 22)
        assertEquals(at(21), state.readFrom(at(21)))
        assertEquals(null, state.readFrom(at(22)))
        assertEquals(null, state.readFrom(at(1, "two")))
    }

    @Test
    fun aPositionIsCoveredWhenSomeBankWasOrMayHaveBeenOn() {
        val state = Eligibility().switch(on(a), before = 10, after = 12).switch(on(), before = 20, after = 22)
        assertFalse(state.covers(at(10)))
        assertTrue(state.covers(at(11)))
        assertTrue(state.covers(at(22)))
        assertFalse(state.covers(at(23)))
    }

    @Test
    fun theOpenSourcesAreThoseOfTheSpansThatDidNotEnd() {
        val state = Eligibility().switch(on(a, b), before = 10).switch(on(b), before = 20)
        assertEquals(setOf(Source(b, app)), state.openSources)
    }
}
