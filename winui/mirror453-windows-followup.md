# Mirror cycle 453 — Windows follow-up (XmlSupport XXE consolidation)

Target: Android PR #90, merge `f089254e`, commit
`90d3ee76d7a34545a2f6ca1fe463cf3372dbcfc0` "Consolidate
XXE-hardened DOM parsers into internal XmlSupport"
(7 files, +341/-172; `XmlSupportTest` +221), extracted via
the PAT route (`gh.py GET`, `GH_LIMIT=1000000`).

## What PR #90 actually is

A consolidation, not new hardening. All five former inline
parsers (LLSD, Login grid-info, XML-RPC, Collada converter,
mesh encoder) already set `disallow-doctype-decl=true`,
`external-general-entities=false`,
`external-parameter-entities=false`,
`expandEntityReferences=false`; the duplicated `escape()`
helpers already escaped `& < >` only. New shared surface:
`XmlSupport.parseDocument/newSafeDocumentBuilder`,
`childElements/firstChildByTag/childElementsByTag`
(direct children only, null parent → empty/null), and
`escapeXml(text, escapeQuotes=false)` (quote mode adds
`&quot;`/`&apos;`).

## Windows audit (every XML parse site in pc-seed)

Credited already-hardened — not re-mirrored:

- `PcColladaToGltfConverter.convert` and
  `PcMeshUploadEncoder.parseCollada`: exact PR #90 feature
  set inline. Consolidated into `PcXmlSupport.kt` this
  cycle; duplicated traversal helpers deleted.
- LLSD XML / XML-RPC / grid-info: no local parser in the
  Windows shell — core-owned (`Llsd.parseXml/toXml`
  consumed by Director/ObjectMedia/MediaPlayback/AO/
  blacklist). Inherits core XmlSupport; nothing to fix here.
- `AccessibilityRemap` settings sections: hand-rolled
  substring parser, never expands entities, so DOCTYPE/XXE
  cannot reach it. Its private `xmlEscape` (identical
  `& < >` rules) now delegates to `PcXmlSupport.escapeXml`;
  `xmlUnescape` stays local (PR #90 has no unescape;
  `&quot;`/`&apos;`/numeric refs remain undecoded —
  pre-existing, unchanged).
- WinUI C++: no live XML parser (no MSXML / WinRT
  `LoadXml` / tinyxml / pugixml / libxml). XAML, `.resw`,
  `app.manifest` are build-time only.
- `winui/generate_resw.py`: build-time tool over trusted
  in-repo catalogues; writes via `xml.sax.saxutils.escape`
  (attribute value additionally quote-escaped), reads its
  own generated `.resw` with ElementTree for checking.
  Not an untrusted-input surface; no change.

Fixed / landed this cycle:

- `app/.../PcXmlSupport.kt` (new): PR #90 logic verbatim
  in Windows-bridge parameters.
- Both Collada parsers + AccessibilityRemap escape rewired
  onto it (−68 lines of duplication).
- `SelfTest.runMirrorCycle453XmlChecks`: 11 vectors —
  XXE/bare-DOCTYPE/billion-laughs rejection, plain XML +
  predefined entities accepted, direct-children traversal
  + null parents, escape default/quote modes, both Collada
  entry points reject XXE (converter error wrapping kept),
  minimal Collada still parses, remap serialisation
  escaping.
- `winui/LinkpointWinUI/XmlXxePolicy.h` (new, registered
  in vcxproj + filters): contract + self-test vectors for
  any future WinUI XML surface (ProhibitDTD=true,
  ResolveExternals=false, validateOnParse=false, DOCTYPE
  = parse failure, escapeXml rules, per-surface failure
  shapes). No live surface exists to wire yet — labelled
  as contract, honestly.

## Catch-up

- Push: local stack only (Shout-fix re-chain onto pc
  remote `9637acf8` + signer gate, Joe-gated) — not pushed.
- MSVC/WinUI compile: none here — UNVERIFIED-ON-WINDOWS.
  Kotlin side verified via the fixed build/self-test route
  (see STATE.md cycle 453 entry).
- When a WinUI XML surface lands, it must consume
  `XmlXxePolicy.h` settings and add a live XXE vector;
  until then the header is contract-only.
