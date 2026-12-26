package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.os.CancellationSignal;
import android.util.Base64;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Preview-only, disposable OCR store. The library never attaches this database.
 * Only a random identity, not the search terms or recognized text, is tied to library_settings.
 * All opening, writing and lookups are worker operations. Activation is explicit.
 */
final class OcrIndex {
    private static final String OWNER = "ocr_library_uuid";
    private static final String FIELDS = "media_id,source_key,stamp,japanese,low,empty,version";
    private static final int PAGE = 128, POSTING_PAGE = 1024, PART = 32 * 1024;
    private static final int RECOGNITION = 1, TOKENIZER = 1;
    private static volatile OcrIndex instance;

    static final class Corrupt extends IllegalStateException {
        Corrupt() { super("图片文字缓存损坏，请清理或重新识别"); }
    }
    static final class Stale extends IllegalStateException {
        Stale() { super("图库或图片文字缓存已变化，请重新打开"); }
    }

    record Entry(long id, String key, String stamp, boolean japanese, boolean low, boolean empty, long version,
                 String generation) {}
    record Prepared(byte[] body, long[] keys) {
        long bytes() { return (long)Math.ceil(1.25 * (256L + body.length + 20L * keys.length)); }
    }

    private final SQLiteDatabase sql;
    private final AppDatabase library;
    private final File file;
    private final long epoch;
    private final String generation, owner;
    private volatile boolean retired;

    private static File path(Context c) { return new File(c.getNoBackupFilesDir(), "image-text.sqlite"); }
    static boolean exists(Context c) { return path(c).isFile(); }
    // A delayed search, detail or cleanup must never recreate a just-cleared index.
    static synchronized OcrIndex existing(Context context) {
        if (!exists(context)) throw new Stale();
        return get(context);
    }

    /** Missing identity means a new library, including a rebuild that reused epoch and row IDs. */
    private static String owner(AppDatabase library, long epoch) {
        SQLiteDatabase db = library.getWritableDatabase();
        for (int attempt = 0; attempt < 2; attempt++) {
            try (Cursor rows = db.rawQuery("SELECT value,(SELECT value FROM library_settings WHERE key='file_epoch')"
                    + " FROM library_settings WHERE key=?", new String[]{OWNER})) {
                if (rows.moveToFirst()) {
                    if (!rows.isNull(1) && rows.getLong(1) != epoch) throw new Stale();
                    String id = rows.getString(0);
                    if (id == null || id.length() != 36) throw new Stale();
                    return id + ":" + epoch;
                }
            }
            db.execSQL("INSERT OR IGNORE INTO library_settings(key,value) VALUES(?,?)",
                    new Object[]{OWNER, UUID.randomUUID().toString()});
        }
        throw new Stale();
    }

    static synchronized OcrIndex get(Context context) {
        AppDatabase library = AppDatabase.get(context);
        long epoch = library.fileEpoch();
        String owner = owner(library, epoch);
        OcrIndex current = instance;
        if (current != null && !current.retired && current.library == library
                && current.owner.equals(owner) && current.sql.isOpen()) return current;
        if (current != null) current.retire();
        instance = null;
        OcrLookup.watch(library);
        File file = path(context);
        for (int attempt = 0; attempt < 2; attempt++) {
            SQLiteDatabase sql = SQLiteDatabase.openDatabase(file.getAbsolutePath(), null,
                    SQLiteDatabase.CREATE_IF_NECESSARY | SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING
                            | SQLiteDatabase.NO_LOCALIZED_COLLATORS, db -> { throw new Corrupt(); });
            try {
                OcrIndex index = new OcrIndex(sql, library, file, owner, epoch);
                if (index.owner.equals(owner)) {
                    index.install();
                    if (library.fileEpoch() != epoch) throw new Stale();
                    instance = index;
                    return index;
                }
            } finally {
                if (instance == null) sql.close();
            }
            // An earlier library's text must never be attributed to a reused ID.
            delete(file);
        }
        throw new Stale();
    }

    private OcrIndex(SQLiteDatabase sql, AppDatabase library, File file, String identity, long epoch) {
        this.sql = sql;
        this.library = library;
        this.file = file;
        this.epoch = epoch;
        sql.execSQL("CREATE TABLE IF NOT EXISTS ocr_meta(singleton INTEGER PRIMARY KEY CHECK(singleton=1),"
                + "owner TEXT NOT NULL,generation TEXT NOT NULL,recipe INTEGER NOT NULL,tokenizer INTEGER NOT NULL,"
                + "rebuilt INTEGER NOT NULL DEFAULT 0)");
        sql.execSQL("INSERT OR IGNORE INTO ocr_meta(singleton,owner,generation,recipe,tokenizer) VALUES(1,?,?,?,?)",
                new Object[]{identity, UUID.randomUUID().toString(), RECOGNITION, TOKENIZER});
        try (Cursor c = sql.rawQuery("SELECT owner,generation,recipe FROM ocr_meta WHERE singleton=1", null)) {
            if (!c.moveToFirst()) throw new Corrupt();
            owner = c.getString(0);
            generation = c.getString(1);
            if (c.getInt(2) != RECOGNITION) throw new Stale();
        }
    }

    private void install() {
        sql.execSQL("CREATE TABLE IF NOT EXISTS ocr_entry(version INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "media_id INTEGER NOT NULL UNIQUE,source_key TEXT NOT NULL,stamp TEXT NOT NULL,"
                + "japanese INTEGER NOT NULL,low INTEGER NOT NULL,empty INTEGER NOT NULL)");
        sql.execSQL("CREATE TABLE IF NOT EXISTS ocr_body(media_id INTEGER NOT NULL,part INTEGER NOT NULL,"
                + "data BLOB NOT NULL,PRIMARY KEY(media_id,part)) WITHOUT ROWID");
        sql.execSQL("CREATE TABLE IF NOT EXISTS ocr_posting(term INTEGER NOT NULL,media_id INTEGER NOT NULL,"
                + "PRIMARY KEY(term,media_id)) WITHOUT ROWID");
        OcrBatch.install(sql);
        rebuildIfNeeded();
    }

    private void retire() {
        retired = true;
        if (sql.isOpen()) sql.close();
    }

    private static void delete(File file) {
        SQLiteDatabase.deleteDatabase(file);
        if (file.exists()) throw new IllegalStateException("暂时无法清除图片文字缓存，请稍后重试");
    }

    static synchronized void clearAll(Context context) {
        AppDatabase library = AppDatabase.get(context);
        // Revoke on disk before unlinking. A kill at this point can never reauthorize the old file.
        library.getWritableDatabase().execSQL("DELETE FROM library_settings WHERE key=?", new Object[]{OWNER});
        OcrIndex old = instance;
        instance = null;
        if (old != null) old.retire();
        delete(path(context));
        OcrLookup.unwatch(library);
    }

    private void check() {
        if (retired || library.fileEpoch() != epoch || !sql.isOpen()) throw new Stale();
    }
    SQLiteDatabase db() { check(); return sql; }
    String generation() { check(); return generation; }
    long bytes() {
        check();
        String p = file.getAbsolutePath();
        return file.length() + new File(p + "-wal").length() + new File(p + "-shm").length()
                + new File(p + "-journal").length();
    }

    private static final ThreadLocal<MessageDigest> DIGEST = ThreadLocal.withInitial(() -> {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    });

    /** Cheap database revision. On-disk identity and permissions remain separate access checks. */
    static String key(Models.MediaItem item) {
        String fields = item.uri + '\0' + item.path + '\0' + item.name + '\0' + item.mime
                + '\0' + item.size + '\0' + item.dateModified;
        return Base64.encodeToString(DIGEST.get().digest(fields.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }

    static int[] match(String text, String term) { return OcrIndexText.match(text, term); }

    private Entry read(Cursor c) {
        return read(c, c.getLong(0));
    }

    private Entry read(Cursor c, long id) {
        return new Entry(id, c.getString(1), c.getString(2), c.getInt(3) != 0, c.getInt(4) != 0,
                c.getInt(5) != 0, c.getLong(6), generation);
    }

    Entry entry(long id) {
        try (Cursor c = db().rawQuery("SELECT " + FIELDS + " FROM ocr_entry WHERE media_id=?",
                new String[]{Long.toString(id)})) {
            return c.moveToFirst() ? read(c) : null;
        }
    }

    Map<Long,Entry> entries(long[] ids) {
        Map<Long,Entry> result = new HashMap<>();
        for (int i = 0; i < ids.length; i += 256) {
            int n = Math.min(256, ids.length - i);
            String[] args = new String[n];
            for (int j = 0; j < n; j++) args[j] = Long.toString(ids[i+j]);
            try (Cursor c = db().rawQuery("SELECT " + FIELDS + " FROM ocr_entry WHERE media_id IN ("
                    + BulkMetadataEdit.marks(n) + ")", args)) {
                while (c.moveToNext()) result.put(c.getLong(0), read(c));
            }
        }
        return result;
    }

    /** Split the byte stream, not the lines. A query never treats a 32 KiB boundary as a newline. */
    private static byte[] body(Cursor c, int idColumn, int partColumn) {
        long id = c.getLong(idColumn);
        byte[] data = null;
        int at = 0, part = 0;
        do {
            if (c.isNull(partColumn) || c.getInt(partColumn) != part++ || at % PART != 0) throw new Corrupt();
            byte[] bytes = c.getBlob(partColumn + 1);
            if (bytes == null || bytes.length == 0 || bytes.length > PART
                    || bytes.length > OcrIndexText.MAX_BYTES - at) throw new Corrupt();
            if (data == null) data = bytes;
            else {
                data = Arrays.copyOf(data, at + bytes.length);
                System.arraycopy(bytes, 0, data, at, bytes.length);
            }
            at += bytes.length;
        } while (c.moveToNext() && c.getLong(idColumn) == id);
        return data;
    }

    List<OcrSession.Line> lines(Entry entry) {
        check();
        if (entry == null || !generation.equals(entry.generation)) throw new Stale();
        if (entry.empty) {
            if (!entry.equals(entry(entry.id))) throw new Stale();
            return List.of();
        }
        try (Cursor c = sql.rawQuery("SELECT e.media_id,b.part,b.data FROM ocr_entry e"
                + " LEFT JOIN ocr_body b ON b.media_id=e.media_id WHERE e.media_id=? AND e.version=? ORDER BY b.part",
                new String[]{Long.toString(entry.id), Long.toString(entry.version)})) {
            if (!c.moveToFirst()) throw new Stale();
            return OcrIndexText.lines(body(c, 0, 1));
        }
    }

    static Prepared prepare(List<OcrSession.Line> lines) { return prepare(lines, 0, 0); }
    static Prepared prepare(List<OcrSession.Line> lines, int width, int height) {
        return new Prepared(OcrIndexText.encode(lines, width, height), OcrIndexText.keys(lines));
    }

    void put(Models.MediaItem item, String stamp, boolean japanese, boolean low, List<OcrSession.Line> lines) {
        putPrepared(item, stamp, japanese, low, prepare(lines));
    }

    /** Extraction, normalization and packing are complete before the caller enters its job transaction. */
    boolean putPrepared(Models.MediaItem item, String stamp, boolean japanese, boolean low, Prepared prepared) {
        if (item.id <= 0 || stamp == null) throw new IllegalArgumentException("无效的图片身份");
        boolean[] replaced = {false};
        transaction(() -> {
            Entry existing = entry(item.id);
            if (existing != null) {
                erase(existing);
                replaced[0] = true;
            }
            sql.execSQL("INSERT INTO ocr_entry(media_id,source_key,stamp,japanese,low,empty) VALUES(?,?,?,?,?,?)",
                    new Object[]{item.id, key(item), stamp, japanese ? 1 : 0, low ? 1 : 0,
                            prepared.body.length == 0 ? 1 : 0});
            for (int i = 0; i < prepared.body.length; i += PART) {
                byte[] part = prepared.body.length <= PART ? prepared.body :
                        Arrays.copyOfRange(prepared.body, i, Math.min(i + PART, prepared.body.length));
                sql.execSQL("INSERT INTO ocr_body(media_id,part,data) VALUES(?,?,?)",
                        new Object[]{item.id, i / PART, part});
            }
            postings(item.id, prepared.keys, true);
        });
        return replaced[0];
    }

    private void transaction(Runnable action) {
        check();
        boolean own = !sql.inTransaction();
        if (own) sql.beginTransactionNonExclusive();
        try {
            check();
            action.run();
            check();
            if (own) sql.setTransactionSuccessful();
        } finally {
            if (own) sql.endTransaction();
        }
    }

    void remove(long id) {
        transaction(() -> {
            Entry current = entry(id);
            if (current != null) erase(current);
        });
    }

    boolean remove(Entry expected) {
        boolean[] removed = {false};
        transaction(() -> {
            if (expected.equals(entry(expected.id))) {
                erase(expected);
                removed[0] = true;
            }
        });
        return removed[0];
    }

    private void erase(Entry old) {
        if (!old.empty) {
            try { postings(old.id, OcrIndexText.keys(lines(old)), false); }
            catch (Corrupt damaged) {
                // Only a corrupt record has lost its keys. Do not leave remnants for a reused ID.
                sql.execSQL("DELETE FROM ocr_posting WHERE media_id=?", new Object[]{old.id});
            }
            sql.execSQL("DELETE FROM ocr_body WHERE media_id=?", new Object[]{old.id});
        }
        sql.execSQL("DELETE FROM ocr_entry WHERE media_id=?", new Object[]{old.id});
    }

    private static final int GROUP = 32;
    private static final String INSERT = "INSERT INTO ocr_posting(term,media_id) VALUES";
    private static final String BULK_INSERT = "INSERT INTO ocr_posting(media_id,term) VALUES"
            + String.join(",", java.util.Collections.nCopies(GROUP, "(?1,?)"));
    private static final String BULK_DELETE = "DELETE FROM ocr_posting WHERE media_id=? AND term IN ("
            + BulkMetadataEdit.marks(GROUP) + ")";

    private void postings(long id, long[] keys, boolean add) {
        // Both directions use (term, media_id), without another copy of the index. Fixed groups
        // bound native calls and reuse the same statement for every page of dense comic text.
        int i = 0;
        if (keys.length >= GROUP) {
            try (SQLiteStatement write = sql.compileStatement(add ? BULK_INSERT : BULK_DELETE)) {
                write.bindLong(1, id);
                while (i + GROUP <= keys.length) {
                    for (int n = 0; n < GROUP; n++) write.bindLong(n + 2, keys[i++]);
                    write.execute();
                }
            }
        }
        if (i < keys.length) {
            try (SQLiteStatement write = sql.compileStatement(add ? INSERT + "(?,?)"
                    : "DELETE FROM ocr_posting WHERE term=? AND media_id=?")) {
                write.bindLong(2, id);
                while (i < keys.length) {
                    write.bindLong(1, keys[i++]);
                    write.execute();
                }
            }
        }
    }

    /** Resume a tokenizer upgrade from the last committed page. Never invoke the recognizer. */
    private void rebuildIfNeeded() {
        long after;
        try (Cursor meta = sql.rawQuery("SELECT tokenizer,rebuilt FROM ocr_meta WHERE singleton=1", null)) {
            if (!meta.moveToFirst()) throw new Corrupt();
            if (meta.getInt(0) == TOKENIZER) return;
            after = meta.getLong(1);
        }
        while (true) {
            sql.beginTransactionNonExclusive();
            try {
                if (after == 0) sql.execSQL("DELETE FROM ocr_posting");
                int count = 0;
                try (Cursor c = sql.rawQuery("SELECT " + FIELDS + " FROM ocr_entry WHERE empty=0"
                        + " AND media_id>? ORDER BY media_id LIMIT 64", new String[]{Long.toString(after)})) {
                    while (c.moveToNext()) {
                        Entry row = read(c);
                        postings(row.id, OcrIndexText.keys(lines(row)), true);
                        after = row.id;
                        count++;
                    }
                }
                if (count < 64) {
                    sql.execSQL("UPDATE ocr_meta SET tokenizer=?,rebuilt=0", new Object[]{TOKENIZER});
                } else sql.execSQL("UPDATE ocr_meta SET rebuilt=?", new Object[]{after});
                sql.setTransactionSuccessful();
                if (count < 64) return;
            } finally { sql.endTransaction(); }
        }
    }

    // Sample up to 16 keys. Stop counting a common key at 4096 instead of scanning its entire list.
    private long[] shortest(long[] keys, CancellationSignal stop) {
        if (keys.length <= 1) return keys;
        int length = Math.min(keys.length, 16);
        long[] costs = new long[length];
        for (int i = 0; i < length; i++) {
            int position = i * (keys.length - 1) / (length - 1);
            try (Cursor count = sql.rawQuery("SELECT COUNT(*) FROM (SELECT 1 FROM ocr_posting"
                    + " WHERE term=? LIMIT 4096)", new String[]{Long.toString(keys[position])}, stop)) {
                count.moveToFirst();
                if (count.getInt(0) == 0) return new long[0];
                costs[i] = ((long)count.getInt(0) << 32) | position;
            }
        }
        Arrays.sort(costs);
        long[] result = new long[Math.min(4, length)];
        for (int i = 0; i < result.length; i++) result[i] = keys[(int)costs[i]];
        return result;
    }

    /** Candidate pages have independent cursors so long queries never hold the WAL open. */
    void search(String term, CancellationSignal stop, Consumer<Entry> matched) {
        search(term, null, stop, matched);
    }

    /** Optional scope is the sorted, unique output of the live gallery filter. */
    void search(String term, long[] allowed, CancellationSignal stop, Consumer<Entry> matched) {
        check();
        if (stop == null) stop = new CancellationSignal();
        stop.throwIfCanceled();
        String needle = OcrIndexText.query(term);
        if (needle.isEmpty() || allowed != null && allowed.length == 0) return;
        // New and replaced rows always receive a new version, even if the media ID is unchanged.
        long ceiling;
        try (Cursor c = sql.rawQuery("SELECT IFNULL(MAX(version),0) FROM ocr_entry", null, stop)) {
            c.moveToFirst();
            ceiling = c.getLong(0);
        }
        long[] keys = shortest(OcrIndexText.queryKeys(needle), stop);
        if (keys.length == 0) return;
        StringBuilder intersection = new StringBuilder();
        for (int i = 1; i < keys.length; i++) {
            intersection.append(" AND EXISTS(SELECT 1 FROM ocr_posting p").append(i)
                    .append(" WHERE p").append(i).append(".term=? AND p").append(i).append(".media_id=p.media_id)");
        }
        // For a large sparse set, intersect the narrow posting rows with the
        // sorted scope before loading text. Avoid both per-ID binding of an
        // entire large scope and reading unrelated images' 32 KiB body parts.
        // A second query did not pay off with every other ID selected.
        if (allowed != null && allowed.length > POSTING_PAGE
                && allowed[allowed.length-1] - allowed[0] >= 3L * allowed.length) {
            sparse(allowed,keys,intersection,ceiling,needle,stop,matched);
            return;
        }
        // A small album should only probe its own postings, even for a globally frequent single character.
        int scopePage = allowed != null && allowed.length <= 4096 ? Math.min(allowed.length, PAGE) : 0;
        if (scopePage > 0) intersection.append(" AND p.media_id IN (")
                .append(BulkMetadataEdit.marks(scopePage)).append(')');
        else if (allowed != null) intersection.append(" AND p.media_id<=?");
        String statement = "SELECT e.media_id,e.source_key,e.stamp,e.japanese,e.low,e.empty,e.version,b.part,b.data"
                + " FROM ocr_entry e LEFT JOIN ocr_body b ON b.media_id=e.media_id"
                + " WHERE e.media_id IN (SELECT p.media_id FROM ocr_posting p JOIN ocr_entry x ON x.media_id=p.media_id"
                + " WHERE p.term=? AND p.media_id>? AND x.version<=? AND x.empty=0" + intersection
                + " ORDER BY p.media_id LIMIT " + PAGE + ") ORDER BY e.media_id,b.part";
        int base = keys.length + 2;
        String[] args = new String[base + (allowed == null ? 0 : Math.max(1, scopePage))];
        args[0] = Long.toString(keys[0]);
        args[2] = Long.toString(ceiling);
        for (int i = 1; i < keys.length; i++) args[i+2] = Long.toString(keys[i]);
        long after = allowed == null ? 0 : allowed[0] - 1;
        if (allowed != null && scopePage == 0) args[base] = Long.toString(allowed[allowed.length-1]);
        Entry[] verified = new Entry[PAGE];
        int next = 0;
        while (true) {
            check();
            stop.throwIfCanceled();
            args[1] = Long.toString(after);
            if (scopePage > 0) {
                for (int i = 0; i < scopePage; i++) {
                    args[base + i] = next < allowed.length ? Long.toString(allowed[next++]) : "0";
                }
            }
            int count = 0, hits = 0;
            try (Cursor c = sql.rawQuery(statement, args, stop)) {
                if (c.moveToFirst()) do {
                    stop.throwIfCanceled();
                    long id = c.getLong(0);
                    if (id <= after) throw new Stale();
                    after = id;
                    count++;
                    if (allowed != null && scopePage == 0 && Arrays.binarySearch(allowed, id) < 0) {
                        // Skip before materializing the source key, file stamp and Entry.
                        while (c.moveToNext() && c.getLong(0) == id) { /* skip entire body */ }
                    } else {
                        Entry row = read(c, id);
                        if (OcrIndexText.decode(body(c, 0, 7), needle, null)) verified[hits++] = row;
                    }
                } while (!c.isAfterLast());
            }
            // No cursor held during potentially expensive cross-library permission checks.
            for (int i = 0; i < hits; i++) {
                stop.throwIfCanceled();
                check();
                matched.accept(verified[i]);
            }
            if (scopePage > 0 ? next == allowed.length : count < PAGE) break;
        }
        check();
        stop.throwIfCanceled();
    }

    private void sparse(long[] allowed, long[] keys, StringBuilder intersection, long ceiling, String needle,
                        CancellationSignal stop, Consumer<Entry> matched) {
        String probe = "SELECT p.media_id FROM ocr_posting p WHERE p.term=? AND p.media_id>=? AND p.media_id<=?"
                + intersection + " ORDER BY p.media_id LIMIT " + POSTING_PAGE;
        String[] args = new String[keys.length+2];
        args[0] = Long.toString(keys[0]);
        args[2] = Long.toString(allowed[allowed.length-1]);
        for (int i=1; i<keys.length; i++) args[i+2] = Long.toString(keys[i]);
        String select = "SELECT e.media_id,e.source_key,e.stamp,e.japanese,e.low,e.empty,e.version,b.part,b.data"
                + " FROM ocr_entry e LEFT JOIN ocr_body b ON b.media_id=e.media_id"
                + " WHERE e.version<=? AND e.empty=0 AND e.media_id IN (" + BulkMetadataEdit.marks(PAGE)
                + ") ORDER BY e.media_id,b.part";
        String[] page = new String[PAGE+1];
        page[0] = Long.toString(ceiling);
        Entry[] accepted = new Entry[PAGE];
        long[] candidates = new long[POSTING_PAGE];
        int next=0;
        while (next<allowed.length) {
            stop.throwIfCanceled();
            check();
            args[1] = Long.toString(allowed[next]);
            int seen=0, size=0;
            try (Cursor c=sql.rawQuery(probe,args,stop)) {
                while (c.moveToNext()) {
                    seen++;
                    long id=c.getLong(0);
                    while (next<allowed.length && allowed[next]<id) {
                        if ((next&255)==0) stop.throwIfCanceled();
                        next++;
                    }
                    if (next==allowed.length) break;
                    if (allowed[next]==id) {
                        candidates[size++]=id;
                        next++;
                    }
                }
            }
            for (int offset=0;offset<size;offset+=PAGE) {
                stop.throwIfCanceled();
                check();
                int length=Math.min(PAGE,size-offset);
                for (int i=0;i<length;i++) page[i+1]=Long.toString(candidates[offset+i]);
                Arrays.fill(page,1+length,page.length,"0");
                int hits=0;
                try (Cursor rows=sql.rawQuery(select,page,stop)) {
                    if (rows.moveToFirst()) do {
                        stop.throwIfCanceled();
                        Entry row=read(rows);
                        if (OcrIndexText.decode(body(rows,0,7),needle,null)) accepted[hits++]=row;
                    } while (!rows.isAfterLast());
                }
                for (int i=0;i<hits;i++) {
                    stop.throwIfCanceled();
                    check();
                    matched.accept(accepted[i]);
                }
            }
            if (seen<candidates.length) break;
        }
        stop.throwIfCanceled();
        check();
    }
}
