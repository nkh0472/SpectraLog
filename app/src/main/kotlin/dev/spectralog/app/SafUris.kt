package dev.spectralog.app

import android.content.ContentResolver
import android.content.res.AssetFileDescriptor
import android.net.Uri
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Paths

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

    /**
     * Opens a validated document URI for reading. The normalized-path guard
     * runs in this method directly before the resolver call so it dominates
     * the call (and is recognized as a barrier by CodeQL's content-URI
     * resolution query).
     */
    fun openInput(resolver: ContentResolver, uri: Uri): InputStream? {
        if (!isAllowed(uri)) return null
        val path = uri.path ?: return null
        val normalized = Paths.get(path).normalize()
        if (normalized.startsWith("/data")) return null
        return resolver.openInputStream(uri)
    }

    /** Opens a validated document URI for writing; see [openInput]. */
    fun openOutput(resolver: ContentResolver, uri: Uri): OutputStream? {
        if (!isAllowed(uri)) return null
        val path = uri.path ?: return null
        val normalized = Paths.get(path).normalize()
        if (normalized.startsWith("/data")) return null
        return resolver.openOutputStream(uri)
    }

    /** Opens a validated document URI's read-only descriptor; see [openInput]. */
    fun openAssetFileDescriptor(
        resolver: ContentResolver,
        uri: Uri,
    ): AssetFileDescriptor? {
        if (!isAllowed(uri)) return null
        val path = uri.path ?: return null
        val normalized = Paths.get(path).normalize()
        if (normalized.startsWith("/data")) return null
        return resolver.openAssetFileDescriptor(uri, "r")
    }
}
