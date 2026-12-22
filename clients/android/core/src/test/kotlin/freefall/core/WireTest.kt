package freefall.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class WireTest {
    @Test
    fun theMediaHeaderIsBigEndianKindTsSeq() {
        val b = mediaFrame(1, 0.5, 17, byteArrayOf(9))
        assertEquals("013fe00000000000000000001109", b.joinToString("") { "%02x".format(it) })
        assertEquals(MEDIA_HEADER_BYTES + 1, b.size)
    }

    @Test
    fun ownerProofsMatchTheBrains() {
        // TMPDIR=<scratch> clients/android/brain-checks.sh run .venv/bin/python -c 'from freefall.server import
        //   owner_proof, OWNER_APP_ROLE, OWNER_BRAIN_ROLE; t="t"*32; n="n"*32;
        //   print(owner_proof(t, OWNER_APP_ROLE, n)); print(owner_proof(t, OWNER_BRAIN_ROLE, n))'
        val t = "t".repeat(32)
        val n = "n".repeat(32)
        assertEquals("414478ee5e3b3849c5c20943ae231d5df63f434a806eda17eb925f534425b349", Owner.proof(t, OWNER_APP_ROLE, n))
        assertEquals("7347298f512ba4252d77c5c7b308848cf08b82624d70ba197e0e83f342a32351", Owner.proof(t, OWNER_BRAIN_ROLE, n))
        assertTrue(Regex("^[A-Za-z0-9]{32,128}$").matches(Owner.nonce()))
        assertTrue(Owner.nonce() != Owner.nonce())
        assertTrue(!Owner.matches(null, "a"))
    }

    @Test
    fun theValidatorRejectsAnExtraField() {
        val ok = envelope("input.text.append", "m1", "s", 1.0, InputTextAppend.serializer(), InputTextAppend("hi"))
        assertEquals(emptyList(), Schema.errors(ok))
        val extra = ok.replace("\"text\":\"hi\"", "\"text\":\"hi\",\"colour\":1")
        assertTrue(Schema.errors(extra).isNotEmpty())
        assertFailsWith<IllegalStateException> { Schema.check(extra) }
    }

    @Test
    fun unknownFieldsAndTypesAreIgnoredWhenReading() {
        val e = BrainEvent.parse("""{"type":"say","id":"1","session":"s","ts":0,"data":{"text":"x","new":1},"later":2}""")
        assertIs<BrainEvent.Said>(e)
        assertEquals(null, BrainEvent.parse("""{"type":"clock.report","id":"1","session":"s","ts":0,"data":{}}"""))
    }

    /** The answer to a question is only in the finished task's last note. "done" and "instant: …" are the brain's own words for no answer. */
    @Test
    fun aFinishedTaskHasItsClosingLine() {
        fun closing(state: String, notes: String) =
            assertIs<BrainEvent.Task>(BrainEvent.parse("""{"type":"task.updated","data":{"task_id":3,"state":"$state","title":"t"$notes}}""")).v.closing
        assertEquals("1.59 GB is free", closing("done", ""","notes":["on my way","1.59 GB is free"]"""))
        assertEquals("1.59 GB is free", closing("done", ""","notes":"1.59 GB is free""""))
        for (n in listOf("", ""","notes":[]""", ""","notes":["done"]""", ""","notes":["answered"]""", ""","notes":["instant: press back"]""",
            ""","notes":["verified complete by step_done (p=0.93) without another planner turn"]""")) assertEquals(null, closing("done", n), n)
        for (state in listOf("active", "queued", "stopped")) assertEquals(null, closing(state, ""","notes":["half way"]"""), state)
    }
}

class LinesTest {
    private fun bad(s: String) = assertFailsWith<BadLine>(s) { parseLine(s) }

    @Test
    fun linesAndAliases() {
        assertEquals(Line.Click(10, 20), parseLine("click 10, 20"))
        assertEquals(Line.Click(10, 20, Button.Right), parseLine("rightclick 10 20"))
        assertEquals(Line.Click(10, 20, count = 2), parseLine("click 10 20 x2"))
        assertEquals(Line.Double(1, 2), parseLine("dblclick 1 2"))
        assertEquals(Line.Move(2, 2), parseLine("hover 2.5 2"))
        assertEquals(Line.Type("a \"b\"\n"), parseLine("""type "a \"b\"\n""""))
        assertEquals(Line.Type("hi"), parseLine("write: \"hi\""))
        assertEquals(Line.Wait(500), parseLine("sleep 500"))
        assertEquals(Line.NoInput("done"), parseLine("finish \"ok\""))
        assertEquals(Line.Press(listOf("cmd", "+")), parseLine("press cmd++"))
        assertEquals(Line.PressElement(3), parseLine("press #3"))
        assertEquals(Line.TypeElement(3, "x"), parseLine("type #3 \"x\""))
        assertEquals(Line.FocusElement(4), parseLine("focus #4"))
        assertEquals(Line.Open("https://x.org"), parseLine("open \"https://x.org\""))
        listOf("", "clack 1 2", "click 1", "wait 20000", "type", "press #0", "click #1 right", "type #1 x", "click 1e3 2").forEach(::bad)
    }

    /**
     * The brain's safety gate judges the brain's reading of a line, and the
     * wire carries the line as the model wrote it. So for every line of
     * upstream's parser fixture that the brain accepts, this parser reads the
     * same thing or refuses the line: a different reading would be an action
     * that nobody checked. And it refuses no plainly written line of a verb
     * the phone handles, because a refusal ends the task.
     */
    @Test
    fun everyFixtureLineIsReadAsTheBrainReadsItOrRefused() {
        val cases = Json.parseToJsonElement(File(repo, "clients/brain/lines/tests/fixtures/lines_cases.json").readText())
            .jsonObject["lines"]!!.jsonArray
        val differs = mutableListOf<String>()
        val refusedPlain = mutableListOf<String>()
        var same = 0
        for (c in cases) {
            // `k`: a brain hosted on Windows, which reads Delete as forward delete. The phone's brain never is.
            if (c.jsonObject["k"]!!.jsonPrimitive.boolean) continue
            val o = c.jsonObject["o"] as? JsonObject ?: continue
            val verb = (o["verb"] as? JsonPrimitive)?.content ?: continue // refused by the brain: never on the wire
            val raw = o["raw"]!!.jsonPrimitive.content
            val a = o["args"]!!.jsonObject
            fun n(k: String) = a[k]!!.jsonPrimitive.int
            fun s(k: String) = (a[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val expected: Any? = when (verb) {
                "move" -> Line.Move(n("x"), n("y"))
                "click" -> Line.Click(n("x"), n("y"), Button.valueOf(s("button")!!.replaceFirstChar(Char::uppercase)), n("count"))
                "double" -> Line.Double(n("x"), n("y"))
                "drag" -> Line.Drag(n("x1"), n("y1"), n("x2"), n("y2"))
                "scroll" -> Line.Scroll(n("x"), n("y"), n("dx"), n("dy"))
                "type" -> Line.Type(s("text")!!)
                "open" -> Line.Open(s("text")!!)
                "wait" -> Line.Wait(n("ms").toLong())
                "el_press" -> Line.PressElement(n("el"))
                "el_focus" -> Line.FocusElement(n("el"))
                "el_type" -> Line.TypeElement(n("el"), s("text")!!)
                // Without a label the brain names the element itself; the line stays bare, as for the Mac app.
                "el_point" -> Line.PointElement(n("el"), s("label").takeUnless { raw.matches(Regex("point #\\d+")) })
                "point_at" -> Line.Point(n("x"), n("y"), s("label")?.ifEmpty { null })
                "inspect", "say", "done", "note", "task" -> Line.NoInput(verb)
                // The four marks a client without `draw` gets, in their plain form only.
                "circle" -> if (a.keys == setOf("x", "y", "r")) Line.Circle(n("x"), n("y"), n("r")) else null
                "arrow" -> if (a.keys == setOf("x1", "y1", "x2", "y2")) Line.Arrow(n("x1"), n("y1"), n("x2"), n("y2")) else null
                "highlight" -> Line.Highlight(n("x"), n("y"), n("w"), n("h"))
                "clear" -> if (a.isEmpty()) Line.Clear else null
                // Only the keys a phone has act, so compare what would be pressed.
                "press" -> when (a["keys"]!!.jsonArray.map { it.jsonPrimitive.content }) {
                    listOf("escape") -> Key.Back
                    listOf("home") -> Key.Home
                    listOf("return") -> Key.Return
                    listOf("delete") -> Key.Delete
                    else -> "no key"
                }
                "hold", "release" -> verb // Session decides: only hold mouse and release mouse, in Drive (Phase 11)
                else -> null // a line this client never receives: it must refuse it
            }
            val line = try {
                parseLine(raw)
            } catch (_: BadLine) {
                if (expected != null && raw.all { it in ' '..'~' }) refusedPlain += raw
                continue
            }
            val got: Any = when (line) {
                is Line.Press -> androidKey(line.keys) ?: "no key"
                is Line.Hold -> "hold"
                is Line.Release -> "release"
                else -> line
            }
            if (expected == got) same++ else differs += "$raw -> $got, the brain: $verb $a"
        }
        assertEquals(emptyList(), differs.take(20), "${differs.size} lines read differently")
        assertEquals(emptyList(), refusedPlain.distinct().take(20), "${refusedPlain.size} plain lines refused")
        assertTrue(same > 10_000, "only $same fixture lines were compared")
    }

    @Test
    fun phoneKeys() {
        listOf("back", "esc", "escape").forEach { assertEquals(Key.Back, androidKey(listOf(it))) }
        assertEquals(Key.Home, androidKey(listOf("home")))
        assertEquals(null, androidKey(listOf("cmd", "t")))
    }

    @Test
    fun showLines() {
        assertEquals(Line.Point(5, 6, "the box"), parseLine("point 5 6 \"the box\""))
        assertEquals(Line.Point(5, 6, null), parseLine("point 5, 6"))
        assertEquals(Line.PointElement(2, "here"), parseLine("point #2 \"here\""))
        assertEquals(Line.Circle(1, 2, 3), parseLine("circle 1 2 3"))
        assertEquals(Line.Arrow(1, 2, 3, 4), parseLine("arrow 1 2 3 4"))
        assertEquals(Line.Highlight(1, 2, 3, 4), parseLine("highlight 1 2 3 4"))
        assertEquals(Line.Clear, parseLine("clear"))
        listOf("circle 1 2", "circle 1 2 3 label=x", "clear all", "point 1 2 \"${"x".repeat(201)}\"").forEach(::bad)
    }
}
