package app.linkpoint.pc

import app.linkpoint.base.systemLanguage
import app.linkpoint.core.i18n.LanguagePreference
import app.linkpoint.core.i18n.LanguageResolver
import app.linkpoint.core.i18n.StringKeys
import app.linkpoint.core.i18n.StringsTable

/**
 * Bridge UI localization wiring for `LinkpointPC.exe` (`app/`), closing the
 * Wave 1 localization gap between `LanguagePicker.kt`, `linkpoint-base`'s
 * `StringsTable` (346 U-63 keys in `en`/`fr`/`ja`), and
 * `winui/LinkpointWinUI/LocalizationCatalogPolicy.h` (`{0}` positional
 * formatting and CLDR plural category selection).
 *
 * Unlike the earlier bridge-only state where every Swing label stayed
 * hardcoded English, `PcLocalization` resolves active language preferences
 * through `LanguageResolver` + `StringsTable` and formats positional and
 * pluralized UI strings for the active locale with automatic per-key
 * English fallback.
 */
enum class PcPluralCategory {
    ONE,
    OTHER,
}

object PcLocalization {
    /** Resolve the effective catalogue code (`en`, `fr`, `ja`) for a stored preference. */
    fun resolveLanguage(
        preference: LanguagePreference,
        systemLang: String = systemLanguage(),
    ): String = LanguageResolver.resolve(preference.language, systemLang)

    /**
     * Resolve a U-63 core string key in [language] via `StringsTable`,
     * falling back to English if missing and substituting `{name}` vars.
     */
    fun t(
        key: String,
        language: String,
        vars: Map<String, String> = emptyMap(),
    ): String {
        val normalized = LanguageResolver.resolve(language, "en")
        return StringsTable.text(key, normalized, vars)
    }

    /**
     * Substitute `{0}`, `{1}`, ... positional arguments, mirroring
     * `LocalizationCatalogPolicy.h` and `MainWindow.xaml.cpp`.
     */
    fun formatPositional(pattern: String, vararg args: Any?): String {
        var out = pattern
        for (i in args.indices) {
            out = out.replace("{$i}", args[i]?.toString().orEmpty())
        }
        return out
    }

    /**
     * CLDR cardinal plural selection for shipped locales (`en`, `fr`, `ja`),
     * matching `LocalizationCatalogPolicy.h::selectPluralCategory`:
     * - `ja`: always `OTHER`
     * - `fr`: `0` and `1` -> `ONE`, otherwise `OTHER`
     * - `en` (default): `1` -> `ONE`, otherwise `OTHER`
     */
    fun selectPluralCategory(count: Int, language: String): PcPluralCategory {
        val base = LanguageResolver.gridCode(language).lowercase()
        return when (base) {
            "ja" -> PcPluralCategory.OTHER
            "fr" -> if (count == 0 || count == 1) PcPluralCategory.ONE else PcPluralCategory.OTHER
            else -> if (count == 1) PcPluralCategory.ONE else PcPluralCategory.OTHER
        }
    }

    /** Format a pluralized `{0}` pattern using [selectPluralCategory]. */
    fun plural(
        onePattern: String,
        otherPattern: String,
        count: Int,
        language: String,
    ): String {
        val chosen = if (selectPluralCategory(count, language) == PcPluralCategory.ONE) {
            onePattern
        } else {
            otherPattern
        }
        return formatPositional(chosen, count)
    }

    /** Localized Login window title bar text (e.g. "Linkpoint — Log in"). */
    fun loginWindowTitle(language: String): String =
        "Linkpoint — ${t(StringKeys.SCREEN_LOGIN, language)}"

    /** Localized avatar name field label. */
    fun avatarNameLabel(language: String): String =
        "${t(StringKeys.LOGIN_AVATAR_NAME, language)}:"

    /** Localized password field label. */
    fun passwordLabel(language: String): String =
        "${t(StringKeys.LOGIN_PASSWORD, language)}:"

    /** Localized Save profile button label. */
    fun saveProfileLabel(language: String): String =
        t(StringKeys.LOGIN_SAVE_PROFILE, language)

    /** Localized Remove profile button label. */
    fun removeProfileLabel(language: String): String =
        t(StringKeys.LOGIN_REMOVE_PROFILE, language)

    /** Localized active language status banner for the Settings · LANGUAGE section. */
    fun activeLanguageSummary(language: String): String {
        val resolved = LanguageResolver.resolve(language, "en")
        return "Active catalogue: ${LanguageResolver.nativeName(resolved)} · ${t(StringKeys.SCREEN_LOGIN, resolved)}"
    }
}
