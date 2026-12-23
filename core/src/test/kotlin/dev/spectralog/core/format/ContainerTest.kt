package dev.spectralog.core.format

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class ContainerTest {
    private fun tempFile(name: String): File =
        File.createTempFile("spectralog_$name", ".tmp").also { it.deleteOnExit() }

    private fun sine(count: Int, fs: Int = 48000): ShortArray =
        ShortArray(count) { (12000 * sin(2.0 * PI * 1000.0 * it / fs)).roundToInt().toShort() }

    @Test
    fun splgRoundTripRawAndDeflate() {
        for (codec in SplgFormat.Codec.entries) {
            val file = tempFile("splg_${codec.name}")
            val input = sine(10000)
            SplgWriter(file, 48000, codec, blockFrames = 1024).use { w ->
                w.writePcm16(input)
            }
            SplgReader(file).use { r ->
                val out = ShortArray(10000)
                var off = 0
                while (true) {
                    val block = r.readNext() ?: break
                    System.arraycopy(block.pcm16, 0, out, off, block.pcm16.size)
                    off += block.pcm16.size
                }
                assertEquals("codec $codec size", 10000, off)
                assertTrue(out.contentEquals(input))
                assertNull(r.error)
            }
            assertEquals(10000L, SplgReader.countFrames(file))
        }
    }

    @Test
    fun crashTailIsIgnoredAndValidBlocksSurvive() {
        val file = tempFile("crash")
        val input = sine(10000)
        SplgWriter(file, 48000, blockFrames = 1024).use { it.writePcm16(input) }
        val original = file.readBytes()
        // Remove footer and cut into the last block payload.
        val truncated = original.copyOfRange(0, original.size - 12 - 500)
        file.writeBytes(truncated)
        var total = 0
        SplgReader(file).use { r ->
            while (true) {
                val block = r.readNext() ?: break
                total += block.pcm16.size
            }
            assertNotNull(r.error)
        }
        assertEquals(9 * 1024, total)
        assertEquals((9 * 1024).toLong(), SplgReader.scanFrames(file))
        assertEquals((9 * 1024).toLong(), SplgReader.countFrames(file))
    }

    @Test
    fun wavRoundTrip() {
        val splg = tempFile("wav_src")
        val wav = tempFile("wav_out")
        val imported = tempFile("wav_imported")
        val input = sine(5000)
        SplgWriter(splg, 48000, blockFrames = 1024).use { it.writePcm16(input) }
        wav.outputStream().use { WavCodec.export(splg, it) }
        val info = WavCodec.info(wav)
        assertEquals(48000, info.sampleRate)
        assertEquals(1, info.channels)
        assertEquals(16, info.bitsPerSample)
        assertEquals(5000L, info.frames)
        WavCodec.import(wav, imported)
        SplgReader(imported).use { r ->
            val out = ShortArray(5000)
            var off = 0
            while (true) {
                val block = r.readNext() ?: break
                System.arraycopy(block.pcm16, 0, out, off, block.pcm16.size)
                off += block.pcm16.size
            }
            assertEquals(5000, off)
            assertTrue(out.contentEquals(input))
        }
    }

    @Test
    fun wavExportHeaderHasExactSizes() {
        val splg = tempFile("wav_sizes")
        SplgWriter(splg, 8000).use { it.writePcm16(sine(123, 8000)) }
        val out = ByteArrayOutputStream()
        WavCodec.export(splg, out)
        val bytes = out.toByteArray()
        assertEquals(44 + 123 * 2, bytes.size)
        assertEquals("RIFF", String(bytes, 0, 4))
        val riffSize = (bytes[4].toInt() and 0xff) or ((bytes[5].toInt() and 0xff) shl 8) or
            ((bytes[6].toInt() and 0xff) shl 16) or ((bytes[7].toInt() and 0xff) shl 24)
        assertEquals(36 + 123 * 2, riffSize)
    }
}
