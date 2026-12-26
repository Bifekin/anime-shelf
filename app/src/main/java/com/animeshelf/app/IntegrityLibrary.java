package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.animeshelf.app.Integrity.*;
import com.animeshelf.app.hidden.HiddenSql;

import java.util.*;
import java.util.function.BiConsumer;

/** No folder caches, materialized scopes, reconciliation or metadata import on this read path. */
final class IntegrityLibrary {
    static final int BATCH = 256;
    static final String VISIBLE = "m.deleted=0 AND m.hidden=0 AND m.excluded=0" + HiddenSql.notPending("m");
    // Materialize active run IDs once per statement. Each media probes a (run_id,media_id)
    // key rather than scanning every item of a large paused or running batch.
    static final String BUSY = "(EXISTS(SELECT 1 FROM file_journal f INDEXED BY idx_file_journal_media"
            + " WHERE f.media_id=m.id AND " + FileOperations.RECOVERABLE + ")"
            + " OR EXISTS(SELECT 1 FROM sidecar_receipts r WHERE r.media_id=m.id)"
            + " OR EXISTS(SELECT 1 FROM metadata_save_items i WHERE i.media_id=m.id"
            + " AND i.run_id IN (SELECT id FROM metadata_save_runs WHERE status IN ('READY','RUNNING','PAUSED'))"
            + " AND i.status='PENDING'))";
    private static final String DIRECTORY = "CASE WHEN COALESCE(m.document_parent,'')<>'' THEN m.document_parent"
            + " WHEN length(m.path)>length(m.name) AND substr(m.path,-length(m.name))=m.name"
            + " THEN substr(m.path,1,length(m.path)-length(m.name)-1)"
            + " ELSE m.volume||'|'||COALESCE(m.relative_path,'') END";
    private static final String FOLDER = "CASE WHEN COALESCE(m.relative_path,'')='' THEN '' ELSE m.folder_key END";
    private final Context context;
    private final AppDatabase db;
    private final SQLiteDatabase sql;
    private final Control control;

    IntegrityLibrary(Context context, Control control) {
        this.context = context.getApplicationContext();
        this.control = control;
        db = AppDatabase.get(this.context);
        sql = db.getReadableDatabase();
    }

    long epoch() { return db.fileEpoch(); }

    private Cursor query(String statement, String[] args) {
        control.check();
        return sql.rawQuery(statement, args, control.signal());
    }

    /** Only IDs survive preparation. Offline and temporarily unverified items must remain countable. */
    long[] freeze(Scope scope) { return freeze(scope, true); }

    long[] freeze(Scope scope, boolean standard) {
        List<String> args = new ArrayList<>();
        String where = switch (scope.kind()) {
            case ALL -> "1";
            case PICKS -> {
                if (scope.ids().length == 0) yield "0";
                if (scope.ids().length <= BATCH) {
                    for (long id : scope.ids()) args.add(Long.toString(id));
                    yield "m.id IN (" + BulkMetadataEdit.marks(args.size()) + ")";
                }
                yield "m.id IN (" + FeatureSearch.Ids.rows(scope.ids(), scope.ids().length, args, 512) + ")";
            }
            case FOLDER -> folderCondition(scope, args);
            case ALBUM -> albumCondition(scope, args);
        };
        var ids = new FeatureSearch.Ids();
        // Quick review only groups by the existing logical directory. In the all-library
        // case the (volume,folder_key,deleted,rowid) index supplies the order for free.
        String index = !standard && scope.kind() == Kind.ALL ? " INDEXED BY idx_media_folder" :
                scope.kind() == Kind.PICKS ? " NOT INDEXED" : "";
        String select = "SELECT m.id FROM media m" + index + " WHERE " + VISIBLE + " AND (" + where + ")"
                + (standard ? " ORDER BY " + DIRECTORY + ",m.id" : " ORDER BY m.volume,m.folder_key,m.deleted,m.id");
        try (Cursor c = query(select, args.toArray(new String[0]))) {
            while (c.moveToNext()) {
                if ((ids.n & 255) == 0) control.check();
                ids.add(c.getLong(0));
            }
        }
        return Arrays.copyOf(ids.ids, ids.n);
    }

    private String albumCondition(Scope scope, List<String> args) {
        var album = AlbumRules.definition(db, Long.parseLong(scope.key()));
        if (album == null) throw new IllegalArgumentException("相册已变化，请重新选择");
        if (!album.smart) {
            args.add(scope.key());
            return "m.id IN (SELECT media_id FROM album_items WHERE album_id=?)";
        }
        var rule = AlbumRules.compile(db, album.id, null);
        if (!rule.valid) throw new IllegalArgumentException("智能相册条件已失效，请检查引用");
        args.addAll(rule.sql.args);
        return rule.sql.where;
    }

    private static String folderCondition(Scope scope, List<String> args) {
        int split = scope.key().indexOf('|');
        if (split < 1) throw new IllegalArgumentException("请重新选择文件夹");
        args.add(scope.key().substring(0, split));
        String path = scope.key().substring(split + 1);
        String where = "m.volume=? COLLATE NOCASE";
        if (path.isEmpty()) return scope.recursive() ? where : where + " AND COALESCE(m.relative_path,'')=''";
        args.add(path);
        if (!scope.recursive()) return where + " AND m.folder_key=? AND COALESCE(m.relative_path,'')<>''";
        // A slash-bounded binary range includes 子/图 but never 子2, '%' and '_' are ordinary characters.
        args.add(path + "/");
        args.add(path + "0");
        return where + " AND (m.folder_key=? OR (m.folder_key>=? AND m.folder_key<?))"
                + " AND COALESCE(m.relative_path,'')<>''";
    }

    private static String[] args(long[] ids, int at) {
        String[] values = new String[Math.min(BATCH, ids.length - at)];
        for (int i = 0; i < values.length; i++) values[i] = Long.toString(ids[at+i]);
        return values;
    }

    private static String string(Cursor cursor, int index) {
        return cursor.isNull(index) ? "" : cursor.getString(index);
    }

    // NOT INDEXED keeps SQLite on the INTEGER PRIMARY KEY for bounded ID pages. Otherwise
    // an unanalysed library may scan a low-selectivity visibility index for every page.
    // Normal rows need only an ID and grant evidence. Keep relation checks identical to rows()
    // and hydrate the much larger display record only for exceptions. The caller distinguishes a
    // missing key (normal) from a present null (disappeared, filtered or unavailable).
    Map<Long, Row> quickRows(long[] ids) {
        Map<Long, Row> result = new HashMap<>();
        for (int start = 0; start < ids.length; start += BATCH) {
            String[] page = args(ids, start);
            var access = new IntegrityLibraryAccess(context);
            Map<Long, Boolean> visible = new HashMap<>(page.length * 2);
            String select = "SELECT m.id,m.uri,m.is_video,CASE WHEN m.offline<>0"
                    + " OR COALESCE(j.status,'') NOT IN ('','SAVED')"
                    + " OR ((m.favorite<>0 OR m.rating<>0 OR m.tag_count>0)"
                    + " AND COALESCE(length(j.baseline_hash),0)<>64)"
                    + " OR " + BUSY + " OR (" + IntegrityRelations.CHECKS + ")<>'' THEN 1 ELSE 0 END"
                    + " FROM media m NOT INDEXED LEFT JOIN sidecar_jobs j ON j.media_id=m.id"
                    + " WHERE m.id IN (" + BulkMetadataEdit.marks(page.length) + ") AND " + VISIBLE;
            try (Cursor c = query(select, page)) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    if (access.accept(id, c.getString(1), c.getInt(2) != 0))
                        visible.put(id, c.getInt(3) != 0);
                }
            }
            access.filter(visible, control.signal());
            var details = new FeatureSearch.Ids();
            for (int i = start; i < start + page.length; i++) {
                long id = ids[i];
                Boolean needsDetails = visible.get(id);
                if (needsDetails == null) result.put(id, null);
                else if (needsDetails) {
                    result.put(id, null);
                    details.add(id);
                }
            }
            if (details.n != 0) result.putAll(rows(Arrays.copyOf(details.ids, details.n)));
        }
        control.check();
        return result;
    }

    Map<Long, Row> rows(long[] ids) { return rows(ids, true); }

    /** Verify identity after I/O without counting tag relationships or rechecking stacks twice. */
    Map<Long, Row> verify(long[] ids) { return rows(ids, false); }

    private Map<Long, Row> rows(long[] ids, boolean relations) {
        Map<Long, Row> rows = new HashMap<>();
        for (int start = 0; start < ids.length; start += BATCH) {
            String[] page = args(ids, start);
            var access = new IntegrityLibraryAccess(context);
            String select = "SELECT m.id,m.volume,m.relative_path,m.name,m.path,m.uri,m.document_parent,"
                    + "m.offline," + BUSY + ",m.rating,m.favorite,m.tag_count,j.status,j.baseline_hash,"
                    + "j.file_size,j.file_modified,j.revision," + (relations ? IntegrityRelations.CHECKS : "''")
                    + ",m.size,m.date_modified,m.is_video"
                    + " FROM media m NOT INDEXED LEFT JOIN sidecar_jobs j ON j.media_id=m.id"
                    + " WHERE m.id IN (" + BulkMetadataEdit.marks(page.length) + ") AND " + VISIBLE;
            try (Cursor c = query(select, page)) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String uri = string(c, 5);
                    if (!access.accept(id, uri, c.getInt(20) != 0)) continue;
                    rows.put(id, new Row(id, string(c,1), string(c,2), string(c,3), string(c,4), uri,
                            string(c,6), c.getInt(7) != 0, c.getInt(8) != 0, c.getInt(9),
                            c.getInt(10) != 0, c.getInt(11), string(c,12), string(c,13), c.getLong(14),
                            c.getLong(15), c.getLong(16), string(c,17), c.getLong(18), c.getLong(19)));
                }
            }
            access.filter(rows, control.signal());
        }
        control.check();
        return rows;
    }

    /** Absence means unavailable. An empty set is explicitly different. */
    Map<Long, Set<String>> tags(long[] ids) {
        Map<Long, Set<String>> tags = new HashMap<>();
        for (int start = 0; start < ids.length; start += BATCH) {
            String[] page = args(ids, start);
            var access = new IntegrityLibraryAccess(context);
            String from = " FROM media m NOT INDEXED WHERE m.id IN (" + BulkMetadataEdit.marks(page.length) + ") AND "
                    + VISIBLE + " AND m.offline=0 AND NOT " + BUSY;
            Map<Long, String> requested = new LinkedHashMap<>();
            try (Cursor c = query("SELECT m.id,m.uri,m.is_video" + from, page)) {
                while (c.moveToNext()) {
                    long id = c.getLong(0);
                    String uri = string(c, 1);
                    if (access.accept(id, uri, c.getInt(2) != 0)) requested.put(id, uri);
                }
            }
            access.filter(requested, control.signal());
            if (requested.isEmpty()) continue;

            // Authorization belongs to an exact (ID, URI). A move, grant change or newly hidden
            // row during the provider query must not be reported as an explicitly empty tag set.
            String[] args = new String[requested.size() * 2];
            int at = 0;
            for (var media : requested.entrySet()) {
                args[at++] = Long.toString(media.getKey());
                args[at++] = media.getValue();
            }
            String select = "WITH wanted(id,uri) AS (VALUES "
                    + String.join(",", Collections.nCopies(requested.size(),"(?,?)")) + ")"
                    + " SELECT m.id,mt.tag_id,CASE WHEN length(t.name)<=65536 THEN t.name END"
                    + " FROM wanted w CROSS JOIN media m NOT INDEXED LEFT JOIN media_tags mt ON mt.media_id=m.id"
                    + " LEFT JOIN tags t ON t.id=mt.tag_id WHERE m.id=w.id AND m.uri=w.uri AND "
                    + VISIBLE + " AND m.offline=0 AND NOT " + BUSY;
            int total = 0, length = 0;
            Set<Long> overLimit = new HashSet<>();
            try (Cursor c = query(select, args)) {
                while (c.moveToNext()) {
                    if ((c.getPosition() & 255) == 0) control.check();
                    long id = c.getLong(0);
                    if (overLimit.contains(id)) continue;
                    Set<String> set = tags.computeIfAbsent(id, key -> new LinkedHashSet<>());
                    if (c.isNull(1)) continue;
                    String tag = c.getString(2);
                    if (tag == null || set.size() >= 16384 || ++total > 65536
                            || (length += tag.length()) > 2 * 1024 * 1024) {
                        overLimit.add(id);
                        tags.remove(id);
                    } else set.add(tag);
                }
            }
        }
        control.check();
        return tags;
    }

    void relations(Scope scope, BiConsumer<Long, String> issue) {
        IntegrityRelations.inspect(db, control, scope, issue);
    }

    List<Choice> choices(Kind kind, String query, int page) {
        String word = query == null ? "" : query.trim();
        int skip = Math.multiplyExact(Math.max(0, page), 100);
        if (kind == Kind.ALBUM) return albums(word, skip);
        if (kind != Kind.FOLDER && kind != Kind.PICKS) return List.of();
        boolean folders = kind == Kind.FOLDER;
        // Keep children next to their virtual parents. Read a bounded window of URI candidates,
        // filter grants before counting and never expose offsets or counts of hidden entries.
        String select = "SELECT m.id,m.uri,m.is_video,m.volume," + FOLDER + ",m.name"
                + " FROM media m WHERE " + VISIBLE + " AND m.offline=0 AND NOT " + BUSY
                + (word.isEmpty() ? "" : " AND instr(lower(" + (folders ? FOLDER : "m.name") + "),lower(?))>0")
                + (folders ? " ORDER BY m.volume," + FOLDER + "||'/',m.id" : " ORDER BY m.id DESC");
        String[] args = word.isEmpty() ? null : new String[]{word};
        String previous = "";
        List<Choice> result = new ArrayList<>();
        var access = new IntegrityLibraryAccess(context);
        try (Cursor c = query(select, args)) {
            while (true) {
                control.check();
                var batch = new LinkedHashMap<Long, Choice>();
                int n = 0;
                while (n < BATCH && c.moveToNext()) {
                    n++;
                    long id = c.getLong(0);
                    String path = string(c, 4), volume = c.getString(3);
                    String key = volume + "|" + path;
                    if (folders && previous.equals(key)) continue;
                    if (!access.accept(id, string(c, 1), c.getInt(2) != 0)) continue;
                    batch.put(id, new Choice(key, c.getString(5), path));
                }
                access.filter(batch, control.signal());
                for (var entry : batch.entrySet()) {
                    Choice choice = entry.getValue();
                    String key = choice.key();
                    if (folders) {
                        if (previous.equals(key)) continue;
                        int bar = key.indexOf('|');
                        for (int pos = bar + 1; pos <= key.length(); pos++) {
                            if (pos < key.length() && key.charAt(pos) != '/') continue;
                            String folder = key.substring(0, pos);
                            if (previous.equals(folder) || previous.startsWith(folder + "/")) continue;
                            String path = folder.substring(bar + 1);
                            if (!word.isEmpty() && !path.toLowerCase(Locale.ROOT).contains(word.toLowerCase(Locale.ROOT)))
                                continue;
                            if (skip-- > 0) continue;
                            result.add(new Choice(folder, path.isEmpty() ? "根目录" : FolderUtils.name(path),
                                    key.substring(0, bar) + " / " + path));
                            if (result.size() == 101) return result;
                        }
                        previous = key;
                    } else if (skip-- <= 0) {
                        result.add(new Choice(Long.toString(entry.getKey()), choice.label(), key.replace('|', '/')));
                        if (result.size() == 101) return result;
                    }
                }
                if (n < BATCH) break;
            }
        }
        return result;
    }

    private List<Choice> albums(String word, int skip) {
        String select = "SELECT a.id,a.name,a.is_smart,p.name FROM albums a LEFT JOIN albums p ON p.id=a.parent_id"
                + " WHERE instr(lower(a.name),lower(?))>0 ORDER BY a.name COLLATE NOCASE,a.id LIMIT 101 OFFSET ?";
        List<Choice> result = new ArrayList<>();
        try (Cursor c = query(select, new String[]{word, Integer.toString(skip)})) {
            while (c.moveToNext()) {
                String type = c.getInt(2) == 0 ? "普通相册" : "智能相册";
                result.add(new Choice(c.getString(0), c.getString(1), c.isNull(3) ? type : type + " · " + c.getString(3)));
            }
        }
        return result;
    }
}
