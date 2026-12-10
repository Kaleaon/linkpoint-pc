// LoginMfaPolicy.h — Windows mirror of the Android MFA hardening
// contract (Android PR64 e46dd861), mirror cycle 418.
//
// Pure C++ header/logic only: no WinRT, no UI, no credential storage.
// The WinUI shell has no live login surface yet, so this pins the
// shared contract (token sanitising, failure-reason resolution,
// rejected-code detection, remember-me hash handling, and the MFA
// field/submit UI rules) for the desktop login screen to express in
// its own mouse/keyboard parameters when that surface lands. No live
// wiring is claimed by this header.
//
// Strings are UTF-16 (std::u16string), matching WinRT text; every
// code point named by the contract is in the BMP.
//
// UNVERIFIED-ON-WINDOWS: authored and host-compiled on Linux only;
// no MSVC/WinUI compile has run.
#pragma once

#include <cstddef>
#include <optional>
#include <string>
#include <vector>

namespace linkpoint::login_mfa {

inline constexpr std::size_t kMfaTokenMaxLength = 32;

// --- Character classes ----------------------------------------------------

inline bool isStrippedWhitespace(char16_t c) {
    switch (c) {
        case u' ': case u'\t': case u'\n': case u'\r': case u'\v': case u'\f':
        case 0x0085:  // next line
        case 0x00A0:  // no-break space
        case 0x1680:  // ogham space mark
        case 0x2007:  // figure space
        case 0x2028:  // line separator
        case 0x2029:  // paragraph separator
        case 0x202F:  // narrow no-break space
        case 0x205F:  // medium mathematical space
        case 0x3000:  // ideographic space
            return true;
        default:
            return c >= 0x2000 && c <= 0x200A;  // en/em/thin/hair spaces etc.
    }
}

inline bool isStrippedDash(char16_t c) {
    // '-' plus U+2010..U+2015 (hyphen through horizontal bar) and
    // U+2212 (minus sign) — the separators authenticator apps and
    // copy/paste commonly inject into grouped codes.
    return c == u'-' || (c >= 0x2010 && c <= 0x2015) || c == 0x2212;
}

// --- (1) Token sanitising -------------------------------------------------
// Strip whitespace (incl. U+00A0/U+2007/U+202F) and dashes
// ('-' + U+2010..U+2015 + U+2212), then cap at 32 characters.
inline std::u16string sanitizeMfaToken(const std::u16string& input) {
    std::u16string out;
    out.reserve(input.size() < kMfaTokenMaxLength ? input.size()
                                                  : kMfaTokenMaxLength);
    for (char16_t c : input) {
        if (isStrippedWhitespace(c) || isStrippedDash(c)) continue;
        out.push_back(c);
        if (out.size() == kMfaTokenMaxLength) break;
    }
    return out;
}

// --- (2) Failure fields ---------------------------------------------------
// mfa_hash is trimmed; empty after trimming becomes null (absent),
// never a stored empty string.
inline std::optional<std::u16string> normalizeMfaHash(
    const std::optional<std::u16string>& hash) {
    if (!hash) return std::nullopt;
    std::size_t begin = 0;
    std::size_t end = hash->size();
    while (begin < end && isStrippedWhitespace((*hash)[begin])) ++begin;
    while (end > begin && isStrippedWhitespace((*hash)[end - 1])) --end;
    if (begin == end) return std::nullopt;
    return hash->substr(begin, end - begin);
}

// Known-reason lookup: a recognised `reason` wins; otherwise fall
// back to `error_code` (itself looked up the same way); if neither is
// known, the raw reason (or error_code when reason is empty) is kept
// so the failure is never silently blanked. The caller supplies the
// known set from the base login contract; "mfa_failure" is always
// known (it is named by this contract).
inline std::u16string resolveFailureReason(
    const std::u16string& reason, const std::u16string& errorCode,
    const std::vector<std::u16string>& knownReasons) {
    auto known = [&](const std::u16string& value) {
        if (value == u"mfa_failure") return true;
        for (const auto& k : knownReasons) {
            if (k == value) return true;
        }
        return false;
    };
    if (!reason.empty() && known(reason)) return reason;
    if (!errorCode.empty() && known(errorCode)) return errorCode;
    if (!errorCode.empty() && reason.empty()) return errorCode;
    if (!reason.empty() && !known(reason) && !errorCode.empty()) {
        return errorCode;  // unknown reason: error_code is the fallback
    }
    return reason;
}

// --- (3) Rejected-code detection ------------------------------------------
// A failure counts as a rejected MFA code when the code is
// "mfa_failed", the reason is "mfa_failure", or a (sanitised) token
// was actually submitted.
inline bool isRejectedMfaCode(const std::u16string& code,
                              const std::u16string& reason,
                              const std::u16string& submittedToken) {
    return code == u"mfa_failed" || reason == u"mfa_failure" ||
           !sanitizeMfaToken(submittedToken).empty();
}

// --- (4) Remember-me hash handling ----------------------------------------
// remember=false clears any stored MFA hash; remember=true saves the
// (normalised) hash from this login.
inline std::optional<std::u16string> resolveStoredMfaHash(
    bool remember, const std::optional<std::u16string>& loginHash) {
    if (!remember) return std::nullopt;
    return normalizeMfaHash(loginHash);
}

// --- (5) MFA UI logic -----------------------------------------------------

enum class LoginPhase {
    Idle,
    Working,
    NeedsMfa,
    Failed,
};

// Show the MFA field when challenged, on the Linden grids
// (agni/aditi, where MFA may be required), or once the user has
// typed something into it.
inline bool showMfaField(LoginPhase phase, const std::u16string& grid,
                         const std::u16string& input) {
    if (phase == LoginPhase::NeedsMfa) return true;
    if (!input.empty()) return true;
    std::u16string g;
    for (char16_t c : grid) {
        if (isStrippedWhitespace(c)) continue;
        g.push_back((c >= u'A' && c <= u'Z')
                        ? static_cast<char16_t>(c - u'A' + u'a')
                        : c);
    }
    return g == u"agni" || g == u"aditi";
}

// Input filter: keep alphanumerics, space, and dash only, cap 32.
inline std::u16string filterMfaInput(const std::u16string& input) {
    std::u16string out;
    for (char16_t c : input) {
        const bool alnum = (c >= u'0' && c <= u'9') ||
                           (c >= u'A' && c <= u'Z') ||
                           (c >= u'a' && c <= u'z');
        if (!alnum && c != u' ' && c != u'-') continue;
        out.push_back(c);
        if (out.size() == kMfaTokenMaxLength) break;
    }
    return out;
}

struct SubmitInputs {
    LoginPhase phase = LoginPhase::Idle;
    std::u16string name;
    std::u16string password;
    bool tosAccepted = false;
    bool customStart = false;
    std::u16string startDestination;
    std::u16string mfaInput;
};

inline bool isBlank(const std::u16string& value) {
    for (char16_t c : value) {
        if (!isStrippedWhitespace(c)) return false;
    }
    return true;
}

// Submit gates: not already Working, non-blank name, non-empty
// password, ToS accepted, a destination when a custom start is
// chosen, and a non-empty sanitised token when MFA is required.
inline bool canSubmit(const SubmitInputs& in) {
    if (in.phase == LoginPhase::Working) return false;
    if (isBlank(in.name)) return false;
    if (in.password.empty()) return false;
    if (!in.tosAccepted) return false;
    if (in.customStart && isBlank(in.startDestination)) return false;
    if (in.phase == LoginPhase::NeedsMfa &&
        sanitizeMfaToken(in.mfaInput).empty()) {
        return false;
    }
    return true;
}

// --- (6) Account/grid change + error + label ------------------------------

struct MfaUiState {
    std::u16string input;
    LoginPhase phase = LoginPhase::Idle;
    bool error = false;
};

// Error shows when a code was rejected and the (sanitised) field is
// now empty — i.e. the user still owes a fresh code.
inline bool mfaError(bool rejectedCode, const std::u16string& input) {
    return rejectedCode && sanitizeMfaToken(input).empty();
}

// Switching account or grid clears the MFA input and prompt
// (NeedsMfa/Failed return to Idle; Working is left alone), and the
// error flag follows the formula above on the cleared field.
inline MfaUiState onAccountOrGridChange(MfaUiState state,
                                        bool rejectedCode) {
    state.input.clear();
    if (state.phase == LoginPhase::NeedsMfa ||
        state.phase == LoginPhase::Failed) {
        state.phase = LoginPhase::Idle;
    }
    state.error = mfaError(rejectedCode, state.input);
    return state;
}

inline const char* submitLabel(LoginPhase phase) {
    return phase == LoginPhase::NeedsMfa ? "Verify & Log in" : "Log in";
}

// --- Self-test (authored checks; not wired into the app) ------------------
inline int runLoginMfaPolicySelfTest() {
    int failures = 0;
    auto check = [&](bool ok) {
        if (!ok) ++failures;
    };

    // (1) sanitize: whitespace/NBSP/figure/narrow spaces + all dashes.
    check(sanitizeMfaToken(u" 123 456 ") == u"123456");
    check(sanitizeMfaToken(u"123\u00A0456\u2007789\u202F0") == u"1234567890");
    check(sanitizeMfaToken(u"123-456") == u"123456");
    check(sanitizeMfaToken(u"1\u20102\u20113\u20124\u20135\u20146\u20157\u22128") ==
          u"12345678");
    check(sanitizeMfaToken(u"\t12\n34\r") == u"1234");
    check(sanitizeMfaToken(std::u16string(40, u'7')).size() == 32);
    check(sanitizeMfaToken(u"").empty());
    check(sanitizeMfaToken(u" - \u00A0 ").empty());

    // (2) failure reason fallback + mfa_hash normalisation.
    const std::vector<std::u16string> known = {u"key", u"presence"};
    check(resolveFailureReason(u"mfa_failure", u"other", known) ==
          u"mfa_failure");
    check(resolveFailureReason(u"key", u"mfa_failure", known) == u"key");
    check(resolveFailureReason(u"mystery", u"presence", known) == u"presence");
    check(resolveFailureReason(u"mystery", u"alsomystery", known) ==
          u"alsomystery");
    check(resolveFailureReason(u"", u"presence", known) == u"presence");
    check(resolveFailureReason(u"mystery", u"", known) == u"mystery");
    check(normalizeMfaHash(std::nullopt) == std::nullopt);
    check(normalizeMfaHash(std::optional<std::u16string>(u"  ")) ==
          std::nullopt);
    check(normalizeMfaHash(std::optional<std::u16string>(u" abc ")) ==
          std::optional<std::u16string>(u"abc"));

    // (3) rejected code.
    check(isRejectedMfaCode(u"mfa_failed", u"", u""));
    check(isRejectedMfaCode(u"", u"mfa_failure", u""));
    check(isRejectedMfaCode(u"key", u"key", u"123456"));
    check(!isRejectedMfaCode(u"key", u"key", u""));
    check(!isRejectedMfaCode(u"key", u"key", u" - "));

    // (4) remember-me.
    check(resolveStoredMfaHash(false, std::optional<std::u16string>(u"h")) ==
          std::nullopt);
    check(resolveStoredMfaHash(true, std::optional<std::u16string>(u" h ")) ==
          std::optional<std::u16string>(u"h"));
    check(resolveStoredMfaHash(true, std::nullopt) == std::nullopt);

    // (5) field visibility, input filter, submit gates.
    check(showMfaField(LoginPhase::NeedsMfa, u"osgrid", u""));
    check(showMfaField(LoginPhase::Idle, u"agni", u""));
    check(showMfaField(LoginPhase::Idle, u"aditi", u""));
    check(!showMfaField(LoginPhase::Idle, u"osgrid", u""));
    check(showMfaField(LoginPhase::Idle, u"osgrid", u"1"));
    check(filterMfaInput(u"12a!@# 34-56") == u"12a 34-56");
    check(filterMfaInput(std::u16string(40, u'1')).size() == 32);

    SubmitInputs ok;
    ok.name = u"Test Resident";
    ok.password = u"secret";
    ok.tosAccepted = true;
    check(canSubmit(ok));
    SubmitInputs working = ok;
    working.phase = LoginPhase::Working;
    check(!canSubmit(working));
    SubmitInputs blankName = ok;
    blankName.name = u"   ";
    check(!canSubmit(blankName));
    SubmitInputs noPassword = ok;
    noPassword.password.clear();
    check(!canSubmit(noPassword));
    SubmitInputs noTos = ok;
    noTos.tosAccepted = false;
    check(!canSubmit(noTos));
    SubmitInputs customNoDest = ok;
    customNoDest.customStart = true;
    check(!canSubmit(customNoDest));
    SubmitInputs customDest = customNoDest;
    customDest.startDestination = u"Home";
    check(canSubmit(customDest));
    SubmitInputs needsMfa = ok;
    needsMfa.phase = LoginPhase::NeedsMfa;
    check(!canSubmit(needsMfa));
    needsMfa.mfaInput = u" - ";
    check(!canSubmit(needsMfa));
    needsMfa.mfaInput = u"123 456";
    check(canSubmit(needsMfa));

    // (6) account/grid change, error, label.
    MfaUiState challenged{u"123456", LoginPhase::NeedsMfa, false};
    MfaUiState cleared = onAccountOrGridChange(challenged, true);
    check(cleared.input.empty());
    check(cleared.phase == LoginPhase::Idle);
    check(cleared.error);  // rejected && sanitised empty
    MfaUiState failed{u"1", LoginPhase::Failed, false};
    check(onAccountOrGridChange(failed, false).phase == LoginPhase::Idle);
    check(!onAccountOrGridChange(failed, false).error);
    MfaUiState workingState{u"1", LoginPhase::Working, false};
    check(onAccountOrGridChange(workingState, false).phase ==
          LoginPhase::Working);
    check(mfaError(true, u""));
    check(!mfaError(true, u"123"));
    check(!mfaError(false, u""));
    check(std::string(submitLabel(LoginPhase::NeedsMfa)) ==
          "Verify & Log in");
    check(std::string(submitLabel(LoginPhase::Idle)) == "Log in");

    return failures;
}

}  // namespace linkpoint::login_mfa
