package freefall.android

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import freefall.core.Mode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Phase 7: the app's own screen. First the disclosure, which the user must agree to (nothing is
 * ticked for them); until then nothing else shows and the bubble stays hidden. Then the service's
 * state, the model and its key ("Models": the brain's missing-key message sends the user there),
 * the task box's defaults and Drive.
 *
 * No setting turns confirmations off, names a brain, host or port (rule 8), or turns logging on.
 * The model never sees this screen (rules 5 and 9: Seeing.kt and Acting.kt leave out this app's windows).
 */
class MainActivity : Activity() {
    companion object {
        /** The bubble takes tasks over any other screen, not over this one (FreefallService.OWN_SCREEN). */
        internal const val SERVICE_ON = "Freefall's service is on. To give a task, go to the home screen or the app you want help with, then tap the Freefall bubble."
        private const val MIC_REQUEST = 1
        /** Phase 12: shown the first time Keep listening is turned on; it goes on only with the yes. */
        internal const val LISTEN_TEXT = "While the screen is on and unlocked, the microphone stays open and your phone turns speech into text. Android shows its microphone dot. No sound leaves the phone. Only what you say to Freefall, with your word, becomes a task and goes to your model provider, together with the last 10 things you asked it. Typed tasks are remembered too. Everything else is dropped after a few seconds and never saved. Anyone the microphone hears can give a task with your word, so risky steps still ask on the screen, by touch. Listening uses more battery."
        internal const val TRY_IDLE = "Try your words: say something while this screen shows. Nothing you say here starts a task or adds to one. Your stop word still stops a running task."
        internal const val MIC_REFUSED = "The microphone is not allowed, so holding the bubble does nothing. If the button below brings no question from Android, allow the microphone in Android's settings: Apps, Freefall, Permissions."
    }

    private lateinit var settings: Settings
    private lateinit var keys: Keys
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // Kept for tests.
    internal var agree: Button? = null; private set
    internal var status: TextView? = null; private set
    internal var keyField: EditText? = null; private set
    internal var keyState: TextView? = null; private set
    internal var saveKey: Button? = null; private set
    internal var removeKey: Button? = null; private set
    internal var driveSwitch: Switch? = null; private set
    internal var micState: TextView? = null; private set
    internal var askMic: Button? = null; private set
    internal var recognition: TextView? = null; private set
    internal var speakSwitch: Switch? = null; private set
    internal var voiceNote: TextView? = null; private set
    internal var lastTask: TextView? = null; private set
    internal var listenSwitch: Switch? = null; private set
    internal var listenConsent: View? = null; private set
    internal var listenYes: Button? = null; private set
    internal var workWord: EditText? = null; private set
    internal var stopWord: EditText? = null; private set
    internal var saveWords: Button? = null; private set
    internal var wordsNote: TextView? = null; private set
    internal var tryLine: TextView? = null; private set
    internal var remembered: TextView? = null; private set
    internal var forget: Button? = null; private set
    internal val providers = mutableMapOf<String, RadioButton>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        keys = Keys(this)
        if (settings.disclosureAccepted) showSettings() else showDisclosure()
        // Edge to edge, the status bar lies on the page's own background: dark icons on the light theme.
        // After the page is set: before that the window has no decor view, and asking for the controller throws.
        if (!resources.configuration.isNightModeActive) window.insetsController?.setSystemBarsAppearance(
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // ---- views ------------------------------------------------------------------------------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(words: String, sp: Float = 16f, bold: Boolean = false) = TextView(this).apply {
        text = words
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(6), 0, dp(6))
    }

    private fun heading(words: String) = text(words, 20f, bold = true).apply { setPadding(0, dp(20), 0, dp(4)); isAccessibilityHeading = true }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; minHeight = dp(Tuning.TOUCH_DP)
        setOnClickListener { onClick() }
    }

    private fun radio(label: String) = RadioButton(this).apply { text = label; minHeight = dp(Tuning.TOUCH_DP); id = View.generateViewId() }

    private fun row(vararg vs: View) = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; vs.forEach { addView(it) } }

    /** A scrolling page clear of the system bars and the keyboard. */
    private fun page(build: LinearLayout.() -> Unit) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; build() }
        val pad = dp(20)
        val sv = ScrollView(this).apply {
            addView(col)
            setOnApplyWindowInsetsListener { v, insets ->
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(pad + i.left, pad + i.top, pad + i.right, pad + i.bottom)
                WindowInsets.CONSUMED
            }
        }
        setContentView(sv)
    }

    // ---- the disclosure ---------------------------------------------------------------------

    private fun showDisclosure() = page {
        addView(text("Freefall", 24f, bold = true))
        addView(text("Freefall does tasks on this phone for you. You write what you want done, and a model from a company you choose looks at the screen and picks each step."))
        addView(heading("What Freefall's accessibility service does"))
        addView(text("• It reads the screen: pictures of it, and the text of the apps on it."))
        addView(text("• It sends them to the model provider you pick in this app, and only while a task you gave runs. Password fields are blacked out."))
        addView(text("• In the Background and Drive modes it taps and types for you. Dry-run and Guide only show what it would do."))
        addView(text("Before the first picture goes to a company, Freefall asks you. Stop, or Volume Down twice, ends a task."))
        addView(heading("Voice"))
        addView(text("• Holding the bubble uses the microphone, and only while you hold it."))
        addView(text("• Android's on-device speech recognition turns your speech into text on the phone. That text is your task."))
        addView(text("• Freefall sends no audio anywhere."))
        agree = button("Agree") {
            settings.disclosureAccepted = true
            FreefallService.connected.value?.overlay?.showBubble(true)
            showSettings()
        }.apply { contentDescription = "Agree to what Freefall's accessibility service does" }
        addView(row(agree!!, button("Not now") { finish() }))
    }

    // ---- settings ---------------------------------------------------------------------------

    private fun showSettings() {
        agree = null
        page {
            addView(text("Freefall", 24f, bold = true))

            addView(heading("Accessibility service"))
            status = text("").also(::addView)
            addView(button("Open accessibility settings") { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
            addView(text("If the switch is greyed out as a restricted setting: open App info for Freefall, then the menu at the top right, then Allow restricted settings.", 14f))

            addView(heading("Models"))
            val group = RadioGroup(this@MainActivity).apply { contentDescription = "Model provider" }
            for ((vendor, names) in Settings.PROVIDERS) group.addView(radio(names.first).also { providers[vendor] = it })
            providers.getValue(settings.provider).isChecked = true
            addView(group)
            val keyBox = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            addView(keyBox)
            val model = EditText(this@MainActivity).apply {
                hint = "Model (optional)"; isSingleLine = true; minHeight = dp(Tuning.TOUCH_DP)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setText(settings.model)
            }
            // Says at once when the picked provider needs a model (it has no default).
            fun needsModel() = if (settings.model.isEmpty()) Settings.checkModel(settings.provider, "").exceptionOrNull()?.message ?: "" else ""
            val modelNote = text(needsModel(), 14f)
            addView(model)
            addView(row(button("Save model") {
                Settings.checkModel(settings.provider, model.text.toString())
                    .onSuccess { settings.model = it; model.setText(it); modelNote.text = if (it.isEmpty()) "The provider's default model." else "Saved." }
                    .onFailure { modelNote.text = it.message }
            }))
            addView(modelNote)
            showKey(keyBox)
            group.setOnCheckedChangeListener { _, id ->
                val vendor = providers.entries.first { it.value.id == id }.key
                if (vendor == settings.provider) return@setOnCheckedChangeListener
                settings.provider = vendor
                settings.model = "" // a model belongs to its provider
                model.setText(""); modelNote.text = needsModel()
                showKey(keyBox)
            }

            addView(heading("The task box"))
            addView(text("What the box starts with. Dry-run shows the steps and does nothing.", 14f))
            val modes = linkedMapOf(Mode.DryRun to radio("Dry-run"), Mode.Guide to radio("Guide"), Mode.Background to radio("Background"), Mode.Drive to radio("Drive"))
            val modeGroup = RadioGroup(this@MainActivity).apply { contentDescription = "Mode"; modes.values.forEach(::addView) }
            val whole = radio("Whole phone"); val thisApp = radio("This app")
            val scopeGroup = RadioGroup(this@MainActivity).apply { contentDescription = "Scope"; addView(whole); addView(thisApp) }
            modes.getValue(settings.mode).isChecked = true
            (if (settings.thisApp) thisApp else whole).isChecked = true
            fun background(on: Boolean) { if (on) thisApp.isChecked = true; whole.isEnabled = !on }
            background(settings.mode == Mode.Background)
            modeGroup.setOnCheckedChangeListener { _, id ->
                val m = modes.entries.first { it.value.id == id }.key
                settings.mode = m
                background(m == Mode.Background) // Background acts inside one app only
            }
            scopeGroup.setOnCheckedChangeListener { _, id -> settings.thisApp = id == thisApp.id }
            addView(modeGroup); addView(scopeGroup)
            addView(text("Longest task", 16f, bold = true))
            addView(text("Longer tasks make more requests to your model provider, and each one is billed.", 14f))
            val lengths = Settings.TASK_MINUTES.associateWith { radio("$it minutes") }
            addView(RadioGroup(this@MainActivity).apply {
                contentDescription = "Longest task"; lengths.values.forEach(::addView)
                lengths.getValue(settings.longestTask).isChecked = true
                setOnCheckedChangeListener { _, id -> settings.longestTask = lengths.entries.first { it.value.id == id }.key }
            })

            addView(heading("Drive"))
            addView(text("In Drive, Freefall taps, swipes and types anywhere on the phone for you, as the model decides. Without this switch on, Drive is refused.", 14f))
            driveSwitch = Switch(this@MainActivity).apply {
                text = "Let Drive touch the screen for me"; minHeight = dp(Tuning.TOUCH_DP)
                isChecked = settings.driveConsent
                setOnCheckedChangeListener { _, on -> settings.driveConsent = on; FreefallService.connected.value?.driveConsent = on }
            }
            addView(driveSwitch)

            addView(heading("Voice"))
            addView(text("Hold the bubble to say a task; let go when you are done. Android's on-device speech recognition makes it text on the phone. Freefall sends no audio anywhere.", 14f))
            micState = text("", 14f).also(::addView)
            askMic = button("Allow the microphone") { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_REQUEST) }.also(::addView)
            recognition = text(if (SpeechRecognizer.isOnDeviceRecognitionAvailable(this@MainActivity)) "This phone has on-device speech recognition."
                else "This phone has no on-device speech recognition, so voice is off.", 14f).also(::addView)
            speakSwitch = Switch(this@MainActivity).apply {
                text = "Speak replies"; minHeight = dp(Tuning.TOUCH_DP)
                isChecked = settings.speakReplies
                setOnCheckedChangeListener { _, on -> if (on) checkVoice() else settings.speakReplies = false }
            }
            addView(speakSwitch)
            voiceNote = text("", 14f).also(::addView)
            showMic()
            showListening()

            // Rule 14: the record lives in the service's memory only; it is shown here and copied only when asked.
            addView(heading("Last task"))
            lastTask = text("", 14f).also(::addView)
            addView(button("Copy") {
                val t = FreefallService.connected.value?.lastTask?.text() ?: return@button
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Last task", t))
            })
            addView(button("Clear") { FreefallService.connected.value?.lastTask = null; showLastTask() })
            showLastTask()

            // Phase 12, rule 14: in the service's memory only, sent with each new task, cleared by Forget.
            addView(heading("Freefall remembers"))
            addView(text("The last 10 things you asked Freefall, typed or said. They are sent to your model provider with each new task, and kept only in the phone's memory until Freefall's service stops.", 14f))
            remembered = text("", 14f).also(::addView)
            forget = button("Forget") {
                scope.launch { FreefallService.connected.value?.forget(); showRemembered() }
            }.apply { contentDescription = "Forget what Freefall remembers" }.also(::addView)
            showRemembered()
        }
        scope.launch {
            FreefallService.connected.collect { s ->
                status?.text = if (s != null) SERVICE_ON else "Freefall's service is off. Turn it on to give tasks."
            }
        }
    }

    /** A request for the microphone ended: after two refusals Android stops asking, and the button then does nothing. */
    private var micAsked = false

    private fun showMic() {
        val allowed = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        micState?.text = when {
            allowed -> "The microphone is allowed."
            micAsked -> MIC_REFUSED
            else -> "The microphone is not allowed, so holding the bubble does nothing."
        }
        askMic?.visibility = if (allowed) View.GONE else View.VISIBLE
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        micAsked = true
        showMic()
    }

    override fun onResume() {
        super.onResume()
        showMic() // allowed or taken away in the system's settings meanwhile
        showLastTask()
        showRemembered()
        tryLine?.let { line -> FreefallService.connected.value?.overlay?.tryWords = { line.text = it } }
    }

    /** Phase 12: Keep listening, its yes, the two words and "Try your words", in the Voice section. */
    private fun LinearLayout.showListening() {
        fun apply() = FreefallService.connected.value?.overlay?.keepListening()
        val consent = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            addView(text(LISTEN_TEXT, 14f))
        }
        val switch = Switch(this@MainActivity).apply {
            text = "Keep listening"; minHeight = dp(Tuning.TOUCH_DP)
            isChecked = settings.alwaysListen && settings.listenAccepted
            setOnCheckedChangeListener { v, on ->
                when {
                    !on -> { settings.alwaysListen = false; consent.visibility = View.GONE; apply() }
                    settings.listenAccepted -> { settings.alwaysListen = true; apply() }
                    // The text first; the switch goes on only with the yes.
                    else -> { v.isChecked = false; consent.visibility = View.VISIBLE }
                }
            }
        }
        listenYes = button("Yes, keep listening") {
            settings.listenAccepted = true; settings.alwaysListen = true
            consent.visibility = View.GONE; switch.isChecked = true; apply()
        }
        consent.addView(row(listenYes!!, button("No") { consent.visibility = View.GONE }))
        listenSwitch = switch; listenConsent = consent
        addView(switch); addView(consent)
        addView(text("Your work word starts a task when you say it before or after the task (\u201cfreefall, open the clock\u201d). Your stop word alone stops the running task. Voice never answers a question: those take a touch.", 14f))
        fun field(hint: String, value: String) = EditText(this@MainActivity).apply {
            this.hint = hint; contentDescription = hint; isSingleLine = true; minHeight = dp(Tuning.TOUCH_DP); setText(value)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val w = settings.words
        val work = field("Work word", w.work).also { workWord = it; addView(it) }
        val stop = field("Stop word", w.stop).also { stopWord = it; addView(it) }
        val note = text("", 14f)
        saveWords = button("Save words") {
            val a = work.text.toString().trim(); val b = stop.text.toString().trim()
            note.text = freefall.core.Words.refusal(a, b) ?: run { settings.words = freefall.core.Words(a, b); "Saved." }
        }.also { addView(row(it)) }
        wordsNote = note; addView(note)
        tryLine = text(TRY_IDLE, 14f).also(::addView)
    }

    override fun onPause() {
        // "Try your words" only while this screen shows; what it heard goes with it.
        FreefallService.connected.value?.overlay?.tryWords = null
        tryLine?.text = TRY_IDLE
        super.onPause()
    }

    private fun showRemembered() {
        val all = FreefallService.connected.value?.memory?.all().orEmpty()
        remembered?.text = if (all.isEmpty()) "Nothing." else all.joinToString("\n") { "\u2022 $it" }
    }

    private fun showLastTask() {
        lastTask?.text = FreefallService.connected.value?.lastTask?.text() ?: "No task since Freefall's service started."
    }

    /**
     * Speak replies goes on only with an installed voice that needs no network (rule 3): with none, the switch goes
     * back off and says so. The engine is asked only here, when the user turns the switch on.
     */
    private fun checkVoice() {
        var tts: TextToSpeech? = null
        tts = TextToSpeech(applicationContext) { status ->
            val ok = status == TextToSpeech.SUCCESS && offlineVoice(tts?.voices, java.util.Locale.getDefault()) != null
            tts?.shutdown()
            runOnUiThread {
                settings.speakReplies = ok
                if (!ok) speakSwitch?.isChecked = false
                voiceNote?.text = if (ok) "" else "This phone has no installed voice for its language that works offline, so spoken replies are off."
            }
        }
    }

    /** The key part of Models: a field when no key is saved; a saved key is never shown again, only replaced or removed. */
    private fun showKey(box: LinearLayout) {
        box.removeAllViews()
        keyField = null; saveKey = null; removeKey = null
        val provider = settings.provider
        val name = Settings.name(provider)
        val env = Settings.keyEnv(provider)
        val state = text("", 14f).also { keyState = it }
        box.addView(state)
        if (keys.saved(env) && !replacing) {
            scope.launch {
                val r = withContext(Dispatchers.IO) { keys.read(env) }
                state.text = if (r is Keys.Read.Key) "A key for $name is saved." else "The saved key for $name cannot be read: Freefall has no key for $name. Replace it, or remove it."
            }
            box.addView(row(
                button("Replace") { replacing = true; showKey(box) },
                button("Remove") {
                    scope.launch {
                        withContext(Dispatchers.IO) { keys.remove(env); FreefallService.forgetKeys() }
                        showKey(box)
                    }
                }.also { removeKey = it },
            ))
            return
        }
        state.text = "Paste your $name API key. It is kept encrypted on this phone and goes only to $name, while a task runs."
        val field = EditText(this).apply {
            hint = "$name API key"; isSingleLine = true; minHeight = dp(Tuning.TOUCH_DP)
            // A password field: not shown, not copied, kept out of frames and keyboards (Seeing.kt), no suggestions.
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false // never in saved state
            contentDescription = "$name API key"
        }
        keyField = field
        box.addView(field)
        box.addView(row(button("Save key") {
            val key = field.text.toString().trim()
            if (key.isEmpty()) { state.text = "Paste the key first."; return@button }
            field.text.clear()
            scope.launch {
                val ok = withContext(Dispatchers.IO) { runCatching { keys.save(env, key) }.isSuccess }
                replacing = !ok
                showKey(box)
                if (!ok) keyState?.text = "The key could not be saved. Try again."
            }
        }.also { saveKey = it }))
        if (replacing) box.addView(button("Keep the saved key") { replacing = false; showKey(box) })
    }

    private var replacing = false
}
