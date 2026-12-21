package freefall.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive

/** Phase 12: step 1's table, row by row, the steer's text and the last 10 messages (PLAN-v2.md). */
class HeardTest {
    /** Upstream's stop phrases as `is_stop` has them, for the rows that need one (the app asks Python). */
    private val upstream: (String) -> Boolean = { norm(it) in setOf("cancel", "stop", "nevermind") }

    // ---- the table ----------------------------------------------------------------------------

    @Test fun idle_theWordThenATaskGivesThatTask() {
        assertEquals(Heard.Task("open the clock"), route("freefall, open the clock", working = false))
        // Case, punctuation, a space inside the word, and a "hey" or "ok" before it do not count.
        assertEquals(Heard.Task("open the clock"), route("Hey, Free fall: open the clock", working = false))
        assertEquals(Heard.Task("open the clock."), route("OK FREEFALL open the clock.", working = false))
        // At the end of the sentence too.
        assertEquals(Heard.Task("open the clock"), route("open the clock, hey freefall", working = false))
    }

    @Test fun idle_theWordAloneTakesTheSentenceBeforeOrAsks() {
        assertEquals(Heard.Task("open the clock"), route("freefall", working = false, before = "open the clock"))
        assertEquals(Heard.Task("open the clock"), route("Hey freefall!", working = false, before = "open the clock"))
        assertEquals(Heard.Ask, route("freefall", working = false, before = null))
    }

    @Test fun working_theStopWordAloneStops() {
        assertEquals(Heard.Stop, route("stop", working = true))
        assertEquals(Heard.Stop, route("Stop!", working = true))
        assertEquals(Heard.Stop, route("freefall stop", working = true))
        assertEquals(Heard.Stop, route("stop, freefall", working = true))
        assertEquals(Heard.Stop, route("please stop", working = true))
        // Said several times it is still the stop word alone (upstream's own is_stop takes "stop, stop" too).
        assertEquals(Heard.Stop, route("stop stop", working = true))
        assertEquals(Heard.Stop, route("Stop! Stop! Stop!", working = true))
        assertEquals(Heard.Stop, route("freefall stop stop", working = true))
        // A longer word, or a sentence around it, is not the stop word.
        assertEquals(Heard.Other, route("stopping", working = true))
        assertEquals(Heard.Other, route("stop sign", working = true))
        assertEquals(Heard.Other, route("non stop", working = true))
    }

    @Test fun working_theWordAndAnUpstreamStopPhraseStops() {
        assertEquals(Heard.Stop, route("freefall, cancel", working = true, isStop = upstream))
        // Without the word, only the stop word itself stops.
        assertEquals(Heard.Other, route("cancel", working = true, isStop = upstream))
    }

    @Test fun working_theWordAndMoreSteers() {
        assertEquals(Heard.Steer("make it 6 instead"), route("freefall, make it 6 instead", working = true, isStop = upstream))
        // Only a stop phrase alone stops: this one steers.
        assertEquals(Heard.Steer("stop that and open the clock"), route("freefall, stop that and open the clock", working = true, isStop = upstream))
    }

    @Test fun either_anythingElseIsNothing() {
        for (working in listOf(false, true)) {
            assertEquals(Heard.Other, route("open the clock", working))
            // The word in the middle, or as part of a longer word, is not said to Freefall.
            assertEquals(Heard.Other, route("I said freefall open the clock now", working))
            assertEquals(Heard.Other, route("freefalling is fun", working))
            assertEquals(Heard.Other, route("we went free falling", working))
            assertEquals(Heard.Drop, route("   ", working))
        }
    }

    @Test fun either_holdToTalkNeedsNoWord() {
        assertEquals(Heard.Task("open the clock"), route("open the clock", working = false, held = true))
        assertEquals(Heard.Task("open the clock"), route("freefall open the clock", working = false, held = true))
        assertEquals(Heard.Stop, route("cancel", working = true, held = true, isStop = upstream))
        assertEquals(Heard.Stop, route("stop", working = true, held = true))
        assertEquals(Heard.Steer("make it 6 instead"), route("make it 6 instead", working = true, held = true, isStop = upstream))
    }

    /** The supervisor's readings of what the plan leaves open. */
    @Test fun theOpenChoices() {
        // Idle, a stop word or a stop phrase: nothing, no "stop" task.
        assertEquals(Heard.Drop, route("stop", working = false))
        assertEquals(Heard.Drop, route("freefall stop", working = false))
        assertEquals(Heard.Drop, route("freefall, cancel", working = false, isStop = upstream))
        // The same for a hold: a "stop" that comes just after the task ended is no task either.
        assertEquals(Heard.Drop, route("stop", working = false, held = true))
        assertEquals(Heard.Drop, route("stop stop", working = false, held = true))
        assertEquals(Heard.Drop, route("cancel", working = false, held = true, isStop = upstream))
        // Working, the word alone: nothing.
        assertEquals(Heard.Drop, route("freefall", working = true, before = "open the clock"))
    }

    /** While Freefall speaks, and just after, a sentence can only stop. */
    @Test fun overFreefallsOwnVoiceOnlyTheStopWordActs() {
        assertEquals(Heard.Stop, route("stop", working = true, guarded = true))
        assertEquals(Heard.Stop, route("freefall, cancel", working = true, guarded = true, isStop = upstream))
        assertEquals(Heard.Drop, route("freefall, make it 6 instead", working = true, guarded = true))
        assertEquals(Heard.Drop, route("freefall, open the clock", working = false, guarded = true))
        assertEquals(Heard.Drop, route("open the clock", working = false, guarded = true))
    }

    /** `is_stop` needs Python: it is never asked about speech that is not said to Freefall. */
    @Test fun upstreamsStopIsAskedOnlyAboutSpeechSaidToFreefall() {
        val asked = mutableListOf<String>()
        val spy: (String) -> Boolean = { asked += it; false }
        route("open the clock", working = true, isStop = spy)
        route("open the clock", working = false, isStop = spy)
        assertTrue(asked.isEmpty(), "$asked")
        route("freefall, open the clock", working = true, isStop = spy)
        assertEquals(listOf("open the clock"), asked)
    }

    @Test fun theUsersOwnWords() {
        val w = Words("Jarvis", "halt")
        assertEquals(Heard.Task("open the clock"), route("jarvis open the clock", working = false, words = w))
        assertEquals(Heard.Other, route("freefall open the clock", working = false, words = w))
        assertEquals(Heard.Stop, route("Halt.", working = true, words = w))
        assertEquals(Heard.Other, route("stop", working = true, words = w))
    }

    @Test fun wordsThatCannotBeUsedAreRefusedWithAReason() {
        assertEquals("A word cannot be empty.", Words.refusal(" ", "stop"))
        assertEquals("A word needs at least one letter.", Words.refusal("freefall", "123"))
        assertEquals("The two words must differ.", Words.refusal("Free fall", "freefall!"))
        assertNull(Words.refusal("freefall", "stop"))
        // A stop word that could never be heard as a stop (the filler words are skipped) is refused; a work word may be one.
        for (s in listOf("ok", "Okay!", "please", "hey", "please stop", "ok halt"))
            assertEquals("That stop word would never be heard: “hey”, “ok”, “okay” and “please” are skipped. Pick another.", Words.refusal("freefall", s), s)
        assertNull(Words.refusal("ok", "stop"))
        assertEquals(Heard.Task("open the clock"), route("ok open the clock", working = false, words = Words("ok", "stop")))
        for (s in listOf("Halt", "stop it", "no no")) { // a stop word that is accepted stops when said alone
            assertNull(Words.refusal("freefall", s), s)
            assertEquals(Heard.Stop, route(s, working = true, words = Words("freefall", s)), s)
        }
    }

    @Test fun addressedCutsTheWordOff() {
        assertEquals("", addressed("freefall", "free fall"))
        assertEquals("open the clock", addressed("Free fall, open the clock", "freefall"))
        assertEquals("open the clock", addressed("open the clock, hey free fall", "freefall"))
        assertNull(addressed("hey there", "freefall"))
        assertNull(addressed("", "freefall"))
    }

    // ---- the steer and the memory ------------------------------------------------------------

    @Test fun aSteerSTextIsTheFirstRequestThenEveryAdditionNewestLast() {
        assertEquals("open the clock", steered(listOf("open the clock")))
        assertEquals(
            "set a timer for 5 minutes\nThe user added while this was running:\nmake it 6 instead\nand name it tea",
            steered(listOf("set a timer for 5 minutes", "make it 6 instead", "and name it tea")),
        )
    }

    @Test fun theMemoryKeepsTheLastTenMessagesOldestFirst() {
        val m = Remembered()
        assertEquals("", m.text())
        for (i in 1..12) m.add("task $i")
        assertEquals((3..12).map { "task $it" }, m.all())
        assertEquals(Remembered.HEAD + (3..12).joinToString("\n") { "- task $it" }, m.text())
        m.clear()
        assertEquals("", m.text())
    }

    @Test fun theMemoryIsAtMost2000CharactersAndKeepsTheNewest() {
        val m = Remembered()
        for (i in 1..10) m.add("$i " + "x".repeat(400))
        val t = m.text()
        assertTrue(t.length <= Remembered.MAX_CHARS, "${t.length}")
        assertTrue(t.startsWith(Remembered.HEAD + "- 7 x"), t) // whole messages go, oldest first
        assertTrue(t.endsWith("- 10 " + "x".repeat(400)))
        assertTrue("- 1 x" !in t && "- 6 x" !in t && "- 7 x" in t, t)
        // One message longer than the limit: its newest end is kept.
        m.clear(); m.add("a".repeat(3000) + "END")
        assertEquals(Remembered.MAX_CHARS, m.text().length)
        assertTrue(m.text().endsWith("END"))
    }

    // ---- with a session ---------------------------------------------------------------------

    private val brain = FakeBrain()

    private suspend fun TestScope.started(mode: Mode = Mode.DryRun, target: String? = null) =
        Session(SessionConfig(brain.token, 1080, 2400, mode, target), brain, FakeCapture(), FakeAx(), FakeInput(), FakeHooks(), MemoryStore(), backgroundScope)
            .also { it.start(); it.captureOnce() }

    /** What the app's loop does with a heard sentence, as far as the socket sees it. */
    private suspend fun heard(s: Session, text: String, working: Boolean, memory: Remembered) = when (val h = route(text, working)) {
        is Heard.Task -> { s.sendText(h.text, spoken = true, memory = memory.text()); memory.add(h.text) }
        is Heard.Steer -> { s.stop(); s.sendText(steered(listOf("first", h.text)), spoken = true, memory = memory.text()); memory.add(h.text) }
        Heard.Stop -> s.stop()
        else -> {}
    }

    @Test fun rule12_speechNotSaidToFreefallSendsNothing() = runTest {
        val s = started()
        val before = brain.texts.toList()
        val m = Remembered()
        for (working in listOf(false, true)) for (t in listOf("open the clock", "freefalling", "I said freefall open it", "allow", "yes")) heard(s, t, working, m)
        advanceUntilIdle()
        assertEquals(before, brain.texts.toList())
        assertTrue(m.all().isEmpty())
    }

    @Test fun memorySetGoesBeforeTheTextAndHoldsTheEarlierMessages() = runTest {
        val s = started()
        val m = Remembered()
        heard(s, "freefall, open the clock", working = false, memory = m)
        heard(s, "freefall, set a timer", working = false, memory = m)
        advanceUntilIdle()
        val sent = brain.texts.map(::type).filter { it == "memory.set" || it == "input.text.append" }
        assertEquals(listOf("memory.set", "input.text.append", "memory.set", "input.text.append"), sent)
        val mem = brain.of("memory.set").map { it["text"]!!.jsonPrimitive.content }
        assertEquals("", mem[0]) // nothing before the first: the brain forgets what it had
        assertEquals(Remembered.HEAD + "- open the clock", mem[1])
        assertEquals(listOf("open the clock", "set a timer"), brain.of("input.text.append").map { it["text"]!!.jsonPrimitive.content })
    }

    @Test fun rule14_forgetReachesAnOpenSessionAtOnce() = runTest {
        val s = started()
        s.setMemory("")
        advanceUntilIdle()
        assertEquals("", brain.of("memory.set").single()["text"]!!.jsonPrimitive.content)
    }

    @Test fun memoryOverTheBrainsLimitIsCutNotRefused() = runTest {
        val s = started()
        s.sendText("go", memory = "y".repeat(2500) + "END")
        advanceUntilIdle()
        val t = brain.of("memory.set").single()["text"]!!.jsonPrimitive.content
        assertEquals(Remembered.MAX_CHARS, t.length)
        assertTrue(t.endsWith("END"))
    }

    /** A steer: the stop (its nack), then one new task with both texts, in the same session: the same mode and scope. */
    @Test fun aSteerSendsAStopThenOneTaskWithBothTexts() = runTest {
        val s = started(Mode.Background, target = "Clock")
        s.sendText("first")
        brain.push("label.updated", """{"label":"Working"}""")
        advanceUntilIdle()
        heard(s, "freefall, make it 6 instead", working = true, memory = Remembered())
        advanceUntilIdle()
        val order = brain.texts.map(::type).filter { it in setOf("computer.input.nack", "input.text.append") }
        assertEquals(listOf("input.text.append", "computer.input.nack", "input.text.append"), order)
        assertEquals(
            "first\nThe user added while this was running:\nmake it 6 instead",
            brain.of("input.text.append").last()["text"]!!.jsonPrimitive.content,
        )
        assertEquals(1, brain.of("session.create").size)
    }
}
