package com.animeshelf.app;

/**
 * Native ARM64 NEON SIMD accelerated int8 cosine similarity with transparent Java fallback
 * for JVM/Robolectric unit tests and non-ARM64 targets.
 */
public final class VectorSimd {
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

    public static float cosine(byte[] a, int aOffset, byte[] b, int bOffset, int count) {
        if (NATIVE_READY && count >= 64) {
            return cosineInt8(a, aOffset, b, bOffset, count);
        }
        return cosineJava(a, aOffset, b, bOffset, count);
    }

    static float cosineJava(byte[] a, int aOffset, byte[] b, int bOffset, int count) {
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

    private static native float cosineInt8(byte[] a, int aOffset, byte[] b, int bOffset, int count);
}
