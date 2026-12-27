package com.animeshelf.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;

import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.hidden.HiddenStorage;
import com.animeshelf.app.security.AppLockManager;

import java.io.File;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** A frozen description of a gallery, independent of the grid's pages, ordering and selection.
 * read() and verify() run on a worker. A failed/empty settings change leaves the old round intact. */
final class ShuffleSource {
    record Rows(long[] ids,long[] stacks) {}
    private static final Set<String> FILTERS=Set.of("all","images","favorites","untagged","rated","large");
    private static final int PAGE=2048;
    private static final String VISIBLE="m.deleted=0 AND m.hidden=0 AND m.excluded=0 AND m.offline=0"
            +" AND m.is_video=0 AND m.id NOT IN (SELECT media_id FROM hidden_records)";
    // A stale stack_id cannot link otherwise unrelated pictures in the strip.
    private static final String OWNER=" LEFT JOIN media_stacks owner ON owner.id=m.stack_id AND m.stack_id>0"
            +" AND m.stack_id NOT IN (SELECT stack_id FROM stack_reconcile)"
            +" AND EXISTS(SELECT 1 FROM media_stack_items si WHERE si.media_id=m.id AND si.stack_id=m.stack_id)";
    private final Context app;
    private final AppDatabase db;
    private final LibraryQuery query;
    final ShuffleScope limits;
    private ShuffleScope.Names names=ShuffleScope.BLANK;
    private final int permissions;
    private final long visibility;
    private volatile Long epoch;
    private volatile MappingReadAccess access;
    private volatile Round round;
    private final Set<Long> unavailable=ConcurrentHashMap.newKeySet();
    private record Round(long[] ids,boolean favorites,int min) {}
    private volatile FeatureSearch features;

    static boolean supports(LibraryQuery q) {
        if(q==null || q.mode==null || q.filter==null || !FILTERS.contains(q.filter)
                || !q.stackScope.isEmpty() || q.matchedStack<0) return false;
        return switch(q.mode) {
            case "filter","folder" -> true;
            case "tag","tagGroup","album","stack" -> q.id>0;
            case "smart" -> q.id>0 || q.rule!=null && !q.rule.isBlank();
            case "globalSearch" -> q.rule!=null && !q.rule.isBlank();
            default -> false;
        };
    }

    ShuffleSource(Context context,LibraryQuery original) {
        if(!supports(original)) throw stale();
        app=context.getApplicationContext();
        db=AppDatabase.get(app);
        epoch=db.cachedFileEpoch();
        permissions=permissions();
        visibility=HiddenPrefs.visibilityRevision();
        query=LibraryQuery.parse(original.json());
        limits=ShuffleScope.NONE;
        query.sort="date";
        query.foldStacks=false;
    }

    // Publish a settings change together with its new order. Cancellation cannot replace
    // the displayed order's membership, grants or stack metadata with an unseen round.
    ShuffleSource fork() { return new ShuffleSource(this); }
    ShuffleSource scoped(ShuffleScope range){return new ShuffleSource(this,range);}
    ShuffleScope.Names names(){return names;}
    String preferenceKey(boolean home){return ShuffleSettings.key(query,home);}
    LibraryQuery entryQuery(){return LibraryQuery.parse(query.json());}
    boolean unavailable(long id) { return unavailable.contains(id); }

    // A window, a write preflight and the full-screen viewer get private failure sets.
    // Losing a speculative read must never blacklist an image in a different consumer.
    ShuffleSource window() {
        var copy=fork();
        copy.round=round;
        copy.features=features;
        return copy;
    }

    private ShuffleSource(ShuffleSource prior) {
        this(prior,prior.limits);
        names=prior.names;
    }

    private ShuffleSource(ShuffleSource prior,ShuffleScope limits) {
        this.limits=limits;
        app=prior.app;
        db=prior.db;
        query=prior.query;
        permissions=prior.permissions;
        epoch=prior.epoch;
        visibility=prior.visibility;
        access=prior.access;
    }

    boolean stackOnly() { return query.matchedStack>0 || "stack".equals(query.mode); }
    boolean favoritesOnly() { return "favorites".equals(query.filter); }

    private boolean granted(String permission) {
        return app.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED;
    }

    private int permissions() {
        if(StorageAccess.allFilesAccess()) return 4;
        if(granted(Build.VERSION.SDK_INT>=33?Manifest.permission.READ_MEDIA_IMAGES
                :Manifest.permission.READ_EXTERNAL_STORAGE)) return 2;
        return Build.VERSION.SDK_INT>=34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)?1:0;
    }

    boolean current() {
        Long bound=epoch;
        return db==AppDatabase.get(app) && (bound==null || bound.equals(db.cachedFileEpoch()))
                && !AppLockManager.needsUnlock(app) && HiddenPrefs.visibilityRevision()==visibility
                && permissions()==permissions;
    }

    private static IllegalStateException stale() {
        return new IllegalStateException("浏览范围或访问权限已变化，请重新选择");
    }

    boolean partialAccess(){return permissions==1;}

    CatalogRevision.Browse revision(CancellationSignal signal) {
        signal.throwIfCanceled();
        if(!current()) throw stale();
        if(epoch==null) epoch=db.fileEpoch();
        if(access==null) access=new MappingReadAccess(app);
        if(!access.current()) throw stale();
        var rev=CatalogRevision.browse(db.getReadableDatabase());
        if(rev.library()<0 || !current()) throw stale();
        return rev;
    }

    static final class EntryGone extends IllegalStateException {
        EntryGone(){super("原浏览范围已失效，请返回重新选择");}
    }

    private void checkScope(CancellationSignal signal) {
        String key=Long.toString(query.id);
        String sql=switch(query.mode) {
            case "album" -> "SELECT 1 FROM albums WHERE id=? AND is_smart=0";
            case "smart" -> query.id>0?"SELECT 1 FROM albums WHERE id=? AND is_smart=1":null;
            case "stack" -> "SELECT 1 FROM media_stacks WHERE id=?";
            case "tag" -> "SELECT 1 FROM tags WHERE id=?";
            case "tagGroup" -> "SELECT 1 FROM tag_groups WHERE id=?";
            case "globalSearch" -> query.rule.startsWith("live:")?null:
                    "SELECT 1 FROM global_search_media WHERE token=? LIMIT 1";
            default -> null;
        };
        if(sql!=null) {
            if("globalSearch".equals(query.mode)) key=query.rule;
            try(Cursor c=db.getReadableDatabase().rawQuery(sql,new String[]{key},signal)) {
                if(!c.moveToFirst()) throw new EntryGone();
            }
        }
    }

    private LibraryQuery worker(CancellationSignal signal) {
        var q=LibraryQuery.parse(query.json());
        q.searchSignal=signal;
        return q;
    }

    private String extra(boolean favorites,int min) {
        if(min<0 || min>5) throw new IllegalArgumentException("评分范围无效");
        return (favorites || favoritesOnly()?" AND m.favorite=1":"")+(min>0?" AND m.rating>="+min:"");
    }

    void describe(CancellationSignal signal){
        checkScope(signal);
        names=limits.describe(db,signal);
    }

    Rows read(boolean favorites,int minRating,CancellationSignal signal) {
        return read(favorites,minRating,signal,null);
    }

    // A neighbor may have disappeared while the displayed photo still qualifies
    // for undo. The viewer checks that same photo again before publishing the page.
    Rows read(boolean favorites,int minRating,CancellationSignal signal,Models.MediaItem verifiedCurrent) {
        var stamp=revision(signal);
        describe(signal);
        var q=worker(signal);
        // Compile the actual scope once. No GROUP BY cover, view sort, pager token or LIMIT on the sample.
        q.foldStacks=true;
        SmartRule.Sql scope=limits.and(db,q.where(db),false,signal);
        boolean simple=limits.empty() && "filter".equals(q.mode) && q.text.isEmpty() && q.filename.isEmpty();
        String from="album".equals(q.mode) || "tag".equals(q.mode)?"media m NOT INDEXED":GlobalSearch.mediaSource(scope);
        // Equality on favorite leaves rowid in key order, including gaps between rare favorites.
        if(simple && (favorites || favoritesOnly())) from="media m INDEXED BY idx_media_fav";
        String sql="SELECT m.id,owner.id,m.uri FROM "+from+OWNER
                +" WHERE "+VISIBLE+" AND ("+scope.where+")"+extra(favorites,minRating)
                +(stackOnly()?" AND owner.id IS NOT NULL":"");
        var data=new Candidates(app,signal,unavailable,permissions==4);
        String[] args=scope.args.toArray(new String[0]);
        if(simple) {
            // Bound the cursor even when file paths are long. A rowid seek never skips previous pages.
            trySeek(sql,args,data,signal);
        } else {
            // Expensive search/album subqueries must not be re-evaluated for each tiny permission batch.
            try(IndexWindow scan=IndexWindow.open(db,sql+" AND m.id>0 ORDER BY m.id",args,signal)) {
                data.append(scan.rows);
            }
        }
        if(q.feature!=null) q.feature.check();
        if(!stamp.equals(revision(signal))) throw stale();
        Rows next=data.finish(verifiedCurrent);
        if(next.ids.length>0) {
            features=q.feature;
            round=new Round(next.ids,favorites,minRating);
        }
        return next;
    }

    private void trySeek(String sql,String[] args,Candidates data,CancellationSignal signal) {
        var database=db.getReadableDatabase();
        String[] bindings=Arrays.copyOf(args,args.length+1);
        String page=sql+" AND m.id>? ORDER BY m.id LIMIT "+PAGE;
        while(true) {
            signal.throwIfCanceled();
            bindings[args.length]=Long.toString(data.last);
            try(Cursor rows=database.rawQuery(page,bindings,signal)) {
                if(data.append(rows)<PAGE) return;
            }
        }
    }

    private static final class Candidates {
        private final IntegrityLibraryAccess guard;
        private final CancellationSignal signal;
        private long[] ids=new long[PAGE],stacks=new long[PAGE];
        private int size,start;
        private long last;

        private final Set<Long> unavailable;
        private final String privateRoot;
        private final boolean allFiles;

        Candidates(Context context,CancellationSignal signal,Set<Long> unavailable,boolean allFiles) {
            String root=context.getApplicationInfo().dataDir.replace('\\','/');
            privateRoot=(root.startsWith("/")?"":"/")+root+"/";
            this.allFiles=allFiles;
            this.unavailable=unavailable;
            guard=new IntegrityLibraryAccess(context);
            this.signal=signal;
        }

        // File.toURI() on a phone normally produces file:/… or file:///…. For this
        // restricted spelling the encoded and decoded paths coincide. All other forms
        // go through the shared URI, permission and provider checks unchanged.
        private boolean plainLocal(String value) {
            if(value==null || !value.startsWith("file:/")) return false;
            int slash=value.startsWith("file:///")?7:5;
            if(value.length()<=slash+1 || value.charAt(slash+1)=='/'
                    || !allFiles && !value.startsWith(privateRoot,slash)) return false;
            return value.indexOf('%')<0 && value.indexOf('?')<0 && value.indexOf('#')<0
                    && value.indexOf('\\')<0 && value.indexOf('\0')<0 && value.indexOf("/..")<0
                    && value.indexOf("/./")<0 && !value.endsWith("/.");
        }

        int append(Cursor rows) {
            int scanned=0;
            while(rows.moveToNext()) {
                if((scanned++ & 127)==0) signal.throwIfCanceled();
                long id=rows.getLong(0);
                if(id<=last) throw stale();
                last=id;
                if(!unavailable.isEmpty() && unavailable.contains(id)) continue;
                String uri=rows.getString(2);
                if(!plainLocal(uri) && !guard.accept(id,uri,false)) continue;
                if(size==ids.length) {
                    ids=Arrays.copyOf(ids,size*2);
                    stacks=Arrays.copyOf(stacks,size*2);
                }
                ids[size]=id;
                stacks[size++]=rows.getLong(1);
                if(size-start==IntegrityLibrary.BATCH) flush();
            }
            flush();
            return scanned;
        }

        private void flush() {
            if(guard.hasDeferredChecks()) {
                var permitted=new HashMap<Long,Boolean>();
                for(int i=start;i<size;i++) permitted.put(ids[i],true);
                guard.filter(permitted,signal);
                int n=start;
                for(int i=start;i<size;i++) if(permitted.containsKey(ids[i])) {
                    ids[n]=ids[i];
                    stacks[n++]=stacks[i];
                }
                size=n;
            }
            start=size;
        }

        Rows finish(Models.MediaItem current) {
            int found=current==null?0:Arrays.binarySearch(ids,0,size,current.id);
            if(found>=0) return new Rows(Arrays.copyOf(ids,size),Arrays.copyOf(stacks,size));
            int at=~found;
            long[] media=Arrays.copyOf(ids,size+1),groups=Arrays.copyOf(stacks,size+1);
            System.arraycopy(ids,at,media,at+1,size-at);
            System.arraycopy(stacks,at,groups,at+1,size-at);
            media[at]=current.id;
            groups[at]=current.stackId;
            return new Rows(media,groups);
        }
    }

    // Reuse the search detail screen's point predicates. In particular, an update to the
    // metadata queue need not advance library_rev. Never re-run a full text search for a swipe.
    private SmartRule.Sql atIds(LibraryQuery q,long[] ids,Round frozen,CancellationSignal signal) {
        if(!"globalSearch".equals(q.mode) || !q.rule.startsWith("live:")) return q.whereForIds(db);
        var spec=SearchSpec.parse(q.rule.substring(5));
        var model=features;
        if(model!=null) {
            try { model.check(); }
            catch(FeatureIndex.Updating changed) {
                model=FeatureSearch.prepare(db,spec,signal,null);
                features=model;
            }
            q.feature=model;
        }
        var point=new SearchEvidence(db,spec,BrowseIndexCache.revision(db),model,frozen.ids.length);
        var bounds=point.boundsSql(signal);
        var text=point.itemTextPredicate(signal);
        List<String> args=new ArrayList<>(bounds.args);
        args.addAll(text.args);
        String matches="("+text.where+")";
        if(model!=null) {
            var selected=new StringJoiner(",");
            for(long id:ids) if(id>0 && model.hasModel(id)) selected.add(Long.toString(id));
            if(selected.length()>0) matches+=" OR m.id IN ("+selected+")";
        }
        String where="("+bounds.where+") AND ("+matches+")";
        if(!q.volume.isEmpty()) {
            where+=" AND m.volume=?";
            args.add(q.volume);
        }
        return new SmartRule.Sql(where,args);
    }

    // Even a cached preview passes through a live id, hidden state and URI permission check.
    // The one exception to the user's filter can only be the already displayed member of this round.
    Map<Long,Models.MediaItem> verify(long[] ids,boolean favorites,int minRating,ShuffleEdit edit,
                                      CancellationSignal signal) {
        var stamp=revision(signal);
        Round frozen=round;
        if(frozen==null) return Map.of();
        if(frozen.favorites!=favorites || frozen.min!=minRating) throw stale();
        checkScope(signal);
        var q=worker(signal);
        SmartRule.Sql scope=limits.and(db,atIds(q,ids,frozen,signal),true,signal);
        String condition="("+scope.where+")"+extra(favorites,minRating);
        String select="SELECT m.*,m.id=owner.cover_media_id AS stack_primary,owner.id AS actual_stack"
                +" FROM media m NOT INDEXED"+OWNER+" WHERE "+VISIBLE
                +(stackOnly()?" AND owner.id="+(q.matchedStack>0?q.matchedStack:q.id):"");
        String prefix=select+" AND ("+condition+") AND m.id IN (";
        String[] args=scope.args.toArray(new String[0]);
        Map<Long,Models.MediaItem> result=new HashMap<>();
        var guard=new IntegrityLibraryAccess(app);
        for(int start=0;start<ids.length;start+=IntegrityLibrary.BATCH) {
            signal.throwIfCanceled();
            int end=Math.min(start+IntegrityLibrary.BATCH,ids.length);
            StringJoiner wanted=new StringJoiner(",");
            boolean current=false;
            for(int i=start;i<end;i++) {
                long id=ids[i];
                if(id<=0 || Arrays.binarySearch(frozen.ids,id)<0) continue;
                wanted.add(Long.toString(id));
                current|=id==edit.id();
            }
            if(wanted.length()==0) continue;
            String[] columns=null;
            try(Cursor c=db.getReadableDatabase().rawQuery(prefix+wanted+")",args,signal)) {
                collect(c,guard,result,signal);
                if(current && !result.containsKey(edit.id()) && !unavailable(edit.id())) columns=c.getColumnNames();
            }
            if(columns!=null) {
                String point=edit.pointQuery(select,condition,columns);
                try(Cursor c=db.getReadableDatabase().rawQuery(point,args,signal)) {
                    collect(c,guard,result,signal);
                }
            }
            guard.filter(result,signal);
        }
        if(q.feature!=null) q.feature.check();
        if(round!=frozen || !stamp.equals(revision(signal))) throw stale();
        return result;
    }

    private void collect(Cursor c,IntegrityLibraryAccess guard,Map<Long,Models.MediaItem> result,
                         CancellationSignal signal) {
        var reader=new AppDatabase.MediaReader(c);
        while(c.moveToNext()) {
            signal.throwIfCanceled();
            Models.MediaItem image=reader.read();
            image.stackId=c.getLong(c.getColumnCount()-1);
            if(!guard.accept(image.id,image.uri,false)) continue;
            if(available(image)) result.put(image.id,image);
            else unavailable.add(image.id);
        }
    }

    private static boolean available(Models.MediaItem image) {
        if(HiddenStorage.isHiddenRelativePath(image.path) || HiddenStorage.isHiddenRelativePath(image.relativePath)) return false;
        if(!image.uri.startsWith("file:")) {
            if(image.uri.startsWith("content://media/")) return true;
            try { return !HiddenStorage.isHiddenLocation(new StorageAccess.Ref(Uri.parse(image.uri),null)); }
            catch(java.io.IOException | SecurityException denied) { return false; }
        }
        String path=Uri.parse(image.uri).getPath();
        if(path==null || HiddenStorage.isHiddenRelativePath(path)) return false;
        File file=new File(path);
        return file.isFile() && file.canRead();
    }
}
