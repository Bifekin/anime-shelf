package com.animeshelf.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.util.Base64;
import android.util.JsonReader;
import android.util.JsonWriter;
import java.io.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Optional, portable WD and PixAI scores. Imported scores need a verified media identity. */
final class ModelRecommendationArchive {
    static final String FLAG="hasModelRecommendations", PAYLOAD="modelRecommendations";
    static final String PENDING="restored-score:";
    private static final String COLUMNS="media_id,model,uri,bytes,modified,width,height,digest,scores";

    static boolean available(SQLiteDatabase db){
        if(!BuildConfig.AUTO_TAG)return false;
        try(Cursor cursor=db.rawQuery("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name IN (?,?)",
                new String[]{AssistEngine.WD.table,AssistEngine.PIXAI.table})){
            return cursor.moveToFirst()&&cursor.getInt(0)==2;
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
    private static String portableRows(AssistEngine engine){
        return " FROM "+engine.table+" w JOIN media m ON m.id=w.media_id WHERE m.deleted=0 AND m.is_video=0"
                +" AND w.model='"+engine.id+"' AND (("+AssistStore.revision(engine)+") OR w.uri='"+PENDING+"')"
                +" AND length(w.digest)=64 AND w.digest NOT GLOB '*[^0-9a-f]*'";
    }

    static void write(SQLiteDatabase db,JsonWriter writer)throws IOException{
        writer.name(PAYLOAD).beginObject();
        for(AssistEngine engine:AssistEngine.values()){
            writer.name(engine.id).beginArray();
            try(Cursor rows=db.rawQuery("SELECT w.media_id,w.digest,w.scores"+portableRows(engine),null)){
                while(rows.moveToNext()){
                    writer.beginArray().value(rows.getLong(0)).value(rows.getString(1))
                            .value(Base64.encodeToString(rows.getBlob(2),Base64.NO_WRAP)).endArray();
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

    static int read(SQLiteDatabase stage,JsonReader reader)throws IOException{
        AssistStore.installScores(stage);
        Set<String> seen=new HashSet<>();
        int count=0;
        reader.beginObject();
        while(reader.hasNext()){
            String name=reader.nextName();
            if(!seen.add(name))throw new IOException("备份包含重复的模型数据");
            AssistEngine engine=AssistEngine.byId(name);
            if(engine==null){reader.skipValue();continue;}
            reader.beginArray();
            while(reader.hasNext()){
                reader.beginArray();
                long id=reader.nextLong();
                String digest=reader.nextString(),encoded=reader.nextString();
                reader.endArray();
                int maxEncoded=4*((engine.outputs+3)/3);
                if(id<=0||!validDigest(digest)||encoded.length()>maxEncoded)
                    throw new IOException("模型推荐标签记录无效");
                byte[] scores;
                try{scores=Base64.decode(encoded,Base64.NO_WRAP);}catch(IllegalArgumentException invalid){
                    throw new IOException("模型推荐标签记录无法读取",invalid);
                }
                if(AssistStore.unpack(scores,engine.outputs)==null)throw new IOException("模型推荐标签分数无效");
                ContentValues row=new ContentValues();
                row.put("media_id",id);row.put("model",engine.id);row.put("uri",PENDING);
                row.put("bytes",0);row.put("modified",0);row.put("width",0);row.put("height",0);
                row.put("digest",digest);row.put("scores",scores);
                stage.insertOrThrow(engine.table,null,row);
                count++;
            }
            reader.endArray();
        }
        reader.endObject();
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
        SQLiteDatabase db=library.getWritableDatabase();
        byte[] buffer=new byte[128*1024];
        String wd=AssistEngine.WD.table,pixai=AssistEngine.PIXAI.table,pending="'"+PENDING+"'";
        // At most one read per image even when both models have a pending result.
        String sql="SELECT m.id,m.uri,m.size,m.date_modified,m.width,m.height,w.digest,p.digest,("+AutoTagStore.LIVE+") FROM ("
                +"SELECT * FROM (SELECT media_id FROM "+wd+" WHERE uri="+pending+" AND media_id>? ORDER BY media_id LIMIT 48)"
                +" UNION SELECT * FROM (SELECT media_id FROM "+pixai+" WHERE uri="+pending+" AND media_id>? ORDER BY media_id LIMIT 48)) waiting"
                +" JOIN media m ON m.id=waiting.media_id"
                +" LEFT JOIN "+wd+" w ON w.media_id=m.id AND w.uri="+pending
                +" LEFT JOIN "+pixai+" p ON p.media_id=m.id AND p.uri="+pending
                +" ORDER BY waiting.media_id LIMIT 48";
        long last=0;
        while(!stopped.getAsBoolean()){
            List<Pending> page=new ArrayList<>();
            try(Cursor rows=db.rawQuery(sql,new String[]{""+last,""+last})){
                while(rows.moveToNext())page.add(new Pending(rows.getLong(0),rows.getString(1),rows.getLong(2),
                        rows.getLong(3),rows.getInt(4),rows.getInt(5),rows.getString(6),rows.getString(7),rows.getInt(8)!=0));
            }
            if(page.isEmpty())break;
            for(Pending row:page){
                last=row.id();
                if(stopped.getAsBoolean())return;
                if(!row.live())continue;
                String actual;
                try{actual=StorageAccess.hash(context,Uri.parse(row.uri()),stopped,buffer);}
                catch(IOException|SecurityException unavailable){continue;}
                if(actual==null||stopped.getAsBoolean())return;
                reconnectScore(db,AssistEngine.WD,row,row.wd(),actual);
                reconnectScore(db,AssistEngine.PIXAI,row,row.pixai(),actual);
            }
        }
    }

    private static void reconnectScore(SQLiteDatabase db,AssistEngine engine,Pending row,String expected,String actual){
        if(expected==null)return;
        String condition="media_id=? AND uri=? AND digest=? AND EXISTS(SELECT 1 FROM media m WHERE m.id=?"
                +" AND m.uri=? AND COALESCE(m.size,0)=CAST(? AS INTEGER) AND COALESCE(m.date_modified,0)=CAST(? AS INTEGER)"
                +" AND COALESCE(m.width,0)=CAST(? AS INTEGER) AND COALESCE(m.height,0)=CAST(? AS INTEGER) AND "+AutoTagStore.LIVE+")";
        String[] args={""+row.id(),PENDING,expected,""+row.id(),row.uri(),""+row.bytes(),""+row.modified(),
                ""+row.width(),""+row.height()};
        if(!actual.equals(expected)){db.delete(engine.table,condition,args);return;}
        ContentValues values=new ContentValues();
        values.put("uri",row.uri());values.put("bytes",row.bytes());values.put("modified",row.modified());
        values.put("width",row.width());values.put("height",row.height());
        db.update(engine.table,values,condition,args);
    }

    private record Pending(long id,String uri,long bytes,long modified,int width,int height,String wd,String pixai,boolean live) {}
    private static boolean validDigest(String digest){return digest!=null&&digest.matches("[0-9a-f]{64}");}

}
