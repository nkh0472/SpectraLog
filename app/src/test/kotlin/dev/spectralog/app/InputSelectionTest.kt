package dev.spectralog.app

import android.media.AudioFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for input route/channel feature detection, the deterministic
 * fallback ladder and persisted-value normalization. Platform facts exercised
 * here come from Android's `AudioManager.getDevices(GET_DEVICES_INPUTS)` and
 * `AudioFormat` channel masks; no physical device capabilities are assumed.
 */
class InputSelectionTest {
    private fun device(id: Int, label: String, channels: Int) =
        InputDeviceInfo(id = id, label = label, maxChannels = channels)

    @Test
    fun channelParsingDefaultsToMonoAndMasksMapToLogicalChannels() {
        assertEquals(InputChannel.MONO, InputChannel.parse(null))
        assertEquals(InputChannel.MONO, InputChannel.parse(""))
        assertEquals(InputChannel.MONO, InputChannel.parse("STEREO"))
        assertEquals(InputChannel.LEFT, InputChannel.parse("LEFT"))
        assertEquals(InputChannel.RIGHT, InputChannel.parse("RIGHT"))

        assertFalse(InputChannel.MONO.isStereoSelection)
        assertTrue(InputChannel.LEFT.isStereoSelection)
        assertTrue(InputChannel.RIGHT.isStereoSelection)
        assertEquals(AudioFormat.CHANNEL_IN_MONO, InputChannel.MONO.requestedMask)
        assertEquals(AudioFormat.CHANNEL_IN_STEREO, InputChannel.LEFT.requestedMask)
        assertEquals(AudioFormat.CHANNEL_IN_STEREO, InputChannel.RIGHT.requestedMask)
        assertEquals(0, InputChannel.LEFT.stereoIndex)
        assertEquals(1, InputChannel.RIGHT.stereoIndex)
    }

    @Test
    fun prepareDropsDefaultPlaceholderAndDuplicateIdsAndDisambiguatesLabels() {
        val prepared = InputSelection.prepare(
            listOf(
                device(0, "placeholder", 2),
                device(5, "Built-in microphone", 2),
                device(5, "duplicate id", 1),
                device(8, "Built-in microphone", 1),
                device(9, "USB audio", 2),
            ),
        )
        assertEquals(listOf(5, 8, 9), prepared.map { it.id })
        assertEquals("Built-in microphone (#5)", prepared[0].label)
        assertEquals("Built-in microphone (#8)", prepared[1].label)
        assertEquals("USB audio", prepared[2].label)
    }

    @Test
    fun routeDetectionRequiresMoreThanOneDistinctSelectableInput() {
        // Android always reports at least one input device; built-in only means
        // there is no separate route to choose in the UI.
        assertFalse(InputSelection.hasRoutes(emptyList()))
        assertFalse(InputSelection.hasRoutes(listOf(device(5, "Built-in microphone", 2))))
        assertFalse(
            InputSelection.hasRoutes(
                listOf(device(0, "placeholder", 2), device(5, "Built-in microphone", 2)),
            ),
        )
        assertTrue(
            InputSelection.hasRoutes(
                listOf(
                    device(5, "Built-in microphone", 2),
                    device(9, "USB audio", 2),
                ),
            ),
        )
    }

    @Test
    fun stereoDetectionUsesLargestReportedChannelCountForEachRoute() {
        val devices = listOf(
            device(5, "Built-in microphone", 2),
            device(9, "USB audio", 1),
        )
        assertTrue(InputSelection.supportsStereo(devices))
        assertTrue(InputSelection.supportsStereo(devices, deviceId = 5))
        assertFalse(InputSelection.supportsStereo(devices, deviceId = 9))
        // An unknown explicit id cannot claim stereo support.
        assertFalse(InputSelection.supportsStereo(devices, deviceId = 123))
        assertFalse(InputSelection.supportsStereo(listOf(device(5, "Built-in", 1)), 5))
        assertFalse(InputSelection.supportsStereo(emptyList()))
    }

    @Test
    fun channelOptionsHideLeftRightWhenInputIsMonoButKeepStaleSelectionVisible() {
        val monoDevices = listOf(device(5, "Built-in microphone", 1))
        assertEquals(
            listOf(InputChannel.MONO),
            InputSelection.channelOptions(monoDevices, InputChannel.MONO, 5),
        )
        // A persisted stereo selection stays visible so the user can change it
        // and the fallback note can explain it honestly.
        assertEquals(
            InputChannel.entries.toList(),
            InputSelection.channelOptions(monoDevices, InputChannel.LEFT, 5),
        )
        val stereoDevices = listOf(device(5, "Built-in microphone", 2))
        assertEquals(
            InputChannel.entries.toList(),
            InputSelection.channelOptions(stereoDevices, InputChannel.MONO, 5),
        )
    }

    @Test
    fun reconcileChannelResetsStereoOnMonoInput() {
        val mono = listOf(device(5, "Built-in microphone", 1))
        val stereo = listOf(device(5, "Built-in microphone", 2))
        assertEquals(InputChannel.MONO, InputSelection.reconcileChannel(mono, 5, InputChannel.LEFT))
        assertEquals(
            InputChannel.RIGHT,
            InputSelection.reconcileChannel(stereo, 5, InputChannel.RIGHT),
        )
        assertEquals(
            InputChannel.MONO,
            InputSelection.reconcileChannel(stereo, 5, InputChannel.MONO),
        )
    }

    @Test
    fun maxChannelsCombinesCountsAndMasksAndNeverReturnsNegative() {
        assertEquals(0, InputSelection.maxChannels(intArrayOf(), intArrayOf()))
        assertEquals(2, InputSelection.maxChannels(intArrayOf(1, 2), intArrayOf()))
        assertEquals(2, InputSelection.maxChannels(intArrayOf(1), intArrayOf(0x3, 0x1)))
        // CHANNEL_IN_STEREO (0xC) counts two set bits; an arbitrary mask counts its bits.
        assertEquals(2, InputSelection.maxChannels(intArrayOf(), intArrayOf(0xC)))
        assertEquals(0, InputSelection.maxChannels(intArrayOf(-1), intArrayOf()))
    }

    @Test
    fun findDeviceIgnoresSystemDefaultAndMissingIds() {
        val devices = listOf(device(5, "Built-in microphone", 2))
        assertNull(InputSelection.findDevice(devices, InputSelection.SYSTEM_DEFAULT_ID))
        assertNull(InputSelection.findDevice(devices, 999))
        assertEquals(5, InputSelection.findDevice(devices, 5)?.id)
        assertEquals("Built-in microphone", InputSelection.findDevice(devices, 5)?.label)
    }

    @Test
    fun fromPersistedNormalizesLegacyAndInvalidValues() {
        val legacy = InputSelection.fromPersisted(channelName = null, deviceId = 0, deviceName = null)
        assertEquals(InputChannel.MONO, legacy.channel)
        assertEquals(InputSelection.SYSTEM_DEFAULT_ID, legacy.deviceId)
        assertEquals("", legacy.deviceName)

        val unknown = InputSelection.fromPersisted("SURROUND", 0, "Stale")
        assertEquals(InputChannel.MONO, unknown.channel)
        assertEquals(InputSelection.SYSTEM_DEFAULT_ID, unknown.deviceId)
        assertEquals("", unknown.deviceName)

        val negative = InputSelection.fromPersisted("LEFT", -4, "Stale")
        assertEquals(InputSelection.SYSTEM_DEFAULT_ID, negative.deviceId)
        assertEquals("", negative.deviceName)
        assertEquals(InputChannel.LEFT, negative.channel)

        val explicit = InputSelection.fromPersisted("RIGHT", 12, "USB audio")
        assertEquals(InputChannel.RIGHT, explicit.channel)
        assertEquals(12, explicit.deviceId)
        assertEquals("USB audio", explicit.deviceName)

        val blankName = InputSelection.fromPersisted("MONO", 12, null)
        assertEquals(12, blankName.deviceId)
        assertEquals("", blankName.deviceName)
    }

    @Test
    fun requestedInputRouteAndRestartDetectionAreConsistent() {
        val cfg = AnalysisConfig()
        assertNull(AppPrefs.inputRoute(cfg, "Unknown input device"))
        assertNull(AppPrefs.inputRoute(cfg.copy(inputDeviceId = 0, inputDeviceName = "Stale"), "Fallback"))
        assertEquals(
            InputRoute(12, "USB audio"),
            AppPrefs.inputRoute(cfg.copy(inputDeviceId = 12, inputDeviceName = "USB audio"), "Fallback"),
        )
        // Blank persisted names are repaired at use time; stale names for id 0 are ignored.
        assertEquals(
            InputRoute(12, "Fallback"),
            AppPrefs.inputRoute(cfg.copy(inputDeviceId = 12, inputDeviceName = "  "), "Fallback"),
        )
        assertFalse(cfg.requiresRestart(cfg.copy(inputDeviceName = "Renamed")))
        assertTrue(cfg.requiresRestart(cfg.copy(inputDeviceId = 12)))
        assertTrue(cfg.requiresRestart(cfg.copy(inputChannel = InputChannel.LEFT)))
    }
}
