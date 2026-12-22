package freefall.core

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** The client name sent in `session.create`. */
const val CLIENT_NAME = "freefall-android/0.3"
const val PLATFORM = "android"

// Protocol v1 (protocol/freefall-protocol.v1.json), the parts this client speaks.
const val ENDPOINT_PATH = "/v1/session"
const val MEDIA_HEADER_BYTES = 13
const val MEDIA_SCREEN_FRAME = 1
const val MAX_ELEMENTS = 150
/** Enough for a slow model, then a question the user takes 10 s to answer: up to 2.5 frames and tables come each second. */
const val KEEP_FRAMES = 128
const val KEEP_TABLES = 64
const val CONFIRM_MAX_WAIT_MS = 10_000L
const val OWNER_APP_ROLE = "freefall owner app\n"
const val OWNER_BRAIN_ROLE = "freefall owner brain\n"
const val WS_POLICY_VIOLATION = 1008

@OptIn(ExperimentalSerializationApi::class)
val wire = Json {
    ignoreUnknownKeys = true // a newer brain does not break the client
    explicitNulls = false // absent, never null, unless the schema allows null
    encodeDefaults = false
}

@Serializable
enum class Mode {
    @SerialName("dry-run") DryRun,
    @SerialName("background") Background,
    @SerialName("drive") Drive,
    @SerialName("guide") Guide;

    val wire: String get() = if (this == DryRun) "dry-run" else name.lowercase()
    val postsNothing: Boolean get() = this == DryRun || this == Guide
}

// ---- client to brain -------------------------------------------------------

@Serializable
data class Display(
    @OptIn(ExperimentalSerializationApi::class) @EncodeDefault val id: Int = 0,
    @SerialName("width_pt") val widthPt: Int,
    @SerialName("height_pt") val heightPt: Int,
    @OptIn(ExperimentalSerializationApi::class) @EncodeDefault val scale: Int = 1,
    @OptIn(ExperimentalSerializationApi::class) @EncodeDefault val origin: List<Int> = listOf(0, 0),
)

@Serializable
data class SessionCreate(
    val client: String,
    val platform: String,
    val displays: List<Display>,
    val modes: List<Mode>,
    val mode: Mode,
    @SerialName("input_backend") val inputBackend: String,
    val capabilities: List<String>,
    @SerialName("target_app") val targetApp: String? = null,
    val capture: String? = null,
    @SerialName("drive_consent") val driveConsent: Boolean? = null,
    @SerialName("owner_nonce") val ownerNonce: String,
    @SerialName("owner_proof") val ownerProof: String,
)

@Serializable
data class FrameMeta(
    val seq: Long,
    val width: Int,
    val height: Int,
    val display: Int = 0,
    val scale: Double,
    val region: List<Double>? = null,
    val windows: Int? = null,
    val captured: Double? = null,
)

@Serializable
data class AxElement(
    val n: Int? = null,
    val role: String,
    val title: String? = null,
    val label: String? = null,
    val placeholder: String? = null,
    val id: String? = null,
    val value: String? = null,
    val enabled: Boolean? = null,
    val dialog: String? = null,
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
)

@Serializable
data class AxElements(
    val table: String,
    @SerialName("frame_seq") val frameSeq: Long,
    val frame: List<Int>,
    val elements: List<AxElement>? = null,
    val truncated: Boolean? = null,
    val unchanged: Boolean? = null,
)

@Serializable
data class CommandResult(
    @SerialName("cmd_id") val cmdId: String,
    val ok: Boolean,
    val at: Double,
    val error: String? = null,
    val observed: JsonObject? = null,
)

@Serializable data class CommandResults(val results: List<CommandResult>)

@Serializable
enum class NackScope { @SerialName("user-input") UserInput, @SerialName("escape") Escape, @SerialName("permission") Permission }

@Serializable
data class InputNack(
    val scope: NackScope,
    @SerialName("cmd_ids") val cmdIds: List<String>,
    @OptIn(ExperimentalSerializationApi::class) @EncodeDefault val released: List<String> = emptyList(),
)

@Serializable data class ConfirmReply(@SerialName("confirm_id") val confirmId: String, val approved: Boolean)

@Serializable data class InputTextAppend(val text: String, val spoken: Boolean? = null)

/** Phase 12: the last messages the user gave, as planner context; "" forgets them (and the brain's task history). */
@Serializable data class MemorySet(val text: String)

@Serializable
data class AxResult(
    @SerialName("query_id") val queryId: String,
    val app: String? = null,
    val elements: List<AxElement>,
    val frame: List<Int>? = null,
)

// ---- brain to client -------------------------------------------------------

@Serializable
data class SessionCreated(
    val session: String,
    val brain: String,
    val provider: String? = null,
    val decider: String? = null,
    val stt: String? = null,
    @SerialName("voice_local") val voiceLocal: Boolean? = null,
    @SerialName("owner_proof") val ownerProof: String? = null,
)

@Serializable data class ElementRef(val table: String, val n: Int)

@Serializable
data class WireCommand(
    @SerialName("cmd_id") val cmdId: String,
    val line: String,
    val seq: Long? = null,
    @SerialName("frame_seq") val frameSeq: Long? = null,
    val mode: Mode? = null,
    val element: ElementRef? = null,
)

@Serializable data class Commands(val cmds: List<WireCommand>)
@Serializable data class LabelUpdated(val label: String, val detail: String? = null)
@Serializable data class Say(val text: String)
@Serializable data class BrainError(val code: String, val message: String)

@Serializable
data class ConfirmRequest(
    @SerialName("confirm_id") val confirmId: String,
    val summary: String,
    @SerialName("countdown_s") val countdownS: Double,
    @SerialName("cmd_id") val cmdId: String? = null,
)

@Serializable
data class InkDraw(val shape: String, val params: JsonObject, val color: String? = null, @SerialName("ttl_ms") val ttlMs: Long? = null)

/** `task_id` is an integer or a string on the wire; kept as its text. */
@Serializable
data class TaskUpdated(
    @SerialName("task_id") val taskIdRaw: JsonElement,
    val state: String,
    val title: String,
    /** A list of texts or one text. */
    val notes: JsonElement? = null,
) {
    val taskId: String get() = taskIdRaw.jsonPrimitive.content

    /**
     * What a finished task has to say, such as the answer to a question: its last note, the text of the model's `done`
     * line. Null where the brain wrote the note for itself.
     */
    val closing: String? get() = ((if (notes is JsonArray) notes.lastOrNull() else notes) as? JsonPrimitive)?.contentOrNull
        ?.takeIf { state == "done" && it != "done" && it != "answered" && !it.startsWith("instant: ") && !it.startsWith("verified complete by ") }
}

@Serializable data class AxQuery(@SerialName("query_id") val queryId: String)

/** One text message from the brain, or null for a type this client does not handle. */
sealed interface BrainEvent {
    data class Created(val v: SessionCreated) : BrainEvent
    data class Label(val v: LabelUpdated) : BrainEvent
    data class Cmds(val v: Commands) : BrainEvent
    data class Confirm(val v: ConfirmRequest) : BrainEvent
    data class Ink(val v: InkDraw) : BrainEvent
    data class Said(val v: Say) : BrainEvent
    data class Task(val v: TaskUpdated) : BrainEvent
    data class Error(val v: BrainError) : BrainEvent
    data class Query(val v: AxQuery) : BrainEvent

    companion object {
        fun parse(text: String): BrainEvent? {
            val env = wire.parseToJsonElement(text).jsonObject
            val data = env["data"] ?: JsonObject(emptyMap())
            fun <T> d(s: KSerializer<T>): T = wire.decodeFromJsonElement(s, data)
            return when (env["type"]?.jsonPrimitive?.content) {
                "session.created" -> Created(d(SessionCreated.serializer()))
                "computer.label.updated" -> Label(d(LabelUpdated.serializer()))
                "computer.commands" -> Cmds(d(Commands.serializer()))
                "confirm.request" -> Confirm(d(ConfirmRequest.serializer()))
                "ink.draw" -> Ink(d(InkDraw.serializer()))
                "say" -> Said(d(Say.serializer()))
                "task.updated" -> Task(d(TaskUpdated.serializer()))
                "error" -> Error(d(BrainError.serializer()))
                "ax.query" -> Query(d(AxQuery.serializer()))
                else -> null // safety events, clock reports, live: not used here
            }
        }
    }
}

/** `{type, id, session, ts, data}`. */
fun <T> envelope(type: String, id: String, session: String?, ts: Double, s: KSerializer<T>, data: T): String =
    buildJsonObject {
        put("type", type)
        put("id", id)
        put("session", session?.let(::JsonPrimitive) ?: JsonNull)
        put("ts", ts)
        put("data", wire.encodeToJsonElement(s, data))
    }.toString()

// ---- media and owner proof -------------------------------------------------

/** Binary media message: `>BdI` header (kind, ts, seq), then the payload. */
fun mediaFrame(kind: Int, ts: Double, seq: Long, payload: ByteArray): ByteArray =
    ByteBuffer.allocate(MEDIA_HEADER_BYTES + payload.size)
        .put(kind.toByte()).putDouble(ts).putInt(seq.toInt()).put(payload).array()

object Owner {
    private val random = SecureRandom()

    /** 64 lower-case hex characters: inside the brain's 32-128 letters-and-digits rule. */
    fun nonce(): String = ByteArray(32).also(random::nextBytes).toHex()

    /** HMAC-SHA256(key = token, msg = role + nonce), lower-case hex. */
    fun proof(token: String, role: String, nonce: String): String =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(token.toByteArray(), "HmacSHA256"))
            doFinal((role + nonce).toByteArray()).toHex()
        }

    /** Constant-time comparison. */
    fun matches(presented: String?, expected: String): Boolean =
        presented != null && MessageDigest.isEqual(presented.toByteArray(), expected.toByteArray())

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
