package com.animeshelf.app;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import org.json.*;
import java.util.*;

/** A reversible tagging draft. Reading, searching and creating draft tags never writes to the library. */
final class TagDraft {
    static final int KEEP=0,ADD=1,REMOVE=-1,NONE=0,SOME=1,ALL=2;
    final List<Long> media;
    final Map<Long,Models.Tag> tags=new LinkedHashMap<>();
    final Map<Long,Integer> counts;final Map<Long,Integer> changes=new LinkedHashMap<>();
    final Set<Long> touched=new LinkedHashSet<>();
    final Map<String,Long> names=new HashMap<>();final Map<Long,Set<Long>> memberships=new HashMap<>();
    final Map<Long,String> searchable=new HashMap<>();long next=-1;
    TagDraft(List<Long> ids,Map<Long,Integer> summary){media=new ArrayList<>(new LinkedHashSet<>(ids));counts=new HashMap<>(summary);}
    static TagDraft load(AppDatabase db,List<Long> ids){
        TagDraft draft=new TagDraft(ids,BatchTagEditor.counts(db,new ArrayList<>(new LinkedHashSet<>(ids))));
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT id,name,color FROM tags ORDER BY name COLLATE NOCASE,id",null)){
            while(q.moveToNext()){Models.Tag tag=new Models.Tag();tag.id=q.getLong(0);tag.name=q.getString(1);tag.color=TagColors.parse(q.getString(2));draft.register(tag);}
        }
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT tag_id,alias FROM tag_aliases",null)){
            while(q.moveToNext()){long id=q.getLong(0);String alias=q.getString(1);draft.names.putIfAbsent(alias,id);draft.searchable.merge(id,"\n"+alias.toLowerCase(Locale.ROOT),(a,b)->a+b);}
        }
        try(Cursor q=db.getReadableDatabase().rawQuery("SELECT tag_id,group_id FROM tag_group_items",null)){
            while(q.moveToNext())draft.memberships.computeIfAbsent(q.getLong(0),k->new HashSet<>()).add(q.getLong(1));
        }
        return draft;
    }
    void register(Models.Tag tag){tags.put(tag.id,tag);names.put(tag.name,tag.id);searchable.put(tag.id,tag.name.toLowerCase(Locale.ROOT));}
    int original(long id){return counts.getOrDefault(id,0);}
    int amount(long id){int action=changes.getOrDefault(id,KEEP);return action==ADD?media.size():action==REMOVE?0:original(id);}
    int state(long id){int count=amount(id);return count==0?NONE:count==media.size()?ALL:SOME;}
    void set(long id,int action){
        if(!tags.containsKey(id))throw new IllegalArgumentException("标签已变化，请重新打开标注页");
        if(action==ADD&&original(id)==media.size()||action==REMOVE&&original(id)==0)action=KEEP;
        if(action!=KEEP)touched.add(id);
        // KEEP leaves the original media-to-tag associations out of the save entirely.
        if(action==KEEP)changes.remove(id);else changes.put(id,action);
    }
    void toggle(long id,boolean removeOnly){
        int action=changes.getOrDefault(id,KEEP);
        if(removeOnly){set(id,action==REMOVE?KEEP:REMOVE);return;}
        if(original(id)>0&&original(id)<media.size())set(id,action==KEEP?ADD:action==ADD?REMOVE:KEEP);
        else set(id,action==KEEP?(original(id)==0?ADD:REMOVE):KEEP);
    }
    long add(String raw){
        String name=raw==null?"":raw.trim();if(name.isEmpty())throw new IllegalArgumentException("请输入标签名");
        Long id=names.get(name);if(id==null){Models.Tag t=new Models.Tag();t.id=next--;t.name=name;t.color=TagColors.randomColor();register(t);id=t.id;}set(id,ADD);return id;
    }
    boolean dirty(){return !changes.isEmpty();}
    boolean current(long id){return original(id)>0||touched.contains(id);}
    String label(long id){return tags.get(id).name;}
    List<Long> candidates(long group,String text){
        String query=text.trim().toLowerCase(Locale.ROOT);
        List<Long> out=new ArrayList<>();for(long id:tags.keySet()){Set<Long> groups=memberships.getOrDefault(id,Collections.emptySet());boolean member=group==TagGroups.ALL||(group==TagGroups.UNGROUPED?groups.isEmpty():groups.contains(group));if(member&&searchable.getOrDefault(id,"").contains(query))out.add(id);}return out;
    }
    String json()throws JSONException{
        JSONArray draft=new JSONArray(),actions=new JSONArray();for(Models.Tag t:tags.values())if(t.id<0)draft.put(new JSONArray().put(t.id).put(t.name).put(t.color));
        for(Map.Entry<Long,Integer> e:changes.entrySet())actions.put(new JSONArray().put(e.getKey()).put(e.getValue()));
        JSONArray visited=new JSONArray();for(long id:touched)visited.put(id);
        return new JSONObject().put("new",draft).put("changes",actions).put("touched",visited).toString();
    }
    void restore(String raw)throws JSONException{
        if(raw==null||raw.isEmpty())return;JSONObject saved=new JSONObject(raw);JSONArray added=saved.getJSONArray("new");
        Map<Long,Long> resolved=new HashMap<>();
        for(int i=0;i<added.length();i++){JSONArray row=added.getJSONArray(i);Models.Tag tag=new Models.Tag();tag.id=row.getLong(0);tag.name=row.getString(1);tag.color=row.optInt(2,0);if(tag.color==0)tag.color=TagColors.randomColor();if(tag.id>=0)throw new JSONException("草稿标签无效");Long existing=names.get(tag.name);if(existing!=null){resolved.put(tag.id,existing);continue;}register(tag);next=Math.min(next,tag.id-1);}
        JSONArray actions=saved.getJSONArray("changes");for(int i=0;i<actions.length();i++){JSONArray row=actions.getJSONArray(i);long id=row.getLong(0);id=resolved.getOrDefault(id,id);int action=row.getInt(1);if(action!=ADD&&action!=REMOVE)throw new JSONException("草稿操作无效");if(!tags.containsKey(id))throw new JSONException("草稿中的标签已被删除，请重新标注");set(id,action);}
        JSONArray visited=saved.optJSONArray("touched");if(visited!=null)for(int i=0;i<visited.length();i++){long id=visited.getLong(i);if(tags.containsKey(id))touched.add(id);}
    }
    int commit(Context context,TaskUi.Progress progress)throws Exception{
        if(!dirty())return 0;AppDatabase db=AppDatabase.get(context);SQLiteDatabase sql=db.getWritableDatabase();
        synchronized(SidecarManager.LOCK){sql.beginTransaction();try{
            BulkMetadataEdit.validate(db,media,progress);
            List<Long> add=new ArrayList<>(),remove=new ArrayList<>();
            for(Map.Entry<Long,Integer> e:changes.entrySet()){
                if(progress!=null)progress.check();long id=e.getKey();if(id>0&&db.getTag(id)==null)throw new IllegalArgumentException("所选标签已变化，请重新打开标注页");
                if(e.getValue()==ADD){Models.Tag tag=tags.get(id);add.add(id>0?id:db.createTag(tag.name,tag.color));}else if(id>0)remove.add(id);
            }
            int count=BulkMetadataEdit.tags(db,media,add,remove,progress);
            if(progress!=null)progress.check();sql.setTransactionSuccessful();return count;
        }finally{sql.endTransaction();}}
    }
}
