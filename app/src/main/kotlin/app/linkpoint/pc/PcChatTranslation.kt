package app.linkpoint.pc

import app.linkpoint.core.net.Http
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.nio.charset.StandardCharsets

/** Metadata for one language in the canonical 59-language translation catalog. */
data class PcChatTranslationLanguage(
    val code: String,
    val displayName: String,
) {
    override fun toString(): String = "$displayName ($code)"
}

/** Reason a chat message was intentionally skipped rather than translated. */
enum class PcTranslationSkipReason {
    BLANK,
    EXCLUDED_CONTENT,
    SAME_LANGUAGE,
    UNDETERMINED_LANGUAGE,
    UNSUPPORTED_LANGUAGE,
}

/** Outcome of a desktop chat translation request. */
sealed class PcTranslationResult {
    data class Translated(
        val translatedText: String,
        val sourceLanguage: String,
        val targetLanguage: String,
        val fromCache: Boolean = false,
    ) : PcTranslationResult()

    data class Skipped(
        val reason: PcTranslationSkipReason,
    ) : PcTranslationResult()

    data class Error(
        val message: String,
    ) : PcTranslationResult()
}

/** User-configured HTTPS translation endpoint and behavior preferences. */
data class PcChatTranslationConfig(
    val enabled: Boolean = false,
    val endpointUrl: String = "",
    val targetLanguage: String = "en",
    val autoTranslateLocal: Boolean = false,
    val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
) {
    companion object {
        const val DEFAULT_TIMEOUT_MS: Int = 8_000
    }
}

/**
 * Pure-Kotlin chat translation engine contract matching Android's `ChatTranslationEngine`.
 */
interface PcChatTranslationEngine {
    suspend fun translate(
        text: String,
        targetLanguage: String,
        sourceLanguageHint: String? = null,
    ): PcTranslationResult

    fun clearCache() {}

    fun close() {}
}

/**
 * Canonical 59-language catalog matching Android `SupportedTranslationLanguages`.
 */
object PcSupportedTranslationLanguages {
    val all: List<PcChatTranslationLanguage> = listOf(
        PcChatTranslationLanguage("af", "Afrikaans"),
        PcChatTranslationLanguage("ar", "Arabic"),
        PcChatTranslationLanguage("be", "Belarusian"),
        PcChatTranslationLanguage("bg", "Bulgarian"),
        PcChatTranslationLanguage("bn", "Bengali"),
        PcChatTranslationLanguage("ca", "Catalan"),
        PcChatTranslationLanguage("cs", "Czech"),
        PcChatTranslationLanguage("cy", "Welsh"),
        PcChatTranslationLanguage("da", "Danish"),
        PcChatTranslationLanguage("de", "German"),
        PcChatTranslationLanguage("el", "Greek"),
        PcChatTranslationLanguage("en", "English"),
        PcChatTranslationLanguage("eo", "Esperanto"),
        PcChatTranslationLanguage("es", "Spanish"),
        PcChatTranslationLanguage("et", "Estonian"),
        PcChatTranslationLanguage("fa", "Persian"),
        PcChatTranslationLanguage("fi", "Finnish"),
        PcChatTranslationLanguage("fr", "French"),
        PcChatTranslationLanguage("ga", "Irish"),
        PcChatTranslationLanguage("gl", "Galician"),
        PcChatTranslationLanguage("gu", "Gujarati"),
        PcChatTranslationLanguage("he", "Hebrew"),
        PcChatTranslationLanguage("hi", "Hindi"),
        PcChatTranslationLanguage("hr", "Croatian"),
        PcChatTranslationLanguage("ht", "Haitian Creole"),
        PcChatTranslationLanguage("hu", "Hungarian"),
        PcChatTranslationLanguage("id", "Indonesian"),
        PcChatTranslationLanguage("is", "Icelandic"),
        PcChatTranslationLanguage("it", "Italian"),
        PcChatTranslationLanguage("ja", "Japanese"),
        PcChatTranslationLanguage("ka", "Georgian"),
        PcChatTranslationLanguage("kn", "Kannada"),
        PcChatTranslationLanguage("ko", "Korean"),
        PcChatTranslationLanguage("lt", "Lithuanian"),
        PcChatTranslationLanguage("lv", "Latvian"),
        PcChatTranslationLanguage("mk", "Macedonian"),
        PcChatTranslationLanguage("mr", "Marathi"),
        PcChatTranslationLanguage("ms", "Malay"),
        PcChatTranslationLanguage("mt", "Maltese"),
        PcChatTranslationLanguage("nl", "Dutch"),
        PcChatTranslationLanguage("no", "Norwegian"),
        PcChatTranslationLanguage("pl", "Polish"),
        PcChatTranslationLanguage("pt", "Portuguese"),
        PcChatTranslationLanguage("ro", "Romanian"),
        PcChatTranslationLanguage("ru", "Russian"),
        PcChatTranslationLanguage("sk", "Slovak"),
        PcChatTranslationLanguage("sl", "Slovenian"),
        PcChatTranslationLanguage("sq", "Albanian"),
        PcChatTranslationLanguage("sv", "Swedish"),
        PcChatTranslationLanguage("sw", "Swahili"),
        PcChatTranslationLanguage("ta", "Tamil"),
        PcChatTranslationLanguage("te", "Telugu"),
        PcChatTranslationLanguage("th", "Thai"),
        PcChatTranslationLanguage("tl", "Tagalog"),
        PcChatTranslationLanguage("tr", "Turkish"),
        PcChatTranslationLanguage("uk", "Ukrainian"),
        PcChatTranslationLanguage("ur", "Urdu"),
        PcChatTranslationLanguage("vi", "Vietnamese"),
        PcChatTranslationLanguage("zh", "Chinese"),
    )

    private val byCode: Map<String, PcChatTranslationLanguage> = all.associateBy { it.code }

    val quickPickCodes: List<String> = listOf("en", "es", "de", "fr", "pt", "ja", "ko", "zh", "ru", "it", "ar")

    /** Normalizes a BCP-47 tag (e.g., `"es-MX"`, `"zh-Hans"`, `"iw"`) to a supported 2-letter code, or `null`. */
    fun normalizeCode(rawTag: String?): String? {
        if (rawTag.isNullOrBlank()) return null
        val primary = rawTag.trim().lowercase().substringBefore('-').substringBefore('_')
        val mapped = when (primary) {
            "iw" -> "he"
            "in" -> "id"
            "nb", "nn" -> "no"
            "fil" -> "tl"
            else -> primary
        }
        return if (mapped in byCode) mapped else null
    }

    fun isSupported(code: String?): Boolean = normalizeCode(code) != null

    fun displayNameFor(code: String?): String {
        val normalized = normalizeCode(code) ?: return code?.uppercase()?.ifBlank { "—" } ?: "—"
        return byCode[normalized]?.displayName ?: normalized.uppercase()
    }
}

/**
 * Bounded HTTPS chat translation engine for Linkpoint PC.
 *
 * - Routes requests through [PcBoundedHttp] (or an injected [Http] for `--selftest`)
 *   with a strict [maxResponseBytes] cap (64 KiB default).
 * - Requires an `https://` endpoint URL; rejects blank or plaintext `http://` URLs cleanly.
 * - Skips blank, non-lexical (URL/punctuation-only), or same-language messages.
 * - Maintains a bounded in-memory LRU cache that is cleared on session disconnect via [clearCache].
 * - Supports optional API key stored encrypted in [PcCredentialStore].
 */
class PcHttpChatTranslationEngine(
    private val http: Http = PcBoundedHttp(),
    private val configProvider: () -> PcChatTranslationConfig,
    private val apiKeyProvider: () -> String? = { loadStoredApiKey() },
    private val maxCacheEntries: Int = DEFAULT_MAX_CACHE_ENTRIES,
    private val maxResponseBytes: Int = MAX_TRANSLATION_RESPONSE_BYTES,
) : PcChatTranslationEngine {

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, PcTranslationResult.Translated>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, PcTranslationResult.Translated>?,
        ): Boolean = size > maxCacheEntries
    }

    fun cacheSize(): Int = synchronized(cacheLock) { cache.size }

    override suspend fun translate(
        text: String,
        targetLanguage: String,
        sourceLanguageHint: String?,
    ): PcTranslationResult {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            return PcTranslationResult.Skipped(PcTranslationSkipReason.BLANK)
        }
        if (isExcludedNonLexicalContent(cleanText)) {
            return PcTranslationResult.Skipped(PcTranslationSkipReason.EXCLUDED_CONTENT)
        }

        val normalizedTarget = PcSupportedTranslationLanguages.normalizeCode(targetLanguage)
            ?: return PcTranslationResult.Skipped(PcTranslationSkipReason.UNSUPPORTED_LANGUAGE)
        val normalizedSource = PcSupportedTranslationLanguages.normalizeCode(sourceLanguageHint)
        if (normalizedSource != null && normalizedSource == normalizedTarget) {
            return PcTranslationResult.Skipped(PcTranslationSkipReason.SAME_LANGUAGE)
        }

        val cfg = configProvider()
        val endpoint = cfg.endpointUrl.trim()
        if (endpoint.isEmpty()) {
            return PcTranslationResult.Error("Translation endpoint is not configured.")
        }
        if (!endpoint.startsWith("https://", ignoreCase = true)) {
            return PcTranslationResult.Error("Translation endpoint must use https://.")
        }

        val cacheKey = "$endpoint|$normalizedTarget|${normalizedSource ?: "auto"}|$cleanText"
        synchronized(cacheLock) {
            cache[cacheKey]?.let { cached ->
                return cached.copy(fromCache = true)
            }
        }

        val payloadObj = buildRequestJson(
            text = cleanText,
            sourceLanguage = normalizedSource ?: "auto",
            targetLanguage = normalizedTarget,
            apiKey = apiKeyProvider()?.takeIf { it.isNotBlank() },
        )
        val headers = LinkedHashMap<String, String>()
        headers["Accept"] = "application/json"
        val key = apiKeyProvider()?.takeIf { it.isNotBlank() }
        if (key != null) {
            headers["Authorization"] = "Bearer $key"
        }

        val response = try {
            http.post(
                url = endpoint,
                body = payloadObj.toByteArray(StandardCharsets.UTF_8),
                contentType = "application/json; charset=utf-8",
                headers = headers,
                timeoutMs = cfg.timeoutMs.coerceIn(1_000, 30_000),
                maxResponseBytes = maxResponseBytes,
            )
        } catch (e: Exception) {
            return PcTranslationResult.Error(
                e.message?.takeIf { it.isNotBlank() } ?: "Translation request failed.",
            )
        }

        if (response.status !in 200..299) {
            return PcTranslationResult.Error("Translation service returned HTTP ${response.status}.")
        }

        val rawBody = response.body.decodeToString()
        val parsed = parseResponseJson(rawBody, normalizedSource, normalizedTarget)
            ?: return PcTranslationResult.Error("Translation response could not be parsed.")

        if (parsed.sourceLanguage == normalizedTarget && parsed.translatedText.equals(cleanText, ignoreCase = true)) {
            return PcTranslationResult.Skipped(PcTranslationSkipReason.SAME_LANGUAGE)
        }

        synchronized(cacheLock) {
            cache[cacheKey] = parsed.copy(fromCache = false)
        }
        return parsed
    }

    override fun clearCache() {
        synchronized(cacheLock) {
            cache.clear()
        }
    }

    override fun close() {
        clearCache()
    }

    companion object {
        const val MAX_TRANSLATION_RESPONSE_BYTES: Int = 64 * 1024
        const val DEFAULT_MAX_CACHE_ENTRIES: Int = 512
        const val CREDENTIAL_GRID_KEY: String = "translation"
        const val CREDENTIAL_ACCOUNT_KEY: String = "api_key"

        private val json = Json { ignoreUnknownKeys = true }
        private val PURE_URL_RE = Regex("""^(?:https?|secondlife|sl|hop)://\S+$""", RegexOption.IGNORE_CASE)

        fun isExcludedNonLexicalContent(text: String): Boolean {
            if (PURE_URL_RE.matches(text)) return true
            return text.none { it.isLetter() }
        }

        fun loadStoredApiKey(store: PcCredentialStore = PcCredentialStore.shared): String? {
            if (!store.isAvailable) return null
            return when (val res = store.load(CREDENTIAL_GRID_KEY, CREDENTIAL_ACCOUNT_KEY)) {
                is PcCredentialStore.LoadResult.Found -> {
                    val value = String(res.password)
                    res.password.fill('\u0000')
                    value
                }
                else -> null
            }
        }

        fun saveStoredApiKey(apiKey: String, store: PcCredentialStore = PcCredentialStore.shared): Boolean {
            if (!store.isAvailable) return false
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty()) {
                return store.delete(CREDENTIAL_GRID_KEY, CREDENTIAL_ACCOUNT_KEY)
            }
            val chars = trimmed.toCharArray()
            return try {
                store.save(CREDENTIAL_GRID_KEY, CREDENTIAL_ACCOUNT_KEY, chars)
            } finally {
                chars.fill('\u0000')
            }
        }

        internal fun buildRequestJson(
            text: String,
            sourceLanguage: String,
            targetLanguage: String,
            apiKey: String? = null,
        ): String {
            val fields = LinkedHashMap<String, JsonPrimitive>()
            fields["q"] = JsonPrimitive(text)
            fields["source"] = JsonPrimitive(sourceLanguage)
            fields["target"] = JsonPrimitive(targetLanguage)
            fields["format"] = JsonPrimitive("text")
            if (!apiKey.isNullOrBlank()) {
                fields["api_key"] = JsonPrimitive(apiKey)
            }
            return JsonObject(fields).toString()
        }

        internal fun parseResponseJson(
            rawBody: String,
            sourceHint: String?,
            targetLanguage: String,
        ): PcTranslationResult.Translated? {
            val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull() ?: return null
            val translated = (root["translatedText"] as? JsonPrimitive)?.contentOrNull
                ?: (root["translation"] as? JsonPrimitive)?.contentOrNull
                ?: ((root["translations"] as? JsonArray)?.firstOrNull() as? JsonObject)
                    ?.let { (it["text"] as? JsonPrimitive)?.contentOrNull }
                ?: return null
            if (translated.isBlank()) return null

            val detectedRaw = ((root["detectedLanguage"] as? JsonObject)?.get("language") as? JsonPrimitive)?.contentOrNull
                ?: (root["sourceLanguage"] as? JsonPrimitive)?.contentOrNull
                ?: ((root["translations"] as? JsonArray)?.firstOrNull() as? JsonObject)
                    ?.let { (it["detected_source_language"] as? JsonPrimitive)?.contentOrNull }
                ?: sourceHint
            val normalizedSource = PcSupportedTranslationLanguages.normalizeCode(detectedRaw)
                ?: sourceHint
                ?: "auto"

            return PcTranslationResult.Translated(
                translatedText = translated,
                sourceLanguage = normalizedSource,
                targetLanguage = targetLanguage,
                fromCache = false,
            )
        }
    }
}
