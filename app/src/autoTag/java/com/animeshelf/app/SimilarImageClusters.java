package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteStatement;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Builds one membership per image and publishes complete runs without blocking result readers. */
final class SimilarImageClusters {
    static final int PAGE_SIZE=24;
    private static final int BATCH=128;
    private static final String FEATURES=" FROM image_search_features e CROSS JOIN media m WHERE m.id=e.media_id"
            +" AND "+ImageSearchIndex.MATCH+" AND "+AutoTagStore.LIVE+" AND e.summary IS NOT NULL";
    private static final String VISIBLE=" FROM similar_image_members g CROSS JOIN media m"
            +" WHERE g.run="+ImageSearchIndex.SIMILAR_RUN+" AND m.id=g.media_id"
            +" AND "+AutoTagStore.LIVE+" AND "+ImageSearchIndex.INDEXED_IMAGE;

    record Group(long leader,int count,List<Models.MediaItem> previews) {}
    record Page(List<Group> groups,int count,int page,int compared,ImageSearchIndex.Coverage coverage) {}
    record Progress(int compared,int total,boolean saving) {}
    private record Membership(SimilarImageMatcher.Image image,SimilarImageMatcher.Leader leader) {}
    private record Preview(long leader,int count,List<Long> ids) {}
    private final Context context;
    private final ImageSearchIndex index;
    private final LibraryQuery scope=new LibraryQuery();

    SimilarImageClusters(Context context){
        this.context=context.getApplicationContext();
        index=new ImageSearchIndex(AppDatabase.get(context));
    }

    private SQLiteDatabase db(){return index.library.getWritableDatabase();}

    static LibraryQuery groupQuery(long leader){
        LibraryQuery query=new LibraryQuery();
        query.mode="similarImages";
        query.id=leader;
        query.categoryCover=false;
        return query;
    }

    Page page(int requested){
        String grouped=VISIBLE+" GROUP BY g.leader HAVING COUNT(*)>=2";
        int count=scalar("SELECT COUNT(*) FROM (SELECT g.leader"+grouped+")");
        int page=Math.min(Math.max(0,requested),Math.max(0,(count-1)/PAGE_SIZE));
        List<Preview> previews=new ArrayList<>();
        List<Long> ids=new ArrayList<>();
        try(Cursor rows=db().rawQuery("SELECT g.leader,COUNT(*)"+grouped+" ORDER BY g.leader LIMIT "+PAGE_SIZE+" OFFSET ?",
                new String[]{Integer.toString(page*PAGE_SIZE)})){
            while(rows.moveToNext()){
                long leader=rows.getLong(0);
                List<Long> group=new ArrayList<>(3);
                try(Cursor members=db().rawQuery("SELECT g.media_id"+VISIBLE+" AND g.leader=?"
                        +" ORDER BY g.media_id LIMIT 3",new String[]{Long.toString(leader)})){
                    while(members.moveToNext())group.add(members.getLong(0));
                }
                ids.addAll(group);
                previews.add(new Preview(leader,rows.getInt(1),group));
            }
        }
        Map<Long,Models.MediaItem> media=new HashMap<>();
        for(Models.MediaItem item:index.media(scope,ids))media.put(item.id,item);
        List<Group> groups=new ArrayList<>(previews.size());
        for(Preview preview:previews){
            List<Models.MediaItem> available=new ArrayList<>(3);
            for(long id:preview.ids){
                Models.MediaItem item=media.get(id);
                if(item!=null)available.add(item);
            }
            if(!available.isEmpty())groups.add(new Group(preview.leader,preview.count,available));
        }
        int compared=scalar("SELECT COALESCE((SELECT compared FROM similar_image_state WHERE id=1),0)");
        return new Page(groups,count,page,compared,index.coverage(scope));
    }

    private int scalar(String sql){
        try(SQLiteStatement statement=db().compileStatement(sql)){return (int)statement.simpleQueryForLong();}
    }

    void refresh(BooleanSupplier stopped,Consumer<Progress> progress)throws Exception{
        long epoch=FileJobs.epoch(context),ceiling=index.ceiling(),after=0;
        int total=index.coverage(scope).ready(),compared=0;
        progress.accept(new Progress(0,total,false));
        String run=UUID.randomUUID().toString();
        check(stopped,epoch);
        removeInactive(stopped,epoch);
        File spool=File.createTempFile("similar-groups-",".bin",context.getCacheDir());
        try(SimilarImageMatcher matcher=new SimilarImageMatcher(spool)){
            while(true){
                check(stopped,epoch);
                List<Membership> batch=new ArrayList<>(BATCH);
                long last=after;
                try(Cursor rows=db().rawQuery("SELECT e.media_id,e.digest,substr(e.summary,1,"+SimilarImageMatcher.HEADER+"),e.dino_global,e.sscd"
                        +FEATURES+" AND e.media_id>? AND e.media_id<=? AND e.digest IS NOT NULL"
                        +" ORDER BY e.media_id LIMIT "+BATCH,new String[]{Long.toString(last),Long.toString(ceiling)})){
                    // Read a bounded page and release the cursor before saving any memberships.
                    while(rows.moveToNext()){
                        check(stopped,epoch);
                        after=rows.getLong(0);
                        byte[] header=rows.getBlob(2),dino=rows.getBlob(3),copy=rows.getBlob(4);
                        if(header==null||header.length!=SimilarImageMatcher.HEADER||dino==null||dino.length!=ImageSearchIndex.DINO_DIMS
                                ||copy==null||copy.length!=ImageSearchIndex.SSCD_DIMS)continue;
                        var image=new SimilarImageMatcher.Image(after,rows.getString(1),header,dino,copy);
                        batch.add(new Membership(image,matcher.classify(image)));
                        compared++;
                    }
                }
                if(after==last)break;
                stage(run,batch,stopped,epoch);
                progress.accept(new Progress(compared,Math.max(total,compared),false));
            }
            progress.accept(new Progress(compared,Math.max(total,compared),true));
            synchronized(SidecarManager.LOCK){
                check(stopped,epoch);
                db().execSQL("INSERT OR REPLACE INTO similar_image_state(id,active_run,compared) VALUES(1,?,?)",
                        new Object[]{run,compared});
            }
        }finally{spool.delete();}
    }

    private void check(BooleanSupplier stopped,long epoch)throws InterruptedException{
        if(stopped.getAsBoolean()||Thread.currentThread().isInterrupted()||FileJobs.epoch(context)!=epoch)
            throw new InterruptedException();
    }

    private void stage(String run,List<Membership> batch,BooleanSupplier stopped,long epoch)throws InterruptedException{
        check(stopped,epoch);
        if(batch.isEmpty())return;
        SQLiteDatabase db=db();
        db.beginTransactionNonExclusive();
        try(SQLiteStatement insert=db.compileStatement("INSERT INTO similar_image_members(run,media_id,leader)"
                +" SELECT ?,e.media_id,?"+FEATURES+" AND e.media_id=? AND e.digest=?"
                +" AND EXISTS(SELECT 1 FROM image_search_features leader WHERE leader.media_id=? AND leader.digest=? AND leader.version="+ImageSearchIndex.VERSION+")")){
            for(Membership member:batch){
                insert.bindString(1,run);
                insert.bindLong(2,member.leader.id());
                insert.bindLong(3,member.image.id());
                insert.bindString(4,member.image.digest());
                insert.bindLong(5,member.leader.id());
                insert.bindString(6,member.leader.digest());
                insert.executeInsert();
            }
            check(stopped,epoch);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }

    private void removeInactive(BooleanSupplier stopped,long epoch)throws InterruptedException{
        List<String> oldRuns=new ArrayList<>();
        try(Cursor rows=db().rawQuery("SELECT DISTINCT run FROM similar_image_members"
                +" WHERE run<>COALESCE("+ImageSearchIndex.SIMILAR_RUN+",'')",null)){
            while(rows.moveToNext())oldRuns.add(rows.getString(0));
        }
        try(SQLiteStatement delete=db().compileStatement("DELETE FROM similar_image_members WHERE rowid IN ("
                +"SELECT rowid FROM similar_image_members WHERE run=? LIMIT 512)")){
            for(String run:oldRuns){
                delete.bindString(1,run);
                do{check(stopped,epoch);}while(delete.executeUpdateDelete()==512);
            }
        }
    }

    void removeLegacyPairs(){
        try{
            // Run off the UI thread. Dropping the child first avoids cascading old pair rows.
            db().execSQL("DROP TABLE IF EXISTS similar_image_pairs");
            db().execSQL("DROP TABLE IF EXISTS similar_image_checked");
        }catch(SQLiteException ignored){/* The old results are already unused. */}
    }
}
