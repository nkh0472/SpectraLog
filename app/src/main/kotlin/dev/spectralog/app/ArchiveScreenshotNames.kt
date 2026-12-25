package dev.spectralog.app

import java.util.Locale

/**
 * Builds a unique, session-safe file name for a screenshot copied from a SAF URI.
 *
 * The name is derived from the picker's display name when available; otherwise a MIME-based
 * extension is used. [dev.spectralog.core.format.SessionArchive] performs its own sanitizing and
 * size validation, so this helper only needs to preserve a valid extension and unique stem.
 */
internal fun archiveScreenshotName(displayName: String?, mimeType: String?, index: Int): String {
    val rawExt = displayName?.substringAfterLast('.', "")
        ?.takeIf { it.matches(Regex("[A-Za-z0-9]{1,8}")) }
    val ext = rawExt ?: when (mimeType) {
        "image/png" -> "png"
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/heic" -> "heic"
        "image/heif" -> "heif"
        else -> "img"
    }
    val rawBase = displayName?.substringBeforeLast('.') ?: "screenshot"
    val safeBase = rawBase.replace(Regex("[^A-Za-z0-9._-]"), "_")
        .trim('.', '_')
        .take(60)
        .ifBlank { "screenshot" }
    return String.format(Locale.US, "%02d_%s.%s", index + 1, safeBase, ext)
}
