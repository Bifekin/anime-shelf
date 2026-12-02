#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <sys/syscall.h>
#include <unistd.h>

#if defined(__aarch64__)
#include <arm_neon.h>
#endif

#define RENAME_NOREPLACE_FLAG 1u

JNIEXPORT jint JNICALL
Java_com_animeshelf_app_LocalFileMove_renameNoReplace(JNIEnv *env, jclass type,
                                                      jbyteArray source, jbyteArray target) {
    (void) type;
    jbyte *from = (*env)->GetByteArrayElements(env, source, NULL);
    if (from == NULL) return ENOMEM;
    jbyte *to = (*env)->GetByteArrayElements(env, target, NULL);
    if (to == NULL) {
        (*env)->ReleaseByteArrayElements(env, source, from, JNI_ABORT);
        return ENOMEM;
    }
    int result = syscall(__NR_renameat2, AT_FDCWD, from, AT_FDCWD, to, RENAME_NOREPLACE_FLAG);
    int error = result == 0 ? 0 : errno;
    (*env)->ReleaseByteArrayElements(env, target, to, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, source, from, JNI_ABORT);
    return error;
}

JNIEXPORT jfloat JNICALL
Java_com_animeshelf_app_VectorSimd_cosineInt8(JNIEnv *env, jclass type,
                                              jbyteArray aArr, jint aOff,
                                              jbyteArray bArr, jint bOff,
                                              jint count) {
    (void) type;
    if (count <= 0 || aArr == NULL || bArr == NULL || aOff < 0 || bOff < 0) return 0.0f;
    jsize aLen = (*env)->GetArrayLength(env, aArr);
    jsize bLen = (*env)->GetArrayLength(env, bArr);
    if (aOff > aLen || bOff > bLen || count > aLen - aOff || count > bLen - bOff) return 0.0f;
    jbyte *aPtr = (*env)->GetPrimitiveArrayCritical(env, aArr, NULL);
    if (aPtr == NULL) return 0.0f;
    jbyte *bPtr = (*env)->GetPrimitiveArrayCritical(env, bArr, NULL);
    if (bPtr == NULL) {
        (*env)->ReleasePrimitiveArrayCritical(env, aArr, aPtr, JNI_ABORT);
        return 0.0f;
    }

    const int8_t *a = (const int8_t *)(aPtr + aOff);
    const int8_t *b = (const int8_t *)(bPtr + bOff);
    int64_t sum = 0;
    int64_t normA = 0;
    int64_t normB = 0;
    int i = 0;

#if defined(__aarch64__)
    while (i + 16 <= count) {
        int blockEnd = i + 4096;
        if (blockEnd > count) blockEnd = count;
        int32x4_t vSum = vdupq_n_s32(0);
        int32x4_t vNormA = vdupq_n_s32(0);
        int32x4_t vNormB = vdupq_n_s32(0);
        for (; i + 16 <= blockEnd; i += 16) {
            int8x16_t va = vld1q_s8(a + i);
            int8x16_t vb = vld1q_s8(b + i);
            int16x8_t vaLo = vmovl_s8(vget_low_s8(va));
            int16x8_t vaHi = vmovl_s8(vget_high_s8(va));
            int16x8_t vbLo = vmovl_s8(vget_low_s8(vb));
            int16x8_t vbHi = vmovl_s8(vget_high_s8(vb));

            int16x8_t prodLo = vmulq_s16(vaLo, vbLo);
            int16x8_t prodHi = vmulq_s16(vaHi, vbHi);
            vSum = vpadalq_s16(vSum, prodLo);
            vSum = vpadalq_s16(vSum, prodHi);

            int16x8_t aaLo = vmulq_s16(vaLo, vaLo);
            int16x8_t aaHi = vmulq_s16(vaHi, vaHi);
            vNormA = vpadalq_s16(vNormA, aaLo);
            vNormA = vpadalq_s16(vNormA, aaHi);

            int16x8_t bbLo = vmulq_s16(vbLo, vbLo);
            int16x8_t bbHi = vmulq_s16(vbHi, vbHi);
            vNormB = vpadalq_s16(vNormB, bbLo);
            vNormB = vpadalq_s16(vNormB, bbHi);
        }
        sum += (int64_t) vaddvq_s32(vSum);
        normA += (int64_t) vaddvq_s32(vNormA);
        normB += (int64_t) vaddvq_s32(vNormB);
    }
#endif

    for (; i < count; i++) {
        int32_t x = a[i];
        int32_t y = b[i];
        sum += (int64_t) x * y;
        normA += (int64_t) x * x;
        normB += (int64_t) y * y;
    }

    (*env)->ReleasePrimitiveArrayCritical(env, bArr, bPtr, JNI_ABORT);
    (*env)->ReleasePrimitiveArrayCritical(env, aArr, aPtr, JNI_ABORT);

    if (normA == 0 || normB == 0) return 0.0f;
    return (jfloat) ((double) sum / sqrt((double) normA * (double) normB));
}
