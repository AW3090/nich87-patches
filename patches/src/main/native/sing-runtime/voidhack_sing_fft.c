#include <jni.h>

enum { RADIX = 2048, SIZE = 3 * RADIX };

// Preserve the Java butterfly order. The stage-local roots let clang vectorize
// adjacent butterflies without gathers or floating-point contraction.
static void transform(float *restrict real, float *restrict imag, const float *restrict roots) {
    for (int half = 1; half < RADIX; half *= 2) {
        const float *cosine = roots + half;
        const float *sine = roots + RADIX + half;
        for (int block = 0; block < SIZE; block += 2 * half) {
            for (int k = 0; k < half; ++k) {
                const int lo = block + k, hi = lo + half;
                const float x = real[hi] * cosine[k] - imag[hi] * sine[k];
                const float y = real[hi] * sine[k] + imag[hi] * cosine[k];
                real[hi] = real[lo] - x;
                imag[hi] = imag[lo] - y;
                real[lo] += x;
                imag[lo] += y;
            }
        }
    }
}

JNIEXPORT jboolean JNICALL
Java_app_voidhack_extension_applemusic_sing_MdxSpectrum_transformRadixTwo(
        JNIEnv *env, jclass type, jfloatArray re, jfloatArray im, jfloatArray table) {
    (void)type;
    if ((*env)->GetArrayLength(env, re) != SIZE || (*env)->GetArrayLength(env, im) != SIZE
            || (*env)->GetArrayLength(env, table) != 2 * RADIX) return JNI_FALSE;

    // Pin only the scratch for one FFT. Never hold it across model calls.
    jboolean ok = JNI_FALSE;
    float *real = (*env)->GetPrimitiveArrayCritical(env, re, NULL);
    if (!real) return JNI_FALSE;
    float *imag = (*env)->GetPrimitiveArrayCritical(env, im, NULL);
    if (imag) {
        float *roots = (*env)->GetPrimitiveArrayCritical(env, table, NULL);
        if (roots) {
            transform(real, imag, roots);
            ok = JNI_TRUE;
            (*env)->ReleasePrimitiveArrayCritical(env, table, roots, JNI_ABORT);
        }
        (*env)->ReleasePrimitiveArrayCritical(env, im, imag, 0);
    }
    (*env)->ReleasePrimitiveArrayCritical(env, re, real, 0);
    return ok;
}
