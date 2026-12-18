// Include the production scanner with the exact same parsing, matching and
// heap policy. The version script exports only the private test entry points.
#include <stdint.h>
extern int32_t trial_dot(const int8_t *, const int8_t *, int32_t);
#define ASV3_DOT_KERNEL trial_dot
#define Java_com_animeshelf_app_VectorSimd_scanAsv2BatchNative Java_com_animeshelf_app_VectorTrial_nativeRust
#include "local_file_move.c"

JNIEXPORT jlong JNICALL
Java_com_animeshelf_app_VectorTrial_nativeBlock(JNIEnv *env, jclass cls, jobject data,
                                                jint rows, jint width, jboolean rust) {
    (void)cls;
    const int8_t *bytes = NULL;
    if (data != NULL && rows > 0 && rows <= 4096 && (width == 64 || width == 384 || width == 512)) {
        jlong size = (*env)->GetDirectBufferCapacity(env, data);
        if ((*env)->ExceptionCheck(env)) return 0;
        if ((jlong)rows * width <= size) {
            bytes = (*env)->GetDirectBufferAddress(env, data);
            if ((*env)->ExceptionCheck(env)) return 0;
        }
    }
    if (bytes == NULL) {
        jclass error = (*env)->FindClass(env, "java/lang/IllegalArgumentException");
        if (error != NULL) {
            (*env)->ThrowNew(env, error, "Invalid direct sample");
            (*env)->DeleteLocalRef(env, error);
        }
        return 0;
    }
    int64_t total = 0;
    for (int i = 0; i < rows; i++) {
        const int8_t *target = bytes + i * width;
        int32_t score;
        if (rust) score = trial_dot(bytes, target, width);
        else if (width == 384) score = dot_int8_fast(bytes, target, 384);
        else if (width == 512) score = dot_int8_fast(bytes, target, 512);
        else score = dot_int8_fast(bytes, target, 64);
        total += (int64_t)score * (i + 1);
    }
    return total;
}
