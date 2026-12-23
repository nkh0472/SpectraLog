/*
 * JNI bridge between dev.spectralog.fft.PffftNative and the vendored PFFFT.
 *
 * All native buffers handed to PFFFT are allocated with pffft_aligned_malloc so
 * they satisfy PFFFT's SIMD alignment requirement regardless of how the JVM
 * lays out the Java float[] arrays.
 */

#include <jni.h>
#include <stdint.h>
#include <stdlib.h>

#include "pffft.h"

#define SPECTRALOG_FFT_MIN_SIZE 256
#define SPECTRALOG_FFT_MAX_SIZE 32768

typedef struct SpectraLogPffftHandle {
    PFFFT_Setup *setup;
    float *work;
    float *input;
    float *output;
    int size;
} SpectraLogPffftHandle;

static int spectralog_is_valid_size(jint size) {
    return size >= SPECTRALOG_FFT_MIN_SIZE &&
           size <= SPECTRALOG_FFT_MAX_SIZE &&
           (size & (size - 1)) == 0;
}

JNIEXPORT jlong JNICALL
Java_dev_spectralog_fft_PffftNative_nativeCreate(JNIEnv *env, jobject thiz, jint size) {
    (void) env;
    (void) thiz;

    if (!spectralog_is_valid_size(size)) {
        return (jlong) 0;
    }

    SpectraLogPffftHandle *handle =
        (SpectraLogPffftHandle *) malloc(sizeof(SpectraLogPffftHandle));
    if (handle == NULL) {
        return (jlong) 0;
    }

    handle->setup = pffft_new_setup((int) size, PFFFT_REAL);
    handle->work = NULL;
    handle->input = NULL;
    handle->output = NULL;
    handle->size = (int) size;

    if (handle->setup == NULL) {
        free(handle);
        return (jlong) 0;
    }

    handle->work = (float *) pffft_aligned_malloc((size_t) size * sizeof(float));
    handle->input = (float *) pffft_aligned_malloc((size_t) size * sizeof(float));
    handle->output = (float *) pffft_aligned_malloc((size_t) size * sizeof(float));
    if (handle->work == NULL || handle->input == NULL || handle->output == NULL) {
        pffft_destroy_setup(handle->setup);
        if (handle->work != NULL) pffft_aligned_free(handle->work);
        if (handle->input != NULL) pffft_aligned_free(handle->input);
        if (handle->output != NULL) pffft_aligned_free(handle->output);
        free(handle);
        return (jlong) 0;
    }

    return (jlong) (intptr_t) handle;
}

JNIEXPORT void JNICALL
Java_dev_spectralog_fft_PffftNative_nativeDestroy(JNIEnv *env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;

    SpectraLogPffftHandle *h = (SpectraLogPffftHandle *) (intptr_t) handle;
    if (h == NULL) {
        return;
    }
    if (h->setup != NULL) {
        pffft_destroy_setup(h->setup);
    }
    if (h->work != NULL) {
        pffft_aligned_free(h->work);
    }
    if (h->input != NULL) {
        pffft_aligned_free(h->input);
    }
    if (h->output != NULL) {
        pffft_aligned_free(h->output);
    }
    free(h);
}

JNIEXPORT jboolean JNICALL
Java_dev_spectralog_fft_PffftNative_nativeForward(JNIEnv *env, jobject thiz, jlong handle,
                                                  jfloatArray input, jfloatArray output) {
    (void) thiz;

    SpectraLogPffftHandle *h = (SpectraLogPffftHandle *) (intptr_t) handle;
    if (env == NULL || h == NULL || h->setup == NULL || h->work == NULL ||
        h->input == NULL || h->output == NULL ||
        !spectralog_is_valid_size(h->size)) {
        return JNI_FALSE;
    }
    if (input == NULL || output == NULL) {
        return JNI_FALSE;
    }

    jsize n = (*env)->GetArrayLength(env, input);
    if (n != (jsize) h->size) {
        return JNI_FALSE;
    }
    if ((*env)->GetArrayLength(env, output) != (jsize) h->size) {
        return JNI_FALSE;
    }

    jboolean ok = JNI_FALSE;
    (*env)->GetFloatArrayRegion(env, input, 0, n, (jfloat *) h->input);
    if (!(*env)->ExceptionCheck(env)) {
        pffft_transform_ordered(h->setup, h->input, h->output, h->work, PFFFT_FORWARD);
        (*env)->SetFloatArrayRegion(env, output, 0, n, (jfloat *) h->output);
        if (!(*env)->ExceptionCheck(env)) {
            ok = JNI_TRUE;
        }
    }
    return ok;
}
