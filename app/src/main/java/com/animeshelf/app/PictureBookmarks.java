package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import com.animeshelf.app.hidden.HiddenPrefs;
import com.animeshelf.app.hidden.HiddenSql;
import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;

/** One ordered collection of image identities. Neither model choices nor XMP are part of it. */
final class PictureBookmarks {
    static final String FILTER="pictureBookmarks", ORDER="bookmarked", TITLE="图片书签";
    static final int MENU=169;
    private static final int PAGE=240;
    private PictureBookmarks(){}

    static LibraryQuery query(){
        var q=new LibraryQuery();
        q.filter=FILTER;
        q.sort=ORDER;
        q.grouping="none";
        return q;
    }
    static boolean page(LibraryQuery q){return q!=null&&FILTER.equals(q.filter);}

    private static String live(boolean allowHidden){
        return LibraryQuery.visibleMedia("all")+" AND m.is_video=0"
                +(allowHidden?HiddenSql.visibilityClause("m","all"):" AND m.hidden=0")
                +HiddenSql.notPending("m");
    }
    private static final String MEDIA_JOIN=" CROSS JOIN media m ON m.id=b.media_id";
    private static final String SOURCE="picture_bookmarks b"+MEDIA_JOIN;
    // The ordinary page can stream the existing (added_at,id) index. Explicit
    // stack folding and non-bookmark sorts retain the gallery's normal plan.
    static String orderedPage(String columns,String where,boolean ascending){
        String dir=ascending?" ASC":" DESC";
        // The membership subquery can otherwise convince SQLite to walk the
        // unique media_id index and sort every matching image before LIMIT.
        return "SELECT "+columns+" FROM picture_bookmarks b INDEXED BY picture_bookmark_time"
                +MEDIA_JOIN+" WHERE ("+where+") ORDER BY b.added_at"+dir+",b.id"+dir;
    }
    private record Visible(int count,long newest,String cover,String restricted) {}

    // Only this collection pays for a grant check. A partial MediaStore grant can
    // change while keeping the same permission flags. Never infer it from cached counts.
    private static Visible visible(AppDatabase db,android.os.CancellationSignal cancel){
        return visible(db,cancel,true);
    }

    private static Visible visible(AppDatabase db,android.os.CancellationSignal cancel,boolean summarize){
        if(cancel==null)cancel=new android.os.CancellationSignal();
        var access=new IntegrityLibraryAccess(db.appContext());
        var sql=db.getReadableDatabase();
        String direct=access.directImagesSql();
        if(direct!=null){
            // The check is per request and has no persistent or shared grant cache.
            // Fall back for the entire collection if any URI needs a provider or path check.
            try(var c=sql.rawQuery("SELECT 1 FROM "+SOURCE+" WHERE NOT "+direct+" LIMIT 1",null,cancel)){
                if(!c.moveToFirst()){
                    String guard=" AND "+direct;
                    if(!summarize)return new Visible(0,0,null,guard);
                    String scope=live(true)+guard;
                    String summary="SELECT count(*),max(b.id),("+orderedPage("m.uri",scope,false)
                            +" LIMIT 1) FROM "+SOURCE+" WHERE "+scope;
                    try(var totals=sql.rawQuery(summary,null,cancel)){
                        totals.moveToFirst();
                        return new Visible(totals.getInt(0),totals.getLong(1),totals.getString(2),guard);
                    }
                }
            }
        }
        var blocked=new StringJoiner(",");
        int count=0;
        long newest=0,coverTime=Long.MIN_VALUE,before=0;
        String cover=null;
        // A single wide CursorWindow can repeatedly replay the prefix of a
        // large collection. Seek by the unique bookmark ID instead. Check the
        // real timestamp for the cover, including out-of-order restored rows.
        record Entry(long media,String uri,long id,long added) {}
        var page=new ArrayList<Entry>(PAGE);
        var allowed=new HashMap<Long,Entry>();
        String select="SELECT m.id,m.uri,b.id,b.added_at FROM "+SOURCE+" WHERE "+live(true);
        String order=" ORDER BY b.id DESC LIMIT "+PAGE;
        boolean first=true;
        do{
            cancel.throwIfCanceled();
            page.clear();allowed.clear();
            try(var c=db.getReadableDatabase().rawQuery(select+(first?"":" AND b.id<?")+order,
                    first?null:new String[]{Long.toString(before)},cancel)){
                while(c.moveToNext()){
                    var item=new Entry(c.getLong(0),c.getString(1),c.getLong(2),c.getLong(3));
                    page.add(item);
                    if(access.accept(item.media,item.uri,false))allowed.put(item.media,item);
                    before=item.id;
                }
            }
            first=false;
            access.filter(allowed,cancel);
            for(Entry item:page){
                if(!allowed.containsKey(item.media)){blocked.add(Long.toString(item.media));continue;}
                newest=Math.max(newest,item.id);
                if(cover==null||item.added>coverTime){cover=item.uri;coverTime=item.added;}
                count++;
            }
        }while(page.size()==PAGE);
        return new Visible(count,newest,cover,count==0?" AND 0":blocked.length()==0?"":" AND m.id NOT IN("+blocked+")");
    }

    static String restricted(AppDatabase db,android.os.CancellationSignal cancel){
        return db==null?"":visible(db,cancel,false).restricted;
    }

    static Bookmarks.Card card(AppDatabase db){
        var active=visible(db,null);
        return new Bookmarks.Card(new Bookmarks.Row(-1,TITLE,query()),active.count,active.cover);
    }

    record Scope(FileTaskMedia.Stamp stamp,boolean allowHidden,long libraryRevision){
        void verify(Context context)throws IOException{
            if(!stamp.current(context)||libraryRevision>=0&&LibrarySchema.readLibraryRevision(
                    AppDatabase.get(context).getReadableDatabase())!=libraryRevision)throw new IOException("图库或可见范围已变化，请重新选择");
        }
    }
    static Scope scope(Context c){return new Scope(FileTaskMedia.stamp(c),HiddenPrefs.showHiddenInApp(),-1);}
    static Scope selection(AppDatabase db){
        var stamp=FileTaskMedia.stamp(db.appContext());
        return new Scope(stamp,HiddenPrefs.showHiddenInApp(),LibrarySchema.readLibraryRevision(db.getReadableDatabase()));
    }
    static Scope reviewScope(Context c){return new Scope(FileTaskMedia.stamp(c),false,-1);}
    record Proof(String uri,long size,long modified){
        static Proof of(Models.MediaItem m){return new Proof(m.uri,m.size,m.dateModified);}
    }
    static Map<Long,Proof> proofs(Collection<Models.MediaItem> items){
        Map<Long,Proof> result=new LinkedHashMap<>();
        for(var item:items)result.putIfAbsent(item.id,Proof.of(item));
        return result;
    }
    record Result(int changed,int existing,int skipped){
        String message(boolean add){
            String start=add?"已加入 "+changed+" 张"+(existing==0?"":"，"+existing+" 张已存在")
                    :"已移除 "+changed+" 个图片书签";
            return start+(skipped==0?"":"，跳过 "+skipped+" 张不可用或已变化的图片");
        }
    }
    static boolean contains(AppDatabase db,long id){
        try(var c=db.getReadableDatabase().rawQuery("SELECT 1 FROM "+SOURCE+" WHERE b.media_id=? AND "+live(true),
                new String[]{Long.toString(id)})){return c.moveToFirst();}
    }
    static Map<Long,Proof> eligible(AppDatabase db,Scope scope,List<Long> ids,Map<Long,Proof> expected)throws IOException{
        scope.verify(db.appContext());
        var guard=new IntegrityLibraryAccess(db.appContext());
        var result=new LinkedHashMap<Long,Proof>();
        var signal=new android.os.CancellationSignal();
        for(int start=0;start<ids.size();start+=PAGE){
            var part=ids.subList(start,Math.min(start+PAGE,ids.size()));
            try(var c=db.getReadableDatabase().rawQuery("SELECT m.id,m.uri,m.size,m.date_modified FROM media m WHERE "
                    +live(scope.allowHidden)+" AND m.id IN("+BulkMetadataEdit.marks(part.size())+") ORDER BY m.id",
                    StackRepository.args(part))){
                while(c.moveToNext()){
                    long id=c.getLong(0);
                    var proof=new Proof(c.getString(1),c.getLong(2),c.getLong(3));
                    if(expected!=null&&!proof.equals(expected.get(id)))continue;
                    if(guard.accept(id,proof.uri,false))result.put(id,proof);
                }
            }
            guard.filter(result,signal);
        }
        scope.verify(db.appContext());
        return result;
    }

    static Result apply(AppDatabase db,Scope scope,List<Long> ids,Map<Long,Proof> expected,boolean add)throws Exception{
        Context context=db.appContext();
        int written=0,eligible=0;
        List<Long> selection=new ArrayList<>(new LinkedHashSet<>(ids));
        var allowed=eligible(db,scope,selection,expected);
        synchronized(SidecarManager.LOCK){
            scope.verify(context);
            ShuffleGrant.require(context,ids);
            SQLiteDatabase sql=db.getWritableDatabase();
            sql.beginTransactionNonExclusive();
            try{
                scope.verify(context);
                long now=System.currentTimeMillis();
                if(add)now=Math.max(now,android.database.DatabaseUtils.longForQuery(sql,
                        "SELECT COALESCE(MAX(added_at),0) FROM picture_bookmarks",null));
                for(int start=0;start<selection.size();start+=PAGE){
                    var part=selection.subList(start,Math.min(start+PAGE,selection.size()));
                    List<Long> valid=new ArrayList<>(part.size());
                    try(var c=sql.rawQuery("SELECT m.id,m.uri,m.size,m.date_modified FROM media m WHERE "
                            +live(scope.allowHidden)+" AND m.id IN("+BulkMetadataEdit.marks(part.size())+") ORDER BY m.id",
                            StackRepository.args(part))){
                        while(c.moveToNext()){
                            long id=c.getLong(0);
                            if(!new Proof(c.getString(1),c.getLong(2),c.getLong(3)).equals(allowed.get(id)))continue;
                            valid.add(id);
                        }
                    }
                    if(valid.isEmpty())continue;
                    eligible+=valid.size();
                    String marks=BulkMetadataEdit.marks(valid.size());
                    if(add){
                        sql.execSQL("INSERT OR IGNORE INTO picture_bookmarks(media_id,added_at) SELECT id,"+now
                                +" FROM media WHERE id IN("+marks+") ORDER BY id",valid.toArray());
                        written+=(int)android.database.DatabaseUtils.longForQuery(sql,"SELECT changes()",null);
                    }else written+=sql.delete("picture_bookmarks","media_id IN("+marks+")",StackRepository.args(valid));
                }
                scope.verify(context);
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
        }
        return new Result(written,add?eligible-written:0,selection.size()-(add?eligible:written));
    }

    record Clear(int count,long newest,long revision,String restricted){}
    static Clear snapshot(AppDatabase db){
        var active=visible(db,null);
        return new Clear(active.count,active.newest,LibrarySchema.readLibraryRevision(db.getReadableDatabase()),active.restricted);
    }
    static int clear(AppDatabase db,Scope scope,Clear approved)throws IOException{
        synchronized(SidecarManager.LOCK){
            SQLiteDatabase sql=db.getWritableDatabase();
            sql.beginTransactionNonExclusive();
            try{
                scope.verify(db.appContext());
                if(!approved.equals(snapshot(db)))throw new IOException("图片书签已变化，请重新确认");
                int deleted=sql.delete("picture_bookmarks","id IN(SELECT b.id FROM "+SOURCE+" WHERE "+live(true)+approved.restricted+")",null);
                if(deleted!=approved.count)throw new IOException("可见范围已变化，请重新确认");
                scope.verify(db.appContext());
                sql.setTransactionSuccessful();
                return deleted;
            }finally{sql.endTransaction();}
        }
    }
    static void confirmClear(Activity a,Runnable reload){
        Scope scope=scope(a);
        var db=AppDatabase.get(a);
        TaskUi.loadRead(a,TITLE,()->snapshot(db),preview->{
            if(preview.count==0){Ui.toast(a,"暂无可清空的图片书签");return;}
            Ui.confirmDanger(a,"清空图片书签","移除全部 "+preview.count+" 个当前可见的图片书签，包含筛选外图片。"
                    +"原图、标注、收藏、其他集合书签和暂不可见的书签都保留。",()->
                    TaskUi.load(a,TITLE,()->clear(db,scope,preview),n->{
                        Bookmarks.changed(a);Ui.toast(a,"已移除 "+n+" 个图片书签");reload.run();
                    }));
        });
    }

    static void submit(Activity a,Scope scope,List<Long> ids,Map<Long,Proof> expected,boolean add,Consumer<Result> done){
        Context app=a.getApplicationContext();
        TaskUi.quickWriteWorker.execute(()->{
            try{
                Result result=apply(AppDatabase.get(app),scope,ids,expected,add);
                a.runOnUiThread(()->{
                    if(result.changed>0)Bookmarks.changed(a);
                    if(!a.isDestroyed()&&!a.isFinishing()&&scope.stamp.current(a)){
                        if(done!=null)done.accept(result);
                        Ui.toast(a,result.message(add));
                    }
                });
            }catch(Exception error){
                a.runOnUiThread(()->{if(!a.isDestroyed()&&!a.isFinishing())Ui.toast(a,"图片书签未更新，"+SidecarManager.message(error));});
            }
        });
    }
}
