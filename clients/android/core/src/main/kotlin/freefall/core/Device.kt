package freefall.core

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/*
 * The seams to the device (clients/core/src/backend.rs). :app implements the three device
 * interfaces with the accessibility service (Phases 4 and 5) and Hooks with its overlay
 * (Phases 6 to 8); the tests implement them with fakes. All coordinates here are screen pixels.
 */

/** One encoded frame and the part of the screen it shows. */
class Frame(val jpeg: ByteArray, val width: Int, val height: Int, val region: List<Double>, val windows: Int? = null)

/** A refusal the device decides (`off_target_window`, `open_not_found`, ...): sent as the command's error. */
class DeviceError(val error: String) : Exception(error)

/** The user touched the screen during a gesture (`onCancelled`): the queue is dropped with a `user-input` nack. */
class UserInterrupted : Exception("interrupted by the user")

interface Capture {
    /** One frame of what the visible scope allows, or null when nothing may be sent now. */
    suspend fun grab(): Frame?
}

enum class AxAction { Press, Focus, Insert }

interface Accessibility {
    /**
     * The bound target's nodes, or without a target those the latest frame shows, rects in screen pixels.
     * Throws when the tree cannot be read.
     */
    suspend fun tree(): List<AxNode>

    /** Act on a node of the last [tree] (`text` for Insert). Returns `observed.via`: ax-press, ax-focus, ax-insert. */
    suspend fun act(node: AxNode, action: AxAction, text: String?): String
}

/** What the mode lets a line do on the phone, already mapped to the screen. */
sealed interface Gesture {
    data class Tap(val x: Double, val y: Double) : Gesture
    data class LongPress(val x: Double, val y: Double) : Gesture
    data class DoubleTap(val x: Double, val y: Double) : Gesture
    data class Drag(val x1: Double, val y1: Double, val x2: Double, val y2: Double) : Gesture
    /** `dx`, `dy` in screen pixels (the line's frame pixels, scaled): positive dy scrolls the content down. */
    data class Scroll(val x: Double, val y: Double, val dx: Int, val dy: Int) : Gesture
    data class TypeText(val text: String) : Gesture
    data class PressKey(val key: Key) : Gesture
    /** An app label, or an http or https link. */
    data class Open(val target: String) : Gesture
    /** `hold mouse` (Phase 11): a finger goes down here and stays down after the command. */
    data class Hold(val x: Double, val y: Double) : Gesture
    /** `move X Y` with a finger down: it moves here and stays down. */
    data class Move(val x: Double, val y: Double) : Gesture
    /** `release mouse` with a finger down: it lifts where it is. */
    data object Release : Gesture

    /** The Dry-run plan text. */
    fun describe(): String = when (this) {
        is Tap -> "tap ${x.toInt()} ${y.toInt()}"
        is LongPress -> "long_press ${x.toInt()} ${y.toInt()}"
        is DoubleTap -> "double_tap ${x.toInt()} ${y.toInt()}"
        is Drag -> "drag ${x1.toInt()} ${y1.toInt()} ${x2.toInt()} ${y2.toInt()}"
        is Scroll -> "scroll ${x.toInt()} ${y.toInt()} $dx $dy"
        is TypeText -> "type ${text.length} chars"
        is PressKey -> "key ${key.name.lowercase()}"
        is Open -> "open $target"
        is Hold -> "hold ${x.toInt()} ${y.toInt()}"
        is Move -> "move ${x.toInt()} ${y.toInt()}"
        Release -> "release"
    }
}

interface Input {
    /** `input_backend` in session.create. */
    val name: String

    /**
     * Background: accessibility actions only (a tap clicks the node under the point, and so on);
     * Drive: real touches too. Returns `observed.via`; throws [DeviceError] or [UserInterrupted].
     */
    suspend fun perform(gesture: Gesture, mode: Mode): String

    /** What is held down after the last command, as `client.state` names it (`mouse_left`): a finger [Gesture.Hold] put down. */
    val held: List<String> get() = emptyList()

    /**
     * The client's own clean-up when no line can come (Stop, the session's end, no line for a while):
     * a finger that is down moves back to where it went down, stays still and lifts there. Never
     * cancelled and never without end (rule 7). Returns what it let go, for the nack's `released`.
     */
    suspend fun letGo(): List<String> = emptyList()
}

/** What the session draws on the ink layer (Phase 6), in screen pixels. */
sealed interface Ink {
    data class Point(val x: Double, val y: Double, val label: String?) : Ink
    /** `point #N`: the element's outline. */
    data class Outline(val rect: List<Double>, val label: String?) : Ink
    data class Circle(val x: Double, val y: Double, val r: Double) : Ink
    data class Arrow(val x1: Double, val y1: Double, val x2: Double, val y2: Double) : Ink
    data class Highlight(val rect: List<Double>) : Ink
    data object Clear : Ink
    /** `ink.draw` as the brain sent it; `params` are pixels of the frame `mapping` describes (the latest). */
    data class Draw(val draw: InkDraw, val mapping: Mapping?) : Ink
    /** Dry-run: where a line would have acted. */
    data class Planned(val gesture: Gesture) : Ink
}

/** The UI side. Every default is the safe one: show nothing, answer no. */
interface Hooks {
    fun label(label: String, detail: String?) {}
    fun say(text: String) {}
    fun task(update: TaskUpdated) {}
    fun error(code: String, message: String) {}
    fun ink(mark: Ink) {}
    /** A command line ran: `error` null when it went through (Phase 10's last-task record). */
    fun ran(line: String, error: String?) {}

    /**
     * The confirmation pill. `countdownS` is how long the user really has: the brain's countdown,
     * 10 s at most. After that, and on Stop, the session answers no and cancels this call, which
     * must take the pill down. Throwing (cannot show) is no.
     */
    suspend fun confirm(summary: String, countdownS: Double): Boolean = false

    /** The consent question: `all` recipients, `new` the ones not accepted before. Throwing is no. */
    suspend fun consent(all: List<String>, new: List<String>): Boolean = false

    /** The session is over (socket closed, refused, or ended). It is never reopened. */
    fun closed(reason: String) {}
}

// ---- voice (Phase 8) -------------------------------------------------------

/**
 * Speech to text on the phone. Two implementations: Android's on-device recogniser (the app's
 * Voice.kt) and the tests' fakes. Only text comes out: no audio ever leaves it.
 */
interface Recogniser {
    /** The phone can recognise speech on the device. False: voice is off. */
    fun available(): Boolean

    /**
     * Listens until `enough` completes (the user let go), the speaker stops, or a maximum, and
     * returns what was heard ("" for nothing). Cancelling closes the microphone. Throws [VoiceOff]
     * when it cannot listen.
     */
    suspend fun listen(enough: kotlinx.coroutines.Deferred<Unit>): String
}

/** Listening is not possible now; the message is a plain sentence for the user. */
/** Phase 12: `retry` is a passing trouble (the recogniser is busy): the listening loop waits and tries again. */
class VoiceOff(message: String, val retry: Boolean = false) : Exception(message)

// ---- transport -------------------------------------------------------------

sealed interface Incoming {
    data class Text(val text: String) : Incoming
    class Binary(val bytes: ByteArray) : Incoming
    data class Closed(val code: Int, val reason: String) : Incoming
}

interface Transport {
    val incoming: ReceiveChannel<Incoming>
    fun sendText(text: String): Boolean
    fun sendBinary(bytes: ByteArray): Boolean
    fun close(code: Int = 1000)
}

/**
 * The socket to the brain this app started. Rule 8: the address is always 127.0.0.1;
 * only the port is a parameter, and there is no host setting.
 */
class LoopbackTransport(port: Int, http: OkHttpClient = OkHttpClient()) : Transport {
    val url = "ws://127.0.0.1:$port$ENDPOINT_PATH"
    private val channel = Channel<Incoming>(Channel.UNLIMITED)
    override val incoming: ReceiveChannel<Incoming> = channel
    private val ws: WebSocket = http.newWebSocket(
        Request.Builder().url(url).build(),
        object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) { channel.trySend(Incoming.Text(text)) }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) { channel.trySend(Incoming.Binary(bytes.toByteArray())) }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
                channel.trySend(Incoming.Closed(code, reason)); channel.close()
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                channel.trySend(Incoming.Closed(code, reason)); channel.close()
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                channel.trySend(Incoming.Closed(-1, t.message ?: "connection failed")); channel.close()
            }
        },
    )

    override fun sendText(text: String) = ws.send(text)
    override fun sendBinary(bytes: ByteArray) = ws.send(bytes.toByteString())
    override fun close(code: Int) {
        ws.close(code, null)
        channel.trySend(Incoming.Closed(code, "closed by the client")); channel.close()
    }
}
