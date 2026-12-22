package freefall.android

import android.app.UiAutomation
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.test.platform.app.InstrumentationRegistry
import freefall.core.AxNode
import freefall.core.Frame
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.runBlocking

/**
 * The device side of the instrumented tests. The UiAutomation is taken once, here, with
 * FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES: any later call with other flags would replace the
 * connection and suspend the service again.
 */
object Device {
    const val FIXTURE = "freefall.fixture"
    const val COVER = "freefall.fixture.cover"
    const val FIXTURE_COLOR = 0xFF2E6FD8.toInt()   // FixtureActivity's colours and cover window
    const val COVER_COLOR = 0xFFE0209A.toInt()
    const val PASSWORD_COLOR = 0xFFFFE000.toInt() // the password field's, with `yellow_password` or `moving_password`
    const val REVEALED = "hunter2"                 // the text the `revealed_password` field shows
    val COVER_RECT = Rect(540, 1300, 540 + 480, 1300 + 700)
    private const val SERVICE = "freefall.android/freefall.android.FreefallService"

    /** How a task's record starts: the app's name and version. */
    val APP: String by lazy {
        "Freefall " + InstrumentationRegistry.getInstrumentation().targetContext.run { packageManager.getPackageInfo(packageName, 0).versionName }
    }

    val automation: UiAutomation by lazy {
        InstrumentationRegistry.getInstrumentation().getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    }

    fun shell(cmd: String): String =
        automation.executeShellCommand(cmd).let { pfd -> android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString() } }

    private var savedSettings: Pair<String, String>? = null

    /** Turns the service on (am instrument may have turned it off) and waits until it has connected. */
    fun service(): FreefallService = connect().also { it.consentStore = Forgetful }

    /** Remembers no consent, so a test's yes never reaches the app's stored settings (AppShellTest sets the real one). */
    object Forgetful : freefall.core.ConsentStore {
        override fun accepted(): Set<String>? = null
        override fun remember(names: Set<String>) {}
    }

    private fun connect(): FreefallService {
        FreefallService.connected.value?.let { if (enabled()) return it }
        if (savedSettings == null) {
            savedSettings = shell("settings get secure enabled_accessibility_services").trim() to
                shell("settings get secure accessibility_enabled").trim()
        }
        shell("settings put secure enabled_accessibility_services $SERVICE")
        shell("settings put secure accessibility_enabled 1")
        return waitFor("service connected", 30_000) { FreefallService.connected.value }
    }

    /** Clears what the app stores (settings, consent, keys); for phase 7 tests' finally. */
    fun clearAppData(ctx: android.content.Context) {
        ctx.getSharedPreferences(Settings.PREFS, 0).edit().clear().commit()
        java.io.File(ctx.noBackupFilesDir, "keys").deleteRecursively()
    }

    private fun enabled() = shell("settings get secure enabled_accessibility_services").contains(SERVICE)

    /** Puts the two settings back as they were before the first [service] call. */
    fun restoreSettings() {
        val (services, on) = savedSettings ?: return
        if (services == "null" || services.isEmpty()) shell("settings delete secure enabled_accessibility_services")
        else shell("settings put secure enabled_accessibility_services $services")
        if (on == "null") shell("settings delete secure accessibility_enabled") else shell("settings put secure accessibility_enabled $on")
        savedSettings = null
    }

    /** Starts the fixture (or the cover, or this app) in front; extras as `--ez name true`. */
    fun start(pkg: String, vararg extras: String) {
        val activity = if (pkg == "freefall.android") "freefall.android/.MainActivity" else "$pkg/freefall.fixture.FixtureActivity"
        // -S force-stops the package first; never for this app, whose process runs the test.
        val stop = if (pkg == "freefall.android") "" else "-S "
        shell("am start -W $stop-n $activity " + extras.joinToString(" ") { "--ez $it true" })
    }

    fun home() = shell("input keyevent KEYCODE_HOME")

    /** The fixture is the target, its window is listed and its tree shows the button. */
    fun waitFixtureInFront(s: FreefallService, pkg: String = FIXTURE): Target = waitFor("$pkg in front", 20_000) {
        s.frontTarget()?.takeIf { it.pkg == pkg && treeOf(s, it).any { n -> n.title.equals("Search", ignoreCase = true) && n.role == "button" } }
    }

    /** Every node of t's windows, flat (Screen.tree walks only what the last frame drew). */
    fun treeOf(s: FreefallService, t: Target): List<AxNode> = runCatching {
        s.readWindows().orEmpty().filter { it.pkg == t.pkg }.map { readTree(it.root!!, t.pkg, mutableListOf()) }.flatMap { flatten(it) }
    }.getOrDefault(emptyList())

    fun flatten(n: AxNode): List<AxNode> = listOf(n) + n.children.flatMap(::flatten)

    fun <T : Any> waitFor(what: String, ms: Long, get: () -> T?): T {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            runCatching(get).getOrNull()?.let { return it }
            Thread.sleep(100)
        }
        throw AssertionError("timed out after $ms ms waiting for: $what")
    }

    /** Grab until a frame comes (a refusal for "too soon" or a moving screen gives null). */
    fun grabFrame(sc: Screen, ms: Long = 15_000): Frame = waitFor("a frame", ms) { runBlocking { sc.grab() } }

    // ---- overlays -------------------------------------------------------------------------

    /** Adds a TYPE_ACCESSIBILITY_OVERLAY window of solid `color` at `r` from the service; returns its view. */
    fun addOverlay(s: FreefallService, r: Rect, color: Int, touchable: Boolean = true): View {
        var v: View? = null
        onMain {
            v = View(s).apply { setBackgroundColor(color); contentDescription = "own overlay" }
            val lp = WindowManager.LayoutParams(
                r.width(), r.height(), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
                PixelFormat.OPAQUE,
            ).apply { gravity = Gravity.TOP or Gravity.START; x = r.left; y = r.top }
            s.getSystemService(WindowManager::class.java).addView(v, lp)
        }
        return v!!
    }

    fun removeOverlay(s: FreefallService, v: View) = onMain { s.getSystemService(WindowManager::class.java).removeView(v) }

    fun onMain(block: () -> Unit) {
        val done = CountDownLatch(1)
        var error: Throwable? = null
        Handler(Looper.getMainLooper()).post { try { block() } catch (t: Throwable) { error = t } finally { done.countDown() } }
        done.await()
        error?.let { throw it }
    }

    // ---- pixels ---------------------------------------------------------------------------

    class Picture(val bitmap: Bitmap, val frame: Frame) {
        private val sx = frame.width / frame.region[2]
        private val sy = frame.height / frame.region[3]

        /** The colours inside screen rect `r`, inset by `inset` screen pixels (JPEG and scaling blur edges). */
        fun colours(r: Rect, inset: Int = 12): List<Int> {
            val x0 = ((r.left + inset) * sx).toInt(); val x1 = ((r.right - inset) * sx).toInt()
            val y0 = ((r.top + inset) * sy).toInt(); val y1 = ((r.bottom - inset) * sy).toInt()
            val out = ArrayList<Int>()
            for (y in y0.coerceAtLeast(0) until y1.coerceAtMost(bitmap.height) step 2)
                for (x in x0.coerceAtLeast(0) until x1.coerceAtMost(bitmap.width) step 2) out += bitmap.getPixel(x, y)
            return out
        }

        fun allBlack(r: Rect) = colours(r).all(::black)
        fun anyNear(r: Rect, c: Int) = colours(r).any { near(it, c) }
        fun count(c: Int) = colours(Rect(0, 0, frame.region[2].toInt(), frame.region[3].toInt()), 0).count { near(it, c) }
    }

    fun picture(f: Frame) = Picture(BitmapFactory.decodeByteArray(f.jpeg, 0, f.jpeg.size), f)

    fun black(c: Int) = Color.red(c) < 40 && Color.green(c) < 40 && Color.blue(c) < 40
    fun near(c: Int, want: Int, tol: Int = 40) =
        kotlin.math.abs(Color.red(c) - Color.red(want)) < tol && kotlin.math.abs(Color.green(c) - Color.green(want)) < tol &&
            kotlin.math.abs(Color.blue(c) - Color.blue(want)) < tol
}
