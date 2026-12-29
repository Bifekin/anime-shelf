package com.animeshelf.app.hidden;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.system.StructStat;
import android.net.Uri;

import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.HiddenMediaIntegration;
import com.animeshelf.app.Models;
import com.animeshelf.app.SidecarManager;
import com.animeshelf.app.ThumbnailLoader;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.function.BooleanSupplier;

import static com.animeshelf.app.hidden.HiddenStore.*;

final class HiddenEngine {
    static final int BATCH_SIZE = 256;
    final AppDatabase library;
    final HiddenMediaIntegration integration;

    HiddenEngine(AppDatabase library) {
        this.library = library;
        integration = new HiddenMediaIntegration(library);
    }

    record Entry(long id, String volume, String originalUri, File original, File originalSidecar,
                 File hidden, File hiddenSidecar, String imageKey, String sidecarKey,
                 File restore, File restoreSidecar, int state) {
        boolean hiding() { return state == PENDING_HIDE; }
        File source() { return hiding() ? original : hidden; }
        File target() { return hiding() ? hidden : restore; }
        File sourceSidecar() { return hiding() ? originalSidecar : hiddenSidecar; }
        File targetSidecar() { return hiding() ? hiddenSidecar : restoreSidecar; }
    }

    record Prepared(Models.MediaItem media, Entry entry, File root) {}
    record Completed(Prepared prepared, boolean atTarget, String imageKey, String sidecarKey) {}

    static final class RunContext {
        private final Map<String, File> roots = new HashMap<>();
        private final Set<File> checkedHiddenDirectories = new HashSet<>();
        private final Set<File> preparedBuckets = new HashSet<>();

        File root(String volume) throws IOException {
            File root = roots.get(volume);
            if (root == null) {
                root = HiddenStorage.root(volume);
                roots.put(volume, root);
            }
            return root;
        }

        void beginBatch() { checkedHiddenDirectories.clear(); }

        void prepareBucket(File root, File bucket) throws IOException {
            if (!checkedHiddenDirectories.contains(root)) {
                HiddenStorage.prepareHiddenDirectory(root);
                checkedHiddenDirectories.add(root);
            }
            if (!preparedBuckets.contains(bucket)) {
                HiddenStorage.prepareBucket(root, bucket);
                preparedBuckets.add(bucket);
            }
        }
    }

    HiddenRepository.Result run(List<Long> requested, boolean hide, Long rule, IntConsumer progress, BooleanSupplier stop) {
        RunContext context = new RunContext();
        List<Long> ids = new ArrayList<>(new LinkedHashSet<>(requested));
        int success = 0, processed = 0;
        boolean stopped = false;
        String reason = "";
        for (int from = 0; from < ids.size(); from += BATCH_SIZE) {
            if (stopped || stop.getAsBoolean()) break;
            List<Long> batch = ids.subList(from, Math.min(ids.size(), from + BATCH_SIZE));
            synchronized (SidecarManager.LOCK) {
                context.beginBatch();
                SQLiteDatabase sql = library.getWritableDatabase();
                List<Prepared> prepared = new ArrayList<>();
                Set<File> reserved = new HashSet<>();
                Map<Long, Models.MediaItem> media = integration.availableMedia(batch, !hide);
                Set<Long> pending = integration.pendingJournalIds(batch);
                pending.addAll(integration.activeFiles(batch));
                Map<Long, Entry> restoring = hide ? Map.of() : loadBatch(sql, batch);
                try {
                    // Other file jobs can acquire the lock between batches, so refresh the journal snapshot here.
                    Set<String> journals = integration.snapshotPendingJournals();
                    for (long id : batch) {
                        try {
                            Models.MediaItem item = media.get(id);
                            if (item == null) throw new IOException("仅支持可访问的本地媒体");
                            if (pending.contains(id)) throw new IOException("媒体有未完成的文件任务");
                            Prepared row = hide ? prepareHide(context, item, journals)
                                    : prepareRestore(context, sql, item, restoring.get(id), reserved, journals);
                            prepared.add(row);
                            Entry entry = row.entry;
                            reserved.add(entry.target());
                            if (entry.sidecarKey != null) reserved.add(entry.targetSidecar());
                        } catch (Exception error) {
                            reason = userMessage(error);
                        }
                    }
                } catch (IOException unavailable) {
                    reason = userMessage(unavailable);
                }
                if (!prepared.isEmpty()) writeIntents(sql, prepared, hide, rule);
                List<Completed> completed = new ArrayList<>();
                processed += batch.size() - prepared.size();
                for (Prepared row : prepared) {
                    Entry entry = row.entry;
                    if (stopped || stop.getAsBoolean()) {
                        stopped = true;
                        // Discard only the unwritten intents. An image and its XMP are one stop boundary.
                        completed.add(new Completed(row, false, entry.imageKey, entry.sidecarKey));
                        continue;
                    }
                    processed++;
                    String image = entry.imageKey;
                    try {
                        image = HiddenStorage.moveVerified(row.root, entry.source(), entry.target(), image);
                        String sidecar = entry.sidecarKey == null ? null : HiddenStorage.moveVerified(
                                row.root, entry.sourceSidecar(), entry.targetSidecar(), entry.sidecarKey);
                        completed.add(new Completed(row, true, image, sidecar));
                    } catch (Exception failure) {
                        reason = userMessage(failure);
                        try {
                            completed.add(reconcile(row, image, true));
                        } catch (IOException retryOnStartup) {
                            reason = "有未完成的隐藏或恢复操作，已保留文件供重试";
                        }
                    }
                }
                success += commit(sql, completed);
            }
            if (progress != null) progress.accept(processed);
        }
        HiddenRecovery.request(library);
        return new HiddenRepository.Result(success, processed - success, ids.size() - processed, reason);
    }

    private static String hiddenExtension(Models.MediaItem media) {
        return media.video ? ".asvid" : ".asimg";
    }

    private Prepared prepareHide(RunContext context, Models.MediaItem media, Set<String> journals) throws Exception {
        File root = context.root(media.volume);
        File source = HiddenStorage.inside(root, new File(media.path));
        File expected = new File(new File(root, media.relativePath == null ? "" : media.relativePath), media.name);
        if (source.getPath().startsWith(new File(root, HiddenStorage.DIRECTORY).getPath() + File.separator)
                || !source.getName().equals(media.name)
                || !source.equals(expected) && !source.equals(expected.getCanonicalFile()))
            throw new IOException("仅支持可直接访问的原存储卷媒体");
        if (!integration.isDirectSource(media, source))
            throw new IOException("仅支持本地文件，纯 SAF 媒体已跳过");
        StructStat status = HiddenStorage.stat(source);
        String identity = HiddenStorage.identity(status);
        if (identity == null || media.size > 0 && status.st_size != media.size)
            throw new IOException("原媒体已变化，请先刷新图库");
        File hidden = HiddenStorage.hiddenPath(root, media.id, hiddenExtension(media));
        File hiddenSidecar = HiddenStorage.hiddenPath(root, media.id, ".asxmp");
        context.prepareBucket(root, hidden.getParentFile());
        File otherType = HiddenStorage.hiddenPath(root, media.id, media.video ? ".asimg" : ".asvid");
        if (HiddenStorage.stat(hidden) != null || HiddenStorage.stat(otherType) != null
                || HiddenStorage.stat(hiddenSidecar) != null)
            throw new IOException("隐藏位置已有文件，已保留原文件");
        File sidecar = integration.sourceSidecar(source, journals);
        String sidecarKey = sidecar == null ? null : HiddenStorage.identity(HiddenStorage.inside(root, sidecar));
        Entry entry = new Entry(media.id, media.volume, media.uri, source, sidecar, hidden, hiddenSidecar,
                identity, sidecarKey, null, null, PENDING_HIDE);
        return new Prepared(media, entry, root);
    }

    private Prepared prepareRestore(RunContext context, SQLiteDatabase sql, Models.MediaItem media, Entry record,
                                    Set<File> reserved, Set<String> journals) throws Exception {
        if (record == null || record.state != HIDDEN || !record.hidden.getPath().equals(media.path))
            throw new IOException("缺少可核实的原文件位置");
        File root = context.root(record.volume);
        verifyPaths(record, root);
        File original = record.original;
        File directory = original.getParentFile();
        HiddenStorage.mkdir(directory);
        File target = original;
        int suffix = 1;
        while (integration.targetOccupied(target) || HiddenMediaIntegration.catalogOwnsTarget(sql, media.id, target)
                || reserved.contains(target) || reserved.contains(HiddenMediaIntegration.canonicalSidecar(target))) {
            if (suffix == 1 && integration.targetOccupied(original)) {
                target = integration.numberedTarget(original);
                suffix++;
                continue;
            }
            if (suffix > 10000) throw new IOException("目标目录没有可用的编号名称");
            String name = original.getName();
            int dot = name.lastIndexOf('.');
            if (dot < 1) dot = name.length();
            target = new File(directory, name.substring(0, dot) + " (" + suffix++ + ")" + name.substring(dot));
        }
        HiddenStorage.inside(root, target);
        StructStat status = HiddenStorage.stat(record.hidden);
        String image = HiddenStorage.identity(status);
        if (!verified(media, record, record.hidden, record.imageKey, image, false)) throw new IOException("隐藏媒体已变化或原存储卷未连接");
        if (integration.hasSidecarWrite(record.hiddenSidecar, journals))
            throw new IOException("隐藏媒体有未完成的 XMP 写入，请先重试保存元数据");
        String xmp = HiddenStorage.identity(record.hiddenSidecar);
        if ((xmp != null || record.sidecarKey != null)
                && !verified(media, record, record.hiddenSidecar, record.sidecarKey, xmp, true))
            throw new IOException("隐藏的 XMP 尚未核实，已保留文件");
        HiddenStorage.verifyDirectory(directory);
        Entry entry = new Entry(media.id, record.volume, record.originalUri, original, record.originalSidecar,
                record.hidden, record.hiddenSidecar, image, xmp, target,
                HiddenMediaIntegration.canonicalSidecar(target), PENDING_RESTORE);
        return new Prepared(media, entry, root);
    }

    static boolean sameFile(String a, String b) {
        return a != null && a.indexOf(':')>0 && a.equals(b);
    }

    /** Called only after validating the volume root and the exact hidden bucket. */
    boolean verified(Models.MediaItem media, Entry entry, File location, String before, String now, boolean xmp)
            throws IOException {
        if (now == null || !entry.volume.equals(media.volume)) return false;
        if (sameFile(before,now)) return true;
        // A remount can renumber inodes. Neither names nor size/mtime alone establish identity.
        if (!xmp && (before == null || before.indexOf(':')<=0 || !before.substring(before.indexOf(':')).equals(now.substring(now.indexOf(':')))))
            return false;
        String digest = null;
        String sql = xmp ? "SELECT baseline_hash FROM sidecar_jobs WHERE media_id=?"
                : "SELECT m.hash FROM media m WHERE m.id=?1"
                + " UNION ALL SELECT d.hash FROM duplicate_checks d JOIN media m ON m.id=d.media_id"
                + " WHERE d.media_id=?1 AND d.uri=m.uri AND d.indexed_size=m.size AND d.modified=m.date_modified"
                + " UNION ALL SELECT e.digest FROM image_search_features e JOIN media m ON m.id=e.media_id"
                + " WHERE e.media_id=?1 AND e.uri=m.uri AND e.bytes=m.size AND e.modified=m.date_modified";
        try (Cursor c=library.getReadableDatabase().rawQuery(sql,HiddenStore.args(media.id))) {
            while (c.moveToNext()) {
                String recorded=c.getString(0);
                if (recorded==null || recorded.length()!=64) continue;
                if (digest!=null && !digest.equalsIgnoreCase(recorded)) return false;
                digest=recorded;
            }
        }
        if (digest==null) return false;
        try {
            return digest.equalsIgnoreCase(com.animeshelf.app.StorageAccess.hash(library.appContext(),
                    Uri.fromFile(location),()->false,new byte[65536])) && now.equals(HiddenStorage.identity(location));
        } catch (Exception read) {
            throw new IOException("无法核对隐藏文件身份，已保留文件", read);
        }
    }

    static File verifyPaths(Entry e) throws IOException {
        File root = HiddenStorage.root(e.volume);
        verifyPaths(e, root);
        return root;
    }

    private static void verifyPaths(Entry e, File root) throws IOException {
        boolean mediaPath = HiddenStorage.hiddenPath(root, e.id, ".asimg").equals(e.hidden)
                || HiddenStorage.hiddenPath(root, e.id, ".asvid").equals(e.hidden);
        if (!mediaPath || !HiddenStorage.hiddenPath(root, e.id, ".asxmp").equals(e.hiddenSidecar))
            throw new IOException("隐藏路径不符合存储布局");
        HiddenStorage.inside(root, e.hidden);
        HiddenStorage.inside(root, e.hiddenSidecar);
        HiddenStorage.inside(root, e.original);
        if (e.originalSidecar != null) {
            HiddenStorage.inside(root, e.originalSidecar);
            if (!e.originalSidecar.getParentFile().equals(e.original.getParentFile()))
                throw new IOException("XMP 路径已变化");
        }
        if (e.restore != null) {
            HiddenStorage.inside(root, e.restore);
            if (!e.restore.getParentFile().equals(e.original.getParentFile())
                    || !HiddenMediaIntegration.canonicalSidecar(e.restore).equals(e.restoreSidecar))
                throw new IOException("恢复路径不符合记录");
            HiddenStorage.inside(root, e.restoreSidecar);
        }
    }

    /** The verified image location decides which side wins. Reconcile its XMP before publishing. */
    Completed reconcile(Prepared row, String imageKey, boolean preferRollback) throws IOException {
        Entry entry = row.entry;
        File root = row.root;
        verifyPaths(entry, root);
        String source = HiddenStorage.identity(entry.source());
        String target = HiddenStorage.identity(entry.target());
        boolean atTarget = source == null;
        File location = atTarget ? entry.target() : entry.source();
        String actual = atTarget ? target : source;
        if ((target != null && source != null) || !verified(row.media,entry,location,imageKey,actual,false))
            throw new IOException("媒体两侧状态有冲突，已保留文件");
        imageKey = actual;
        String sidecarKey = entry.sidecarKey;
        if (sidecarKey == null) return new Completed(row, atTarget, imageKey, null);

        File from = atTarget ? entry.sourceSidecar() : entry.targetSidecar();
        File to = atTarget ? entry.targetSidecar() : entry.sourceSidecar();
        String other = HiddenStorage.identity(from);
        String expected = HiddenStorage.identity(to);
        if (other == null && verified(row.media,entry,to,sidecarKey,expected,true))
            return new Completed(row, atTarget, imageKey, expected);
        if (expected == null && verified(row.media,entry,from,sidecarKey,other,true)) {
            sidecarKey = other;
            try {
                sidecarKey = HiddenStorage.moveVerified(root, from, to, sidecarKey);
                return new Completed(row, atTarget, imageKey, sidecarKey);
            } catch (IOException failure) {
                if (!preferRollback || !atTarget) throw failure;
                String rolledBack = HiddenStorage.moveVerified(root, entry.target(), entry.source(), imageKey);
                return reconcile(row, rolledBack, false);
            }
        }
        if (atTarget && preferRollback && sidecarKey.equals(other)) {
            String rolledBack = HiddenStorage.moveVerified(root, entry.target(), entry.source(), imageKey);
            // The original pair is intact. An unrelated target XMP is preserved in place.
            return new Completed(row, false, rolledBack, sidecarKey);
        }
        throw new IOException("XMP 两侧状态有冲突，已保留文件");
    }

    int commit(SQLiteDatabase sql, List<Completed> completed) {
        if (completed.isEmpty()) return 0;
        int success = 0;
        Runnable notify;
        List<ThumbnailLoader.UriMove> cacheMoves = new ArrayList<>();
        sql.beginTransactionNonExclusive();
        try (HiddenMediaIntegration.IdentityUpdates ids = new HiddenMediaIntegration.IdentityUpdates(sql);
             SQLiteStatement remove = sql.compileStatement("DELETE FROM hidden_records WHERE media_id=?");
             SQLiteStatement steady = sql.compileStatement("UPDATE hidden_records SET state=1,restore_path=NULL,"
                     + "restore_sidecar_path=NULL,image_key=?,sidecar_key=? WHERE media_id=?");
             SQLiteStatement sync = sql.compileStatement("INSERT OR REPLACE INTO hidden_store_sync"
                     + "(media_id,old_uri,path,hide) VALUES(?,?,?,?)")) {
            for (Completed row : completed) {
                Prepared prepared = row.prepared;
                Entry entry = prepared.entry;
                if (row.atTarget) {
                    try {
                        File target = entry.target();
                        Models.MediaItem media = prepared.media;
                        String uri = Uri.fromFile(target).toString();
                        ids.update(media, uri, target, entry.hiding(), prepared.root,
                                entry.sidecarKey == null ? null : entry.sourceSidecar(),
                                entry.sidecarKey == null ? null : entry.targetSidecar());
                        if (!media.uri.equals(uri))
                            cacheMoves.add(new ThumbnailLoader.UriMove(media.uri, uri, ThumbnailLoader.mediaVersion(media), media.video));
                        sync.bindLong(1, entry.id);
                        sync.bindString(2, entry.originalUri);
                        sync.bindString(3, (entry.hiding() ? entry.original : target).getPath());
                        sync.bindLong(4, entry.hiding() ? 1 : 0);
                        sync.executeInsert();
                        success++;
                    } catch (IOException | android.database.sqlite.SQLiteConstraintException conflict) {
                        throw new IllegalStateException("文件已移动，待重启后恢复图库记录", conflict);
                    }
                }
                boolean staysHidden = entry.hiding() ? row.atTarget : !row.atTarget;
                if (staysHidden) {
                    steady.bindString(1, row.imageKey);
                    bindString(steady, 2, row.sidecarKey);
                    steady.bindLong(3, entry.id);
                    steady.executeUpdateDelete();
                } else {
                    remove.bindLong(1, entry.id);
                    remove.executeUpdateDelete();
                }
            }
            notify = ids.afterCommit();
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
            HiddenMediaIntegration.locationsChanged();
        }
        try { ThumbnailLoader.relocateCache(library.appContext(), cacheMoves); }
        catch (RuntimeException unavailable) { /* Cache relocation does not affect the committed move. */ }
        notify.run();
        return success;
    }

    private static void writeIntents(SQLiteDatabase sql, List<Prepared> prepared, boolean hide, Long rule) {
        String statement = hide ? "INSERT INTO hidden_records(media_id,orig_uri,orig_path,orig_dir,orig_name,"
                + "orig_sidecar_path,hidden_path,hidden_sidecar_path,volume_key,rule_id,hidden_at,state,image_key,"
                + "sidecar_key) VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14)"
                : "UPDATE hidden_records SET state=2,restore_path=?,restore_sidecar_path=?,image_key=?,"
                + "sidecar_key=? WHERE media_id=?";
        sql.beginTransactionNonExclusive();
        try (SQLiteStatement intent = sql.compileStatement(statement)) {
            long started = System.currentTimeMillis();
            for (Prepared row : prepared) {
                Entry e = row.entry;
                if (hide) {
                    intent.bindLong(1, e.id);
                    intent.bindString(2, e.originalUri);
                    intent.bindString(3, e.original.getPath());
                    intent.bindString(4, e.original.getParent());
                    intent.bindString(5, e.original.getName());
                    bindString(intent, 6, path(e.originalSidecar));
                    intent.bindString(7, e.hidden.getPath());
                    intent.bindString(8, e.hiddenSidecar.getPath());
                    intent.bindString(9, e.volume);
                    if (rule == null) intent.bindNull(10); else intent.bindLong(10, rule);
                    intent.bindLong(11, started);
                    intent.bindLong(12, e.state);
                    intent.bindString(13, e.imageKey);
                    bindString(intent, 14, e.sidecarKey);
                    intent.executeInsert();
                } else {
                    intent.bindString(1, e.restore.getPath());
                    intent.bindString(2, e.restoreSidecar.getPath());
                    intent.bindString(3, e.imageKey);
                    bindString(intent, 4, e.sidecarKey);
                    intent.bindLong(5, e.id);
                    intent.executeUpdateDelete();
                }
            }
            sql.setTransactionSuccessful();
        } finally {
            sql.endTransaction();
        }
        HiddenMediaIntegration.locationsChanged();
    }

    private static void bindString(SQLiteStatement statement, int index, String value) {
        if (value == null) statement.bindNull(index); else statement.bindString(index, value);
    }

    private static final String ENTRY_COLUMNS = "SELECT media_id,volume_key,orig_uri,orig_path,orig_sidecar_path,"
            + "hidden_path,hidden_sidecar_path,image_key,sidecar_key,restore_path,restore_sidecar_path,state FROM hidden_records";

    static Entry load(SQLiteDatabase sql, long id) {
        try (Cursor c = sql.rawQuery(ENTRY_COLUMNS + " WHERE media_id=?", args(id))) {
            return c.moveToFirst() ? readEntry(c) : null;
        }
    }

    private static Map<Long, Entry> loadBatch(SQLiteDatabase sql, List<Long> batch) {
        String[] ids = new String[batch.size()];
        for (int i = 0; i < ids.length; i++) ids[i] = Long.toString(batch.get(i));
        String marks = String.join(",", java.util.Collections.nCopies(batch.size(), "?"));
        Map<Long, Entry> entries = new HashMap<>();
        try (Cursor c = sql.rawQuery(ENTRY_COLUMNS + " WHERE media_id IN(" + marks + ")", ids)) {
            while (c.moveToNext()) {
                Entry entry = readEntry(c);
                entries.put(entry.id, entry);
            }
        }
        return entries;
    }

    private static Entry readEntry(Cursor c) {
        return new Entry(c.getLong(0), c.getString(1), c.getString(2), file(c, 3), file(c, 4), file(c, 5),
                file(c, 6), c.getString(7), c.getString(8), file(c, 9), file(c, 10), c.getInt(11));
    }

    private static File file(Cursor c, int i) { return c.isNull(i) ? null : new File(c.getString(i)); }
    private static String path(File file) { return file == null ? null : file.getPath(); }

    private static String userMessage(Exception e) {
        return e instanceof IOException && e.getMessage() != null ? e.getMessage() : "无法访问媒体或原存储卷";
    }
}
