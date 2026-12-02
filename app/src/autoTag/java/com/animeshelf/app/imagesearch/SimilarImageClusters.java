package com.animeshelf.app.imagesearch;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteStatement;
import com.animeshelf.app.AppDatabase;
import com.animeshelf.app.AutoTagStore;
import com.animeshelf.app.FileJobs;
import com.animeshelf.app.ImageSearchIndex;
import com.animeshelf.app.LibraryQuery;
import com.animeshelf.app.MediaSections;
import com.animeshelf.app.SidecarManager;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Builds one membership per image and publishes complete runs without blocking result readers. */
public final class SimilarImageClusters {
    private static final int BATCH=128;
    private static final String FEATURES=" FROM image_search_features e CROSS JOIN media m WHERE m.id=e.media_id"
            +" AND "+ImageSearchIndex.MATCH+" AND "+AutoTagStore.LIVE+" AND e.summary IS NOT NULL";
    public record Status(int compared,ImageSearchIndex.Coverage coverage) {}
    public record Progress(int compared,int total,boolean saving) {}
    private record Membership(SimilarImageMatcher.Image image,SimilarImageMatcher.Leader leader) {}
    private final Context context;
    private final ImageSearchIndex index;
    private final LibraryQuery scope=new LibraryQuery();

    public SimilarImageClusters(Context context){
        this.context=context.getApplicationContext();
        index=new ImageSearchIndex(AppDatabase.get(context));
    }

    private SQLiteDatabase db(){return index.library.getWritableDatabase();}

    public static LibraryQuery groupQuery(long leader){
        LibraryQuery query=new LibraryQuery();
        query.mode="similarImages";
        query.id=leader;
        query.categoryCover=false;
        return query;
    }

    public static LibraryQuery gridQuery(){
        LibraryQuery query=new LibraryQuery();
        query.mode="similarClusters";
        query.grouping=MediaSections.SIMILAR_GROUPS;
        query.sort=MediaSections.SIMILAR_GROUPS;
        query.categoryCover=false;
        return query;
    }

    public Status status(){
        int compared=scalar("SELECT COALESCE((SELECT compared FROM similar_image_state WHERE id=1),0)");
        return new Status(compared,index.coverage(scope));
    }

    private int scalar(String sql){
        try(SQLiteStatement statement=db().compileStatement(sql)){return (int)statement.simpleQueryForLong();}
    }

    public void refresh(BooleanSupplier stopped,Consumer<Progress> progress)throws Exception{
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

    public void removeLegacyPairs(){
        try{
            // Run off the UI thread. Dropping the child first avoids cascading old pair rows.
            db().execSQL("DROP TABLE IF EXISTS similar_image_pairs");
            db().execSQL("DROP TABLE IF EXISTS similar_image_checked");
        }catch(SQLiteException ignored){/* The old results are already unused. */}
    }
}
