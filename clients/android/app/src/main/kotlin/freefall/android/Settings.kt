package freefall.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import freefall.core.ConsentStore
import freefall.core.Mode
import java.io.File
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Phase 7: what the user chose, in the app's private SharedPreferences (`shared_prefs/settings.xml`).
 * No key is ever kept here: keys are in [Keys]. Every read goes to the preferences, so a new
 * [Settings] sees what another one wrote.
 */
class Settings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The user read the disclosure and pressed Agree. Until then the app shows nothing else and the bubble stays hidden. */
    var disclosureAccepted: Boolean
        get() = prefs.getBoolean("disclosure", false)
        set(v) { prefs.edit().putBoolean("disclosure", v).apply() }

    /** The planner's vendor, one of [PROVIDERS]. */
    var provider: String
        get() = prefs.getString("provider", null)?.takeIf { it in PROVIDERS } ?: PROVIDERS.keys.first()
        set(v) { require(v in PROVIDERS); prefs.edit().putString("provider", v).apply() }

    /** The model within [provider], without the vendor; empty for the brain's default. */
    var model: String
        get() = prefs.getString("model", null).orEmpty()
        set(v) { prefs.edit().putString("model", v).apply() }

    /** The task box's mode at the start. Rule 1: Dry-run until the user picks another. */
    var mode: Mode
        get() = prefs.getString("mode", null)?.let { n -> Mode.entries.firstOrNull { it.name == n } } ?: Mode.DryRun
        set(v) { prefs.edit().putString("mode", v.name).apply() }

    /** The task box's scope at the start: false is Whole phone (rule 1). */
    var thisApp: Boolean
        get() = prefs.getBoolean("thisApp", false)
        set(v) { prefs.edit().putBoolean("thisApp", v).apply() }

    /** The user's consent to Drive (it touches the screen for them). */
    var driveConsent: Boolean
        get() = prefs.getBoolean("drive", false)
        set(v) { prefs.edit().putBoolean("drive", v).apply() }

    /** Phase 8: each `say` line is spoken aloud too. Off until the user turns it on. */
    var speakReplies: Boolean
        get() = prefs.getBoolean("speakReplies", false)
        set(v) { prefs.edit().putBoolean("speakReplies", v).apply() }

    /**
     * Phase 12: "Keep listening". The loop runs only while this and [listenAccepted] are both on, also after the
     * service or the phone restarts. The words are settings; nothing heard is ever stored here (rule 12).
     */
    var alwaysListen: Boolean
        get() = prefs.getBoolean("alwaysListen", false)
        set(v) { prefs.edit().putBoolean("alwaysListen", v).apply() }

    /** Phase 12: the user said yes to the "Keep listening" text. */
    var listenAccepted: Boolean
        get() = prefs.getBoolean("listenAccepted", false)
        set(v) { prefs.edit().putBoolean("listenAccepted", v).apply() }

    /** Phase 12: the work word and the stop word, checked by [freefall.core.Words.refusal] before they are set. */
    var words: freefall.core.Words
        get() = freefall.core.Words(prefs.getString("workWord", null) ?: freefall.core.Words.WORK_WORD, prefs.getString("stopWord", null) ?: freefall.core.Words.STOP_WORD)
        set(v) { require(freefall.core.Words.refusal(v.work, v.stop) == null); prefs.edit().putString("workWord", v.work.trim()).putString("stopWord", v.stop.trim()).apply() }

    /** Phase 10: the longest a task may run, in minutes, one of [TASK_MINUTES]. */
    var longestTask: Int
        get() = prefs.getInt("longestTask", 5).takeIf { it in TASK_MINUTES } ?: 5
        set(v) { require(v in TASK_MINUTES); prefs.edit().putInt("longestTask", v).apply() }

    /** The companies the user allowed to receive the screen (rule 3); null before the first yes. */
    val consent: ConsentStore = object : ConsentStore {
        override fun accepted(): Set<String>? = if (prefs.getBoolean("consentGiven", false)) prefs.getStringSet("consent", null).orEmpty().toSet() else null
        // commit: the yes is on disk before the first frame goes.
        override fun remember(names: Set<String>) { prefs.edit().putStringSet("consent", names).putBoolean("consentGiven", true).commit() }
    }

    /** The spec the app chose, `vendor:model`; the model empty for the brain's default (android_brain.py). */
    fun spec(): String = "$provider:$model"

    companion object {
        const val PREFS = "settings"
        val TASK_MINUTES = listOf(2, 5, 15)

        /** The planners offered: cli.py's KEY_ENV_FOR, with the env name each key goes in. No local and no demo model. */
        val PROVIDERS: Map<String, Pair<String, String>> = linkedMapOf(
            "openrouter" to ("OpenRouter" to "OPENROUTER_API_KEY"),
            "openai" to ("OpenAI" to "OPENAI_API_KEY"),
            "anthropic" to ("Anthropic" to "ANTHROPIC_API_KEY"),
            "gemini" to ("Gemini" to "GEMINI_API_KEY"),
            "deepseek" to ("DeepSeek" to "DEEPSEEK_API_KEY"),
            "vercel" to ("Vercel AI Gateway" to "AI_GATEWAY_API_KEY"),
        )

        fun name(provider: String) = PROVIDERS[provider]?.first ?: provider
        fun keyEnv(provider: String) = PROVIDERS.getValue(provider).second

        /**
         * The model as it is kept (without the vendor), or an error to show. The picked provider's
         * own name in front is dropped; another offered provider's is refused, so the user picks it
         * above and sees its name in the consent question. Any other colon is part of the model's
         * name ("…:free" on OpenRouter, "ft:…" on OpenAI): [Settings.spec] always puts the picked
         * provider first and the brain splits at the first colon (config.py's `split_spec`), so the
         * company that gets the screen cannot change behind the user.
         */
        fun checkModel(provider: String, text: String): Result<String> {
            fun no(why: String) = Result.failure<String>(IllegalArgumentException(why))
            val t = text.trim()
            if (t.any { it.isWhitespace() || it.isISOControl() }) return no("A model name has no spaces.")
            val vendor = t.substringBefore(':', "").lowercase()
            if (vendor != provider && vendor in PROVIDERS) return no("That is a model from ${name(vendor)}. Pick ${name(vendor)} above first.")
            val model = if (vendor == provider) t.substringAfter(':') else t
            // The brain has no default for Vercel AI Gateway (first_model.py's STATIC_DEFAULTS).
            if (model.isEmpty() && provider == "vercel") return no("${name(provider)} has no default model. Enter one.")
            return Result.success(model)
        }
    }
}

/**
 * The API keys (rule 9): AES-GCM under a key in the Android Keystore, which never leaves it and
 * needs no unlock (the service uses it while the phone is locked away in a pocket). One file per
 * key, in `no_backup/keys/`, named by its env name: the 12-byte IV, then the ciphertext. The env
 * name is the associated data, so a file copied under another name does not open.
 *
 * Key text is never logged, put in an Intent, an exception message or saved state. A file that
 * cannot be opened counts as no key ([Read.Unreadable]).
 */
class Keys(private val dir: File) {
    constructor(context: Context) : this(File(context.applicationContext.noBackupFilesDir, "keys"))

    sealed interface Read {
        data object None : Read
        data object Unreadable : Read
        class Key(val text: String) : Read { override fun toString() = "Key(…)" }
    }

    private fun file(env: String): File { require(env.matches(Regex("[A-Z_]+"))); return File(dir, env) }

    fun saved(env: String) = file(env).isFile

    fun save(env: String, key: String) {
        val c = Cipher.getInstance(AES_GCM)
        c.init(Cipher.ENCRYPT_MODE, secret())
        c.updateAAD(env.toByteArray())
        val sealed = c.iv + c.doFinal(key.trim().toByteArray())
        dir.mkdirs()
        val tmp = File(dir, "$env.tmp")
        tmp.writeBytes(sealed)
        check(tmp.renameTo(file(env))) { "the key could not be saved" }
        version.incrementAndGet()
    }

    fun read(env: String): Read {
        val f = file(env)
        if (!f.isFile) return Read.None
        return try {
            val b = f.readBytes()
            val c = Cipher.getInstance(AES_GCM)
            c.init(Cipher.DECRYPT_MODE, existing() ?: return Read.Unreadable, GCMParameterSpec(128, b, 0, IV))
            c.updateAAD(env.toByteArray())
            Read.Key(String(c.doFinal(b, IV, b.size - IV)))
        } catch (e: Exception) {
            // The class only: a message could carry bytes of the file.
            Log.w(TAG, "the saved key $env cannot be read (${e.javaClass.simpleName}): it counts as no key")
            Read.Unreadable
        }
    }

    fun remove(env: String) {
        file(env).delete()
        version.incrementAndGet()
    }

    private fun store() = KeyStore.getInstance(KEYSTORE).apply { load(null) }
    private fun existing(): SecretKey? = store().getKey(ALIAS, null) as? SecretKey

    @Synchronized private fun secret(): SecretKey = existing() ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply {
        init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(false)
                .build(),
        )
    }.generateKey()

    companion object {
        private const val TAG = "Freefall"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "freefall-api-keys"
        private const val AES_GCM = "AES/GCM/NoPadding"
        private const val IV = 12

        /** Bumped by every save and remove in this process: a change restarts the brain at the next task. */
        val version = AtomicInteger()
    }
}
