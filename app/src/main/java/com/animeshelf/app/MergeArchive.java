package com.animeshelf.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Base64;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.exifinterface.media.ExifInterface;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Receipts are historical data. Queue entries and execution authority never come from backups. */
final class MergeArchive {
    static final int MAX_BYTES=384*1024;
    static void install(SQLiteDatabase sql){
        sql.execSQL("CREATE TABLE IF NOT EXISTS merge_payload(hash TEXT PRIMARY KEY,size INTEGER NOT NULL,data TEXT NOT NULL)");
        sql.execSQL("CREATE TABLE IF NOT EXISTS merge_receipt(unit TEXT NOT NULL,keeper INTEGER NOT NULL REFERENCES media(id) ON DELETE CASCADE,"
                +"donor INTEGER NOT NULL,hash TEXT NOT NULL,info TEXT NOT NULL,seal TEXT NOT NULL,created INTEGER NOT NULL,outcome TEXT NOT NULL,PRIMARY KEY(unit,donor))");
        sql.execSQL("CREATE INDEX IF NOT EXISTS receipt_keeper ON merge_receipt(keeper,created)");
        sql.execSQL("CREATE INDEX IF NOT EXISTS receipt_hash ON merge_receipt(hash)");
        sql.execSQL("CREATE TRIGGER IF NOT EXISTS receipt_gc AFTER DELETE ON merge_receipt BEGIN DELETE FROM merge_payload WHERE hash=OLD.hash "
                +"AND NOT EXISTS(SELECT 1 FROM merge_receipt WHERE hash=OLD.hash); END");
    }
    static String hash(String value)throws Exception{
        return StorageAccess.hash(value.getBytes(StandardCharsets.UTF_8));
    }
    private static JSONArray rows(SQLiteDatabase sql,String query,long id)throws Exception{
        JSONArray result=new JSONArray();
        try(Cursor c=sql.rawQuery(query,new String[]{String.valueOf(id)})){
            while(c.moveToNext()){
                JSONObject item=new JSONObject();
                for(int n=0;n<c.getColumnCount();n++)if(!c.isNull(n))item.put(c.getColumnName(n),c.getString(n));
                result.put(item);
                if(result.length()>2048)throw new IOException("单图标注过多，暂不回收");
            }
        }
        return result;
    }
    static JSONObject annotations(SQLiteDatabase sql,long id)throws Exception{
        return new JSONObject()
                .put("media",rows(sql,"SELECT favorite,rating FROM media WHERE id=?",id))
                .put("tags",rows(sql,"SELECT t.tag_id,g.name,t.source,t.confidence,t.confirmed FROM media_tags t JOIN tags g ON g.id=t.tag_id WHERE t.media_id=? ORDER BY t.tag_id",id))
                .put("albums",rows(sql,"SELECT x.album_id,a.name FROM album_items x JOIN albums a ON a.id=x.album_id WHERE x.media_id=? AND a.is_smart=0 ORDER BY x.album_id",id))
                .put("origin",rows(sql,"SELECT * FROM media_origin WHERE media_id=?",id));
    }

    record Source(JSONObject info,byte[] xmp){}
    static Source capture(FileOperations files,Models.MediaItem item,JSONObject frozen,Set<Long> excluded)throws Exception{
        SQLiteDatabase sql=files.db.getReadableDatabase();
        JSONObject metadata=annotations(sql,item.id);
        if(!hash(metadata.toString()).equals(frozen.getString("meta")))throw new IOException("标注或来源已变化，请重新预检");
        StorageAccess.Ref xmp=MediaMetadataMerger.checkXmp(files,item);
        byte[] bytes=new byte[0];
        if(xmp!=null){
            try(InputStream input=files.input(xmp);ByteArrayOutputStream output=new ByteArrayOutputStream()){
                byte[] buffer=new byte[8192];
                for(int count;(count=input.read(buffer))!=-1;){
                    if(output.size()+count>MAX_BYTES)throw new IOException("XMP 过大，保留原件");
                    output.write(buffer,0,count);
                }
                bytes=output.toByteArray();
            }
        }
        String digest=StorageAccess.hash(bytes);
        if(!frozen.getString("xmp").equals(xmp==null?"":digest))throw new IOException("XMP 内容已变化");
        var ai=MediaDetails.extractAiParams(files.context,item);
        String raw=ai==null?"":ai.rawParameters;
        JSONObject extra=new JSONObject();
        if("image/jpeg".equals(item.mime)||"image/png".equals(item.mime)||"image/webp".equals(item.mime)){
            try(InputStream in=files.input(files.directories.get(files.storage.directory(item)).named(item.name))){
                ExifInterface exif=new ExifInterface(in);
                for(String field:new String[]{"Artist","Copyright","ImageDescription","UserComment","Software","Make","Model","DateTimeOriginal","Xmp"})
                    extra.put(field,exif.getAttribute(field));
            }
        }
        JSONObject info=new JSONObject().put("version",1).put("name",item.name).put("path",item.path).put("uri",item.uri)
                .put("sha256",frozen.getString("sha")).put("xmp",frozen.getString("xmp"))
                .put("annotations",metadata).put("archiveOnlyTags",new JSONArray(excluded))
                .put("oldStack",rows(sql,"SELECT x.stack_id,x.sort_order,x.role,s.cover_media_id FROM media_stack_items x JOIN media_stacks s ON s.id=x.stack_id WHERE media_id=?",item.id))
                .put("sourceUrls",new JSONArray(new LinkedHashSet<>(AiMetadataParser.extractSourceUrls(item.name,item.path,raw))))
                .put("ai",raw).put("exif",extra);
        if(info.toString().getBytes(StandardCharsets.UTF_8).length>MAX_BYTES)throw new IOException("单图原始信息过大，保留原件");
        return new Source(info,bytes);
    }
    static void save(SQLiteDatabase sql,String unit,long keeper,long donor,Source source)throws Exception{
        String raw=StorageAccess.hash(source.xmp);
        String info=source.info.toString();
        sql.execSQL("INSERT OR IGNORE INTO merge_payload VALUES(?,?,?)",new Object[]{raw,source.xmp.length,Base64.encodeToString(source.xmp,Base64.NO_WRAP)});
        sql.execSQL("INSERT INTO merge_receipt VALUES(?,?,?,?,?,?,?,?)",new Object[]{unit,keeper,donor,raw,info,
                hash(unit+"|"+keeper+"|"+donor+"|"+raw+"|"+info),System.currentTimeMillis(),"已融合，等待回收"});
        verified(sql,unit,keeper,donor);
    }
    static JSONObject verified(SQLiteDatabase sql,String unit,long keeper,long donor)throws Exception{
        try(Cursor c=sql.rawQuery("SELECT r.hash,r.info,r.seal,p.size,p.data FROM merge_receipt r JOIN merge_payload p ON p.hash=r.hash"
                +" WHERE r.unit=? AND r.keeper=? AND r.donor=?",new String[]{unit,""+keeper,""+donor})){
            if(!c.moveToFirst())throw new IOException("合并履历或原始附件缺失");
            String raw=c.getString(0),info=c.getString(1);
            byte[] data=Base64.decode(c.getString(4),Base64.DEFAULT);
            if(data.length!=c.getInt(3)||!StorageAccess.hash(data).equals(raw)
                    ||!hash(unit+"|"+keeper+"|"+donor+"|"+raw+"|"+info).equals(c.getString(2)))
                throw new IOException("合并来源校验不通过");
            return new JSONObject(info);
        }
    }
    static void validate(SQLiteDatabase sql,Set<String> tables)throws Exception{
        if(tables.contains("merge_receipt")!=tables.contains("merge_payload"))throw new IOException("备份缺少合并来源或附件");
        if(!tables.contains("merge_receipt"))return;
        try(Cursor c=sql.rawQuery("SELECT unit,keeper,donor FROM merge_receipt",null)){
            while(c.moveToNext())verified(sql,c.getString(0),c.getLong(1),c.getLong(2));
        }
    }
    static void attach(Activity a,ViewGroup card,long id){
        TaskUi.worker.execute(()->{
            SQLiteDatabase db=AppDatabase.get(a).getReadableDatabase();
            long count=android.database.DatabaseUtils.longForQuery(db,"SELECT count(*) FROM merge_receipt WHERE keeper=?",new String[]{""+id});
            if(count>0)a.runOnUiThread(()->{
                if(a.isDestroyed()||!card.isAttachedToWindow())return;
                var button=RuleControls.style(a,Ui.button(a,"合并来源 · "+count));
                button.setOnClickListener(v->detail(a,id,0,count));
                card.addView(button);
            });
        });
    }
    private static void detail(Activity a,long id,int offset,long count){
        TaskUi.loadRead(a,"读取合并来源",()->{
            SQLiteDatabase db=AppDatabase.get(a).getReadableDatabase();
            try(Cursor c=db.rawQuery("SELECT r.unit,r.donor,r.outcome,p.data FROM merge_receipt r JOIN merge_payload p ON p.hash=r.hash "
                    +"WHERE keeper=? ORDER BY created DESC,unit,donor LIMIT 1 OFFSET ?",new String[]{""+id,""+offset})){
                if(!c.moveToFirst())throw new IOException("合并来源不存在");
                JSONObject info=verified(db,c.getString(0),id,c.getLong(1));
                return info.getString("name")+" · "+c.getString(2)+"\n"+info.optString("path")+"\n出处链接 "+info.getJSONArray("sourceUrls")
                        +"\n继承记录中的分数来自供体，未重新识别。\n"+info.toString(2)
                        +"\n原始 XMP\n"+new String(Base64.decode(c.getString(3),Base64.DEFAULT),StandardCharsets.UTF_8);
            }
        },message->{
            TextView text=Ui.muted(a,message);
            text.setTextIsSelectable(true);
            int p=Ui.dp(a,16);text.setPadding(p,p,p,p);
            ScrollView scroll=new ScrollView(a);scroll.addView(text);
            var dialog=new AlertDialog.Builder(a).setTitle("合并来源 "+(offset+1)+" / "+count).setView(scroll).setPositiveButton("关闭",null);
            if(offset+1<count)dialog.setNeutralButton("下一份",(d,i)->detail(a,id,offset+1,count));
            if(offset>0)dialog.setNegativeButton("上一份",(d,i)->detail(a,id,offset-1,count));
            dialog.show();
        });
    }
}
