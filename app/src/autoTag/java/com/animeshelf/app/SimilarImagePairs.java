package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Compares each pair once, then commits completed pages of images and matches together. */
final class SimilarImagePairs {
    static final int FILE_IDENTICAL=3, HIGH=2, SIMILAR=1, PAGE_SIZE=36;
    private static final int BATCH_SIZE=128;
    private static final String CURRENT=" FROM media m JOIN image_search_features e ON e.media_id=m.id AND "
            +ImageSearchIndex.MATCH+" WHERE "+AutoTagStore.LIVE+" AND e.summary IS NOT NULL";
    private static final String FIELDS="e.media_id,e.digest,substr(e.summary,1,144),e.dino_global,e.sscd,"
            +"e.uri,e.bytes,e.modified,e.width,e.height";
    private static final String VISIBLE=" FROM similar_image_pairs p"
            + liveEndpoint("a","left_id")+liveEndpoint("b","right_id");
    private final Context context;
    private final ImageSearchIndex index;

    record Result(Models.MediaItem left,Models.MediaItem right,int kind) {}
    record Page(List<Result> rows,long count,int page,int compared,ImageSearchIndex.Coverage coverage) {}
    private record Match(int kind,float score) {}
    private record Descriptor(long id,String digest,byte[] header,Vector semantic,Vector copy,
                              String uri,long bytes,long modified,int width,int height) {}
    private record Row(long left,long right,int kind) {}

    SimilarImagePairs(Context context) {
        this.context=context.getApplicationContext();
        index=new ImageSearchIndex(AppDatabase.get(context));
    }

    private SQLiteDatabase db() { return index.library.getWritableDatabase(); }

    private static String liveEndpoint(String alias,String endpoint) {
        String evidence="e"+alias,media="m"+alias;
        return " JOIN media "+media+" ON "+media+".id=p."+endpoint+" AND "
                +AutoTagStore.LIVE.replace("m.",media+".")
                +" JOIN image_search_features "+evidence+" ON "+evidence+".media_id="+media+".id AND "
                +ImageSearchIndex.MATCH.replace("m.",media+".").replace("e.",evidence+".")
                +" AND "+evidence+".summary IS NOT NULL";
    }

    int compared() {
        return (int)count("SELECT COUNT(*)"+CURRENT+" AND EXISTS(SELECT 1 FROM similar_image_checked c WHERE c.media_id=m.id)");
    }

    Page page(int requested) {
        long total=count("SELECT COUNT(*)"+VISIBLE);
        int page=(int)Math.min(Math.max(0,requested),Math.max(0,(total-1)/PAGE_SIZE));
        List<Row> rows=new ArrayList<>();
        LinkedHashSet<Long> ids=new LinkedHashSet<>();
        try(Cursor cursor=db().rawQuery("SELECT p.left_id,p.right_id,p.kind"+VISIBLE
                +" ORDER BY p.kind DESC,p.score DESC,p.left_id,p.right_id LIMIT "+PAGE_SIZE+" OFFSET ?",
                new String[]{Long.toString((long)page*PAGE_SIZE)})){
            while(cursor.moveToNext()){
                Row row=new Row(cursor.getLong(0),cursor.getLong(1),cursor.getInt(2));
                rows.add(row);ids.add(row.left);ids.add(row.right);
            }
        }
        Map<Long,Models.MediaItem> items=new HashMap<>();
        LibraryQuery scope=new LibraryQuery();
        for(Models.MediaItem item:index.media(scope,new ArrayList<>(ids)))items.put(item.id,item);
        List<Result> results=new ArrayList<>(rows.size());
        for(Row row:rows){
            Models.MediaItem left=items.get(row.left),right=items.get(row.right);
            if(left!=null&&right!=null)results.add(new Result(left,right,row.kind));
        }
        return new Page(results,total,page,compared(),index.coverage(scope));
    }

    private long count(String sql) {
        try(SQLiteStatement statement=db().compileStatement(sql)){return statement.simpleQueryForLong();}
    }

    void refresh(BooleanSupplier stopped,Runnable progress) throws Exception {
        long epoch=FileJobs.epoch(context);
        long ceiling=index.ceiling(),after=0;
        File pending=File.createTempFile("similar-pairs-",".bin",context.getCacheDir());
        try{
            while(true){
                check(stopped,epoch);
                List<Descriptor> batch=pending(after,ceiling);
                if(batch.isEmpty())return;
                try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(pending)))){
                    for(int i=0;i<batch.size();i++){
                        check(stopped,epoch);
                        for(int j=0;j<i;j++)compare(batch.get(i),batch.get(j),out);
                    }
                    // Checked descriptors belong to previous batches. Keep temporarily offline or
                    // excluded peers in the comparison so restoring visibility can reveal their pairs.
                    compareChecked(batch,out,stopped,epoch);
                }
                publish(batch,pending,stopped,epoch);
                after=batch.get(batch.size()-1).id;
                progress.run();
            }
        }finally{pending.delete();}
    }

    private void compareChecked(List<Descriptor> batch,DataOutputStream out,BooleanSupplier stopped,long epoch)throws Exception{
        long previous=0;
        while(true){
            long last=previous;
            try(Cursor peers=db().rawQuery("SELECT "+FIELDS+" FROM similar_image_checked c"
                    +" JOIN image_search_features e ON e.media_id=c.media_id"
                    +" WHERE c.media_id>? ORDER BY c.media_id LIMIT 256",new String[]{Long.toString(last)})){
                while(peers.moveToNext()){
                    check(stopped,epoch);
                    Descriptor target=read(peers);
                    previous=target.id;
                    for(Descriptor image:batch)compare(image,target,out);
                }
            }
            if(previous==last)return;
        }
    }

    private List<Descriptor> pending(long after,long ceiling){
        List<Descriptor> batch=new ArrayList<>(BATCH_SIZE);
        try(Cursor rows=db().rawQuery("SELECT "+FIELDS+CURRENT
                +" AND NOT EXISTS(SELECT 1 FROM similar_image_checked c WHERE c.media_id=m.id)"
                +" AND m.id>? AND m.id<=? ORDER BY m.id LIMIT "+BATCH_SIZE,
                new String[]{Long.toString(after),Long.toString(ceiling)})){
            while(rows.moveToNext())batch.add(read(rows));
        }
        return batch;
    }

    private static Descriptor read(Cursor row){
        return new Descriptor(row.getLong(0),row.getString(1),row.getBlob(2),new Vector(row.getBlob(3)),
                new Vector(row.getBlob(4)),row.getString(5),row.getLong(6),row.getLong(7),row.getInt(8),row.getInt(9));
    }

    private void check(BooleanSupplier stopped,long epoch)throws InterruptedException{
        if(stopped.getAsBoolean()||Thread.currentThread().isInterrupted()||FileJobs.epoch(context)!=epoch)
            throw new InterruptedException();
    }

    private void publish(List<Descriptor> batch,File pending,BooleanSupplier stopped,long epoch)throws Exception{
        synchronized(SidecarManager.LOCK){
            check(stopped,epoch);
            SQLiteDatabase db=db();
            db.beginTransactionNonExclusive();
            try(SQLiteStatement checked=db.compileStatement("INSERT OR IGNORE INTO similar_image_checked"
                    +" SELECT e.media_id"+CURRENT+" AND e.media_id=? AND e.digest IS ? AND e.uri=?"
                    +" AND e.bytes=? AND e.modified=? AND e.width=? AND e.height=?");
                SQLiteStatement pair=db.compileStatement("INSERT OR IGNORE INTO similar_image_pairs"
                    +" SELECT ?,?,?,? WHERE EXISTS(SELECT 1 FROM similar_image_checked WHERE media_id=?)"
                    +" AND EXISTS(SELECT 1 FROM similar_image_checked WHERE media_id=?)");
                DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(pending)))){
                for(Descriptor image:batch){
                    checked.bindLong(1,image.id);
                    if(image.digest==null)checked.bindNull(2);else checked.bindString(2,image.digest);
                    checked.bindString(3,image.uri);
                    checked.bindLong(4,image.bytes);checked.bindLong(5,image.modified);
                    checked.bindLong(6,image.width);checked.bindLong(7,image.height);
                    checked.executeInsert();
                }
                long records=pending.length()/21;
                for(long i=0;i<records;i++){
                    if(i%256==0)check(stopped,epoch);
                    long left=in.readLong(),right=in.readLong();
                    pair.bindLong(1,left);pair.bindLong(2,right);pair.bindLong(3,in.readUnsignedByte());
                    pair.bindDouble(4,in.readFloat());pair.bindLong(5,left);pair.bindLong(6,right);
                    pair.executeInsert();
                }
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }
    }

    private static void compare(Descriptor a,Descriptor b,DataOutputStream out)throws IOException{
        Match match=match(a,b);
        if(match==null)return;
        out.writeLong(Math.min(a.id,b.id));
        out.writeLong(Math.max(a.id,b.id));
        out.writeByte(match.kind);
        out.writeFloat(match.score);
    }

    private static Match match(Descriptor a,Descriptor b){
        if(a.digest!=null&&a.digest.equals(b.digest))return new Match(FILE_IDENTICAL,5);
        byte[] ah=a.header,bh=b.header;
        if(ah==null||bh==null||ah.length!=144||bh.length!=144)return null;
        if(sameRaster(ah,bh))return new Match(HIGH,4);
        float semantic=a.semantic.similarity(b.semantic,ImageSearchEngine.WHOLE_MIN_SEMANTIC);
        float copy=a.copy.similarity(b.copy,ImageSearchEngine.WHOLE_MIN_COPY);
        if(semantic==0&&copy==0)return null;
        long ap=ByteBuffer.wrap(ah).getLong(32),bp=ByteBuffer.wrap(bh).getLong(32);
        int distance=ap==0||bp==0?64:Long.bitCount(ap^bp);
        int palette=0;
        if(distance<=8)for(int i=80;i<144;i++)palette+=ah[i]*bh[i];
        var fingerprint=new VisualFingerprint.Similarity(false,distance,64,palette/(127f*127),0);
        if(!ImageSearchEngine.hasDisplayEvidence(false,fingerprint,null,semantic,copy))return null;
        return new Match(copy>=.69f?HIGH:SIMILAR,semantic*.65f+copy*.32f+Math.max(0,1-distance/32f)*.18f);
    }

    private static boolean sameRaster(byte[] a,byte[] b){
        for(int i=0;i<32;i++)if(a[i]!=b[i])return false;
        return true;
    }

    /** The uncomputed dot product is bounded by the remaining vector norms. */
    private static final class Vector {
        private static final int SPLIT=256;
        private final byte[] values;
        private final double norm,tail;
        Vector(byte[] values){
            this.values=values;
            int prefix=0,suffix=0;
            if(values!=null)for(int i=0;i<values.length;i++){
                int square=values[i]*values[i];
                if(i<SPLIT)prefix+=square;else suffix+=square;
            }
            norm=Math.sqrt(prefix+suffix);tail=Math.sqrt(suffix);
        }
        float similarity(Vector peer,float minimum){
            if(norm==0||peer.norm==0||values.length!=peer.values.length||values.length<SPLIT)return 0;
            int dot=0;
            for(int i=0;i<SPLIT;i++)dot+=values[i]*peer.values[i];
            float scale=(float)(norm*peer.norm);
            // Half of a raw integer dot product also protects the cutoff against float rounding.
            if(dot+tail*peer.tail+.5<minimum*scale)return 0;
            for(int i=SPLIT;i<values.length;i++)dot+=values[i]*peer.values[i];
            return dot/scale;
        }
    }
}
