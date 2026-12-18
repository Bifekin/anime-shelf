package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.util.JsonReader;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Optional model scores stored natively in v4 SQLite snapshots. Imported scores need a verified media identity. */
final class ModelRecommendationArchive {
    static final String FLAG="hasModelRecommendations";
    static final String PENDING="restored-score:";
    private static final String COLUMNS="media_id,model,uri,bytes,modified,width,height,digest,scores";
    private static final Set<String> EXPECTED_COLUMNS=Set.of(COLUMNS.split(","));
    // Through schema 34, a score-enabled V4 archive always included both tables, even if one was empty.
    // These identifiers describe the input format only. Never register the retired engine at runtime.
    private static final int LAST_DUAL_MODEL_SCHEMA=34;
    private static final String LEGACY_TABLE="assist_pixai_scores";
    private static final String LEGACY_ID="pixai-v1-71b78283-rgb1008-v1";
    private static final int LEGACY_OUTPUTS=30877;
    private static final int PROGRESS_STEP=256;
    private static final int RECONNECT_BATCH=64;
    private static final int RECONNECT_THREADS=4;
    private static final int HASH_BUFFER_BYTES=128*1024;

    static boolean available(SQLiteDatabase db){
        String[] tables=Arrays.stream(AssistEngine.values()).map(engine->engine.table).toArray(String[]::new);
        try(Cursor cursor=db.rawQuery("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name IN ("
                +BulkMetadataEdit.marks(tables.length)+")",tables)){
            return cursor.moveToFirst()&&cursor.getInt(0)==tables.length;
        }
    }

    static boolean hasData(SQLiteDatabase db){
        if(!available(db))return false;
        for(AssistEngine engine:AssistEngine.values()){
            try(Cursor row=db.rawQuery("SELECT 1"+portableRows(engine,"main")+" LIMIT 1",null)){
                if(row.moveToFirst())return true;
            }
        }
        return false;
    }

    /** Returns {estimatedBytes, recordCount} across all local model recommendation tables. */
    static long[] cacheStats(SQLiteDatabase db){
        if(db==null)return new long[]{0L,0L};
        long bytes=0L, count=0L;
        for(AssistEngine engine:AssistEngine.values()){
            boolean exists;
            try(Cursor table=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",
                    new String[]{engine.table})){
                exists=table.moveToFirst();
            }catch(Exception ignored){
                exists=false;
            }
            if(!exists)continue;
            try(Cursor row=db.rawQuery(
                    "SELECT COUNT(*),COALESCE(SUM(COALESCE(length(scores),0)+COALESCE(length(digest),0)),0) FROM "+engine.table,
                    null)){
                if(row.moveToFirst()){
                    count+=row.getLong(0);
                    bytes+=row.getLong(1);
                }
            }catch(Exception ignored){}
        }
        return new long[]{bytes,count};
    }

    static String portableRows(AssistEngine engine,String sourceSchema){
        String prefix=sourceSchema==null||sourceSchema.isEmpty()?"":sourceSchema+".";
        return " FROM "+prefix+engine.table+" w JOIN "+prefix+"media m ON m.id=w.media_id WHERE m.deleted=0 AND m.is_video=0"
                +" AND w.model='"+engine.id+"' AND (("+AssistStore.revision(engine)+") OR w.uri='"+PENDING+"')"
                +" AND length(w.digest)=64 AND w.digest NOT GLOB '*[^0-9a-f]*' AND w.scores IS NOT NULL";
    }

    static void copyToPortable(SQLiteDatabase db,String alias){
        for(AssistEngine engine:AssistEngine.values()){
            db.execSQL("INSERT INTO "+alias+"."+engine.table+"("+COLUMNS+")"
                    +" SELECT w.media_id,w.model,'"+PENDING+"',0,0,0,0,w.digest,w.scores"
                    +portableRows(engine,"main"));
        }
    }

    static boolean advertised(Context context,Uri uri)throws IOException{
        try(InputStream in=context.getContentResolver().openInputStream(uri)){
            if(in==null)throw new IOException("无法打开备份");
            try(ZipInputStream zip=new ZipInputStream(in)){
                for(ZipEntry entry;(entry=zip.getNextEntry())!=null;){
                    if(!LibraryBackup.MANIFEST.equals(entry.getName()))continue;
                    JsonReader reader=new JsonReader(new InputStreamReader(zip,StandardCharsets.UTF_8));
                    reader.beginObject();
                    while(reader.hasNext()){
                        String name=reader.nextName();
                        if(FLAG.equals(name))return reader.nextBoolean();
                        reader.skipValue();
                    }
                    return false;
                }
                throw new IOException("备份缺少清单文件");
            }
        }
    }

    static Set<String> tables(int schema,boolean advertised){
        if(!advertised)return Set.of();
        if(schema<=LAST_DUAL_MODEL_SCHEMA)return Set.of(AssistEngine.HARUKA.table,LEGACY_TABLE);
        Set<String> tables=new HashSet<>();
        for(AssistEngine engine:AssistEngine.values())tables.add(engine.table);
        return tables;
    }

    /** Validate the archive's schema before deciding which scores are usable by the current app. */
    static int validateStaged(SQLiteDatabase stage,int schema,Set<String> expected,Set<String> present,
            boolean importScores,TaskUi.Progress progress)throws Exception{
        if(expected.isEmpty())return 0;
        if(stage.getVersion()!=schema||!present.containsAll(expected))throw new IOException("模型推荐标签备份不完整");
        for(String table:expected)validateColumns(stage,table);
        if(!importScores)return 0;

        int count=0;
        Inflater inflater=new Inflater();
        try{
            for(AssistEngine engine:AssistEngine.values()){
                if(!expected.contains(engine.table))continue;
                count+=validateScores(stage,engine.table,engine.id,engine.outputs,progress,inflater);
                stage.execSQL("UPDATE "+engine.table+" SET uri=?,bytes=0,modified=0,width=0,height=0 WHERE uri<>?",
                        new Object[]{PENDING,PENDING});
            }
            if(expected.contains(LEGACY_TABLE)){
                // Validate the old payload without counting, selecting, restoring or reconnecting it.
                validateScores(stage,LEGACY_TABLE,LEGACY_ID,LEGACY_OUTPUTS,progress,inflater);
            }
        }finally{
            inflater.end();
        }
        return count;
    }

    private static void validateColumns(SQLiteDatabase stage,String table)throws IOException{
        Set<String> columns=new HashSet<>();
        try(Cursor info=stage.rawQuery("PRAGMA table_info("+table+")",null)){
            while(info.moveToNext()){
                String name=info.getString(1);
                String type=switch(name){
                    case "model","uri","digest"->"TEXT";
                    case "scores"->"BLOB";
                    default->"INTEGER";
                };
                if(!type.equalsIgnoreCase(info.getString(2))||info.getInt(5)!=("media_id".equals(name)?1:0))
                    throw new IOException("模型推荐标签表结构无效");
                columns.add(name);
            }
        }
        if(!columns.equals(EXPECTED_COLUMNS))throw new IOException("模型推荐标签表结构无效");
    }

    private static int validateScores(SQLiteDatabase stage,String table,String id,int outputs,
            TaskUi.Progress progress,Inflater inflater)throws Exception{
        FolderMigration.check(progress);
        try(Cursor invalid=stage.rawQuery("SELECT 1 FROM "+table
                +" WHERE media_id<=0 OR model IS NULL OR model<>? OR typeof(digest)<>'text' OR length(digest)<>64"
                +" OR digest GLOB '*[^0-9a-f]*' OR typeof(scores)<>'blob' OR length(scores)>"+(outputs+1)+" LIMIT 1",
                new String[]{id})){
            if(invalid.moveToFirst())throw new IOException("模型推荐标签记录无效");
        }
        int count=0;
        byte[] rawBuffer=new byte[outputs];
        try(Cursor rows=stage.rawQuery("SELECT scores FROM "+table,null)){
            while(rows.moveToNext()){
                FolderMigration.check(progress);
                byte[] scores=rows.getBlob(0);
                if(!AssistStore.unpackInto(scores,rawBuffer,inflater)||(scores[0]==1&&inflater.getRemaining()!=0))
                    throw new IOException("模型推荐标签分数无效");
                if(++count%PROGRESS_STEP==0&&progress!=null)progress.set("正在校验模型推荐数据："+count);
            }
        }
        return count;
    }

    static void restore(SQLiteDatabase db){
        // Only migration rows checked against the physical file can attach immediately.
        // Other rows are reconnected by a scan using the model's original content digest.
        for(AssistEngine engine:AssistEngine.values()){
            db.execSQL("INSERT INTO "+engine.table+"("+COLUMNS+")"
                    +" SELECT m.id,w.model,CASE WHEN m.offline=0 AND m.hash=w.digest THEN m.uri ELSE ? END,"
                    +" COALESCE(m.size,0),COALESCE(m.date_modified,0),COALESCE(m.width,0),COALESCE(m.height,0),w.digest,w.scores"
                    +" FROM restored."+engine.table+" w JOIN media m ON m.id=w.media_id WHERE m.is_video=0",
                    new Object[]{PENDING});
        }
    }

    static void reconnect(Context context,AppDatabase library,BooleanSupplier stopped)throws Exception{
        reconnect(context,library,stopped,null);
    }

    static void reconnect(Context context,AppDatabase library,BooleanSupplier stopped,TaskUi.Progress progress)throws Exception{
        SQLiteDatabase db=library.getWritableDatabase();
        AssistEngine[] engines=AssistEngine.values();String pending="'"+PENDING+"'";
        String sql=pendingPage(engines,pending);
        String where=" WHERE media_id=? AND uri=? AND digest=? AND EXISTS(SELECT 1 FROM media m WHERE m.id=?"
                +" AND m.uri=? AND COALESCE(m.size,0)=? AND COALESCE(m.date_modified,0)=?"
                +" AND COALESCE(m.width,0)=? AND COALESCE(m.height,0)=? AND "+AutoTagStore.LIVE+")";
        SQLiteStatement[] updates=new SQLiteStatement[engines.length];
        SQLiteStatement[] deletes=new SQLiteStatement[engines.length];
        AtomicInteger seq=new AtomicInteger(1);
        ExecutorService pool=Executors.newFixedThreadPool(RECONNECT_THREADS,runnable->{
            Thread thread=new Thread(runnable,"model-reconnect-"+seq.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        });
        ThreadLocal<byte[]> buffers=ThreadLocal.withInitial(()->new byte[HASH_BUFFER_BYTES]);
        try{
            for(int i=0;i<engines.length;i++){
                updates[i]=db.compileStatement("UPDATE "+engines[i].table
                        +" SET uri=?,bytes=?,modified=?,width=?,height=?"+where);
                deletes[i]=db.compileStatement("DELETE FROM "+engines[i].table+where);
            }
            long last=0;
            int processed=0;
            List<ResolvedPending> resolved=new ArrayList<>(RECONNECT_BATCH);
            while(!isStopped(stopped,progress)){
                List<Pending> page=new ArrayList<>(RECONNECT_BATCH);
                String[] args=new String[engines.length];Arrays.fill(args,""+last);
                try(Cursor rows=db.rawQuery(sql,args)){
                    while(rows.moveToNext()){
                        String[] digests=new String[engines.length];for(int i=0;i<digests.length;i++)digests[i]=rows.getString(7+i);
                        page.add(new Pending(rows.getLong(0),rows.getString(1),rows.getLong(2),rows.getLong(3),
                                rows.getInt(4),rows.getInt(5),rows.getInt(6)!=0,digests));
                    }
                }
                if(page.isEmpty())break;
                last=page.get(page.size()-1).id();
                List<Pending> liveRows=new ArrayList<>(page.size());
                for(Pending row:page)if(row.live())liveRows.add(row);
                if(liveRows.isEmpty())continue;
                resolved.clear();
                boolean interrupted=hashReconnectBatch(context,liveRows,resolved,stopped,progress,pool,buffers);
                if(!resolved.isEmpty()){
                    commitReconnectBatch(db,engines,updates,deletes,resolved);
                    processed+=resolved.size();
                    if(progress!=null){
                        progress.set("正在重新关联模型推荐数据："+processed);
                    }
                }
                if(interrupted)return;
            }
        }finally{
            pool.shutdownNow();
            buffers.remove();
            closeStatements(updates);
            closeStatements(deletes);
        }
    }

    private static String pendingPage(AssistEngine[] engines,String pending){
        if(engines.length==1){
            return "SELECT m.id,m.uri,m.size,m.date_modified,m.width,m.height,("+AutoTagStore.LIVE+"),w.digest"
                    +" FROM "+engines[0].table+" w JOIN media m ON m.id=w.media_id"
                    +" WHERE w.uri="+pending+" AND w.media_id>? ORDER BY w.media_id LIMIT "+RECONNECT_BATCH;
        }
        // At most one read per image, even when several models have pending results.
        StringBuilder columns=new StringBuilder(),joins=new StringBuilder();StringJoiner waiting=new StringJoiner(" UNION ");
        for(int i=0;i<engines.length;i++){
            String table=engines[i].table,alias="score"+i;
            columns.append(',').append(alias).append(".digest");
            joins.append(" LEFT JOIN ").append(table).append(' ').append(alias).append(" ON ").append(alias)
                    .append(".media_id=m.id AND ").append(alias).append(".uri=").append(pending);
            waiting.add("SELECT * FROM (SELECT media_id FROM "+table+" WHERE uri="+pending+" AND media_id>? ORDER BY media_id LIMIT "+RECONNECT_BATCH+")");
        }
        return "SELECT m.id,m.uri,m.size,m.date_modified,m.width,m.height,("+AutoTagStore.LIVE+")"+columns
                +" FROM ("+waiting+") waiting JOIN media m ON m.id=waiting.media_id"+joins+" ORDER BY waiting.media_id LIMIT "+RECONNECT_BATCH;
    }

    private static boolean hashReconnectBatch(Context context,List<Pending> liveRows,List<ResolvedPending> out,
            BooleanSupplier stopped,TaskUi.Progress progress,ExecutorService pool,ThreadLocal<byte[]> buffers)throws Exception{
        if(liveRows.size()==1){
            if(isStopped(stopped,progress))return true;
            Pending row=liveRows.get(0);
            try{
                String actual=StorageAccess.hash(context,Uri.parse(row.uri()),()->isStopped(stopped,progress),buffers.get());
                if(actual==null||isStopped(stopped,progress))return true;
                out.add(new ResolvedPending(row,actual));
            }catch(IOException|SecurityException unavailable){}
            return false;
        }
        List<Future<String>> futures=new ArrayList<>(liveRows.size());
        for(Pending row:liveRows){
            Callable<String> task=()->{
                if(isStopped(stopped,progress))return null;
                try{
                    return StorageAccess.hash(context,Uri.parse(row.uri()),()->isStopped(stopped,progress),buffers.get());
                }catch(IOException|SecurityException unavailable){
                    return "";
                }
            };
            futures.add(pool.submit(task));
        }
        boolean interrupted=false;
        try{
            for(int i=0;i<liveRows.size();i++){
                if(isStopped(stopped,progress)){
                    interrupted=true;
                    cancelAll(futures);
                    break;
                }
                String actual=futures.get(i).get();
                if(actual==null||isStopped(stopped,progress)){
                    interrupted=true;
                    cancelAll(futures);
                    break;
                }
                if(!actual.isEmpty())out.add(new ResolvedPending(liveRows.get(i),actual));
            }
        }catch(InterruptedException e){
            cancelAll(futures);
            Thread.currentThread().interrupt();
            interrupted=true;
        }catch(ExecutionException e){
            cancelAll(futures);
            Throwable cause=e.getCause();
            if(cause instanceof Exception ex)throw ex;
            if(cause instanceof Error err)throw err;
            throw new IOException(cause);
        }
        return interrupted;
    }

    private static void cancelAll(List<Future<String>> futures){
        for(Future<String> future:futures)future.cancel(true);
    }

    private static boolean isStopped(BooleanSupplier stopped,TaskUi.Progress progress){
        return (stopped!=null&&stopped.getAsBoolean())||(progress!=null&&progress.cancelled)||Thread.currentThread().isInterrupted();
    }

    private static void commitReconnectBatch(SQLiteDatabase db,AssistEngine[] engines,
            SQLiteStatement[] updates,SQLiteStatement[] deletes,List<ResolvedPending> batch){
        db.beginTransactionNonExclusive();
        try{
            for(ResolvedPending item:batch){
                Pending row=item.row();
                String actual=item.actual();
                for(int i=0;i<engines.length;i++){
                    String expected=row.digests()[i];
                    if(expected==null)continue;
                    if(!actual.equals(expected)){
                        SQLiteStatement del=deletes[i];
                        del.bindLong(1,row.id());
                        del.bindString(2,PENDING);
                        del.bindString(3,expected);
                        del.bindLong(4,row.id());
                        del.bindString(5,row.uri());
                        del.bindLong(6,row.bytes());
                        del.bindLong(7,row.modified());
                        del.bindLong(8,row.width());
                        del.bindLong(9,row.height());
                        del.executeUpdateDelete();
                    }else{
                        SQLiteStatement upd=updates[i];
                        upd.bindString(1,row.uri());
                        upd.bindLong(2,row.bytes());
                        upd.bindLong(3,row.modified());
                        upd.bindLong(4,row.width());
                        upd.bindLong(5,row.height());
                        upd.bindLong(6,row.id());
                        upd.bindString(7,PENDING);
                        upd.bindString(8,expected);
                        upd.bindLong(9,row.id());
                        upd.bindString(10,row.uri());
                        upd.bindLong(11,row.bytes());
                        upd.bindLong(12,row.modified());
                        upd.bindLong(13,row.width());
                        upd.bindLong(14,row.height());
                        upd.executeUpdateDelete();
                    }
                }
            }
            db.setTransactionSuccessful();
        }finally{
            db.endTransaction();
        }
    }

    private static void closeStatements(SQLiteStatement[] statements){
        for(SQLiteStatement statement:statements){
            if(statement!=null){
                try{statement.close();}catch(Exception ignored){}
            }
        }
    }

    private record Pending(long id,String uri,long bytes,long modified,int width,int height,boolean live,String[] digests) {}
    private record ResolvedPending(Pending row,String actual) {}
}
