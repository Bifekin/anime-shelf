package com.animeshelf.app;

import android.content.Context;
import android.content.Intent;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import com.animeshelf.app.Models.MediaItem;
import com.animeshelf.app.security.AppLockManager;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Bridge two independent databases without attaching OCR data to a gallery connection. */
final class OcrLookup {
    private static final int PAGE = 192;
    private static final AtomicLong revision = new AtomicLong();
    private static final Set<Runnable> observers = new java.util.concurrent.CopyOnWriteArraySet<>();
    static long revision() { return revision.get(); }
    static void observe(Runnable action, boolean start) {
        if (start) observers.add(action); else observers.remove(action);
    }
    private static final AtomicBoolean scheduled = new AtomicBoolean();
    private static volatile java.lang.ref.WeakReference<AppDatabase> watched = new java.lang.ref.WeakReference<>(null);
    private OcrLookup() {}

    // A durable revocation contains only an ID. It commits or rolls back with the gallery operation.
    // A hidden-and-restored photo must not silently regain its old text before the next cleanup.
    static void watch(AppDatabase library) {
        SQLiteDatabase db = library.getWritableDatabase();
        db.beginTransactionNonExclusive();
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS ocr_revoked(seq INTEGER PRIMARY KEY AUTOINCREMENT,media_id INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX IF NOT EXISTS ocr_changed_id ON ocr_revoked(media_id)");
            String invalidate = " BEGIN INSERT INTO ocr_revoked(media_id) VALUES(OLD.id); END";
            db.execSQL("CREATE TRIGGER IF NOT EXISTS ocr_remove AFTER DELETE ON media" + invalidate);
            db.execSQL("CREATE TRIGGER IF NOT EXISTS ocr_revoke AFTER UPDATE OF hidden,deleted,excluded,uri,path,name,mime,size,date_modified ON media"
                    + " WHEN OLD.hidden<>NEW.hidden OR OLD.deleted<>NEW.deleted OR OLD.excluded<>NEW.excluded"
                    + " OR OLD.uri IS NOT NEW.uri OR OLD.path IS NOT NEW.path OR OLD.name IS NOT NEW.name"
                    + " OR OLD.mime IS NOT NEW.mime OR OLD.size<>NEW.size OR OLD.date_modified<>NEW.date_modified" + invalidate);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        watched = new java.lang.ref.WeakReference<>(library);
    }

    static void unwatch(AppDatabase library) {
        SQLiteDatabase db = library.getWritableDatabase();
        db.beginTransactionNonExclusive();
        try {
            db.execSQL("DROP TRIGGER IF EXISTS ocr_remove");
            db.execSQL("DROP TRIGGER IF EXISTS ocr_revoke");
            db.execSQL("DROP TABLE IF EXISTS ocr_revoked");
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        watched.clear();
    }

    static boolean revoked(AppDatabase db, long id) {
        return db == watched.get() && DatabaseUtils.longForQuery(db.getReadableDatabase(),
                "SELECT EXISTS(SELECT 1 FROM ocr_revoked WHERE media_id=?)", new String[]{Long.toString(id)}) != 0;
    }

    static void schedule(Context app) {
        if (watched.get() == null || !scheduled.compareAndSet(false, true)) return;
        TaskUi.worker.execute(() -> {
            try { drain(app); }
            catch (RuntimeException ignored) { /* retained in the main DB for next visit */ }
            finally { scheduled.set(false); }
        });
    }

    static synchronized void drain(Context context) {
        if (!OcrIndex.exists(context)) return;
        AppDatabase library = AppDatabase.get(context);
        OcrIndex index = OcrIndex.existing(context);
        SQLiteDatabase db = library.getWritableDatabase();
        boolean removed = false;
        try {
            for (;;) {
                long last = 0;
                Set<Long> ids = new HashSet<>();
                try (var rows = db.rawQuery("SELECT seq,media_id FROM ocr_revoked ORDER BY seq LIMIT 128", null)) {
                    while (rows.moveToNext()) { last=rows.getLong(0); ids.add(rows.getLong(1)); }
                }
                if (ids.isEmpty()) return;
                long[] page = ids.stream().mapToLong(Long::longValue).toArray();
                for (var entry : index.entries(page).values()) removed |= index.remove(entry);
                OcrBatchStore.revoke(index.db(),page);
                index.generation();
                db.delete("ocr_revoked","seq<=?",new String[]{Long.toString(last)});
            }
        } finally { if (removed) changed(context, true); }
    }

    static void changed(Context context, boolean destructive) {
        if (destructive) {
            revision.incrementAndGet();
            for (var observer : observers) observer.run();
        }
        context.sendBroadcast(new Intent(context.getPackageName()+".OCR_CHANGED")
                .setPackage(context.getPackageName()).putExtra("destructive",destructive));
    }
    static void check(AppDatabase library, OcrMatches result) {
        if (AppLockManager.needsUnlock(library.appContext()) ||
                !result.generation.isEmpty() && revision.get()!=result.revision) throw SearchEvidence.changed();
    }

    private static final String VISIBLE = "m.deleted=0 AND m.is_video=0 AND m.hidden=0 AND m.excluded=0 AND m.offline=0"
            + " AND NOT EXISTS(SELECT 1 FROM hidden_records WHERE media_id=m.id)"
            + " AND NOT EXISTS(SELECT 1 FROM file_journal WHERE media_id=m.id AND "+FileOperations.RECOVERABLE+")"
            + " AND NOT EXISTS(SELECT 1 FROM ocr_revoked WHERE media_id=m.id)";

    static OcrMatches search(AppDatabase library, String term, SmartRule.Sql scope, boolean bounded,
                             CancellationSignal stop, Consumer<String> notify) {
        Context context = library.appContext();
        if (!OcrIndex.exists(context)) return OcrMatches.unavailable("",false);
        try {
            OcrIndex index = OcrIndex.existing(context);
            // Read-only: VISIBLE excludes pending revocations immediately. Draining
            // them here could invalidate the live query's own generation mid-page.
            if (DatabaseUtils.longForQuery(index.db(),"SELECT EXISTS(SELECT 1 FROM ocr_entry)",null)==0)
                return OcrMatches.unavailable("",false);
            long start = revision.get();
            var filter = new Filter(library, stop);
            var page = new ArrayList<OcrIndex.Entry>(PAGE);
            var ids = new FeatureSearch.Ids();
            var versions = new FeatureSearch.Ids();
            // Resolve complex scopes once, never once per candidate page.
            long[] allowed = bounded ? scopeIds(library,scope,stop) : null;
            Consumer<OcrIndex.Entry> emit = row -> { ids.add(row.id()); versions.add(row.version()); };
            index.search(term,allowed,stop,row->{
                page.add(row);
                if (page.size()==PAGE) {
                    filter.page(page,emit);
                    page.clear();
                    if (notify!=null && ids.n>=1024 && ids.n/1024!=(ids.n-PAGE)/1024)
                        notify.accept("正在核对图片内文字…");
                }
            });
            filter.page(page,emit);
            OcrMatches result = new OcrMatches(Arrays.copyOf(ids.ids,ids.n),Arrays.copyOf(versions.ids,ids.n),
                    index.generation(),start,filter.denied?"部分图片未能核实，仅显示可用结果":"",false,filter.denied);
            check(library,result);
            return result;
        } catch (OperationCanceledException cancelled) { throw cancelled; }
        catch (RuntimeException unavailable) {
            stop.throwIfCanceled();
            return OcrMatches.unavailable("图片文字索引暂不可用，请重新核对或清理缓存",true);
        }
    }

    private static long[] scopeIds(AppDatabase library, SmartRule.Sql scope, CancellationSignal stop) {
        var result = new FeatureSearch.Ids();
        try (var rows=IndexWindow.open(library,"SELECT m.id FROM "+GlobalSearch.mediaSource(scope)
                +" WHERE ("+scope.where+") AND "+VISIBLE+" ORDER BY m.id",scope.args.toArray(new String[0]),stop)) {
            while (rows.rows.moveToNext()) { stop.throwIfCanceled(); result.add(rows.rows.getLong(0)); }
        }
        return Arrays.copyOf(result.ids,result.n);
    }

    /** One SQL query per candidate page. Partial grants are always resolved against the provider. */
    private static final class Filter {
        final AppDatabase library;
        final CancellationSignal stop;
        final MappingReadAccess access;
        boolean denied;
        Filter(AppDatabase library, CancellationSignal stop) {
            this.library=library;
            this.stop=stop;
            access=new MappingReadAccess(library.appContext());
        }
        void page(List<OcrIndex.Entry> page, Consumer<OcrIndex.Entry> emit) {
            if (page.isEmpty()) return;
            stop.throwIfCanceled();
            Context context = library.appContext();
            if (AppLockManager.needsUnlock(context) || !access.current()) throw new OcrIndex.Stale();
            String[] args=new String[page.size()];
            for (int i=0;i<args.length;i++) args[i]=Long.toString(page.get(i).id());
            String sql="SELECT m.id,m.uri,m.path,m.name,m.mime,m.size,m.date_modified,m.relative_path FROM media m"
                    +" WHERE m.id IN ("+BulkMetadataEdit.marks(args.length)+") AND "+VISIBLE;
            Map<Long,MediaItem> items=new HashMap<>();
            Map<Long,String> requested=new HashMap<>();
            try(var c=library.getReadableDatabase().rawQuery(sql,args,stop)){
                while(c.moveToNext()){
                    var item=new MediaItem();
                    item.id=c.getLong(0); item.uri=c.getString(1); item.path=c.getString(2); item.name=c.getString(3);
                    item.mime=c.getString(4); item.size=c.getLong(5); item.dateModified=c.getLong(6);
                    item.relativePath=c.getString(7);
                    if(!OcrAccess.eligible(item))continue;
                    items.put(item.id,item);
                    if (!access.fullyGranted(item.uri)) requested.put(item.id,item.uri);
                }
            }
            Set<Long> granted=access.readable(requested,stop);
            for(var row:page){
                stop.throwIfCanceled();
                var item=items.get(row.id());
                if(item==null)continue;
                if(requested.containsKey(item.id)&&!granted.contains(item.id)){denied=true;continue;}
                if(!row.key().equals(OcrIndex.key(item)))continue;
                if(!OcrAccess.lookupStamp(context,item,row.stamp())){denied=true;continue;}
                emit.accept(row);
            }
        }
    }

    static long[] revokedIds(AppDatabase library,OcrMatches pinned,CancellationSignal stop){
        if(pinned.ids.length==0)return pinned.ids;
        var context=library.appContext();
        if(!OcrIndex.exists(context))return pinned.ids;
        var index=OcrIndex.existing(context);
        if(!index.generation().equals(pinned.generation))return pinned.ids;
        var filter=new Filter(library,stop);
        var denied=new FeatureSearch.Ids();
        for(int at=0;at<pinned.ids.length;at+=PAGE){
            stop.throwIfCanceled();
            long[] ids=Arrays.copyOfRange(pinned.ids,at,Math.min(at+PAGE,pinned.ids.length));
            var entries=index.entries(ids);
            var valid=new HashSet<Long>();
            filter.page(new ArrayList<>(entries.values()), entry -> {
                if(entry.version()==pinned.version(entry.id()))valid.add(entry.id());
            });
            for(long id:ids)if(!valid.contains(id))denied.add(id);
        }
        return Arrays.copyOf(denied.ids,denied.n);
    }

    static long[] invalid(Context context,long[] ids){
        AppDatabase library=AppDatabase.get(context);
        var index=OcrIndex.existing(context);
        var entries=index.entries(ids);
        var invalid=new FeatureSearch.Ids();
        for(long id:ids){
            var item=library.getMedia(id);
            if(item!=null&&item.offline)continue;
            try {
                var entry=entries.get(id);
                if(entry!=null&&item!=null&&entry.key().equals(OcrIndex.key(item))
                        &&entry.stamp().equals(OcrAccess.check(context,item).stamp()))continue;
            }catch(IOException ignored){}
            invalid.add(id);
        }
        return Arrays.copyOf(invalid.ids,invalid.n);
    }
}
