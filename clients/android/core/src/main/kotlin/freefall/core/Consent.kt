package freefall.core

import java.net.InetAddress

/*
 * Who receives the screen and text, from `session.created`, as clients/core/src/disclosure.rs
 * names them, and the yes the user gives before the first frame (consent.rs).
 *
 * Difference from disclosure.rs: an Android session names the planner (`provider`) and the
 * safety check (`decider`) only, never `stt`. The brain hands audio to speech-to-text only
 * when a client sends audio (media kind 2, or `input.audio.end`); this client never does:
 * recognised speech goes out as text with `spoken: true` (Phase 8). Upgrade path: if this
 * client ever sends audio, name `stt` here (unless `voice_local`), as disclosure.rs does.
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

private fun isLoopback(host: String): Boolean =
    host.equals("localhost", ignoreCase = true) ||
        // Only literal addresses: a name is never looked up here.
        (host.isNotEmpty() && host.all { it.isDigit() || it == '.' || it == ':' || it in 'a'..'f' || it in 'A'..'F' } &&
            runCatching { InetAddress.getByName(host).isLoopbackAddress }.getOrDefault(false))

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

/** The hosted services of an Android session: planner and safety check (see the note above). */
fun recipients(created: SessionCreated, baseUrl: (String) -> String? = { null }): List<String> =
    listOf(created.provider, created.decider).mapNotNull { spec ->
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
