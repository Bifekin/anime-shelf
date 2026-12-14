package com.animeshelf.app;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.util.JsonReader;
import android.util.JsonToken;
import android.util.JsonWriter;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Streaming album-only archives. Inspection is isolated; restoration appends organization. */
final class AlbumArchive {
    static final long MAX_BYTES=64L*1024*1024;
    private static final int FOLDER_BATCH=400;
    interface Progress{void check()throws Exception;void set(String message);}
    static final class Preview {final String path;int albums,smart,members,matched,invalid;Preview(String p){path=p;}String description(){return albums+" 个相册（智能 "+smart+" 个）\n"+members+" 条图片关系，当前可匹配 "+matched+" 条\n"+(members-matched)+" 条暂无法匹配"+(invalid>0?"\n"+invalid+" 个原有条件需要修正":"");}}
    static final class Result {long container;int albums,members,missing,disabled,renamed;boolean already;String message(){return (already?"本次预览的恢复已完成，未重复添加。\n":"")+"已恢复 "+albums+" 个相册、"+members+" 条图片关系。\n暂无法匹配 "+missing+" 条图片关系；保留备份，可扫描后再次选择备份恢复。"+(disabled>0?"\n"+disabled+" 个智能相册的条件暂不可用，请编辑检查。":"")+(renamed>0?"\n"+renamed+" 个同名相册已添加名称后缀。":"");}}
    static void export(Context c,Uri target)throws Exception {export(c,target,null);}
    static void export(Context c,Uri target,Progress progress)throws Exception {
        SQLiteDatabase db=AppDatabase.get(c).getWritableDatabase();File temporary=File.createTempFile("export-",".json",directory(c));try{
            try(OutputStream raw=new FileOutputStream(temporary);OutputStream stream=new FilterOutputStream(raw){long count;void check(int n)throws IOException{if((count+=n)>MAX_BYTES)throw new IOException("相册备份超过 64 MB，请减少相册关系后重试");}public void write(int b)throws IOException{check(1);out.write(b);}public void write(byte[] b,int off,int len)throws IOException{check(len);out.write(b,off,len);}}){db.beginTransactionNonExclusive();try{write(db,stream,progress,c);check(progress);db.setTransactionSuccessful();}finally{db.endTransaction();}}
            check(progress);try(InputStream in=new FileInputStream(temporary);OutputStream out=c.getContentResolver().openOutputStream(target,"wt")){if(out==null)throw new IOException("无法创建备份文件");byte[] buffer=new byte[32768];int n;while((n=in.read(buffer))>=0){check(progress);out.write(buffer,0,n);}}
        }finally{temporary.delete();}
    }
    static void write(SQLiteDatabase db,OutputStream stream)throws Exception {write(db,stream,null);}
    static void write(SQLiteDatabase db,OutputStream stream,Progress progress)throws Exception {write(db,stream,progress,null);}
    static void write(SQLiteDatabase db,OutputStream stream,Progress progress,Context context)throws Exception {
        JsonWriter w=new JsonWriter(new OutputStreamWriter(stream,StandardCharsets.UTF_8));w.beginObject().name("format").value("AnimeShelfAlbums").name("version").value(1).name("createdAt").value(System.currentTimeMillis());
        if(context!=null){JSONObject options=new JSONObject();for(String key:new String[]{"albumSort","albumAscending","albumView","albumColumns","sort","sortAscending"}){Object value=context.getSharedPreferences("display",0).getAll().get(key);if(value!=null)options.put(key,value);}w.name("options").value(options.toString());}
        Set<Long> archivedAlbums=new HashSet<>();w.name("albums").beginArray();try(Cursor c=db.rawQuery("SELECT id,parent_id,name,is_smart,rule_json,created_at,sort_order FROM albums ORDER BY id",null)){while(c.moveToNext()){archivedAlbums.add(c.getLong(0));check(progress);w.beginObject().name("id").value(c.getLong(0)).name("parent");if(c.isNull(1))w.nullValue();else w.value(c.getLong(1));w.name("name").value(c.getString(2)).name("smart").value(c.getInt(3)).name("rule").value(c.getString(4)).name("created").value(c.getLong(5)).name("sort").value(c.getLong(6)).endObject();}}w.endArray();
        w.name("tags").beginArray();try(Cursor c=db.rawQuery("SELECT id,name,color FROM tags ORDER BY id",null)){while(c.moveToNext()){check(progress);w.beginObject().name("id").value(c.getLong(0)).name("name").value(c.getString(1)).name("color").value(c.getString(2)).endObject();}}w.endArray();
        w.name("groups").beginArray();try(Cursor c=db.rawQuery("SELECT id,name,recent_count,frequent_count FROM tag_groups ORDER BY id",null)){while(c.moveToNext()){check(progress);w.beginObject().name("id").value(c.getLong(0)).name("name").value(c.getString(1)).name("recent").value(c.getInt(2)).name("frequent").value(c.getInt(3)).name("tags").beginArray();try(Cursor tags=db.rawQuery("SELECT tag_id FROM tag_group_items WHERE group_id=? ORDER BY tag_id",new String[]{""+c.getLong(0)})){while(tags.moveToNext())w.value(tags.getLong(0));}w.endArray().endObject();}}w.endArray();
        w.name("items").beginArray();String identity="m.volume,m.folder_key,m.name,m.uri,m.size,m.date_modified";
        try(Cursor c=db.rawQuery("SELECT ai.album_id,'member',"+identity+",ai.position,ai.added_at FROM album_items ai JOIN media m ON m.id=ai.media_id WHERE m.deleted=0 ORDER BY ai.album_id,ai.position,m.id",null)){while(c.moveToNext()){check(progress);writeItem(w,c);}}
        try(Cursor c=db.rawQuery("SELECT a.id,'cover',"+identity+",0,0 FROM albums a JOIN media m ON m.id=a.cover_media_id WHERE m.deleted=0 ORDER BY a.id",null)){while(c.moveToNext()){check(progress);writeItem(w,c);}}try(Cursor c=db.rawQuery("SELECT 0,'order',"+identity+",o.position,0,o.scope FROM custom_media_order o JOIN media m ON m.id=o.media_id WHERE m.deleted=0 ORDER BY o.scope,o.position",null)){while(c.moveToNext()){LibraryQuery q=LibraryQuery.parse(c.getString(10));if(!Arrays.asList("album","smart").contains(q.mode)||q.id<=0||!archivedAlbums.contains(q.id))continue;check(progress);w.beginObject().name("album").value(q.id).name("kind").value("order").name("scope").value(c.getString(10));for(int n=0;n<4;n++)w.name(new String[]{"volume","folder","name","uri"}[n]).value(c.getString(n+2));w.name("size").value(c.getLong(6)).name("modified").value(c.getLong(7)).name("position").value(c.getLong(8)).endObject();}}w.endArray().endObject();w.flush();
    }
    static void writeItem(JsonWriter w,Cursor c)throws Exception {w.beginObject().name("album").value(c.getLong(0)).name("kind").value(c.getString(1)).name("volume").value(c.getString(2)).name("folder").value(c.getString(3)).name("name").value(c.getString(4)).name("uri").value(c.getString(5)).name("size").value(c.getLong(6)).name("modified").value(c.getLong(7)).name("position").value(c.getLong(8)).name("added").value(c.getLong(9)).endObject();}
    static File directory(Context c)throws IOException {File dir=new File(c.getCacheDir(),"album-restore").getCanonicalFile();if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("无法准备相册备份缓存");return dir;}
    static File file(Context c,String path)throws IOException {File file=new File(path).getCanonicalFile();if(!directory(c).equals(file.getParentFile())||!file.getName().matches("[0-9a-f-]{36}\\.db")||!file.isFile())throw new IOException("备份预览已失效，请重新选择文件");return file;}
    static String stageKey(Context c,String path)throws IOException{File file=new File(path).getCanonicalFile();if(!directory(c).equals(file.getParentFile())||!file.getName().matches("[0-9a-f-]{36}\\.db"))throw new IOException("备份预览位置无效");return "album_restore/"+file.getName();}
    static Result receipt(SQLiteDatabase db,String key)throws Exception{try(Cursor c=db.rawQuery("SELECT value FROM library_settings WHERE key=?",new String[]{key})){if(!c.moveToFirst())return null;JSONObject saved=new JSONObject(c.getString(0));Result result=new Result();result.container=saved.getLong("container");result.albums=saved.getInt("albums");result.members=saved.getInt("members");result.missing=saved.getInt("missing");result.disabled=saved.getInt("disabled");result.renamed=saved.getInt("renamed");result.already=true;return result;}}
    static String receipt(Result r)throws Exception{return new JSONObject().put("container",r.container).put("albums",r.albums).put("members",r.members).put("missing",r.missing).put("disabled",r.disabled).put("renamed",r.renamed).toString();}
    static void discard(Context c,String path){try{SQLiteDatabase.deleteDatabase(file(c,path));}catch(Exception ignored){}}
    static void cleanup(Context c)throws IOException {File[] files=directory(c).listFiles();if(files!=null)for(File f:files){long age=System.currentTimeMillis()-f.lastModified();if(f.getName().matches("[0-9a-f-]{36}\\.db")&&age>7L*86400000)SQLiteDatabase.deleteDatabase(f);else if(f.getName().startsWith("export-")&&f.getName().endsWith(".json")&&age>86400000)f.delete();}}
    private static void configureStagingDb(SQLiteDatabase db){
        pragma(db,"PRAGMA synchronous=OFF");
        pragma(db,"PRAGMA journal_mode=MEMORY");
        pragma(db,"PRAGMA temp_store=MEMORY");
        pragma(db,"PRAGMA cache_size=-8192");
    }
    private static void pragma(SQLiteDatabase db,String sql){
        try(Cursor c=db.rawQuery(sql,null)){c.moveToFirst();}
    }
    static Preview inspect(Context c,Uri uri)throws Exception {return inspect(c,uri,null);}
    static Preview inspect(Context c,Uri uri,Progress progress)throws Exception {
        cleanup(c);File stage=new File(directory(c),UUID.randomUUID()+".db");boolean success=false;try(SQLiteDatabase db=SQLiteDatabase.openOrCreateDatabase(stage,null)){
            configureStagingDb(db);
            db.execSQL("CREATE TABLE options(data TEXT)");
            db.execSQL("CREATE TABLE defs(id INTEGER PRIMARY KEY,parent INTEGER,name TEXT NOT NULL,smart INTEGER,rule TEXT,created INTEGER,sort INTEGER)");
            db.execSQL("CREATE TABLE refs(kind TEXT,id INTEGER,name TEXT,data TEXT,PRIMARY KEY(kind,id))");
            db.execSQL("CREATE TABLE items(seq INTEGER PRIMARY KEY,album INTEGER,kind TEXT,volume TEXT,folder TEXT,name TEXT,uri TEXT,size INTEGER,modified INTEGER,position INTEGER,added INTEGER,scope TEXT NOT NULL DEFAULT '')");
            db.beginTransaction();
            try(InputStream raw=c.getContentResolver().openInputStream(uri);
                SQLiteStatement insertDef=db.compileStatement("INSERT INTO defs(id,parent,name,smart,rule,created,sort) VALUES(?,?,?,?,?,?,?)");
                SQLiteStatement insertRef=db.compileStatement("INSERT INTO refs(kind,id,name,data) VALUES(?,?,?,?)");
                SQLiteStatement insertItem=db.compileStatement("INSERT INTO items(album,kind,volume,folder,name,uri,size,modified,position,added,scope) VALUES(?,?,?,?,?,?,?,?,?,?,?)")){
                if(raw==null)throw new IOException("无法读取备份");
                InputStream bounded=new FilterInputStream(new BufferedInputStream(raw,32768)){long read;void check(int count)throws IOException{if(count>0&&(read+=count)>MAX_BYTES)throw new IOException("相册备份超过 64 MB");}public int read()throws IOException{int n=super.read();check(n<0?0:1);return n;}public int read(byte[] b,int off,int len)throws IOException{int n=in.read(b,off,len);check(n);return n;}};
                JsonReader reader=new JsonReader(new InputStreamReader(bounded,StandardCharsets.UTF_8));Set<String> fields=new HashSet<>();boolean format=false,version=false;reader.beginObject();
                while(reader.hasNext()){
                    String key=reader.nextName();if(!fields.add(key))throw new IOException("备份字段重复");
                    if("format".equals(key))format="AnimeShelfAlbums".equals(reader.nextString());
                    else if("version".equals(key))version=reader.nextInt()==1;
                    else if(Arrays.asList("albums","tags","groups","items").contains(key)){
                        reader.beginArray();int count=0;
                        while(reader.hasNext()){
                            check(progress);
                            if(++count>("items".equals(key)?1000000:20000))throw new IOException("备份条目过多");
                            insertCompiled(key,row(reader),insertDef,insertRef,insertItem);
                        }
                        reader.endArray();
                    }else if("options".equals(key)){String data=reader.nextString();new JSONObject(data);db.execSQL("INSERT INTO options VALUES(?)",new Object[]{data});}
                    else reader.skipValue();
                }
                reader.endObject();
                if(reader.peek()!=JsonToken.END_DOCUMENT||!format||!version||!fields.containsAll(Arrays.asList("albums","tags","groups","items")))throw new IOException("不是可用的相册备份");
                db.execSQL("CREATE INDEX idx_items_album ON items(album)");
                db.execSQL("CREATE UNIQUE INDEX idx_ref_name ON refs(kind,name)");
                db.execSQL("CREATE UNIQUE INDEX idx_item_ref ON items(album,kind,uri,scope)");
                db.execSQL("CREATE UNIQUE INDEX idx_cover_one ON items(album) WHERE kind='cover'");
                validate(db);
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            Preview preview=summarize(c,stage.getCanonicalPath(),db,progress);check(progress);success=true;return preview;
        }finally{if(!success)SQLiteDatabase.deleteDatabase(stage);}
    }
    static JSONObject row(JsonReader reader)throws Exception {JSONObject value=new JSONObject();reader.beginObject();while(reader.hasNext()){String key=reader.nextName();if(value.has(key)||value.length()>=20)throw new IOException("备份记录字段异常");JsonToken type=reader.peek();if(type==JsonToken.NULL){reader.nextNull();value.put(key,JSONObject.NULL);}else if(type==JsonToken.STRING){String text=reader.nextString();if(text.length()>262144)throw new IOException("备份文本过长");value.put(key,text);}else if(type==JsonToken.NUMBER)value.put(key,reader.nextLong());else if(type==JsonToken.BEGIN_ARRAY&&"tags".equals(key)){JSONArray ids=new JSONArray();reader.beginArray();while(reader.hasNext()){if(ids.length()>=20000)throw new IOException("组内标签过多");ids.put(reader.nextLong());}reader.endArray();value.put(key,ids);}else throw new IOException("备份记录格式异常");}reader.endObject();return value;}
    private static void insertCompiled(String section,JSONObject o,SQLiteStatement insertDef,SQLiteStatement insertRef,SQLiteStatement insertItem)throws Exception{
        if("albums".equals(section)){
            long id=o.getLong("id");String name=o.getString("name");int smart=o.getInt("smart");
            if(id<=0||name.trim().isEmpty()||name.length()>200||(smart!=0&&smart!=1))throw new IOException("相册定义无效");
            insertDef.bindLong(1,id);
            if(o.isNull("parent"))insertDef.bindNull(2);else insertDef.bindLong(2,o.getLong("parent"));
            insertDef.bindString(3,name);
            insertDef.bindLong(4,smart);
            if(o.isNull("rule"))insertDef.bindNull(5);else insertDef.bindString(5,o.getString("rule"));
            insertDef.bindLong(6,o.optLong("created"));
            insertDef.bindLong(7,o.optLong("sort"));
            insertDef.executeInsert();
        }else if("tags".equals(section)||"groups".equals(section)){
            long id=o.getLong("id");String name=o.getString("name");
            if(id<=0||name.trim().isEmpty()||name.length()>2000)throw new IOException("条件引用无效");
            insertRef.bindString(1,section);
            insertRef.bindLong(2,id);
            insertRef.bindString(3,name);
            insertRef.bindString(4,o.toString());
            insertRef.executeInsert();
        }else{
            long album=o.getLong("album");String kind=o.getString("kind");
            if(!"member".equals(kind)&&!"cover".equals(kind)&&!"order".equals(kind))throw new IOException("图片关系无效");
            String scope=o.isNull("scope")?"":o.getString("scope");
            if("order".equals(kind)){LibraryQuery q=LibraryQuery.parse(o.getString("scope"));if(!Arrays.asList("album","smart").contains(q.mode)||q.id!=album)throw new IOException("相册排序范围无效");}
            String volume=o.getString("volume"),folder=o.getString("folder"),name=o.getString("name"),uri=o.getString("uri");
            if(volume.length()>4096||folder.length()>4096||name.length()>4096||uri.length()>4096)throw new IOException("图片位置过长");
            insertItem.bindLong(1,album);
            insertItem.bindString(2,kind);
            insertItem.bindString(3,volume);
            insertItem.bindString(4,folder);
            insertItem.bindString(5,name);
            insertItem.bindString(6,uri);
            insertItem.bindLong(7,o.optLong("size"));
            insertItem.bindLong(8,o.optLong("modified"));
            insertItem.bindLong(9,o.optLong("position"));
            insertItem.bindLong(10,o.optLong("added"));
            insertItem.bindString(11,scope);
            insertItem.executeInsert();
        }
    }
    static void insert(SQLiteDatabase db,String section,JSONObject o)throws Exception {
        ContentValues v=new ContentValues();if("albums".equals(section)){long id=o.getLong("id");String name=o.getString("name");if(id<=0||name.trim().isEmpty()||name.length()>200||!Arrays.asList(0,1).contains(o.getInt("smart")))throw new IOException("相册定义无效");v.put("id",id);if(o.isNull("parent"))v.putNull("parent");else v.put("parent",o.getLong("parent"));v.put("name",name);v.put("smart",o.getInt("smart"));v.put("rule",o.isNull("rule")?null:o.getString("rule"));v.put("created",o.optLong("created"));v.put("sort",o.optLong("sort"));db.insertOrThrow("defs",null,v);
        }else if("tags".equals(section)||"groups".equals(section)){if(o.getLong("id")<=0||o.getString("name").trim().isEmpty()||o.getString("name").length()>2000)throw new IOException("条件引用无效");v.put("kind",section);v.put("id",o.getLong("id"));v.put("name",o.getString("name"));v.put("data",o.toString());db.insertOrThrow("refs",null,v);
        }else{v.put("album",o.getLong("album"));String kind=o.getString("kind");if(!Arrays.asList("member","cover","order").contains(kind))throw new IOException("图片关系无效");v.put("kind",kind);if(o.has("scope"))v.put("scope",o.getString("scope"));if("order".equals(kind)){LibraryQuery q=LibraryQuery.parse(o.getString("scope"));if(!Arrays.asList("album","smart").contains(q.mode)||q.id!=o.getLong("album"))throw new IOException("相册排序范围无效");}for(String key:new String[]{"volume","folder","name","uri"}){String text=o.getString(key);if(text.length()>4096)throw new IOException("图片位置过长");v.put(key,text);}for(String key:new String[]{"size","modified","position","added"})v.put(key,o.optLong(key));db.insertOrThrow("items",null,v);}
    }
    static void validate(SQLiteDatabase db)throws Exception {Map<Long,Long> parents=new HashMap<>();try(Cursor c=db.rawQuery("SELECT id,parent FROM defs",null)){while(c.moveToNext())parents.put(c.getLong(0),c.isNull(1)?null:c.getLong(1));}for(long id:parents.keySet()){Set<Long> seen=new HashSet<>();Long node=id;while(node!=null){if(!parents.containsKey(node)||!seen.add(node)||seen.size()>100)throw new IOException("备份相册层级不完整或存在循环");node=parents.get(node);}}try(Cursor c=db.rawQuery("SELECT 1 FROM items i LEFT JOIN defs d ON d.id=i.album WHERE d.id IS NULL OR (i.kind='member' AND d.smart=1) LIMIT 1",null)){if(c.moveToFirst())throw new IOException("备份图片关系与相册不一致");}}
    private record MediaKey(String volumeLower,String folder,String name) {}
    private record LiveMedia(long id,String uri,long size,long modified,String path) {}
    private static final class MediaMatcher {
        private final Map<MediaKey,Object> index=new HashMap<>();
        private final Map<String,Set<String>> dirNames=new HashMap<>();
        private final Map<String,Boolean> fileExists=new HashMap<>();

        static MediaMatcher build(AppDatabase live,SQLiteDatabase stage,boolean membersOnly){
            MediaMatcher matcher=new MediaMatcher();
            List<String> folders=new ArrayList<>();
            String folderSql=membersOnly?"SELECT DISTINCT folder FROM items WHERE kind='member'":"SELECT DISTINCT folder FROM items";
            try(Cursor c=stage.rawQuery(folderSql,null)){
                while(c.moveToNext()){
                    String folder=c.getString(0);
                    if(folder!=null)folders.add(folder);
                }
            }
            if(folders.isEmpty())return matcher;
            SQLiteDatabase readable=live.getReadableDatabase();
            for(int start=0;start<folders.size();start+=FOLDER_BATCH){
                int end=Math.min(start+FOLDER_BATCH,folders.size());
                int count=end-start;
                String[] args=new String[count];
                for(int i=0;i<count;i++)args[i]=folders.get(start+i);
                String sql="SELECT id,volume,folder_key,name,uri,size,date_modified,path FROM media"
                        +" WHERE deleted=0 AND offline=0 AND folder_key IN("+BulkMetadataEdit.marks(count)+")";
                try(Cursor c=readable.rawQuery(sql,args)){
                    while(c.moveToNext()){
                        String vol=c.getString(1);
                        MediaKey key=new MediaKey(vol==null?"":vol.toLowerCase(Locale.ROOT),c.getString(2),c.getString(3));
                        LiveMedia entry=new LiveMedia(c.getLong(0),c.getString(4),c.getLong(5),c.getLong(6),c.getString(7));
                        Object existing=matcher.index.get(key);
                        if(existing==null){
                            matcher.index.put(key,entry);
                        }else if(existing instanceof LiveMedia prev){
                            List<LiveMedia> list=new ArrayList<>(2);
                            list.add(prev);
                            list.add(entry);
                            matcher.index.put(key,list);
                        }else{
                            @SuppressWarnings("unchecked")
                            List<LiveMedia> list=(List<LiveMedia>)existing;
                            list.add(entry);
                        }
                    }
                }
            }
            return matcher;
        }

        private boolean existsAsFile(String path){
            if(path==null||path.isEmpty())return true;
            Boolean cached=fileExists.get(path);
            if(cached!=null)return cached;
            File f=new File(path);
            File parent=f.getParentFile();
            if(parent!=null){
                String parentKey=parent.getPath();
                Set<String> names=dirNames.get(parentKey);
                if(names==null){
                    String[] list=parent.list();
                    if(list!=null){
                        names=new HashSet<>(Math.max(16,(int)(list.length/0.75f)+1));
                        for(String item:list)names.add(item.toLowerCase(Locale.ROOT));
                        dirNames.put(parentKey,names);
                    }
                }
                if(names!=null&&!names.contains(f.getName().toLowerCase(Locale.ROOT))){
                    fileExists.put(path,Boolean.FALSE);
                    return false;
                }
            }
            boolean isFile=f.isFile();
            fileExists.put(path,isFile);
            return isFile;
        }

        long match(String volume,String folder,String name,String uri,long size,long modified){
            MediaKey key=new MediaKey(volume==null?"":volume.toLowerCase(Locale.ROOT),folder,name);
            Object candidate=index.get(key);
            if(candidate==null)return 0;
            if(candidate instanceof LiveMedia single){
                if(!existsAsFile(single.path()))return 0;
                if((size>0&&size!=single.size())||(modified>0&&modified!=single.modified()))return 0;
                return single.id();
            }
            @SuppressWarnings("unchecked")
            List<LiveMedia> list=(List<LiveMedia>)candidate;
            long found=0;int count=0;
            for(LiveMedia m:list){
                if(!existsAsFile(m.path()))continue;
                if((size>0&&size!=m.size())||(modified>0&&modified!=m.modified()))continue;
                if(uri!=null&&uri.equals(m.uri()))return m.id();
                found=m.id();count++;
            }
            return count==1?found:0;
        }
    }
    static long match(AppDatabase live,Cursor item){String[] args={item.getString(item.getColumnIndexOrThrow("volume")),item.getString(item.getColumnIndexOrThrow("folder")),item.getString(item.getColumnIndexOrThrow("name"))};long size=item.getLong(item.getColumnIndexOrThrow("size")),modified=item.getLong(item.getColumnIndexOrThrow("modified"));String uri=item.getString(item.getColumnIndexOrThrow("uri"));long found=0;int count=0;try(Cursor c=live.getReadableDatabase().rawQuery("SELECT id,uri,size,date_modified,path FROM media WHERE deleted=0 AND offline=0 AND volume=? COLLATE NOCASE AND folder_key=? AND name=?",args)){while(c.moveToNext()){String path=c.getString(4);if(path!=null&&!path.isEmpty()&&!new File(path).isFile())continue;if(size>0&&size!=c.getLong(2)||modified>0&&modified!=c.getLong(3))continue;if(uri.equals(c.getString(1)))return c.getLong(0);found=c.getLong(0);count++;}}return count==1?found:0;}
    static Preview summarize(Context c,String path,SQLiteDatabase stage,Progress progress)throws Exception{
        Preview p=new Preview(path);
        try(Cursor rows=stage.rawQuery("SELECT smart,rule FROM defs",null)){
            while(rows.moveToNext()){
                p.albums++;
                if(rows.getInt(0)==1){p.smart++;if(SmartRule.fromJson(rows.getString(1)).error!=null)p.invalid++;}
            }
        }
        MediaMatcher matcher=MediaMatcher.build(AppDatabase.get(c),stage,true);
        try(Cursor items=stage.rawQuery("SELECT volume,folder,name,uri,size,modified FROM items WHERE kind='member'",null)){
            while(items.moveToNext()){
                check(progress);
                p.members++;
                if(matcher.match(items.getString(0),items.getString(1),items.getString(2),items.getString(3),items.getLong(4),items.getLong(5))>0)p.matched++;
                if(progress!=null&&p.members%500==0)progress.set("正在核对图片关系："+p.matched+" / "+p.members);
            }
        }
        return p;
    }
    static Result restore(Context context,String path,Progress progress)throws Exception {
        AppDatabase live=AppDatabase.get(context);SQLiteDatabase db=live.getWritableDatabase();String key=stageKey(context,path);Result prior=receipt(db,key);if(prior!=null)return prior;File file=file(context,path);Result result=new Result();try(SQLiteDatabase stage=SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READONLY)){validate(stage);db.beginTransaction();try{prior=receipt(db,key);if(prior!=null){db.setTransactionSuccessful();return prior;}
            String name="恢复的相册 "+new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.ROOT).format(new Date());result.container=live.createAlbum(unique(live,name,null),null,false,null);Map<Long,Long> albums=new LinkedHashMap<>(),tags=new HashMap<>(),groups=new HashMap<>();
            try(Cursor c=stage.rawQuery("SELECT id FROM defs ORDER BY id",null)){while(c.moveToNext()){check(progress);albums.put(c.getLong(0),live.createAlbum(UUID.randomUUID().toString(),result.container,false,null));}}
            try(Cursor c=stage.rawQuery("SELECT * FROM defs ORDER BY id",null)){while(c.moveToNext()){check(progress);long old=c.getLong(c.getColumnIndexOrThrow("id")),id=albums.get(old);Long parent=c.isNull(c.getColumnIndexOrThrow("parent"))?result.container:albums.get(c.getLong(c.getColumnIndexOrThrow("parent")));String original=c.getString(c.getColumnIndexOrThrow("name")),title=unique(live,original,parent);if(!original.equals(title))result.renamed++;ContentValues v=new ContentValues();v.put("name",title);v.put("parent_id",parent);v.put("created_at",c.getLong(c.getColumnIndexOrThrow("created")));v.put("sort_order",c.getLong(c.getColumnIndexOrThrow("sort")));boolean smart=c.getInt(c.getColumnIndexOrThrow("smart"))==1;v.put("is_smart",smart?1:0);if(smart){String raw=c.getString(c.getColumnIndexOrThrow("rule"));try{SmartRule rule=SmartRule.fromJson(raw);rule.validate();remap(live,stage,rule.conditions,rule.groups,albums,tags,groups);v.put("rule_json",rule.toJson());}catch(Exception e){v.put("rule_json",raw);}}db.update("albums",v,"id=?",new String[]{""+id});result.albums++;}}
            MediaMatcher matcher=MediaMatcher.build(live,stage,false);
            try(Cursor c=stage.rawQuery("SELECT album,kind,volume,folder,name,uri,size,modified,position,added,scope FROM items ORDER BY seq",null);
                SQLiteStatement insertMember=db.compileStatement("INSERT OR IGNORE INTO album_items(album_id,media_id,position,added_at) VALUES(?,?,?,?)");
                SQLiteStatement updateCover=db.compileStatement("UPDATE albums SET cover_media_id=? WHERE id=?");
                SQLiteStatement upsertOrder=db.compileStatement("INSERT OR REPLACE INTO custom_media_order(scope,media_id,position) VALUES(?,?,?)")){
                while(c.moveToNext()){
                    check(progress);
                    long media=matcher.match(c.getString(2),c.getString(3),c.getString(4),c.getString(5),c.getLong(6),c.getLong(7));
                    long album=albums.get(c.getLong(0));
                    String kind=c.getString(1);
                    boolean cover="cover".equals(kind);
                    if(media==0){if(!cover&&"member".equals(kind))result.missing++;continue;}
                    if("order".equals(kind)){
                        LibraryQuery q=LibraryQuery.parse(c.getString(10));
                        q.id=album;
                        if(q.rule!=null&&!q.rule.isEmpty()){SmartRule rule=SmartRule.fromJson(q.rule);remap(live,stage,rule.conditions,rule.groups,albums,tags,groups);q.rule=rule.toJson();}
                        upsertOrder.bindString(1,CustomOrder.scope(q));
                        upsertOrder.bindLong(2,media);
                        upsertOrder.bindLong(3,c.getLong(8));
                        upsertOrder.executeInsert();
                        continue;
                    }
                    if(cover){
                        updateCover.bindLong(1,media);
                        updateCover.bindLong(2,album);
                        updateCover.executeUpdateDelete();
                    }else{
                        insertMember.bindLong(1,album);
                        insertMember.bindLong(2,media);
                        insertMember.bindLong(3,c.getLong(8));
                        insertMember.bindLong(4,c.getLong(9));
                        if(insertMember.executeInsert()>0)result.members++;
                    }
                    if(progress!=null&&result.members%200==0)progress.set("已关联 "+result.members+" 张图片");
                }
            }
            for(long id:albums.values()){Models.Album album=AlbumRules.definition(live,id);if(!album.smart)continue;try{AlbumRules.resolve(live,id,new LinkedHashSet<>());}catch(Exception e){result.disabled++;}}
            check(progress);db.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",new Object[]{key,receipt(result)});db.setTransactionSuccessful();
        }finally{db.endTransaction();}try(Cursor options=stage.rawQuery("SELECT data FROM options LIMIT 1",null)){if(options.moveToFirst()){JSONObject values=new JSONObject(options.getString(0));android.content.SharedPreferences.Editor editor=context.getSharedPreferences("display",0).edit();for(String name:new String[]{"albumSort","albumAscending","albumView","albumColumns","sort","sortAscending"})if(values.has(name)){Object v=values.get(name);if(v instanceof Boolean)editor.putBoolean(name,(Boolean)v);else if(v instanceof Number)editor.putInt(name,((Number)v).intValue());else if(v instanceof String)editor.putString(name,(String)v);}editor.apply();}}}return result;
    }
    static void check(Progress p)throws Exception{if(p!=null)p.check();}
    static String unique(AppDatabase db,String base,Long parent){base=base.trim();for(int n=1;n<=20000;n++){String suffix=n==1?"":"（"+n+"）",name=base.substring(0,Math.min(base.length(),200-suffix.length()))+suffix;try{AlbumOps.name(db,name,parent,0);return name;}catch(IllegalArgumentException e){if(n==20000)throw e;}}throw new IllegalStateException("无法分配相册名称");}
    static long reference(SQLiteDatabase stage,String kind,long id)throws Exception {try(Cursor c=stage.rawQuery("SELECT id FROM refs WHERE kind=? AND id=?",new String[]{kind,""+id})){if(!c.moveToFirst())throw new IOException("缺少"+("tags".equals(kind)?"标签":"标签组")+"引用");return c.getLong(0);}}
    static long tag(AppDatabase live,SQLiteDatabase stage,long id,Map<Long,Long> cache)throws Exception{if(cache.containsKey(id))return cache.get(id);reference(stage,"tags",id);try(Cursor c=stage.rawQuery("SELECT name,data FROM refs WHERE kind='tags' AND id=?",new String[]{""+id})){c.moveToFirst();String name=c.getString(0);long target=0;try(Cursor alias=live.getReadableDatabase().rawQuery("SELECT id FROM tags WHERE name=? UNION SELECT tag_id FROM tag_aliases WHERE alias=?",new String[]{name,name})){if(alias.moveToFirst())target=alias.getLong(0);}if(target==0){int color=TagColors.parse(new JSONObject(c.getString(1)).optString("color",null));target=live.createTag(name,color);}cache.put(id,target);return target;}}
    static long group(AppDatabase live,SQLiteDatabase stage,long id,Map<Long,Long> tags,Map<Long,Long> groups)throws Exception{if(groups.containsKey(id))return groups.get(id);reference(stage,"groups",id);try(Cursor c=stage.rawQuery("SELECT name,data FROM refs WHERE kind='groups' AND id=?",new String[]{""+id})){c.moveToFirst();String name=c.getString(0);TagGroups catalog=new TagGroups(live);for(TagGroups.Group group:catalog.groups())if(group.name.equals(name)){groups.put(id,group.id);return group.id;}JSONObject original=new JSONObject(c.getString(1));List<Long> members=new ArrayList<>();JSONArray ids=original.getJSONArray("tags");for(int n=0;n<ids.length();n++)members.add(tag(live,stage,ids.getLong(n),tags));long target=catalog.saveDefinition(0,name,members,original.optInt("recent"),original.optInt("frequent"));groups.put(id,target);return target;}}
    static void remap(AppDatabase live,SQLiteDatabase stage,List<SmartRule.Condition> cs,List<SmartRule.Group> gs,Map<Long,Long> albums,Map<Long,Long> tags,Map<Long,Long> groups)throws Exception {
        for(SmartRule.Condition condition:cs)try{if(SmartTagRules.matches(condition)){List<Long> mapped=new ArrayList<>();for(long id:SmartTagRules.ids(condition.value))mapped.add(tag(live,stage,id,tags));condition.value=SmartTagRules.value(mapped);}else if("tagGroup".equals(condition.field))condition.value=""+group(live,stage,Long.parseLong(condition.value),tags,groups);else if("tagId".equals(condition.field))condition.value=""+tag(live,stage,Long.parseLong(condition.value),tags);else if(Arrays.asList("albumId","albumRef").contains(condition.field)){Long id=albums.get(Long.parseLong(condition.value));if(id==null)throw new IOException("缺少相册引用");condition.value=""+id;}else if("queryScope".equals(condition.field)){LibraryQuery query=SmartSource.parse(condition.value);if("album".equals(query.mode)){Long id=albums.get(query.id);if(id==null)throw new IOException("缺少来源相册");query.id=id;}else if("tag".equals(query.mode))query.id=tag(live,stage,query.id,tags);else if("tagGroup".equals(query.mode))query.id=group(live,stage,query.id,tags,groups);condition.value=query.json();}}catch(Exception e){String original=condition.field+" "+condition.op+" "+condition.value;condition.field="unavailable";condition.op="eq";condition.value=original+" · "+SidecarManager.message(e)+"；请移除此条件并重新选择范围";}
        for(SmartRule.Group g:gs)remap(live,stage,g.conditions,g.groups,albums,tags,groups);
    }
}
