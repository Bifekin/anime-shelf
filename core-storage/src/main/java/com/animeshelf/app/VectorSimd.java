package com.animeshelf.app;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Native ARM64/ARMv7 NEON SIMD accelerated int8 cosine similarity and batch ASV3 mmap scanner
 * with bit-equivalent pure-Java fallback for JVM/Robolectric unit tests and non-NEON targets.
 */
public final class VectorSimd {
    public static final int DINO_DIMS = 384;
    public static final int SSCD_DIMS = 512;
    public static final int ASV3_MAGIC = 0x41535633; // "ASV3"
    public static final int ASV3_HEADER_BYTES = 24;
    public static final int ASV3_DINO_BYTES = DINO_DIMS; // 384
    public static final int ASV3_SSCD_BYTES = SSCD_DIMS; // 512
    public static final int ASV3_RECORD_PREFIX_BYTES = 8 + 8 + 8 + 4 + 4 + 4 + ASV3_DINO_BYTES + ASV3_SSCD_BYTES; // 932
    public static final int ASV3_MIN_SUMMARY_BYTES = 144;
    public static final int ASV3_MAX_SUMMARY_BYTES = ASV3_MIN_SUMMARY_BYTES + 144 * 8;
    private static final int MAX_NATIVE_REGIONS = 8;
    private static final int NATIVE_PAIR_BYTES = 4096;

    /** A partial cache scan must never replace the complete candidate set. */
    public static final class InvalidCache extends IllegalArgumentException {
        private InvalidCache() { super("Inconsistent ASV3 record"); }
    }

    public static boolean validSummarySize(int size) {
        return size >= ASV3_MIN_SUMMARY_BYTES && size <= ASV3_MAX_SUMMARY_BYTES
                && ((size - ASV3_MIN_SUMMARY_BYTES) & 7) == 0;
    }

    public static boolean validTable(long table, int count, int limit) {
        return table >= ASV3_HEADER_BYTES && table <= limit && count >= 0
                && (long)count * Long.BYTES == limit - table
                && (long)count * (ASV3_RECORD_PREFIX_BYTES + ASV3_MIN_SUMMARY_BYTES) <= table - ASV3_HEADER_BYTES;
    }

    /** ASV3 packs consecutive records, followed by one absolute 64-bit offset per record. */
    public static int checkedRecord(ByteBuffer slice, long table, int index) {
        if (table < ASV3_HEADER_BYTES || table > slice.limit() || (slice.limit() - table) % Long.BYTES != 0 || index < 0
                || index >= (slice.limit() - table) / Long.BYTES) throw new InvalidCache();
        int slot = (int)(table + (long)index * Long.BYTES);
        long at = slice.getLong(slot);
        if (at < ASV3_HEADER_BYTES || at > table - ASV3_RECORD_PREFIX_BYTES
                || (index == 0 && at != ASV3_HEADER_BYTES)) throw new InvalidCache();
        int length = slice.getInt((int)at + 24);
        long next = slot == slice.limit() - Long.BYTES ? table : slice.getLong(slot + Long.BYTES);
        if (!validSummarySize(length) || next > table || next != at + ASV3_RECORD_PREFIX_BYTES + length)
            throw new InvalidCache();
        return (int)at;
    }

    private static void requirePair(byte[] a, int ao, byte[] b, int bo, int n) {
        if (a == null || b == null || n < 0 || ao < 0 || bo < 0 || n > a.length - ao || n > b.length - bo)
            throw new IllegalArgumentException("Vector slice outside array");
    }

    private static int checkedOutput(byte[] pixels, long[] hashes, byte[] palette, byte[] bands,
                                     long[] ids, float[] visual, float[] copies, float[] ranks,
                                     float[] colors, float[] corners, int[] meta) {
        if (pixels == null || pixels.length < 32 || hashes == null || hashes.length < 6
                || palette == null || palette.length < 64 || bands == null || bands.length < (4 << 16)
                || ids == null || visual == null || copies == null || ranks == null
                || colors == null || corners == null || meta == null)
            throw new IllegalArgumentException("Incomplete ASV3 buffers");
        int n = Math.min(MAX_BATCH_RESULTS, Math.min(ids.length, meta.length));
        n = Math.min(n, Math.min(visual.length, copies.length));
        n = Math.min(n, Math.min(colors.length, corners.length));
        return Math.min(n, ranks.length);
    }
    public static final int MAX_BATCH_RESULTS = 60 + 60 + 60 + 18 + 14 + 12; // 224
    public static final int META_EXACT_DIGEST = 1 << 31;
    public static final int META_PIXEL_IDENTICAL = 1 << 30;

    private static final boolean NATIVE_READY;

    static {
        boolean loaded = false;
        try {
            System.loadLibrary("animeshelf_fileops");
            loaded = true;
        } catch (UnsatisfiedLinkError ignored) {
        }
        NATIVE_READY = loaded;
    }

    private VectorSimd() {}

    public static boolean isNativeReady() {
        return NATIVE_READY;
    }

    public static float inverseL2Norm(byte[] vec, int offset, int count) {
        if (vec == null || offset < 0 || count <= 0 || count > vec.length - offset) return 0f;
        long normSq = 0L;
        for (int i = 0; i < count; i++) {
            long x = vec[offset + i];
            normSq += x * x;
        }
        return normSq == 0L ? 0f : (float) (1.0 / Math.sqrt((double) normSq));
    }

    public static int dotInt8(byte[] a, int aOffset, byte[] b, int bOffset, int count) {
        requirePair(a,aOffset,b,bOffset,count);
        if (NATIVE_READY && count >= 64 && count <= NATIVE_PAIR_BYTES) {
            return dotInt8Native(a, aOffset, b, bOffset, count);
        }
        return dotInt8Java(a, aOffset, b, bOffset, count);
    }

    public static int dotInt8Java(byte[] a, int aOffset, byte[] b, int bOffset, int count) {
        requirePair(a,aOffset,b,bOffset,count);
        int sum = 0;
        for (int i = 0; i < count; i++) {
            sum += a[aOffset + i] * b[bOffset + i];
        }
        return sum;
    }

    public static float cosine(byte[] a, int aOffset, byte[] b, int bOffset, int count) {
        requirePair(a,aOffset,b,bOffset,count);
        if (NATIVE_READY && count >= 64 && count <= NATIVE_PAIR_BYTES) {
            return cosineInt8(a, aOffset, b, bOffset, count);
        }
        return cosineJava(a, aOffset, b, bOffset, count);
    }

    static float cosineJava(byte[] a, int aOffset, byte[] b, int bOffset, int count) {
        requirePair(a,aOffset,b,bOffset,count);
        long sum = 0L, normA = 0L, normB = 0L;
        for (int i = 0; i < count; i++) {
            long x = a[aOffset + i];
            long y = b[bOffset + i];
            sum += x * y;
            normA += x * x;
            normB += y * y;
        }
        return normA == 0L || normB == 0L ? 0f : (float) ((double) sum / Math.sqrt((double) normA * (double) normB));
    }

    /**
     * Scans a slice of a memory-mapped ASV3 vector cache (either contiguous [fromIdx, toIdx) or
     * IVF-selected candidateIndices[fromIdx..toIdx)) directly via native NEON GetDirectBufferAddress,
     * falling back to an identical pure-Java implementation on JVM tests.
     */
    public static int scanAsv2Batch(
            ByteBuffer mapped, int fromIdx, int toIdx, int[] candidateIndices,
            long sourceId, long[] skipIds,
            long queryDigestHi, long queryDigestLo,
            byte[] qDino, float qDinoInvNorm,
            byte[] qSscd, float[] qSscdInvNorms,
            byte[] qPixels, long[] qHashes, byte[] qPalette, byte[] qBandsFlat, int qPointCount,
            long[] outIds, float[] outVisual, float[] outCopy, float[] outRank,
            float[] outColors, float[] outCorners, int[] outMeta) {
        if (mapped == null || fromIdx >= toIdx) return 0;
        int outLimit = checkedOutput(qPixels,qHashes,qPalette,qBandsFlat,outIds,outVisual,outCopy,outRank,
                outColors,outCorners,outMeta);
        if (outLimit == 0) return 0;
        int regions = qSscd == null || qSscdInvNorms == null ? 0
                : Math.min(qSscd.length / ASV3_SSCD_BYTES,qSscdInvNorms.length);
        if (NATIVE_READY && mapped.isDirect() && mapped.limit() == mapped.capacity()
                && regions <= MAX_NATIVE_REGIONS) {
            int nativeCount = scanAsv2BatchNative(
                    mapped, fromIdx, toIdx, candidateIndices,
                    sourceId, skipIds, queryDigestHi, queryDigestLo,
                    qDino, qDinoInvNorm, qSscd, qSscdInvNorms,
                    qPixels, qHashes, qPalette, qBandsFlat, qPointCount,
                    outIds, outVisual, outCopy, outRank, outColors, outCorners, outMeta);
            if (nativeCount == -2) throw new InvalidCache();
            if (nativeCount >= 0) return nativeCount;
        }
        return scanAsv2BatchJava(
                mapped, fromIdx, toIdx, candidateIndices,
                sourceId, skipIds, queryDigestHi, queryDigestLo,
                qDino, qDinoInvNorm, qSscd, qSscdInvNorms,
                qPixels, qHashes, qPalette, qBandsFlat, qPointCount,
                outIds, outVisual, outCopy, outRank, outColors, outCorners, outMeta);
    }

    static int scanAsv2BatchJava(
            ByteBuffer mapped, int fromIdx, int toIdx, int[] candidateIndices,
            long sourceId, long[] skipIds,
            long queryDigestHi, long queryDigestLo,
            byte[] qDino, float qDinoInvNorm,
            byte[] qSscd, float[] qSscdInvNorms,
            byte[] qPixels, long[] qHashes, byte[] qPalette, byte[] qBandsFlat, int qPointCount,
            long[] outIds, float[] outVisual, float[] outCopy, float[] outRank,
            float[] outColors, float[] outCorners, int[] outMeta) {
        if (mapped == null || fromIdx >= toIdx) return 0;
        int outLimit = checkedOutput(qPixels,qHashes,qPalette,qBandsFlat,outIds,outVisual,outCopy,outRank,
                outColors,outCorners,outMeta);
        if (outLimit == 0) return 0;
        ByteBuffer slice = mapped.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int cap = slice.limit();
        if (cap < ASV3_HEADER_BYTES || slice.getInt(0) != ASV3_MAGIC) throw new InvalidCache();
        int totalCount = slice.getInt(4);
        long tableOffset = slice.getLong(16);
        if (!validTable(tableOffset,totalCount,cap)) throw new InvalidCache();

        boolean hasDino = qDino != null && qDino.length >= ASV3_DINO_BYTES && qDinoInvNorm != 0f;
        int sscdRegions = 0;
        if (qSscd != null && qSscdInvNorms != null) {
            sscdRegions = Math.min(qSscd.length / ASV3_SSCD_BYTES, qSscdInvNorms.length);
        }
        boolean hasSkip = skipIds != null && skipIds.length > 0;

        BatchSlot[] exactBuf = new BatchSlot[60];
        BatchSlot[] pixelBuf = new BatchSlot[60];
        BatchSlot[] semHeap = new BatchSlot[60];
        BatchSlot[] locHeap = new BatchSlot[18];
        BatchSlot[] copHeap = new BatchSlot[14];
        BatchSlot[] hshHeap = new BatchSlot[12];
        int exactN = 0, pixelN = 0, semN = 0, locN = 0, copN = 0, hshN = 0;

        // Both vectors and the variable-length fingerprint are contiguous in ASV3.
        // Keep one bulk read per candidate and share the small signed-byte dot loop.
        final int sscdStart = ASV3_DINO_BYTES;
        final int summaryStart = sscdStart + ASV3_SSCD_BYTES;
        byte[] payload = new byte[summaryStart + ASV3_MAX_SUMMARY_BYTES];

        int start = Math.max(0, fromIdx);
        int end = candidateIndices != null ? Math.min(toIdx, candidateIndices.length) : Math.min(toIdx, totalCount);

        for (int i = start; i < end; i++) {
            int idx = candidateIndices != null ? candidateIndices[i] : i;
            if (idx < 0 || idx >= totalCount) continue;
            int base = checkedRecord(slice,tableOffset,idx);
            long id = slice.getLong(base);
            if (id == sourceId) continue;
            if (hasSkip && Arrays.binarySearch(skipIds, id) >= 0) continue;

            long dHi = slice.getLong(base + 8);
            long dLo = slice.getLong(base + 16);
            if (queryDigestHi != 0L && dHi == queryDigestHi && dLo == queryDigestLo) {
                if (exactN < exactBuf.length) {
                    exactBuf[exactN++] = new BatchSlot(id, 1f, 1f, 5f, 0f, 0f, META_EXACT_DIGEST, 5f);
                }
                continue;
            }

            int summaryLen = slice.getInt(base + 24);

            float tDinoInv = slice.getFloat(base + 28);
            float tSscdInv = slice.getFloat(base + 32);
            slice.position(base + 36);
            slice.get(payload, 0, summaryStart + summaryLen);

            float visual = 0f;
            if (hasDino && tDinoInv != 0f) {
                int dot = dotInt8Java(qDino, 0, payload, 0, ASV3_DINO_BYTES);
                visual = (float) ((double) dot * (double) qDinoInvNorm * (double) tDinoInv);
            }

            float copy = 0f;
            if (sscdRegions > 0 && tSscdInv != 0f) {
                for (int r = 0; r < sscdRegions; r++) {
                    float qInv = qSscdInvNorms[r];
                    if (qInv == 0f) continue;
                    int off = r * ASV3_SSCD_BYTES;
                    int dot = dotInt8Java(qSscd, off, payload, sscdStart, ASV3_SSCD_BYTES);
                    float s = (float) ((double) dot * (double) qInv * (double) tSscdInv);
                    if (s > copy) copy = s;
                }
            }

            boolean pixExact = true;
            for (int k = 0; k < 32; k++) {
                if (qPixels[k] != payload[summaryStart + k]) {
                    pixExact = false;
                    break;
                }
            }
            int wholeDist = 64, regionDist = 64;
            for (int hi = 0; hi < 6; hi++) {
                long other = readBeLong(payload, summaryStart + 32 + hi * 8);
                if (other == 0L) continue;
                for (int hj = 0; hj < 6; hj++) {
                    long qh = qHashes[hj];
                    if (qh == 0L) continue;
                    int dist = Long.bitCount(qh ^ other);
                    if (hi == 0 && hj == 0) wholeDist = dist;
                    else if (dist < regionDist) regionDist = dist;
                }
            }
            int palDot = dotInt8Java(qPalette, 0, payload, summaryStart + 80, 64);
            float colors = palDot / (127f * 127f);

            int samples = (summaryLen - ASV3_MIN_SUMMARY_BYTES) >>> 3;
            float votes = 0f;
            int pos = summaryStart + ASV3_MIN_SUMMARY_BYTES;
            for (int s = 0; s < samples; s++) {
                int hits = 0;
                for (int band = 0; band < 4; band++) {
                    int key = ((payload[pos] & 0xff) << 8) | (payload[pos + 1] & 0xff);
                    pos += 2;
                    byte cnt = qBandsFlat[(band << 16) | key];
                    if (cnt == 1 || cnt == 2) hits++;
                }
                if (hits > 0) votes += hits == 1 ? 1f : 2.5f * hits;
            }
            float corners = votes / Math.max(20, Math.min(qPointCount, samples));
            float shape = Math.max(1f - wholeDist / 32f, 0.85f - regionDist / 32f);
            float rank = Math.max(0f, visual) * 0.65f + Math.max(0f, copy) * 0.32f + Math.max(0f, shape) * 0.18f
                    + Math.min(0.9f, corners) * 0.24f + colors * 0.05f + (pixExact ? 0.3f : 0f);
            int meta = (pixExact ? META_PIXEL_IDENTICAL : 0) | ((regionDist & 0xff) << 8) | (wholeDist & 0xff);

            if (pixExact && pixelN < pixelBuf.length) {
                pixelBuf[pixelN++] = new BatchSlot(id, visual, copy, rank, colors, corners, meta, rank);
            }
            semN = heapPush(semHeap, semN, id, visual, copy, rank, colors, corners, meta, visual);
            locN = heapPush(locHeap, locN, id, visual, copy, rank, colors, corners, meta, corners);
            copN = heapPush(copHeap, copN, id, visual, copy, rank, colors, corners, meta, copy);
            hshN = heapPush(hshHeap, hshN, id, visual, copy, rank, colors, corners, meta, shape);
        }

        BatchSlot[] merged = new BatchSlot[outLimit];
        int mergedN = 0;
        mergedN = appendUnique(merged, mergedN, exactBuf, exactN);
        mergedN = appendUnique(merged, mergedN, pixelBuf, pixelN);
        mergedN = appendUnique(merged, mergedN, locHeap, locN);
        mergedN = appendUnique(merged, mergedN, copHeap, copN);
        mergedN = appendUnique(merged, mergedN, hshHeap, hshN);
        mergedN = appendUnique(merged, mergedN, semHeap, semN);

        for (int i = 0; i < mergedN; i++) {
            BatchSlot s = merged[i];
            outIds[i] = s.id;
            outVisual[i] = s.visual;
            outCopy[i] = s.copy;
            outRank[i] = s.rank;
            outColors[i] = s.colors;
            outCorners[i] = s.corners;
            outMeta[i] = s.meta;
        }
        return mergedN;
    }

    private static final class BatchSlot {
        final long id;
        final float visual, copy, rank, colors, corners, keyScore;
        final int meta;

        BatchSlot(long id, float visual, float copy, float rank, float colors, float corners, int meta, float keyScore) {
            this.id = id;
            this.visual = visual;
            this.copy = copy;
            this.rank = rank;
            this.colors = colors;
            this.corners = corners;
            this.meta = meta;
            this.keyScore = keyScore;
        }
    }

    private static boolean heapWorse(BatchSlot a, BatchSlot b) {
        return a.keyScore != b.keyScore ? a.keyScore < b.keyScore : a.id > b.id;
    }

    private static int heapPush(BatchSlot[] heap, int size, long id, float visual, float copy,
                                float rank, float colors, float corners, int meta, float keyScore) {
        int cap = heap.length;
        if (size < cap) {
            int idx = size++;
            heap[idx] = new BatchSlot(id, visual, copy, rank, colors, corners, meta, keyScore);
            while (idx > 0) {
                int parent = (idx - 1) >>> 1;
                if (heapWorse(heap[idx], heap[parent])) {
                    BatchSlot tmp = heap[parent];
                    heap[parent] = heap[idx];
                    heap[idx] = tmp;
                    idx = parent;
                } else break;
            }
            return size;
        }
        BatchSlot worst = heap[0];
        if (worst.keyScore > keyScore || (worst.keyScore == keyScore && worst.id < id)) {
            return size;
        }
        heap[0] = new BatchSlot(id, visual, copy, rank, colors, corners, meta, keyScore);
        int idx = 0;
        for (;;) {
            int left = (idx << 1) + 1;
            if (left >= cap) break;
            int right = left + 1;
            int worstChild = (right < cap && heapWorse(heap[right], heap[left])) ? right : left;
            if (heapWorse(heap[worstChild], heap[idx])) {
                BatchSlot tmp = heap[idx];
                heap[idx] = heap[worstChild];
                heap[worstChild] = tmp;
                idx = worstChild;
            } else break;
        }
        return size;
    }

    private static int appendUnique(BatchSlot[] out, int outN, BatchSlot[] src, int srcN) {
        for (int i = 0; i < srcN && outN < out.length; i++) {
            long id = src[i].id;
            boolean dup = false;
            for (int j = 0; j < outN; j++) {
                if (out[j].id == id) {
                    dup = true;
                    break;
                }
            }
            if (!dup) out[outN++] = src[i];
        }
        return outN;
    }

    private static long readBeLong(byte[] b, int off) {
        return ((long) (b[off] & 0xff) << 56)
                | ((long) (b[off + 1] & 0xff) << 48)
                | ((long) (b[off + 2] & 0xff) << 40)
                | ((long) (b[off + 3] & 0xff) << 32)
                | ((long) (b[off + 4] & 0xff) << 24)
                | ((long) (b[off + 5] & 0xff) << 16)
                | ((long) (b[off + 6] & 0xff) << 8)
                | ((long) (b[off + 7] & 0xff));
    }

    @androidx.annotation.Keep
    private static native float cosineInt8(byte[] a, int aOffset, byte[] b, int bOffset, int count);

    @androidx.annotation.Keep
    private static native int dotInt8Native(byte[] a, int aOffset, byte[] b, int bOffset, int count);

    @androidx.annotation.Keep
    private static native int scanAsv2BatchNative(
            ByteBuffer mapped, int fromIdx, int toIdx, int[] candidateIndices,
            long sourceId, long[] skipIds,
            long queryDigestHi, long queryDigestLo,
            byte[] qDino, float qDinoInvNorm,
            byte[] qSscd, float[] qSscdInvNorms,
            byte[] qPixels, long[] qHashes, byte[] qPalette, byte[] qBandsFlat, int qPointCount,
            long[] outIds, float[] outVisual, float[] outCopy, float[] outRank,
            float[] outColors, float[] outCorners, int[] outMeta);
}
