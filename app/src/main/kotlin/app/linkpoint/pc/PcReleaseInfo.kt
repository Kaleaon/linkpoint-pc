package app.linkpoint.pc

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * GitHub-release parsing for self-update (mirror cycle 76, C4 — the
 * Android 93fcd098 UpdateInfo.kt port, PC-adapted). Pure functions, no
 * Android imports, no network: the bridge parses with
 * kotlinx.serialization.json, the same parser Update.kt already uses
 * for the update.json manifest.
 *
 * PC adaptations (spec §5.1, pinned — do NOT copy the Android rules
 * blindly):
 *  - ASSET: the release zip (`linkpoint-pc-app-<version>.zip`), never
 *    an APK — [selectZipAsset] picks the first `.zip`,
 *    case-insensitive. Android's `selectApkAsset` rule is NOT copied.
 *  - VERSION: the bridge has NO CI-stamped `2.0.0.<run>` versionName
 *    and NO versionCode. `runFromVersion` / `installedRun` are NOT
 *    ported (O-C76-1). Availability compares the release TAG against
 *    [LINKPOINT_PC_VERSION] with the bridge's existing [isNewerVersion]
 *    (dotted-numeric, v-prefix tolerant).
 *  - DIGEST: strict, like the trunk — the `digest` must be exactly
 *    `sha256:<64 lowercase-hex>`; anything else (uppercase prefix,
 *    another algorithm, a short hex, missing) yields a null sha, and a
 *    release without a sha is never applied (the download-verify step
 *    cannot check it). The manifest's own parse rule (Update.kt)
 *    demands the same 64-hex shape.
 *
 * Deletion note (O-C76-3): if linkpoint-base commonMain ever gains a
 * release-info parser, delete this file — the same rule as the
 * cycle-74 Slurl.kt port (O-SLURL-1).
 */

/** One downloadable file in a GitHub release. [sha256] is null when the release carries no usable digest. */
data class PcReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val sha256: String?,
)

/** One GitHub release as the releases API describes it. [zip] is null when the release ships no `.zip` asset. */
data class PcReleaseInfo(
    val tag: String,
    val name: String?,
    val zip: PcReleaseAsset?,
)

/**
 * Select the `.zip` asset matching [targetArch] (normalized from `os.arch`).
 * Prefers a `.zip` explicitly tagged for [targetArch] (e.g. `...-x64.zip` or `...-arm64.zip`).
 * Falls back to the first untagged legacy `.zip` only on `x64`; refuses cross-architecture
 * assets and refuses untagged legacy assets on `arm64`.
 */
fun selectZipAsset(
    assets: List<PcReleaseAsset>,
    targetArch: String? = normalizePcArch(),
): PcReleaseAsset? {
    val arch = normalizePcArch(targetArch) ?: return null
    val zips = assets.filter { it.name.lowercase().endsWith(".zip") }
    val exact = zips.firstOrNull { detectAssetArch(it.name) == arch }
    if (exact != null) return exact
    if (arch == "x64") {
        return zips.firstOrNull { detectAssetArch(it.name) == null }
    }
    return null
}

/**
 * `sha256:<hex>` → lowercase hex; anything else → null. Strict, like
 * the trunk: the prefix must be lowercase `sha256:`, and the hex must
 * be exactly 64 lowercase-hex characters (the shape the manifest
 * parse and the download-verify step both demand). A release whose
 * digest fails this rule still parses — it simply has no sha, and the
 * updater refuses to apply an unverifiable download.
 */
fun pcDigestToSha256(digest: String?): String? {
    if (digest == null) return null
    val prefix = "sha256:"
    if (!digest.startsWith(prefix)) return null
    val hex = digest.removePrefix(prefix).lowercase()
    return if (hex.length == 64 && hex.all { it in '0'..'9' || it in 'a'..'f' }) hex else null
}

/**
 * Parse a `GET .../releases/latest` body. Null on ANY malformed input
 * — never a crash: non-object JSON, a missing/blank `tag_name`, or a
 * malformed `assets` array. A release with no `.zip` asset still
 * parses (with [PcReleaseInfo.zip] null); availability then decides
 * there is nothing to offer. Assets with a blank name or URL are
 * skipped; size is −1 when absent, 0 stays 0; the release name is null
 * when absent.
 */
fun parsePcReleaseJson(
    jsonText: String,
    targetArch: String? = normalizePcArch(),
): PcReleaseInfo? = try {
    val obj = Json.parseToJsonElement(jsonText).jsonObject
    val tag = obj["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
    if (!isValidReleaseVersion(tag.removePrefix("v"))) {
        null
    } else {
        val name = obj["name"]?.jsonPrimitive?.contentOrNull
        val assets = obj["assets"]?.jsonArray?.mapNotNull { element ->
            try {
                val asset = element.jsonObject
                val assetName = asset["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val assetUrl = asset["browser_download_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (assetName.isEmpty() || !isAllowedUpdateUrl(assetUrl, UPDATE_DOWNLOAD_ALLOWED_HOSTS)) {
                    null
                } else {
                    PcReleaseAsset(
                        name = assetName,
                        downloadUrl = assetUrl,
                        sizeBytes = asset["size"]?.jsonPrimitive?.longOrNull ?: -1L,
                        sha256 = pcDigestToSha256(asset["digest"]?.jsonPrimitive?.contentOrNull),
                    )
                }
            } catch (e: Exception) {
                null
            }
        } ?: return null
        PcReleaseInfo(tag = tag, name = name, zip = selectZipAsset(assets, targetArch))
    }
} catch (e: Exception) {
    null
}

/**
 * Is [release] an update over [currentVersion] that the user has not
 * skipped? A newer tag + a zip asset + a tag that is not the skipped
 * one. A newer tag is never hidden by a skip (same guarantee as
 * Android); a release with no zip is never offered. The SHA-256
 * question is NOT answered here — a release without a digest parses
 * and is "available", and the download step refuses it as
 * unverifiable (see [PcReleaseInfo.toUpdateInfo]).
 */
fun isPcUpdateAvailable(release: PcReleaseInfo?, currentVersion: String, skippedTag: String): Boolean {
    if (release == null || release.zip == null) return false
    if (skippedTag.isNotEmpty() && release.tag == skippedTag) return false
    return isNewerVersion(release.tag, currentVersion)
}

/**
 * The manifest-shaped [UpdateInfo] for [this] release, or null when
 * the release cannot be verified — no zip asset, or no SHA-256 digest
 * to check the download against. The version is the tag without its
 * leading `v` (the manifest's `version` has no prefix; the zip is
 * named with it).
 */
fun PcReleaseInfo.toUpdateInfo(): UpdateInfo? {
    val zip = zip ?: return null
    val sha = zip.sha256 ?: return null
    val version = tag.removePrefix("v")
    if (!isValidReleaseVersion(version)) return null
    return UpdateInfo(version = version, downloadUrl = zip.downloadUrl, sha256 = sha)
}

/** Download progress as a 0.0–1.0 fraction: 0 when the total is unknown (≤ 0) or nothing has arrived yet. */
fun pcDownloadFraction(downloaded: Long, total: Long): Double =
    if (total <= 0 || downloaded <= 0) 0.0 else (downloaded.toDouble() / total.toDouble()).coerceIn(0.0, 1.0)

/** Download progress as a whole percent (truncated, like Android's Downloading state). */
fun pcDownloadPercent(downloaded: Long, total: Long): Int = (pcDownloadFraction(downloaded, total) * 100).toInt()
