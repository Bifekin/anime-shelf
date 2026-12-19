package com.animeshelf.app.imagesearch;

import com.animeshelf.app.VectorSimd;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;

import static com.animeshelf.app.imagesearch.SimilarImageMatcher.*;

/** Compact resident routing data. Only short-listed pairs need their original signed vectors. */
final class SeriesFeatures implements Closeable {
    static final int DINO = VectorSimd.DINO_DIMS, COPY = VectorSimd.SSCD_DIMS;
    static final int GLOBAL = 0, SSCD = 1, HASH = 2, MEAN = 3, CORNER = 4, LANES = 8;
    static final int RECORD = HEADER + COPY + 6 * DINO;
    private static final int CHUNK = 256;
    private static final int RESIDENT = 8 * CHUNK;
    private final byte[][] resident = new byte[RESIDENT / CHUNK][];
    private final File spool;
    private RandomAccessFile disk;
    private FileChannel channel;
    private ByteBuffer readBuffer;
    private final byte[] packed = new byte[RECORD];
    private byte[] pending;
    private int buffered;

    int size;
    long spoolBytesRead;
    long[] ids, stacks, digestA, digestB, rasterA, rasterB;
    int[] hints;
    // Each DINO block uses the same hyperplanes, including across differently framed images.
    final long[][] signs = new long[LANES][];
    final long[][] sampled = new long[LANES][];
    private final float[][] inv = new float[LANES][];

    SeriesFeatures(File spool, int expected) {
        this.spool = spool;
        resize(Math.max(32, expected));
    }

    private static long[] grow(long[] data, int length) {
        return data == null ? new long[length] : Arrays.copyOf(data, length);
    }

    private void resize(int n) {
        ids = grow(ids, n);
        stacks = grow(stacks, n);
        hints = hints == null ? new int[n] : Arrays.copyOf(hints, n);
        digestA = grow(digestA, n);
        digestB = grow(digestB, n);
        rasterA = grow(rasterA, n);
        rasterB = grow(rasterB, n);
        for (int i = 0; i < LANES; i++) {
            signs[i] = grow(signs[i], n);
            if (i == HASH) continue;
            sampled[i] = grow(sampled[i], n);
            inv[i] = inv[i] == null ? new float[n] : Arrays.copyOf(inv[i], n);
        }
    }

    void add(long id, String digest, byte[] header, byte[] dino, byte[] copy,
             long stackId, int hint) throws IOException {
        if (id <= 0 || header.length < HEADER || (dino.length != DINO && dino.length != 6 * DINO)
                || (copy != null && copy.length != COPY)) throw new IOException("无效的套系索引记录");
        int i = size;
        if (i == ids.length) resize(i + Math.max(32, i / 4));
        ids[i] = id;
        stacks[i] = stackId;
        hints[i] = hint;
        digestA[i] = digestHash1(digest);
        digestB[i] = digestHash2(digest);
        rasterA[i] = readBeLong(header, 0) ^ readBeLong(header, 16);
        rasterB[i] = readBeLong(header, 8) ^ readBeLong(header, 24);
        signs[HASH][i] = readBeLong(header, 32);
        System.arraycopy(header, 0, packed, 0, HEADER);
        if (copy == null) Arrays.fill(packed, HEADER, HEADER + COPY, (byte) 0);
        else System.arraycopy(copy, 0, packed, HEADER, COPY);
        System.arraycopy(dino, 0, packed, HEADER + COPY, dino.length);
        if (dino.length == DINO) Arrays.fill(packed, HEADER + COPY + DINO, RECORD, (byte) 0);
        for (int lane = 0; lane < LANES; lane++) {
            if (lane == HASH || (lane >= MEAN && dino.length == DINO)) continue;
            int start = offset(lane);
            float norm = VectorSimd.inverseL2Norm(packed, start, lane == SSCD ? COPY : DINO);
            inv[lane][i] = norm;
            if (norm == 0) continue;
            signs[lane][i] = SimilarImageMatcher.signs(packed, start,
                    lane == SSCD ? COPY_PROJECTIONS : SEMANTIC_PROJECTIONS);
            // Independent of the projection used for bucket lookup. Weak matches
            // can be screened before any full descriptor is fetched from disk.
            int stride = (lane == SSCD ? COPY : DINO) / Long.SIZE;
            long sample = 0;
            for (int k = 0; k < Long.SIZE; k++)
                sample |= (long) (~packed[start + k * stride] >>> 31) << k;
            sampled[lane][i] = sample;
        }
        if (i < RESIDENT) {
            if (i % CHUNK == 0) resident[i / CHUNK] = new byte[RECORD * CHUNK];
            System.arraycopy(packed, 0, resident[i / CHUNK], i % CHUNK * RECORD, RECORD);
        } else {
            if (disk == null) {
                disk = new RandomAccessFile(spool, "rw");
                channel = disk.getChannel();
                readBuffer = ByteBuffer.allocateDirect(RECORD);
                pending = new byte[64 * RECORD];
            }
            System.arraycopy(packed, 0, pending, buffered, RECORD);
            buffered += RECORD;
            if (buffered == pending.length) flush();
        }
        size++;
    }

    private void flush() throws IOException {
        disk.write(pending, 0, buffered);
        buffered = 0;
    }

    void read(int i, byte[] dest) throws IOException {
        if (i < RESIDENT) {
            System.arraycopy(resident[i / CHUNK], i % CHUNK * RECORD, dest, 0, RECORD);
        } else {
            if (buffered != 0) flush();
            long position = (long) (i - RESIDENT) * RECORD;
            readBuffer.clear();
            while (readBuffer.hasRemaining()) {
                if (channel.read(readBuffer, position + readBuffer.position()) <= 0)
                    throw new IOException("套系临时特征读取不完整，请重新刷新");
            }
            readBuffer.flip();
            readBuffer.get(dest, 0, RECORD);
            spoolBytesRead += RECORD;
        }
    }

    private static int offset(int lane) {
        if (lane == SSCD) return HEADER;
        return HEADER + COPY + (lane == GLOBAL ? 0 : lane - MEAN + 1) * DINO;
    }

    float cosine(int i, byte[] a, int x, int j, byte[] b, int y) {
        return cosineWithNorms(a, offset(x), inv[x][i], b, offset(y), inv[y][j], x == SSCD ? COPY : DINO);
    }

    @Override public void close() throws IOException {
        if (disk != null) disk.close();
    }
}
