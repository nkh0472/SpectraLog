#ifndef SPECTRALOG_SPECTRUM_BANDS_H
#define SPECTRALOG_SPECTRUM_BANDS_H

/*
 * C entry points for the native band-power kernel. They are exported so the
 * scalar fallback can be compiled and exercised on a host toolchain (the JNI
 * wrappers live in spectrum_bands.c and are compiled out when
 * SPECTRALOG_BAND_KERNEL_NO_JNI is defined).
 */

#ifdef __cplusplus
extern "C" {
#endif

/* Creates a band layout: band_count RBJ band-pass resonators at the supplied
 * ascending centre frequencies, matching BandSpectrumAnalyzer. Returns NULL
 * when the layout is invalid or memory allocation fails. */
void *splg_bands_create(int band_count, int sample_rate, const float *centers, float q, float floor_db);

/* Destroys a handle; NULL is accepted. */
void splg_bands_destroy(void *handle);

/* Clears filter state, smoothed power and the primed flag for the inclusive
 * [first, last] band range. */
void splg_bands_reset(void *handle, int first, int last);

/* Feeds [length] samples through the filters of bands [first, last] without
 * touching smoothed power, primed flags or output (optional warm-up). */
void splg_bands_warmup(void *handle, int first, int last, const float *samples, int length);

/* Runs one hop for the inclusive [first, last] active band range. alpha and
 * out_db are indexed by band (length >= band_count). Only out_db[first..last]
 * is written. Returns 0 on success. */
int splg_bands_analyze(
    void *handle,
    const float *samples,
    int hop,
    int first,
    int last,
    const float *alpha,
    float *out_db);

#ifdef __cplusplus
}
#endif

#endif /* SPECTRALOG_SPECTRUM_BANDS_H */
