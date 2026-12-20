package freefall.core

/*
 * Who receives the screen and text, from `session.created`, as clients/core/src/disclosure.rs
 * names them, and the yes the user gives before the first frame (consent.rs).
 *
 * Every service the brain reports is named, speech-to-text included. This client sends no
 * audio (recognised speech goes out as text with `spoken: true`, Phase 8), and the brain in
 * the app runs with speech-to-text off (android_brain.py), so there that job names nobody.
 */

/** Specs that send nothing anywhere. */
private val OFFLINE = setOf("local", "heuristic", "none", "fake", "off", "whisper-local", "parakeet", "canary", "whisper")

private fun company(vendor: String): String? = when (vendor) {
    "openrouter" -> "OpenRouter"
    "openai", "openai-responses", "openai-realtime", "realtime", "openai-decisions", "decisions", "chatgpt", "codex" -> "OpenAI"
    "anthropic", "claude" -> "Anthropic"
    "gemini", "google", "gemini-live", "gemini-computer-use" -> "Google"
    "deepseek" -> "DeepSeek"
    "dashscope", "qwen", "qwen-omni" -> "Alibaba Cloud"
    "vercel" -> "Vercel"
    "groq" -> "Groq"
    "jev", "typesafe" -> "TypeSafe"
    else -> null
}

private fun modelCompany(model: String): String? = when (model.substringBefore('/', "").lowercase()) {
    "google" -> "Google"
    "openai" -> "OpenAI"
    "anthropic" -> "Anthropic"
    "meta-llama", "meta" -> "Meta"
    "mistralai", "mistral" -> "Mistral"
    "qwen" -> "Alibaba Cloud"
    "x-ai", "xai" -> "xAI"
    "deepseek" -> "DeepSeek"
    "moonshotai" -> "Moonshot AI"
    "z-ai" -> "Zhipu AI"
    "amazon" -> "Amazon"
    "microsoft" -> "Microsoft"
    "cohere" -> "Cohere"
    else -> null
}

private fun selfHosted(vendor: String): String? = when (vendor) {
    "ollama" -> "Ollama"
    "lmstudio" -> "LM Studio"
    "vllm" -> "vLLM"
    "nemotron" -> "Nemotron"
    "openai-compatible" -> "OpenAI-compatible"
    else -> null
}

/** The host of `url`, without scheme, credentials, port or IPv6 brackets. */
private fun host(url: String): String {
    val authority = url.substringAfter("://").split('/', '?', '#').first().substringAfterLast('@')
    if (authority.startsWith('[')) return authority.substring(1).substringBefore(']')
    return authority.substringBefore(':')
}

/**
 * Is `host` this phone? `localhost` or a literal address, read here: a name is never looked
 * up, so a name that resolves to this phone is still named, as in disclosure.rs.
 * ponytail: of IPv6 only the spelling `::1`. Any other spelling of the loopback address is
 * named, which only asks about a server that is the phone itself; parse IPv6 in full if
 * that ever gets in the way.
 */
private fun isLoopback(host: String): Boolean {
    if (host.lowercase() == "localhost" || host == "::1") return true
    val octets = host.split('.')
    return octets.size == 4 && octets[0] == "127" &&
        octets.all { o -> o.length in 1..3 && o.all { it in '0'..'9' } && o.toInt() <= 255 && (o.length == 1 || o[0] != '0') }
}

/** Who `spec` sends data to; null when it stays on the phone. `baseUrl`: a self-hosted vendor's address. */
fun recipient(spec: String, baseUrl: (String) -> String? = { null }): String? {
    val s = spec.trim()
    if (s.isEmpty()) return null
    val vendor = s.substringBefore(':').trim().lowercase()
    val rest = if (':' in s) s.substringAfter(':').trim() else ""
    if (vendor in OFFLINE) return null
    if (vendor == "structured") return recipient(rest, baseUrl)
    if ((vendor == "jev" || vendor == "typesafe") && rest.lowercase().startsWith("openrouter:")) return "OpenRouter"
    selfHosted(vendor)?.let { label ->
        val url = baseUrl(vendor)?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            url != null && isLoopback(host(url)) -> null
            url != null -> "the $label server at ${host(url)}"
            vendor != "openai-compatible" -> null
            else -> "the $label server set in the brain's config"
        }
    }
    val c = company(vendor) ?: return vendor // unknown here: say what the brain said
    val routed = modelCompany(rest)
    return if (routed != null && routed != c) "$c ($routed model)" else c
}

/**
 * The hosted services of a session, in the order of the brain's jobs: planner, safety check,
 * speech-to-text. A job the brain does not report may leave the phone, so it is named as
 * unknown. Speech-to-text the brain says it keeps to itself (`voice_local`) is not a job.
 */
fun recipients(created: SessionCreated, baseUrl: (String) -> String? = { null }): List<String> =
    listOf(created.provider, created.decider, if (created.voiceLocal == true) "off" else created.stt).mapNotNull { spec ->
        if (spec == null) "an unknown service" else recipient(spec, baseUrl)
    }.distinct()

/** Where accepted recipient names are kept (Phase 7: app storage). Null before the first yes. */
interface ConsentStore {
    fun accepted(): Set<String>?
    fun remember(names: Set<String>)
}

/**
 * Asks when a name is new, or before the first yes (an empty set too). No answer, or an
 * answer that cannot be shown, is no.
 */
suspend fun consent(recipients: List<String>, store: ConsentStore, ask: suspend (all: List<String>, new: List<String>) -> Boolean): Boolean {
    val before = store.accepted()
    val new = recipients.filter { before == null || it !in before }
    if (before != null && new.isEmpty()) return true
    if (!yesOrNo { ask(recipients, new) }) return false
    store.remember(before.orEmpty() + recipients)
    return true
}

/** A question that fails (it cannot be shown) is a no. */
internal suspend fun yesOrNo(ask: suspend () -> Boolean): Boolean = try {
    ask()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (_: Exception) {
    false
}
