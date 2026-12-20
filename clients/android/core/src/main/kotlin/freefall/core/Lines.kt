package freefall.core

import kotlin.math.round

/*
 * The lines the brain sends in `computer.commands`: the grammar of
 * clients/core/src/lines.rs (tokens split on spaces or commas, quoted text,
 * `#N` element references, upstream's verb aliases, since the brain forwards
 * most lines as the model wrote them), plus the show lines a client without
 * the `draw` capability receives: `point X Y "label"`, `point #N "label"`,
 * `circle X Y R`, `arrow X1 Y1 X2 Y2`, `highlight X Y W H`, `clear`.
 */

const val MAX_TYPE_CHARS = 2_000
const val MAX_WAIT_MS = 10_000L
const val MAX_OPEN_CHARS = 200
const val MAX_LABEL_CHARS = 120
const val MAX_ELEMENT_ID = 100_000

enum class Button { Left, Right, Middle }

/** The keys a phone has. Everything else `press` names is refused when it runs. */
enum class Key { Back, Home, Return, Delete }

sealed interface Line {
    data class Move(val x: Int, val y: Int) : Line
    data class Click(val x: Int, val y: Int, val button: Button = Button.Left, val count: Int = 1) : Line
    data class Double(val x: Int, val y: Int) : Line
    data class Drag(val x1: Int, val y1: Int, val x2: Int, val y2: Int) : Line
    data class Scroll(val x: Int, val y: Int, val dx: Int, val dy: Int) : Line
    data class Type(val text: String) : Line
    data class Press(val keys: List<String>) : Line
    data class Hold(val key: String) : Line
    data class Release(val key: String) : Line
    data class Wait(val ms: Long) : Line
    data class PressElement(val n: Int) : Line
    data class TypeElement(val n: Int, val text: String) : Line
    data class FocusElement(val n: Int) : Line
    data class Open(val target: String) : Line
    /** say, done, note, task, inspect: nothing happens on the device. */
    data class NoInput(val verb: String) : Line

    // Show lines: drawn on the ink layer, in every mode.
    data class Point(val x: Int, val y: Int, val label: String?) : Line
    data class PointElement(val n: Int, val label: String?) : Line
    data class Circle(val x: Int, val y: Int, val r: Int) : Line
    data class Arrow(val x1: Int, val y1: Int, val x2: Int, val y2: Int) : Line
    data class Highlight(val x: Int, val y: Int, val w: Int, val h: Int) : Line
    data object Clear : Line

    val elementN: Int?
        get() = when (this) {
            is PressElement -> n
            is TypeElement -> n
            is FocusElement -> n
            is PointElement -> n
            else -> null
        }
    val isShow: Boolean get() = this is Point || this is PointElement || this is Circle || this is Arrow || this is Highlight || this == Clear
}

class BadLine(message: String) : Exception(message)

private fun bad(why: String): Nothing = throw BadLine(why)

/** `press back`, `press esc`, `press escape`: Back; `press home`: Home. */
fun androidKey(keys: List<String>): Key? = when (keys.singleOrNull()) {
    "back", "esc", "escape" -> Key.Back
    "home" -> Key.Home
    "return", "enter" -> Key.Return
    "delete", "backspace" -> Key.Delete
    else -> null
}

private fun tokens(rest: String) = rest.split(Regex("[\\s,]+")).filter { it.isNotEmpty() }

/** A whole or decimal number in the Int range, rounded half to even. No exponents. */
private fun int(t: String?): Int {
    t ?: bad("missing number")
    val unsigned = t.removePrefix("-")
    val parts = unsigned.split('.', limit = 2).let { if (it.size == 1) it + "0" else it }
    if (parts.any { p -> p.isEmpty() || !p.all { it in '0'..'9' } }) bad("not a number")
    val v = t.toDoubleOrNull() ?: bad("not a number")
    if (v < Int.MIN_VALUE || v > Int.MAX_VALUE) bad("number out of range")
    return round(v).toInt()
}

private fun isWord(c: Char) = c.isLetterOrDigit() || c == '_'

private fun isQuoted(s: String) = s.length >= 2 && (s[0] == '"' || s[0] == '\'') && s.first() == s.last()

/** Quoted text with `\\ \" \' \n \t` escapes, or the text as written. An unknown escape stays. */
private fun unquote(raw: String): String {
    val s = raw.trim()
    val quote = s.firstOrNull()?.takeIf { it == '"' || it == '\'' } ?: return s
    var escaped = false
    var closed = false
    for (c in s.substring(1)) {
        if (!escaped && c == quote) { closed = true; break }
        escaped = !escaped && c == '\\'
    }
    if (!closed) bad("unterminated string")
    if (!isQuoted(s)) return s
    val out = StringBuilder()
    val body = s.substring(1, s.length - 1)
    var i = 0
    while (i < body.length) {
        val c = body[i++]
        if (c != '\\') { out.append(c); continue }
        when (val e = body.getOrNull(i++)) {
            'n' -> out.append('\n')
            't' -> out.append('\t')
            '"', '\'', '\\' -> out.append(e)
            null -> out.append('\\')
            else -> out.append('\\').append(e)
        }
    }
    return out.toString()
}

private fun typed(text: String): String = when {
    text.isEmpty() -> bad("type needs text")
    text.codePointCount(0, text.length) > MAX_TYPE_CHARS -> bad("text too long")
    else -> text
}

/** The optional label after a point: one quoted string, read as `_label` in commands.py reads it. */
private fun label(tail: String): String? {
    val t = tail.trim().removePrefix(":").trim()
    if (t.isEmpty()) return null
    if (!isQuoted(t)) bad("a label is one quoted string")
    val text = unquote(t).split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    if (text.codePointCount(0, text.length) > MAX_LABEL_CHARS || text.any { it.isISOControl() }) bad("label too long")
    return text.ifEmpty { null }
}

private const val NUM = "-?[0-9]+(?:\\.[0-9]+)?"
private val POINT = Regex("^($NUM)[\\s,]+($NUM)(.*)$", RegexOption.DOT_MATCHES_ALL)

/** `cmd+shift+t`, `ctrl + t`, `cmd++` (cmd and "+"). */
private fun combo(rest: String): List<String> {
    if ('+' !in rest) return listOf(tokens(rest).firstOrNull()?.lowercase() ?: bad("missing key"))
    val text = rest.filterNot { it.isWhitespace() }.lowercase()
    val keys = text.split('+').toMutableList()
    if (text.endsWith("++")) { repeat(2) { keys.removeAt(keys.size - 1) }; keys.add("+") }
    if (keys.any { it.isEmpty() }) bad("empty key in combo")
    return keys
}

/** VERB_ALIASES in src/freefall/commands.py (its draw aliases name shapes this client never receives). */
private fun canonical(verb: String) = when (verb) {
    "doubleclick", "double_click", "dblclick" -> "double"
    "rightclick", "right_click" -> "click"
    "mouse_move", "hover" -> "move"
    "key", "hotkey", "keypress" -> "press"
    "sleep" -> "wait"
    "finish" -> "done"
    "write" -> "type"
    else -> verb
}

/** `#N` and what follows it. */
private fun elementId(rest: String): Pair<Int, String> {
    if (!rest.startsWith('#')) bad("missing #N")
    val digits = rest.substring(1)
    val end = digits.indexOfFirst { it !in '0'..'9' }.let { if (it < 0) digits.length else it }
    val n = digits.substring(0, end).toIntOrNull()
    val tail = digits.substring(end)
    if (n == null || n !in 1..MAX_ELEMENT_ID || tail.firstOrNull()?.let(::isWord) == true) bad("bad element id")
    return n to tail.trim()
}

fun parseLine(input: String): Line {
    val line = input.trim()
    val end = line.indexOfFirst { !(it in 'a'..'z' || it in 'A'..'Z' || it == '_') }.let { if (it < 0) line.length else it }
    val word = line.substring(0, end).lowercase()
    val after = line.substring(end)
    if (after.firstOrNull()?.let(::isWord) == true) bad("unknown verb ${line.split(Regex("\\s+")).first()}")
    val right = word == "rightclick" || word == "right_click"
    val verb = canonical(word)
    val rest = after.trim()
    if (verb == "focus" || (verb in setOf("press", "click", "type", "point") && rest.startsWith('#'))) {
        return element(verb, right, rest)
    }
    val quoted = rest.removePrefix(":") // `type: "text"` too
    val t = tokens(rest).iterator()
    fun next() = if (t.hasNext()) t.next() else null
    return when (verb) {
        "move" -> Line.Move(int(next()), int(next()))
        "click" -> {
            val x = int(next())
            val y = int(next())
            var button = if (right) Button.Right else Button.Left
            var count = 1
            while (t.hasNext()) {
                when (val o = t.next().lowercase()) {
                    "left" -> button = Button.Left
                    "right" -> button = Button.Right
                    "middle" -> button = Button.Middle
                    "x1" -> count = 1
                    "x2" -> count = 2
                    "x3" -> count = 3
                    else -> bad("unknown click option $o")
                }
            }
            Line.Click(x, y, button, count)
        }
        "double" -> Line.Double(int(next()), int(next()))
        "drag" -> Line.Drag(int(next()), int(next()), int(next()), int(next()))
        "scroll" -> Line.Scroll(int(next()), int(next()), int(next()), int(next()))
        "type" -> Line.Type(typed(unquote(quoted)))
        "press" -> Line.Press(combo(rest))
        "hold", "release" -> {
            var key = next()?.lowercase() ?: bad("missing key")
            if (key == "mouse") {
                val b = next()?.lowercase() ?: "left"
                if (b !in setOf("left", "right", "middle")) bad("unknown mouse button $b")
                key = "mouse_$b"
            }
            if (verb == "hold") Line.Hold(key) else Line.Release(key)
        }
        "wait" -> int(next()).toLong().let { if (it in 0..MAX_WAIT_MS) Line.Wait(it) else bad("wait out of range") }
        "open" -> {
            val target = unquote(quoted)
            if (target.isBlank() || target.codePointCount(0, target.length) > MAX_OPEN_CHARS || target.any { it.isISOControl() }) {
                bad("open needs an app name or a link")
            }
            Line.Open(target)
        }
        "point" -> {
            // X Y right after the verb, then nothing or one quoted label. The brain reads anything
            // else as an instruction for its own pointer lane, and never sends that here.
            val m = POINT.find(rest) ?: bad("point needs X Y")
            Line.Point(int(m.groupValues[1]), int(m.groupValues[2]), label(m.groupValues[3]))
        }
        "circle" -> Line.Circle(int(next()), int(next()), int(next())).also { if (t.hasNext()) bad("circle takes X Y R") }
        "arrow" -> Line.Arrow(int(next()), int(next()), int(next()), int(next())).also { if (t.hasNext()) bad("arrow takes X1 Y1 X2 Y2") }
        "highlight" -> Line.Highlight(int(next()), int(next()), int(next()), int(next())).also { if (t.hasNext()) bad("highlight takes X Y W H") }
        "clear" -> if (rest.isEmpty()) Line.Clear else bad("clear takes nothing")
        "inspect", "say", "done", "note", "task" -> Line.NoInput(verb)
        "" -> bad("empty line")
        else -> bad("unknown verb $verb")
    }
}

/** `press #N`, `click #N`, `type #N "text"`, `focus #N`, `point #N ["label"]`. */
private fun element(verb: String, right: Boolean, rest: String): Line {
    val (n, tail) = elementId(rest)
    return when {
        verb == "type" -> if (isQuoted(tail)) Line.TypeElement(n, typed(unquote(tail))) else bad("type #N needs quoted text")
        verb == "point" -> Line.PointElement(n, label(tail))
        right || tail.isNotEmpty() -> bad("$verb #N takes no options")
        verb == "focus" -> Line.FocusElement(n)
        else -> Line.PressElement(n)
    }
}
