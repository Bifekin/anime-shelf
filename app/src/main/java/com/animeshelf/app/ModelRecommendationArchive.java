package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.util.Base64;
import android.util.JsonReader;
import android.util.JsonWriter;
import java.io.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Optional model scores. Imported scores need a verified media identity. */
final class ModelRecommendationArchive {
    static final String FLAG="hasModelRecommendations", PAYLOAD="modelRecommendations";
    static final String PENDING="restored-score:";
    private static final String COLUMNS="media_id,model,uri,bytes,modified,width,height,digest,scores";
    private static final int PROGRESS_STEP=256;
    private static final int RECONNECT_BATCH=48;

    static boolean available(SQLiteDatabase db){
        if(!BuildConfig.AUTO_TAG)return false;
        String[] tables=Arrays.stream(AssistEngine.values()).map(engine->engine.table).toArray(String[]::new);
        try(Cursor cursor=db.rawQuery("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name IN ("
                +BulkMetadataEdit.marks(tables.length)+")",tables)){
            return cursor.moveToFirst()&&cursor.getInt(0)==tables.length;
        }
    }
    static boolean hasData(SQLiteDatabase db){
        if(!available(db))return false;
        for(AssistEngine engine:AssistEngine.values()){
            try(Cursor row=db.rawQuery("SELECT 1"+portableRows(engine)+" LIMIT 1",null)){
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

    private static String portableRows(AssistEngine engine){
        return " FROM "+engine.table+" w JOIN media m ON m.id=w.media_id WHERE m.deleted=0 AND m.is_video=0"
                +" AND w.model='"+engine.id+"' AND (("+AssistStore.revision(engine)+") OR w.uri='"+PENDING+"')"
                +" AND length(w.digest)=64 AND w.digest NOT GLOB '*[^0-9a-f]*'";
    }

    static void write(SQLiteDatabase db,JsonWriter writer,TaskUi.Progress progress)throws Exception{
        int written=0;
        writer.name(PAYLOAD).beginObject();
        for(AssistEngine engine:AssistEngine.values()){
            writer.name(engine.id).beginArray();
            try(Cursor rows=db.rawQuery("SELECT w.media_id,w.digest,w.scores"+portableRows(engine),null)){
                while(rows.moveToNext()){
                    FolderMigration.check(progress);
                    writer.beginArray().value(rows.getLong(0)).value(rows.getString(1))
                            .value(Base64.encodeToString(rows.getBlob(2),Base64.NO_WRAP)).endArray();
                    written++;
                    if(progress!=null&&written%PROGRESS_STEP==0){
                        progress.set("正在导出模型推荐数据："+written);
                    }
                }
            }
            writer.endArray();
        }
        writer.endObject();
    }

    static boolean advertised(Context context,Uri uri)throws IOException{
        try(InputStream in=context.getContentResolver().openInputStream(uri)){
            if(in==null)throw new IOException("无法打开备份");
            try(ZipInputStream zip=new ZipInputStream(in)){
                for(ZipEntry entry;(entry=zip.getNextEntry())!=null;){
                    if(!"library.json".equals(entry.getName()))continue;
                    JsonReader reader=new JsonReader(new InputStreamReader(zip,java.nio.charset.StandardCharsets.UTF_8));
                    reader.beginObject();
                    while(reader.hasNext()){
                        String name=reader.nextName();
                        if(FLAG.equals(name))return reader.nextBoolean();
                        if("tables".equals(name))return false;
                        reader.skipValue();
                    }
                    return false;
                }
                throw new IOException("备份缺少图库数据");
            }
        }
    }

    static int read(SQLiteDatabase stage,JsonReader reader,TaskUi.Progress progress)throws Exception{
        AssistStore.installScores(stage);
        Set<String> seen=new HashSet<>();
        int count=0;
        boolean manageTx=!stage.inTransaction();
        if(manageTx)stage.beginTransaction();
        Inflater inflater=new Inflater();
        try{
            reader.beginObject();
            while(reader.hasNext()){
                String name=reader.nextName();
                if(!seen.add(name))throw new IOException("备份包含重复的模型数据");
                AssistEngine engine=AssistEngine.byId(name);
                if(engine==null){reader.skipValue();continue;}
                int maxEncoded=4*((engine.outputs+3)/3);
                byte[] rawBuffer=new byte[engine.outputs];
                reader.beginArray();
                try(SQLiteStatement insert=stage.compileStatement(
                        "INSERT INTO "+engine.table+"("+COLUMNS+") VALUES(?,?,?,0,0,0,0,?,?)")){
                    while(reader.hasNext()){
                        FolderMigration.check(progress);
                        reader.beginArray();
                        long id=reader.nextLong();
                        String digest=reader.nextString(),encoded=reader.nextString();
                        reader.endArray();
                        if(id<=0||!validDigest(digest)||encoded.length()>maxEncoded)
                            throw new IOException("模型推荐标签记录无效");
                        byte[] scores;
                        try{scores=Base64.decode(encoded,Base64.NO_WRAP);}catch(IllegalArgumentException invalid){
                            throw new IOException("模型推荐标签记录无法读取",invalid);
                        }
                        if(!AssistStore.unpackInto(scores,rawBuffer,inflater))
                            throw new IOException("模型推荐标签分数无效");
                        insert.bindLong(1,id);
                        insert.bindString(2,engine.id);
                        insert.bindString(3,PENDING);
                        insert.bindString(4,digest);
                        insert.bindBlob(5,scores);
                        insert.executeInsert();
                        count++;
                        if(progress!=null&&count%PROGRESS_STEP==0){
                            progress.set("正在导入模型推荐数据："+count);
                        }
                    }
                }
                reader.endArray();
            }
            reader.endObject();
            if(manageTx)stage.setTransactionSuccessful();
            return count;
        }finally{
            inflater.end();
            if(manageTx)stage.endTransaction();
        }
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
        byte[] buffer=new byte[128*1024];
        AssistEngine[] engines=AssistEngine.values();String pending="'"+PENDING+"'";
        // At most one read per image, even when several models have pending results.
        StringBuilder columns=new StringBuilder(),joins=new StringBuilder();StringJoiner waiting=new StringJoiner(" UNION ");
        for(int i=0;i<engines.length;i++){
            String table=engines[i].table,alias="score"+i;
            columns.append(',').append(alias).append(".digest");
            joins.append(" LEFT JOIN ").append(table).append(' ').append(alias).append(" ON ").append(alias)
                    .append(".media_id=m.id AND ").append(alias).append(".uri=").append(pending);
            waiting.add("SELECT * FROM (SELECT media_id FROM "+table+" WHERE uri="+pending+" AND media_id>? ORDER BY media_id LIMIT "+RECONNECT_BATCH+")");
        }
        String sql="SELECT m.id,m.uri,m.size,m.date_modified,m.width,m.height,("+AutoTagStore.LIVE+")"+columns
                +" FROM ("+waiting+") waiting JOIN media m ON m.id=waiting.media_id"+joins+" ORDER BY waiting.media_id LIMIT "+RECONNECT_BATCH;
        String where=" WHERE media_id=? AND uri=? AND digest=? AND EXISTS(SELECT 1 FROM media m WHERE m.id=?"
                +" AND m.uri=? AND COALESCE(m.size,0)=? AND COALESCE(m.date_modified,0)=?"
                +" AND COALESCE(m.width,0)=? AND COALESCE(m.height,0)=? AND "+AutoTagStore.LIVE+")";
        SQLiteStatement[] updates=new SQLiteStatement[engines.length];
        SQLiteStatement[] deletes=new SQLiteStatement[engines.length];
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
                resolved.clear();
                boolean interrupted=false;
                for(Pending row:page){
                    last=row.id();
                    if(isStopped(stopped,progress)){interrupted=true;break;}
                    if(!row.live())continue;
                    String actual;
                    try{actual=StorageAccess.hash(context,Uri.parse(row.uri()),()->isStopped(stopped,progress),buffer);}
                    catch(IOException|SecurityException unavailable){continue;}
                    if(actual==null||isStopped(stopped,progress)){interrupted=true;break;}
                    resolved.add(new ResolvedPending(row,actual));
                }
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
            closeStatements(updates);
            closeStatements(deletes);
        }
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
    private static boolean validDigest(String digest){return digest!=null&&digest.matches("[0-9a-f]{64}");}

}
