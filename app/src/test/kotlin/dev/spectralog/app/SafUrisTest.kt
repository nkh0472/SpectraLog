package dev.spectralog.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafUrisTest {
    @Test
    fun acceptsWellFormedContentUrisFromDocumentProviders() {
        assertTrue(SafUris.isAllowedDocumentUri("content", "com.android.externalstorage.documents"))
        assertTrue(SafUris.isAllowedDocumentUri("content", "com.android.providers.downloads.documents"))
        assertTrue(SafUris.isAllowedDocumentUri("content", "com.google.android.apps.docs.storage"))
        assertTrue(SafUris.isAllowedDocumentUri("content", "com.example_app.file_provider"))
        assertTrue(SafUris.isAllowedDocumentUri("content", "localhost:8080"))
        assertTrue(SafUris.isAllowedDocumentUri("CONTENT", "com.example.provider"))
    }

    @Test
    fun rejectsNonContentSchemes() {
        assertFalse(SafUris.isAllowedDocumentUri("file", "com.example.provider"))
        assertFalse(SafUris.isAllowedDocumentUri("android.resource", "com.example.provider"))
        assertFalse(SafUris.isAllowedDocumentUri("http", "com.example.provider"))
        assertFalse(SafUris.isAllowedDocumentUri("", "com.example.provider"))
        assertFalse(SafUris.isAllowedDocumentUri(null, "com.example.provider"))
    }

    @Test
    fun rejectsMissingOrMalformedAuthorities() {
        assertFalse(SafUris.isAllowedDocumentUri("content", null))
        assertFalse(SafUris.isAllowedDocumentUri("content", ""))
        assertFalse(SafUris.isAllowedDocumentUri("content", "   "))
        assertFalse(SafUris.isAllowedDocumentUri("content", "com.example provider"))
        assertFalse(SafUris.isAllowedDocumentUri("content", "com.example/provider"))
        assertFalse(SafUris.isAllowedDocumentUri("content", "user@com.example"))
        assertFalse(SafUris.isAllowedDocumentUri("content", ".com.example"))
        assertFalse(SafUris.isAllowedDocumentUri("content", "com.example."))
        assertFalse(SafUris.isAllowedDocumentUri("content", "com..example"))
        assertFalse(SafUris.isAllowedDocumentUri("content", "com.example:port"))
        assertFalse(SafUris.isAllowedDocumentUri("content", "com.example:123456"))
        assertFalse(SafUris.isAllowedDocumentUri("content", "-com.example"))
        assertFalse(SafUris.isAllowedDocumentUri("content", "com.example\n"))
    }
}
