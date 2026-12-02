package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * Flat contiguous memory-mapped vector cache (id + digestHash + summary[144] + dinoGlobal[384] + sscd[512])
 * eliminating per-row SQLite BLOB allocations during whole-image similarity search at 50k-100k+ scale.
 */
final class ImageSearchVectorCache {
    private static final int MAGIC = 0x41535631; // "ASV1"
    private static final int HEADER_BYTES = 16;
    static final int SUMMARY_BYTES = SimilarImageMatcher.HEADER; // 144
    static final int DINO_BYTES = ImageSearchIndex.DINO_DIMS;  // 384
    static final int SSCD_BYTES = ImageSearchIndex.SSCD_DIMS;  // 512
    static final int RECORD_BYTES = 8 + 8 + SUMMARY_BYTES + DINO_BYTES + SSCD_BYTES; // 1056

    private static final AtomicLong version = new AtomicLong(1L);
    private static volatile long builtVersion = 0L;
    private static long builtEpoch = Long.MIN_VALUE;
    private static String builtSignature = null;
    private static String builtPath = null;
    private static MappedByteBuffer cachedBuffer = null;
    private static final Object SYNC_LOCK = new Object();

    static void markDirty() {
        version.incrementAndGet();
    }

    static File cacheFile(Context context) {
        return new File(context.getNoBackupFilesDir(), "image-search-vectors.bin");
    }

    static boolean isFullLibraryScope(LibraryQuery scope) {
        if (scope == null) return true;
        return "filter".equals(scope.mode) && "all".equals(scope.filter)
                && (scope.text == null || scope.text.isEmpty())
                && (scope.filename == null || scope.filename.isEmpty())
                && (scope.volume == null || scope.volume.isEmpty());
    }

    static MappedByteBuffer openReady(Context context, ImageSearchIndex index, BooleanSupplier stop) {
        File file = cacheFile(context);
        String path = file.getAbsolutePath();
        long expectedEpoch = FileJobs.epoch(context);
        String expectedSignature = index.activeVectorSignature();
        if (expectedSignature == null) return null;
        synchronized (SYNC_LOCK) {
            long targetVersion = version.get();
            boolean cacheHit = cachedBuffer != null
                    && builtVersion == targetVersion
                    && builtEpoch == expectedEpoch
                    && expectedSignature.equals(builtSignature)
                    && path.equals(builtPath)
                    && file.isFile() && file.length() >= HEADER_BYTES;
            if (cacheHit && version.get() == targetVersion && expectedEpoch == FileJobs.epoch(context)) {
                return duplicateLittleEndian(cachedBuffer);
            }
            cachedBuffer = null;
            builtSignature = null;
            long buildStartVersion = version.get();
            long buildEpoch = FileJobs.epoch(context);
            String buildSignature = index.activeVectorSignature();
            if (buildSignature == null) return null;
            if (!rebuild(index, file, stop, buildStartVersion, buildEpoch)) return null;
            if (version.get() != buildStartVersion) return null;
            long afterEpoch = FileJobs.epoch(context);
            String afterSignature = index.activeVectorSignature();
            if (afterEpoch != buildEpoch || !buildSignature.equals(afterSignature)) return null;
            MappedByteBuffer mapped = mapIfValid(file, buildEpoch);
            if (mapped == null) return null;
            builtVersion = buildStartVersion;
            builtEpoch = buildEpoch;
            builtSignature = buildSignature;
            builtPath = path;
            cachedBuffer = mapped;
            return duplicateLittleEndian(cachedBuffer);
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
            if (len < HEADER_BYTES) return null;
            MappedByteBuffer buf = channel.map(FileChannel.MapMode.READ_ONLY, 0, len);
            buf.order(ByteOrder.LITTLE_ENDIAN);
            if (buf.getInt(0) != MAGIC) return null;
            int count = buf.getInt(4);
            if (count < 0 || len < HEADER_BYTES + (long) count * RECORD_BYTES) return null;
            if (buf.getLong(8) != expectedEpoch) return null;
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
            byte[] rowBuf = new byte[RECORD_BYTES];
            ByteBuffer bb = ByteBuffer.wrap(rowBuf).order(ByteOrder.LITTLE_ENDIAN);
            try (RandomAccessFile raf = new RandomAccessFile(tmp, "rw");
                 Cursor c = db.rawQuery(
                         "SELECT m.id,e.digest,e.summary,e.dino_global,e.sscd FROM media m"
                                 + " JOIN image_search_features e ON e.media_id=m.id AND " + ImageSearchIndex.MATCH
                                 + " WHERE " + AutoTagStore.LIVE + " AND e.summary IS NOT NULL ORDER BY m.id", null)) {
                raf.setLength(0);
                raf.write(new byte[HEADER_BYTES]);
                while (c.moveToNext()) {
                    if (stop.getAsBoolean() || Thread.currentThread().isInterrupted()) return false;
                    byte[] summary = c.getBlob(2);
                    byte[] dino = c.getBlob(3);
                    byte[] sscd = c.getBlob(4);
                    if (summary == null || summary.length != SUMMARY_BYTES
                            || dino == null || dino.length != DINO_BYTES
                            || sscd == null || sscd.length != SSCD_BYTES) continue;
                    String digest = c.getString(1);
                    long digestHash = fnv64(digest);
                    bb.clear();
                    bb.putLong(c.getLong(0));
                    bb.putLong(digestHash);
                    bb.put(summary, 0, SUMMARY_BYTES);
                    bb.put(dino, 0, DINO_BYTES);
                    bb.put(sscd, 0, SSCD_BYTES);
                    raf.write(rowBuf);
                    count++;
                }
                raf.seek(0);
                ByteBuffer hdr = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
                hdr.putInt(MAGIC);
                hdr.putInt(count);
                hdr.putLong(epoch);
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

    static long fnv64(String s) {
        if (s == null) return 0L;
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) {
            h = (h ^ s.charAt(i)) * 0x100000001b3L;
        }
        return h == 0L ? 1L : h;
    }
}
