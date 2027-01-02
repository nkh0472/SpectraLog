/*
 * Native fractional-octave / constant-Q band power kernel.
 *
 * Mirrors the Kotlin BandSpectrumAnalyzer definition: one RBJ band-pass
 * resonator per band, hop mean power, per-band smoothing supplied by the
 * caller as alpha, and final dB = 20*log10(max(sqrt(2*smoothed), floor)).
 *
 * Layout is struct-of-arrays. On AArch64 the inner loop processes eight bands
 * per sample (one shared sample broadcast feeding two groups of four lanes,
 * with NEON FMA), then a four-band group for the remainder, then scalar
 * single-band loops. Other ABIs use the scalar loop only. The scalar loop is
 * compiled with -ffp-contract=off (set in CMakeLists.txt / the host test
 * command) so it matches the Kotlin float recurrence's rounding.
 *
 * JNI entry points are compiled out when SPECTRALOG_BAND_KERNEL_NO_JNI is
 * defined, which lets a host toolchain compile the scalar kernel directly.
 */
#include "spectrum_bands.h"

#include <limits.h>
#include <math.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "pffft.h"

#if !defined(SPECTRALOG_BAND_KERNEL_NO_JNI)
#include <jni.h>
#endif

/*
 * NEON is used only on AArch64. NDK clang defines __ARM_NEON by default even
 * for the default armeabi-v7a target, and the project keeps the 32-bit ABI on
 * its baseline FPU without forcing NEON; scalar fallback covers armv7 and
 * x86_64.
 */
#if defined(__aarch64__) && defined(__ARM_NEON)
#include <arm_neon.h>
#define SPLG_USE_NEON 1
#else
#define SPLG_USE_NEON 0
#endif

#define SPLG_PI 3.14159265358979323846
#define SPLG_MAX_BANDS 65536
/* Coeff/state arrays are padded to eight floats so group loads stay in range. */
#define SPLG_PAD 8

typedef struct {
    int band_count;
    int padded_count;
    int sample_rate;
    int sample_capacity;
    float *samples;
    float *alpha;
    float *out_db;
    float *b0;
    float *b2;
    float *a1;
    float *a2;
    float *z1;
    float *z2;
    double *smoothed;
    unsigned char *primed;
    double floor_amplitude;
} spectralog_bands_t;

static void *splg_alloc_zero(size_t bytes) {
    void *p = pffft_aligned_malloc(bytes);
    if (p != NULL) {
        memset(p, 0, bytes);
    }
    return p;
}

static void splg_free(void *p) {
    if (p != NULL) {
        pffft_aligned_free(p);
    }
}

static int splg_valid_range(const spectralog_bands_t *h, int first, int last) {
    return first >= 0 && last < h->band_count && first <= last;
}

/* ------------------------------------------------------------------------- */
/* Scalar implementation                                                     */
/* ------------------------------------------------------------------------- */

static void splg_scan_band_scalar(
    spectralog_bands_t *h,
    int band,
    const float *samples,
    int hop,
    double *out_sum) {
    const float b0 = h->b0[band];
    const float b2 = h->b2[band];
    const float a1 = h->a1[band];
    const float a2 = h->a2[band];
    float z1 = h->z1[band];
    float z2 = h->z2[band];
    double sum = 0.0;
    for (int i = 0; i < hop; i++) {
        const float x = samples[i];
        const float y = b0 * x + z1;
        /* b1 is exactly zero for the band-pass response, so
         * z1' = b1*x - a1*y + z2 = z2 - a1*y. */
        const float z1_next = z2 - a1 * y;
        const float z2_next = b2 * x - a2 * y;
        z1 = z1_next;
        z2 = z2_next;
        sum += (double)(y * y);
    }
    h->z1[band] = z1;
    h->z2[band] = z2;
    *out_sum = sum;
}

/* ------------------------------------------------------------------------- */
/* AArch64 NEON implementation                                               */
/* ------------------------------------------------------------------------- */

#if SPLG_USE_NEON
/* Flush the float accumulator lanes into double sums every 64 samples so a
 * long hop cannot lose precision through float accumulation. */
#define SPLG_FLUSH_LANES 64

static void splg_scan_group4(
    spectralog_bands_t *h,
    int first,
    const float *samples,
    int hop,
    double *out_sum) {
    const float32x4_t b0 = vld1q_f32(h->b0 + first);
    const float32x4_t b2 = vld1q_f32(h->b2 + first);
    const float32x4_t a1 = vld1q_f32(h->a1 + first);
    const float32x4_t a2 = vld1q_f32(h->a2 + first);
    float32x4_t z1 = vld1q_f32(h->z1 + first);
    float32x4_t z2 = vld1q_f32(h->z2 + first);
    float32x4_t acc = vdupq_n_f32(0.0f);
    float lanes[4];
    int i = 0;
    while (i < hop) {
        int end = i + SPLG_FLUSH_LANES;
        if (end > hop) {
            end = hop;
        }
        for (; i < end; i++) {
            const float32x4_t x = vdupq_n_f32(samples[i]);
            const float32x4_t y = vfmaq_f32(z1, b0, x);
            z1 = vfmsq_f32(z2, a1, y);
            z2 = vfmsq_f32(vmulq_f32(b2, x), a2, y);
            acc = vfmaq_f32(acc, y, y);
        }
        vst1q_f32(lanes, acc);
        out_sum[0] += (double)lanes[0];
        out_sum[1] += (double)lanes[1];
        out_sum[2] += (double)lanes[2];
        out_sum[3] += (double)lanes[3];
        acc = vdupq_n_f32(0.0f);
    }
    vst1q_f32(h->z1 + first, z1);
    vst1q_f32(h->z2 + first, z2);
}

static void splg_scan_group8(
    spectralog_bands_t *h,
    int first,
    const float *samples,
    int hop,
    double *out_sum) {
    const float32x4_t b0a = vld1q_f32(h->b0 + first);
    const float32x4_t b0b = vld1q_f32(h->b0 + first + 4);
    const float32x4_t b2a = vld1q_f32(h->b2 + first);
    const float32x4_t b2b = vld1q_f32(h->b2 + first + 4);
    const float32x4_t a1a = vld1q_f32(h->a1 + first);
    const float32x4_t a1b = vld1q_f32(h->a1 + first + 4);
    const float32x4_t a2a = vld1q_f32(h->a2 + first);
    const float32x4_t a2b = vld1q_f32(h->a2 + first + 4);
    float32x4_t z1a = vld1q_f32(h->z1 + first);
    float32x4_t z1b = vld1q_f32(h->z1 + first + 4);
    float32x4_t z2a = vld1q_f32(h->z2 + first);
    float32x4_t z2b = vld1q_f32(h->z2 + first + 4);
    float32x4_t acca = vdupq_n_f32(0.0f);
    float32x4_t accb = vdupq_n_f32(0.0f);
    float lanes_a[4];
    float lanes_b[4];
    int i = 0;
    while (i < hop) {
        int end = i + SPLG_FLUSH_LANES;
        if (end > hop) {
            end = hop;
        }
        for (; i < end; i++) {
            const float32x4_t x = vdupq_n_f32(samples[i]);
            const float32x4_t ya = vfmaq_f32(z1a, b0a, x);
            z1a = vfmsq_f32(z2a, a1a, ya);
            z2a = vfmsq_f32(vmulq_f32(b2a, x), a2a, ya);
            const float32x4_t yb = vfmaq_f32(z1b, b0b, x);
            z1b = vfmsq_f32(z2b, a1b, yb);
            z2b = vfmsq_f32(vmulq_f32(b2b, x), a2b, yb);
            acca = vfmaq_f32(acca, ya, ya);
            accb = vfmaq_f32(accb, yb, yb);
        }
        vst1q_f32(lanes_a, acca);
        vst1q_f32(lanes_b, accb);
        out_sum[0] += (double)lanes_a[0];
        out_sum[1] += (double)lanes_a[1];
        out_sum[2] += (double)lanes_a[2];
        out_sum[3] += (double)lanes_a[3];
        out_sum[4] += (double)lanes_b[0];
        out_sum[5] += (double)lanes_b[1];
        out_sum[6] += (double)lanes_b[2];
        out_sum[7] += (double)lanes_b[3];
        acca = vdupq_n_f32(0.0f);
        accb = vdupq_n_f32(0.0f);
    }
    vst1q_f32(h->z1 + first, z1a);
    vst1q_f32(h->z1 + first + 4, z1b);
    vst1q_f32(h->z2 + first, z2a);
    vst1q_f32(h->z2 + first + 4, z2b);
}
#endif /* SPLG_USE_NEON */

static void splg_finish_band(
    spectralog_bands_t *h,
    int band,
    double power_sum,
    int hop,
    const float *alpha,
    float *out_db) {
    const double mean_power = power_sum / (double)hop;
    double smoothed;
    if (h->primed[band]) {
        smoothed = h->smoothed[band] + (double)alpha[band] * (mean_power - h->smoothed[band]);
    } else {
        smoothed = mean_power;
    }
    h->smoothed[band] = smoothed;
    h->primed[band] = 1;
    double amplitude = sqrt(2.0 * smoothed);
    if (amplitude < h->floor_amplitude) {
        amplitude = h->floor_amplitude;
    }
    out_db[band] = (float)(20.0 * log10(amplitude));
}

/* ------------------------------------------------------------------------- */
/* C API                                                                     */
/* ------------------------------------------------------------------------- */

void *splg_bands_create(int band_count, int sample_rate, const float *centers, float q, float floor_db) {
    if (band_count <= 0 || band_count > SPLG_MAX_BANDS || sample_rate <= 0 || centers == NULL) {
        return NULL;
    }
    if (!(q > 0.0f)) {
        return NULL;
    }
    const double nyquist = (double)sample_rate / 2.0;
    for (int i = 0; i < band_count; i++) {
        const float c = centers[i];
        if (!(c > 0.0f) || !((double)c < nyquist)) {
            return NULL;
        }
        if (i > 0 && !(c > centers[i - 1])) {
            return NULL;
        }
    }

    spectralog_bands_t *h = (spectralog_bands_t *)splg_alloc_zero(sizeof(spectralog_bands_t));
    if (h == NULL) {
        return NULL;
    }
    h->band_count = band_count;
    h->padded_count = ((band_count + SPLG_PAD - 1) / SPLG_PAD) * SPLG_PAD;
    h->sample_rate = sample_rate;
    h->sample_capacity = 0;
    h->floor_amplitude = pow(10.0, (double)floor_db / 20.0);

    const size_t f_count = (size_t)h->padded_count;
    const size_t d_count = (size_t)h->padded_count;
    h->alpha = (float *)splg_alloc_zero(f_count * sizeof(float));
    h->out_db = (float *)splg_alloc_zero(f_count * sizeof(float));
    h->b0 = (float *)splg_alloc_zero(f_count * sizeof(float));
    h->b2 = (float *)splg_alloc_zero(f_count * sizeof(float));
    h->a1 = (float *)splg_alloc_zero(f_count * sizeof(float));
    h->a2 = (float *)splg_alloc_zero(f_count * sizeof(float));
    h->z1 = (float *)splg_alloc_zero(f_count * sizeof(float));
    h->z2 = (float *)splg_alloc_zero(f_count * sizeof(float));
    h->smoothed = (double *)splg_alloc_zero(d_count * sizeof(double));
    h->primed = (unsigned char *)splg_alloc_zero(d_count * sizeof(unsigned char));
    if (h->alpha == NULL || h->out_db == NULL || h->b0 == NULL || h->b2 == NULL ||
        h->a1 == NULL || h->a2 == NULL || h->z1 == NULL || h->z2 == NULL ||
        h->smoothed == NULL || h->primed == NULL) {
        splg_bands_destroy(h);
        return NULL;
    }

    /*
     * Same RBJ band-pass computation as BiquadFilter: coefficients are
     * derived in double, then rounded to float (the response's b1 is zero).
     */
    for (int i = 0; i < band_count; i++) {
        const double w0 = 2.0 * SPLG_PI * (double)centers[i] / (double)sample_rate;
        const double cos_w0 = cos(w0);
        const double sin_w0 = sin(w0);
        const double alpha = sin_w0 / (2.0 * (double)q);
        const double a0 = 1.0 + alpha;
        h->b0[i] = (float)(alpha / a0);
        h->b2[i] = (float)(-alpha / a0);
        h->a1[i] = (float)(-2.0 * cos_w0 / a0);
        h->a2[i] = (float)((1.0 - alpha) / a0);
    }
    return h;
}

void splg_bands_destroy(void *handle) {
    spectralog_bands_t *h = (spectralog_bands_t *)handle;
    if (h == NULL) {
        return;
    }
    splg_free(h->samples);
    splg_free(h->alpha);
    splg_free(h->out_db);
    splg_free(h->b0);
    splg_free(h->b2);
    splg_free(h->a1);
    splg_free(h->a2);
    splg_free(h->z1);
    splg_free(h->z2);
    splg_free(h->smoothed);
    splg_free(h->primed);
    splg_free(h);
}

void splg_bands_reset(void *handle, int first, int last) {
    spectralog_bands_t *h = (spectralog_bands_t *)handle;
    if (h == NULL || !splg_valid_range(h, first, last)) {
        return;
    }
    for (int b = first; b <= last; b++) {
        h->z1[b] = 0.0f;
        h->z2[b] = 0.0f;
        h->smoothed[b] = 0.0;
        h->primed[b] = 0;
    }
}

void splg_bands_warmup(void *handle, int first, int last, const float *samples, int length) {
    spectralog_bands_t *h = (spectralog_bands_t *)handle;
    if (h == NULL || samples == NULL || length <= 0 || !splg_valid_range(h, first, last)) {
        return;
    }
    for (int b = first; b <= last; b++) {
        const float b0 = h->b0[b];
        const float b2 = h->b2[b];
        const float a1 = h->a1[b];
        const float a2 = h->a2[b];
        float z1 = h->z1[b];
        float z2 = h->z2[b];
        for (int i = 0; i < length; i++) {
            const float x = samples[i];
            const float y = b0 * x + z1;
            const float z1_next = z2 - a1 * y;
            const float z2_next = b2 * x - a2 * y;
            z1 = z1_next;
            z2 = z2_next;
        }
        h->z1[b] = z1;
        h->z2[b] = z2;
    }
}

int splg_bands_analyze(
    void *handle,
    const float *samples,
    int hop,
    int first,
    int last,
    const float *alpha,
    float *out_db) {
    spectralog_bands_t *h = (spectralog_bands_t *)handle;
    if (h == NULL || samples == NULL || alpha == NULL || out_db == NULL || hop <= 0) {
        return 1;
    }
    if (first > last) {
        return 0;
    }
    if (!splg_valid_range(h, first, last)) {
        return 1;
    }
    int b = first;
#if SPLG_USE_NEON
    for (; b + 8 <= last + 1; b += 8) {
        double sums[8] = {0.0};
        splg_scan_group8(h, b, samples, hop, sums);
        for (int k = 0; k < 8; k++) {
            splg_finish_band(h, b + k, sums[k], hop, alpha, out_db);
        }
    }
    if (b + 4 <= last + 1) {
        double sums[4] = {0.0};
        splg_scan_group4(h, b, samples, hop, sums);
        for (int k = 0; k < 4; k++) {
            splg_finish_band(h, b + k, sums[k], hop, alpha, out_db);
        }
        b += 4;
    }
#endif
    for (; b <= last; b++) {
        double sum = 0.0;
        splg_scan_band_scalar(h, b, samples, hop, &sum);
        splg_finish_band(h, b, sum, hop, alpha, out_db);
    }
    return 0;
}

/* ------------------------------------------------------------------------- */
/* JNI bridge (dev.spectralog.bands.BandNative)                              */
/* ------------------------------------------------------------------------- */

#if !defined(SPECTRALOG_BAND_KERNEL_NO_JNI)

static spectralog_bands_t *splg_from_handle(jlong handle) {
    return (spectralog_bands_t *)(intptr_t)handle;
}

static jlong splg_to_handle(const void *handle) {
    return (jlong)(intptr_t)handle;
}

static void splg_throw_oom(JNIEnv *env, const char *message) {
    if (!(*env)->ExceptionCheck(env)) {
        jclass cls = (*env)->FindClass(env, "java/lang/OutOfMemoryError");
        if (cls != NULL) {
            (*env)->ThrowNew(env, cls, message);
        }
    }
}

static int splg_ensure_samples(spectralog_bands_t *h, int capacity) {
    if (capacity <= h->sample_capacity) {
        return 1;
    }
    int new_capacity = h->sample_capacity > 0 ? h->sample_capacity : 1024;
    while (new_capacity < capacity) {
        if (new_capacity > INT_MAX / 2) {
            new_capacity = capacity;
            break;
        }
        new_capacity *= 2;
    }
    float *buffer = (float *)pffft_aligned_malloc((size_t)new_capacity * sizeof(float));
    if (buffer == NULL) {
        return 0;
    }
    if (h->samples != NULL) {
        pffft_aligned_free(h->samples);
    }
    h->samples = buffer;
    h->sample_capacity = new_capacity;
    return 1;
}

JNIEXPORT jlong JNICALL Java_dev_spectralog_bands_BandNative_nativeCreate(
    JNIEnv *env,
    jobject obj,
    jint sample_rate,
    jfloatArray centers,
    jfloat q,
    jfloat floor_db) {
    (void)obj;
    if (centers == NULL) {
        return 0;
    }
    const jsize count = (*env)->GetArrayLength(env, centers);
    if (count <= 0 || count > SPLG_MAX_BANDS) {
        return 0;
    }
    float *tmp = (float *)malloc((size_t)count * sizeof(float));
    if (tmp == NULL) {
        splg_throw_oom(env, "cannot allocate band centre scratch buffer");
        return 0;
    }
    (*env)->GetFloatArrayRegion(env, centers, 0, count, tmp);
    if ((*env)->ExceptionCheck(env)) {
        free(tmp);
        return 0;
    }
    void *handle = splg_bands_create((int)count, (int)sample_rate, tmp, (float)q, (float)floor_db);
    free(tmp);
    return splg_to_handle(handle);
}

JNIEXPORT void JNICALL Java_dev_spectralog_bands_BandNative_nativeDestroy(
    JNIEnv *env,
    jobject obj,
    jlong handle) {
    (void)env;
    (void)obj;
    splg_bands_destroy(splg_from_handle(handle));
}

JNIEXPORT void JNICALL Java_dev_spectralog_bands_BandNative_nativeReset(
    JNIEnv *env,
    jobject obj,
    jlong handle,
    jint first,
    jint last) {
    (void)env;
    (void)obj;
    splg_bands_reset(splg_from_handle(handle), (int)first, (int)last);
}

JNIEXPORT void JNICALL Java_dev_spectralog_bands_BandNative_nativeWarmup(
    JNIEnv *env,
    jobject obj,
    jlong handle,
    jint first,
    jint last,
    jfloatArray samples,
    jint offset,
    jint length) {
    (void)obj;
    spectralog_bands_t *h = splg_from_handle(handle);
    if (h == NULL || samples == NULL || length <= 0) {
        return;
    }
    if (!splg_valid_range(h, (int)first, (int)last)) {
        return;
    }
    if (!splg_ensure_samples(h, (int)length)) {
        splg_throw_oom(env, "cannot grow band analysis sample buffer");
        return;
    }
    (*env)->GetFloatArrayRegion(env, samples, offset, length, h->samples);
    if ((*env)->ExceptionCheck(env)) {
        return;
    }
    splg_bands_warmup(h, (int)first, (int)last, h->samples, (int)length);
}

JNIEXPORT void JNICALL Java_dev_spectralog_bands_BandNative_nativeAnalyze(
    JNIEnv *env,
    jobject obj,
    jlong handle,
    jfloatArray samples,
    jint offset,
    jint hop_samples,
    jint first,
    jint last,
    jfloatArray alpha,
    jfloatArray out_db) {
    (void)obj;
    spectralog_bands_t *h = splg_from_handle(handle);
    if (h == NULL || samples == NULL || alpha == NULL || out_db == NULL || hop_samples <= 0) {
        return;
    }
    if (!splg_valid_range(h, (int)first, (int)last)) {
        return;
    }
    if (!splg_ensure_samples(h, (int)hop_samples)) {
        splg_throw_oom(env, "cannot grow band analysis sample buffer");
        return;
    }
    (*env)->GetFloatArrayRegion(env, samples, offset, hop_samples, h->samples);
    if ((*env)->ExceptionCheck(env)) {
        return;
    }
    const jsize count = (jsize)(last - first + 1);
    (*env)->GetFloatArrayRegion(env, alpha, first, count, h->alpha + first);
    if ((*env)->ExceptionCheck(env)) {
        return;
    }
    if (splg_bands_analyze(h, h->samples, (int)hop_samples, (int)first, (int)last, h->alpha, h->out_db) != 0) {
        return;
    }
    (*env)->SetFloatArrayRegion(env, out_db, first, count, h->out_db + first);
}

#endif /* !SPECTRALOG_BAND_KERNEL_NO_JNI */
