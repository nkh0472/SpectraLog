package dev.spectralog.app

import android.net.Uri

/**
 * Validation for document URIs returned by Storage Access Framework pickers.
 *
 * SAF lets the user choose any document provider, so the provider authority
 * cannot be allow-listed. What can be required is the platform's document URI
 * shape: the `content` scheme (so `file://` and other schemes cannot point the
 * resolver at app-private filesystem paths) and a non-empty, well-formed
 * provider authority. [android.content.ContentResolver] and Android's provider
 * permission checks remain the authority for whether this app may open the
 * chosen document; this validation only rejects inputs that are not document
 * URIs at all.
 */
internal object SafUris {
    private val authorityPattern = Regex(
        "^[A-Za-z0-9](?:[A-Za-z0-9_-]*[A-Za-z0-9])?" +
            "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9_-]*[A-Za-z0-9])?)*" +
            "(?::[0-9]{1,5})?$",
    )

    /** Returns true when [uri] is a well-formed content URI naming a provider authority. */
    fun isAllowed(uri: Uri): Boolean = isAllowedDocumentUri(uri.scheme, uri.authority)

    /**
     * Pure form of [isAllowed] for callers that already have the URI parts and
     * for JVM tests (which cannot construct `android.net.Uri` instances).
     */
    fun isAllowedDocumentUri(scheme: String?, authority: String?): Boolean =
        scheme != null &&
            scheme.equals("content", ignoreCase = true) &&
            authority != null &&
            authorityPattern.matches(authority)
}
