package freefall.core

import kotlin.coroutines.ContinuationInterceptor
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

data class SessionConfig(
    /** The token this app started its brain with (Phase 2: random for every start). */
    val ownerToken: String,
    /** The display in pixels. */
    val widthPx: Int,
    val heightPx: Int,
    /** Rule 1: Dry-run unless the user picks another mode. */
    val mode: Mode = Mode.DryRun,
    /** This app scope: the target's label. Null in Whole phone scope. */
    val targetApp: String? = null,
    val driveConsent: Boolean = false,
    val client: String = CLIENT_NAME,
    /** Phase 11: a finger held down with no line for this long is let go (the app passes `Tuning.HELD_MAX_MS`). */
    val heldMaxMs: Long = 60_000,
)

/** `start` failed: the brain did not prove the token, or the user said no. Nothing was captured. */
class SessionRefused(message: String) : Exception(message)

/** `hold mouse` and `release mouse` as Lines.kt names them; the only hold and release on Android. */
private const val MOUSE = "mouse_left"

/** An allowed step waits at most this long for a picture from after its question ([Session.confirm]): time for two slow looks. */
internal const val AFTER_QUESTION_MS = 3_000L

const val NOT_OURS = "brain not verified: it did not prove it is the brain this app started, so nothing was sent"

/**
 * One session with the brain, single-use: `start`, then `captureOnce` and `sendText` while
 * a task runs, `stop` for the user's Stop, `close` at the end. Mode, scope and target are
 * fixed; to change one, close and create another.
 *
 * All state lives on one thread: the scope's dispatcher limited to one coroutine at a time.
 * Commands run in their own coroutine, so Stop, a Paused or Listening label and a closed
 * socket are handled while one runs (a `wait` is a cancellable delay).
 */
class Session(
    private val cfg: SessionConfig,
    private val transport: Transport,
    private val capture: Capture,
    private val ax: Accessibility,
    private val input: Input,
    private val hooks: Hooks,
    private val consentStore: ConsentStore,
    scope: CoroutineScope,
    /** A self-hosted vendor's base URL as the brain reads it (Phase 7 config), for the consent names. */
    private val baseUrl: (String) -> String? = { null },
) {
    private val confined = (scope.coroutineContext[ContinuationInterceptor] as CoroutineDispatcher).limitedParallelism(1)
    private val job = SupervisorJob(scope.coroutineContext[Job])
    private val ss = CoroutineScope(scope.coroutineContext + job + confined)
    private val t0 = System.nanoTime()
    private var ids = 0L
    private var used = false
    private var consented = false
    private var closed = false
    var session: String? = null; private set
    /** Stop: until the next request every command is refused and no frame is sent. */
    var stopped = false; private set
    private var seq = 0L
    private val frames = ArrayDeque<Pair<Long, Mapping>>()
    private data class Table(val id: String, val elements: List<AxElement>, val mapping: Mapping)
    private val tables = ArrayDeque<Table>()
    private var lastTable: Pair<List<AxElement>, Mapping>? = null
    private var tableSerial = 0
    private val queue = ArrayDeque<WireCommand>()
    private var worker: Job? = null
    /** Phase 11: lets a held finger go when no line came for [SessionConfig.heldMaxMs]. */
    private var watchdog: Job? = null
    /** The remembered point (the last `move` or tap, in screen pixels): where `hold mouse` puts the finger down. */
    private var aim: Pair<Double, Double>? = null
    private val pendingConfirms = MutableStateFlow(0)
    /** When the look of the last picture sent began ([now]). */
    private val looked = MutableStateFlow(-1.0)
    /** Parent of the confirmation questions still up, so Stop can answer them all with no. */
    private var asking: Job = SupervisorJob(job)

    private fun now() = (System.nanoTime() - t0) / 1e9

    private fun <T> send(type: String, s: KSerializer<T>, data: T) {
        transport.sendText(envelope(type, "m${++ids}", session, now(), s, data))
    }

    /** Create the session, check the brain's proof, then ask consent. Returns what the brain said. */
    suspend fun start(timeoutMs: Long = 10_000): SessionCreated = withContext(confined) {
        check(!used) { "a session is single-use" }
        used = true
        val nonce = Owner.nonce()
        val target = cfg.targetApp
        send(
            "session.create", SessionCreate.serializer(),
            SessionCreate(
                client = cfg.client, platform = PLATFORM,
                displays = listOf(Display(widthPt = cfg.widthPx, heightPt = cfg.heightPx)),
                modes = listOf(Mode.DryRun, cfg.mode).distinct(), mode = cfg.mode,
                inputBackend = if (cfg.mode.postsNothing) "dry-run" else input.name,
                capabilities = listOf("ax.query", "ax.elements"),
                targetApp = target, capture = target?.let { "app" },
                driveConsent = if (cfg.mode == Mode.Drive) cfg.driveConsent else null,
                ownerNonce = nonce, ownerProof = Owner.proof(cfg.ownerToken, OWNER_APP_ROLE, nonce),
            ),
        )
        // Until the brain proves the token nothing it sends is acted on: only session.created is read.
        val created = withTimeoutOrNull(timeoutMs) {
            for (m in transport.incoming) {
                if (m is Incoming.Closed) return@withTimeoutOrNull null
                val e = (m as? Incoming.Text)?.let { runCatching { BrainEvent.parse(it.text) }.getOrNull() }
                if (e is BrainEvent.Created) return@withTimeoutOrNull e.v
            }
            null
        }
        if (created == null || !Owner.matches(created.ownerProof, Owner.proof(cfg.ownerToken, OWNER_BRAIN_ROLE, nonce))) {
            end(NOT_OURS)
            throw SessionRefused(NOT_OURS)
        }
        session = created.session
        ss.launch { readLoop() }
        // Rule 3: nothing is captured before this yes.
        if (!consent(recipients(created, baseUrl), consentStore) { all, new -> hooks.consent(all, new) }) {
            end("no consent")
            throw SessionRefused("no screen sent: you did not accept")
        }
        consented = true
        created
    }

    /**
     * A typed task, or recognised speech with `spoken = true`. Clears a Stop. Phase 12: `memory` (the user's last
     * messages, [Remembered.text]) goes first with `memory.set`, so the brain plans with it; null sends none.
     */
    suspend fun sendText(text: String, spoken: Boolean = false, memory: String? = null) = withContext(confined) {
        check(consented && !closed) { "no open session" }
        stopped = false
        if (memory != null) send("memory.set", MemorySet.serializer(), MemorySet(memory.takeLast(Remembered.MAX_CHARS)))
        send("input.text.append", InputTextAppend.serializer(), InputTextAppend(text, spoken.takeIf { it }))
    }

    /** Phase 12: Forget while a session is open: "" clears the brain's copy at once. Nothing when no session is open. */
    suspend fun setMemory(text: String) = withContext(confined) {
        if (consented && !closed) send("memory.set", MemorySet.serializer(), MemorySet(text.takeLast(Remembered.MAX_CHARS)))
    }

    /**
     * Capture and send one frame, then its element table. Returns whether a frame
     * went out. Phase 4 calls it on screen changes and on a heartbeat while a task runs,
     * from one loop: two captures at once could send their frames out of order.
     */
    suspend fun captureOnce(): Boolean = withContext(confined) {
        if (!consented || closed || stopped) return@withContext false
        // Stamped before the grab (session.rs). The brain drops a `captured` later than the
        // frame's own ts, and counts a frame as showing an input only when it was taken
        // at or after the input's `at`.
        val captured = now()
        val frame = capture.grab() ?: return@withContext false
        val m = Mapping(frame.region, frame.width, frame.height)
        val table = try {
            elementTable(ax.tree(), m)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // This app: no tree, no frame: a frame without its table could show what the table would have dropped.
            // Whole phone has nothing to drop: the model then works from the picture alone.
            if (cfg.targetApp != null) return@withContext false
            null
        }
        // Stop or the end came while the screen was being read: this frame stays here.
        if (closed || stopped) return@withContext false
        val s = ++seq
        transport.sendBinary(mediaFrame(MEDIA_SCREEN_FRAME, now(), s, frame.jpeg))
        val bound = cfg.targetApp != null
        send(
            "media.frame.meta", FrameMeta.serializer(),
            FrameMeta(
                seq = s, width = frame.width, height = frame.height, scale = frame.width / frame.region[2],
                region = frame.region.takeIf { bound }, windows = frame.windows.takeIf { bound }, captured = captured,
            ),
        )
        frames.addLast(s to m)
        while (frames.size > KEEP_FRAMES) frames.removeFirst()
        if (table != null) sendTable(s, m, table)
        looked.value = captured
        true
    }

    private fun sendTable(s: Long, m: Mapping, built: Pair<List<Listed>, Boolean>) {
        val elements = built.first.map { it.element }
        val size = listOf(m.frameW, m.frameH)
        val last = tables.lastOrNull()
        if (last != null && lastTable == (elements to m)) {
            send("ax.elements", AxElements.serializer(), AxElements(last.id, s, size, unchanged = true))
            return
        }
        val id = "t${++tableSerial}"
        tables.addLast(Table(id, elements, m))
        while (tables.size > KEEP_TABLES) tables.removeFirst()
        lastTable = elements to m
        send("ax.elements", AxElements.serializer(), AxElements(id, s, size, elements, built.second.takeIf { it }))
    }

    /** The user's Stop (button, double Volume Down, a spoken "stop"). */
    suspend fun stop() = withContext(confined) {
        stopped = true
        // Rule 8: a brain that has not proved the token is told nothing, not even a Stop.
        if (session == null || closed) return@withContext
        drop(NackScope.Escape, letGo())
        // Rule 6: a question still up is answered no, and its pill comes down (the hook is cancelled).
        // One that arrives meanwhile goes under the new parent and is answered no at once.
        val up = asking
        asking = SupervisorJob(job)
        up.cancelAndJoin()
    }

    /** End the session; it cannot be reopened. */
    suspend fun close() = withContext(confined) {
        if (!closed && session != null) letGo()
        end("closed by the client")
    }

    /**
     * Rule 7: no command runs any more and a finger held down is let go where it went down (the
     * Input's own clean-up, bounded). It runs although Stop refuses every command. What was let go.
     */
    private suspend fun letGo(): List<String> {
        watchdog?.cancelAndJoin()
        worker?.cancelAndJoin()
        return input.letGo()
    }

    private fun end(reason: String) {
        if (closed) return
        closed = true
        queue.clear()
        transport.close()
        hooks.closed(reason)
        job.cancel()
    }

    // ---- from the brain ----------------------------------------------------

    private suspend fun readLoop() {
        for (m in transport.incoming) {
            when (m) {
                is Incoming.Text -> runCatching { BrainEvent.parse(m.text) }.getOrNull()?.let { handle(it) }
                is Incoming.Binary -> {} // agent voice: not announced, not expected
                is Incoming.Closed -> break
            }
        }
        letGo()
        end("the brain closed the session")
    }

    private suspend fun handle(e: BrainEvent) {
        when (e) {
            is BrainEvent.Created -> {}
            is BrainEvent.Label -> {
                // The task ended: what is left never runs, silently. Rule 7: a finger still down is let go
                // where it went down (the brain: "Listening tells clients to drop pending commands and
                // release held input"). It is down here when the phone refused the brain's own move back,
                // or when that let-go came too late and is dropped here with the queue.
                if (e.v.label == "Paused" || e.v.label == "Listening") {
                    worker?.cancel()
                    queue.clear()
                    letGo()
                }
                hooks.label(e.v.label, e.v.detail)
            }
            is BrainEvent.Cmds -> {
                queue.addAll(e.v.cmds)
                if (worker?.isActive != true) worker = ss.launch { runQueue() }
            }
            is BrainEvent.Confirm -> ss.launch(asking) { confirm(e.v) }
            is BrainEvent.Ink -> hooks.ink(Ink.Draw(e.v, frames.lastOrNull()?.second))
            is BrainEvent.Said -> hooks.say(e.v.text)
            is BrainEvent.Task -> hooks.task(e.v)
            is BrainEvent.Error -> hooks.error(e.v.code, e.v.message)
            is BrainEvent.Query -> ss.launch { answerQuery(e.v) }
        }
    }

    /**
     * Rule 6: only an answer the user gave in time approves. No answer in time, a question
     * that cannot be shown, and Stop are all a no. The hook is told how long the user really has.
     *
     * A yes goes out behind the first picture looked at after the answer. The question's own window is a black hole
     * in every picture taken while it was up, and the brain compares the spot of a tap with its newest picture: with
     * that one it refused each allowed tap under the question as `stale_target`, and asked again without end.
     */
    private suspend fun confirm(r: ConfirmRequest) {
        pendingConfirms.value++
        var approved = false
        try {
            val waitMs = min((r.countdownS * 1000).toLong(), CONFIRM_MAX_WAIT_MS).coerceAtLeast(0)
            val yes = !stopped && (withTimeoutOrNull(waitMs) { yesOrNo { hooks.confirm(r.summary, waitMs / 1000.0) } } ?: false)
            if (yes) now().let { t -> withTimeoutOrNull(AFTER_QUESTION_MS) { looked.first { it >= t } } }
            approved = yes && !stopped
        } finally {
            pendingConfirms.value--
            // Also when Stop cancelled the question: the brain gets its no at once.
            if (!closed) send("confirm.reply", ConfirmReply.serializer(), ConfirmReply(r.confirmId, approved))
        }
    }

    /** Only the bound target's elements; without a target, before a frame or after Stop, nothing (session.rs). */
    private suspend fun answerQuery(q: AxQuery) {
        val m = frames.lastOrNull()?.second?.takeIf { cfg.targetApp != null && !stopped }
        val elements = if (m == null) emptyList() else try {
            elementTable(ax.tree(), m).first.map { it.element }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        send("ax.result", AxResult.serializer(), AxResult(q.queryId, cfg.targetApp, elements, m?.let { listOf(it.frameW, it.frameH) }))
    }

    // ---- commands ------------------------------------------------------------

    private suspend fun runQueue() {
        // A line came: the watchdog stands down, or, when it is already letting go, this waits for it (it then drops these lines too).
        watchdog?.cancelAndJoin()
        while (queue.isNotEmpty()) {
            val c = queue.first()
            val had = input.held
            val result = try {
                execute(c)
            } catch (_: UserInterrupted) {
                drop(NackScope.UserInput, had - input.held.toSet())
                return
            }
            queue.removeFirst()
            hooks.ran(c.line, if (result.ok) null else result.error)
            send("computer.command.results", CommandResults.serializer(), CommandResults(listOf(result)))
        }
        // A finger is down and no line comes: let it go. The brain is told with a nack, which ends its run.
        // ponytail: `user-input` is the nearest scope the protocol has; a `timeout` scope would need the brain and the schema.
        if (input.held.isNotEmpty()) watchdog = ss.launch {
            delay(cfg.heldMaxMs)
            withContext(NonCancellable) { drop(NackScope.UserInput, input.letGo()) }
        }
    }

    /** Empty the queue, the running command included: nack, then fail each one. */
    private fun drop(scope: NackScope, released: List<String> = emptyList()) {
        val dropped = queue.map { it.cmdId }
        val why = "bad_command: interrupted by the user"
        queue.forEach { hooks.ran(it.line, why) }
        queue.clear()
        send("computer.input.nack", InputNack.serializer(), InputNack(scope, dropped, released))
        if (dropped.isEmpty()) return
        val at = now()
        send(
            "computer.command.results", CommandResults.serializer(),
            CommandResults(dropped.map { CommandResult(it, false, at, error = why) }),
        )
    }

    private suspend fun execute(c: WireCommand): CommandResult = try {
        val observed = run(c)
        // `at` is when the input had been posted, so it is read after the command ran (session.rs):
        // a frame captured while the gesture was still on its way must not count as showing it.
        CommandResult(c.cmdId, true, now(), observed = observed)
    } catch (e: CancellationException) {
        throw e
    } catch (e: UserInterrupted) {
        throw e
    } catch (e: Failed) {
        CommandResult(c.cmdId, false, now(), error = e.error)
    } catch (e: DeviceError) {
        CommandResult(c.cmdId, false, now(), error = e.error)
    } catch (e: BadLine) {
        CommandResult(c.cmdId, false, now(), error = "bad_command: ${e.message}")
    } catch (e: Exception) {
        CommandResult(c.cmdId, false, now(), error = "bad_command: ${e.message ?: e.javaClass.simpleName}")
    }

    private class Failed(val error: String) : Exception(error)
    private fun fail(error: String): Nothing = throw Failed(error)
    private fun via(v: String, more: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) = buildJsonObject { put("via", v); more() }
    private fun planned(step: String, more: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) =
        via("dry-run") { putJsonArray("planned") { add(kotlinx.serialization.json.JsonPrimitive(step)) }; more() }

    private suspend fun run(c: WireCommand): JsonObject {
        if (stopped) fail("bad_command: stopped by the user")
        val line = parseLine(c.line)
        val down = input.held.isNotEmpty() // only in Drive (Phase 11)
        when (line) {
            is Line.NoInput -> return via("noop")
            // No finger down: the point is remembered for `hold mouse`, nothing is touched. One that cannot be mapped is forgotten.
            is Line.Move -> if (!down) {
                aim = try { screenPoint(mapping(c), line.x, line.y) } catch (_: Failed) { null }
                return via("noop")
            }
            is Line.Wait -> { delay(line.ms); return via("noop") }
            else -> if (line.isShow) return show(c, line)
        }
        // Rule 7's backstop: with a finger down nothing else acts (the brain's own let-go is a move, then a release).
        if (down && line !is Line.Move && line !is Line.Release) fail("bad_command: a finger is down, release mouse first")
        if ((line is Line.Hold && line.key != MOUSE) || (line is Line.Release && line.key != MOUSE)) {
            fail("bad_command: only hold mouse and release mouse are on Android")
        }
        checkMode(cfg.mode, c.mode, cfg.driveConsent, cfg.targetApp != null)
        val gesture = when (line) {
            is Line.PressElement, is Line.FocusElement, is Line.TypeElement -> return runElement(c, line)
            is Line.Open -> open(line.target)
            is Line.Press -> Gesture.PressKey(androidKey(line.keys) ?: fail("bad_command: no key ${line.keys.joinToString("+")} on Android"))
            is Line.Type -> Gesture.TypeText(line.text)
            is Line.Hold -> aim?.let { Gesture.Hold(it.first, it.second) } ?: fail("bad_command: hold mouse needs a move or a tap first")
            is Line.Release -> Gesture.Release
            is Line.Move -> screenPoint(mapping(c), line.x, line.y).let { Gesture.Move(it.first, it.second) }
            else -> pointer(c, line)
        }
        if (cfg.mode == Mode.Background && gesture is Gesture.Drag) fail("bad_command: drag needs Drive mode")
        if (cfg.mode == Mode.Background && (gesture is Gesture.Hold || gesture is Gesture.Release)) fail("bad_command: hold and release need Drive mode")
        if (gesture is Gesture.Release && !down) return via("noop")
        if (cfg.mode == Mode.DryRun) {
            hooks.ink(Ink.Planned(gesture))
            return planned(gesture.describe())
        }
        pendingConfirms.first { it == 0 } // no gesture while a confirmation is up
        return via(input.perform(gesture, cfg.mode))
    }

    private fun mapping(c: WireCommand): Mapping {
        val s = c.frameSeq ?: c.seq ?: fail("no_frame_mapping")
        return frames.firstOrNull { it.first == s }?.second ?: fail("no_frame_mapping")
    }

    private fun screenPoint(m: Mapping, px: Int, py: Int): Pair<Double, Double> {
        if (!m.inside(px, py)) fail("bad_command: point outside the frame")
        return m.toScreenX(px) to m.toScreenY(py)
    }

    private fun pointer(c: WireCommand, line: Line): Gesture {
        val m = mapping(c)
        // A tap's point (a drag's end) is remembered like a move's: `hold mouse` may follow it.
        fun x(px: Int, py: Int) = screenPoint(m, px, py).also { aim = it }
        return when (line) {
            is Line.Click -> {
                val (sx, sy) = x(line.x, line.y)
                when {
                    line.button == Button.Middle -> fail("bad_command: no middle button on Android")
                    line.button == Button.Right -> Gesture.LongPress(sx, sy)
                    line.count >= 2 -> Gesture.DoubleTap(sx, sy)
                    else -> Gesture.Tap(sx, sy)
                }
            }
            is Line.Double -> x(line.x, line.y).let { Gesture.DoubleTap(it.first, it.second) }
            is Line.Drag -> {
                val (a, b) = x(line.x1, line.y1)
                val (p, q) = x(line.x2, line.y2)
                Gesture.Drag(a, b, p, q)
            }
            // The model writes the amount in frame pixels; the phone scrolls in screen pixels.
            is Line.Scroll -> screenPoint(m, line.x, line.y).let {
                Gesture.Scroll(it.first, it.second, Math.round(line.dx * m.region[2] / m.frameW).toInt(), Math.round(line.dy * m.region[3] / m.frameH).toInt())
            }
            else -> fail("bad_command: unsupported line")
        }
    }

    /** `open "App"` or `open "https://…"`. In This app scope only the target itself. */
    private fun open(name: String): Gesture {
        val scheme = Regex("^([A-Za-z][A-Za-z0-9+.-]*):").find(name.trim())?.groupValues?.get(1)?.lowercase()
        if (scheme != null && scheme != "http" && scheme != "https") fail("bad_command: open takes an app name or an http or https link")
        val target = cfg.targetApp
        if (target != null && (scheme != null || !name.trim().equals(target.trim(), ignoreCase = true))) fail("off_target_app")
        return Gesture.Open(name.trim())
    }

    /** `#N` lines: the element is read again and must match the table (session.rs `run_element`). */
    private suspend fun runElement(c: WireCommand, line: Line): JsonObject {
        val r = c.element ?: fail("bad_command: element line without a table")
        val n = line.elementN!!
        if (n != r.n) fail("bad_command: element id differs from the table reference")
        val was = tables.firstOrNull { it.id == r.table }?.elements?.firstOrNull { it.n == n } ?: fail("stale_target")
        val m = frames.lastOrNull()?.second ?: fail("no_frame_mapping")
        // A screen that cannot be read again is like one that changed: the brain then looks again and does not end the task.
        val tree = try {
            ax.tree()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            fail("stale_target")
        }
        val current = elementTable(tree, m).first.firstOrNull { sameElement(it.element, was) } ?: fail("stale_target")
        val (action, text) = when (line) {
            is Line.PressElement -> AxAction.Press to null
            is Line.FocusElement -> AxAction.Focus to null
            is Line.TypeElement -> AxAction.Insert to line.text
            else -> fail("bad_command: unsupported line")
        }
        // On a phone the target is on screen, so Background may focus (no background_focus).
        if (current.element.enabled == false && action != AxAction.Focus) fail("element_disabled")
        val readBack: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {
            put("element", buildJsonObject {
                put("role", current.element.role)
                current.element.title?.let { put("title", it) }
                current.element.label?.let { put("label", it) }
            })
        }
        if (cfg.mode == Mode.DryRun) {
            val e = current.element
            hooks.ink(Ink.Planned(Gesture.Tap(m.toScreenX(e.x + e.w / 2), m.toScreenY(e.y + e.h / 2))))
            return planned("ax ${action.name.lowercase()} #$n", readBack)
        }
        pendingConfirms.first { it == 0 }
        return via(ax.act(current.node, action, text), readBack)
    }

    /** Show lines: drawn in every mode, answered `overlay`. */
    private fun show(c: WireCommand, line: Line): JsonObject {
        val mark = when (line) {
            Line.Clear -> Ink.Clear
            is Line.PointElement -> {
                val t = c.element?.let { r -> tables.firstOrNull { it.id == r.table } } ?: fail("stale_target")
                val e = t.elements.firstOrNull { it.n == line.n } ?: fail("stale_target")
                val m = t.mapping
                Ink.Outline(listOf(m.toScreenX(e.x), m.toScreenY(e.y), e.w * m.region[2] / m.frameW, e.h * m.region[3] / m.frameH), line.label)
            }
            else -> {
                val m = mapping(c)
                fun at(px: Int, py: Int) = if (m.inside(px, py)) m.toScreenX(px) to m.toScreenY(py) else fail("bad_command: point outside the frame")
                val sx = m.region[2] / m.frameW
                when (line) {
                    is Line.Point -> at(line.x, line.y).let { Ink.Point(it.first, it.second, line.label) }
                    is Line.Circle -> at(line.x, line.y).let { Ink.Circle(it.first, it.second, line.r * sx) }
                    is Line.Arrow -> { val (a, b) = at(line.x1, line.y1); val (p, q) = at(line.x2, line.y2); Ink.Arrow(a, b, p, q) }
                    is Line.Highlight -> at(line.x, line.y).let { Ink.Highlight(listOf(it.first, it.second, line.w * sx, line.h * m.region[3] / m.frameH)) }
                    else -> fail("bad_command: unsupported line")
                }
            }
        }
        hooks.ink(mark)
        return via("overlay")
    }
}

/**
 * May a line that acts run? (safety.rs `check_mode`.) Rule 2: Guide never acts; Background
 * needs a target; Drive needs consent. Throws the error sent back.
 */
fun checkMode(session: Mode, command: Mode?, driveConsent: Boolean, bound: Boolean) {
    if (command != null && command != session) throw DeviceError("bad_command: mode ${command.wire} in a ${session.wire} session")
    when (session) {
        Mode.DryRun -> {}
        Mode.Guide -> throw DeviceError("bad_command: guide mode never acts")
        Mode.Background -> if (!bound) throw DeviceError("no_target_app")
        Mode.Drive -> if (!driveConsent) throw DeviceError("bad_command: drive needs consent")
    }
}
