package app.linkpoint.pc

private val SLUG_DASH_RUN = Regex("-+")

/**
 * Folds [raw] into a lowercase filesystem-safe slug: trims whitespace,
 * lowercases, maps any character outside `[a-z0-9._-]` to `-`,
 * collapses consecutive `-` runs, trims leading/trailing `-` and `.`,
 * and returns [fallback] if the result is empty.
 */
fun foldSlug(raw: String, fallback: String): String {
    val folded = raw.trim().lowercase()
        .map { c -> if (c in 'a'..'z' || c in '0'..'9' || c == '.' || c == '_' || c == '-') c else '-' }
        .joinToString("")
    val collapsed = folded.replace(SLUG_DASH_RUN, "-").trim('-', '.')
    return collapsed.ifEmpty { fallback }
}

/**
 * Per-account filesystem slug scoped by [gridKey] and [username]:
 * grid key + login name, lowered, with anything outside `[a-z0-9._-]`
 * folded to `-`. A blank [username] folds to `"unknown"` so an
 * identity-bound preference is never silently shared per-machine.
 */
fun accountSlug(gridKey: String, username: String): String {
    val name = username.trim().ifEmpty { "unknown" }
    return foldSlug("${gridKey.trim()}-$name", "unknown")
}
