// XmlXxePolicy.h — Windows mirror of Android PR #90
// 90d3ee76d7a34545a2f6ca1fe463cf3372dbcfc0 "Consolidate
// XXE-hardened DOM parsers into internal XmlSupport"
// (merge f089254e; 7 files +341/-172, XmlSupportTest +221),
// mirror cycle 453.
//
// Android semantics pinned from the 90d3ee76 diff via the PAT
// route (gh.py GET, GH_LIMIT=1000000): PR #90 is a
// CONSOLIDATION, not new hardening. The five former inline
// DocumentBuilderFactory copies (Llsd, Login grid-info,
// XmlRpc, ColladaToGltfConverter, MeshUploadEncoder) already
// set exactly:
//   disallow-doctype-decl          = true
//   external-general-entities      = false
//   external-parameter-entities    = false
//   expandEntityReferences         = false
// (feature-set failures swallowed via runCatching), and the
// duplicated escape() helpers already escaped & < > only.
// XmlSupport adds: one copy of the above, childElements /
// firstChildByTag / childElementsByTag (direct children only,
// null parent -> empty/null), and escapeXml(text,
// escapeQuotes=false) where quote mode additionally escapes
// " -> &quot; and ' -> &apos;. XmlSupportTest pins: XXE and
// bare DOCTYPE rejected (SAXParseException at the parser;
// XmlRpc wraps as IllegalArgumentException "not valid XML";
// grid-info returns null; Collada converter wraps as
// "Invalid Collada (.dae) XML: ..."), traversal direct-only,
// escape default/quote modes, LLSD/XML-RPC round-trips.
//
// Windows audit (cycle 453): the WinUI C++ shell has NO live
// XML parser today (no MSXML, no Windows.Data.Xml.Dom
// LoadXml, no tinyxml/pugixml/libxml in tree — XAML/resw/
// app.manifest are build-time only). The bridge (Kotlin)
// Collada parsers already carried the exact PR #90 features
// inline and are consolidated into PcXmlSupport.kt this
// cycle; LLSD/XML-RPC/grid-info parsing is core-owned.
// This header is therefore the CONTRACT any future WinUI XML
// surface (LLSD caps, grid-info, Collada/mesh, settings)
// must satisfy before it lands, in Windows parameters:
//   - DOCTYPE prohibited outright (WinRT XmlLoadSettings
//     ProhibitDTD=true; MSXML prohibitDTD=true) — a DOCTYPE
//     is a parse FAILURE, never a resolved DTD.
//   - External entities/DTDs never resolved (WinRT
//     ResolveExternals=false; MSXML resolveExternals=false,
//     validateOnParse=false) and entity references never
//     expanded into content.
//   - Escaping on write is escapeXml below: & < > always,
//     quotes only in attribute context (escapeQuotes=true).
//   - Failure shapes mirror Android per surface: hard parse
//     error for LLSD/Collada, wrapped "not valid XML" for
//     XML-RPC, null/fallback for grid-info probe.
// UNVERIFIED-ON-WINDOWS: no MSVC compile here; the self-test
// vectors below are source-level and run when the shell's
// native test harness lands.
#pragma once

#include <string>
#include <string_view>

namespace linkpoint::xml_xxe {

// The three PR #90 feature URIs and their pinned values, kept
// verbatim so a future JNI/base bridge or audit can compare
// 1:1. expandEntityReferences is pinned false alongside.
inline constexpr const char* kDisallowDoctypeDeclFeature =
    "http://apache.org/xml/features/disallow-doctype-decl";
inline constexpr bool kDisallowDoctypeDecl = true;
inline constexpr const char* kExternalGeneralEntitiesFeature =
    "http://xml.org/sax/features/external-general-entities";
inline constexpr bool kExternalGeneralEntities = false;
inline constexpr const char* kExternalParameterEntitiesFeature =
    "http://xml.org/sax/features/external-parameter-entities";
inline constexpr bool kExternalParameterEntities = false;
inline constexpr bool kExpandEntityReferences = false;

// Required Windows-parser settings (see header): any WinUI
// XML load that cannot set all three must not parse
// untrusted XML at all.
inline constexpr bool kProhibitDtd = true;
inline constexpr bool kResolveExternals = false;
inline constexpr bool kValidateOnParse = false;

// True when the document carries a DOCTYPE declaration and
// must be rejected before/without entity resolution. This is
// a contract predicate for pre-screening and tests; the
// parser's own ProhibitDTD setting remains the enforcement.
inline bool containsDoctypeDecl(std::string_view xml) {
    return xml.find("<!DOCTYPE") != std::string_view::npos;
}

// PR #90 escapeXml, byte-identical rules: & < > always;
// " and ' only when escapeQuotes (attribute context).
inline std::string escapeXml(std::string_view text,
                             bool escapeQuotes = false) {
    std::string out;
    out.reserve(text.size());
    for (char c : text) {
        switch (c) {
        case '&':
            out += "&amp;";
            break;
        case '<':
            out += "&lt;";
            break;
        case '>':
            out += "&gt;";
            break;
        case '"':
            out += escapeQuotes ? "&quot;" : "\"";
            break;
        case '\'':
            out += escapeQuotes ? "&apos;" : "'";
            break;
        default:
            out += c;
            break;
        }
    }
    return out;
}

struct SelfTestResult {
    int checks = 0;
    int failures = 0;
};

inline SelfTestResult xmlXxeSelfTest() {
    SelfTestResult r;
    auto check = [&r](bool cond) {
        ++r.checks;
        if (!cond) ++r.failures;
    };

    // Pinned feature values (PR #90 XXE_FEATURES + expand).
    check(kDisallowDoctypeDecl);
    check(!kExternalGeneralEntities);
    check(!kExternalParameterEntities);
    check(!kExpandEntityReferences);
    check(kProhibitDtd && !kResolveExternals &&
          !kValidateOnParse);

    // DOCTYPE pre-screen: XXE, bare DOCTYPE, entity
    // expansion all carry one; plain XML does not.
    check(containsDoctypeDecl(
        "<!DOCTYPE llsd [<!ENTITY xxe SYSTEM "
        "\"file:///etc/passwd\">]><llsd/>"));
    check(containsDoctypeDecl("<!DOCTYPE root><root/>"));
    check(!containsDoctypeDecl(
        "<llsd><string>a &amp; b</string></llsd>"));
    check(!containsDoctypeDecl(""));

    // escapeXml default mode (XmlSupportTest vectors).
    check(escapeXml("") == "");
    check(escapeXml("plain text 123") == "plain text 123");
    check(escapeXml("a & b <tag> \"quoted\" 'single'") ==
          "a &amp; b &lt;tag&gt; \"quoted\" 'single'");
    // escapeXml quote mode.
    check(escapeXml("a & b <tag> \"quoted\" 'single'", true) ==
          "a &amp; b &lt;tag&gt; &quot;quoted&quot; "
          "&apos;single&apos;");
    return r;
}

} // namespace linkpoint::xml_xxe
