package com.animeshelf.app;

import android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Independent, portable preferences. Index jobs carry their own immutable query. */
public final class ImageScope {
    public static final String STACK_KEY="stack_scope_v1", SEARCH_KEY="search_scope_v1";
    private static final String INVALID="图片范围已失效，请重新选择";
    private ImageScope(){}

    static void install(SQLiteDatabase sql){
        StackScopeState.install(sql);
        DirectoryScope.install(sql);
    }

    public static boolean current(SQLiteDatabase sql){return StackScopeState.current(sql);}

    private static String folder(String raw){
        int bar=raw.indexOf('|');
        if(bar<=0||raw.indexOf('\0')>=0)throw new IllegalArgumentException(INVALID);
        String volume=raw.substring(0,bar);
        if(volume.trim().isEmpty()||volume.indexOf('/')>=0)throw new IllegalArgumentException(INVALID);
        String path=raw.substring(bar+1);
        if(!path.isEmpty()){
            if(path.trim().isEmpty())throw new IllegalArgumentException(INVALID);
            for(String part:path.split("/"))if(part.equals(".")||part.equals(".."))throw new IllegalArgumentException(INVALID);
            path=FolderUtils.normalize(path);
        }
        return volume.toLowerCase(Locale.ROOT)+"|"+path;
    }

    public static LibraryQuery stack(boolean exclude,Collection<String> folders){
        TreeSet<String> ordered=new TreeSet<>();
        for(String key:folders)ordered.add(folder(key));
        if(ordered.isEmpty())throw new IllegalArgumentException("请指定文件夹，或明确选择全库");
        // Append a slash before ordering. Art-1 must not separate Art from Art/Book.
        TreeSet<String> roots=new TreeSet<>();
        for(String key:ordered){
            String prefix=key.indexOf('|')==key.length()-1?key:key+"/";
            String previous=roots.floor(prefix);
            if(previous==null||!prefix.startsWith(previous))roots.add(prefix);
        }
        JSONArray paths=new JSONArray();
        for(String path:roots)paths.put(path.endsWith("/")?path.substring(0,path.length()-1):path);
        LibraryQuery scope=new LibraryQuery();
        try{
            scope.stackScope=new JSONObject().put("v",1).put("exclude",exclude).put("folders",paths).toString();
            return scope;
        }catch(JSONException failure){throw new IllegalArgumentException(INVALID,failure);}
    }

    record Definition(boolean exclude,List<String> folders){}
    private static String cachedJson;
    private static Definition cached;
    static synchronized Definition definition(String encoded){
        if(encoded.isEmpty())return new Definition(false,List.of());
        if(encoded.equals(cachedJson))return cached;
        try{
            JSONObject data=new JSONObject(encoded);
            if(data.getInt("v")!=1||!(data.get("exclude") instanceof Boolean))throw new IllegalArgumentException(INVALID);
            JSONArray array=data.getJSONArray("folders");
            if(array.length()==0)throw new IllegalArgumentException(INVALID);
            List<String> list=new ArrayList<>(array.length());
            for(int i=0;i<array.length();i++){
                if(!(array.get(i) instanceof String item)||!item.equals(folder(item)))throw new IllegalArgumentException(INVALID);
                list.add(item);
            }
            cached=new Definition(data.getBoolean("exclude"),List.copyOf(list));
            cachedJson=encoded;
            return cached;
        }catch(JSONException failure){throw new IllegalArgumentException(INVALID,failure);}
    }

    public static List<String> folders(LibraryQuery scope){return definition(scope.stackScope).folders();}
    public static boolean excluded(LibraryQuery scope){return definition(scope.stackScope).exclude();}

    static String predicate(AppDatabase db,String encoded,List<String> args){
        return DirectoryScope.sql(db,encoded,definition(encoded),args);
    }

    /** Parse a stored setting without dereferencing album IDs in the running library. */
    public static LibraryQuery decode(String raw,boolean stack){
        try{
            JSONObject data=new JSONObject(raw);
            if(!data.has("mode")||!"all".equals(data.getString("filter")))throw new IllegalArgumentException(INVALID);
            LibraryQuery q=LibraryQuery.parse(raw);
            if(data.has("stackScope")){
                if(!stack||q.stackScope.isEmpty()||!"filter".equals(q.mode))throw new IllegalArgumentException(INVALID);
                Definition parsed=definition(q.stackScope);
                return stack(parsed.exclude(),parsed.folders());
            }
            if("filter".equals(q.mode)&&q.folder.isEmpty()&&q.volume.isEmpty()&&q.id==0)return new LibraryQuery();
            if(!stack&&"folder".equals(q.mode)){
                if(!data.has("folder")||!(data.get("folder") instanceof String))throw new IllegalArgumentException(INVALID);
                q.folder=folder(q.folder.contains("|")?q.folder:q.volume+"|"+q.folder);
                if(!q.volume.isEmpty()&&!q.folder.startsWith(q.volume.toLowerCase(Locale.ROOT)+"|"))
                    throw new IllegalArgumentException(INVALID);
                q.volume="";
                return ImageSearchIndex.searchScope(q);
            }
            if(!stack&&("album".equals(q.mode)||"smart".equals(q.mode))&&q.id>0){
                q.rule="";
                return ImageSearchIndex.searchScope(q);
            }
        }catch(JSONException failure){throw new IllegalArgumentException(INVALID,failure);}
        throw new IllegalArgumentException(INVALID);
    }

    public static LibraryQuery validate(AppDatabase db,LibraryQuery source){
        return task(db,source.json());
    }
    public static LibraryQuery task(AppDatabase db,String raw){
        try{
            LibraryQuery q=decode(raw,new JSONObject(raw).has("stackScope"));
            checkVolumes(db,q);
            if(q.id>0){
                var album=AlbumRules.definition(db,q.id);
                if(album==null||album.smart!="smart".equals(q.mode))throw new IllegalArgumentException(INVALID);
                if(album.smart)q.rule=album.ruleJson;
            }
            return q;
        }catch(JSONException failure){throw new IllegalArgumentException(INVALID,failure);}
    }

    /** Resolve volumes once per configuration, never once per directory or per result row. */
    public static void checkVolumes(AppDatabase db,LibraryQuery query){
        List<String> roots="folder".equals(query.mode)?List.of(query.folder):folders(query);
        if(roots.isEmpty())return;
        var volumes=new java.util.HashSet<String>();
        for(String key:roots)volumes.add(key.substring(0,key.indexOf('|')));
        for(String volume:volumes){
            if("primary".equals(volume)||"external_primary".equals(volume))continue;
            try(var c=db.getReadableDatabase().rawQuery("SELECT 1 FROM media WHERE volume=? COLLATE NOCASE"
                    +" AND offline=0 AND deleted=0 LIMIT 1",new String[]{volume})){
                if(c.moveToFirst())continue;
            }
            var storage=db.context().getSystemService(android.os.storage.StorageManager.class);
            if(storage!=null&&storage.getStorageVolumes().stream().anyMatch(v->volume.equalsIgnoreCase(v.getUuid())
                    &&(android.os.Environment.MEDIA_MOUNTED.equals(v.getState())
                    ||android.os.Environment.MEDIA_MOUNTED_READ_ONLY.equals(v.getState()))))continue;
            throw new IllegalArgumentException("存储卷 "+volume+" 不可用，已保留选择。请重新挂载或选择范围");
        }
    }
    static String stored(SQLiteDatabase sql,String key){
        try(var c=sql.rawQuery("SELECT value FROM library_settings WHERE key=?",new String[]{key})){
            if(!c.moveToFirst())return null;
            return c.isNull(0)?"invalid":c.getString(0);
        }
    }
    private static void save(AppDatabase db,String key,LibraryQuery q){
        db.getWritableDatabase().execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",
                new Object[]{key,q.json()});
    }
    public static LibraryQuery loadSearch(AppDatabase db){
        String raw=stored(db.getReadableDatabase(),SEARCH_KEY);
        return raw==null?new LibraryQuery():validate(db,decode(raw,false));
    }
    public static void saveSearch(AppDatabase db,LibraryQuery q){
        save(db,SEARCH_KEY,decode(validate(db,q).json(),false));
    }
    public static LibraryQuery loadStack(AppDatabase db){
        String raw=stored(db.getReadableDatabase(),STACK_KEY);
        return raw==null?new LibraryQuery():decode(raw,true);
    }
    public static void saveStack(AppDatabase db,LibraryQuery q){
        save(db,STACK_KEY,decode(q.json(),true));
    }
    public static String label(AppDatabase db,LibraryQuery q){
        if(q.stackScope.isEmpty())return ImageSearchIndex.scopeLabel(db,q);
        List<String> keys=folders(q);
        return (excluded(q)?"排除 ":"指定 ")+(keys.size()==1?SmartValues.folderLabel(keys.get(0)):keys.size()+" 个文件夹");
    }
}
