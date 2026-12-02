package com.animeshelf.app.imagesearch;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import com.animeshelf.app.AutoTagStore;
import com.animeshelf.app.FileJobs;
import com.animeshelf.app.ImageSearchIndex;
import com.animeshelf.app.LibraryQuery;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * Contiguous memory-mapped vector cache (ASV2) storing lossless variable-length VisualFingerprint
 * summaries (144..1296+ bytes including corner bands) alongside DINOv2 (384B) and SSCD (512B)
 * vectors plus a 128-bit digest fingerprint and O(1) record offset table for parallel whole-image
 * full-library search at 50k-100k+ scale.
 */
public final class ImageSearchVectorCache {
    public static final int MAGIC = 0x41535632; // "ASV2"
    public static final int HEADER_BYTES = 24;  // magic(4) + count(4) + epoch(8) + tableOffset(8)
    public static final int MIN_SUMMARY_BYTES = SimilarImageMatcher.HEADER; // 144
    public static final int MAX_SUMMARY_BYTES = MIN_SUMMARY_BYTES + 144 * 8; // 1296
    public static final int DINO_BYTES = ImageSearchIndex.DINO_DIMS;  // 384
    public static final int SSCD_BYTES = ImageSearchIndex.SSCD_DIMS;  // 512
    // Per-record fixed prefix: id(8) + digestHi(8) + digestLo(8) + summaryLen(4) + dino(384) + sscd(512)
    public static final int RECORD_PREFIX_BYTES = 8 + 8 + 8 + 4 + DINO_BYTES + SSCD_BYTES; // 924
    private static final String FILE_PREFIX = "image-search-vectors";
    private static final String FILE_SUFFIX = ".bin";

    private static final AtomicLong version = new AtomicLong(1L);
    private static final AtomicLong fileGen = new AtomicLong(System.nanoTime());
    private static volatile long builtVersion = 0L;
    private static long builtEpoch = Long.MIN_VALUE;
    private static String builtSignature = null;
    private static String builtPath = null;
    private static MappedByteBuffer cachedBuffer = null;
    private static final Object SYNC_LOCK = new Object();

    public static void markDirty() {
        version.incrementAndGet();
    }

    public static File cacheFile(Context context) {
        return new File(context.getNoBackupFilesDir(), FILE_PREFIX + FILE_SUFFIX);
    }

    public static boolean isFullLibraryScope(LibraryQuery scope) {
        if (scope == null) return true;
        return "filter".equals(scope.mode) && "all".equals(scope.filter)
                && scope.ratingBucket < 0
                && (scope.text == null || scope.text.isEmpty())
                && (scope.filename == null || scope.filename.isEmpty())
                && (scope.volume == null || scope.volume.isEmpty());
    }

    private static int expectedCount(String signature) {
        if (signature == null) return -1;
        int sep = signature.indexOf(':');
        if (sep <= 0) return -1;
        try {
            long value = Long.parseLong(signature.substring(0, sep));
            return value >= 0 && value <= Integer.MAX_VALUE ? (int) value : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    public static MappedByteBuffer openReady(Context context, ImageSearchIndex index, BooleanSupplier stop) {
        File dir = context.getNoBackupFilesDir();
        String dirPath = dir.getAbsolutePath();
        long expectedEpoch = FileJobs.epoch(context);
        String expectedSignature = index.activeVectorSignature();
        int expectedRows = expectedCount(expectedSignature);
        if (expectedSignature == null || expectedRows < 0) return null;
        synchronized (SYNC_LOCK) {
            long targetVersion = version.get();
            boolean cacheHit = cachedBuffer != null
                    && builtVersion == targetVersion
                    && builtEpoch == expectedEpoch
                    && expectedSignature.equals(builtSignature)
                    && builtPath != null
                    && builtPath.startsWith(dirPath);
            if (cacheHit && version.get() == targetVersion && expectedEpoch == FileJobs.epoch(context)) {
                File active = new File(builtPath);
                if (active.isFile() && active.length() >= HEADER_BYTES && cachedBuffer.getInt(4) == expectedRows) {
                    return duplicateLittleEndian(cachedBuffer);
                }
            }
            cachedBuffer = null;
            builtSignature = null;
            long buildStartVersion = version.get();
            long buildEpoch = FileJobs.epoch(context);
            String buildSignature = index.activeVectorSignature();
            int buildExpectedRows = expectedCount(buildSignature);
            if (buildSignature == null || buildExpectedRows < 0) return null;
            File target = new File(dir, FILE_PREFIX + "-" + fileGen.incrementAndGet() + FILE_SUFFIX);
            if (!rebuild(index, target, stop, buildStartVersion, buildEpoch)) return null;
            if (version.get() != buildStartVersion) {
                target.delete();
                return null;
            }
            long afterEpoch = FileJobs.epoch(context);
            String afterSignature = index.activeVectorSignature();
            if (afterEpoch != buildEpoch || !buildSignature.equals(afterSignature)) {
                target.delete();
                return null;
            }
            MappedByteBuffer mapped = mapIfValid(target, buildEpoch);
            // Functionality first: never serve a cache whose record count diverges from SQLite.
            if (mapped == null || mapped.getInt(4) != buildExpectedRows) {
                target.delete();
                return null;
            }
            cleanupOldFiles(dir, target.getName());
            builtVersion = buildStartVersion;
            builtEpoch = buildEpoch;
            builtSignature = buildSignature;
            builtPath = target.getAbsolutePath();
            cachedBuffer = mapped;
            return duplicateLittleEndian(cachedBuffer);
        }
    }

    private static void cleanupOldFiles(File dir, String keepName) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String name = f.getName();
            if (name.startsWith(FILE_PREFIX) && !name.equals(keepName)) {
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
            if (tableOffset < HEADER_BYTES || tableOffset + (long) count * 8L != len) return null;
            return buf;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static boolean rebuild(ImageSearchIndex index, File target, BooleanSupplier stop,
                                   long buildStartVersion, long epoch) {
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
                    if (summary == null || summary.length < MIN_SUMMARY_BYTES
                            || ((summary.length - MIN_SUMMARY_BYTES) & 7) != 0
                            || dino == null || dino.length != DINO_BYTES
                            || sscd == null || sscd.length != SSCD_BYTES) continue;
                    long nextPos = pos + RECORD_PREFIX_BYTES + summary.length;
                    if (nextPos + (long) (count + 1) * 8L > Integer.MAX_VALUE) return false;
                    if (count == offsets.length) offsets = Arrays.copyOf(offsets, offsets.length * 2);
                    offsets[count++] = pos;
                    String digest = c.getString(1);
                    bb.clear();
                    bb.putLong(c.getLong(0));
                    bb.putLong(digestHash1(digest));
                    bb.putLong(digestHash2(digest));
                    bb.putInt(summary.length);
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
