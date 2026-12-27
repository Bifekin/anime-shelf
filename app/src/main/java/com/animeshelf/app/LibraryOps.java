package com.animeshelf.app;
import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import org.json.*;
import java.util.*;

public final class LibraryOps {
    final AppDatabase db;
    public LibraryOps(Context c){db=AppDatabase.get(c);}
    public JSONObject snapshot(long id)throws Exception{
        Models.MediaItem m=db.getMedia(id);JSONArray tags=new JSONArray();
        for(Models.Tag t:db.getTagsForMedia(id))tags.put(t.name);
        return new JSONObject().put("rating",m.rating).put("favorite",m.favorite).put("tags",tags);
    }
    public interface Edit{void apply(long id)throws Exception;}
    public int edit(List<Long> ids,String label,Edit change,TaskUi.Progress progress)throws Exception{
        String group=label+":"+UUID.randomUUID();int done=0;SQLiteDatabase sql=db.getWritableDatabase();
        for(long id:ids){
            if(progress!=null){progress.check();if(done%25==0)progress.set("已处理 "+done+" / "+ids.size());}
            sql.beginTransaction();
            try{
                JSONObject before=snapshot(id);change.apply(id);JSONObject after=snapshot(id);
                if(!before.toString().equals(after.toString())){
                    {
                        Set<String> oldNames=new HashSet<>();JSONArray oldTags=before.getJSONArray("tags"),newTags=after.getJSONArray("tags");for(int i=0;i<oldTags.length();i++)oldNames.add(oldTags.getString(i));
                        for(int i=0;i<newTags.length();i++)if(!oldNames.contains(newTags.getString(i)))try(Cursor tag=sql.rawQuery("SELECT id FROM tags WHERE name=?",new String[]{newTags.getString(i)})){if(tag.moveToFirst())TagGroups.recordUse(db,tag.getLong(0),System.currentTimeMillis());}
                    }
                    ContentValues v=new ContentValues();v.put("kind",group);v.put("created_at",System.currentTimeMillis());
                    v.put("payload",new JSONObject().put("id",id).put("before",before).put("after",after).toString());sql.insertOrThrow("edit_history",null,v);
                }
                sql.setTransactionSuccessful();done++;
            }finally{sql.endTransaction();}
        }return done;
    }
    public int addAlbum(long album,List<Long> ids,TaskUi.Progress progress)throws Exception{
        int total=0;
        SQLiteDatabase sql=db.getWritableDatabase();String group="相册加入-"+UUID.randomUUID();
        for(int offset=0;offset<ids.size();offset+=200){
            if(progress!=null){progress.check();progress.set(offset+" / "+ids.size());}
            List<Long> part=new ArrayList<>(ids.subList(offset,Math.min(ids.size(),offset+200)));
            sql.beginTransaction();
            try{
                List<Long> added=new ArrayList<>();Set<Long> existing=new HashSet<>();
                List<String> marks=new ArrayList<>(),args=new ArrayList<>();args.add(""+album);for(long id:part){marks.add("?");args.add(""+id);}
                try(Cursor q=sql.rawQuery("SELECT media_id FROM album_items WHERE album_id=? AND media_id IN("+String.join(",",marks)+")",args.toArray(new String[0]))){while(q.moveToNext())existing.add(q.getLong(0));}
                for(long id:part)if(!existing.contains(id))added.add(id);
                db.addToAlbum(album,part);
                if(!added.isEmpty()){
                    JSONObject payload=new JSONObject().put("operation","album_add").put("album",album).put("added",new JSONArray(added));
                    sql.execSQL("INSERT INTO edit_history(created_at,kind,payload) VALUES(?,?,?)",new Object[]{System.currentTimeMillis(),group,payload.toString()});
                }
                sql.setTransactionSuccessful();
                total+=added.size();
            }finally{sql.endTransaction();}
        }
        return total;
    }
    public long resolveTag(String name){
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT tag_id FROM tag_aliases WHERE alias=?",new String[]{name.trim()})){if(c.moveToFirst())return c.getLong(0);}
        return db.createTag(name);
    }
}
