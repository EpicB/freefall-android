package freefall.android

import freefall.core.Incoming
import freefall.core.OWNER_BRAIN_ROLE
import freefall.core.Owner
import freefall.core.Transport
import java.util.Collections
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject

/** Plays the brain: answers session.create with a good proof, keeps what was sent, pushes commands. */
/** `provider` and `stt` are what session.created reports (they name the companies the consent question lists). */
class Brain(val token: String = "t".repeat(32), private val provider: String = "fake:script", private val stt: String? = null) : Transport {
    private val ch = Channel<Incoming>(Channel.UNLIMITED)
    override val incoming = ch
    val texts: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private var n = 0
    override fun sendText(text: String): Boolean {
        texts += text
        val m = JSONObject(text)
        if (m.getString("type") == "session.create") {
            val proof = Owner.proof(token, OWNER_BRAIN_ROLE, m.getJSONObject("data").getString("owner_nonce"))
            push("session.created", """{"session":"s1","brain":"freefall/0.2","provider":"$provider","decider":"fake","stt":${stt?.let { "\"$it\"" }},"owner_proof":"$proof"}""")
        }
        return true
    }
    override fun sendBinary(bytes: ByteArray) = true
    override fun close(code: Int) { ch.close() }
    fun push(type: String, data: String) { ch.trySend(Incoming.Text("""{"type":"$type","id":"b${++n}","session":"s1","ts":1.0,"data":$data}""")) }
    fun commands(vararg lines: String, seq: Long, id: String = "c") = push("computer.commands", JSONObject().put("cmds", org.json.JSONArray(
        lines.mapIndexed { i, l -> JSONObject().put("cmd_id", "$id$i").put("line", l).put("seq", seq) },
    )).toString())
    fun of(t: String) = texts.toList().map(::JSONObject).filter { it.getString("type") == t }.map { it.getJSONObject("data") }
    fun results() = of("computer.command.results").flatMap { r -> r.getJSONArray("results").let { a -> (0 until a.length()).map(a::getJSONObject) } }
}
