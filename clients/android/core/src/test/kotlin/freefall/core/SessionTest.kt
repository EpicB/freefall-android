package freefall.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.boolean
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
    fun consentNamesPlannerAndCheckButNotSpeech() = runTest {
        started()
        assertEquals(listOf(listOf("Anthropic")), hooks.asked) // stt "openai:whisper" is not named
        assertEquals(setOf("Anthropic"), store.names)
        val again = FakeBrain()
        Session(SessionConfig(again.token, 1080, 2400), again, capture, ax, input, hooks, store, backgroundScope).start()
        assertEquals(1, hooks.asked.size, "known names are not asked again")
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
        started(Mode.Background, "Fixture")
        brain.push("confirm.request", """{"confirm_id":"k1","summary":"Send?","countdown_s":8}""")
        brain.commands("click 10 10")
        runCurrent()
        assertTrue(input.performed.isEmpty())
        answer.complete(true)
        advanceUntilIdle()
        assertTrue(brain.of("confirm.reply").single()["approved"]!!.jsonPrimitive.boolean)
        assertEquals(1, input.performed.size)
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
        ax.nodes = listOf(send.copy(rect = listOf(100, 900, 200, 80)))
        brain.push("computer.commands", """{"cmds":[{"cmd_id":"b","line":"press #3","seq":1,"element":{"table":"t1","n":3}}]}""")
        advanceUntilIdle()
        assertEquals("stale_target", err("b"))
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
}
