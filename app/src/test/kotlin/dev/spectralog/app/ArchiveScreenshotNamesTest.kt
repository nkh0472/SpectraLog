package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ArchiveScreenshotNamesTest {
    @Test
    fun keepsSafeDisplayNameAndExtension() {
        assertEquals("01_My_Photo.PNG", archiveScreenshotName("My Photo.PNG", null, 0))
    }

    @Test
    fun derivesExtensionFromMimeWhenDisplayNameIsMissing() {
        assertEquals("05_screenshot.jpg", archiveScreenshotName(null, "image/jpeg", 4))
    }

    @Test
    fun sanitizesUnsafeCharactersInTheStem() {
        assertEquals("02_weird___name.webp", archiveScreenshotName("weird<>:name.webp", null, 1))
    }

    @Test
    fun fallsBackToMimeForInvalidExtensionAndToImgForUnknownType() {
        assertEquals("03_notes.png", archiveScreenshotName("notes.verylongextension", "image/png", 2))
        assertEquals("04_screenshot.img", archiveScreenshotName(null, "application/octet-stream", 3))
    }
}
