package dev.spectralog.app

/**
 * Resolves a requested preset, preferred input route and logical input channel
 * to an initialized, started capture handle.
 *
 * Fallback rules (all Android-free so JVM tests can verify them):
 *
 * - Only initialization failures trigger the next attempt in
 *   [CaptureInputPlan.attempts]: [open] throws, [inspect] throws or returns
 *   false. A started handle whose [start] throws is released and reported as a
 *   final failure, never retried.
 * - Every failed handle that was opened is released exactly once.
 * - The first successful attempt becomes the reported identity. Fallback flags
 *   are true only when the initialized value differs from the requested one, so
 *   the identity never claims a capability the initialized `AudioRecord` did
 *   not provide.
 * - [observeRoute] reports the platform's actual routed device when available
 *   (`AudioRecord.getRoutedDevice()`); null means routing could not be observed
 *   and an accepted preferred route is reported as requested, not confirmed.
 * - An observed route that differs from the preferred route is reported as a
 *   route fallback even if initialization of the preferred route appeared to
 *   succeed, because the platform actually routed elsewhere.
 */
object CaptureInputResolver {
    fun <T> open(
        requestedPreset: AudioSourcePreset,
        requestedChannel: InputChannel,
        requestedRoute: InputRoute?,
        availableRouteIds: Set<Int>,
        open: (InputAttempt) -> T,
        inspect: (T, InputAttempt) -> Boolean,
        start: (T) -> Unit,
        observeRoute: (T) -> InputRoute?,
        release: (T) -> Unit,
        initFailure: (InputAttempt) -> Throwable,
    ): AudioSourceResolution<T> {
        val attempts = CaptureInputPlan.attempts(
            requestedPreset = requestedPreset,
            requestedRouteId = requestedRoute?.deviceId ?: InputSelection.SYSTEM_DEFAULT_ID,
            requestedChannel = requestedChannel,
            availableRouteIds = availableRouteIds,
        )
        var lastError: Throwable? = null
        for (attempt in attempts) {
            val handle = try {
                open(attempt)
            } catch (t: Throwable) {
                lastError = t
                continue
            }
            val initialized = try {
                inspect(handle, attempt)
            } catch (t: Throwable) {
                releaseHandle(handle, release)
                lastError = t
                continue
            }
            if (!initialized) {
                releaseHandle(handle, release)
                lastError = initFailure(attempt)
                continue
            }
            try {
                start(handle)
            } catch (t: Throwable) {
                releaseHandle(handle, release)
                return AudioSourceResolution.Failure(t)
            }
            val observed = runCatching { observeRoute(handle) }
                .getOrNull()
                ?.takeIf { it.deviceId != InputSelection.SYSTEM_DEFAULT_ID }
            return AudioSourceResolution.Success(
                handle = handle,
                identity = identity(
                    requestedPreset = requestedPreset,
                    requestedChannel = requestedChannel,
                    requestedRoute = requestedRoute,
                    attempt = attempt,
                    observedRoute = observed,
                ),
            )
        }
        return AudioSourceResolution.Failure(
            lastError ?: IllegalStateException("No capture input attempt was available"),
        )
    }

    private fun identity(
        requestedPreset: AudioSourcePreset,
        requestedChannel: InputChannel,
        requestedRoute: InputRoute?,
        attempt: InputAttempt,
        observedRoute: InputRoute?,
    ): CaptureSourceIdentity.Device {
        val usedFallback = requestedPreset != AudioSourcePreset.DEFAULT &&
            attempt.preset == AudioSourcePreset.DEFAULT
        val initializedRoute: InputRoute?
        val confirmed: Boolean
        if (observedRoute != null) {
            initializedRoute = observedRoute
            confirmed = true
        } else if (attempt.routeId != InputSelection.SYSTEM_DEFAULT_ID &&
            requestedRoute?.deviceId == attempt.routeId
        ) {
            // The preference was accepted by setPreferredDevice, but the
            // platform did not report an actual route; do not claim it applied.
            initializedRoute = requestedRoute
            confirmed = false
        } else {
            initializedRoute = null
            confirmed = false
        }
        return CaptureSourceIdentity.Device(
            requestedPreset = requestedPreset,
            initializedPreset = attempt.preset,
            usedFallback = usedFallback,
            requestedChannel = requestedChannel,
            initializedChannel = attempt.channel,
            requestedInputRoute = requestedRoute,
            initializedInputRoute = initializedRoute,
            inputRouteFallback = requestedRoute != null &&
                initializedRoute?.deviceId != requestedRoute.deviceId,
            inputRouteConfirmed = confirmed,
        )
    }

    private fun <T> releaseHandle(handle: T, release: (T) -> Unit) {
        runCatching { release(handle) }
    }
}
