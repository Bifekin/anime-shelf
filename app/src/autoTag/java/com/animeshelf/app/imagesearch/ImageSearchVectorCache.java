package com.animeshelf.app.imagesearch;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import com.animeshelf.app.AutoTagStore;
import com.animeshelf.app.FileJobs;
import com.animeshelf.app.ImageSearchIndex;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.VectorSimd;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * Contiguous memory-mapped vector cache (ASV3) storing lossless variable-length VisualFingerprint
 * summaries alongside pre-normalized (invL2Norm + raw int8) DINOv2 (384B) and SSCD (512B) vectors,
 * an append-only incremental Delta Log with background threshold Compaction, and a lightweight
 * 256-bucket IVF coarse index when vector count exceeds 30,000.
 */
public final class ImageSearchVectorCache {
    public static final int MAGIC = VectorSimd.ASV3_MAGIC; // "ASV3" (0x41535633)
    public static final int HEADER_BYTES = VectorSimd.ASV3_HEADER_BYTES; // 24
    public static final int MIN_SUMMARY_BYTES = SimilarImageMatcher.HEADER; // 144
    public static final int MAX_SUMMARY_BYTES = VectorSimd.ASV3_MAX_SUMMARY_BYTES; // 1296
    public static final int DINO_BYTES = VectorSimd.ASV3_DINO_BYTES; // 384
    public static final int SSCD_BYTES = VectorSimd.ASV3_SSCD_BYTES; // 512
    // id(8) + digestHi(8) + digestLo(8) + summaryLen(4) + dinoInvNorm(4) + sscdInvNorm(4) + dino(384) + sscd(512)
    public static final int RECORD_PREFIX_BYTES = VectorSimd.ASV3_RECORD_PREFIX_BYTES; // 932
    public static final int IVF_THRESHOLD = 30_000;
    public static final int IVF_BUCKETS = 256;
    public static final int IVF_PROBE_BUCKETS = 16;
    public static final int IVF_MAGIC = 0x41495646; // "AIVF"
    public static final int IVF_FORMAT_VERSION = 2;
    private static final int IVF_CHECKSUM_BYTES = 32;
    private static final int IVF_HEADER_BYTES = 24;
    static final int COMPACT_THRESHOLD = 256;
    private static final int DELTA_MAGIC = 0x444C5441; // "DLTA"
    private static final byte DELTA_OP_UPSERT = 1;
    private static final byte DELTA_OP_DELETE = 2;
    private static final byte DELTA_OP_NOOP = 3;

    private static final String FILE_PREFIX = "image-search-vectors";
    private static final String FILE_SUFFIX = ".bin";
    private static final String DELTA_SUFFIX = ".delta";
    private static final String IVF_FILE_NAME = FILE_PREFIX + ".ivf";
    private static final String META_FILE_NAME = FILE_PREFIX + ".meta";
    private static final int META_MAGIC = 0x41534D31; // "ASM1"
    private static final int META_FORMAT_VERSION = 1;
    private static final Object IVF_IO_LOCK = new Object();
    private static volatile int ivfThresholdOverride = -1;

    private static final ExecutorService COMPACT_POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ImageSearch-Compact");
        t.setDaemon(true);
        return t;
    });
    private static final ExecutorService IVF_BUILD_POOL = Executors.newFixedThreadPool(
            Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors())),
            r -> {
                Thread t = new Thread(r, "ImageSearch-IVF");
                t.setDaemon(true);
                return t;
            });
    private static final ExecutorService IVF_PERSIST_POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ImageSearch-IVF-IO");
        t.setDaemon(true);
        return t;
    });

    public static final class DeltaRecord {
        public final long id;
        public final boolean deleted;
        public final long digestHi;
        public final long digestLo;
        public final float dinoInvNorm;
        public final float sscdInvNorm;
        public final byte[] dino;
        public final byte[] sscd;
        public final byte[] summary;

        DeltaRecord(long id, boolean deleted, long digestHi, long digestLo,
                    float dinoInvNorm, float sscdInvNorm, byte[] dino, byte[] sscd, byte[] summary) {
            this.id = id;
            this.deleted = deleted;
            this.digestHi = digestHi;
            this.digestLo = digestLo;
            this.dinoInvNorm = dinoInvNorm;
            this.sscdInvNorm = sscdInvNorm;
            this.dino = dino;
            this.sscd = sscd;
            this.summary = summary;
        }
    }

    public static final class CacheSnapshot {
        public final MappedByteBuffer mapped;
        public final int mainCount;
        public final DeltaRecord[] deltaUpserts;
        public final long[] skipMainIds;
        public final IvfIndex ivf;

        CacheSnapshot(MappedByteBuffer mapped, int mainCount, DeltaRecord[] deltaUpserts,
                      long[] skipMainIds, IvfIndex ivf) {
            this.mapped = mapped;
            this.mainCount = mainCount;
            this.deltaUpserts = deltaUpserts;
            this.skipMainIds = skipMainIds;
            this.ivf = ivf;
        }

        public int activeDeltaCount() {
            return deltaUpserts.length;
        }
    }

    /**
     * Lightweight 256-bucket Inverted File (IVF) index built over 64-dim normalized sketches of
     * DINOv2 vectors for sub-100ms coarse routing above 30,000 vectors (~0.8 MB at 100k vectors).
     */
    public static final class IvfIndex {
        private static final int SKETCH_DIMS = 64;
        private static final int GROUP_SIZE = DINO_BYTES / SKETCH_DIMS; // 6
        public final int buckets;
        public final int totalCount;
        private final float[] centroids; // buckets * SKETCH_DIMS, L2-normalized
        private final int[] bucketOffsets; // buckets + 1
        private final int[] bucketMembers; // totalCount

        private IvfIndex(int buckets, int totalCount, float[] centroids, int[] bucketOffsets, int[] bucketMembers) {
            this.buckets = buckets;
            this.totalCount = totalCount;
            this.centroids = centroids;
            this.bucketOffsets = bucketOffsets;
            this.bucketMembers = bucketMembers;
        }

        static IvfIndex build(MappedByteBuffer mapped, int count, long tableOffset, BooleanSupplier stop) {
            if (count <= IVF_BUCKETS) return null;
            int k = IVF_BUCKETS;
            float[] centroids = new float[k * SKETCH_DIMS];
            ByteBuffer initSlice = mapped.duplicate().order(ByteOrder.LITTLE_ENDIAN);
            byte[] tmpDino = new byte[DINO_BYTES];
            float[] tmpSketch = new float[SKETCH_DIMS];

            // Step 1: Deterministic strided seeding of 256 centroids.
            for (int b = 0; b < k; b++) {
                int idx = (int) (((long) b * count) / k);
                if (!readSketch(initSlice, tableOffset, idx, tmpDino, tmpSketch)) {
                    // Find nearest non-zero vector nearby if degenerate
                    for (int probe = 1; probe < 16 && idx + probe < count; probe++) {
                        if (readSketch(initSlice, tableOffset, idx + probe, tmpDino, tmpSketch)) break;
                    }
                }
                System.arraycopy(tmpSketch, 0, centroids, b * SKETCH_DIMS, SKETCH_DIMS);
            }

            // Step 2: 2 fast mini-batch Lloyd refinement iterations over up to 4,096 strided samples.
            int sampleCount = Math.min(count, 4096);
            float[] sampleSketches = new float[sampleCount * SKETCH_DIMS];
            for (int s = 0; s < sampleCount; s++) {
                if ((s & 255) == 0 && (stop.getAsBoolean() || Thread.currentThread().isInterrupted())) return null;
                int idx = (int) (((long) s * count) / sampleCount);
                if (readSketch(initSlice, tableOffset, idx, tmpDino, tmpSketch)) {
                    System.arraycopy(tmpSketch, 0, sampleSketches, s * SKETCH_DIMS, SKETCH_DIMS);
                }
            }
            float[] sums = new float[k * SKETCH_DIMS];
            int[] counts = new int[k];
            for (int iter = 0; iter < 2; iter++) {
                Arrays.fill(sums, 0f);
                Arrays.fill(counts, 0);
                for (int s = 0; s < sampleCount; s++) {
                    int sOff = s * SKETCH_DIMS;
                    int best = nearestCentroid(sampleSketches, sOff, centroids, k);
                    counts[best]++;
                    int cOff = best * SKETCH_DIMS;
                    for (int d = 0; d < SKETCH_DIMS; d++) sums[cOff + d] += sampleSketches[sOff + d];
                }
                for (int b = 0; b < k; b++) {
                    if (counts[b] == 0) continue;
                    int cOff = b * SKETCH_DIMS;
                    if (normalizeInPlace(sums, cOff, SKETCH_DIMS)) {
                        System.arraycopy(sums, cOff, centroids, cOff, SKETCH_DIMS);
                    }
                }
            }

            // Step 3: Parallel assignment of all count vectors into CSR buckets.
            int[] assign = new int[count];
            int workers = Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors()));
            int chunk = (count + workers - 1) / workers;
            List<Future<?>> futures = new ArrayList<>(workers);
            try {
                for (int w = 0; w < workers; w++) {
                    final int from = w * chunk;
                    final int to = Math.min(count, from + chunk);
                    if (from >= to) break;
                    futures.add(IVF_BUILD_POOL.submit(() -> {
                        ByteBuffer slice = mapped.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                        byte[] dino = new byte[DINO_BYTES];
                        float[] sketch = new float[SKETCH_DIMS];
                        for (int idx = from; idx < to; idx++) {
                            if ((idx & 511) == 0 && (stop.getAsBoolean() || Thread.currentThread().isInterrupted())) return;
                            if (readSketch(slice, tableOffset, idx, dino, sketch)) {
                                assign[idx] = nearestCentroid(sketch, 0, centroids, k);
                            } else {
                                assign[idx] = 0;
                            }
                        }
                    }));
                }
                for (Future<?> f : futures) f.get();
            } catch (Exception ignored) {
                for (Future<?> f : futures) f.cancel(true);
                return null;
            }
            if (stop.getAsBoolean() || Thread.currentThread().isInterrupted()) return null;

            int[] offsets = new int[k + 1];
            for (int idx = 0; idx < count; idx++) offsets[assign[idx] + 1]++;
            for (int b = 0; b < k; b++) offsets[b + 1] += offsets[b];
            int[] cursor = Arrays.copyOf(offsets, k);
            int[] members = new int[count];
            for (int idx = 0; idx < count; idx++) {
                int b = assign[idx];
                members[cursor[b]++] = idx;
            }
            return new IvfIndex(k, count, centroids, offsets, members);
        }

        /**
         * Persists this IVF index atomically to disk (.tmp + fsync + renameTo) with a strict
         * header and checksum bound to the main cache generation, count and length.
         */
        private boolean save(File target, String mainFileName, long mainFileSize) {
            if (target == null || buckets <= 0 || totalCount <= 0) return false;
            File parent = target.getParentFile();
            if (parent != null) parent.mkdirs();
            File tmp = new File(parent, target.getName() + ".tmp");
            synchronized (IVF_IO_LOCK) {
                try {
                    long totalBytes = expectedFileSize(buckets, totalCount);
                    if (totalBytes > Integer.MAX_VALUE) return false;
                    ByteBuffer buf = ByteBuffer.allocate((int) totalBytes).order(ByteOrder.LITTLE_ENDIAN);
                    buf.putInt(IVF_MAGIC);
                    buf.putInt(IVF_FORMAT_VERSION);
                    buf.putInt(totalCount);
                    buf.putLong(mainFileSize);
                    buf.putInt(buckets);
                    for (float v : centroids) buf.putFloat(v);
                    for (int off : bucketOffsets) buf.putInt(off);
                    for (int m : bucketMembers) buf.putInt(m);
                    buf.put(checksum(mainFileName,buf.array()));
                    try (FileOutputStream fos = new FileOutputStream(tmp)) {
                        fos.write(buf.array());
                        fos.flush();
                        fos.getFD().sync();
                    }
                    if (target.exists() && !target.delete()) return false;
                    return tmp.renameTo(target);
                } catch (Exception ignored) {
                    return false;
                } finally {
                    if (tmp.exists()) tmp.delete();
                }
            }
        }

        // Rebuilds use a new main filename even if all record widths and counts are unchanged.
        // This covers the small sidecar, not the much larger mmap file.
        private static byte[] checksum(String mainFileName, byte[] payload) throws java.security.NoSuchAlgorithmException {
            var sha = java.security.MessageDigest.getInstance("SHA-256");
            sha.update(mainFileName.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            sha.update((byte)0);
            sha.update(payload,0,payload.length - IVF_CHECKSUM_BYTES);
            return sha.digest();
        }

        public static IvfIndex load(File file, String mainFileName, int expectedMainCount, long expectedMainFileSize) {
            if (file == null || !file.isFile() || expectedMainCount <= IVF_BUCKETS || expectedMainFileSize <= 0L) {
                return null;
            }
            synchronized (IVF_IO_LOCK) {
                try {
                    long expectedBytes = expectedFileSize(IVF_BUCKETS, expectedMainCount);
                    if (file.length() != expectedBytes || expectedBytes > Integer.MAX_VALUE) return null;
                    byte[] raw = java.nio.file.Files.readAllBytes(file.toPath());
                    if (raw.length != expectedBytes || !Arrays.equals(checksum(mainFileName,raw),
                            Arrays.copyOfRange(raw,raw.length-IVF_CHECKSUM_BYTES,raw.length))) return null;
                    ByteBuffer buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
                    if (buf.getInt() != IVF_MAGIC) return null;
                    if (buf.getInt() != IVF_FORMAT_VERSION) return null;
                    int mainCount = buf.getInt();
                    long mainFileSize = buf.getLong();
                    int buckets = buf.getInt();
                    if (mainCount != expectedMainCount || mainFileSize != expectedMainFileSize || buckets != IVF_BUCKETS) {
                        return null;
                    }
                    float[] centroids = new float[buckets * SKETCH_DIMS];
                    for (int i = 0; i < centroids.length; i++) {
                        float v = buf.getFloat();
                        if (Float.isNaN(v) || Float.isInfinite(v)) return null;
                        centroids[i] = v;
                    }
                    int[] offsets = new int[buckets + 1];
                    int prev = 0;
                    for (int i = 0; i < offsets.length; i++) {
                        int off = buf.getInt();
                        if (i == 0 && off != 0) return null;
                        if (off < prev || off > mainCount) return null;
                        offsets[i] = off;
                        prev = off;
                    }
                    if (offsets[buckets] != mainCount) return null;
                    int[] members = new int[mainCount];
                    for (int i = 0; i < mainCount; i++) {
                        int member = buf.getInt();
                        if (member < 0 || member >= mainCount) return null;
                        members[i] = member;
                    }
                    return new IvfIndex(buckets, mainCount, centroids, offsets, members);
                } catch (Exception ignored) {
                    return null;
                }
            }
        }

        private static long expectedFileSize(int buckets, int mainCount) {
            return (long) IVF_HEADER_BYTES + IVF_CHECKSUM_BYTES
                    + (long) buckets * SKETCH_DIMS * 4L
                    + (long) (buckets + 1) * 4L
                    + (long) mainCount * 4L;
        }

        /**
         * Selects candidate record indices from the Top-{@code probeBuckets} nearest Voronoi cells.
         * Returns null when the query has no valid DINO vector (fallback to full scan).
         */
        public int[] selectCandidates(byte[] qDino, float qDinoInvNorm, int probeBuckets) {
            if (qDino == null || qDino.length < DINO_BYTES || qDinoInvNorm == 0f) return null;
            float[] qSketch = new float[SKETCH_DIMS];
            if (!computeSketch(qDino, qSketch)) return null;
            int probe = Math.max(1, Math.min(probeBuckets, buckets));
            int[] topBuckets = new int[probe];
            float[] topScores = new float[probe];
            Arrays.fill(topScores, Float.NEGATIVE_INFINITY);
            for (int b = 0; b < buckets; b++) {
                int cOff = b * SKETCH_DIMS;
                float score = 0f;
                for (int d = 0; d < SKETCH_DIMS; d++) score += qSketch[d] * centroids[cOff + d];
                if (score <= topScores[probe - 1]) continue;
                int pos = probe - 1;
                while (pos > 0 && score > topScores[pos - 1]) {
                    topScores[pos] = topScores[pos - 1];
                    topBuckets[pos] = topBuckets[pos - 1];
                    pos--;
                }
                topScores[pos] = score;
                topBuckets[pos] = b;
            }
            int totalSelected = 0;
            for (int i = 0; i < probe; i++) {
                int b = topBuckets[i];
                totalSelected += bucketOffsets[b + 1] - bucketOffsets[b];
            }
            int[] out = new int[totalSelected];
            int writePos = 0;
            for (int i = 0; i < probe; i++) {
                int b = topBuckets[i];
                int start = bucketOffsets[b];
                int len = bucketOffsets[b + 1] - start;
                if (len > 0) {
                    System.arraycopy(bucketMembers, start, out, writePos, len);
                    writePos += len;
                }
            }
            return out;
        }

        private static boolean readSketch(ByteBuffer slice, long tableOffset, int idx, byte[] dino, float[] out) {
            int base = VectorSimd.checkedRecord(slice,tableOffset,idx);
            float inv = slice.getFloat(base + 28);
            if (inv == 0f) {
                Arrays.fill(out, 0f);
                return false;
            }
            slice.position(base + 36);
            slice.get(dino, 0, DINO_BYTES);
            return computeSketch(dino, out);
        }

        private static boolean computeSketch(byte[] dino, float[] out) {
            for (int d = 0; d < SKETCH_DIMS; d++) {
                int base = d * GROUP_SIZE;
                out[d] = (float) (dino[base] + dino[base + 1] + dino[base + 2]
                        + dino[base + 3] + dino[base + 4] + dino[base + 5]);
            }
            return normalizeInPlace(out, 0, SKETCH_DIMS);
        }

        private static boolean normalizeInPlace(float[] vec, int offset, int len) {
            double normSq = 0.0;
            for (int i = 0; i < len; i++) {
                double v = vec[offset + i];
                normSq += v * v;
            }
            if (normSq == 0.0) return false;
            float inv = (float) (1.0 / Math.sqrt(normSq));
            for (int i = 0; i < len; i++) vec[offset + i] *= inv;
            return true;
        }

        private static int nearestCentroid(float[] vec, int vecOff, float[] centroids, int k) {
            int best = 0;
            float bestScore = Float.NEGATIVE_INFINITY;
            for (int b = 0; b < k; b++) {
                int cOff = b * SKETCH_DIMS;
                float score = 0f;
                for (int d = 0; d < SKETCH_DIMS; d++) score += vec[vecOff + d] * centroids[cOff + d];
                if (score > bestScore) {
                    bestScore = score;
                    best = b;
                }
            }
            return best;
        }
    }

    private static final AtomicLong version = new AtomicLong(1L);
    private static final AtomicLong fileGen = new AtomicLong(System.nanoTime());
    private static final AtomicLong rebuildCount = new AtomicLong(0L);
    private static final AtomicBoolean compactScheduled = new AtomicBoolean(false);
    private static volatile long builtVersion = 0L;
    private static long builtEpoch = Long.MIN_VALUE;
    private static String builtDbId = null;
    private static long builtRev = Long.MIN_VALUE;
    private static String builtPath = null;
    private static File activeDeltaFile = null;
    private static MappedByteBuffer cachedBuffer = null;
    private static IvfIndex cachedIvf = null;
    private static final LinkedHashMap<Long, DeltaRecord> deltaOverlay = new LinkedHashMap<>();
    private static int deltaOpsCount = 0;
    private static DeltaRecord[] cachedDeltaUpserts = new DeltaRecord[0];
    private static long[] cachedSkipMainIds = new long[0];
    private static boolean deltaArraysDirty = false;
    private static final Object SYNC_LOCK = new Object();

    private record MetaInfo(String mainFileName, String deltaFileName, String dbId,
                            long baseRev, long currentRev, long epoch, int mainCount, long mainFileSize) {}
    private record DeltaReplay(LinkedHashMap<Long, DeltaRecord> overlay, int opsCount, long finalRev) {}

    public static void markDirty() {
        version.incrementAndGet();
    }

    public static File cacheFile(Context context) {
        return new File(context.getNoBackupFilesDir(), FILE_PREFIX + FILE_SUFFIX);
    }

    public static File ivfFile(Context context) {
        return new File(context.getNoBackupFilesDir(), IVF_FILE_NAME);
    }

    public static File metaFile(Context context) {
        return new File(context.getNoBackupFilesDir(), META_FILE_NAME);
    }

    public static long rebuildCountForTest() {
        return rebuildCount.get();
    }

    static int effectiveIvfThreshold() {
        return ivfThresholdOverride > 0 ? ivfThresholdOverride : IVF_THRESHOLD;
    }

    public static void setIvfThresholdForTest(int threshold) {
        ivfThresholdOverride = threshold;
    }

    public static void resetInMemoryForTest() {
        synchronized (SYNC_LOCK) {
            cachedBuffer = null;
            cachedIvf = null;
            builtDbId = null;
            builtRev = Long.MIN_VALUE;
            builtPath = null;
            activeDeltaFile = null;
            deltaOverlay.clear();
            deltaOpsCount = 0;
            cachedDeltaUpserts = new DeltaRecord[0];
            cachedSkipMainIds = new long[0];
            deltaArraysDirty = false;
        }
    }

    public static void awaitIvfPersistForTest() {
        try {
            IVF_PERSIST_POOL.submit(() -> {}).get();
        } catch (Exception ignored) {}
    }

    private static IvfIndex loadOrBuildIvf(File main, MappedByteBuffer mapped, int mainCount,
                                           long mainFileSize, long tableOffset, boolean allowDiskHit,
                                           BooleanSupplier stop) {
        if (mainCount <= effectiveIvfThreshold()) return null;
        File sidecar = new File(main.getParentFile(), IVF_FILE_NAME);
        if (allowDiskHit) {
            IvfIndex loaded = IvfIndex.load(sidecar, main.getName(), mainCount, mainFileSize);
            if (loaded != null) return loaded;
        }
        IvfIndex built = IvfIndex.build(mapped, mainCount, tableOffset, stop);
        if (built != null) {
            final IvfIndex toPersist = built;
            IVF_PERSIST_POOL.execute(() -> toPersist.save(sidecar, main.getName(), mainFileSize));
        }
        return built;
    }

    public static boolean isFullLibraryScope(LibraryQuery scope) {
        if (scope == null) return true;
        return "filter".equals(scope.mode) && "all".equals(scope.filter) && scope.stackScope.isEmpty()
                && scope.ratingBucket < 0
                && (scope.text == null || scope.text.isEmpty())
                && (scope.filename == null || scope.filename.isEmpty())
                && (scope.volume == null || scope.volume.isEmpty());
    }

    /**
     * Appends a single-image feature update to the incremental Delta Log in < 5ms without
     * rewriting the main mmap vector cache. Automatically schedules background compaction once
     * delta operations reach {@link #COMPACT_THRESHOLD}.
     */
    public static boolean onRecordSaved(Context context, long mediaId, ImageSearchIndex.Features features,
                                        long revBefore, long revAfter) {
        if (context == null || revBefore < 0L || revAfter < 0L) {
            markDirty();
            return false;
        }
        File dir = context.getNoBackupFilesDir();
        String dirPath = dir.getAbsolutePath();
        long currentEpoch = FileJobs.epoch(context);
        synchronized (SYNC_LOCK) {
            if (cachedBuffer == null
                    || builtVersion != version.get()
                    || builtEpoch != currentEpoch
                    || builtRev != revBefore
                    || builtPath == null
                    || !builtPath.startsWith(dirPath)
                    || activeDeltaFile == null) {
                markDirty();
                return false;
            }
            DeltaRecord rec = buildDeltaRecord(mediaId, features);
            if (!appendDeltaRecordToDisk(activeDeltaFile, rec, revAfter)) {
                markDirty();
                return false;
            }
            deltaOverlay.put(mediaId, rec);
            deltaOpsCount++;
            deltaArraysDirty = true;
            builtRev = revAfter;
            maybeScheduleCompactionLocked(context);
            return true;
        }
    }

    /**
     * Appends a batch of newly saved image features to the incremental Delta Log in a single
     * synchronized disk write, avoiding full cache invalidation during incremental indexing.
     * Falls back to marking dirty when delta volume exceeds {@code COMPACT_THRESHOLD * 2}.
     */
    public static boolean onBatchSaved(Context context, List<ImageSearchIndex.BatchSaveEntry> committedEntries,
                                       String dbId, long revBefore, long revAfter) {
        if (context == null || dbId == null || committedEntries == null || committedEntries.isEmpty()
                || revBefore < 0L || revAfter < 0L) {
            markDirty();
            return false;
        }
        File dir = context.getNoBackupFilesDir();
        String dirPath = dir.getAbsolutePath();
        long currentEpoch = FileJobs.epoch(context);
        synchronized (SYNC_LOCK) {
            if (cachedBuffer == null
                    || builtVersion != version.get()
                    || builtEpoch != currentEpoch
                    || !dbId.equals(builtDbId)
                    || builtRev != revBefore
                    || builtPath == null
                    || !builtPath.startsWith(dirPath)
                    || activeDeltaFile == null) {
                markDirty();
                return false;
            }
            int batchSize = committedEntries.size();
            if (batchSize > COMPACT_THRESHOLD * 2 || deltaOpsCount + batchSize > COMPACT_THRESHOLD * 2) {
                markDirty();
                return false;
            }
            List<DeltaRecord> recs = new ArrayList<>(batchSize);
            for (ImageSearchIndex.BatchSaveEntry entry : committedEntries) {
                if (entry == null || entry.item() == null) continue;
                recs.add(buildDeltaRecord(entry.item().id, entry.features()));
            }
            if (recs.isEmpty()) return true;
            if (!appendDeltaRecordsToDisk(activeDeltaFile, recs, revAfter)) {
                markDirty();
                return false;
            }
            for (DeltaRecord rec : recs) {
                deltaOverlay.put(rec.id, rec);
            }
            deltaOpsCount += recs.size();
            deltaArraysDirty = true;
            builtRev = revAfter;
            maybeScheduleCompactionLocked(context);
            return true;
        }
    }

    /**
     * Advances the cached revision without invalidating the mmap cache when only non-vector
     * metadata (URI, mtime, dimensions) changed for an already-indexed media item.
     */
    public static boolean onMetadataRevAdvanced(String dbId, long revBefore, long revAfter) {
        if (dbId == null || revBefore < 0L || revAfter < 0L) {
            markDirty();
            return false;
        }
        synchronized (SYNC_LOCK) {
            if (cachedBuffer != null
                    && builtVersion == version.get()
                    && dbId.equals(builtDbId)
                    && activeDeltaFile != null
                    && builtRev == revBefore
                    && revAfter >= builtRev) {
                if (revAfter == builtRev) return true;
                if (appendDeltaNoopToDisk(activeDeltaFile, revAfter)) {
                    builtRev = revAfter;
                    return true;
                }
            }
            if (revAfter != revBefore) markDirty();
            return false;
        }
    }

    private static void maybeScheduleCompactionLocked(Context context) {
        if (deltaOpsCount >= COMPACT_THRESHOLD && compactScheduled.compareAndSet(false, true)) {
            final long scheduledVersion = version.get();
            final String scheduledDbId = builtDbId;
            Context appCtx = context.getApplicationContext();
            COMPACT_POOL.execute(() -> {
                try {
                    synchronized (SYNC_LOCK) {
                        if (version.get() != scheduledVersion || cachedBuffer == null
                                || scheduledDbId == null || !scheduledDbId.equals(builtDbId)) {
                            return;
                        }
                    }
                    ImageSearchIndex idx = new ImageSearchIndex(com.animeshelf.app.AppDatabase.get(appCtx));
                    compactNow(appCtx, idx);
                } catch (Throwable ignored) {
                } finally {
                    compactScheduled.set(false);
                }
            });
        }
    }

    /**
     * Explicit single-image delete tombstone in the Delta Log.
     */
    public static boolean appendDelete(Context context, long mediaId, long revBefore, long revAfter) {
        return onRecordSaved(context, mediaId, null, revBefore, revAfter);
    }

    public static int currentDeltaOpsForTest() {
        synchronized (SYNC_LOCK) {
            return deltaOpsCount;
        }
    }

    public static String currentBuiltPathForTest() {
        synchronized (SYNC_LOCK) {
            return builtPath;
        }
    }

    public static boolean compactNow(Context context, ImageSearchIndex index) {
        if (context == null || index == null) return false;
        File dir = context.getNoBackupFilesDir();
        synchronized (SYNC_LOCK) {
            if (deltaOpsCount == 0 && cachedBuffer != null) return true;
            long targetVersion = version.get();
            long epoch = FileJobs.epoch(context);
            String dbId = index.databaseId();
            long revBefore = index.revisionNumber();
            File target = new File(dir, FILE_PREFIX + "-" + fileGen.incrementAndGet() + FILE_SUFFIX);
            if (!rebuild(index, target, () -> false, targetVersion, epoch)) {
                target.delete();
                return false;
            }
            if (version.get() != targetVersion || FileJobs.epoch(context) != epoch
                    || index.revisionNumber() != revBefore) {
                target.delete();
                return false;
            }
            MappedByteBuffer mapped = mapIfValid(target, epoch);
            if (mapped == null) {
                target.delete();
                return false;
            }
            int mainCount = mapped.getInt(4);
            long mainFileSize = target.length();
            File deltaFile = new File(dir, target.getName() + DELTA_SUFFIX);
            writeMeta(dir, target.getName(), deltaFile.getName(), dbId, revBefore, revBefore, epoch, mainCount, mainFileSize);
            cleanupOldFiles(dir, target.getName(), deltaFile.getName());
            IvfIndex ivf = loadOrBuildIvf(target, mapped, mainCount, mainFileSize, mapped.getLong(16), false, () -> false);
            builtVersion = targetVersion;
            builtEpoch = epoch;
            builtDbId = dbId;
            builtRev = revBefore;
            builtPath = target.getAbsolutePath();
            activeDeltaFile = deltaFile;
            cachedBuffer = mapped;
            cachedIvf = ivf;
            deltaOverlay.clear();
            deltaOpsCount = 0;
            cachedDeltaUpserts = new DeltaRecord[0];
            cachedSkipMainIds = new long[0];
            deltaArraysDirty = false;
            return true;
        }
    }

    public static MappedByteBuffer openReady(Context context, ImageSearchIndex index, BooleanSupplier stop) {
        CacheSnapshot snap = openSnapshot(context, index, stop);
        return snap == null ? null : snap.mapped;
    }

    public static CacheSnapshot openSnapshot(Context context, ImageSearchIndex index, BooleanSupplier stop) {
        return openSnapshot(context,index,stop,true);
    }

    // A second-pass search must never trigger an index or sidecar rebuild.
    // The caller can score the same in-scope vectors directly from SQLite.
    static CacheSnapshot openSnapshot(Context context, ImageSearchIndex index, BooleanSupplier stop, boolean rebuildAllowed) {
        File dir = context.getNoBackupFilesDir();
        String dirPath = dir.getAbsolutePath();
        synchronized (SYNC_LOCK) {
            long expectedEpoch = FileJobs.epoch(context);
            String expectedDbId = index.databaseId();
            long expectedRev = index.revisionNumber();
            if (expectedDbId == null || expectedRev < 0L) return null;
            long targetVersion = version.get();
            boolean cacheHit = cachedBuffer != null
                    && builtVersion == targetVersion
                    && builtEpoch == expectedEpoch
                    && expectedDbId.equals(builtDbId)
                    && builtRev == expectedRev
                    && builtPath != null
                    && builtPath.startsWith(dirPath);
            if (cacheHit && version.get() == targetVersion && expectedEpoch == FileJobs.epoch(context)) {
                File active = new File(builtPath);
                if (active.isFile() && active.length() == cachedBuffer.capacity()) {
                    return snapshotFromLockedState();
                }
            }
            if (!rebuildAllowed || stop.getAsBoolean()) return null;
            boolean wasUnloaded = cachedBuffer == null;
            cachedBuffer = null;
            cachedIvf = null;
            builtDbId = null;
            builtRev = Long.MIN_VALUE;
            deltaOverlay.clear();
            deltaOpsCount = 0;
            cachedDeltaUpserts = new DeltaRecord[0];
            cachedSkipMainIds = new long[0];
            deltaArraysDirty = false;

            if (wasUnloaded && tryRestoreFromDiskLocked(dir, expectedEpoch, expectedDbId, expectedRev, targetVersion, stop)) {
                if (version.get() == targetVersion && expectedEpoch == FileJobs.epoch(context)
                        && expectedDbId.equals(index.databaseId()) && expectedRev==index.revisionNumber()) {
                    return snapshotFromLockedState();
                }
                cachedBuffer = null;
                cachedIvf = null;
                builtDbId = null;
                builtRev = Long.MIN_VALUE;
                deltaOverlay.clear();
                deltaOpsCount = 0;
                cachedDeltaUpserts = new DeltaRecord[0];
                cachedSkipMainIds = new long[0];
                deltaArraysDirty = false;
            }

            long buildStartVersion = version.get();
            long buildEpoch = FileJobs.epoch(context);
            String buildDbId = index.databaseId();
            long buildRev = index.revisionNumber();
            if (buildDbId == null || buildRev < 0L) return null;

            File target = new File(dir, FILE_PREFIX + "-" + fileGen.incrementAndGet() + FILE_SUFFIX);
            if (!rebuild(index, target, stop, buildStartVersion, buildEpoch)) return null;
            if (version.get() != buildStartVersion) {
                target.delete();
                return null;
            }
            long afterEpoch = FileJobs.epoch(context);
            String afterDbId = index.databaseId();
            long afterRev = index.revisionNumber();
            if (afterEpoch != buildEpoch || !buildDbId.equals(afterDbId) || afterRev != buildRev) {
                target.delete();
                return null;
            }
            MappedByteBuffer mapped = mapIfValid(target, buildEpoch);
            if (mapped == null) {
                target.delete();
                return null;
            }
            int mainCount = mapped.getInt(4);
            long mainFileSize = target.length();
            File deltaFile = new File(dir, target.getName() + DELTA_SUFFIX);
            writeMeta(dir, target.getName(), deltaFile.getName(), buildDbId, buildRev, buildRev, buildEpoch, mainCount, mainFileSize);
            cleanupOldFiles(dir, target.getName(), deltaFile.getName());
            IvfIndex ivf = loadOrBuildIvf(target, mapped, mainCount, mainFileSize, mapped.getLong(16), false, stop);
            builtVersion = buildStartVersion;
            builtEpoch = buildEpoch;
            builtDbId = buildDbId;
            builtRev = buildRev;
            builtPath = target.getAbsolutePath();
            activeDeltaFile = deltaFile;
            cachedBuffer = mapped;
            cachedIvf = ivf;
            return snapshotFromLockedState();
        }
    }

    /**
     * Cold-start fast path: validates persisted metadata sidecar + main ASV3 file + replays any
     * committed Delta Log records (auto-truncating partial tail writes) so first search hits mmap
     * directly in < 20ms without rebuilding from SQLite.
     */
    private static boolean tryRestoreFromDiskLocked(File dir, long expectedEpoch, String expectedDbId,
                                                    long expectedRev, long targetVersion, BooleanSupplier stop) {
        if (stop.getAsBoolean() || Thread.currentThread().isInterrupted()) return false;
        MetaInfo meta = readMeta(dir);
        if (meta == null) return false;
        if (meta.epoch != expectedEpoch || !expectedDbId.equals(meta.dbId)) return false;
        if (meta.baseRev > expectedRev) return false;
        File mainFile = new File(dir, meta.mainFileName);
        if (!mainFile.isFile() || mainFile.length() != meta.mainFileSize) return false;
        MappedByteBuffer mapped = mapIfValid(mainFile, expectedEpoch);
        if (mapped == null || mapped.getInt(4) != meta.mainCount) return false;
        File deltaFile = new File(dir, meta.deltaFileName);
        DeltaReplay replay = replayDeltaFile(deltaFile, meta.baseRev);
        if (replay == null || replay.finalRev != expectedRev) return false;
        IvfIndex ivf;
        try {
            ivf = loadOrBuildIvf(mainFile, mapped, meta.mainCount, meta.mainFileSize, mapped.getLong(16), true, stop);
        } catch (VectorSimd.InvalidCache invalid) {
            return false;
        }
        if (stop.getAsBoolean() || Thread.currentThread().isInterrupted()) return false;
        builtVersion = targetVersion;
        builtEpoch = expectedEpoch;
        builtDbId = expectedDbId;
        builtRev = expectedRev;
        builtPath = mainFile.getAbsolutePath();
        activeDeltaFile = deltaFile;
        cachedBuffer = mapped;
        cachedIvf = ivf;
        deltaOverlay.clear();
        deltaOverlay.putAll(replay.overlay);
        deltaOpsCount = replay.opsCount;
        cachedDeltaUpserts = new DeltaRecord[0];
        cachedSkipMainIds = new long[0];
        deltaArraysDirty = !deltaOverlay.isEmpty();
        return true;
    }

    private static void writeMeta(File dir, String mainFileName, String deltaFileName, String dbId,
                                  long baseRev, long currentRev, long epoch, int mainCount, long mainFileSize) {
        if (dir == null || mainFileName == null || deltaFileName == null || dbId == null) return;
        File target = new File(dir, META_FILE_NAME);
        File tmp = new File(dir, META_FILE_NAME + ".tmp");
        try {
            dir.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(tmp);
                 DataOutputStream out = new DataOutputStream(new BufferedOutputStream(fos))) {
                out.writeInt(META_MAGIC);
                out.writeInt(META_FORMAT_VERSION);
                out.writeUTF(mainFileName);
                out.writeUTF(deltaFileName);
                out.writeUTF(dbId);
                out.writeLong(baseRev);
                out.writeLong(currentRev);
                out.writeLong(epoch);
                out.writeInt(mainCount);
                out.writeLong(mainFileSize);
                out.flush();
                fos.getFD().sync();
            }
            java.nio.file.Files.move(tmp.toPath(),target.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception ignored) {
        } finally {
            if (tmp.exists()) tmp.delete();
        }
    }

    private static MetaInfo readMeta(File dir) {
        File file = new File(dir, META_FILE_NAME);
        if (!file.isFile() || file.length() < 32L || file.length() > 4096L) return null;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            if (in.readInt() != META_MAGIC) return null;
            if (in.readInt() != META_FORMAT_VERSION) return null;
            String mainFileName = in.readUTF();
            String deltaFileName = in.readUTF();
            String dbId = in.readUTF();
            long baseRev = in.readLong();
            long currentRev = in.readLong();
            long epoch = in.readLong();
            int mainCount = in.readInt();
            long mainFileSize = in.readLong();
            if (in.read() != -1) return null;
            if (mainFileName.isEmpty() || mainFileName.indexOf('/') >= 0 || mainFileName.indexOf('\\') >= 0
                    || deltaFileName.isEmpty() || deltaFileName.indexOf('/') >= 0 || deltaFileName.indexOf('\\') >= 0
                    || dbId.isEmpty() || baseRev < 0L || currentRev < baseRev
                    || mainCount < 0 || mainFileSize < HEADER_BYTES) {
                return null;
            }
            return new MetaInfo(mainFileName, deltaFileName, dbId, baseRev, currentRev, epoch, mainCount, mainFileSize);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static DeltaReplay replayDeltaFile(File deltaFile, long baseRev) {
        LinkedHashMap<Long, DeltaRecord> overlay = new LinkedHashMap<>();
        if (deltaFile == null || !deltaFile.isFile() || deltaFile.length() == 0L) {
            return new DeltaReplay(overlay, 0, baseRev);
        }
        long fileLen = deltaFile.length();
        if (fileLen > 128L * 1024L * 1024L) return null;
        int opsCount = 0;
        long validRev = baseRev;
        long lastCommittedOffset = 0L;
        List<DeltaRecord> pendingBatch = new ArrayList<>();
        try (RandomAccessFile raf = new RandomAccessFile(deltaFile, "rw")) {
            byte[] data = new byte[(int) fileLen];
            raf.readFully(data);
            ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            while (bb.hasRemaining()) {
                byte op = bb.get();
                if (op == DELTA_OP_NOOP) {
                    if (bb.remaining() < 12) break;
                    long recRev = bb.getLong();
                    int magic = bb.getInt();
                    if (magic != DELTA_MAGIC || recRev < validRev || !pendingBatch.isEmpty()) break;
                    validRev = recRev;
                    lastCommittedOffset = bb.position();
                    continue;
                }
                if (op == DELTA_OP_DELETE) {
                    if (bb.remaining() < 8 + 8 + 4) break;
                    long id = bb.getLong();
                    long recRev = bb.getLong();
                    int magic = bb.getInt();
                    if (magic != DELTA_MAGIC) break;
                    pendingBatch.add(new DeltaRecord(id, true, 0L, 0L, 0f, 0f, null, null, null));
                    if (recRev >= 0L) {
                        if (recRev < validRev) break;
                        for (DeltaRecord r : pendingBatch) overlay.put(r.id, r);
                        opsCount += pendingBatch.size();
                        pendingBatch.clear();
                        validRev = recRev;
                        lastCommittedOffset = bb.position();
                    }
                    continue;
                }
                if (op == DELTA_OP_UPSERT) {
                    if (bb.remaining() < RECORD_PREFIX_BYTES + 12) break;
                    long id = bb.getLong();
                    long digestHi = bb.getLong();
                    long digestLo = bb.getLong();
                    int summaryLen = bb.getInt();
                    if (!VectorSimd.validSummarySize(summaryLen)) break;
                    float dinoInv = bb.getFloat();
                    float sscdInv = bb.getFloat();
                    if (bb.remaining() < DINO_BYTES + SSCD_BYTES + summaryLen + 12) break;
                    byte[] dino = new byte[DINO_BYTES];
                    byte[] sscd = new byte[SSCD_BYTES];
                    byte[] summary = new byte[summaryLen];
                    bb.get(dino, 0, DINO_BYTES);
                    bb.get(sscd, 0, SSCD_BYTES);
                    bb.get(summary, 0, summaryLen);
                    long recRev = bb.getLong();
                    int magic = bb.getInt();
                    if (magic != DELTA_MAGIC) break;
                    pendingBatch.add(new DeltaRecord(id, false, digestHi, digestLo, dinoInv, sscdInv, dino, sscd, summary));
                    if (recRev >= 0L) {
                        if (recRev < validRev) break;
                        for (DeltaRecord r : pendingBatch) overlay.put(r.id, r);
                        opsCount += pendingBatch.size();
                        pendingBatch.clear();
                        validRev = recRev;
                        lastCommittedOffset = bb.position();
                    }
                    continue;
                }
                break;
            }
            if (lastCommittedOffset < fileLen) {
                raf.setLength(lastCommittedOffset);
            }
            return new DeltaReplay(overlay, opsCount, validRev);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static CacheSnapshot snapshotFromLockedState() {
        if (deltaArraysDirty) {
            int totalDelta = deltaOverlay.size();
            long[] skip = new long[totalDelta];
            List<DeltaRecord> upserts = new ArrayList<>(totalDelta);
            int si = 0;
            for (DeltaRecord r : deltaOverlay.values()) {
                skip[si++] = r.id;
                if (!r.deleted) upserts.add(r);
            }
            Arrays.sort(skip);
            cachedSkipMainIds = skip;
            cachedDeltaUpserts = upserts.toArray(new DeltaRecord[0]);
            deltaArraysDirty = false;
        }
        return new CacheSnapshot(
                duplicateLittleEndian(cachedBuffer),
                cachedBuffer.getInt(4),
                cachedDeltaUpserts,
                cachedSkipMainIds,
                cachedIvf);
    }

    private static DeltaRecord buildDeltaRecord(long mediaId, ImageSearchIndex.Features features) {
        if (features == null || features.summary() == null || features.dino() == null || features.sscd() == null) {
            return new DeltaRecord(mediaId, true, 0L, 0L, 0f, 0f, null, null, null);
        }
        byte[] summary = features.summary();
        byte[] dino = features.dino().length == DINO_BYTES
                ? features.dino().clone()
                : (features.dino().length > DINO_BYTES ? Arrays.copyOf(features.dino(), DINO_BYTES) : null);
        byte[] sscd = features.sscd().length == SSCD_BYTES ? features.sscd().clone() : null;
        if (!VectorSimd.validSummarySize(summary.length)
                || dino == null || sscd == null) {
            return new DeltaRecord(mediaId, true, 0L, 0L, 0f, 0f, null, null, null);
        }
        float dinoInv = VectorSimd.inverseL2Norm(dino, 0, DINO_BYTES);
        float sscdInv = VectorSimd.inverseL2Norm(sscd, 0, SSCD_BYTES);
        return new DeltaRecord(
                mediaId,
                false,
                digestHash1(features.digest()),
                digestHash2(features.digest()),
                dinoInv,
                sscdInv,
                dino,
                sscd,
                summary.clone());
    }

    private static int deltaRecordEncodedLength(DeltaRecord rec) {
        return rec.deleted
                ? (1 + 8 + 8 + 4)
                : (1 + RECORD_PREFIX_BYTES + rec.summary.length + 8 + 4);
    }

    private static void encodeDeltaRecord(ByteBuffer bb, DeltaRecord rec, long revAfter) {
        bb.put(rec.deleted ? DELTA_OP_DELETE : DELTA_OP_UPSERT);
        bb.putLong(rec.id);
        if (!rec.deleted) {
            bb.putLong(rec.digestHi);
            bb.putLong(rec.digestLo);
            bb.putInt(rec.summary.length);
            bb.putFloat(rec.dinoInvNorm);
            bb.putFloat(rec.sscdInvNorm);
            bb.put(rec.dino, 0, DINO_BYTES);
            bb.put(rec.sscd, 0, SSCD_BYTES);
            bb.put(rec.summary);
        }
        bb.putLong(revAfter);
        bb.putInt(DELTA_MAGIC);
    }

    private static boolean appendDeltaRecordToDisk(File deltaFile, DeltaRecord rec, long revAfter) {
        try {
            File parent = deltaFile.getParentFile();
            if (parent != null) parent.mkdirs();
            ByteBuffer bb = ByteBuffer.allocate(deltaRecordEncodedLength(rec)).order(ByteOrder.LITTLE_ENDIAN);
            encodeDeltaRecord(bb, rec, revAfter);
            try (FileOutputStream fos = new FileOutputStream(deltaFile, true)) {
                fos.write(bb.array());
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean appendDeltaRecordsToDisk(File deltaFile, List<DeltaRecord> recs, long revAfter) {
        try {
            File parent = deltaFile.getParentFile();
            if (parent != null) parent.mkdirs();
            int totalLen = 0;
            for (DeltaRecord rec : recs) totalLen += deltaRecordEncodedLength(rec);
            ByteBuffer bb = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN);
            int lastIdx = recs.size() - 1;
            for (int i = 0; i <= lastIdx; i++) {
                encodeDeltaRecord(bb, recs.get(i), i == lastIdx ? revAfter : -1L);
            }
            try (FileOutputStream fos = new FileOutputStream(deltaFile, true)) {
                fos.write(bb.array());
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean appendDeltaNoopToDisk(File deltaFile, long revAfter) {
        try {
            File parent = deltaFile.getParentFile();
            if (parent != null) parent.mkdirs();
            ByteBuffer bb = ByteBuffer.allocate(1 + 8 + 4).order(ByteOrder.LITTLE_ENDIAN);
            bb.put(DELTA_OP_NOOP);
            bb.putLong(revAfter);
            bb.putInt(DELTA_MAGIC);
            try (FileOutputStream fos = new FileOutputStream(deltaFile, true)) {
                fos.write(bb.array());
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void cleanupOldFiles(File dir, String keepMain, String keepDelta) {
        File[] files = dir.listFiles();
        if (files == null) return;
        String keepIvfTmp = IVF_FILE_NAME + ".tmp";
        String keepMetaTmp = META_FILE_NAME + ".tmp";
        for (File f : files) {
            String name = f.getName();
            if (name.startsWith(FILE_PREFIX) && !name.equals(keepMain) && !name.equals(keepDelta)
                    && !name.equals(IVF_FILE_NAME) && !name.equals(keepIvfTmp)
                    && !name.equals(META_FILE_NAME) && !name.equals(keepMetaTmp)) {
                f.delete();
            }
        }
    }

    private static MappedByteBuffer duplicateLittleEndian(MappedByteBuffer buf) {
        ByteBuffer dup = ((ByteBuffer) buf).duplicate();
        dup.order(ByteOrder.LITTLE_ENDIAN);
        return dup instanceof MappedByteBuffer ? (MappedByteBuffer) dup : buf;
    }

    private static MappedByteBuffer mapIfValid(File file, long expectedEpoch) {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r");
             FileChannel channel = raf.getChannel()) {
            long len = channel.size();
            if (len < HEADER_BYTES || len > Integer.MAX_VALUE) return null;
            MappedByteBuffer buf = channel.map(FileChannel.MapMode.READ_ONLY, 0, len);
            buf.order(ByteOrder.LITTLE_ENDIAN);
            if (buf.getInt(0) != MAGIC) return null;
            int count = buf.getInt(4);
            if (count < 0) return null;
            if (buf.getLong(8) != expectedEpoch) return null;
            long tableOffset = buf.getLong(16);
            if (!VectorSimd.validTable(tableOffset,count,buf.limit())) return null;
            return buf;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static boolean rebuild(ImageSearchIndex index, File target, BooleanSupplier stop,
                                   long buildStartVersion, long epoch) {
        rebuildCount.incrementAndGet();
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        try {
            File parent = target.getParentFile();
            if (parent != null) parent.mkdirs();
            SQLiteDatabase db = index.library.getReadableDatabase();
            int count = 0;
            long[] offsets = new long[1024];
            long pos = HEADER_BYTES;
            byte[] prefixBuf = new byte[RECORD_PREFIX_BYTES];
            ByteBuffer bb = ByteBuffer.wrap(prefixBuf).order(ByteOrder.LITTLE_ENDIAN);
            try (FileOutputStream fos = new FileOutputStream(tmp);
                 BufferedOutputStream out = new BufferedOutputStream(fos, 64 * 1024);
                 Cursor c = db.rawQuery(
                         "SELECT m.id,e.digest,e.summary,e.dino_global,e.sscd FROM media m"
                                 + " JOIN image_search_features e ON e.media_id=m.id AND " + ImageSearchIndex.MATCH
                                 + " WHERE " + AutoTagStore.LIVE + " AND e.summary IS NOT NULL ORDER BY m.id", null)) {
                out.write(new byte[HEADER_BYTES]);
                while (c.moveToNext()) {
                    if (stop.getAsBoolean() || Thread.currentThread().isInterrupted()) return false;
                    byte[] summary = c.getBlob(2);
                    byte[] dino = c.getBlob(3);
                    byte[] sscd = c.getBlob(4);
                    if (summary == null || !VectorSimd.validSummarySize(summary.length)
                            || dino == null || dino.length != DINO_BYTES
                            || sscd == null || sscd.length != SSCD_BYTES) continue;
                    long nextPos = pos + RECORD_PREFIX_BYTES + summary.length;
                    if (nextPos + (long) (count + 1) * 8L > Integer.MAX_VALUE) return false;
                    if (count == offsets.length) offsets = Arrays.copyOf(offsets, offsets.length * 2);
                    offsets[count++] = pos;
                    String digest = c.getString(1);
                    float dinoInv = VectorSimd.inverseL2Norm(dino, 0, DINO_BYTES);
                    float sscdInv = VectorSimd.inverseL2Norm(sscd, 0, SSCD_BYTES);
                    bb.clear();
                    bb.putLong(c.getLong(0));
                    bb.putLong(digestHash1(digest));
                    bb.putLong(digestHash2(digest));
                    bb.putInt(summary.length);
                    bb.putFloat(dinoInv);
                    bb.putFloat(sscdInv);
                    bb.put(dino, 0, DINO_BYTES);
                    bb.put(sscd, 0, SSCD_BYTES);
                    out.write(prefixBuf);
                    out.write(summary);
                    pos = nextPos;
                }
                ByteBuffer tableBuf = ByteBuffer.allocate(8 * 1024).order(ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < count; i++) {
                    if (tableBuf.remaining() < 8) {
                        out.write(tableBuf.array(), 0, tableBuf.position());
                        tableBuf.clear();
                    }
                    tableBuf.putLong(offsets[i]);
                }
                if (tableBuf.position() > 0) {
                    out.write(tableBuf.array(), 0, tableBuf.position());
                }
                out.flush();
                fos.getFD().sync();
            }
            try (RandomAccessFile raf = new RandomAccessFile(tmp, "rw")) {
                raf.seek(0);
                ByteBuffer hdr = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
                hdr.putInt(MAGIC);
                hdr.putInt(count);
                hdr.putLong(epoch);
                hdr.putLong(pos);
                raf.write(hdr.array());
                raf.getFD().sync();
            }
            if (target.exists() && !target.delete()) return false;
            if (!tmp.renameTo(target)) return false;
            if (version.get() == buildStartVersion) {
                builtVersion = buildStartVersion;
            }
            return true;
        } catch (Exception ignored) {
            return false;
        } finally {
            if (tmp.exists()) tmp.delete();
        }
    }

    public static long digestHash1(String s) {
        if (s == null) return 0L;
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) {
            h = (h ^ s.charAt(i)) * 0x100000001b3L;
        }
        return h == 0L ? 1L : h;
    }

    public static long digestHash2(String s) {
        if (s == null) return 0L;
        long h = 0x84222325cbf29ce4L ^ ((long) s.length() * 0x9e3779b97f4a7c15L);
        for (int i = s.length() - 1; i >= 0; i--) {
            h = (h ^ (s.charAt(i) + 0x9e37)) * 0x100000001b3L;
        }
        return h == 0L ? 1L : h;
    }
}
