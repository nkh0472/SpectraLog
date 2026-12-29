package dev.spectralog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityCheckTest {
    private val presets = listOf(
        AudioSourcePreset.UNPROCESSED,
        AudioSourcePreset.VOICE_RECOGNITION,
        AudioSourcePreset.DEFAULT,
        AudioSourcePreset.MIC,
        AudioSourcePreset.CAMCORDER,
        AudioSourcePreset.VOICE_COMMUNICATION,
    )

    private fun base(
        isEmulator: Boolean = false,
        microphonePermissionGranted: Boolean = true,
        sources: List<SourceProbe> = CapabilityCheckEvaluator.sourceProbes(presets) {
            SourceProbeOutcome.Initialized
        },
        rates: List<RateProbe> = CapabilityCheckEvaluator.rateProbes {
            RateProbeOutcome.Initialized
        },
        nativeFft: NativeFftOutcome = NativeFftOutcome.Available,
        storage: StorageProbeOutcome = StorageProbeOutcome.Ready("/storage/captures", 2_000_000_000L),
        notifications: NotificationProbeOutcome = NotificationProbeOutcome.Granted,
        keepScreenOn: Boolean = true,
        display: DisplayProbeOutcome = DisplayProbeOutcome.Available(60f, listOf(60f, 120f)),
    ): CapabilityProbeResult = CapabilityProbeResult(
        isEmulator = isEmulator,
        microphonePermissionGranted = microphonePermissionGranted,
        sources = sources,
        rates = rates,
        nativeFft = nativeFft,
        storage = storage,
        notifications = notifications,
        keepScreenOn = keepScreenOn,
        display = display,
    )

    private fun CapabilityReport.row(subject: CapabilitySubject): CapabilityRow =
        rows.first { it.subject == subject }

    private fun CapabilityReport.permissionRow() = row(CapabilitySubject.MicrophonePermission)
    private fun CapabilityReport.sourceRow(preset: AudioSourcePreset) =
        row(CapabilitySubject.AudioSource(preset))
    private fun CapabilityReport.rateRow(hz: Int) = row(CapabilitySubject.SampleRate(hz))
    private fun CapabilityReport.nativeRow() = row(CapabilitySubject.NativeFft)
    private fun CapabilityReport.storageRow() = row(CapabilitySubject.Storage)
    private fun CapabilityReport.notificationRow() = row(CapabilitySubject.Notifications)
    private fun CapabilityReport.screenWakeRow() = row(CapabilitySubject.ScreenWake)
    private fun CapabilityReport.displayRow() = row(CapabilitySubject.Display)

    private class FakeStore(initial: Boolean = false) : CapabilityCheckStore {
        var completed = initial
        var marks = 0
        override fun isCompleted(): Boolean = completed
        override fun markCompleted() {
            marks++
            completed = true
        }
    }

    private class FakeStrings : CapabilityStrings {
        override fun rowTitle(subject: CapabilitySubject): String = "title:$subject"
        override fun statusLabel(status: CapabilityStatus): String = "status:$status"
        override fun evidenceText(evidence: CapabilityEvidence): String = "evidence:$evidence"
        override fun actionText(action: CapabilityAction): String = "action:$action"
        override fun nextLine(action: String): String = "next:$action"
    }

    @Test
    fun physicalDeviceAllSupportedEvaluatesEveryRow() {
        val report = CapabilityCheckEvaluator.evaluate(base())

        assertEquals(
            1 + presets.size + 5 + 5,
            report.rows.size,
        )
        assertEquals(CapabilityStatus.SUPPORTED, report.permissionRow().status)
        assertEquals(CapabilityAction.NONE, report.permissionRow().action)
        assertTrue(presets.all { p ->
            val row = report.sourceRow(p)
            row.status == CapabilityStatus.SUPPORTED &&
                row.evidence == CapabilityEvidence.SourceInitialized(48000) &&
                row.action == CapabilityAction.NONE
        })
        assertTrue(CapabilityCheckEvaluator.SAMPLE_RATES.all { hz ->
            val row = report.rateRow(hz)
            row.status == CapabilityStatus.SUPPORTED &&
                row.evidence == CapabilityEvidence.RateInitialized(hz) &&
                row.action == CapabilityAction.NONE
        })
        assertEquals(CapabilityStatus.SUPPORTED, report.nativeRow().status)
        assertEquals(CapabilityEvidence.NativeAvailable, report.nativeRow().evidence)
        assertEquals(CapabilityStatus.SUPPORTED, report.storageRow().status)
        assertEquals(
            CapabilityEvidence.StorageReady("/storage/captures", 2_000_000_000L),
            report.storageRow().evidence,
        )
        assertEquals(CapabilityStatus.SUPPORTED, report.notificationRow().status)
        assertEquals(CapabilityStatus.SUPPORTED, report.screenWakeRow().status)
        assertEquals(CapabilityStatus.SUPPORTED, report.displayRow().status)
        assertEquals(
            CapabilityEvidence.DisplayRefresh(60f, listOf(60f, 120f)),
            report.displayRow().evidence,
        )
    }

    @Test
    fun offeredSampleRatesAreTheUiRatesInOrder() {
        assertEquals(listOf(8000, 16000, 44100, 48000, 96000), CapabilityCheckEvaluator.SAMPLE_RATES)
        val probes = CapabilityCheckEvaluator.rateProbes { RateProbeOutcome.Initialized }
        assertEquals(CapabilityCheckEvaluator.SAMPLE_RATES, probes.map { it.hz })
    }

    @Test
    fun sourceProbesPreserveOfferedPresetOrder() {
        val probes = CapabilityCheckEvaluator.sourceProbes(presets) { SourceProbeOutcome.NotTested }
        assertEquals(presets, probes.map { it.preset })
    }

    @Test
    fun permissionDeniedMarksPermissionAndAudioRowsDenied() {
        val report = CapabilityCheckEvaluator.evaluate(
            base(
                microphonePermissionGranted = false,
                sources = CapabilityCheckEvaluator.sourceProbes(presets) { SourceProbeOutcome.NotTested },
                rates = CapabilityCheckEvaluator.rateProbes { RateProbeOutcome.NotTested },
            ),
        )

        val permission = report.permissionRow()
        assertEquals(CapabilityStatus.DENIED, permission.status)
        assertEquals(CapabilityEvidence.PermissionDenied, permission.evidence)
        assertEquals(CapabilityAction.GRANT_MICROPHONE_PERMISSION, permission.action)
        assertTrue(presets.all { p ->
            val row = report.sourceRow(p)
            row.status == CapabilityStatus.DENIED &&
                row.evidence == CapabilityEvidence.PermissionDenied &&
                row.action == CapabilityAction.GRANT_MICROPHONE_PERMISSION
        })
        assertTrue(CapabilityCheckEvaluator.SAMPLE_RATES.all { hz ->
            val row = report.rateRow(hz)
            row.status == CapabilityStatus.DENIED &&
                row.evidence == CapabilityEvidence.PermissionDenied &&
                row.action == CapabilityAction.GRANT_MICROPHONE_PERMISSION
        })
        // Permission rows are never rewritten as emulator-only.
        assertEquals(CapabilityStatus.DENIED, report.permissionRow().status)
    }

    @Test
    fun permissionGrantedOverridesNotTestedOutcomes() {
        val report = CapabilityCheckEvaluator.evaluate(
            base(
                sources = CapabilityCheckEvaluator.sourceProbes(presets) { SourceProbeOutcome.NotTested },
                rates = CapabilityCheckEvaluator.rateProbes { RateProbeOutcome.NotTested },
            ),
        )
        assertEquals(CapabilityStatus.UNVERIFIED, report.sourceRow(AudioSourcePreset.DEFAULT).status)
        assertEquals(CapabilityAction.RE_RUN, report.sourceRow(AudioSourcePreset.DEFAULT).action)
        assertEquals(CapabilityStatus.UNVERIFIED, report.rateRow(96000).status)
    }

    @Test
    fun sourceInitializationFailureIsUnsupported() {
        val report = CapabilityCheckEvaluator.evaluate(
            base(
                sources = CapabilityCheckEvaluator.sourceProbes(presets) { preset ->
                    if (preset == AudioSourcePreset.UNPROCESSED) {
                        SourceProbeOutcome.Failed("AudioRecord did not initialize")
                    } else {
                        SourceProbeOutcome.Initialized
                    }
                },
            ),
        )
        val row = report.sourceRow(AudioSourcePreset.UNPROCESSED)
        assertEquals(CapabilityStatus.UNSUPPORTED, row.status)
        assertEquals(CapabilityEvidence.SourceFailed("AudioRecord did not initialize"), row.evidence)
        assertEquals(CapabilityAction.TRY_ANOTHER_SOURCE, row.action)
        assertEquals(CapabilityStatus.SUPPORTED, report.sourceRow(AudioSourcePreset.DEFAULT).status)
    }

    @Test
    fun sourceFallbackIsReportedAsFallbackAndNotFailure() {
        val report = CapabilityCheckEvaluator.evaluate(
            base(
                sources = CapabilityCheckEvaluator.sourceProbes(presets) { preset ->
                    if (preset == AudioSourcePreset.UNPROCESSED) {
                        SourceProbeOutcome.FallbackToDefault
                    } else {
                        SourceProbeOutcome.Initialized
                    }
                },
            ),
        )
        val row = report.sourceRow(AudioSourcePreset.UNPROCESSED)
        assertEquals(CapabilityStatus.FALLBACK, row.status)
        assertEquals(CapabilityEvidence.SourceFallback(48000), row.evidence)
        assertEquals(CapabilityAction.TRY_ANOTHER_SOURCE, row.action)
    }

    @Test
    fun sourceProbeErrorIsUnverified() {
        val report = CapabilityCheckEvaluator.evaluate(
            base(
                sources = CapabilityCheckEvaluator.sourceProbes(presets) {
                    SourceProbeOutcome.Error("boom")
                },
            ),
        )
        val row = report.sourceRow(AudioSourcePreset.MIC)
        assertEquals(CapabilityStatus.UNVERIFIED, row.status)
        assertEquals(CapabilityEvidence.ProbeFailed("boom"), row.evidence)
        assertEquals(CapabilityAction.RE_RUN, row.action)
    }

    @Test
    fun rejected96kRateIsUnsupportedWhileOtherRatesRemainSupported() {
        val report = CapabilityCheckEvaluator.evaluate(
            base(
                rates = CapabilityCheckEvaluator.rateProbes { hz ->
                    if (hz == 96000) {
                        RateProbeOutcome.Rejected("AudioRecord state 0")
                    } else {
                        RateProbeOutcome.Initialized
                    }
                },
            ),
        )
        val rejected = report.rateRow(96000)
        assertEquals(CapabilityStatus.UNSUPPORTED, rejected.status)
        assertEquals(CapabilityEvidence.RateRejected(96000, "AudioRecord state 0"), rejected.evidence)
        assertEquals(CapabilityAction.CHOOSE_SUPPORTED_RATE, rejected.action)
        assertEquals(CapabilityStatus.SUPPORTED, report.rateRow(48000).status)
        assertEquals(CapabilityStatus.SUPPORTED, report.rateRow(44100).status)
    }

    @Test
    fun rateProbeErrorIsUnverified() {
        val report = CapabilityCheckEvaluator.evaluate(
            base(
                rates = CapabilityCheckEvaluator.rateProbes { hz ->
                    if (hz == 8000) RateProbeOutcome.Error("boom") else RateProbeOutcome.Initialized
                },
            ),
        )
        val row = report.rateRow(8000)
        assertEquals(CapabilityStatus.UNVERIFIED, row.status)
        assertEquals(CapabilityEvidence.ProbeFailed("boom"), row.evidence)
        assertEquals(CapabilityAction.RE_RUN, row.action)
    }

    @Test
    fun missingNativeLibraryIsReportedAsFallbackNotUnsupported() {
        val report = CapabilityCheckEvaluator.evaluate(
            base(nativeFft = NativeFftOutcome.LibraryUnavailable("PFFFT missing")),
        )
        val row = report.nativeRow()
        assertEquals(CapabilityStatus.FALLBACK, row.status)
        assertEquals(CapabilityEvidence.NativeUnavailable("PFFFT missing"), row.evidence)
        assertEquals(CapabilityAction.NONE, row.action)
    }

    @Test
    fun nativeSetupFailureIsFallbackAndProbeErrorIsUnverified() {
        val setupFailed = CapabilityCheckEvaluator.evaluate(
            base(nativeFft = NativeFftOutcome.SetupFailed("create failed")),
        ).nativeRow()
        assertEquals(CapabilityStatus.FALLBACK, setupFailed.status)
        assertEquals(CapabilityEvidence.NativeSetupFailed("create failed"), setupFailed.evidence)

        val probeError = CapabilityCheckEvaluator.evaluate(
            base(nativeFft = NativeFftOutcome.Error("boom")),
        ).nativeRow()
        assertEquals(CapabilityStatus.UNVERIFIED, probeError.status)
        assertEquals(CapabilityEvidence.ProbeFailed("boom"), probeError.evidence)
        assertEquals(CapabilityAction.RE_RUN, probeError.action)
    }

    @Test
    fun storageReadyReportsDestinationAndFreeSpace() {
        val row = CapabilityCheckEvaluator.evaluate(
            base(storage = StorageProbeOutcome.Ready("/data/captures", 123_000_000L)),
        ).storageRow()
        assertEquals(CapabilityStatus.SUPPORTED, row.status)
        assertEquals(CapabilityEvidence.StorageReady("/data/captures", 123_000_000L), row.evidence)
        assertEquals(CapabilityAction.NONE, row.action)
    }

    @Test
    fun storageUnknownFreeSpaceIsUnverified() {
        val row = CapabilityCheckEvaluator.evaluate(
            base(storage = StorageProbeOutcome.Ready("/data/captures", null)),
        ).storageRow()
        assertEquals(CapabilityStatus.UNVERIFIED, row.status)
        assertEquals(CapabilityEvidence.StorageFreeUnknown("/data/captures"), row.evidence)
        assertEquals(CapabilityAction.RECHECK_STORAGE, row.action)
    }

    @Test
    fun storageWithoutFreeSpaceIsUnsupported() {
        val row = CapabilityCheckEvaluator.evaluate(
            base(storage = StorageProbeOutcome.Ready("/data/captures", 0L)),
        ).storageRow()
        assertEquals(CapabilityStatus.UNSUPPORTED, row.status)
        assertEquals(CapabilityEvidence.StorageNoSpace("/data/captures"), row.evidence)
        assertEquals(CapabilityAction.RECHECK_STORAGE, row.action)
    }

    @Test
    fun storageNotWritableIsUnsupportedAndErrorIsUnverified() {
        val notWritable = CapabilityCheckEvaluator.evaluate(
            base(storage = StorageProbeOutcome.NotWritable("/data/captures", "read-only")),
        ).storageRow()
        assertEquals(CapabilityStatus.UNSUPPORTED, notWritable.status)
        assertEquals(
            CapabilityEvidence.StorageNotWritable("/data/captures", "read-only"),
            notWritable.evidence,
        )
        assertEquals(CapabilityAction.RECHECK_STORAGE, notWritable.action)

        val error = CapabilityCheckEvaluator.evaluate(
            base(storage = StorageProbeOutcome.Error("stat failed")),
        ).storageRow()
        assertEquals(CapabilityStatus.UNVERIFIED, error.status)
        assertEquals(CapabilityEvidence.ProbeFailed("stat failed"), error.evidence)
        assertEquals(CapabilityAction.RECHECK_STORAGE, error.action)
    }

    @Test
    fun notificationStatesAreDistinguished() {
        val granted = CapabilityCheckEvaluator.evaluate(
            base(notifications = NotificationProbeOutcome.Granted),
        ).notificationRow()
        assertEquals(CapabilityStatus.SUPPORTED, granted.status)
        assertEquals(CapabilityEvidence.NotificationGranted, granted.evidence)
        assertEquals(CapabilityAction.NONE, granted.action)

        val denied = CapabilityCheckEvaluator.evaluate(
            base(notifications = NotificationProbeOutcome.Denied),
        ).notificationRow()
        assertEquals(CapabilityStatus.DENIED, denied.status)
        assertEquals(CapabilityEvidence.NotificationDenied, denied.evidence)
        assertEquals(CapabilityAction.GRANT_NOTIFICATIONS, denied.action)

        val notRequired = CapabilityCheckEvaluator.evaluate(
            base(notifications = NotificationProbeOutcome.NotRequired),
        ).notificationRow()
        assertEquals(CapabilityStatus.NOT_APPLICABLE, notRequired.status)
        assertEquals(CapabilityEvidence.NotificationNotRequired, notRequired.evidence)
        assertEquals(CapabilityAction.NONE, notRequired.action)
    }

    @Test
    fun screenWakeStatesAreReportedWithoutChangingTheSetting() {
        val enabled = CapabilityCheckEvaluator.evaluate(base(keepScreenOn = true)).screenWakeRow()
        assertEquals(CapabilityStatus.SUPPORTED, enabled.status)
        assertEquals(CapabilityEvidence.ScreenWakeEnabled, enabled.evidence)
        assertEquals(CapabilityAction.NONE, enabled.action)

        val disabled = CapabilityCheckEvaluator.evaluate(base(keepScreenOn = false)).screenWakeRow()
        assertEquals(CapabilityStatus.FALLBACK, disabled.status)
        assertEquals(CapabilityEvidence.ScreenWakeDisabled, disabled.evidence)
        assertEquals(CapabilityAction.ENABLE_SCREEN_WAKE, disabled.action)
    }

    @Test
    fun displayRefreshIsReportedWithModes() {
        val row = CapabilityCheckEvaluator.evaluate(
            base(display = DisplayProbeOutcome.Available(90f, listOf(60f, 90f))),
        ).displayRow()
        assertEquals(CapabilityStatus.SUPPORTED, row.status)
        assertEquals(CapabilityEvidence.DisplayRefresh(90f, listOf(60f, 90f)), row.evidence)
        assertEquals(CapabilityAction.NONE, row.action)
    }

    @Test
    fun displayUnavailableIsUnverified() {
        val row = CapabilityCheckEvaluator.evaluate(
            base(display = DisplayProbeOutcome.Unavailable("no display")),
        ).displayRow()
        assertEquals(CapabilityStatus.UNVERIFIED, row.status)
        assertEquals(CapabilityEvidence.DisplayUnavailable("no display"), row.evidence)
        assertEquals(CapabilityAction.RE_RUN, row.action)
    }

    @Test
    fun emulatorMarksAudioAndDisplayRowsEmulatorOnly() {
        val report = CapabilityCheckEvaluator.evaluate(
            base(
                isEmulator = true,
                sources = CapabilityCheckEvaluator.sourceProbes(presets) {
                    SourceProbeOutcome.FallbackToDefault
                },
                rates = CapabilityCheckEvaluator.rateProbes { hz ->
                    if (hz == 96000) RateProbeOutcome.Rejected("rejected") else RateProbeOutcome.Initialized
                },
            ),
        )

        assertTrue(presets.all { p ->
            val row = report.sourceRow(p)
            row.status == CapabilityStatus.EMULATOR_ONLY &&
                row.evidence == CapabilityEvidence.SourceFallback(48000) &&
                row.action == CapabilityAction.VERIFY_ON_PHYSICAL_DEVICE
        })
        assertTrue(CapabilityCheckEvaluator.SAMPLE_RATES.all { hz ->
            val row = report.rateRow(hz)
            row.status == CapabilityStatus.EMULATOR_ONLY &&
                row.action == CapabilityAction.VERIFY_ON_PHYSICAL_DEVICE
        })
        assertEquals(CapabilityStatus.EMULATOR_ONLY, report.displayRow().status)
        assertEquals(CapabilityAction.VERIFY_ON_PHYSICAL_DEVICE, report.displayRow().action)
    }

    @Test
    fun emulatorKeepsUnverifiedAndNonHardwareRowsTruthful() {
        val report = CapabilityCheckEvaluator.evaluate(
            base(
                isEmulator = true,
                sources = CapabilityCheckEvaluator.sourceProbes(presets) {
                    SourceProbeOutcome.Error("failed")
                },
                nativeFft = NativeFftOutcome.LibraryUnavailable(null),
                storage = StorageProbeOutcome.Ready("/data/captures", 1_000L),
                notifications = NotificationProbeOutcome.Denied,
                keepScreenOn = false,
                display = DisplayProbeOutcome.Unavailable("no display"),
            ),
        )

        assertEquals(CapabilityStatus.UNVERIFIED, report.sourceRow(AudioSourcePreset.DEFAULT).status)
        assertEquals(CapabilityAction.RE_RUN, report.sourceRow(AudioSourcePreset.DEFAULT).action)
        assertEquals(CapabilityStatus.UNVERIFIED, report.displayRow().status)
        assertEquals(CapabilityStatus.FALLBACK, report.nativeRow().status)
        assertEquals(CapabilityStatus.SUPPORTED, report.storageRow().status)
        assertEquals(CapabilityStatus.DENIED, report.notificationRow().status)
        assertEquals(CapabilityStatus.FALLBACK, report.screenWakeRow().status)
    }

    @Test
    fun emulatorDetectorRecognizesEmulatorSignaturesAndPhysicalDevices() {
        assertTrue(
            EmulatorDetector.isEmulator(
                fingerprint = "google/sdk_gphone64_x86_64/emu64xa:14/UE1A/1:userdebug/dev-keys",
                model = "sdk_gphone64_x86_64",
                product = "sdk_gphone64_x86_64",
                hardware = "ranchu",
                manufacturer = "Google",
                brand = "google",
                device = "emu64xa",
            ),
        )
        assertTrue(
            EmulatorDetector.isEmulator(
                fingerprint = "generic/sdk/generic:7.0/NRD90M/1:eng/test-keys",
                model = "Android SDK built for x86",
                product = "sdk",
                hardware = "goldfish",
                manufacturer = "Google",
                brand = "Android",
                device = "generic_x86",
            ),
        )
        assertTrue(
            EmulatorDetector.isEmulator(
                fingerprint = "unknown/unknown/unknown:1/1/1:unknown/unknown",
                model = "Pixel",
                product = "unknown",
                hardware = "unknown",
                manufacturer = "unknown",
                brand = "unknown",
                device = "unknown",
            ),
        )
        assertFalse(
            EmulatorDetector.isEmulator(
                fingerprint = "google/husky/husky:14/UQ1A.240205.004/1:user/release-keys",
                model = "Pixel 8 Pro",
                product = "husky",
                hardware = "husky",
                manufacturer = "Google",
                brand = "google",
                device = "husky",
            ),
        )
    }

    @Test
    fun firstRunPromptShowsOnceAndRemembersCompletion() {
        val store = FakeStore()
        val prompt = CapabilityFirstRunPrompt(store)
        assertTrue(prompt.shouldShow(false, false, false, false))

        prompt.dismiss()
        assertTrue(store.completed)
        assertEquals(1, store.marks)
        assertFalse(prompt.shouldShow(false, false, false, false))

        // A new prompt over the same store still remembers the answer.
        assertFalse(CapabilityFirstRunPrompt(store).shouldShow(false, false, false, false))
    }

    @Test
    fun firstRunRunCheckRemembersCompletionAndOpensCheck() {
        val store = FakeStore()
        val prompt = CapabilityFirstRunPrompt(store)
        var opened = 0
        prompt.runCheck { opened++ }

        assertEquals(1, opened)
        assertTrue(store.completed)
        assertEquals(1, store.marks)
        assertFalse(prompt.shouldShow(false, false, false, false))
    }

    @Test
    fun firstRunPromptDefersInSpecialModesAndDialogs() {
        val prompt = CapabilityFirstRunPrompt(FakeStore())
        assertFalse(prompt.shouldShow(tunerMode = true, blackoutActive = false, dialogShowing = false, permissionRequestInFlight = false))
        assertFalse(prompt.shouldShow(tunerMode = false, blackoutActive = true, dialogShowing = false, permissionRequestInFlight = false))
        assertFalse(prompt.shouldShow(tunerMode = false, blackoutActive = false, dialogShowing = true, permissionRequestInFlight = false))
        assertFalse(prompt.shouldShow(tunerMode = false, blackoutActive = false, dialogShowing = false, permissionRequestInFlight = true))
        // Deferring does not consume the prompt.
        assertTrue(prompt.shouldShow(false, false, false, false))
    }

    @Test
    fun firstRunPromptIsSuppressedWhenAlreadyCompleted() {
        val prompt = CapabilityFirstRunPrompt(FakeStore(initial = true))
        assertFalse(prompt.shouldShow(false, false, false, false))
    }

    @Test
    fun reportStatusCountsMatchRowsAndSummaryTemplateArity() {
        val report = CapabilityCheckEvaluator.evaluate(
            base(
                sources = CapabilityCheckEvaluator.sourceProbes(presets) { preset ->
                    if (preset == AudioSourcePreset.UNPROCESSED) {
                        SourceProbeOutcome.FallbackToDefault
                    } else {
                        SourceProbeOutcome.Initialized
                    }
                },
                rates = CapabilityCheckEvaluator.rateProbes { hz ->
                    when (hz) {
                        96000 -> RateProbeOutcome.Rejected("rejected")
                        8000 -> RateProbeOutcome.Error("failed")
                        else -> RateProbeOutcome.Initialized
                    }
                },
                nativeFft = NativeFftOutcome.LibraryUnavailable(null),
                storage = StorageProbeOutcome.Ready("/data/captures", 1_000L),
                notifications = NotificationProbeOutcome.NotRequired,
                keepScreenOn = false,
                display = DisplayProbeOutcome.Unavailable("no display"),
            ),
        )

        // capability_summary takes exactly these seven counts in enum order.
        assertEquals(7, CapabilityStatus.entries.size)
        val counts = report.statusCounts()
        assertEquals(CapabilityStatus.entries.size, counts.size)
        assertEquals(report.rows.size, counts.sum())
        assertEquals(10, counts[CapabilityStatus.SUPPORTED.ordinal])
        assertEquals(3, counts[CapabilityStatus.FALLBACK.ordinal])
        assertEquals(1, counts[CapabilityStatus.UNSUPPORTED.ordinal])
        assertEquals(0, counts[CapabilityStatus.DENIED.ordinal])
        assertEquals(2, counts[CapabilityStatus.UNVERIFIED.ordinal])
        assertEquals(0, counts[CapabilityStatus.EMULATOR_ONLY.ordinal])
        assertEquals(1, counts[CapabilityStatus.NOT_APPLICABLE.ordinal])
        assertEquals(CapabilityStatus.entries.size, report.statusCounts().size)
        assertEquals(17, report.rows.size)
    }

    @Test
    fun reportRowOrderIsStableForDisplay() {
        val report = CapabilityCheckEvaluator.evaluate(base())
        assertEquals(CapabilitySubject.MicrophonePermission, report.rows.first().subject)
        assertEquals(CapabilitySubject.AudioSource(presets.first()), report.rows[1].subject)
        assertEquals(CapabilitySubject.AudioSource(presets.last()), report.rows[presets.size].subject)
        assertEquals(CapabilitySubject.SampleRate(8000), report.rows[presets.size + 1].subject)
        assertEquals(CapabilitySubject.SampleRate(96000), report.rows[presets.size + 5].subject)
        assertEquals(CapabilitySubject.NativeFft, report.rows[presets.size + 6].subject)
        assertEquals(CapabilitySubject.Storage, report.rows[presets.size + 7].subject)
        assertEquals(CapabilitySubject.Notifications, report.rows[presets.size + 8].subject)
        assertEquals(CapabilitySubject.ScreenWake, report.rows[presets.size + 9].subject)
        assertEquals(CapabilitySubject.Display, report.rows[presets.size + 10].subject)
    }

    @Test
    fun textFormatterSelectsTitleStatusEvidenceAndNextAction() {
        val report = CapabilityCheckEvaluator.evaluate(
            base(
                rates = CapabilityCheckEvaluator.rateProbes { hz ->
                    if (hz == 96000) RateProbeOutcome.Rejected("state") else RateProbeOutcome.Initialized
                },
            ),
        )
        val strings = FakeStrings()
        val texts = CapabilityTextFormatter.formatAll(report, strings)
        assertEquals(report.rows.size, texts.size)

        val rateIndex = report.rows.indexOfFirst {
            it.subject == CapabilitySubject.SampleRate(96000)
        }
        val rejected = texts[rateIndex]
        assertEquals("title:SampleRate(hz=96000)", rejected.title)
        assertEquals("status:UNSUPPORTED", rejected.status)
        assertEquals(
            "evidence:RateRejected(hz=96000, detail=state)",
            rejected.evidence,
        )
        assertEquals("next:action:CHOOSE_SUPPORTED_RATE", rejected.nextAction)
    }

    @Test
    fun formatterUsesNextLineForNonEmptyActionText() {
        val row = CapabilityRow(
            subject = CapabilitySubject.Notifications,
            status = CapabilityStatus.DENIED,
            evidence = CapabilityEvidence.NotificationDenied,
            action = CapabilityAction.GRANT_NOTIFICATIONS,
        )
        val text = CapabilityTextFormatter.format(row, FakeStrings())
        assertEquals("title:Notifications", text.title)
        assertEquals("status:DENIED", text.status)
        assertEquals("evidence:NotificationDenied", text.evidence)
        assertEquals("next:action:GRANT_NOTIFICATIONS", text.nextAction)
    }

    @Test
    fun evaluationAndFormattingDoNotTouchTheCompletionStoreOrPreferences() {
        val store = FakeStore()
        val report = CapabilityCheckEvaluator.evaluate(
            base(
                rates = CapabilityCheckEvaluator.rateProbes { RateProbeOutcome.Initialized },
            ),
        )
        CapabilityTextFormatter.formatAll(report, FakeStrings())
        // Pure evaluation never records completion (only an explicit skip/run does).
        assertEquals(0, store.marks)
        assertFalse(store.completed)
        // Only the explicit first-run decisions mutate the store.
        CapabilityFirstRunPrompt(store).shouldShow(false, false, false, false)
        assertEquals(0, store.marks)
    }

    @Test
    fun inputProbesReportSupportedFailedTimedOutAndDenied() {
        val inputs = listOf(
            InputProbe(3, "USB mic", InputProbeOutcome.Initialized),
            InputProbe(5, "Bluetooth mic", InputProbeOutcome.TimedOut),
            InputProbe(7, "Broken mic", InputProbeOutcome.Failed("route rejected")),
        )
        val report = CapabilityCheckEvaluator.evaluate(base().copy(inputs = inputs))
        val supported = report.row(CapabilitySubject.InputDevice(3, "USB mic"))
        assertEquals(CapabilityStatus.SUPPORTED, supported.status)
        assertEquals(
            CapabilityEvidence.InputInitialized(CapabilityCheckEvaluator.INPUT_PROBE_RATE_HZ),
            supported.evidence,
        )
        assertEquals(CapabilityAction.NONE, supported.action)
        val timedOut = report.row(CapabilitySubject.InputDevice(5, "Bluetooth mic"))
        assertEquals(CapabilityStatus.UNSUPPORTED, timedOut.status)
        assertEquals(CapabilityEvidence.InputTimedOut("Bluetooth mic"), timedOut.evidence)
        val failed = report.row(CapabilitySubject.InputDevice(7, "Broken mic"))
        assertEquals(CapabilityStatus.UNSUPPORTED, failed.status)
        assertEquals(CapabilityEvidence.InputFailed("Broken mic", "route rejected"), failed.evidence)

        val denied = CapabilityCheckEvaluator.evaluate(
            base(microphonePermissionGranted = false).copy(inputs = inputs),
        )
        val deniedRow = denied.row(CapabilitySubject.InputDevice(3, "USB mic"))
        assertEquals(CapabilityStatus.DENIED, deniedRow.status)
        assertEquals(CapabilityEvidence.PermissionDenied, deniedRow.evidence)
        assertEquals(CapabilityAction.GRANT_MICROPHONE_PERMISSION, deniedRow.action)
    }

    @Test
    fun emulatorMarksInitializedInputsEmulatorOnly() {
        val report = CapabilityCheckEvaluator.evaluate(
            base(isEmulator = true).copy(
                inputs = listOf(InputProbe(3, "EMU mic", InputProbeOutcome.Initialized)),
            ),
        )
        val row = report.row(CapabilitySubject.InputDevice(3, "EMU mic"))
        assertEquals(CapabilityStatus.EMULATOR_ONLY, row.status)
        assertEquals(CapabilityAction.VERIFY_ON_PHYSICAL_DEVICE, row.action)
    }

    @Test
    fun displayOrderPutsUnsupportedRowsFirstAndKeepsRelativeOrder() {
        val rows = listOf(
            CapabilityRow(
                CapabilitySubject.Notifications,
                CapabilityStatus.SUPPORTED,
                CapabilityEvidence.NotificationGranted,
                CapabilityAction.NONE,
            ),
            CapabilityRow(
                CapabilitySubject.SampleRate(96000),
                CapabilityStatus.UNVERIFIED,
                CapabilityEvidence.ProbeFailed(null),
                CapabilityAction.RE_RUN,
            ),
            CapabilityRow(
                CapabilitySubject.Storage,
                CapabilityStatus.FALLBACK,
                CapabilityEvidence.StorageReady("x", 1L),
                CapabilityAction.NONE,
            ),
            CapabilityRow(
                CapabilitySubject.NativeFft,
                CapabilityStatus.UNSUPPORTED,
                CapabilityEvidence.NativeUnavailable(null),
                CapabilityAction.NONE,
            ),
            CapabilityRow(
                CapabilitySubject.MicrophonePermission,
                CapabilityStatus.DENIED,
                CapabilityEvidence.PermissionDenied,
                CapabilityAction.GRANT_MICROPHONE_PERMISSION,
            ),
            CapabilityRow(
                CapabilitySubject.Display,
                CapabilityStatus.EMULATOR_ONLY,
                CapabilityEvidence.DisplayRefresh(60f, emptyList()),
                CapabilityAction.VERIFY_ON_PHYSICAL_DEVICE,
            ),
        )
        val ordered = CapabilityDisplay.order(rows)
        assertEquals(
            listOf(
                CapabilityStatus.UNSUPPORTED,
                CapabilityStatus.DENIED,
                CapabilityStatus.EMULATOR_ONLY,
                CapabilityStatus.UNVERIFIED,
                CapabilityStatus.FALLBACK,
                CapabilityStatus.SUPPORTED,
            ),
            ordered.map { it.status },
        )
        assertEquals(rows.size, ordered.size)
        assertEquals(rows.toSet(), ordered.toSet())
    }

    @Test
    fun unsupportedInputDevicesArePersistedAndRemovedFromSelection() {
        val inputs = listOf(
            InputProbe(3, "USB mic", InputProbeOutcome.Initialized),
            InputProbe(5, "Bluetooth mic", InputProbeOutcome.TimedOut),
            InputProbe(7, "Broken mic", InputProbeOutcome.Failed("route rejected")),
            InputProbe(9, "Skipped mic", InputProbeOutcome.NotTested),
        )
        val result = base().copy(inputs = inputs)
        assertEquals(setOf(5, 7), InputDeviceAvailability.unavailableIds(result))
        assertEquals(
            setOf(5, 7),
            InputDeviceAvailability.persistedUnavailable(result, setOf(11)),
        )
        assertEquals(
            setOf(11),
            InputDeviceAvailability.persistedUnavailable(
                result.copy(microphonePermissionGranted = false),
                setOf(11),
            ),
        )
        val devices = listOf(
            InputDeviceInfo(3, "USB mic", 2),
            InputDeviceInfo(5, "Bluetooth mic", 1),
            InputDeviceInfo(7, "Broken mic", 2),
            InputDeviceInfo(11, "Skipped mic", 1),
        )
        val unavailable = setOf(5, 7)
        assertEquals(
            listOf(3, 11),
            InputDeviceAvailability.selectableDevices(devices, unavailable).map { it.id },
        )
        assertEquals(
            InputSelection.SYSTEM_DEFAULT_ID,
            InputDeviceAvailability.effectiveDeviceId(5, devices, unavailable),
        )
        assertEquals(3, InputDeviceAvailability.effectiveDeviceId(3, devices, unavailable))
        assertEquals(
            InputSelection.SYSTEM_DEFAULT_ID,
            InputDeviceAvailability.effectiveDeviceId(99, devices, unavailable),
        )
        assertEquals(
            InputSelection.SYSTEM_DEFAULT_ID,
            InputDeviceAvailability.effectiveDeviceId(0, devices, unavailable),
        )
    }
}
