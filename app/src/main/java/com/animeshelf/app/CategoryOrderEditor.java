package com.animeshelf.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import org.json.JSONArray;
import org.json.JSONException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Function;

final class CategoryOrderEditor {
    static final int REQUEST=94;
    static final String FOLDER_ORDER="folderOrder",TAG_ORDER="tagOrder:",TAG_PIN="tagPin:";

    static void open(Activity activity,String category,long group){
        activity.startActivityForResult(new Intent(activity,CustomOrderActivity.class)
                .putExtra("category",category).putExtra("tagGroup",group),REQUEST);
    }
    static int columns(Context context,String category){
        return context.getSharedPreferences("display",0).getInt(category+"Columns",2);
    }
    static List<Long> load(AppDatabase db,String category,long group,Map<Long,Models.MediaItem> covers,
                           Map<Long,String> keys,List<Long> defaults){
        List<Long> initial=new ArrayList<>();
        if("tag".equals(category)){
            List<Models.Tag> rows=TagCatalog.load(db,group,"","created",false,false);
            rows.sort(Comparator.comparingLong((Models.Tag tag)->tag.createdAt).reversed());
            for(Models.Tag tag:rows)add(covers,keys,defaults,tag.id,Long.toString(tag.id),tag.name,tag.coverUri);
        }else{
            List<Models.FolderNode> rows=FolderBrowser.flat(db.getFolderTree());
            rows.sort(Comparator.comparingLong((Models.FolderNode folder)->folder.directModified)
                    .reversed().thenComparing(folder->folder.path));
            for(Models.FolderNode folder:rows){
                long id=UUID.nameUUIDFromBytes(folder.path.getBytes(StandardCharsets.UTF_8)).getMostSignificantBits();
                while(keys.containsKey(id))id++;
                add(covers,keys,defaults,id,folder.path,folder.name,folder.coverUri);
            }
        }
        initial.addAll(defaults);
        initial.sort(ranked(db,key(category,group),keys::get,true));
        return initial;
    }

    private static void add(Map<Long,Models.MediaItem> covers,Map<Long,String> keys,List<Long> defaults,
                            long id,String key,String title,String uri){
        Models.MediaItem item=new Models.MediaItem();
        item.id=id;item.name=title;item.uri=uri==null?"":uri;
        covers.put(id,item);keys.put(id,key);defaults.add(id);
    }
    static void save(AppDatabase db,String category,long group,List<Long> ids,Map<Long,String> keys){
        JSONArray order=new JSONArray();
        for(long id:ids)if(keys.containsKey(id))order.put(keys.get(id));
        put(db.getWritableDatabase(),key(category,group),order.toString());
    }
    private static String key(String category,long group){return "tag".equals(category)?TAG_ORDER+group:FOLDER_ORDER;}
    private static Map<String,Integer> ranks(AppDatabase db,String key){
        Map<String,Integer> ranks=new HashMap<>();
        JSONArray order=order(db.getReadableDatabase(),key);
        for(int n=0;n<order.length();n++)ranks.putIfAbsent(order.optString(n),n);
        return ranks;
    }
    static Map<Long,Integer> tagRanks(AppDatabase db,long group){
        Map<Long,Integer> result=new HashMap<>();
        ranks(db,TAG_ORDER+group).forEach((id,rank)->{
            try{result.put(Long.parseLong(id),rank);}catch(NumberFormatException ignored){}
        });
        return result;
    }
    static <T> Comparator<T> ranked(AppDatabase db,String key,Function<T,String> identity,boolean ascending){
        Map<String,Integer> ranks=ranks(db,key);
        return Comparator.comparingInt(item->{
            Integer rank=ranks.get(identity.apply(item));
            return rank==null?Integer.MAX_VALUE:ascending?rank:-rank;
        });
    }
    private static JSONArray order(SQLiteDatabase db,String key){
        try(Cursor row=db.rawQuery("SELECT value FROM library_settings WHERE key=?",new String[]{key})){
            if(row.moveToFirst())return new JSONArray(row.getString(0));
        }catch(JSONException ignored){}
        return new JSONArray();
    }
    static void renameFolder(SQLiteDatabase db,String before,String after){
        JSONArray order=order(db,FOLDER_ORDER),updated=new JSONArray();
        boolean changed=false;
        for(int n=0;n<order.length();n++){
            String value=order.optString(n);
            if(value.equals(before)||value.startsWith(before+"/")){
                value=after+value.substring(before.length());changed=true;
            }
            updated.put(value);
        }
        if(changed)put(db,FOLDER_ORDER,updated.toString());
    }
    static void put(SQLiteDatabase db,String key,String value){
        db.execSQL("INSERT OR REPLACE INTO library_settings(key,value) VALUES(?,?)",new Object[]{key,value});
    }
    static Set<Long> tagPins(AppDatabase db){
        Set<Long> pins=new HashSet<>();
        try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT CAST(substr(key,8) AS INTEGER) FROM library_settings WHERE key LIKE 'tagPin:%'",null)){
            while(rows.moveToNext())pins.add(rows.getLong(0));
        }
        return pins;
    }
    static void pinTags(AppDatabase db,Collection<Long> ids,boolean pinned){
        SQLiteDatabase sql=db.getWritableDatabase();
        sql.beginTransaction();
        try{
            for(long id:ids){
                String key=TAG_PIN+id;
                if(pinned)put(sql,key,"1");
                else sql.delete("library_settings","key=?",new String[]{key});
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
}
