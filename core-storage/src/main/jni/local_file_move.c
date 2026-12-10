#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <limits.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <unistd.h>

#if defined(__aarch64__) || defined(__ARM_NEON)
#include <arm_neon.h>
#endif

#define RENAME_NOREPLACE_FLAG 1u

#define ASV3_MAGIC 0x41535633u
#define ASV3_HEADER_BYTES 24u
#define ASV3_DINO_BYTES 384
#define ASV3_SSCD_BYTES 512
#define ASV3_RECORD_PREFIX_BYTES 932u
#define ASV3_MIN_SUMMARY_BYTES 144u
#define MAX_SSCD_REGIONS 8
#define CAP_EXACT 60
#define CAP_PIXEL 60
#define CAP_SEMANTIC 60
#define CAP_LOCAL 18
#define CAP_COPIES 14
#define CAP_HASH 12
#define MAX_BATCH_OUT (CAP_EXACT + CAP_PIXEL + CAP_SEMANTIC + CAP_LOCAL + CAP_COPIES + CAP_HASH)

static inline uint32_t read_le32(const uint8_t *p) {
    uint32_t v;
    memcpy(&v, p, sizeof(v));
    return v;
}

static inline uint64_t read_le64(const uint8_t *p) {
    uint64_t v;
    memcpy(&v, p, sizeof(v));
    return v;
}

static inline float read_le_f32(const uint8_t *p) {
    float v;
    memcpy(&v, p, sizeof(v));
    return v;
}

static inline uint16_t read_be16(const uint8_t *p) {
    return (uint16_t)(((uint16_t)p[0] << 8) | (uint16_t)p[1]);
}

static inline uint64_t read_be64(const uint8_t *p) {
    return ((uint64_t)p[0] << 56) |
           ((uint64_t)p[1] << 48) |
           ((uint64_t)p[2] << 40) |
           ((uint64_t)p[3] << 32) |
           ((uint64_t)p[4] << 24) |
           ((uint64_t)p[5] << 16) |
           ((uint64_t)p[6] << 8)  |
           ((uint64_t)p[7]);
}

static inline int32_t dot_int8_fast(const int8_t *a, const int8_t *b, int count) {
    int32_t sum = 0;
    int i = 0;
#if defined(__aarch64__) && defined(__ARM_FEATURE_DOTPROD)
    int32x4_t vSum = vdupq_n_s32(0);
    for (; i + 16 <= count; i += 16) {
        int8x16_t va = vld1q_s8(a + i);
        int8x16_t vb = vld1q_s8(b + i);
        vSum = vdotq_s32(vSum, va, vb);
    }
    sum += vaddvq_s32(vSum);
#elif defined(__aarch64__)
    int32x4_t vSum = vdupq_n_s32(0);
    for (; i + 16 <= count; i += 16) {
        int8x16_t va = vld1q_s8(a + i);
        int8x16_t vb = vld1q_s8(b + i);
        int16x8_t prodLo = vmull_s8(vget_low_s8(va), vget_low_s8(vb));
        int16x8_t prodHi = vmull_high_s8(va, vb);
        vSum = vpadalq_s16(vSum, prodLo);
        vSum = vpadalq_s16(vSum, prodHi);
    }
    sum += vaddvq_s32(vSum);
#elif defined(__ARM_NEON)
    int32x4_t vSum = vdupq_n_s32(0);
    for (; i + 16 <= count; i += 16) {
        int8x16_t va = vld1q_s8(a + i);
        int8x16_t vb = vld1q_s8(b + i);
        int16x8_t prodLo = vmull_s8(vget_low_s8(va), vget_low_s8(vb));
        int16x8_t prodHi = vmull_s8(vget_high_s8(va), vget_high_s8(vb));
        vSum = vpadalq_s16(vSum, prodLo);
        vSum = vpadalq_s16(vSum, prodHi);
    }
    sum += vgetq_lane_s32(vSum, 0) + vgetq_lane_s32(vSum, 1) +
           vgetq_lane_s32(vSum, 2) + vgetq_lane_s32(vSum, 3);
#endif
    for (; i < count; i++) {
        sum += (int32_t)a[i] * (int32_t)b[i];
    }
    return sum;
}

typedef struct {
    int64_t id;
    float visual;
    float copy;
    float rank;
    float colors;
    float corners;
    int32_t meta;
    float keyScore;
} BatchCand;

/* Min-heap ordered by worst element on top: smallest keyScore, then largest id. */
static inline int heap_worse(const BatchCand *a, const BatchCand *b) {
    if (a->keyScore != b->keyScore) return a->keyScore < b->keyScore;
    return a->id > b->id;
}

static void heap_push(BatchCand *heap, int *size, int cap, const BatchCand *cand) {
    if (isnan(cand->keyScore)) return;
    int n = *size;
    if (n < cap) {
        int idx = n;
        heap[idx] = *cand;
        *size = n + 1;
        while (idx > 0) {
            int parent = (idx - 1) >> 1;
            if (heap_worse(&heap[idx], &heap[parent])) {
                BatchCand tmp = heap[parent];
                heap[parent] = heap[idx];
                heap[idx] = tmp;
                idx = parent;
            } else {
                break;
            }
        }
        return;
    }
    /* Replace root only if cand is strictly better than worst (heap[0]). */
    if (heap[0].keyScore > cand->keyScore ||
        (heap[0].keyScore == cand->keyScore && heap[0].id < cand->id)) {
        return;
    }
    heap[0] = *cand;
    int idx = 0;
    for (;;) {
        int left = (idx << 1) + 1;
        if (left >= cap) break;
        int right = left + 1;
        int worstChild = (right < cap && heap_worse(&heap[right], &heap[left])) ? right : left;
        if (heap_worse(&heap[worstChild], &heap[idx])) {
            BatchCand tmp = heap[idx];
            heap[idx] = heap[worstChild];
            heap[worstChild] = tmp;
            idx = worstChild;
        } else {
            break;
        }
    }
}

static int skip_contains(const int64_t *sortedIds, int count, int64_t target) {
    int lo = 0, hi = count - 1;
    while (lo <= hi) {
        int mid = (lo + hi) >> 1;
        int64_t v = sortedIds[mid];
        if (v == target) return 1;
        if (v < target) lo = mid + 1;
        else hi = mid - 1;
    }
    return 0;
}

static void append_unique(BatchCand *out, int *outCount, int maxOut, const BatchCand *src, int srcCount) {
    for (int i = 0; i < srcCount && *outCount < maxOut; i++) {
        int64_t id = src[i].id;
        int dup = 0;
        for (int j = 0; j < *outCount; j++) {
            if (out[j].id == id) {
                dup = 1;
                break;
            }
        }
        if (!dup) {
            out[(*outCount)++] = src[i];
        }
    }
}

static int read_rename_path(JNIEnv *env, jbyteArray input, char *path) {
    if (input == NULL) return EBADMSG;
    jsize size = (*env)->GetArrayLength(env, input);
    if (size < 2 || size > PATH_MAX) return ENAMETOOLONG;
    (*env)->GetByteArrayRegion(env, input, 0, size, (jbyte *) path);
    if ((*env)->ExceptionCheck(env)) return ENOMEM;
    if (path[0] != '/' || path[size - 1] != '\0' || memchr(path, '\0', (size_t) size - 1) != NULL)
        return EBADMSG;
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_animeshelf_app_LocalFileMove_renameNoReplace(JNIEnv *env, jclass type,
                                                      jbyteArray source, jbyteArray target) {
    (void) type;
    char from[PATH_MAX], to[PATH_MAX];
    int error = read_rename_path(env, source, from);
    if (error != 0) return error;
    error = read_rename_path(env, target, to);
    if (error != 0) return error;
    return syscall(__NR_renameat2, AT_FDCWD, from, AT_FDCWD, to, RENAME_NOREPLACE_FLAG) == 0 ? 0 : errno;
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

JNIEXPORT jint JNICALL
Java_com_animeshelf_app_VectorSimd_dotInt8Native(JNIEnv *env, jclass type,
                                                 jbyteArray aArr, jint aOff,
                                                 jbyteArray bArr, jint bOff,
                                                 jint count) {
    (void) type;
    if (count <= 0 || aArr == NULL || bArr == NULL || aOff < 0 || bOff < 0) return 0;
    jsize aLen = (*env)->GetArrayLength(env, aArr);
    jsize bLen = (*env)->GetArrayLength(env, bArr);
    if (aOff > aLen || bOff > bLen || count > aLen - aOff || count > bLen - bOff) return 0;
    jbyte *aPtr = (*env)->GetPrimitiveArrayCritical(env, aArr, NULL);
    if (aPtr == NULL) return 0;
    jbyte *bPtr = (*env)->GetPrimitiveArrayCritical(env, bArr, NULL);
    if (bPtr == NULL) {
        (*env)->ReleasePrimitiveArrayCritical(env, aArr, aPtr, JNI_ABORT);
        return 0;
    }
    int32_t sum = dot_int8_fast((const int8_t *)(aPtr + aOff), (const int8_t *)(bPtr + bOff), (int)count);
    (*env)->ReleasePrimitiveArrayCritical(env, bArr, bPtr, JNI_ABORT);
    (*env)->ReleasePrimitiveArrayCritical(env, aArr, aPtr, JNI_ABORT);
    return (jint)sum;
}

JNIEXPORT jint JNICALL
Java_com_animeshelf_app_VectorSimd_scanAsv2BatchNative(
        JNIEnv *env, jclass type,
        jobject mappedBuf, jint fromIdx, jint toIdx, jintArray candIdxArr,
        jlong sourceId, jlongArray skipIdsArr,
        jlong queryDigestHi, jlong queryDigestLo,
        jbyteArray qDinoArr, jfloat qDinoInvNorm,
        jbyteArray qSscdArr, jfloatArray qSscdInvNormsArr,
        jbyteArray qPixelsArr, jlongArray qHashesArr,
        jbyteArray qPaletteArr, jbyteArray qBandsFlatArr, jint qPointCount,
        jlongArray outIdsArr, jfloatArray outVisualArr, jfloatArray outCopyArr,
        jfloatArray outRankArr, jfloatArray outColorsArr, jfloatArray outCornersArr,
        jintArray outMetaArr) {
    (void) type;
    if (mappedBuf == NULL || fromIdx >= toIdx) return 0;
    const uint8_t *base = (const uint8_t *)(*env)->GetDirectBufferAddress(env, mappedBuf);
    jlong capLong = (*env)->GetDirectBufferCapacity(env, mappedBuf);
    if (base == NULL || capLong < (jlong)ASV3_HEADER_BYTES) return -1;
    uint64_t cap = (uint64_t)capLong;

    if (read_le32(base) != ASV3_MAGIC) return -1;
    uint32_t totalCount = read_le32(base + 4);
    uint64_t tableOffset = read_le64(base + 16);
    if (tableOffset < ASV3_HEADER_BYTES || tableOffset > cap ||
        (uint64_t)totalCount * 8u > cap - tableOffset) {
        return -1;
    }

    int8_t qDino[ASV3_DINO_BYTES];
    int hasDino = 0;
    if (qDinoArr != NULL && qDinoInvNorm != 0.0f &&
        (*env)->GetArrayLength(env, qDinoArr) >= ASV3_DINO_BYTES) {
        (*env)->GetByteArrayRegion(env, qDinoArr, 0, ASV3_DINO_BYTES, (jbyte *)qDino);
        hasDino = 1;
    }

    int8_t qSscd[MAX_SSCD_REGIONS * ASV3_SSCD_BYTES];
    float qSscdInv[MAX_SSCD_REGIONS];
    int sscdRegions = 0;
    if (qSscdArr != NULL && qSscdInvNormsArr != NULL) {
        jsize sscdLen = (*env)->GetArrayLength(env, qSscdArr);
        jsize invLen = (*env)->GetArrayLength(env, qSscdInvNormsArr);
        int maxR = sscdLen / ASV3_SSCD_BYTES;
        if (invLen < maxR) maxR = invLen;
        if (maxR > MAX_SSCD_REGIONS) maxR = MAX_SSCD_REGIONS;
        if (maxR > 0) {
            (*env)->GetByteArrayRegion(env, qSscdArr, 0, maxR * ASV3_SSCD_BYTES, (jbyte *)qSscd);
            (*env)->GetFloatArrayRegion(env, qSscdInvNormsArr, 0, maxR, qSscdInv);
            sscdRegions = maxR;
        }
    }

    uint8_t qPixels[32];
    int64_t qHashes[6];
    int8_t qPalette[64];
    if (qPixelsArr == NULL || qHashesArr == NULL || qPaletteArr == NULL || qBandsFlatArr == NULL) {
        return -1;
    }
    if ((*env)->GetArrayLength(env, qPixelsArr) < 32 ||
        (*env)->GetArrayLength(env, qHashesArr) < 6 ||
        (*env)->GetArrayLength(env, qPaletteArr) < 64 ||
        (*env)->GetArrayLength(env, qBandsFlatArr) < 4 * 65536) {
        return -1;
    }
    (*env)->GetByteArrayRegion(env, qPixelsArr, 0, 32, (jbyte *)qPixels);
    (*env)->GetLongArrayRegion(env, qHashesArr, 0, 6, (jlong *)qHashes);
    (*env)->GetByteArrayRegion(env, qPaletteArr, 0, 64, (jbyte *)qPalette);

    jbyte *bandsPtr = (*env)->GetByteArrayElements(env, qBandsFlatArr, NULL);
    if (bandsPtr == NULL) return -1;
    const int8_t *qBands = (const int8_t *)bandsPtr;

    jint *candPtr = NULL;
    jsize candLen = 0;
    if (candIdxArr != NULL) {
        candLen = (*env)->GetArrayLength(env, candIdxArr);
        candPtr = (*env)->GetIntArrayElements(env, candIdxArr, NULL);
        if (candPtr == NULL) {
            (*env)->ReleaseByteArrayElements(env, qBandsFlatArr, bandsPtr, JNI_ABORT);
            return -1;
        }
    }

    jlong *skipPtr = NULL;
    int skipCount = 0;
    if (skipIdsArr != NULL) {
        jsize sl = (*env)->GetArrayLength(env, skipIdsArr);
        if (sl > 0) {
            skipPtr = (*env)->GetLongArrayElements(env, skipIdsArr, NULL);
            if (skipPtr != NULL) skipCount = (int)sl;
        }
    }

    BatchCand exactBuf[CAP_EXACT];
    BatchCand pixelBuf[CAP_PIXEL];
    BatchCand semHeap[CAP_SEMANTIC];
    BatchCand locHeap[CAP_LOCAL];
    BatchCand copHeap[CAP_COPIES];
    BatchCand hshHeap[CAP_HASH];
    int exactN = 0, pixelN = 0, semN = 0, locN = 0, copN = 0, hshN = 0;

    int start = fromIdx < 0 ? 0 : fromIdx;
    int end = toIdx;
    if (candPtr != NULL) {
        if (end > candLen) end = candLen;
    } else {
        if ((uint32_t)end > totalCount) end = (int)totalCount;
    }

    const uint8_t *tablePtr = base + tableOffset;
    for (int i = start; i < end; i++) {
        uint32_t idx = candPtr != NULL ? (uint32_t)candPtr[i] : (uint32_t)i;
        if (idx >= totalCount) continue;
        uint64_t recOff = read_le64(tablePtr + (uint64_t)idx * 8u);
        if (recOff < ASV3_HEADER_BYTES || recOff + ASV3_RECORD_PREFIX_BYTES > tableOffset) continue;
        const uint8_t *rec = base + recOff;
        int64_t id = (int64_t)read_le64(rec);
        if (id == sourceId) continue;
        if (skipCount > 0 && skip_contains((const int64_t *)skipPtr, skipCount, id)) continue;

        int64_t dHi = (int64_t)read_le64(rec + 8);
        int64_t dLo = (int64_t)read_le64(rec + 16);
        if (queryDigestHi != 0 && dHi == queryDigestHi && dLo == queryDigestLo) {
            if (exactN < CAP_EXACT) {
                BatchCand c;
                c.id = id;
                c.visual = 1.0f;
                c.copy = 1.0f;
                c.rank = 5.0f;
                c.colors = 0.0f;
                c.corners = 0.0f;
                c.meta = (int32_t)(1u << 31);
                c.keyScore = 5.0f;
                exactBuf[exactN++] = c;
            }
            continue;
        }

        uint32_t summaryLen = read_le32(rec + 24);
        if (summaryLen < ASV3_MIN_SUMMARY_BYTES ||
            ((summaryLen - ASV3_MIN_SUMMARY_BYTES) & 7u) != 0u ||
            recOff + ASV3_RECORD_PREFIX_BYTES + (uint64_t)summaryLen > tableOffset) {
            continue;
        }

        float tDinoInv = read_le_f32(rec + 28);
        float tSscdInv = read_le_f32(rec + 32);
        const int8_t *tDino = (const int8_t *)(rec + 36);
        const int8_t *tSscd = (const int8_t *)(rec + 36 + ASV3_DINO_BYTES);
        const uint8_t *summary = rec + ASV3_RECORD_PREFIX_BYTES;

        float visual = 0.0f;
        if (hasDino && tDinoInv != 0.0f) {
            int32_t d = dot_int8_fast(qDino, tDino, ASV3_DINO_BYTES);
            visual = (float)((double)d * (double)qDinoInvNorm * (double)tDinoInv);
        }

        float copy = 0.0f;
        if (sscdRegions > 0 && tSscdInv != 0.0f) {
            for (int r = 0; r < sscdRegions; r++) {
                float qInv = qSscdInv[r];
                if (qInv == 0.0f) continue;
                int32_t d = dot_int8_fast(qSscd + r * ASV3_SSCD_BYTES, tSscd, ASV3_SSCD_BYTES);
                float s = (float)((double)d * (double)qInv * (double)tSscdInv);
                if (s > copy) copy = s;
            }
        }

        /* VisualFingerprint.Lookup.compare inlined */
        int pixExact = (memcmp(qPixels, summary, 32) == 0);
        int wholeDist = 64, regionDist = 64;
        const uint8_t *hPtr = summary + 32;
        for (int hi = 0; hi < 6; hi++) {
            uint64_t other = read_be64(hPtr + hi * 8);
            if (other == 0u) continue;
            for (int hj = 0; hj < 6; hj++) {
                uint64_t qh = (uint64_t)qHashes[hj];
                if (qh == 0u) continue;
                int dist = __builtin_popcountll(qh ^ other);
                if (hi == 0 && hj == 0) wholeDist = dist;
                else if (dist < regionDist) regionDist = dist;
            }
        }

        int32_t palDot = dot_int8_fast(qPalette, (const int8_t *)(summary + 80), 64);
        float colors = (float)palDot / (127.0f * 127.0f);

        uint32_t samples = (summaryLen - ASV3_MIN_SUMMARY_BYTES) >> 3;
        float votes = 0.0f;
        const uint8_t *bPtr = summary + ASV3_MIN_SUMMARY_BYTES;
        for (uint32_t s = 0; s < samples; s++) {
            int hits = 0;
            for (uint32_t band = 0; band < 4u; band++) {
                uint16_t key = read_be16(bPtr);
                bPtr += 2;
                int8_t cnt = qBands[(band << 16) | (uint32_t)key];
                if (cnt == 1 || cnt == 2) hits++;
            }
            if (hits > 0) votes += (hits == 1) ? 1.0f : 2.5f * (float)hits;
        }
        int denom = qPointCount < (int)samples ? qPointCount : (int)samples;
        if (denom < 20) denom = 20;
        float corners = votes / (float)denom;

        float shapeA = 1.0f - (float)wholeDist / 32.0f;
        float shapeB = 0.85f - (float)regionDist / 32.0f;
        float shape = shapeA > shapeB ? shapeA : shapeB;
        float vPos = visual > 0.0f ? visual : 0.0f;
        float cPos = copy > 0.0f ? copy : 0.0f;
        float sPos = shape > 0.0f ? shape : 0.0f;
        float corCap = corners < 0.9f ? corners : 0.9f;
        float rank = vPos * 0.65f + cPos * 0.32f + sPos * 0.18f
                     + corCap * 0.24f + colors * 0.05f + (pixExact ? 0.3f : 0.0f);

        BatchCand cand;
        cand.id = id;
        cand.visual = visual;
        cand.copy = copy;
        cand.rank = rank;
        cand.colors = colors;
        cand.corners = corners;
        cand.meta = (pixExact ? (1 << 30) : 0) | ((regionDist & 0xff) << 8) | (wholeDist & 0xff);

        if (pixExact && pixelN < CAP_PIXEL) {
            cand.keyScore = rank;
            pixelBuf[pixelN++] = cand;
        }
        cand.keyScore = visual;
        heap_push(semHeap, &semN, CAP_SEMANTIC, &cand);
        cand.keyScore = corners;
        heap_push(locHeap, &locN, CAP_LOCAL, &cand);
        cand.keyScore = copy;
        heap_push(copHeap, &copN, CAP_COPIES, &cand);
        cand.keyScore = shape;
        heap_push(hshHeap, &hshN, CAP_HASH, &cand);
    }

    if (skipPtr != NULL) (*env)->ReleaseLongArrayElements(env, skipIdsArr, skipPtr, JNI_ABORT);
    if (candPtr != NULL) (*env)->ReleaseIntArrayElements(env, candIdxArr, candPtr, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, qBandsFlatArr, bandsPtr, JNI_ABORT);

    BatchCand merged[MAX_BATCH_OUT];
    int mergedN = 0;
    append_unique(merged, &mergedN, MAX_BATCH_OUT, exactBuf, exactN);
    append_unique(merged, &mergedN, MAX_BATCH_OUT, pixelBuf, pixelN);
    append_unique(merged, &mergedN, MAX_BATCH_OUT, locHeap, locN);
    append_unique(merged, &mergedN, MAX_BATCH_OUT, copHeap, copN);
    append_unique(merged, &mergedN, MAX_BATCH_OUT, hshHeap, hshN);
    append_unique(merged, &mergedN, MAX_BATCH_OUT, semHeap, semN);

    if (outIdsArr == NULL || outVisualArr == NULL || outCopyArr == NULL ||
        outRankArr == NULL || outColorsArr == NULL || outCornersArr == NULL ||
        outMetaArr == NULL) {
        return -1;
    }
    jsize outCap = (*env)->GetArrayLength(env, outIdsArr);
    jsize lenVis = (*env)->GetArrayLength(env, outVisualArr);
    jsize lenCop = (*env)->GetArrayLength(env, outCopyArr);
    jsize lenRnk = (*env)->GetArrayLength(env, outRankArr);
    jsize lenCol = (*env)->GetArrayLength(env, outColorsArr);
    jsize lenCor = (*env)->GetArrayLength(env, outCornersArr);
    jsize lenMet = (*env)->GetArrayLength(env, outMetaArr);
    if (lenVis < outCap) outCap = lenVis;
    if (lenCop < outCap) outCap = lenCop;
    if (lenRnk < outCap) outCap = lenRnk;
    if (lenCol < outCap) outCap = lenCol;
    if (lenCor < outCap) outCap = lenCor;
    if (lenMet < outCap) outCap = lenMet;
    if (outCap < 0) outCap = 0;
    if (mergedN > outCap) mergedN = (int)outCap;

    if (mergedN > 0) {
        jlong ids[MAX_BATCH_OUT];
        jfloat vis[MAX_BATCH_OUT];
        jfloat cop[MAX_BATCH_OUT];
        jfloat rnk[MAX_BATCH_OUT];
        jfloat col[MAX_BATCH_OUT];
        jfloat cor[MAX_BATCH_OUT];
        jint met[MAX_BATCH_OUT];
        for (int i = 0; i < mergedN; i++) {
            ids[i] = (jlong)merged[i].id;
            vis[i] = (jfloat)merged[i].visual;
            cop[i] = (jfloat)merged[i].copy;
            rnk[i] = (jfloat)merged[i].rank;
            col[i] = (jfloat)merged[i].colors;
            cor[i] = (jfloat)merged[i].corners;
            met[i] = (jint)merged[i].meta;
        }
        (*env)->SetLongArrayRegion(env, outIdsArr, 0, mergedN, ids);
        (*env)->SetFloatArrayRegion(env, outVisualArr, 0, mergedN, vis);
        (*env)->SetFloatArrayRegion(env, outCopyArr, 0, mergedN, cop);
        (*env)->SetFloatArrayRegion(env, outRankArr, 0, mergedN, rnk);
        (*env)->SetFloatArrayRegion(env, outColorsArr, 0, mergedN, col);
        (*env)->SetFloatArrayRegion(env, outCornersArr, 0, mergedN, cor);
        (*env)->SetIntArrayRegion(env, outMetaArr, 0, mergedN, met);
    }
    return (jint)mergedN;
}
