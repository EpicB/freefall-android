package freefall.core

import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class SessionTest {
    private val brain = FakeBrain()
    private val capture = FakeCapture()
    private val ax = FakeAx()
    private val input = FakeInput()
    private val hooks = FakeHooks()
    private val store = MemoryStore()

    private fun TestScope.session(mode: Mode = Mode.DryRun, target: String? = null, drive: Boolean = false) =
        Session(SessionConfig(brain.token, 1080, 2400, mode, target, drive), brain, capture, ax, input, hooks, store, backgroundScope)

    private suspend fun TestScope.started(mode: Mode = Mode.DryRun, target: String? = null): Session =
        session(mode, target).also { it.start(); it.captureOnce() }

    private fun err(id: String) = brain.results().single { it["cmd_id"]!!.jsonPrimitive.content == id }["error"]?.jsonPrimitive?.content

    @Test
    fun rule1_dryRunIsTheDefaultAndPostsNothing() = runTest {
        assertEquals(Mode.DryRun, SessionConfig("x", 1, 1).mode)
        started()
        val create = brain.of("session.create").single()
        assertEquals("dry-run", create["mode"]!!.jsonPrimitive.content)
        assertEquals("dry-run", create["input_backend"]!!.jsonPrimitive.content)
        brain.commands("click 100 200", "type \"hi\"", "press back", "open \"Settings\"")
        advanceUntilIdle()
        val r = brain.results()
        assertEquals(4, r.size)
        assertTrue(r.all { it["ok"]!!.jsonPrimitive.boolean }, "$r")
        assertEquals("tap 100 200", r[0]["observed"]!!.jsonObject["planned"]!!.jsonArray[0].jsonPrimitive.content)
        assertTrue(input.performed.isEmpty())
        assertTrue(hooks.inks.any { it is Ink.Planned })
    }

    @Test
    fun scrollAmountsAreScaledToScreenPixels() = runTest {
        capture.frame = Frame(byteArrayOf(1), 540, 1200, listOf(0.0, 0.0, 1080.0, 2400.0))
        val s = session(Mode.Drive, drive = true)
        s.start(); s.captureOnce()
        brain.commands("scroll 100 200 -30 250")
        advanceUntilIdle()
        assertEquals(Gesture.Scroll(201.0, 401.0, -60, 500), input.performed.single().first)
    }

    @Test
    fun rule2_guideNeverActsButShows() = runTest {
        started(Mode.Guide)
        assertEquals("dry-run", brain.of("session.create").single()["input_backend"]!!.jsonPrimitive.content)
        brain.commands("click 10 10", "point 10 20 \"here\"", "circle 50 50 10", "clear")
        advanceUntilIdle()
        assertTrue(err("c0")!!.startsWith("bad_command: guide"))
        assertEquals<String?>(null, err("c1"))
        assertEquals(Ink.Point(10.5, 20.5, "here"), hooks.inks.first())
        assertTrue(Ink.Clear in hooks.inks)
        assertTrue(input.performed.isEmpty())
    }

    @Test
    fun rule3_nothingIsCapturedBeforeConsent() = runTest {
        val s = session()
        assertFalse(s.captureOnce())
        hooks.consentAnswer = { _, _ -> false }
        assertFailsWith<SessionRefused> { s.start() }
        assertFalse(s.captureOnce())
        assertEquals(0, capture.grabs)
        assertTrue(brain.binaries.isEmpty())
        assertTrue(brain.of("media.frame.meta").isEmpty())
        assertTrue(brain.closedWith != null)
    }

    @Test
    fun rule3_aThrowingConsentQuestionIsNo() = runTest {
        hooks.consentAnswer = { _, _ -> error("cannot show") }
        assertFailsWith<SessionRefused> { session().start() }
        assertEquals(0, capture.grabs)
    }

    @Test
    fun rule3_consentNamesEveryServiceTheBrainReports() = runTest {
        started()
        // FakeBrain reports planner anthropic, safety check fake (offline), speech-to-text openai.
        assertEquals(listOf(listOf("Anthropic", "OpenAI")), hooks.asked)
        assertEquals(setOf("Anthropic", "OpenAI"), store.names)
        val again = FakeBrain()
        Session(SessionConfig(again.token, 1080, 2400), again, capture, ax, input, hooks, store, backgroundScope).start()
        assertEquals(1, hooks.asked.size, "known names are not asked again")
        val other = FakeBrain(provider = "openrouter:google/gemini-2.5-flash")
        Session(SessionConfig(other.token, 1080, 2400), other, capture, ax, input, hooks, store, backgroundScope).start()
        assertEquals(listOf("OpenRouter (Google model)", "OpenAI"), hooks.asked.last(), "a new name asks again")
    }

    /** Phase 7: the question as the app shows it, open for a while; only the new name is marked; a no forgets nothing and adds nothing. */
    @Test
    fun rule3_noFrameWhileAskedAndANewNameIsMarkedNew() = runTest {
        val answer = CompletableDeferred<Boolean>()
        val news = mutableListOf<List<String>>()
        hooks.consentAnswer = { _, new -> news += new; answer.await() }
        val s = session()
        val starting = backgroundScope.launch { s.start() }
        runCurrent()
        assertEquals(1, hooks.asked.size, "asked")
        assertFalse(s.captureOnce(), "no frame while the question is open")
        assertEquals(0, capture.grabs)
        answer.complete(true)
        starting.join()
        assertTrue(s.captureOnce())
        assertEquals(1, capture.grabs)
        assertEquals(listOf("Anthropic", "OpenAI"), news.single())

        hooks.consentAnswer = { _, new -> news += new; false }
        val other = FakeBrain(provider = "openrouter:google/gemini-2.5-flash")
        val s2 = Session(SessionConfig(other.token, 1080, 2400), other, capture, ax, input, hooks, store, backgroundScope)
        assertFailsWith<SessionRefused> { s2.start() }
        assertEquals(listOf("OpenRouter (Google model)", "OpenAI"), hooks.asked.last())
        assertEquals(listOf("OpenRouter (Google model)"), news.last(), "only the new name is marked new")
        assertEquals(setOf("Anthropic", "OpenAI"), store.names, "a no changes nothing")
        assertFalse(s2.captureOnce())
        assertEquals(1, capture.grabs)
    }

    /** The names disclosure.rs gives, on the cases of its own tests. */
    @Test
    fun rule3_recipientNamesFollowTheReference() {
        fun made(provider: String?, decider: String?, stt: String?, voiceLocal: Boolean? = null) =
            recipients(SessionCreated("s", "freefall/0.2", provider, decider, stt, voiceLocal))
        assertEquals(listOf("Anthropic", "OpenAI"), made("anthropic:claude-x", "openai:gpt-x", "openai:gpt-4o-mini-transcribe", false))
        assertEquals(emptyList(), made("ollama:qwen3", "local", "off"))
        assertEquals(listOf("Anthropic"), made("anthropic:claude-x", "local", "openai:whisper-1", voiceLocal = true))
        assertEquals(listOf("Anthropic", "an unknown service"), made("anthropic:claude-x", "local", null), "a brain that names no speech-to-text")
        assertEquals(listOf("an unknown service"), made(null, null, "off"))
        mapOf(
            "structured:openrouter:google/gemini-2.5-flash" to "OpenRouter (Google model)",
            "jev:openrouter:typesafe/jev-1.14" to "OpenRouter",
            "jev" to "TypeSafe",
            "groq:whisper-large-v3" to "Groq",
            "someco:model" to "someco",
            "whisper-local" to null, "parakeet:v3" to null, "canary:180m-flash" to null, "whisper:small" to null, "off" to null, "fake:demo" to null,
        ).forEach { (spec, name) -> assertEquals(name, recipient(spec), spec) }
        // A server the user runs is named unless its address is this phone. A name is never looked up.
        fun at(url: String): (String) -> String? = { url }
        assertEquals(null, recipient("nemotron"))
        assertEquals(null, recipient("ollama:qwen3", at("http://127.0.0.1:11434")))
        assertEquals(null, recipient("ollama:qwen3", at("http://LocalHost:11434/v1")))
        assertEquals(null, recipient("vllm:x", at("http://[::1]:8000/v1")))
        assertEquals("the Nemotron server at gpu-box.lan", recipient("nemotron", at("http://gpu-box.lan:8000/v1")))
        assertEquals("the Ollama server at abc.de", recipient("ollama:x", at("http://abc.de:11434")))
        assertEquals("the Ollama server at 127.0.0.1.example.com", recipient("ollama:x", at("http://127.0.0.1.example.com")))
        assertEquals("the Ollama server at 127.1", recipient("ollama:x", at("http://127.1:11434")), "not a literal address as the reference reads them")
        assertEquals("the Ollama server at evil.example", recipient("ollama:x", at("http://127.0.0.1@evil.example/")))
        assertEquals("the OpenAI-compatible server set in the brain's config", recipient("openai-compatible:x"))
    }

    @Test
    fun rule6_noAnswerInTimeIsNo() = runTest {
        hooks.confirmAnswer = { _, _ -> awaitCancellation() }
        started(Mode.Background, "Fixture")
        brain.push("confirm.request", """{"confirm_id":"k1","summary":"Send?","countdown_s":30}""")
        runCurrent()
        advanceTimeBy(CONFIRM_MAX_WAIT_MS - 1)
        assertTrue(brain.of("confirm.reply").isEmpty())
        advanceTimeBy(2)
        assertFalse(brain.of("confirm.reply").single()["approved"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun rule6_aQuestionThatCannotBeShownIsNo() = runTest {
        hooks.confirmAnswer = { _, _ -> error("no window") }
        started(Mode.Background, "Fixture")
        brain.push("confirm.request", """{"confirm_id":"k1","summary":"Send?","countdown_s":5}""")
        advanceUntilIdle()
        assertFalse(brain.of("confirm.reply").single()["approved"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun rule6_noGestureRunsWhileAConfirmationIsUp() = runTest {
        val answer = CompletableDeferred<Boolean>()
        hooks.confirmAnswer = { _, _ -> answer.await() }
        val s = started(Mode.Background, "Fixture")
        brain.push("confirm.request", """{"confirm_id":"k1","summary":"Send?","countdown_s":8}""")
        brain.commands("click 10 10")
        runCurrent()
        assertTrue(input.performed.isEmpty())
        answer.complete(true)
        runCurrent()
        s.captureOnce()
        advanceUntilIdle()
        assertTrue(brain.of("confirm.reply").single()["approved"]!!.jsonPrimitive.boolean)
        assertEquals(1, input.performed.size)
    }

    @Test
    fun rule6_stopAnswersAnOpenQuestionWithNo() = runTest {
        var shownFor = 0.0
        var takenDown = false
        hooks.confirmAnswer = { _, seconds -> shownFor = seconds; try { awaitCancellation() } finally { takenDown = true } }
        val s = started(Mode.Background, "Fixture")
        brain.push("confirm.request", """{"confirm_id":"k1","summary":"Send?","countdown_s":30}""")
        brain.commands("click 10 10")
        runCurrent()
        assertEquals(10.0, shownFor, "the pill is told how long the user really has")
        s.stop()
        assertTrue(takenDown, "Stop takes the pill down")
        assertEquals(0L, testScheduler.currentTime, "the no does not wait for the countdown")
        assertFalse(brain.of("confirm.reply").single()["approved"]!!.jsonPrimitive.boolean)
        assertTrue(input.performed.isEmpty())
        // The next request gets its questions as before.
        hooks.confirmAnswer = { _, _ -> true }
        s.sendText("again")
        brain.push("confirm.request", """{"confirm_id":"k2","summary":"Send?","countdown_s":5}""")
        runCurrent()
        s.captureOnce()
        advanceUntilIdle()
        assertEquals(listOf(false, true), brain.of("confirm.reply").map { it["approved"]!!.jsonPrimitive.boolean })
    }

    /** The question's window is a hole in the pictures taken while it is up: the brain gets one without it before the yes. */
    @Test
    fun aYesGoesOutBehindAPictureFromAfterTheQuestion() = runTest {
        val answer = CompletableDeferred<Boolean>()
        hooks.confirmAnswer = { _, _ -> answer.await() }
        val s = started(Mode.Background, "Fixture")
        fun ask(id: String) { brain.push("confirm.request", """{"confirm_id":"$id","summary":"Send?","countdown_s":5}"""); runCurrent() }
        fun replies() = brain.of("confirm.reply").map { it["approved"]!!.jsonPrimitive.boolean }
        ask("k1")
        capture.during = { answer.complete(true); runCurrent() } // a look that began while the question was up
        s.captureOnce()
        runCurrent()
        assertEquals(emptyList(), replies(), "that picture can still have the hole")
        capture.during = {}
        s.captureOnce()
        runCurrent()
        assertEquals(listOf(true), replies())
        assertEquals(0L, testScheduler.currentTime)
        // No picture comes: the yes goes out all the same, and the brain judges by what it has.
        ask("k2")
        advanceTimeBy(AFTER_QUESTION_MS - 1)
        assertEquals(1, replies().size)
        advanceTimeBy(2)
        assertEquals(listOf(true, true), replies())
        // Stop in between is a no.
        ask("k3")
        s.stop()
        assertEquals(listOf(true, true, false), replies())
    }

    @Test
    fun rule7_stopInterruptsAWaitAndRefusesWhatFollows() = runTest {
        val s = started(Mode.Background, "Fixture")
        brain.commands("wait 5000", "click 1 1")
        runCurrent()
        advanceTimeBy(1000)
        s.stop()
        assertTrue(testScheduler.currentTime < 5000)
        val nack = brain.of("computer.input.nack").single()
        assertEquals("escape", nack["scope"]!!.jsonPrimitive.content)
        assertEquals(listOf("c0", "c1"), nack["cmd_ids"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("bad_command: interrupted by the user", err("c1"))
        brain.push("computer.commands", """{"cmds":[{"cmd_id":"late","line":"click 1 1","seq":1}]}""")
        advanceUntilIdle()
        assertEquals("bad_command: stopped by the user", err("late"))
        assertFalse(s.captureOnce(), "no frames after Stop")
        assertTrue(input.performed.isEmpty())
    }

    @Test
    fun rule7_aFrameBeingReadWhenStopComesIsNotSent() = runTest {
        val s = started(Mode.Background, "Fixture")
        capture.during = { s.stop() }
        assertFalse(s.captureOnce())
        assertEquals(2, capture.grabs)
        assertEquals(1, brain.binaries.size, "only the frame from before Stop")
    }

    /** The brain counts a frame as showing an input when its `captured` is not before the result's `at`. */
    @Test
    fun captureAndResultTimesAreInTheOrderTheBrainNeeds() = runTest {
        val s = started(Mode.Background, "Fixture")
        input.during = { s.captureOnce() } // a frame taken while the gesture is still on its way
        brain.commands("click 5 5")
        advanceUntilIdle()
        val frameTs = brain.binaries.map { ByteBuffer.wrap(it).getDouble(1) }
        val captured = brain.of("media.frame.meta").map { it["captured"]!!.jsonPrimitive.double }
        assertEquals(2, captured.size)
        // The brain drops a `captured` that is later than the frame's own ts.
        assertTrue(captured.zip(frameTs).all { (c, ts) -> c <= ts }, "$captured $frameTs")
        // The frame taken during the gesture must not count as showing it.
        assertTrue(captured[1] < brain.results().single()["at"]!!.jsonPrimitive.double)
    }

    @Test
    fun pausedLabelDropsTheRunningCommandSilently() = runTest {
        started(Mode.Background, "Fixture")
        brain.commands("wait 5000", "click 1 1")
        runCurrent()
        brain.push("computer.label.updated", """{"label":"Paused"}""")
        runCurrent()
        assertTrue(testScheduler.currentTime < 5000)
        advanceUntilIdle()
        assertTrue(brain.results().isEmpty())
        assertTrue(brain.of("computer.input.nack").isEmpty())
        assertTrue(input.performed.isEmpty())
    }

    @Test
    fun aClosedSocketEndsARunningCommand() = runTest {
        started(Mode.Background, "Fixture")
        brain.commands("wait 5000", "click 1 1")
        runCurrent()
        brain.ch.close()
        runCurrent()
        assertTrue(testScheduler.currentTime < 5000)
        assertTrue(hooks.log.any { it.startsWith("closed") })
        advanceUntilIdle()
        assertTrue(input.performed.isEmpty())
    }

    @Test
    fun theUserTouchingTheScreenDropsTheQueue() = runTest {
        input.interrupt = true
        started(Mode.Background, "Fixture")
        brain.commands("click 1 1", "click 2 2")
        advanceUntilIdle()
        val nack = brain.of("computer.input.nack").single()
        assertEquals("user-input", nack["scope"]!!.jsonPrimitive.content)
        assertEquals(2, nack["cmd_ids"]!!.jsonArray.size)
    }

    @Test
    fun rule8_aBrainWithoutTheProofGetsNothing() = runTest {
        brain.wrongProof = true
        val s = session()
        assertFailsWith<SessionRefused> { s.start() }
        s.stop() // not even a Stop is reported to it
        assertEquals(listOf("session.create"), brain.texts.map(::type))
        assertTrue(hooks.asked.isEmpty())
        assertEquals(0, capture.grabs)
        assertTrue(brain.closedWith != null)
    }

    @Test
    fun rule8_theSocketIsLoopbackOnly() {
        val t = LoopbackTransport(9)
        assertEquals("ws://127.0.0.1:9/v1/session", t.url)
        t.close()
    }

    @Test
    fun theTargetsTableIsPrivateAndReCheckedBeforeAnAction() = runTest {
        val field = AxNode("field", title = "Message", rect = listOf(100, 300, 400, 80))
        val send = AxNode("button", title = "Send", rect = listOf(100, 500, 200, 80))
        ax.nodes = listOf(
            AxNode("document", rect = listOf(0, 0, 1080, 2400), children = listOf(field, send, AxNode("field", title = "Password", secure = true, rect = listOf(100, 700, 400, 80)))),
            AxNode("button", title = "Other app", ofTarget = false, rect = listOf(0, 0, 50, 50)),
        )
        started(Mode.Background, "Fixture")
        val table = brain.of("ax.elements").single()
        assertEquals(listOf("Message", "Send"), table["elements"]!!.jsonArray.drop(1).map { it.jsonObject["title"]!!.jsonPrimitive.content })
        assertTrue("Password" !in table.toString() && "Other app" !in table.toString())
        brain.push("computer.commands", """{"cmds":[{"cmd_id":"a","line":"type #2 \"Jev\"","seq":1,"element":{"table":"t1","n":2}}]}""")
        advanceUntilIdle()
        assertEquals<String?>(null, err("a"))
        assertEquals(listOf<Pair<AxAction, String?>>(AxAction.Insert to "Jev"), ax.acts.toList())
        // The third place still holds a button, but not the one the model saw: it moved, then another took its place.
        fun screen(third: AxNode) = listOf(AxNode("document", rect = listOf(0, 0, 1080, 2400), children = listOf(field, third)))
        ax.nodes = screen(send.copy(rect = listOf(100, 900, 200, 80)))
        brain.push("computer.commands", """{"cmds":[{"cmd_id":"b","line":"press #3","seq":1,"element":{"table":"t1","n":3}}]}""")
        advanceUntilIdle()
        assertEquals("stale_target", err("b"))
        ax.nodes = screen(send.copy(title = "Delete"))
        brain.push("computer.commands", """{"cmds":[{"cmd_id":"c","line":"press #3","seq":1,"element":{"table":"t1","n":3}}]}""")
        advanceUntilIdle()
        assertEquals("stale_target", err("c"))
        // The screen cannot be read again: the same answer, which makes the brain look again, not end the task.
        ax.nodes = screen(send)
        ax.gone = true
        brain.push("computer.commands", """{"cmds":[{"cmd_id":"d","line":"press #3","seq":1,"element":{"table":"t1","n":3}}]}""")
        advanceUntilIdle()
        assertEquals("stale_target", err("d"))
        assertEquals(1, ax.acts.size, "nothing was pressed")
    }

    /** Settings lists its rows as clickable views without a name: a real model took "Modes" for "Display & touch" below it. */
    @Test
    fun aRowIsCalledByTheWordsInIt() = runTest {
        fun text(s: String) = AxNode("text", title = s, rect = listOf(200, 10, 300, 40))
        fun row(y: Int, vararg inside: AxNode, h: Int = 200) =
            AxNode("button", rect = listOf(0, y, 1080, h), children = listOf(AxNode("", rect = listOf(0, y, 1080, h), children = inside.toList())))
        fun titles() = brain.of("ax.elements").last()["elements"]!!.jsonArray.map { it.jsonObject }
            .filter { it["role"]!!.jsonPrimitive.content !in setOf("text", "image") }.map { it["title"]?.jsonPrimitive?.content }
        val timer = row(600, text("Tea"), text("4:59"))
        ax.nodes = listOf(
            row(200, text("Modes"), text("Do Not\n  Disturb"), text("Modes"), AxNode("image", label = "New", rect = listOf(900, 210, 40, 40))),
            row(400, text("Wi-Fi"), AxNode("button", title = "Share", rect = listOf(900, 450, 60, 60)), AxNode("field", title = "Password", secure = true, rect = listOf(0, 450, 9, 9))),
            timer,
            row(800, text("inside")).copy(label = "Its own name"),
            row(900, text("a page that can be tapped"), h = 1300),
            AxNode("field", rect = listOf(0, 1000, 1080, 100), children = listOf(text("typed"))),
        )
        val s = started(Mode.Background, "Fixture")
        assertEquals(listOf("Modes, Do Not Disturb, New", "Wi-Fi", "Share", "Tea, 4:59", null, null, null), titles())

        suspend fun press(id: String, vararg now: AxNode): String? {
            ax.nodes = now.toList()
            brain.push("computer.commands", """{"cmds":[{"cmd_id":"$id","line":"press #1","seq":1,"element":{"table":"t2","n":1}}]}""")
            advanceUntilIdle()
            return err(id)
        }
        ax.nodes = listOf(timer)
        s.captureOnce()
        assertEquals<String?>(null, press("a", timer))
        assertEquals("stale_target", press("b", row(600, text("Eggs"), text("4:59"))), "another row is there now")
        // Also when only a digit differs: "5:00 AM" may have been allowed, and "6:00 AM" be there now.
        assertEquals("stale_target", press("c", row(600, text("Tea"), text("4:57"))))
        assertEquals(1, ax.acts.size)
    }

    /** A screen with a running clock sends a new picture and a new table at each look, also while a question waits for its answer. */
    @Test
    fun aStepStaysGoodWhileTheScreenTicks() = runTest {
        fun screen(i: Int) = listOf(AxNode("button", title = "Send", rect = listOf(100, 500, 200, 80)), AxNode("text", title = "0:$i", rect = listOf(100, 100, 200, 80)))
        ax.nodes = screen(0)
        val s = started(Mode.Background, "Fixture")
        repeat(50) { ax.nodes = screen(it + 1); s.captureOnce() } // 20 s at the shortest gap between two looks
        brain.push("computer.commands", """{"cmds":[{"cmd_id":"a","line":"press #1","seq":1,"element":{"table":"t1","n":1}},{"cmd_id":"b","line":"click 110 510","seq":1}]}""")
        advanceUntilIdle()
        assertEquals<String?>(null, err("a"))
        assertEquals<String?>(null, err("b"))
    }

    @Test
    fun anUnchangedTableIsSentAsUnchanged() = runTest {
        ax.nodes = listOf(AxNode("button", title = "Send", rect = listOf(100, 500, 200, 80)))
        val s = started(Mode.Background, "Fixture")
        s.captureOnce()
        val tables = brain.of("ax.elements")
        assertEquals(2, tables.size)
        assertTrue(tables[1]["unchanged"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun anElementQueryGetsOnlyTheTargetsElementsAndNothingAfterStop() = runTest {
        ax.nodes = listOf(
            AxNode("button", title = "Send", rect = listOf(100, 500, 200, 80)),
            AxNode("button", title = "Other app", ofTarget = false, rect = listOf(0, 0, 50, 50)),
        )
        val s = started(Mode.Background, "Fixture")
        brain.push("ax.query", """{"query_id":"q1"}""")
        advanceUntilIdle()
        val first = brain.of("ax.result").single()
        assertEquals(listOf("Send"), first["elements"]!!.jsonArray.map { it.jsonObject["title"]!!.jsonPrimitive.content })
        assertEquals("Fixture", first["app"]!!.jsonPrimitive.content)
        assertEquals(listOf(1080, 2400), first["frame"]!!.jsonArray.map { it.jsonPrimitive.int })
        s.stop()
        brain.push("ax.query", """{"query_id":"q2"}""")
        advanceUntilIdle()
        val second = brain.of("ax.result").last()
        assertEquals("q2", second["query_id"]!!.jsonPrimitive.content)
        assertTrue(second["elements"]!!.jsonArray.isEmpty() && "frame" !in second, "$second")
    }

    @Test
    fun noTreeNoFrame() = runTest {
        val broken = object : Accessibility {
            override suspend fun tree(): List<AxNode> = error("tree gone")
            override suspend fun act(node: AxNode, action: AxAction, text: String?) = ""
        }
        val s = Session(SessionConfig(brain.token, 1080, 2400, Mode.Background, "Fixture"), brain, capture, broken, input, hooks, store, backgroundScope)
        s.start()
        assertFalse(s.captureOnce())
        assertTrue(brain.binaries.isEmpty())
    }

    /** Without a list of controls the model worked from the picture alone, and tapped beside a dial and its OK. */
    @Test
    fun theWholePhoneGetsATableTooAndItsControlsAreActedOn() = runTest {
        ax.nodes = listOf(AxNode("button", title = "OK", rect = listOf(700, 1700, 200, 100)))
        val s = session(Mode.Drive, drive = true)
        s.start(); s.captureOnce()
        assertTrue("ax.elements" in brain.of("session.create").single()["capabilities"].toString())
        assertEquals("OK", brain.of("ax.elements").single()["elements"]!!.jsonArray.single().jsonObject["title"]!!.jsonPrimitive.content)
        brain.push("computer.commands", """{"cmds":[{"cmd_id":"a","line":"press #1","seq":1,"element":{"table":"t1","n":1}}]}""")
        advanceUntilIdle()
        assertEquals<String?>(null, err("a"))
        assertEquals(listOf<Pair<AxAction, String?>>(AxAction.Press to null), ax.acts.toList())
        // No tree: the picture goes alone, and an element line says that its screen is gone.
        ax.gone = true
        assertTrue(s.captureOnce())
        assertEquals(2 to 1, brain.binaries.size to brain.of("ax.elements").size)
        brain.push("computer.commands", """{"cmds":[{"cmd_id":"b","line":"press #1","seq":2,"element":{"table":"t1","n":1}}]}""")
        advanceUntilIdle()
        assertEquals("stale_target", err("b"))
        assertEquals(1, ax.acts.size, "nothing was pressed")
    }

    /** A step picked from the list of controls was planned without a mark on the screen. */
    @Test
    fun dryRunMarksAStepPickedFromTheTable() = runTest {
        capture.frame = Frame(byteArrayOf(1), 540, 1200, listOf(0.0, 0.0, 1080.0, 2400.0))
        ax.nodes = listOf(AxNode("button", title = "OK", rect = listOf(700, 1700, 200, 100)))
        started(target = "Fixture")
        brain.push("computer.commands", """{"cmds":[{"cmd_id":"a","line":"press #1","seq":1,"element":{"table":"t1","n":1}}]}""")
        advanceUntilIdle()
        assertEquals<String?>(null, err("a"))
        val tap = hooks.inks.filterIsInstance<Ink.Planned>().single().gesture as Gesture.Tap
        assertTrue(tap.x in 795.0..805.0 && tap.y in 1745.0..1755.0, "$tap is not the middle of the button")
        assertTrue(ax.acts.isEmpty())
    }

    @Test
    fun openStaysOnTheTargetAndTakesOnlyWebLinks() = runTest {
        started(Mode.Background, "Fixture")
        brain.commands("open \"Chrome\"", "open \"https://example.com\"", "open \"mailto:a@b.c\"", "open \"Fixture\"", "press home", "middle")
        advanceUntilIdle()
        assertEquals("off_target_app", err("c0"))
        assertEquals("off_target_app", err("c1"))
        assertTrue(err("c2")!!.startsWith("bad_command"))
        assertEquals<String?>(null, err("c3"))
        assertEquals<String?>(null, err("c4"))
        assertTrue(err("c5")!!.startsWith("bad_command"))
        assertEquals(listOf(Gesture.Open("Fixture"), Gesture.PressKey(Key.Home)), input.performed.map { it.first })
    }

    @Test
    fun pointerLinesNeedAKnownFrameAndStayInside() = runTest {
        started(Mode.Background, "Fixture")
        brain.commands("click 2000 10", "click 5 5", "drag 1 1 5 5")
        brain.push("computer.commands", """{"cmds":[{"cmd_id":"x","line":"click 1 1","seq":99}]}""")
        advanceUntilIdle()
        assertEquals("bad_command: point outside the frame", err("c0"))
        assertEquals<String?>(null, err("c1"))
        assertEquals("bad_command: drag needs Drive mode", err("c2"))
        assertEquals("no_frame_mapping", err("x"))
    }

    @Test
    fun driveNeedsConsentAndModesMustMatch() {
        assertFailsWith<DeviceError> { checkMode(Mode.Drive, null, driveConsent = false, bound = false) }
        checkMode(Mode.Drive, null, driveConsent = true, bound = false)
        assertFailsWith<DeviceError> { checkMode(Mode.Background, null, false, bound = false) }
        assertFailsWith<DeviceError> { checkMode(Mode.Background, Mode.Drive, false, bound = true) }
    }

    @Test
    fun hooksGetSayTaskErrorAndInk() = runTest {
        started()
        brain.push("say", """{"text":"hello"}""")
        brain.push("task.updated", """{"task_id":3,"state":"done","title":"t"}""")
        brain.push("error", """{"code":"x","message":"y"}""")
        brain.push("ink.draw", """{"shape":"rect","params":{"x":1,"y":2,"w":3,"h":4}}""")
        brain.push("some.future.type", """{"a":1}""")
        advanceUntilIdle()
        assertTrue("say hello" in hooks.log && "error x y" in hooks.log)
        assertEquals("3", hooks.tasks.single().taskId)
        assertTrue(hooks.inks.any { it is Ink.Draw })
    }

    @Test
    fun spokenTextIsMarked() = runTest {
        val s = started()
        s.sendText("open mail", spoken = true)
        s.sendText("typed")
        val sent = brain.of("input.text.append")
        assertTrue(sent[0]["spoken"]!!.jsonPrimitive.boolean)
        assertEquals(null, sent[1]["spoken"])
    }

    // ---- Phase 11: a finger held down from one line to the next ----------------------------

    private fun line(id: String, l: String) =
        brain.push("computer.commands", """{"cmds":[{"cmd_id":"$id","line":${kotlinx.serialization.json.JsonPrimitive(l)},"seq":1}]}""")

    private suspend fun TestScope.held(heldMaxMs: Long = 60_000): Session =
        Session(SessionConfig(brain.token, 1080, 2400, Mode.Drive, null, true, heldMaxMs = heldMaxMs), brain, capture, ax, input, hooks, store, backgroundScope)
            .also { it.start(); it.captureOnce(); line("m", "move 10 20"); line("h", "hold mouse"); runCurrent() }

    @Test
    fun holdGoesDownAtTheRememberedPointAndOnlyTheMouseIsHeld() = runTest {
        val s = Session(SessionConfig(brain.token, 1080, 2400, Mode.Drive, null, true), brain, capture, ax, input, hooks, store, backgroundScope)
        s.start(); s.captureOnce()
        line("a", "hold mouse")
        line("b", "hold mouse right")
        line("c", "hold shift")
        line("d", "release shift")
        line("e", "release mouse")
        line("f", "move 10 20")
        advanceUntilIdle()
        assertEquals("bad_command: hold mouse needs a move or a tap first", err("a"))
        assertTrue(err("b")!!.startsWith("bad_command:") && err("c")!!.startsWith("bad_command:") && err("d")!!.startsWith("bad_command:"))
        assertEquals<String?>(null, err("e"), "release with no finger down is a noop")
        assertEquals<String?>(null, err("f"))
        assertTrue(input.performed.isEmpty(), "a move with no finger down touches nothing")
        line("g", "hold mouse")
        runCurrent() // not until idle: the watchdog would let the finger go
        assertEquals(Gesture.Hold(10.5, 20.5), input.performed.single().first)
        // A tap's point is remembered too.
        line("h", "release mouse"); line("i", "click 30 40"); line("j", "hold mouse")
        runCurrent()
        assertEquals(listOf(Gesture.Release, Gesture.Tap(30.5, 40.5), Gesture.Hold(30.5, 40.5)), input.performed.drop(1).map { it.first })
    }

    @Test
    fun aFingerDownRefusesEveryOtherActingLine() = runTest {
        held()
        for ((id, l) in listOf("1" to "click 5 5", "2" to "hold mouse", "3" to "press back", "4" to "type \"x\"", "5" to "open \"Settings\"", "6" to "drag 1 1 9 9", "7" to "scroll 5 5 0 100")) line(id, l)
        line("w", "wait 600"); line("p", "point 5 5"); line("m2", "move 50 60"); line("r", "release mouse")
        runCurrent(); advanceTimeBy(700); runCurrent() // the wait: a background session's delay is not run by advanceUntilIdle
        for (id in "1234567".map(Char::toString)) assertEquals("bad_command: a finger is down, release mouse first", err(id), id)
        for (id in listOf("w", "p", "m2", "r")) assertEquals<String?>(null, err(id), id)
        assertEquals(listOf(Gesture.Hold(10.5, 20.5), Gesture.Move(50.5, 60.5), Gesture.Release), input.performed.map { it.first })
    }

    @Test
    fun holdIsRefusedInBackgroundAndGuideAndOnlyPlannedInDryRun() = runTest {
        for (mode in listOf(Mode.Background, Mode.Guide, Mode.DryRun)) {
            val b = FakeBrain()
            val s = Session(SessionConfig(b.token, 1080, 2400, mode, "Fixture"), b, capture, ax, input, hooks, store, backgroundScope)
            s.start(); s.captureOnce()
            b.commands("move 10 20", "hold mouse", "release mouse")
            advanceUntilIdle()
            val r = b.results()
            assertEquals<String?>(null, r[0]["error"]?.jsonPrimitive?.content, "$mode move")
            when (mode) {
                Mode.Background -> assertEquals("bad_command: hold and release need Drive mode", r[1]["error"]!!.jsonPrimitive.content)
                Mode.Guide -> assertTrue(r[1]["error"]!!.jsonPrimitive.content.startsWith("bad_command: guide"))
                else -> assertEquals("hold 10 20", r[1]["observed"]!!.jsonObject["planned"]!!.jsonArray[0].jsonPrimitive.content)
            }
        }
        assertTrue(input.performed.isEmpty())
    }

    @Test
    fun rule7_stopLetsAHeldFingerGoAndTellsTheBrain() = runTest {
        val s = held()
        s.stop()
        assertEquals(1, input.letGos)
        val nack = brain.of("computer.input.nack").single()
        assertEquals("escape", nack["scope"]!!.jsonPrimitive.content)
        assertEquals(listOf("mouse_left"), nack["released"]!!.jsonArray.map { it.jsonPrimitive.content })
        // The brain's own let-go after Stop is refused: the finger is already up.
        line("back", "move 10 20"); line("rel", "release mouse")
        advanceUntilIdle()
        assertEquals("bad_command: stopped by the user", err("rel"))
        assertEquals(1, input.performed.size)
    }

    @Test
    fun rule7_closingLetsAHeldFingerGo() = runTest {
        held().close()
        assertEquals(1, input.letGos)
        assertTrue(input.held.isEmpty())
    }

    @Test
    fun rule7_theBrainClosingLetsAHeldFingerGo() = runTest {
        held()
        brain.ch.trySend(Incoming.Closed(1000, "bye"))
        advanceUntilIdle()
        assertEquals(1, input.letGos)
        assertTrue(input.held.isEmpty())
    }

    @Test
    fun rule7_aFingerHeldWithNoLineIsLetGoAfterHeldMax() = runTest {
        held(heldMaxMs = 10_000)
        advanceTimeBy(9_000)
        line("m2", "move 50 60") // a line starts the wait again
        runCurrent()
        advanceTimeBy(9_999)
        assertEquals(0, input.letGos)
        advanceTimeBy(2)
        assertEquals(1, input.letGos)
        val nack = brain.of("computer.input.nack").single()
        assertEquals("user-input", nack["scope"]!!.jsonPrimitive.content)
        assertEquals(listOf("mouse_left"), nack["released"]!!.jsonArray.map { it.jsonPrimitive.content })
        // Nothing more: the watchdog does not come again with no finger down.
        advanceTimeBy(60_000)
        assertEquals(1, brain.of("computer.input.nack").size)
    }

    /**
     * Rule 7: the brain ended the task with the finger still down (the phone refused the brain's own move
     * back, so its release never came). The label that ends the task lets it go there and then, silently,
     * not after HELD_MAX_MS: "Listening tells clients to drop pending commands and release held input".
     */
    @Test
    fun rule7_theTaskEndingLetsAHeldFingerGo() = runTest {
        held()
        line("m2", "move 50 60")
        runCurrent()
        brain.push("computer.label.updated", """{"label":"Listening"}""")
        runCurrent()
        assertEquals(1, input.letGos)
        assertTrue(input.held.isEmpty())
        assertTrue(brain.of("computer.input.nack").isEmpty(), "silently: the brain ended the task itself")
        advanceTimeBy(120_000) // the watchdog stood down
        assertTrue(brain.of("computer.input.nack").isEmpty())
    }

    /** Rule 7: the same when the label comes while a line still runs (the brain's release came too late and is dropped with the queue). */
    @Test
    fun rule7_theTaskEndingMidLineLetsAHeldFingerGo() = runTest {
        held()
        line("back", "move 10 20"); line("w", "wait 5000"); line("rel", "release mouse")
        runCurrent()
        brain.push("computer.label.updated", """{"label":"Paused"}""")
        runCurrent()
        assertEquals(1, input.letGos)
        assertTrue(input.held.isEmpty())
        advanceTimeBy(120_000)
        assertEquals(listOf(Gesture.Hold(10.5, 20.5), Gesture.Move(10.5, 20.5)), input.performed.map { it.first }, "the dropped release never ran")
        assertTrue(brain.of("computer.input.nack").isEmpty())
    }

    @Test
    fun aTouchThatCancelsAHeldFingerReportsItReleased() = runTest {
        held()
        input.interrupt = true
        input.during = { input.down = false } // the system lifted it
        line("m2", "move 50 60")
        advanceUntilIdle()
        val nack = brain.of("computer.input.nack").single()
        assertEquals("user-input", nack["scope"]!!.jsonPrimitive.content)
        assertEquals(listOf("mouse_left"), nack["released"]!!.jsonArray.map { it.jsonPrimitive.content })
    }
}
