package freefall.core

/*
 * Phase 12: what a heard sentence does (PLAN-v2.md, step 1's table), the steer's text and the
 * last 10 messages. Pure: the app's loop calls these, and `:core`'s tests pin every row.
 */

/** What one heard sentence does. */
sealed interface Heard {
    /** Idle: a new task with this text. */
    data class Task(val text: String) : Heard
    /** Working: the client's own Stop. */
    data object Stop : Heard
    /** Working: stop, then one new task with the first request and this addition. */
    data class Steer(val text: String) : Heard
    /** Idle, the work word alone and no sentence before it: the bubble says how to give a task. */
    data object Ask : Heard
    /** Not said to Freefall: nothing happens; it may be kept a while as "the sentence before". */
    data object Other : Heard
    /** Nothing happens, and it is not kept (the stop word while idle, the work word alone while working, speech over Freefall's own voice). */
    data object Drop : Heard
}

/** The user's two words. Both are matched after [norm]: case, punctuation and spaces inside a word do not count. */
data class Words(val work: String = WORK_WORD, val stop: String = STOP_WORD) {
    companion object {
        const val WORK_WORD = "freefall"
        const val STOP_WORD = "stop"

        /** Why these two words cannot be used, or null when they can. */
        fun refusal(work: String, stop: String): String? = when {
            work.isBlank() || stop.isBlank() -> "A word cannot be empty."
            !work.any(Char::isLetter) || !stop.any(Char::isLetter) -> "A word needs at least one letter."
            norm(work) == norm(stop) -> "The two words must differ."
            // Said alone it must stop: [stopAlone] skips the filler words, so "ok" or "please stop" would never match.
            !stopAlone(stop, stop) -> "That stop word would never be heard: “hey”, “ok”, “okay” and “please” are skipped. Pick another."
            else -> null
        }
    }
}

/** Letters and digits only, lower case: "Free fall!" is "freefall". */
fun norm(s: String): String = s.lowercase().filter(Char::isLetterOrDigit)

/** Said before or after the work word: "hey freefall", "ok freefall". */
private val POLITE = setOf("hey", "ok", "okay")

private val TOKEN = Regex("[\\p{L}\\p{N}]+")

/**
 * The sentence with the work word cut off its start or its end (a "hey" or "ok" before it too), or null when the
 * sentence does not start or end with it. The work word inside the sentence, or as part of a longer word, is not it.
 */
fun addressed(heard: String, work: String): String? {
    val w = norm(work).takeIf { it.isNotEmpty() } ?: return null
    val t = TOKEN.findAll(heard).toList()
    val words = t.map { norm(it.value) }
    // At the start: after any number of "hey" and "ok", the first k words joined are the work word.
    var p = 0
    while (true) {
        var joined = ""
        for (k in p until words.size) {
            joined += words[k]
            if (joined == w) return heard.substring(t[k].range.last + 1).trimStart { !it.isLetterOrDigit() }.trim()
            if (!w.startsWith(joined)) break
        }
        if (p < words.size && words[p] in POLITE) p++ else break
    }
    // At the end: the last k words joined are the work word, and a "hey" or "ok" before it goes too.
    var joined = ""
    for (k in words.indices.reversed()) {
        joined = words[k] + joined
        if (joined == w) {
            var s = k
            while (s > 0 && words[s - 1] in POLITE) s--
            return heard.substring(0, if (s == 0) 0 else t[s].range.first).trimEnd { !it.isLetterOrDigit() }.trim()
        }
        if (!w.endsWith(joined)) break
    }
    return null
}

/** The stop word alone, also said several times ("stop, stop"), give or take a "please", "hey" or "ok". */
private fun stopAlone(text: String, stop: String): Boolean {
    val said = TOKEN.findAll(text).map { norm(it.value) }.filter { it !in POLITE && it != "please" }.joinToString("")
    val n = norm(stop)
    return n.isNotEmpty() && said.isNotEmpty() && said.replace(n, "").isEmpty()
}

/**
 * Step 1's table. `working`: a task runs or a confirmation waits. `held`: the user held the bubble (no word needed).
 * `guarded`: heard while Freefall spoke or just after, so it can only stop. `before`: the sentence heard in the last
 * `BEFORE_WORD_MS`, for the work word alone. `isStop`: upstream's stop phrases (`is_stop`, Python); asked only for a
 * sentence said to Freefall, never for other speech.
 */
fun route(
    heard: String,
    working: Boolean,
    words: Words = Words(),
    held: Boolean = false,
    guarded: Boolean = false,
    before: String? = null,
    isStop: (String) -> Boolean = { false },
): Heard {
    val text = heard.trim()
    if (text.isEmpty()) return Heard.Drop
    val rest = addressed(text, words.work)
    val stops = stopAlone(text, words.stop) || (rest != null && (stopAlone(rest, words.stop) || (rest.isNotEmpty() && isStop(rest))))
    if (guarded) return if (working && stops) Heard.Stop else Heard.Drop
    if (held) {
        val said = rest?.takeIf { it.isNotEmpty() } ?: text
        return when {
            stopAlone(said, words.stop) || isStop(said) -> if (working) Heard.Stop else Heard.Drop // no "stop" task
            working -> Heard.Steer(said)
            else -> Heard.Task(said)
        }
    }
    return when {
        working && stops -> Heard.Stop
        !working && stops -> Heard.Drop // no "stop" task
        rest == null -> Heard.Other
        rest.isEmpty() -> if (working) Heard.Drop else before?.let { Heard.Task(it) } ?: Heard.Ask
        working -> Heard.Steer(rest)
        else -> Heard.Task(rest)
    }
}

/**
 * A steer's task: the first request, then every addition, newest last.
 * ponytail: the model starts again from the screen as it is now. Upgrade: upstream's `add_utterance`, which adds to
 * the running task.
 */
fun steered(parts: List<String>): String =
    if (parts.size < 2) parts.firstOrNull().orEmpty()
    else parts.first() + "\nThe user added while this was running:\n" + parts.drop(1).joinToString("\n")

/**
 * The last [MAX] messages the user gave (typed, spoken, steers), in this process's memory only (rule 14). Sent with
 * `memory.set` before each task's text.
 */
class Remembered {
    private val messages = ArrayDeque<String>()

    @Synchronized fun add(message: String) {
        messages.addLast(message)
        while (messages.size > MAX) messages.removeFirst()
    }

    @Synchronized fun clear() = messages.clear()

    @Synchronized fun all(): List<String> = messages.toList()

    /** Oldest first, at most [MAX_CHARS] characters: the oldest go first, then the newest is cut from its start. "" when empty. */
    @Synchronized fun text(): String {
        if (messages.isEmpty()) return ""
        var kept = messages.toList()
        fun join() = HEAD + kept.joinToString("\n") { "- $it" }
        while (kept.size > 1 && join().length > MAX_CHARS) kept = kept.drop(1)
        return join().takeLast(MAX_CHARS)
    }

    companion object {
        const val MAX = 10
        /** The brain's MAX_MEMORY_CHARS (session.py): it refuses a longer text rather than cutting it. */
        const val MAX_CHARS = 2000
        const val HEAD = "What the user asked Freefall before, oldest first:\n"
    }
}
