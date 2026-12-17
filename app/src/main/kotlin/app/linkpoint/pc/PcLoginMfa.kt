package app.linkpoint.pc

/**
 * MFA hardening contract for the Windows bridge (`app/`), ported directly
 * from `winui/LinkpointWinUI/LoginMfaPolicy.h` (Android PR #64 `e46dd861`,
 * mirror cycle 418) so Windows users receive the hardened MFA behavior in
 * `LinkpointPC.exe` without waiting on the unshipped WinUI shell.
 *
 * Covers:
 * 1. Token sanitization (Unicode whitespace incl. NBSP/figure/narrow spaces
 *    and hyphen/dash/minus separators stripped; capped at 32 characters).
 * 2. Failure-reason resolution and `mfa_hash` normalization (empty -> null).
 * 3. Rejected-code detection (`mfa_failed`, `mfa_failure`, or non-empty
 *    sanitized submitted token).
 * 4. Remember-me hash handling (`remember=false` clears stored hash).
 * 5. MFA UI visibility, input filtering, submit gates, account/grid-change
 *    reset, error indicator, and submit button label.
 */
enum class PcLoginPhase {
    IDLE,
    WORKING,
    NEEDS_MFA,
    FAILED,
}

data class PcLoginSubmitInputs(
    val phase: PcLoginPhase = PcLoginPhase.IDLE,
    val name: String = "",
    val password: String = "",
    val tosAccepted: Boolean = false,
    val customStart: Boolean = false,
    val startDestination: String = "",
    val mfaInput: String = "",
)

data class PcMfaUiState(
    val input: String = "",
    val phase: PcLoginPhase = PcLoginPhase.IDLE,
    val error: Boolean = false,
)

object PcLoginMfa {
    const val MFA_TOKEN_MAX_LENGTH: Int = 32

    fun isStrippedWhitespace(c: Char): Boolean = when (c) {
        ' ', '\t', '\n', '\r', '\u000B', '\u000C',
        '\u0085', // next line
        '\u00A0', // no-break space
        '\u1680', // ogham space mark
        '\u2007', // figure space
        '\u2028', // line separator
        '\u2029', // paragraph separator
        '\u202F', // narrow no-break space
        '\u205F', // medium mathematical space
        '\u3000', // ideographic space
        -> true
        else -> c in '\u2000'..'\u200A'
    }

    fun isStrippedDash(c: Char): Boolean =
        c == '-' || c in '\u2010'..'\u2015' || c == '\u2212'

    /**
     * Strip whitespace (including Unicode spaces) and dashes (`-`,
     * U+2010..U+2015, U+2212), then cap at [MFA_TOKEN_MAX_LENGTH].
     */
    fun sanitizeMfaToken(input: String): String {
        val out = StringBuilder(minOf(input.length, MFA_TOKEN_MAX_LENGTH))
        for (c in input) {
            if (isStrippedWhitespace(c) || isStrippedDash(c)) continue
            out.append(c)
            if (out.length == MFA_TOKEN_MAX_LENGTH) break
        }
        return out.toString()
    }

    /** Trim whitespace from `mfa_hash`; empty after trimming becomes null. */
    fun normalizeMfaHash(hash: String?): String? {
        if (hash == null) return null
        var begin = 0
        var end = hash.length
        while (begin < end && isStrippedWhitespace(hash[begin])) begin++
        while (end > begin && isStrippedWhitespace(hash[end - 1])) end--
        return if (begin == end) null else hash.substring(begin, end)
    }

    /**
     * Known-reason lookup: a recognized `reason` wins; otherwise fall back to
     * `errorCode`; if neither is known, keep `errorCode` when present (or raw
     * `reason`) so failures are never silently blanked. `"mfa_failure"` is
     * always known.
     */
    fun resolveFailureReason(
        reason: String,
        errorCode: String,
        knownReasons: Collection<String>,
    ): String {
        fun isKnown(value: String): Boolean =
            value == "mfa_failure" || value in knownReasons

        if (reason.isNotEmpty() && isKnown(reason)) return reason
        if (errorCode.isNotEmpty() && isKnown(errorCode)) return errorCode
        if (errorCode.isNotEmpty() && reason.isEmpty()) return errorCode
        if (reason.isNotEmpty() && !isKnown(reason) && errorCode.isNotEmpty()) {
            return errorCode
        }
        return reason
    }

    /**
     * True when a login failure represents a rejected MFA code: `code == "mfa_failed"`,
     * `reason == "mfa_failure"`, or a non-empty sanitized token was submitted.
     */
    fun isRejectedMfaCode(
        code: String,
        reason: String,
        submittedToken: String,
    ): Boolean =
        code == "mfa_failed" ||
            reason == "mfa_failure" ||
            sanitizeMfaToken(submittedToken).isNotEmpty()

    /**
     * Remember-me hash resolution: `remember=false` clears any stored hash;
     * `remember=true` persists the normalized hash.
     */
    fun resolveStoredMfaHash(remember: Boolean, loginHash: String?): String? =
        if (!remember) null else normalizeMfaHash(loginHash)

    /**
     * Show the MFA field when challenged (`NEEDS_MFA`), on Linden grids
     * (`agni`/`aditi`), or when the user has already typed input.
     */
    fun showMfaField(phase: PcLoginPhase, grid: String, input: String): Boolean {
        if (phase == PcLoginPhase.NEEDS_MFA) return true
        if (input.isNotEmpty()) return true
        val normalizedGrid = buildString(grid.length) {
            for (c in grid) {
                if (isStrippedWhitespace(c)) continue
                append(if (c in 'A'..'Z') (c - 'A' + 'a'.code).toChar() else c)
            }
        }
        return normalizedGrid == "agni" || normalizedGrid == "aditi"
    }

    /** Keep ASCII alphanumerics, space, and `-` only, capped at 32 characters. */
    fun filterMfaInput(input: String): String {
        val out = StringBuilder(minOf(input.length, MFA_TOKEN_MAX_LENGTH))
        for (c in input) {
            val alnum = c in '0'..'9' || c in 'A'..'Z' || c in 'a'..'z'
            if (!alnum && c != ' ' && c != '-') continue
            out.append(c)
            if (out.length == MFA_TOKEN_MAX_LENGTH) break
        }
        return out.toString()
    }

    fun isBlank(value: String): Boolean {
        for (c in value) {
            if (!isStrippedWhitespace(c)) return false
        }
        return true
    }

    /** Submit gate matching `LoginMfaPolicy.h::canSubmit`. */
    fun canSubmit(inputs: PcLoginSubmitInputs): Boolean {
        if (inputs.phase == PcLoginPhase.WORKING) return false
        if (isBlank(inputs.name)) return false
        if (inputs.password.isEmpty()) return false
        if (!inputs.tosAccepted) return false
        if (inputs.customStart && isBlank(inputs.startDestination)) return false
        if (inputs.phase == PcLoginPhase.NEEDS_MFA && sanitizeMfaToken(inputs.mfaInput).isEmpty()) {
            return false
        }
        return true
    }

    /** True when a code was rejected and the sanitized field is currently empty. */
    fun mfaError(rejectedCode: Boolean, input: String): Boolean =
        rejectedCode && sanitizeMfaToken(input).isEmpty()

    /**
     * Switching account or grid clears the MFA input and resets `NEEDS_MFA` /
     * `FAILED` back to `IDLE` (`WORKING` is preserved).
     */
    fun onAccountOrGridChange(state: PcMfaUiState, rejectedCode: Boolean): PcMfaUiState {
        val nextPhase = when (state.phase) {
            PcLoginPhase.NEEDS_MFA, PcLoginPhase.FAILED -> PcLoginPhase.IDLE
            else -> state.phase
        }
        return PcMfaUiState(
            input = "",
            phase = nextPhase,
            error = mfaError(rejectedCode, ""),
        )
    }

    fun submitLabel(phase: PcLoginPhase): String =
        if (phase == PcLoginPhase.NEEDS_MFA) "Verify & Log in" else "Log in"
}
