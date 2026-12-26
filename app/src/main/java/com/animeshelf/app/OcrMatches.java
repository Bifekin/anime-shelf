package com.animeshelf.app;

import android.os.CancellationSignal;
import java.lang.ref.WeakReference;
import java.util.*;

/** Immutable, query-local IDs and revisions. No OCR text in the library or saved state. */
final class OcrMatches {
    final long[] ids, versions;
    final String generation, notice;
    final boolean missing, failed;
    final long revision;

    OcrMatches(long[] ids, long[] versions, String generation, long revision, String notice,
               boolean missing, boolean failed) {
        this.ids = ids;
        this.versions = versions;
        this.generation = generation;
        this.revision = revision;
        this.notice = notice;
        this.missing = missing;
        this.failed = failed;
    }

    static OcrMatches unavailable(String message, boolean failed) {
        return new OcrMatches(new long[0], new long[0], "", 0, message, !failed, failed);
    }
    long version(long id) {
        int at = Arrays.binarySearch(ids, id);
        return at < 0 ? -1 : versions[at];
    }

    // Viewer navigation passes only a handle. The search page owns the actual request.
    private static final Map<String,WeakReference<LibraryQuery>> live = new HashMap<>();
    static synchronized String privateQuery(LibraryQuery query) {
        if (!query.rule.startsWith("live:")) return query.json();
        live.values().removeIf(ref -> ref.get() == null);
        LibraryQuery safe = LibraryQuery.parse(query.json());
        safe.rule = "private:" + UUID.randomUUID();
        live.put(safe.rule, new WeakReference<>(query));
        return safe.json();
    }

    static synchronized LibraryQuery resolve(String token) {
        var ref = live.get(token);
        LibraryQuery result = ref == null ? null : ref.get();
        if (result == null) throw SearchEvidence.changed();
        return result;
    }

    // A managed selection is frozen, including which rows relied solely on OCR.
    // Never persist source words or grant access to that selection after process death.
    private static final Map<String,OcrMatches> fixed = new LinkedHashMap<>();
    static synchronized void freeze(String token, FeatureSearch features, Set<Long> selected, boolean onlyOcr) {
        var hits = features.ocr;
        long[] ids = new long[Math.min(hits.ids.length, selected.size())], versions = new long[ids.length];
        int n = 0;
        for (int i = 0; i < hits.ids.length; i++) {
            long id = hits.ids[i];
            if (selected.contains(id) && (onlyOcr || !features.hasIndependentHit(id))) {
                ids[n] = id;
                versions[n++] = hits.versions[i];
            }
        }
        if (fixed.size() >= 16) fixed.remove(fixed.keySet().iterator().next());
        fixed.put(token, new OcrMatches(Arrays.copyOf(ids,n), Arrays.copyOf(versions,n),
                hits.generation, hits.revision, "", false, false));
    }

    static synchronized void discard(String token) { fixed.remove(token); }
    static synchronized boolean active(String token) { return fixed.containsKey(token); }

    static void prune(AppDatabase library, String token, CancellationSignal signal) {
        OcrMatches pinned;
        synchronized (OcrMatches.class) { pinned = fixed.get(token); }
        if (pinned == null) throw SearchEvidence.changed();
        if (pinned.ids.length == 0) return;
        long[] revoked = OcrLookup.revokedIds(library, pinned, signal);
        if (revoked.length == 0) return;
        var db = library.getWritableDatabase();
        db.beginTransactionNonExclusive();
        try {
            for (int first = 0; first < revoked.length; first += 256) {
                signal.throwIfCanceled();
                int count = Math.min(256, revoked.length - first);
                String[] args = new String[count + 1];
                args[0] = token;
                for (int j=0; j<count; j++) args[j+1] = Long.toString(revoked[first+j]);
                db.delete("global_search_media", "token=? AND media_id IN ("+BulkMetadataEdit.marks(count)+")", args);
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
}
