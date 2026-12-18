package app.linkpoint.pc

import app.linkpoint.base.systemLanguage
import app.linkpoint.core.i18n.LanguagePreference
import app.linkpoint.core.i18n.LanguageResolver
import app.linkpoint.core.i18n.StringKeys
import app.linkpoint.core.i18n.StringsTable
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Unified desktop localization resolver for the Linkpoint PC Swing bridge.
 *
 * Key spaces stay strictly separate per `LocalizationCatalogPolicy.h`:
 *  - U-63 base keys (dotted, e.g. `"screen.login"`, `"common.save"`) resolve
 *    from [StringsTable] with `{name}` named placeholders.
 *  - App-shell keys (snake_case, e.g. `"tab_chat"`, `"shell_login_password"`)
 *    and plurals (`"<key>.one"` / `"<key>.other"`) resolve from the generated
 *    [PcShellStringsBundle] with `{0}`-style positional placeholders.
 *  - PC-bridge-specific desktop labels resolve via [desktop] using
 *    [PcDesktopStrings] (`fr`/`ja`) with automatic English fallback.
 *
 * Missing keys or unsupported locales always fall back per-key to English
 * rather than returning blank text.
 */
object PcStrings {
    @Volatile
    private var activeLanguage: String =
        LanguageResolver.resolve(LanguagePreference.DEFAULT_CODE, systemLanguage())

    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

    /** Current resolved catalogue code (`"en"`, `"fr"`, or `"ja"`). */
    val currentLanguage: String
        get() = activeLanguage

    /**
     * Resolve [codeOrTag] (e.g. `"default"`, `"fr"`, `"fr-CA"`, `"ja-JP"`)
     * via [LanguageResolver.resolve] and switch the active UI language.
     * Notifies listeners whenever the resolved language changes.
     */
    fun setLanguage(codeOrTag: String, systemLang: String = systemLanguage()): String {
        val resolved = LanguageResolver.resolve(codeOrTag, systemLang)
        val changed = resolved != activeLanguage
        activeLanguage = resolved
        PcLocale.setLanguage(resolved, systemLang)
        if (changed) {
            for (listener in listeners) {
                runCatching { listener(resolved) }
            }
        }
        return resolved
    }

    /** Register a callback invoked when [setLanguage] changes the active language. */
    fun addLanguageListener(listener: (String) -> Unit) {
        listeners.add(listener)
    }

    fun removeLanguageListener(listener: (String) -> Unit) {
        listeners.remove(listener)
    }

    /**
     * Resolve a U-63 dotted base key from [StringsTable] with `{name}`
     * named placeholder substitution. Falls back per-key to English.
     */
    fun base(
        key: String,
        vars: Map<String, String> = emptyMap(),
        language: String = activeLanguage,
    ): String {
        val resolvedLang = normalizeLang(language)
        return StringsTable.text(key, resolvedLang, vars)
    }

    /**
     * Resolve an app-shell snake_case key from [PcShellStringsBundle] with
     * `{0}`-style positional placeholder substitution. Falls back per-key to
     * English (or [fallbackEn] if the key is absent from the bundle).
     */
    fun shell(
        key: String,
        vararg args: Any?,
        language: String = activeLanguage,
        fallbackEn: String? = null,
    ): String {
        val resolvedLang = normalizeLang(language)
        val template = PcShellStringsBundle.tableFor(resolvedLang)[key]
            ?: PcShellStringsBundle.EN[key]
            ?: fallbackEn
            ?: key
        return formatPositional(template, args)
    }

    /**
     * Resolve an app-shell plural key (`<key>.one` / `<key>.other`) using
     * CLDR cardinal rules (`en`: `count == 1`; `fr`: `count == 0 || count == 1`;
     * `ja`: always `other`). Falls back `category -> other -> en.other`.
     */
    fun plural(
        key: String,
        count: Long,
        vararg extraArgs: Any?,
        language: String = activeLanguage,
    ): String {
        val resolvedLang = normalizeLang(language)
        val category = selectPluralCategory(resolvedLang, count)
        val table = PcShellStringsBundle.tableFor(resolvedLang)
        val template = table["$key.$category"]
            ?: table["$key.other"]
            ?: PcShellStringsBundle.EN["$key.other"]
            ?: PcShellStringsBundle.EN["$key.one"]
            ?: key
        val allArgs = Array<Any?>(extraArgs.size + 1) { idx ->
            if (idx == 0) count else extraArgs[idx - 1]
        }
        return formatPositional(template, allArgs)
    }

    /**
     * Resolve a PC-bridge Swing UI label. Checks [PcDesktopStrings] for
     * `fr`/`ja` translations and falls back to [enText] (English) for any
     * missing entry or when active language is `"en"`.
     */
    fun desktop(enText: String, language: String = activeLanguage): String {
        val resolvedLang = normalizeLang(language)
        if (resolvedLang == "en") return enText
        return PcDesktopStrings.lookup(enText, resolvedLang) ?: enText
    }

    /**
     * Format a PC-bridge Swing UI string with `{0}`-style positional placeholders.
     */
    fun desktopFmt(enTemplate: String, vararg args: Any?, language: String = activeLanguage): String {
        val template = desktop(enTemplate, language = language)
        return formatPositional(template, args)
    }

    /**
     * Convenience lookup that routes dotted U-63 keys to [base] and
     * snake_case app-shell keys to [shell], keeping the two key spaces
     * distinct (a dotted key is only looked up in [StringsTable]; a
     * snake_case key is only looked up in [PcShellStringsBundle]).
     */
    fun resolve(
        key: String,
        vararg args: Any?,
        language: String = activeLanguage,
    ): String {
        val isU63 = key.contains('.') && StringKeys.ALL.any { it.key == key }
        return if (isU63) {
            base(key, language = language)
        } else {
            shell(key, *args, language = language)
        }
    }

    internal fun selectPluralCategory(language: String, count: Long): String = when (language) {
        "ja" -> "other"
        "fr" -> if (count == 0L || count == 1L) "one" else "other"
        else -> if (count == 1L) "one" else "other"
    }

    internal fun formatPositional(template: String, args: Array<out Any?>): String {
        if (args.isEmpty()) return template
        var out = template
        for (i in args.indices) {
            out = out.replace("{$i}", args[i]?.toString() ?: "")
        }
        return out
    }

    private fun normalizeLang(language: String): String {
        if (language == "en" || language == "fr" || language == "ja") return language
        return LanguageResolver.resolve(language, "en")
    }
}
