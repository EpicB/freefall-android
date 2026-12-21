package freefall.android

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import freefall.core.Recogniser
import freefall.core.VoiceOff
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Phase 8: Android's on-device recogniser, and nothing else: never `createSpeechRecognizer` (it may
 * use the network) and never a model download. Made when a hold starts, destroyed when its result or
 * error comes. Every SpeechRecognizer call is on the main thread.
 */
class AndroidRecogniser(private val ctx: Context) : Recogniser {
    override fun available() = SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)

    override suspend fun listen(enough: Deferred<Unit>): String = withContext(Dispatchers.Main) {
        if (!available()) throw VoiceOff(NO_RECOGNISER)
        val heard = CompletableDeferred<String>()
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
        try {
            r.setRecognitionListener(object : RecognitionListener {
                override fun onResults(results: Bundle?) {
                    heard.complete(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty())
                }
                override fun onError(error: Int) {
                    Log.i(TAG, "recogniser error $error")
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> heard.complete("")
                        // Phase 12: a passing trouble; the listening loop waits and tries again.
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_TOO_MANY_REQUESTS,
                        SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> heard.completeExceptionally(VoiceOff(errorText(error), retry = true))
                        else -> heard.completeExceptionally(VoiceOff(errorText(error)))
                    }
                }
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
            // Let go: the recogniser has RESULT_WAIT_MS to give its text; then nothing was heard.
            val letGo = launch { enough.await(); r.stopListening(); delay(Tuning.RESULT_WAIT_MS); heard.complete("") }
            try {
                withTimeoutOrNull(Tuning.LISTEN_MAX_MS) { heard.await() }
                    ?: run { r.stopListening(); withTimeoutOrNull(Tuning.RESULT_WAIT_MS) { heard.await() } ?: "" }
            } finally {
                letGo.cancel()
            }
        } finally {
            r.destroy() // also on cancel (Stop, the screen going off): the microphone closes
        }
    }

    companion object {
        private const val TAG = "Freefall"
        const val NO_RECOGNISER = "Voice is off: this phone has no on-device speech recognition."
        const val NO_LANGUAGE = "Voice is off: speech recognition for this language is not installed on the phone."
        const val NO_MIC = "Voice is off: the microphone is not allowed. Allow it in the Freefall app, under Voice."

        fun errorText(code: Int) = when (code) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> NO_MIC
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> NO_LANGUAGE
            else -> "Listening failed (Android's speech error $code)."
        }
    }
}

/** Phase 8: speaks the brain's `say` lines. Two implementations: [AndroidSpeaker] and the tests' fake. */
interface Speaker {
    fun speak(text: String)
    /** Stops speaking at once (Stop, a new hold). */
    fun silence()
    fun close()
    /**
     * Phase 12: when it last spoke ([SystemClock.elapsedRealtime]): now while it speaks, 0 if never. The listening
     * loop takes a sentence heard while it spoke, or within [Tuning.SPEAK_GUARD_MS] after, as possibly its own voice.
     */
    fun lastSpoke(): Long = 0L
}

/**
 * Android's text to speech, with an installed voice that needs no network ([offlineVoice]). With
 * none it says nothing. A line given before the engine is ready waits for it; ponytail: only the
 * latest such line, keep a queue if lines are lost at the start.
 */
class AndroidSpeaker(ctx: Context) : Speaker {
    @Volatile private var ready = false
    @Volatile private var early: String? = null
    @Volatile private var doneAt = 0L
    private lateinit var tts: TextToSpeech

    init {
        tts = TextToSpeech(ctx.applicationContext) { status ->
            val v = if (status == TextToSpeech.SUCCESS) offlineVoice(tts.voices, Locale.getDefault()) else null
            // setVoice can fail, and the engine's own default voice may be a network one: then nothing is spoken (rule 3).
            if (v == null || tts.setVoice(v) != TextToSpeech.SUCCESS) { Log.i("Freefall", "no offline voice: replies are not spoken"); return@TextToSpeech }
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) { doneAt = SystemClock.elapsedRealtime() }
                override fun onDone(id: String?) { doneAt = SystemClock.elapsedRealtime() }
                override fun onStop(id: String?, interrupted: Boolean) { doneAt = SystemClock.elapsedRealtime() }
                @Deprecated("the old form, still abstract") override fun onError(id: String?) { doneAt = SystemClock.elapsedRealtime() }
            })
            ready = true
            early?.let(::speak); early = null
        }
    }

    // An utterance id, so the progress listener hears of it.
    override fun speak(text: String) { doneAt = SystemClock.elapsedRealtime(); if (ready) tts.speak(text, TextToSpeech.QUEUE_ADD, null, "say") else early = text }
    override fun silence() { early = null; if (ready) { tts.stop(); doneAt = SystemClock.elapsedRealtime() } }
    override fun lastSpoke(): Long = if (ready && tts.isSpeaking || early != null) SystemClock.elapsedRealtime() else doneAt
    override fun close() { ready = false; tts.shutdown() }
}

/** An installed voice for `want`'s language that needs no network, or null: then replies are not spoken (rule 3). */
fun offlineVoice(voices: Set<Voice>?, want: Locale): Voice? = voices.orEmpty()
    .filter { !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features && it.locale.language == want.language }
    .maxByOrNull { if (it.locale == want) 1 else 0 }
