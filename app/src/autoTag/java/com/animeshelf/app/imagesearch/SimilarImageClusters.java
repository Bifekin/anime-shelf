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
import com.animeshelf.app.VectorSimd;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Builds one membership per image and publishes complete runs without blocking result readers. */
public final class SimilarImageClusters {
    private static final int BATCH=1024;
    private static final String FEATURES=" WHERE m.id=e.media_id"
            +" AND "+ImageSearchIndex.MATCH+" AND "+AutoTagStore.LIVE+" AND e.summary IS NOT NULL";
    public record Status(int compared,ImageSearchIndex.Coverage coverage) {}
    public record Progress(int compared,int total,boolean saving) {}
    private record Membership(long mediaId,long leaderId) {}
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
        query.sort="modified";
        query.categoryCover=false;
        return query;
    }

    public Status status(){
        return new Status(index.visibleSimilarCount(),index.coverage(scope));
    }

    // The persistent run must survive visibility changes. Both readers visit media IDs in
    // ascending order, so progress can skip hidden and pending rows with a single cursor.
    private static final class RunProgress {
        final long[] hidden;
        final int total;
        int nextHidden, compared, visible;

        RunProgress(long[] hidden,int total){
            this.hidden=hidden;
            this.total=total;
        }

        void record(long id){
            compared++;
            while(nextHidden<hidden.length&&hidden[nextHidden]<id)nextHidden++;
            if(nextHidden==hidden.length||hidden[nextHidden]!=id)visible++;
        }

        Progress snapshot(boolean saving){
            return new Progress(visible,Math.max(total,visible),saving);
        }
    }

    public void refresh(BooleanSupplier stopped,Consumer<Progress> progress)throws Exception{
        refresh(stopped,progress,true);
    }

    public void refresh(BooleanSupplier stopped,Consumer<Progress> progress,boolean allowMmap)throws Exception{
        long epoch=FileJobs.epoch(context);
        for(int attempt=0;attempt<2;attempt++){
            check(stopped,epoch);
            removeInactive(stopped,epoch);
            long revision=index.revisionNumber();
            try{
                buildRun(stopped,progress,allowMmap&&attempt==0,epoch,revision);
                return;
            }catch(VectorSimd.InvalidCache|SeriesFeatureReader.StaleSnapshot invalid){
                ImageSearchVectorCache.markDirty();
                check(stopped,epoch);
                if(attempt!=0)throw invalid;
                // removeInactive() discards the partial run before the SQLite retry.
            }catch(IndexChanged changed){
                // Discard all partially staged groups and rebuild once from the current database.
                check(stopped,epoch);
                if(attempt!=0)throw changed;
            }
        }
    }

    private static final class IndexChanged extends java.io.IOException {
        IndexChanged(){this(null);}
        IndexChanged(Throwable cause){super("图库索引正在变化，请在扫描或补建完成后重新查找",cause);}
    }

    // The grouping algorithm changed. The six-block feature index did not.
    private static final String STAMP_KEY="similar_series_v3";
    private static final String REVIEW_STAMP="similar_series_v2";
    private static final String LEGACY_STAMP="similar_series_v1";
    private record Previous(String run,int size,long revision) {}

    private long stackRevision(){
        try(Cursor r=db().rawQuery("SELECT value FROM library_settings WHERE key='stack_rev'",null)){
            return r.moveToFirst()?r.getLong(0):0;
        }
    }

    // The receipt is disposable. A restore, a different library, old algorithm or
    // stack edit always falls back to a new grouping, never to another library's IDs.
    private Previous previous(String key,long stacks,long revision){
        if(revision<0)return null;
        try(Cursor r=db().rawQuery("SELECT active_run,compared,(SELECT value FROM library_settings WHERE key=?)"
                +" FROM similar_image_state WHERE id=1",new String[]{key})){
            if(!r.moveToFirst()||r.isNull(2))return null;
            String prefix=index.databaseId()+"/"+r.getString(0)+"/"+stacks+"/";
            String stamp=r.getString(2);
            if(!stamp.startsWith(prefix))return null;
            long old=Long.parseLong(stamp.substring(prefix.length()));
            int size=r.getInt(1);
            if(old<0||revision<old||revision-old>Math.min(2048,Math.max(1,size/10)))return null;
            return new Previous(r.getString(0),size,old);
        }catch(NumberFormatException ignored){return null;}
    }

    private void buildRun(BooleanSupplier stopped,Consumer<Progress> progress,boolean allowMmap,
                          long epoch,long revision)throws Exception{
        long ceiling=index.ceiling(),stacks=stackRevision();
        RunProgress counts=new RunProgress(index.hiddenSearchIds(),index.coverage(scope).ready());
        progress.accept(counts.snapshot(false));
        check(stopped,epoch);
        Previous prior=allowMmap?previous(STAMP_KEY,stacks,revision):null;
        if(prior!=null&&prior.revision==revision){
            long saved=android.database.DatabaseUtils.longForQuery(db(),
                    "SELECT count(*) FROM similar_image_members WHERE run=?",new String[]{prior.run});
            if(saved==prior.size&&index.visibleSimilarCount()==counts.total){
                progress.accept(new Progress(counts.total,counts.total,true));
                check(stopped,epoch);
                if(index.revisionNumber()!=revision||stacks!=stackRevision())throw new IndexChanged();
                return;
            }
            prior=null;
        }
        String run=UUID.randomUUID().toString();
        ImageSearchVectorCache.CacheSnapshot snapshot=allowMmap
                ?ImageSearchVectorCache.openSnapshot(context,index,stopped):null;
        check(stopped,epoch);
        SeriesFeatureReader inputs=new SeriesFeatureReader(snapshot);
        File spool=new File(context.getCacheDir(),"similar-groups-"+run+".bin");
        int capacity=Math.max(32,counts.total+counts.hidden.length);
        long[] ids=new long[capacity],previous=prior==null?null:new long[capacity];
        long[] leaders;
        try(SeriesMatcher matcher=new SeriesMatcher(spool,capacity)){
            long after=0;
            int retained=0;
            String select="SELECT "+inputs.columns()+(prior==null?"":",old.leader")
                    +" FROM image_search_features e CROSS JOIN media m"
                    +(prior==null?"":" LEFT JOIN similar_image_members old ON old.media_id=e.media_id AND old.run=?")
                    +FEATURES
                    +" AND e.media_id>? AND e.media_id<=? AND e.digest IS NOT NULL"
                    +" ORDER BY e.media_id LIMIT "+BATCH;
            while(true){
                check(stopped,epoch);
                long last=after;
                String start=Long.toString(after),end=Long.toString(ceiling);
                String[] args=prior==null?new String[]{start,end}:new String[]{prior.run,start,end};
                try(Cursor rows=db().rawQuery(select,args)){
                    while(rows.moveToNext()){
                        check(stopped,epoch);
                        after=rows.getLong(0);
                        if(!inputs.add(rows,matcher))continue;
                        int pos=counts.compared;
                        if(pos>=ids.length){
                            ids=Arrays.copyOf(ids,pos*2);
                            if(previous!=null)previous=Arrays.copyOf(previous,ids.length);
                        }
                        ids[pos]=after;
                        if(previous!=null){
                            long leader=rows.getLong(rows.getColumnCount()-1);
                            previous[pos]=leader;
                            if(leader>0)retained++;
                        }
                        counts.record(after);
                    }
                }
                if(last==after)break;
                progress.accept(new Progress(counts.visible/3,counts.total,false));
            }
            check(stopped,epoch);
            // Each new feature increments the revision at least once. A replacement,
            // deletion or metadata edit therefore invalidates the append-only proof.
            if(prior!=null&&retained==prior.size&&counts.compared-retained==revision-prior.revision)
                previous=Arrays.copyOf(previous,counts.compared);
            else previous=null;
            leaders=matcher.finish(stopped,n->{
                int total=Math.max(counts.total,counts.visible);
                int completed=(int)((long)counts.visible*n/Math.max(1,counts.compared));
                progress.accept(new Progress((counts.visible+2*completed)/3,total,false));
            },previous);
            // A large affected group may require a full comparison of the loaded features.
            if(matcher.rebuiltForReview())previous=null;
        }catch(java.io.InterruptedIOException cancelled){
            throw new InterruptedException();
        }finally{spool.delete();}
        check(stopped,epoch);
        if(leaders.length!=counts.compared)throw new java.io.IOException("分组结果不完整，请重试");
        if(stacks!=stackRevision())throw new IndexChanged();
        List<SeriesIgnoreHistory.Change> ignored=previous==null
                ?SeriesIgnoreHistory.prepare(db(),stopped):List.of();
        progress.accept(counts.snapshot(true));
        List<Membership> batch=new ArrayList<>(BATCH);
        try{
            for(int i=0;i<counts.compared;i++){
                batch.add(new Membership(ids[i],leaders[i]));
                if(batch.size()==BATCH||i+1==counts.compared){
                    stage(run,batch,stopped,epoch,revision);
                    batch.clear();
                }
            }
        }catch(android.database.sqlite.SQLiteConstraintException stale){
            throw new IndexChanged(stale);
        }
        // A forced refresh (e.g. a failed mmap read) must not revive a group that
        // the upgrade retained. Reuse only verifiable, unchanged library revisions.
        Previous source=previous==null?previous(STAMP_KEY,stacks,revision):null;
        if(previous==null&&source==null)source=previous(REVIEW_STAMP,stacks,revision);
        if(previous==null&&source==null)source=previous(LEGACY_STAMP,stacks,revision);
        List<SeriesIgnoreHistory.Split> splits=source!=null&&source.revision==revision&&source.size==counts.compared
                ?SeriesIgnoreHistory.pureSplits(db(),source.run,run,stopped):List.of();
        synchronized(SidecarManager.LOCK){
            check(stopped,epoch);
            SQLiteDatabase sql=db();
            sql.beginTransactionNonExclusive();
            try{
                if(index.revisionNumber()!=revision||stacks!=stackRevision())throw new IndexChanged();
                if(source!=null){
                    SeriesIgnoreHistory.keepIgnored(sql,splits,source.run,run,stopped);
                    sql.delete("library_settings","key IN (?,?)",new String[]{LEGACY_STAMP,REVIEW_STAMP});
                }
                SeriesIgnoreHistory.apply(sql,ignored,stopped);
                check(stopped,epoch);
                sql.execSQL("INSERT OR REPLACE INTO similar_image_state(id,active_run,compared) VALUES(1,?,?)",
                        new Object[]{run,counts.compared});
                sql.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",
                        new Object[]{STAMP_KEY,index.databaseId()+"/"+run+"/"+stacks+"/"+revision});
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
        }
    }

    private void check(BooleanSupplier stopped,long epoch)throws InterruptedException{
        if(stopped.getAsBoolean()||Thread.currentThread().isInterrupted()||FileJobs.epoch(context)!=epoch)
            throw new InterruptedException();
    }

    private void stage(String run,List<Membership> batch,BooleanSupplier stopped,long epoch,long revision)throws InterruptedException,IndexChanged{
        check(stopped,epoch);
        if(batch.isEmpty())return;
        SQLiteDatabase db=db();
        db.beginTransactionNonExclusive();
        try(SQLiteStatement insert=db.compileStatement(
                "INSERT INTO similar_image_members(run,media_id,leader) VALUES(?,?,?)")){
            if(index.revisionNumber()!=revision)throw new IndexChanged();
            for(Membership member:batch){
                insert.bindString(1,run);
                insert.bindLong(2,member.mediaId);
                insert.bindLong(3,member.leaderId);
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
