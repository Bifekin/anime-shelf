package com.animeshelf.app;

/**
 * Native ARM64 NEON SIMD accelerated int8 cosine similarity with transparent Java fallback
 * for JVM/Robolectric unit tests and non-ARM64 targets.
 */
final class VectorSimd {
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

    static float cosine(byte[] a, int aOffset, byte[] b, int bOffset, int count) {
        if (NATIVE_READY && count >= 64) {
            return cosineInt8(a, aOffset, b, bOffset, count);
        }
        return cosineJava(a, aOffset, b, bOffset, count);
    }

    static float cosineJava(byte[] a, int aOffset, byte[] b, int bOffset, int count) {
        int sum = 0, normA = 0, normB = 0;
        for (int i = 0; i < count; i++) {
            int x = a[aOffset + i];
            int y = b[bOffset + i];
            sum += x * y;
            normA += x * x;
            normB += y * y;
        }
        return normA == 0 || normB == 0 ? 0f : sum / (float) Math.sqrt((double) normA * normB);
    }

    private static native float cosineInt8(byte[] a, int aOffset, byte[] b, int bOffset, int count);
}
