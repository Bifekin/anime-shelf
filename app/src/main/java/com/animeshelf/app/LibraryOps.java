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
        String group=(label.startsWith("导入-")||label.startsWith("审核-"))?label:label+":"+UUID.randomUUID();int done=0;SQLiteDatabase sql=db.getWritableDatabase();
        for(long id:ids){
            if(progress!=null){progress.check();if(done%25==0)progress.set("已处理 "+done+" / "+ids.size());}
            sql.beginTransaction();
            try{
                JSONObject before=snapshot(id);change.apply(id);JSONObject after=snapshot(id);
                if(!before.toString().equals(after.toString())){
                    if(!label.startsWith("导入-")&&!label.startsWith("审核-")){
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
    void applySnapshot(long id,JSONObject s)throws Exception{
        db.setRating(id,s.getInt("rating"));db.setFavorite(id,s.getBoolean("favorite"));
        db.getWritableDatabase().delete("media_tags","media_id=?",new String[]{""+id});
        JSONArray tags=s.getJSONArray("tags");for(int i=0;i<tags.length();i++)db.addTagToMedia(id,tags.getString(i),"MANUAL",1);
    }
    public void addAlbum(long album,List<Long> ids,TaskUi.Progress progress)throws Exception{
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
            }finally{sql.endTransaction();}
        }
    }
    public String undo(TaskUi.Progress progress)throws Exception{
        SQLiteDatabase sql=db.getWritableDatabase();String kind;
        try(Cursor q=sql.rawQuery("SELECT kind FROM edit_history WHERE undone=0 ORDER BY id DESC LIMIT 1",null)){
            if(!q.moveToFirst())return "没有可撤销的标注操作";kind=q.getString(0);
        }
        int done=0,conflicts=0;long beforeId=Long.MAX_VALUE;
        while(true){
            List<Object[]> batch=new ArrayList<>();
            try(Cursor q=sql.rawQuery("SELECT id,payload FROM edit_history WHERE kind=? AND undone=0 AND id<? ORDER BY id DESC LIMIT 128",new String[]{kind,""+beforeId})){
                while(q.moveToNext())batch.add(new Object[]{q.getLong(0),q.getString(1)});
            }if(batch.isEmpty())break;
            for(Object[] row:batch){
                progress.check();beforeId=(Long)row[0];JSONObject e=new JSONObject((String)row[1]);
                if("album_add".equals(e.optString("operation"))){JSONArray added=e.getJSONArray("added");List<Long> ids=new ArrayList<>();for(int i=0;i<added.length();i++)ids.add(added.getLong(i));sql.beginTransaction();try{db.removeFromAlbum(e.getLong("album"),ids);sql.execSQL("UPDATE edit_history SET undone=1 WHERE id=?",new Object[]{row[0]});sql.setTransactionSuccessful();done+=ids.size();}finally{sql.endTransaction();}continue;}
                if("album_remove".equals(e.optString("operation"))){sql.beginTransaction();try{int restored=AlbumMembers.undoRemove(db,e);done+=restored;conflicts+=e.getJSONArray("removed").length()-restored;sql.execSQL("UPDATE edit_history SET undone=1 WHERE id=?",new Object[]{row[0]});sql.setTransactionSuccessful();}finally{sql.endTransaction();}continue;}
                long id=e.getLong("id");
                sql.beginTransaction();
                try{
                    if(db.getMedia(id)==null||!snapshot(id).toString().equals(e.getJSONObject("after").toString())){conflicts++;continue;}
                    applySnapshot(id,e.getJSONObject("before"));sql.execSQL("UPDATE edit_history SET undone=1 WHERE id=?",new Object[]{row[0]});sql.setTransactionSuccessful();done++;
                }finally{sql.endTransaction();}
            }
        }return "已撤销 "+done+" 张；因后续修改跳过 "+conflicts+" 张";
    }
    public void alias(long tag,String alias){
        String clean=alias.trim();if(clean.isEmpty())throw new IllegalArgumentException("别名不能为空");
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT id FROM tags WHERE name=? AND id<>?",new String[]{clean,""+tag})){
            if(c.moveToFirst())throw new IllegalArgumentException("该名称已被其他标签使用");
        }
        ContentValues v=new ContentValues();v.put("tag_id",tag);v.put("alias",clean);db.getWritableDatabase().insertOrThrow("tag_aliases",null,v);
    }
    public long resolveTag(String name){
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT tag_id FROM tag_aliases WHERE alias=?",new String[]{name.trim()})){if(c.moveToFirst())return c.getLong(0);}
        return db.createTag(name);
    }
    static void remap(List<SmartRule.Condition> conditions,List<SmartRule.Group> groups,long from,long to){
        for(SmartRule.Condition c:conditions){if("tagId".equals(c.field)&&(""+from).equals(c.value))c.value=""+to;if("queryScope".equals(c.field)){LibraryQuery q=SmartSource.parse(c.value);if("tag".equals(q.mode)&&q.id==from){q.id=to;c.value=q.json();}}}
        for(SmartRule.Group g:groups)remap(g.conditions,g.groups,from,to);
    }
    public void mergeTag(long from,long to)throws Exception{
        if(from==to)throw new Exception("请选择不同标签");SQLiteDatabase sql=db.getWritableDatabase();sql.beginTransaction();
        try{
            Models.Tag old=db.getTag(from),target=db.getTag(to);if(old==null||target==null)throw new Exception("标签不存在");
            sql.execSQL("INSERT OR IGNORE INTO media_tags SELECT media_id,?,source,confidence,confirmed FROM media_tags WHERE tag_id=?",new Object[]{to,from});
            sql.execSQL("UPDATE tag_aliases SET tag_id=? WHERE tag_id=?",new Object[]{to,from});
            sql.execSQL("UPDATE tag_group_items SET tag_id=? WHERE tag_id=? AND NOT EXISTS(SELECT 1 FROM tag_group_items b WHERE b.group_id=tag_group_items.group_id AND b.tag_id=?)",new Object[]{to,from,to});
            sql.execSQL("INSERT OR IGNORE INTO tag_usage(tag_id) SELECT ? WHERE EXISTS(SELECT 1 FROM tag_usage WHERE tag_id=?)",new Object[]{to,from});
            sql.execSQL("UPDATE tag_usage SET last_used=MAX(last_used,COALESCE((SELECT last_used FROM tag_usage WHERE tag_id=?),0)),use_count=use_count+COALESCE((SELECT use_count FROM tag_usage WHERE tag_id=?),0) WHERE tag_id=?",new Object[]{from,from,to});
            sql.delete("tags","id=?",new String[]{""+from});alias(to,old.name);
            List<Object[]> rules=new ArrayList<>();
            try(Cursor c=sql.rawQuery("SELECT id,rule_json FROM albums WHERE is_smart=1",null)){while(c.moveToNext())rules.add(new Object[]{c.getLong(0),c.getString(1)});}
            for(Object[] row:rules){SmartRule rule=SmartRule.fromJson((String)row[1]);if(rule.error==null){
                remap(rule.conditions,rule.groups,from,to);sql.execSQL("UPDATE albums SET rule_json=? WHERE id=?",new Object[]{rule.toJson(),row[0]});
            }}
            List<Object[]> links=new ArrayList<>();
            try(Cursor c=sql.rawQuery("SELECT id,spec FROM bookmarks",null)){while(c.moveToNext())links.add(new Object[]{c.getLong(0),c.getString(1)});}
            for(Object[] row:links){LibraryQuery query=LibraryQuery.parse((String)row[1]);if("tag".equals(query.mode)&&query.id==from)query.id=to;
                if("smart".equals(query.mode)){SmartRule rule=SmartRule.fromJson(query.rule);if(rule.error==null){remap(rule.conditions,rule.groups,from,to);query.rule=rule.toJson();}}
                sql.execSQL("UPDATE bookmarks SET spec=? WHERE id=?",new Object[]{query.json(),row[0]});
            }
            sql.setTransactionSuccessful();
        }finally{sql.endTransaction();}
    }
}
