package com.animeshelf.app;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.*;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class SourceImporter {
    final Context context;final AppDatabase db;
    public SourceImporter(Context c){context=c;db=AppDatabase.get(c);}
    public static String name(Context c,Uri u){
        try(Cursor q=c.getContentResolver().query(u,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(q!=null&&q.moveToFirst())return q.getString(0);}
        return u.getLastPathSegment()==null?"数据文件":u.getLastPathSegment();
    }
    public static Object path(Object node,String path)throws Exception{
        if(path==null||path.isEmpty())return null;
        List<Object> values=new ArrayList<>();values.add(node);
        for(String part:path.split("\\.")){
            boolean array=part.endsWith("[]");String key=array?part.substring(0,part.length()-2):part;List<Object> next=new ArrayList<>();
            for(Object current:values){
                if(!(current instanceof JSONObject))continue;Object value=((JSONObject)current).opt(key);
                if(value==null||value==JSONObject.NULL)continue;
                if(array&&value instanceof JSONArray){JSONArray a=(JSONArray)value;for(int i=0;i<a.length();i++)next.add(a.get(i));}
                else next.add(value);
            }values=next;
        }
        if(values.isEmpty())return null;if(values.size()==1)return values.get(0);return new JSONArray(values);
    }
    public static List<String> fields(JSONObject sample){
        List<String> result=new ArrayList<>();fields(sample,"",result,0);return result;
    }
    static void fields(JSONObject o,String prefix,List<String> out,int depth){
        if(depth>4)return;Iterator<String> keys=o.keys();
        while(keys.hasNext()){
            String key=keys.next(),p=prefix+key;Object v=o.opt(key);
            if(v instanceof JSONObject)fields((JSONObject)v,p+".",out,depth+1);
            else if(v instanceof JSONArray&&((JSONArray)v).length()>0&&((JSONArray)v).opt(0) instanceof JSONObject)
                fields(((JSONArray)v).optJSONObject(0),p+"[].",out,depth+1);
            else out.add(p);
        }
    }
    public JSONObject sample(Uri uri)throws Exception{
        String data=new String(StorageAccess.bytes(context.getContentResolver().openInputStream(uri),24*1024*1024),StandardCharsets.UTF_8).trim();
        if(data.startsWith("[")){JSONArray a=new JSONArray(data);return a.getJSONObject(0);}
        try{return new JSONObject(data);}catch(Exception e){return new JSONObject(data.split("\\r?\\n",2)[0]);}
    }
    public String stage(List<Uri> sources,JSONObject profile,TaskUi.Progress progress)throws Exception{
        String job=UUID.randomUUID().toString();int n=0,skipped=0;
        db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO library_settings VALUES('last_import',?)",new Object[]{job});
        StringBuilder errors=new StringBuilder();
        for(Uri uri:sources){
            progress.check();String filename=name(context,uri);progress.set("读取 "+filename);
            byte[] bytes=StorageAccess.bytes(context.getContentResolver().openInputStream(uri),24*1024*1024);
            String ext=filename.toLowerCase(Locale.ROOT);
            try{
                if(ext.endsWith(".xmp")){
                    XmpCodec.Data x=XmpCodec.read(bytes);JSONObject record=new JSONObject().put("tags",new JSONArray(x.tags));
                    if(x.rating!=null)record.put("rating",x.rating);if(x.favorite!=null)record.put("favorite",x.favorite);
                    JSONObject p=new JSONObject().put("tags","tags").put("rating","rating").put("favorite","favorite");
                    if(stageRecord(job,uri,filename,record,p))n++;else skipped++;
                }else if(ext.endsWith(".txt")){
                    JSONObject record=new JSONObject().put("tags",new String(bytes,StandardCharsets.UTF_8));
                    JSONObject p=new JSONObject(profile.toString()).put("tags","tags");
                    if(stageRecord(job,uri,filename,record,p))n++;else skipped++;
                }else{
                    String data=new String(bytes,StandardCharsets.UTF_8).trim();
                    List<JSONObject> records=new ArrayList<>();
                    if(ext.endsWith(".jsonl")){
                        try(BufferedReader reader=new BufferedReader(new StringReader(data))){String line;while((line=reader.readLine())!=null){progress.check();if(!line.trim().isEmpty())records.add(new JSONObject(line));}}
                    }else{
                        Object parsed=new JSONTokener(data).nextValue();
                        Object container=profile.optString("records").isEmpty()?parsed:path(parsed,profile.optString("records"));
                        if(container instanceof JSONArray){JSONArray a=(JSONArray)container;for(int i=0;i<a.length();i++)records.add(a.getJSONObject(i));}
                        else if(container instanceof JSONObject)records.add((JSONObject)container);
                        else throw new IOException("找不到记录列表");
                    }
                    for(JSONObject record:records){progress.check();if(stageRecord(job,uri,filename,record,profile))n++;else skipped++;}
                }
            }catch(Exception e){if(progress.cancelled)throw e;skipped++;if(errors.length()<1500)errors.append("\n").append(filename).append("：").append(SidecarManager.message(e));}
        }
        db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO library_settings VALUES('last_import',?)",new Object[]{job});
        return "已匹配 "+n+" 条记录；未匹配或归属不明确 "+skipped+" 条。\n点击“最近导入预览”查看并选择应用方式。"+errors;
    }
    boolean stageRecord(String job,Uri source,String filename,JSONObject record,JSONObject profile)throws Exception{
        Object identity=path(record,profile.optString("file"));
        String target=identity==null?filename.replaceFirst("(?i)\\.(jsonl?|txt|xmp)$",""):String.valueOf(identity);
        target=target.replace('\\','/');if(target.contains("/"))target=target.substring(target.lastIndexOf('/')+1);
        String volume="",folder="";
        try{
            String doc=DocumentsContract.getDocumentId(source);int colon=doc.indexOf(':'),slash=doc.lastIndexOf('/');
            if(colon>=0&&slash>colon){volume=doc.substring(0,colon);folder=doc.substring(colon+1,slash);}
        }catch(Exception ignored){}
        String where="deleted=0 AND (name=? OR sidecar_key LIKE ? ESCAPE '\\')";
        List<String> args=new ArrayList<>(Arrays.asList(target,"%|"+LibraryQuery.escape(target.toLowerCase(Locale.ROOT))));
        if(target.matches("\\d+")){
            where="deleted=0 AND (name=? OR (substr(name,1,?)=? AND substr(name,?+1,1) NOT BETWEEN '0' AND '9'))";
            args.clear();args.add(target);args.add(""+target.length());args.add(target);args.add(""+target.length());
        }
        if(!volume.isEmpty()){where+=" AND volume=? COLLATE NOCASE AND folder_key=?";args.add(volume);args.add(FolderUtils.normalize(folder));}
        List<Models.MediaItem> candidates=db.rawMedia("SELECT * FROM media WHERE "+where+" LIMIT 3",args.toArray(new String[0]));
        if(candidates.size()!=1)return false;
        Models.MediaItem media=candidates.get(0);
        LinkedHashSet<String> tags=new LinkedHashSet<>();addTags(tags,path(record,profile.optString("tags","tags")),profile.optString("separator","line"));
        for(String key:new String[]{"author","work"}){
            Object extra=path(record,profile.optString(key));if(extra!=null)addTags(tags,extra,"line");
        }
        JSONObject data=new JSONObject().put("tags",new JSONArray(tags));
        Object rating=path(record,profile.optString("rating"));if(rating!=null){
            double r=Double.parseDouble(String.valueOf(rating));if(!Double.isFinite(r)||r<0||r>5)throw new IOException("评分不在 0–5 之间");data.put("rating",(int)Math.round(r));
        }
        Object fav=path(record,profile.optString("favorite"));if(fav!=null){
            String f=String.valueOf(fav).toLowerCase(Locale.ROOT);if(!Arrays.asList("true","false","0","1").contains(f))throw new IOException("收藏字段必须为布尔值");
            data.put("favorite","true".equals(f)||"1".equals(f));
        }
        if(tags.isEmpty()&&!data.has("rating")&&!data.has("favorite"))return false;
        ContentValues v=new ContentValues();v.put("job",job);v.put("media_id",media.id);v.put("source",filename);v.put("data",data.toString());
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT data FROM import_staging WHERE job=? AND media_id=?",new String[]{job,""+media.id})){
            if(q.moveToFirst()){
                JSONObject old=new JSONObject(q.getString(0));for(String scalar:new String[]{"rating","favorite"})if(old.has(scalar)&&data.has(scalar)&&!old.get(scalar).equals(data.get(scalar)))throw new IOException("同一图片出现互相矛盾的"+scalar);
                addTags(tags,old.optJSONArray("tags"),"line");data.put("tags",new JSONArray(tags));
                for(String scalar:new String[]{"rating","favorite"})if(old.has(scalar))data.put(scalar,old.get(scalar));v.put("data",data.toString());
            }
        }
        db.getWritableDatabase().insertWithOnConflict("import_staging",null,v,android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE);return true;
    }
    static void addTags(Set<String> tags,Object value,String separator)throws Exception{
        if(value==null||value==JSONObject.NULL)return;
        if(value instanceof JSONArray){JSONArray a=(JSONArray)value;for(int i=0;i<a.length();i++)addTags(tags,a.get(i),separator);}
        else if(value instanceof JSONObject)throw new IOException("标签仍是对象，请选择其中的名称字段");
        else {
            String regex="comma".equals(separator)?"[,，]":"space".equals(separator)?"\\s+":"\\r?\\n";
            for(String t:String.valueOf(value).split(regex)){
                String clean=t.trim();if(clean.isEmpty())continue;if(clean.length()>4096)throw new IOException("标签内容过长，请检查字段映射");tags.add(clean);
            }
        }
    }
    public String preview(String job)throws Exception{
        StringBuilder out=new StringBuilder();int n=0;
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT m.name,s.data FROM import_staging s JOIN media m ON m.id=s.media_id WHERE job=? ORDER BY s.id LIMIT 15",new String[]{job})){
            while(q.moveToNext()){
                JSONObject data=new JSONObject(q.getString(1));
                out.append(q.getString(0)).append("\n追加标签：").append(data.optJSONArray("tags"));
                if(data.has("rating"))out.append("\n采用评分：").append(data.getInt("rating"));
                if(data.has("favorite"))out.append("\n采用收藏：").append(data.getBoolean("favorite")?"是":"否");
                out.append("\n\n");n++;
            }
        }return n==0?"没有可应用的导入记录":out+"\n以上最多展示 15 张；实际应用会处理整个导入批次。";
    }
    public String apply(String job,boolean suggestions,TaskUi.Progress progress)throws Exception{
        long after=0;int done=0;LibraryOps ops=new LibraryOps(context);
        while(true){
            List<Object[]> batch=new ArrayList<>();
            try(Cursor q=db.getReadableDatabase().rawQuery("SELECT id,media_id,data,source FROM import_staging WHERE job=? AND id>? ORDER BY id LIMIT 128",new String[]{job,""+after})){
                while(q.moveToNext())batch.add(new Object[]{q.getLong(0),q.getLong(1),q.getString(2),q.getString(3)});
            }if(batch.isEmpty())break;
            for(Object[] row:batch){
                progress.check();after=(Long)row[0];long id=(Long)row[1];JSONObject data=new JSONObject((String)row[2]);JSONArray tags=data.getJSONArray("tags");
                if(suggestions){for(int i=0;i<tags.length();i++)db.insertSuggestion(id,tags.getString(i),1,"来源导入："+row[3]);}
                else ops.edit(Collections.singletonList(id),"导入-"+job,target->{
                    for(int i=0;i<tags.length();i++)db.addTagToMedia(target,ops.resolveTag(tags.getString(i)),"IMPORT",1);
                    if(data.has("rating"))db.setRating(target,data.getInt("rating"));if(data.has("favorite"))db.setFavorite(target,data.getBoolean("favorite"));
                },progress);done++;progress.set("已处理 "+done+" 张");
            }
        }
        MetadataQueue.changed(context);
        return suggestions?"已将 "+done+" 张的标签加入待确认队列。评分、收藏未改动。":"已应用 "+done+" 张的标签和所映射的评分、收藏。";
    }
}
