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
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Builds one membership per image and publishes complete runs without blocking result readers. */
public final class SimilarImageClusters {
    private static final int BATCH=1024;
    private static final String FEATURES=" FROM image_search_features e CROSS JOIN media m WHERE m.id=e.media_id"
            +" AND "+ImageSearchIndex.MATCH+" AND "+AutoTagStore.LIVE+" AND e.summary IS NOT NULL";
    public record Status(int compared,ImageSearchIndex.Coverage coverage) {}
    public record Progress(int compared,int total,boolean saving) {}
    private record Membership(long mediaId,long leaderId) {}
    private record RawMappedItem(long id,long digestHi,long digestLo,
                                 byte[] header,byte[] dino,byte[] sscd,
                                 float dinoInvNorm,float sscdInvNorm,int mmapRecordOffset) {}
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
            }catch(VectorSimd.InvalidCache invalid){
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

    private void buildRun(BooleanSupplier stopped,Consumer<Progress> progress,boolean allowMmap,
                          long epoch,long revision)throws Exception{
        long ceiling=index.ceiling();
        RunProgress counts=new RunProgress(index.hiddenSearchIds(),index.coverage(scope).ready());
        progress.accept(counts.snapshot(false));
        String run=UUID.randomUUID().toString();
        check(stopped,epoch);
        ImageSearchVectorCache.CacheSnapshot snapshot=allowMmap
                ?ImageSearchVectorCache.openSnapshot(context,index,stopped)
                :null;
        File spool=new File(context.getCacheDir(),"similar-groups-"+UUID.randomUUID()+".bin");
        try{
            if(snapshot!=null&&snapshot.mapped!=null){
                refreshFromSnapshot(snapshot,run,ceiling,counts,stopped,epoch,revision,progress,spool);
            }else{
                refreshFromSqlite(run,ceiling,counts,stopped,epoch,revision,progress,spool);
            }
            progress.accept(counts.snapshot(true));
            synchronized(SidecarManager.LOCK){
                check(stopped,epoch);
                SQLiteDatabase sql=db();
                sql.beginTransactionNonExclusive();
                try{
                    if(index.revisionNumber()!=revision)throw new IndexChanged();
                    sql.execSQL("INSERT OR REPLACE INTO similar_image_state(id,active_run,compared) VALUES(1,?,?)",
                            new Object[]{run,counts.compared});
                    sql.setTransactionSuccessful();
                }finally{sql.endTransaction();}
            }
        }finally{spool.delete();}
    }

    private void refreshFromSnapshot(ImageSearchVectorCache.CacheSnapshot snapshot,String run,
                                    long ceiling,RunProgress counts,BooleanSupplier stopped,long epoch,long revision,
                                    Consumer<Progress> progress,File spool)throws Exception{
        ByteBuffer slice=snapshot.mapped.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int mainCount=snapshot.mainCount;
        long tableOffset=slice.getLong(16);
        long[] skipMainIds=snapshot.skipMainIds;
        ImageSearchVectorCache.DeltaRecord[] deltas=snapshot.deltaUpserts.clone();
        Arrays.sort(deltas,Comparator.comparingLong(r->r.id));

        int mainIdx=0, deltaIdx=0;
        List<RawMappedItem> rawBatch=new ArrayList<>(BATCH);
        List<Membership> stagedBatch=new ArrayList<>(BATCH);
        byte[][] dinoPool=new byte[BATCH][ImageSearchIndex.DINO_DIMS];
        byte[][] sscdPool=new byte[BATCH][ImageSearchIndex.SSCD_DIMS];
        byte[][] headerPool=new byte[BATCH][SimilarImageMatcher.HEADER];

        try(SimilarImageMatcher matcher=new SimilarImageMatcher(spool,snapshot.mapped)){
            while(true){
                check(stopped,epoch);
                rawBatch.clear();
                while(rawBatch.size()<BATCH&&(mainIdx<mainCount||deltaIdx<deltas.length)){
                    check(stopped,epoch);
                    // Advance mainIdx past skipped IDs
                    long nextMainId=Long.MAX_VALUE;
                    int nextMainRecOff=-1;
                    while(mainIdx<mainCount){
                        int recOff=VectorSimd.checkedRecord(slice,tableOffset,mainIdx);
                        long id=slice.getLong(recOff);
                        if(id>ceiling){
                            mainIdx=mainCount;
                            break;
                        }
                        if(skipMainIds.length>0&&Arrays.binarySearch(skipMainIds,id)>=0){
                            mainIdx++;
                            continue;
                        }
                        nextMainId=id;
                        nextMainRecOff=recOff;
                        break;
                    }
                    long nextDeltaId=Long.MAX_VALUE;
                    while(deltaIdx<deltas.length){
                        if(deltas[deltaIdx].id>ceiling){
                            deltaIdx=deltas.length;
                            break;
                        }
                        nextDeltaId=deltas[deltaIdx].id;
                        break;
                    }
                    if(nextMainId==Long.MAX_VALUE&&nextDeltaId==Long.MAX_VALUE)break;

                    if(nextMainId<=nextDeltaId){
                        mainIdx++;
                        long dHi=slice.getLong(nextMainRecOff+8);
                        long dLo=slice.getLong(nextMainRecOff+16);
                        float dinoInv=slice.getFloat(nextMainRecOff+28);
                        float sscdInv=slice.getFloat(nextMainRecOff+32);
                        int slot=rawBatch.size();
                        byte[] dino=dinoPool[slot];
                        byte[] sscd=sscdPool[slot];
                        byte[] header=headerPool[slot];
                        slice.position(nextMainRecOff+36);
                        slice.get(dino,0,ImageSearchIndex.DINO_DIMS);
                        slice.get(sscd,0,ImageSearchIndex.SSCD_DIMS);
                        slice.get(header,0,SimilarImageMatcher.HEADER);
                        rawBatch.add(new RawMappedItem(nextMainId,dHi,dLo,header,dino,sscd,dinoInv,sscdInv,nextMainRecOff));
                    }else{
                        ImageSearchVectorCache.DeltaRecord rec=deltas[deltaIdx++];
                        if(rec.summary==null||rec.summary.length<SimilarImageMatcher.HEADER
                                ||rec.dino==null||rec.dino.length!=ImageSearchIndex.DINO_DIMS
                                ||rec.sscd==null||rec.sscd.length!=ImageSearchIndex.SSCD_DIMS)continue;
                        int slot=rawBatch.size();
                        byte[] header=headerPool[slot];
                        System.arraycopy(rec.summary,0,header,0,SimilarImageMatcher.HEADER);
                        rawBatch.add(new RawMappedItem(rec.id,rec.digestHi,rec.digestLo,
                                header,rec.dino,rec.sscd,rec.dinoInvNorm,rec.sscdInvNorm,-1));
                    }
                }
                if(rawBatch.isEmpty())break;

                SimilarImageMatcher.Prepared[] prepared=prepareMappedBatch(rawBatch,stopped);
                check(stopped,epoch);
                stagedBatch.clear();
                for(SimilarImageMatcher.Prepared item:prepared){
                    check(stopped,epoch);
                    SimilarImageMatcher.Leader leader=matcher.classifyPrepared(item);
                    stagedBatch.add(new Membership(item.id,leader.id()));
                    counts.record(item.id);
                }
                try{
                    stage(run,stagedBatch,stopped,epoch,revision);
                }catch(android.database.sqlite.SQLiteConstraintException stale){
                    // Drop the entire mapped result. The SQLite retry must pass both foreign keys.
                    ImageSearchVectorCache.markDirty();
                    throw new IndexChanged(stale);
                }
                progress.accept(counts.snapshot(false));
            }
        }
    }

    private void refreshFromSqlite(String run,long ceiling,RunProgress counts,BooleanSupplier stopped,
                                  long epoch,long revision,Consumer<Progress> progress,File spool)throws Exception{
        long after=0;
        List<SimilarImageMatcher.Image> rawBatch=new ArrayList<>(BATCH);
        List<Membership> stagedBatch=new ArrayList<>(BATCH);
        try(SimilarImageMatcher matcher=new SimilarImageMatcher(spool)){
            while(true){
                check(stopped,epoch);
                rawBatch.clear();
                long last=after;
                try(Cursor rows=db().rawQuery("SELECT e.media_id,e.digest,substr(e.summary,1,"+SimilarImageMatcher.HEADER+"),e.dino_global,e.sscd"
                        +FEATURES+" AND e.media_id>? AND e.media_id<=? AND e.digest IS NOT NULL"
                        +" ORDER BY e.media_id LIMIT "+BATCH,new String[]{Long.toString(last),Long.toString(ceiling)})){
                    while(rows.moveToNext()){
                        check(stopped,epoch);
                        after=rows.getLong(0);
                        byte[] header=rows.getBlob(2),dino=rows.getBlob(3),copy=rows.getBlob(4);
                        if(header==null||header.length!=SimilarImageMatcher.HEADER||dino==null||dino.length!=ImageSearchIndex.DINO_DIMS
                                ||copy==null||copy.length!=ImageSearchIndex.SSCD_DIMS)continue;
                        rawBatch.add(new SimilarImageMatcher.Image(after,rows.getString(1),header,dino,copy));
                    }
                }
                if(after==last)break;
                if(rawBatch.isEmpty())continue;
                SimilarImageMatcher.Prepared[] prepared=SimilarImageMatcher.prepareBatch(rawBatch,ImageSearchEngine.SEARCH_POOL);
                check(stopped,epoch);
                stagedBatch.clear();
                for(SimilarImageMatcher.Prepared item:prepared){
                    check(stopped,epoch);
                    SimilarImageMatcher.Leader leader=matcher.classifyPrepared(item);
                    stagedBatch.add(new Membership(item.id,leader.id()));
                    counts.record(item.id);
                }
                stage(run,stagedBatch,stopped,epoch,revision);
                progress.accept(counts.snapshot(false));
            }
        }
    }

    private static SimilarImageMatcher.Prepared[] prepareMappedBatch(List<RawMappedItem> raw,BooleanSupplier stopped)throws InterruptedException{
        int n=raw.size();
        SimilarImageMatcher.Prepared[] out=new SimilarImageMatcher.Prepared[n];
        if(n<64){
            for(int i=0;i<n;i++){
                RawMappedItem r=raw.get(i);
                out[i]=SimilarImageMatcher.prepare(r.id,null,r.digestHi,r.digestLo,
                        r.header,r.dino,r.sscd,r.dinoInvNorm,r.sscdInvNorm,r.mmapRecordOffset);
            }
            return out;
        }
        int workers=Math.min(4,Math.max(2,(n+63)/64));
        int chunk=(n+workers-1)/workers;
        List<Future<?>> futures=new ArrayList<>(workers);
        try{
            for(int w=0;w<workers;w++){
                final int from=w*chunk, to=Math.min(n,from+chunk);
                if(from>=to)break;
                futures.add(ImageSearchEngine.SEARCH_POOL.submit(()->{
                    for(int i=from;i<to;i++){
                        if(stopped.getAsBoolean()||Thread.currentThread().isInterrupted())return;
                        RawMappedItem r=raw.get(i);
                        out[i]=SimilarImageMatcher.prepare(r.id,null,r.digestHi,r.digestLo,
                                r.header,r.dino,r.sscd,r.dinoInvNorm,r.sscdInvNorm,r.mmapRecordOffset);
                    }
                }));
            }
            for(Future<?> f:futures){
                try{f.get();}
                catch(ExecutionException e){throw new RuntimeException(e.getCause());}
            }
        }finally{
            for(Future<?> f:futures)f.cancel(true);
        }
        return out;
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
