package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Portable scope definitions and user decisions. No vector data or run membership. */
final class ImageScopeArchive {
    static final String KEYS="key IN ('"+ImageScope.SEARCH_KEY+"','"+ImageScope.STACK_KEY+"')";
    static final String INVALID="invalid";

    private ImageScopeArchive() {}

    static void rename(SQLiteDatabase db,String oldKey,String newKey) throws JSONException {
        JSONObject settings=new JSONObject();
        try(Cursor c=db.rawQuery("SELECT key,value FROM library_settings WHERE "+KEYS,null)){
            while(c.moveToNext())settings.put(c.getString(0),c.isNull(1)?INVALID:c.getString(1));
        }
        remap(db,settings,Map.of(oldKey,newKey));
        for(String key:List.of(ImageScope.SEARCH_KEY,ImageScope.STACK_KEY)){
            if(settings.has(key))db.execSQL("UPDATE library_settings SET value=? WHERE key=? AND value IS NOT ?",
                    new Object[]{settings.getString(key),key,settings.getString(key)});
        }
        // Paused jobs keep their own scope even when both saved preferences have changed.
        // Update the same row in the folder rename transaction so a retry keeps its task ID.
        String from=volumeKey(oldKey),to=volumeKey(newKey);
        long after=0;
        while(true){
            var updates=new TreeMap<Long,String>();
            try(Cursor rows=db.rawQuery("SELECT id,scope FROM model_tasks WHERE kind=? AND state<>'DONE'"
                    +" AND id>? ORDER BY id LIMIT 16",new String[]{ModelTasks.IMAGE_SEARCH,Long.toString(after)})){
                if(!rows.moveToFirst())return;
                do{
                    after=rows.getLong(0);
                    String before=rows.getString(1);
                    String next=renameTask(before,from,to);
                    if(!before.equals(next))updates.put(after,next);
                }while(rows.moveToNext());
            }
            for(var update:updates.entrySet())db.execSQL("UPDATE model_tasks SET scope=? WHERE id=?",
                    new Object[]{update.getValue(),update.getKey()});
        }
    }

    private static String renameTask(String raw,String from,String to){
        try{
            boolean stack=new JSONObject(raw).has("stackScope");
            LibraryQuery q=ImageScope.decode(raw,stack);
            if(stack){
                var paths=ImageScope.folders(q);
                List<String> mapped=new ArrayList<>(paths.size());
                for(String path:paths)mapped.add(FolderOps.prefix(path,from,to));
                if(!paths.equals(mapped))return ImageScope.stack(ImageScope.excluded(q),mapped).json();
            }else if("folder".equals(q.mode)){
                String moved=FolderOps.prefix(q.folder,from,to);
                if(!q.folder.equals(moved)){
                    q.folder=moved;
                    return q.json();
                }
            }
            return raw;
        }catch(JSONException|IllegalArgumentException invalid){
            return INVALID;
        }
    }

    static void rewrite(SQLiteDatabase stage,JSONObject summary,Map<String,String> paths) throws JSONException {
        if(!summary.has("organization"))return;
        JSONObject settings=new JSONObject(summary.getString("organization"));
        if(!settings.has(ImageScope.SEARCH_KEY)&&!settings.has(ImageScope.STACK_KEY))return;
        remap(stage,settings,paths);
        summary.put("organization",settings.toString());
    }

    private static void remap(SQLiteDatabase db,JSONObject settings,Map<String,String> paths) throws JSONException {
        TreeMap<String,String> changes=new TreeMap<>();
        for(var entry:paths.entrySet()){
            String from=volumeKey(entry.getKey());
            if(from==null||from.startsWith("/"))continue;
            String to=volumeKey(entry.getValue());
            if(changes.containsKey(from)&&!Objects.equals(changes.get(from),to))to=null;
            changes.put(from,to);
        }
        for(String key:List.of(ImageScope.SEARCH_KEY,ImageScope.STACK_KEY)){
            if(!settings.has(key))continue; // V4 before 3.2 defaults to all, unlike a broken saved reference.
            boolean stack=key.equals(ImageScope.STACK_KEY);
            try{
                LibraryQuery q=ImageScope.decode(settings.optString(key,""),stack);
                if(stack&&!q.stackScope.isEmpty()){
                    List<String> mapped=new ArrayList<>();
                    for(String folder:ImageScope.folders(q))mapped.add(mappedFolder(folder,true,changes));
                    q=ImageScope.stack(ImageScope.excluded(q),mapped);
                }else if("folder".equals(q.mode)){
                    q.folder=mappedFolder(q.folder,q.descendants,changes);
                }else if("album".equals(q.mode)||"smart".equals(q.mode)){
                    try(Cursor c=db.rawQuery("SELECT is_smart FROM albums WHERE id=?",new String[]{""+q.id})){
                        if(!c.moveToFirst()||(c.getInt(0)!=0)!="smart".equals(q.mode))
                            throw new IllegalArgumentException("相册已失效");
                    }
                }
                settings.put(key,q.json());
            }catch(IllegalArgumentException invalid){
                settings.put(key,INVALID);
            }
        }
    }

    private static String volumeKey(String folder){
        if(folder==null)return null;
        int bar=folder.indexOf('|');
        if(bar<1)return null;
        return folder.substring(0,bar).toLowerCase(Locale.ROOT)+folder.substring(bar);
    }

    private static String prefix(String key){
        return key.indexOf('|')==key.length()-1?key:key+"/";
    }

    private static String mappedFolder(String key,boolean recursive,TreeMap<String,String> changes){
        key=volumeKey(key);
        if(key==null)throw new IllegalArgumentException("文件夹无效");
        if(changes.isEmpty())return key;
        String target=null;
        for(String parent=key;;){
            if(changes.containsKey(parent)){
                String to=changes.get(parent);
                if(to==null)throw new IllegalArgumentException("目录存在多个目标");
                target=key.equals(parent)?to:prefix(to)+key.substring(prefix(parent).length());
                break;
            }
            int cut=parent.lastIndexOf('/');
            if(cut<0)break;
            parent=parent.substring(0,cut);
        }
        if(!recursive)return target==null?key:target;

        // Parents without direct media have no marker. Infer a moved parent only if all
        // its subdirectories agree on the destination and retain their relative suffix.
        String start=prefix(key),inferred=null;
        boolean stayed=true,consistent=true;
        for(var child:changes.tailMap(start,true).entrySet()){
            String from=child.getKey(),to=child.getValue();
            if(!from.startsWith(start))break;
            if(from.equals(key))continue;
            if(to==null)throw new IllegalArgumentException("子目录存在多个目标");
            if(target!=null){
                if(!to.startsWith(prefix(target)))throw new IllegalArgumentException("子目录不在映射范围内");
                continue;
            }
            stayed&=to.startsWith(start);
            String suffix="/"+from.substring(start.length());
            if(!to.endsWith(suffix))consistent=false;
            else{
                String guess=to.substring(0,to.length()-suffix.length());
                if(inferred!=null&&!inferred.equals(guess))consistent=false;
                inferred=guess;
            }
        }
        if(target!=null)return target;
        if(stayed)return key;
        if(consistent&&inferred!=null)return inferred;
        throw new IllegalArgumentException("子目录已分散");
    }

    /**
     * Work only on the portable copy, before a new library can allocate any media ID.
     * Tombstones are absent there, but hidden and offline rows still own their IDs.
     */
    static void projectIgnored(SQLiteDatabase db,String schema,TaskUi.Progress progress) throws Exception {
        String table=schema+".similar_ignored_groups";
        try(Cursor c=db.rawQuery("SELECT 1 FROM "+table+" LIMIT 1",null)){
            if(!c.moveToFirst())return;
        }
        long[] ids;
        try(Cursor rows=db.rawQuery("SELECT id FROM "+schema+".media ORDER BY id",null)){
            ids=new long[rows.getCount()];
            int i=0;
            while(rows.moveToNext()){
                if((i&1023)==0)FolderMigration.check(progress);
                ids[i++]=rows.getLong(0);
            }
        }
        // Keep the input cursor stable across window refills, staging only changed rows.
        db.execSQL("CREATE TEMP TABLE scope_projection(old_row INTEGER PRIMARY KEY,signature TEXT,created_at INTEGER)");
        try{
            boolean changed=false;
            try(Cursor rows=db.rawQuery("SELECT rowid,signature,created_at FROM "+table,null);
                SQLiteStatement fix=db.compileStatement("INSERT INTO temp.scope_projection VALUES(?,?,?)")){
                while(rows.moveToNext()){
                    FolderMigration.check(progress);
                    String old=rows.getString(1);
                    String next=old==null?null:SimilarIgnoreState.restrictToMedia(old,ids);
                    if(old!=null&&old.equals(next))continue;
                    changed=true;
                    fix.bindLong(1,rows.getLong(0));
                    if(next==null)fix.bindNull(2);else fix.bindString(2,next);
                    fix.bindLong(3,rows.getLong(2));
                    fix.executeInsert();
                }
            }
            if(changed){
                db.execSQL("DELETE FROM "+table+" WHERE rowid IN (SELECT old_row FROM temp.scope_projection)");
                db.execSQL("INSERT OR IGNORE INTO "+table+"(signature,created_at) SELECT signature,created_at"
                        +" FROM temp.scope_projection WHERE signature IS NOT NULL ORDER BY created_at DESC");
            }
        }finally{
            db.execSQL("DROP TABLE temp.scope_projection");
        }
    }
}
