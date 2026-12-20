package freefall.android

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 2 spike: the brain runs inside the app. Speaks the few messages it needs by hand;
 * the real protocol code is :core's (phase 3).
 */
@RunWith(AndroidJUnit4::class)
class EmbeddedBrainTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var brain: PyObject
    private lateinit var token: String
    private var port = 0
    private val http = OkHttpClient()
    private val overrides = JSONObject()
        .put("provider", "fake:demo").put("decider", "fake").put("stt", "fake:search")
        .put("data_dir", context.cacheDir.resolve("brain-test").path).toString()

    @Before
    fun startBrain() {
        if (!Python.isStarted()) Python.start(AndroidPlatform(context))
        brain = Python.getInstance().getModule("android_brain")
        token = randomHex(32)
        port = brain.callAttr("start", token, overrides).toInt()
    }

    @After
    fun stopBrain() {
        brain.callAttr("stop")
    }

    @Test
    fun ownerSessionGetsCommandsForATypedTask() {
        val ws = Socket()
        val nonce = randomHex(16)
        ws.sendJson("session.create", null, sessionCreate(nonce, proof(APP_ROLE, nonce)))
        val created = ws.next()
        assertEquals("session.created", created.getString("type"))
        // Check the brain's proof before sending anything else.
        assertEquals(proof(BRAIN_ROLE, nonce), created.getJSONObject("data").getString("owner_proof"))
        val session = created.getJSONObject("data").getString("session")

        val jpeg = ByteArrayOutputStream().also {
            Bitmap.createBitmap(540, 1200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }
                .compress(Bitmap.CompressFormat.JPEG, 70, it)
        }.toByteArray()
        val header = ByteBuffer.allocate(13).put(1).putDouble(0.5).putInt(1).array()
        ws.ws.send((header + jpeg).toByteString())
        ws.sendJson("media.frame.meta", session, JSONObject().put("seq", 1).put("width", 540).put("height", 1200).put("display", 0).put("scale", 1))
        ws.sendJson("input.text.append", session, JSONObject().put("text", "show me a dry run"))

        var msg = ws.next()
        while (msg.getString("type") != "computer.commands") {
            assertTrue("brain error: $msg", msg.getString("type") != "error")
            msg = ws.next()
        }
        val cmds = msg.getJSONObject("data").getJSONArray("cmds")
        assertTrue(cmds.length() > 0)
        assertEquals("dry-run", cmds.getJSONObject(0).getString("mode"))
        ws.ws.close(1000, null)
    }

    @Test
    fun wrongProofIsClosed() {
        val ws = Socket()
        val nonce = randomHex(16)
        val wrongToken = randomHex(32)
        ws.sendJson("session.create", null, sessionCreate(nonce, proof(APP_ROLE, nonce, wrongToken)))
        assertEquals(1008, ws.closed.poll(15, TimeUnit.SECONDS))
        assertTrue("no message before the close", ws.messages.isEmpty())
    }

    @Test
    fun stopAndStartAgainServes() {
        brain.callAttr("stop")
        token = randomHex(32)
        port = brain.callAttr("start", token, overrides).toInt()
        val ws = Socket()
        val nonce = randomHex(16)
        ws.sendJson("session.create", null, sessionCreate(nonce, proof(APP_ROLE, nonce)))
        assertEquals("session.created", ws.next().getString("type"))
        ws.ws.close(1000, null)
    }

    /**
     * Name lookup, TLS and the certificate bundle on the device, through the providers' own httpx
     * client. No key is sent. It is the one test that leaves the machine, so it runs only when
     * asked: -Pandroid.testInstrumentationRunnerArguments.network=true
     */
    @Test
    fun keylessHttpsReachesTheDefaultProvider() {
        assumeTrue("not asked for", InstrumentationRegistry.getArguments().getString("network") == "true")
        val py = Python.getInstance()
        val scope = py.builtins.callAttr("dict")
        // Python here and not in android_brain.py, so the APK ships no test helper.
        py.builtins.callAttr(
            "exec",
            """
            import asyncio
            from freefall.providers import _http

            def status(url):
                async def get():
                    try:
                        return (await _http.client(url).get(url)).status_code
                    finally:
                        await _http.aclose_all()
                return asyncio.run(get())
            """.trimIndent(),
            scope,
        )
        val status = scope.callAttr("get", "status").call("https://openrouter.ai/api/v1/auth/key").toInt()
        android.util.Log.i("EmbeddedBrainTest", "keyless HTTPS status $status")
        assertTrue("status $status", status in 100..599)
    }

    private fun sessionCreate(nonce: String, proof: String) = JSONObject()
        .put("client", "freefall-android/0.1")
        .put("platform", "android")
        .put("displays", JSONArray().put(JSONObject().put("id", 0).put("width_pt", 1080).put("height_pt", 2400).put("scale", 1).put("origin", JSONArray().put(0).put(0))))
        .put("modes", JSONArray().put("dry-run"))
        .put("mode", "dry-run")
        .put("input_backend", "accessibility")
        .put("capabilities", JSONArray().put("ax.query"))
        .put("owner_nonce", nonce)
        .put("owner_proof", proof)

    private fun proof(role: String, nonce: String, key: String = token): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key.toByteArray(), "HmacSHA256")) }
        return mac.doFinal((role + nonce).toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private inner class Socket {
        val messages = LinkedBlockingQueue<JSONObject>()
        val closed = LinkedBlockingQueue<Int>()
        private var n = 0
        private val started = System.nanoTime()
        val ws: WebSocket = http.newWebSocket(
            Request.Builder().url("ws://127.0.0.1:$port/v1/session").build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) { messages.put(JSONObject(text)) }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {}
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { closed.put(code); webSocket.close(code, null) }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { closed.put(-1) }
            },
        )

        fun sendJson(type: String, session: String?, data: JSONObject) {
            val ts = (System.nanoTime() - started) / 1e9
            ws.send(JSONObject().put("type", type).put("id", "m${++n}").put("session", session ?: JSONObject.NULL).put("ts", ts).put("data", data).toString())
        }

        fun next(): JSONObject = messages.poll(30, TimeUnit.SECONDS) ?: error("no message from the brain within 30 s")
    }

    companion object {
        const val APP_ROLE = "freefall owner app\n"
        const val BRAIN_ROLE = "freefall owner brain\n"
        fun randomHex(bytes: Int) = ByteArray(bytes).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    }
}
