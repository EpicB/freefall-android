package freefall.android

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.radiobutton.MaterialRadioButton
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
 *
 * Phase 13: the app's theme (Theme.Freefall, light or dark with the system), a set-up list at the top that leads to
 * each section, and one card per section with a status chip.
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
    internal var driveSwitch: CompoundButton? = null; private set
    internal var micState: TextView? = null; private set
    internal var askMic: Button? = null; private set
    internal var recognition: TextView? = null; private set
    internal var speakSwitch: CompoundButton? = null; private set
    internal var voiceNote: TextView? = null; private set
    internal var lastTask: TextView? = null; private set
    internal var listenSwitch: CompoundButton? = null; private set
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
    private fun c(id: Int) = getColor(id)

    private fun round(fill: Int, radiusDp: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radiusDp).toFloat(); stroke?.let { setStroke(dp(1), it) }
    }

    private fun text(words: String, sp: Float = 16f, bold: Boolean = false, colour: Int = c(R.color.ink)) = TextView(this).apply {
        text = words
        setTextColor(colour)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(6), 0, dp(6))
    }

    /** Small print: the second ink, which keeps 4.5 to 1 on both surfaces in light and dark (AppShellTest.everyTextColourKeepsItsContrast). */
    private fun note(words: String) = text(words, 14f, colour = c(R.color.ink2))

    private fun heading(words: String) = text(words, 18f, bold = true).apply { setPadding(0, 0, 0, 0); isAccessibilityHeading = true }

    /** A pill button: the first on a card filled in the brand orange with dark text (white on it is 3 to 1), the others plain. */
    private fun button(label: String, filled: Boolean = false, onClick: () -> Unit) = MaterialButton(this).apply {
        text = label; isAllCaps = false
        insetTop = 0; insetBottom = 0
        minHeight = dp(Tuning.TOUCH_DP); minimumHeight = dp(Tuning.TOUCH_DP)
        cornerRadius = dp(Tuning.TOUCH_DP / 2)
        backgroundTintList = ColorStateList.valueOf(c(if (filled) R.color.canopy else R.color.hairlineStrong))
        setTextColor(c(if (filled) R.color.onCanopy else R.color.ink))
        elevation = 0f; stateListAnimator = null
        setOnClickListener { onClick() }
    }

    private fun radio(label: String) = MaterialRadioButton(this).apply {
        text = label; minHeight = dp(Tuning.TOUCH_DP); id = View.generateViewId(); setTextColor(c(R.color.ink))
    }

    private fun switch(label: String) = MaterialSwitch(this).apply { text = label; minHeight = dp(Tuning.TOUCH_DP); setTextColor(c(R.color.ink)) }

    private fun field(hint: String) = EditText(this).apply {
        this.hint = hint; isSingleLine = true; minHeight = dp(Tuning.TOUCH_DP)
        setTextColor(c(R.color.ink)); setHintTextColor(c(R.color.ink2))
        background = round(c(R.color.surfaceSunken), Tuning.FIELD_RADIUS_DP, c(R.color.hairlineStrong))
        setPadding(dp(12), 0, dp(12), 0)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6); bottomMargin = dp(6) }
    }

    /** Buttons side by side, or one under another when they do not fit (large text): none is ever squeezed. */
    private fun row(vararg vs: View) = object : LinearLayout(this) {
        // ponytail: side by side or stacked, nothing between; a flow layout if a row ever holds more than a few buttons
        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            val gap = dp(8); val dir = layoutDirection
            val need = (0 until childCount).sumOf { getChildAt(it).run { measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED); measuredWidth } } + gap * (childCount - 1)
            orientation = if (MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED && need > MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight) VERTICAL else HORIZONTAL
            for (i in 1 until childCount) (getChildAt(i).layoutParams as LayoutParams).apply {
                marginStart = if (orientation == HORIZONTAL) gap else 0
                topMargin = if (orientation == VERTICAL) gap else 0
                resolveLayoutDirection(dir) // marginStart counts only once resolved to left or right
            }
            super.onMeasure(widthSpec, heightSpec)
        }
    }.apply { vs.forEach { addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)) } }

    /** A status chip: words beside a dot of the state's colour. Not a button; the words say the state. */
    private fun chip() = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(c(R.color.ink2))
        background = round(c(R.color.surfaceSunken), 12, c(R.color.hairline))
        setPadding(dp(10), dp(4), dp(10), dp(4)); compoundDrawablePadding = dp(6)
    }

    private fun TextView.show(words: String, done: Boolean) {
        text = words
        val dot = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c(if (done) R.color.landed else R.color.ink3)); setSize(dp(8), dp(8)) }
        setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null)
    }

    /** One card per section: its heading and, at the right, a status chip when given. */
    private fun LinearLayout.card(title: String, chip: TextView? = null, build: LinearLayout.() -> Unit) = LinearLayout(this@MainActivity).apply {
        orientation = LinearLayout.VERTICAL
        background = round(c(R.color.surface), Tuning.CARD_RADIUS_DP, c(R.color.hairline))
        setPadding(dp(16), dp(16), dp(16), dp(12))
        addView(LinearLayout(this@MainActivity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(heading(title), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            chip?.let { addView(it) }
        })
        build()
    }.also { addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }) }

    /** The drop, the name and the version. */
    private fun LinearLayout.header() = addView(LinearLayout(this@MainActivity).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), 0, 0, dp(16))
        addView(ImageView(this@MainActivity).apply { setImageResource(R.drawable.drop); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, LinearLayout.LayoutParams(dp(40), dp(40)))
        addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0)
            addView(text("Freefall", 24f, bold = true).apply { setPadding(0, 0, 0, 0) })
            addView(note("Version " + packageManager.getPackageInfo(packageName, 0).versionName).apply { setPadding(0, 0, 0, 0) })
        })
    })

    private var scroller: ScrollView? = null

    /** A scrolling page clear of the system bars and the keyboard. */
    private fun page(build: LinearLayout.() -> Unit) {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; build() }
        val pad = dp(16)
        val sv = ScrollView(this).apply {
            addView(col)
            setOnApplyWindowInsetsListener { v, insets ->
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(pad + i.left, pad + i.top, pad + i.right, pad + i.bottom)
                WindowInsets.CONSUMED
            }
        }
        scroller = sv
        setContentView(sv)
    }

    // ---- the disclosure ---------------------------------------------------------------------

    private fun showDisclosure() = page {
        header()
        card("What Freefall does") {
            addView(text("Freefall does tasks on this phone for you. You write what you want done, and a model from a company you choose looks at the screen and picks each step."))
        }
        card("What Freefall's accessibility service does") {
            addView(text("• It reads the screen: pictures of it, and the text of the apps on it."))
            addView(text("• It sends them to the model provider you pick in this app, and only while a task you gave runs. Password fields are blacked out."))
            addView(text("• In the Background and Drive modes it taps and types for you. Dry-run and Guide only show what it would do."))
            addView(text("Before the first picture goes to a company, Freefall asks you. Stop, or Volume Down twice, ends a task."))
        }
        card("Voice") {
            addView(text("• Holding the bubble uses the microphone, and only while you hold it."))
            addView(text("• Android's on-device speech recognition turns your speech into text on the phone. That text is your task."))
            addView(text("• Freefall sends no audio anywhere."))
        }
        agree = button("Agree", filled = true) {
            settings.disclosureAccepted = true
            FreefallService.connected.value?.overlay?.showBubble(true)
            showSettings()
        }.apply { contentDescription = "Agree to what Freefall's accessibility service does" }
        addView(row(agree!!, button("Not now") { finish() }))
    }

    // ---- settings ---------------------------------------------------------------------------

    /** The set-up list at the top and the chips: each says a state, and is looked at again on every change it shows. */
    private val checks = mutableListOf<() -> Unit>()

    private fun refresh() = checks.forEach { it() }

    /** One line of the set-up list: a mark, what it is, whether it is done; a tap scrolls to the card where it is done. */
    private fun LinearLayout.step(what: String, done: () -> Boolean, to: () -> View) {
        val mark = TextView(this@MainActivity).apply {
            gravity = Gravity.CENTER; setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f); setTypeface(typeface, Typeface.BOLD) // in dp: the mark fits its 24 dp circle at any text size, and the words beside it say the state
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val state = note("")
        val line = LinearLayout(this@MainActivity).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(Tuning.TOUCH_DP); isClickable = true; isFocusable = true
            setOnClickListener { scroller?.smoothScrollTo(0, to().top) }
            addView(mark, LinearLayout.LayoutParams(dp(24), dp(24)))
            addView(text(what).apply { setPadding(dp(12), 0, 0, 0) }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(state, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
        }
        addView(line)
        checks += {
            val ok = done()
            mark.text = if (ok) "\u2713" else ""
            mark.setTextColor(c(R.color.onCanopy))
            mark.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (ok) setColor(c(R.color.landed)) else setStroke(dp(2), c(R.color.ink2))
            }
            state.text = if (ok) "Done" else "To do"
            line.contentDescription = "$what: ${state.text}. Goes to its section."
        }
    }

    private fun showSettings() {
        agree = null
        checks.clear()
        val serviceChip = chip(); val keyChip = chip(); val modeChip = chip(); val driveChip = chip(); val voiceChip = chip()
        lateinit var serviceCard: View; lateinit var modelsCard: View; lateinit var driveCard: View; lateinit var voiceCard: View
        fun keySaved() = keys.saved(Settings.keyEnv(settings.provider))
        fun micOn() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        page {
            header()

            card("Set up") {
                step("Service on", { FreefallService.connected.value != null }) { serviceCard }
                step("Key saved", ::keySaved) { modelsCard }
                step("Microphone allowed", ::micOn) { voiceCard }
                step("Drive agreed", { settings.driveConsent }) { driveCard }
            }

            serviceCard = card("Accessibility service", serviceChip) {
                status = text("").also(::addView)
                addView(button("Open accessibility settings", filled = true) { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
                addView(note("If the switch is greyed out as a restricted setting: open App info for Freefall, then the menu at the top right, then Allow restricted settings."))
            }
            checks += { serviceChip.show(if (FreefallService.connected.value != null) "On" else "Off", FreefallService.connected.value != null) }

            modelsCard = card("Models", keyChip) {
                val group = RadioGroup(this@MainActivity).apply { contentDescription = "Model provider" }
                for ((vendor, names) in Settings.PROVIDERS) group.addView(radio(names.first).also { providers[vendor] = it })
                providers.getValue(settings.provider).isChecked = true
                addView(group)
                val keyBox = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
                addView(keyBox)
                val model = field("Model (optional)").apply {
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    setText(settings.model)
                }
                // Says at once when the picked provider needs a model (it has no default).
                fun needsModel() = if (settings.model.isEmpty()) Settings.checkModel(settings.provider, "").exceptionOrNull()?.message ?: "" else ""
                val modelNote = note(needsModel())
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
            }
            checks += { keyChip.show(if (keySaved()) "Key saved" else "No key", keySaved()) }

            card("The task box", modeChip) {
                addView(note("What the box starts with. Dry-run shows the steps and does nothing."))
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
                    refresh()
                }
                scopeGroup.setOnCheckedChangeListener { _, id -> settings.thisApp = id == thisApp.id }
                addView(modeGroup); addView(scopeGroup)
                checks += { modeChip.show(modes.entries.first { it.key == settings.mode }.value.text.toString(), true) }
                addView(text("Longest task", 16f, bold = true).apply { setPadding(0, dp(12), 0, 0) })
                addView(note("Longer tasks make more requests to your model provider, and each one is billed."))
                val lengths = Settings.TASK_MINUTES.associateWith { radio("$it minutes") }
                addView(RadioGroup(this@MainActivity).apply {
                    contentDescription = "Longest task"; lengths.values.forEach(::addView)
                    lengths.getValue(settings.longestTask).isChecked = true
                    setOnCheckedChangeListener { _, id -> settings.longestTask = lengths.entries.first { it.value.id == id }.key }
                })
            }

            driveCard = card("Drive", driveChip) {
                addView(note("In Drive, Freefall taps, swipes and types anywhere on the phone for you, as the model decides. Without this switch on, Drive is refused."))
                driveSwitch = switch("Let Drive touch the screen for me").apply {
                    isChecked = settings.driveConsent
                    setOnCheckedChangeListener { _, on -> settings.driveConsent = on; FreefallService.connected.value?.driveConsent = on; refresh() }
                }
                addView(driveSwitch)
            }
            checks += { driveChip.show(if (settings.driveConsent) "Agreed" else "Off", settings.driveConsent) }

            voiceCard = card("Voice", voiceChip) {
                addView(note("Hold the bubble to say a task; let go when you are done. Android's on-device speech recognition makes it text on the phone. Freefall sends no audio anywhere."))
                micState = note("").also(::addView)
                askMic = button("Allow the microphone", filled = true) { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_REQUEST) }.also(::addView)
                recognition = note(if (SpeechRecognizer.isOnDeviceRecognitionAvailable(this@MainActivity)) "This phone has on-device speech recognition."
                    else "This phone has no on-device speech recognition, so voice is off.").also(::addView)
                speakSwitch = switch("Speak replies").apply {
                    isChecked = settings.speakReplies
                    setOnCheckedChangeListener { _, on -> if (on) checkVoice() else settings.speakReplies = false }
                }
                addView(speakSwitch)
                voiceNote = note("").also(::addView)
                showMic()
                showListening()
            }
            checks += { voiceChip.show(if (micOn()) "Microphone allowed" else "Microphone off", micOn()) }

            // Rule 14: the record lives in the service's memory only; it is shown here and copied only when asked.
            card("Last task") {
                lastTask = note("").also(::addView)
                addView(row(button("Copy") {
                    val t = FreefallService.connected.value?.lastTask?.text() ?: return@button
                    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Last task", t))
                }, button("Clear") { FreefallService.connected.value?.lastTask = null; showLastTask() }))
                showLastTask()
            }

            // Phase 12, rule 14: in the service's memory only, sent with each new task, cleared by Forget.
            card("Freefall remembers") {
                addView(note("The last 10 things you asked Freefall, typed or said. They are sent to your model provider with each new task, and kept only in the phone's memory until Freefall's service stops."))
                remembered = text("", 14f).also(::addView)
                forget = button("Forget") {
                    scope.launch { FreefallService.connected.value?.forget(); showRemembered() }
                }.apply { contentDescription = "Forget what Freefall remembers" }.also { addView(row(it)) }
                showRemembered()
            }
        }
        refresh()
        scope.launch {
            FreefallService.connected.collect { s ->
                status?.text = if (s != null) SERVICE_ON else "Freefall's service is off. Turn it on to give tasks."
                refresh()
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
        refresh()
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
            background = round(c(R.color.surfaceSunken), Tuning.FIELD_RADIUS_DP); setPadding(dp(12), dp(6), dp(12), dp(6))
            addView(text(LISTEN_TEXT, 14f))
        }
        val switch = switch("Keep listening").apply {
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
        listenYes = button("Yes, keep listening", filled = true) {
            settings.listenAccepted = true; settings.alwaysListen = true
            consent.visibility = View.GONE; switch.isChecked = true; apply()
        }
        consent.addView(row(listenYes!!, button("No") { consent.visibility = View.GONE }))
        listenSwitch = switch; listenConsent = consent
        addView(switch); addView(consent)
        addView(note("Your work word starts a task when you say it before or after the task (\u201cfreefall, open the clock\u201d). Your stop word alone stops the running task. Voice never answers a question: those take a touch."))
        fun wordField(hint: String, value: String) = field(hint).apply {
            contentDescription = hint; setText(value)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val w = settings.words
        val work = wordField("Work word", w.work).also { workWord = it; addView(it) }
        val stop = wordField("Stop word", w.stop).also { stopWord = it; addView(it) }
        val said = note("")
        saveWords = button("Save words") {
            val a = work.text.toString().trim(); val b = stop.text.toString().trim()
            said.text = freefall.core.Words.refusal(a, b) ?: run { settings.words = freefall.core.Words(a, b); "Saved." }
        }.also { addView(row(it)) }
        wordsNote = said; addView(said)
        tryLine = note(TRY_IDLE).also(::addView)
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
        val state = note("").also { keyState = it }
        refresh()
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
        val field = field("$name API key").apply {
            // A password field: not shown, not copied, kept out of frames and keyboards (Seeing.kt), no suggestions.
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false // never in saved state
            contentDescription = "$name API key"
        }
        keyField = field
        box.addView(field)
        box.addView(row(button("Save key", filled = true) {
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
