package app.linkpoint.pc

/**
 * Saved accounts on login (mirror cycle 341 — Android a60b1d1c
 * "feat(viewer): add new UI layout packs and movement preferences",
 * remote Linkpoint-Android head d7557524; the movement enums in the
 * same Android file already landed as cycle 338, this is the
 * saved-accounts half).
 *
 * Android sources, blob-verified against a60b1d1c via the Git Database
 * API this cycle (do not trust the brief alone):
 * - `data/SavedAccountProfiles.kt` blob 9863ad16 (96 lines):
 *   SavedAccountProfile + SavedAccountCodec, lines 30–95.
 * - `data/Prefs.kt` blob 10a46f9e: loadSavedAccounts /
 *   upsertSavedAccount / removeSavedAccount — one SharedPreferences
 *   string key "saved_account_profiles", codec-encoded.
 * - `ViewerHost.kt` (same commit): `savedAccounts` StateFlow loaded
 *   at start; on a successful login with remember on, upsert with
 *   lastLoginMs = now; removeSavedAccount clears the saved Keystore
 *   password too; switchToSavedAccount logs out first, then auto-signs
 *   in iff a saved password exists AND the grid ToS is accepted,
 *   else lands on LoginScreen pre-filled for that alt.
 * - `ui/LoginScreen.kt` (same commit, +205): the "Saved Accounts"
 *   chip row — one horizontally-scrolling chip per account,
 *   "name · Grid label", selected when grid + name match the form;
 *   tapping fills grid, name and start location (uri: starts go
 *   through SlurlParser); the password field is NOT filled from the
 *   profile (passwordEditedManually = false — the saved password, if
 *   any, is supplied by the SecretStore at login time).
 *
 * WINDOWS TRANSLATION (never a copy of the Compose UI):
 * - The bridge already had the O3 saved-profile mechanism
 *   (PcLoginProfile + the login-form dropdown + SAVE/REMOVE,
 *   Main.kt): this cycle extends it with the three Android deltas
 *   it was missing — (1) lastLoginMs + most-recent-first ordering
 *   (Android's decode sorts by lastLoginMs desc), (2) auto-upsert
 *   on every successful login (Main.onLoggedIn), (3) this file's
 *   verbatim codec + model as the parity reference. The dropdown IS
 *   the Windows expression of Android's chip row (same data, same
 *   one-tap fill, same never-the-password rule).
 * - NO PASSWORD IS EVER STORED — Android keeps passwords/MFA hashes
 *   strictly inside a Keystore-backed SecretStore, and the bridge
 *   stores no password anywhere at all (AppConfig's own rule). The
 *   schema here has no credential field by construction. Consequences
 *   recorded honestly: removeSavedAccount's alsoClearPassword half
 *   is a no-op on Windows (nothing to clear), and switchToSavedAccount
 *   can never auto-sign-in here — selecting a profile pre-fills the
 *   form (applySelectedProfile, already present) and the user types
 *   the password. No switch function is added that would pretend
 *   otherwise.
 * - Android's `remember` gate on upsert has no Windows counterpart:
 *   the bridge has no remember toggle — it always persists the
 *   last-used name + grid — so every successful login records the
 *   profile, which is the direct translation of Android's
 *   `remember && name non-empty` gate under this shell's standing
 *   behaviour.
 * - Android's model has no customUrl field (a custom grid is just a
 *   key there). The bridge's PcLoginProfile keeps customUrl; the
 *   conversion below drops it going into the Android model and
 *   restores "" coming back — the Windows store (indexed properties)
 *   stays the source of truth, never the codec text.
 * - WinUI 3 position: no second UI is built in this chunk. This
 *   file + the AppConfig/Main wiring are the parity reference the
 *   WinUI 3 shell re-expresses (saved-account chips on its own login
 *   surface, same fields, same ordering, same no-password rule).
 *   UNVERIFIED-ON-WINDOWS until Joe runs it on his PC.
 *
 * Nothing here touches linkpoint-base (U-67 in flight).
 */

/**
 * One saved resident account profile — Android's SavedAccountProfile
 * verbatim (field names, defaults, identity rule).
 */
data class PcSavedAccountProfile(
    val gridKey: String,
    val gridLabel: String,
    val residentName: String,
    val startLocation: String = "last",
    val lastLoginMs: Long = 0L,
) {
    /** "gridKey|residentName", both trimmed + lowercased (Android's rule, Locale.US). */
    fun normalizedIdentity(): String =
        "${gridKey.trim().lowercase()}|${residentName.trim().lowercase()}"

    /** The login-form chip label: "name · Grid label" (Android's LoginScreen chip). */
    val chipLabel: String get() = "$residentName · $gridLabel"

    /** Into the bridge's own store model (gridLabel falls back to the key; customUrl is not carried — see header). */
    fun toPcLoginProfile(): PcLoginProfile =
        PcLoginProfile.sanitized(residentName, gridKey, "", startLocation)
            .copy(lastLoginMs = lastLoginMs)

    companion object {
        /** From the bridge's store model; [gridLabel] defaults to the grid key (Android stores the label, the bridge derives it). */
        fun fromPcLoginProfile(profile: PcLoginProfile, gridLabel: String = profile.gridKey): PcSavedAccountProfile =
            PcSavedAccountProfile(
                gridKey = profile.gridKey,
                gridLabel = gridLabel.ifBlank { profile.gridKey },
                residentName = profile.name,
                startLocation = profile.start,
                lastLoginMs = profile.lastLoginMs,
            )
    }
}

/**
 * Android's chip `selected` rule (LoginScreen.kt, a60b1d1c, +205 hunk
 * @@ -347 — the saved-accounts chip row): the account whose gridKey
 * matches the form's grid (case-insensitive) AND whose residentName
 * matches the form's name trimmed (case-insensitive) is the selected
 * chip. First match wins; a blank form name never matches (blank
 * names can never be saved, so no stored profile has one).
 *
 * Mirror cycle 345: the bridge already had the chip row's fill half
 * (applySelectedProfile) and the upsert half (cycle 341); the live
 * `selected` derivation was the missing piece — the dropdown kept
 * showing a stale profile after the name/grid were edited by hand.
 * The LoginWindow derives its dropdown selection from this function
 * on every name/grid edit; it never fills from it (filling stays a
 * tap/pick action, as on Android).
 */
fun matchingSavedProfile(
    profiles: List<PcSavedAccountProfile>,
    gridKey: String,
    residentName: String,
): PcSavedAccountProfile? {
    val name = residentName.trim()
    if (name.isEmpty()) return null
    return profiles.firstOrNull {
        it.gridKey.equals(gridKey, ignoreCase = true) &&
            it.residentName.equals(name, ignoreCase = true)
    }
}

/**
 * Dependency-free wire codec for persisting [PcSavedAccountProfile]
 * lists — Android's SavedAccountCodec verbatim (same escaping, same
 * decode rules): one profile per line, `|`-separated
 * `gridKey|gridLabel|residentName|startLocation|lastLoginMs`;
 * `\` → `\\`, `|` → `\p`, newlines stripped on encode; decode
 * skips blank / short / blank-identity lines, dedupes by
 * [PcSavedAccountProfile.normalizedIdentity] (first wins), blanks
 * default (gridLabel → gridKey, start → "last", lastLoginMs → 0),
 * and sorts most-recent-first by lastLoginMs.
 */
object PcSavedAccountCodec {
    private fun esc(s: String): String =
        s.replace("\\", "\\\\").replace("|", "\\p").replace("\n", "")

    private fun unesc(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    '\\' -> sb.append('\\')
                    'p' -> sb.append('|')
                    else -> sb.append(s[i + 1])
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    fun encode(profiles: List<PcSavedAccountProfile>): String =
        profiles.joinToString("\n") { p ->
            "${esc(p.gridKey)}|${esc(p.gridLabel)}|${esc(p.residentName)}|${esc(p.startLocation)}|${p.lastLoginMs}"
        }

    fun decode(raw: String?): List<PcSavedAccountProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = ArrayList<PcSavedAccountProfile>()
        val seen = HashSet<String>()
        for (line in raw.lineSequence()) {
            if (line.isBlank()) continue
            val parts = line.split('|')
            if (parts.size < 5) continue
            val gridKey = unesc(parts[0]).trim()
            val gridLabel = unesc(parts[1]).trim()
            val name = unesc(parts[2]).trim()
            val start = unesc(parts[3]).trim().ifBlank { "last" }
            val lastMs = parts[4].toLongOrNull() ?: 0L
            if (gridKey.isBlank() || name.isBlank()) continue
            val profile = PcSavedAccountProfile(gridKey, gridLabel.ifBlank { gridKey }, name, start, lastMs)
            if (seen.add(profile.normalizedIdentity())) {
                out += profile
            }
        }
        return out.sortedByDescending { it.lastLoginMs }
    }
}
