package freefall.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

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
