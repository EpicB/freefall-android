package freefall.core

import com.fasterxml.jackson.databind.ObjectMapper
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.SpecVersion
import java.io.File
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.Json

val repo = File(System.getenv("FREEFALL_REPO") ?: error("FREEFALL_REPO is set by Gradle"))

object Schema {
    private val mapper = ObjectMapper()
    private val schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
        .getSchema(repo.resolve("protocol/freefall-protocol.v1.json").readText())

    fun errors(text: String): List<String> = schema.validate(mapper.readTree(text)).map { it.message }

    fun check(text: String) {
        val e = errors(text)
        check(e.isEmpty()) { "outgoing message breaks the schema: $e\n$text" }
    }
}

fun type(text: String) = Json.parseToJsonElement(text).jsonObject["type"]!!.jsonPrimitive.content
fun data(text: String) = Json.parseToJsonElement(text).jsonObject["data"]!!.jsonObject

/** Checks every outgoing text against the schema and keeps what went both ways. */
class Recorded(private val inner: Transport) : Transport {
    val texts: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val binaries: MutableList<ByteArray> = Collections.synchronizedList(mutableListOf())
    val closes: MutableList<Int> = Collections.synchronizedList(mutableListOf())
    private val ch = Channel<Incoming>(Channel.UNLIMITED)
    override val incoming: ReceiveChannel<Incoming> = ch

    fun pump(scope: CoroutineScope) = scope.launch {
        for (m in inner.incoming) {
            if (m is Incoming.Closed) closes += m.code
            ch.send(m)
        }
        ch.close()
    }

    override fun sendText(text: String): Boolean { Schema.check(text); texts += text; return inner.sendText(text) }
    override fun sendBinary(bytes: ByteArray): Boolean { binaries += bytes; return inner.sendBinary(bytes) }
    override fun close(code: Int) = inner.close(code)

    fun of(t: String) = texts.filter { type(it) == t }.map(::data)
    fun results(): List<JsonObject> = of("computer.command.results").flatMap { r -> r["results"]!!.let { it as kotlinx.serialization.json.JsonArray }.map { it.jsonObject } }
}

/** A brain played by the test: answers session.create with a proof, then takes what the test pushes. */
class FakeBrain(
    val token: String = "t".repeat(32),
    val provider: String? = "anthropic:claude-x",
    val decider: String? = "fake",
    var wrongProof: Boolean = false,
) : Transport {
    val ch = Channel<Incoming>(Channel.UNLIMITED)
    override val incoming: ReceiveChannel<Incoming> = ch
    val texts: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val binaries: MutableList<ByteArray> = mutableListOf()
    var closedWith: Int? = null
    private var n = 0

    override fun sendText(text: String): Boolean {
        Schema.check(text)
        texts += text
        if (type(text) == "session.create") {
            val nonce = data(text)["owner_nonce"]!!.jsonPrimitive.content
            val proof = if (wrongProof) "0".repeat(64) else Owner.proof(token, OWNER_BRAIN_ROLE, nonce)
            push("session.created", """{"session":"s1","brain":"freefall/0.2","provider":${q(provider)},"decider":${q(decider)},"stt":"openai:whisper","owner_proof":"$proof"}""")
        }
        return true
    }
    override fun sendBinary(bytes: ByteArray): Boolean { binaries += bytes; return true }
    override fun close(code: Int) { closedWith = code; ch.close() }

    private fun q(s: String?) = s?.let { "\"$it\"" } ?: "null"

    fun push(type: String, data: String) {
        ch.trySend(Incoming.Text("""{"type":"$type","id":"b${++n}","session":"s1","ts":1.0,"data":$data}"""))
    }

    fun commands(vararg lines: String, seq: Long = 1) =
        push("computer.commands", """{"cmds":[${lines.mapIndexed { i, l -> """{"cmd_id":"c$i","line":${kotlinx.serialization.json.JsonPrimitive(l)},"seq":$seq}""" }.joinToString(",")}]}""")

    fun of(t: String) = texts.filter { type(it) == t }.map(::data)
    fun results(): List<JsonObject> = of("computer.command.results").flatMap { r -> (r["results"] as kotlinx.serialization.json.JsonArray).map { it.jsonObject } }
}


class FakeCapture(var frame: Frame? = Frame(byteArrayOf(1, 2, 3), 1080, 2400, listOf(0.0, 0.0, 1080.0, 2400.0))) : Capture {
    var grabs = 0
    /** Runs while the screen is being read. */
    var during: suspend () -> Unit = {}
    override suspend fun grab(): Frame? { grabs++; during(); return frame }
}

class FakeAx(var nodes: List<AxNode> = emptyList()) : Accessibility {
    val acts = mutableListOf<Pair<AxAction, String?>>()
    var reads = 0
    /** The screen cannot be read. */
    var gone = false
    override suspend fun tree(): List<AxNode> { reads++; if (gone) error("tree gone"); return nodes }
    override suspend fun act(node: AxNode, action: AxAction, text: String?): String {
        acts += action to text
        return "ax-${action.name.lowercase()}"
    }
}

class FakeInput(var interrupt: Boolean = false, var takesMs: Long = 0) : Input {
    override val name = "accessibility"
    val performed: MutableList<Pair<Gesture, Mode>> = Collections.synchronizedList(mutableListOf())
    /** Runs while the gesture is on its way. */
    var during: suspend () -> Unit = {}
    override suspend fun perform(gesture: Gesture, mode: Mode): String {
        if (takesMs > 0) delay(takesMs)
        during()
        if (interrupt) throw UserInterrupted()
        performed += gesture to mode
        if (gesture is Gesture.Hold) down = true
        if (gesture == Gesture.Release) down = false
        return "ax-tap"
    }

    /** A finger is down (Phase 11): set by a Hold, cleared by a Release or a let-go. */
    var down = false
    override val held get() = if (down) listOf("mouse_left") else emptyList()
    var letGos = 0
    override suspend fun letGo(): List<String> { letGos++; return held.also { down = false } }
}

class FakeHooks(
    var consentAnswer: suspend (List<String>, List<String>) -> Boolean = { _, _ -> true },
    var confirmAnswer: suspend (String, Double) -> Boolean = { _, _ -> false },
) : Hooks {
    val log: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val inks: MutableList<Ink> = Collections.synchronizedList(mutableListOf())
    val tasks: MutableList<TaskUpdated> = Collections.synchronizedList(mutableListOf())
    val asked = mutableListOf<List<String>>()
    override fun label(label: String, detail: String?) { log += "label $label" }
    override fun say(text: String) { log += "say $text" }
    override fun task(update: TaskUpdated) { tasks += update }
    override fun error(code: String, message: String) { log += "error $code $message" }
    override fun ink(mark: Ink) { inks += mark }
    override suspend fun confirm(summary: String, countdownS: Double) = confirmAnswer(summary, countdownS)
    override suspend fun consent(all: List<String>, new: List<String>): Boolean { asked += all; return consentAnswer(all, new) }
    override fun closed(reason: String) { log += "closed $reason" }
}

class MemoryStore(var names: Set<String>? = null) : ConsentStore {
    override fun accepted() = names
    override fun remember(names: Set<String>) { this.names = names }
}

/** Phase 8: hears the lines given, one per listen, once the user lets go; no microphone. */
class FakeRecogniser(vararg lines: String) : Recogniser {
    private val left = ArrayDeque(lines.toList())
    override fun available() = true
    override suspend fun listen(enough: kotlinx.coroutines.Deferred<Unit>): String { enough.await(); return left.removeFirst() }
}
