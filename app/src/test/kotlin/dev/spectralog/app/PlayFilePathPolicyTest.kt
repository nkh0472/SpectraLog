package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class PlayFilePathPolicyTest {
    private fun tempDir(): File = Files.createTempDirectory("play-path-policy").toFile()

    private fun capture(dir: File, name: String): File =
        File(dir, name).apply {
            parentFile?.mkdirs()
            writeText("capture")
        }

    @Test
    fun regularFileInsideRootIsAccepted() {
        val dir = tempDir()
        try {
            val root = File(dir, "captures").apply { mkdirs() }
            val file = capture(root, "capture-1.splg")

            val resolved = PlayFilePathPolicy.resolveCaptureFile(file.path, root)

            assertNotNull(resolved)
            assertEquals(file.canonicalFile, resolved)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun descendantFileInSubdirectoryIsAccepted() {
        val dir = tempDir()
        try {
            val root = File(dir, "captures").apply { mkdirs() }
            val file = capture(root, "session${File.separator}capture-2.splg")

            val resolved = PlayFilePathPolicy.resolveCaptureFile(file.path, root)

            assertNotNull(resolved)
            assertEquals(file.canonicalFile, resolved)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rootDirectoryItselfIsRejected() {
        val dir = tempDir()
        try {
            val root = File(dir, "captures").apply { mkdirs() }

            assertNull(PlayFilePathPolicy.resolveCaptureFile(root.path, root))
            assertNull(PlayFilePathPolicy.resolveCaptureFile(root.path + File.separator, root))
            assertNull(PlayFilePathPolicy.resolveCaptureFile(".", root))
            assertNull(PlayFilePathPolicy.resolveCaptureFile("", root))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun parentTraversalIsRejected() {
        val dir = tempDir()
        try {
            val root = File(dir, "captures").apply { mkdirs() }
            val outside = File(dir, "outside").apply { mkdirs() }
            val secret = capture(outside, "secret.splg")
            val inside = capture(root, "inside.splg")

            assertNull(PlayFilePathPolicy.resolveCaptureFile(secret.path, root))
            assertNull(
                PlayFilePathPolicy.resolveCaptureFile(
                    root.path + File.separator + ".." + File.separator + "outside" + File.separator + "secret.splg",
                    root,
                ),
            )
            assertNull(
                PlayFilePathPolicy.resolveCaptureFile(
                    File(root, "sub").path + File.separator + ".." + File.separator + "inside.splg",
                    root,
                ),
            )
            assertNull(
                PlayFilePathPolicy.resolveCaptureFile(
                    root.path + File.separator + "." + File.separator + ".." + File.separator + "outside" + File.separator + "secret.splg",
                    root,
                ),
            )
            assertNotNull(PlayFilePathPolicy.resolveCaptureFile(inside.path, root))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun siblingDirectoryWithSimilarPrefixIsRejected() {
        val dir = tempDir()
        try {
            val root = File(dir, "captures").apply { mkdirs() }
            val sibling = File(dir, "captures-evil").apply { mkdirs() }
            val file = capture(sibling, "capture-3.splg")

            assertNull(PlayFilePathPolicy.resolveCaptureFile(file.path, root))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun directoryInsideRootIsRejected() {
        val dir = tempDir()
        try {
            val root = File(dir, "captures").apply { mkdirs() }
            val sub = File(root, "sub").apply { mkdirs() }

            assertNull(PlayFilePathPolicy.resolveCaptureFile(sub.path, root))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun missingFileIsRejected() {
        val dir = tempDir()
        try {
            val root = File(dir, "captures").apply { mkdirs() }

            assertNull(PlayFilePathPolicy.resolveCaptureFile(File(root, "missing.splg").path, root))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun missingRootRejectsEverything() {
        val dir = tempDir()
        try {
            val root = File(dir, "captures")
            val outside = File(dir, "outside").apply { mkdirs() }
            val file = capture(outside, "capture-4.splg")

            assertNull(PlayFilePathPolicy.resolveCaptureFile(file.path, root))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun symbolicLinkEscapeIsRejected() {
        val dir = tempDir()
        try {
            val root = File(dir, "captures").apply { mkdirs() }
            val outside = File(dir, "outside").apply { mkdirs() }
            val target = capture(outside, "secret.splg")
            val link = File(root, "link.splg")
            val created = try {
                Files.createSymbolicLink(link.toPath(), target.toPath())
                true
            } catch (e: IOException) {
                false
            } catch (e: UnsupportedOperationException) {
                false
            } catch (e: SecurityException) {
                false
            }

            if (created) {
                assertNull(PlayFilePathPolicy.resolveCaptureFile(link.path, root))
            } else {
                // Windows without symlink privilege cannot create the link, so
                // simulate the canonical target a link would resolve to.
                val canonical: (File) -> File = { file ->
                    if (file == link) target.canonicalFile else file.canonicalFile
                }
                assertNull(PlayFilePathPolicy.resolveCaptureFile(link.path, root, canonical))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun symbolicLinkInsideRootIsAccepted() {
        val dir = tempDir()
        try {
            val root = File(dir, "captures").apply { mkdirs() }
            val target = capture(root, "capture-5.splg")
            val link = File(root, "link.splg")
            val created = try {
                Files.createSymbolicLink(link.toPath(), target.toPath())
                true
            } catch (e: IOException) {
                false
            } catch (e: UnsupportedOperationException) {
                false
            } catch (e: SecurityException) {
                false
            }

            if (created) {
                assertEquals(target.canonicalFile, PlayFilePathPolicy.resolveCaptureFile(link.path, root))
            } else {
                val canonical: (File) -> File = { file ->
                    if (file == link) target.canonicalFile else file.canonicalFile
                }
                assertEquals(target.canonicalFile, PlayFilePathPolicy.resolveCaptureFile(link.path, root, canonical))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun canonicalizerFailureRejectsThePath() {
        val dir = tempDir()
        try {
            val root = File(dir, "captures").apply { mkdirs() }
            val file = capture(root, "capture-6.splg")
            val failing: (File) -> File = { throw IOException("canonical failed") }

            assertNull(PlayFilePathPolicy.resolveCaptureFile(file.path, root, failing))
        } finally {
            dir.deleteRecursively()
        }
    }
}
