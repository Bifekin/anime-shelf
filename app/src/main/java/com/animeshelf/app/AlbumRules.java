package com.animeshelf.app;

import android.database.Cursor;
import java.util.*;

/** Resolve live album references without freezing members or trusting stale Intent rules. */
final class AlbumRules {
    static Models.Album definition(AppDatabase db,long id){
        try(Cursor c=db.getReadableDatabase().rawQuery("SELECT a.*,0 AS cnt,0 AS child_cnt FROM albums a WHERE id=?",new String[]{""+id})){return c.moveToFirst()?db.readAlbum(c):null;}
    }
    static List<Models.Album> definitions(AppDatabase db){
        List<Models.Album> rows=new ArrayList<>();
        try(Cursor c=db.getReadableDatabase().rawQuery(
                "SELECT a.*,0 AS cnt,0 AS child_cnt FROM albums a ORDER BY sort_order,name COLLATE NOCASE,id",null)){
            while(c.moveToNext())rows.add(db.readAlbum(c));
        }
        return rows;
    }
    static SmartRule.Group group(SmartRule rule){SmartRule.Group g=new SmartRule.Group();g.match=rule.match;g.not=rule.not;g.conditions.addAll(rule.conditions);g.groups.addAll(rule.groups);return g;}
    private static Models.Album cachedDefinition(AppDatabase db,long id,Map<Long,Models.Album> cache){
        if(cache.containsKey(id))return cache.get(id);
        Models.Album album=definition(db,id);
        cache.put(id,album);
        return album;
    }
    static SmartRule.Sql sql(AppDatabase db,long id){try{return resolve(db,id,new LinkedHashSet<>(),new HashMap<>()).toLibrarySql();}catch(IllegalArgumentException e){return new SmartRule.Sql("0=1",new ArrayList<>());}}
    static SmartRule.Sql sql(AppDatabase db,SmartRule rule){try{if(rule.parentOnly)throw new IllegalArgumentException("需要上级相册范围");return expand(db,rule,new LinkedHashSet<>(),new HashMap<>()).toLibrarySql();}catch(IllegalArgumentException e){return new SmartRule.Sql("0=1",new ArrayList<>());}}
    static SmartRule resolve(AppDatabase db,long id,Set<Long> visiting){return resolve(db,id,visiting,new HashMap<>());}
    private static SmartRule resolve(AppDatabase db,long id,Set<Long> visiting,Map<Long,Models.Album> cache){
        if(visiting.size()>=8||!visiting.add(id))throw new IllegalArgumentException("相册范围存在循环或超过 8 层引用");
        try{Models.Album album=cachedDefinition(db,id,cache);if(album==null)throw new IllegalArgumentException("引用的相册已删除");
            if(!album.smart){SmartRule rule=new SmartRule();rule.conditions.add(new SmartRule.Condition("albumId","eq",""+id));return rule;}
            SmartRule rule=SmartRule.fromJson(album.ruleJson);rule.validate();return draft(db,rule,album.parentId,visiting,cache);
        }finally{visiting.remove(id);}
    }
    static SmartRule draft(AppDatabase db,SmartRule rule,Long parent,long ownId){Set<Long> visiting=new LinkedHashSet<>();if(ownId>0)visiting.add(ownId);return draft(db,rule,parent,visiting,new HashMap<>());}
    private static SmartRule draft(AppDatabase db,SmartRule rule,Long parent,Set<Long> visiting,Map<Long,Models.Album> cache){
        SmartRule out=expand(db,rule,visiting,cache);if(rule.parentOnly){if(parent==null)throw new IllegalArgumentException("上级相册不存在，请重新选择范围");SmartRule scoped=new SmartRule();scoped.groups.add(group(out));scoped.groups.add(sourceGroup(resolve(db,parent,visiting,cache)));scoped.validate();return scoped;}return out;
    }
    static SmartRule expand(AppDatabase db,SmartRule input,Set<Long> visiting){return expand(db,input,visiting,new HashMap<>());}
    private static SmartRule expand(AppDatabase db,SmartRule input,Set<Long> visiting,Map<Long,Models.Album> cache){
        input.validate();SmartRule out=new SmartRule();out.match=input.match;out.not=input.not;expandNode(db,input.conditions,input.groups,out.conditions,out.groups,visiting,cache);out.validate();return out;
    }
    private static void expandNode(AppDatabase db,List<SmartRule.Condition> cs,List<SmartRule.Group> gs,List<SmartRule.Condition> out,List<SmartRule.Group> groups,Set<Long> visiting,Map<Long,Models.Album> cache){
        for(SmartRule.Condition c:cs){if("unavailable".equals(c.field))throw new IllegalArgumentException("条件暂不可用："+c.value);if("albumRef".equals(c.field)){SmartRule referenced=resolve(db,Long.parseLong(c.value),visiting,cache);SmartRule.Group wrapper=new SmartRule.Group();wrapper.match="all";wrapper.not="neq".equals(c.op);wrapper.groups.add(sourceGroup(referenced));groups.add(wrapper);}else out.add(new SmartRule.Condition(c.field,c.op,c.value));}
        for(SmartRule.Group g:gs){SmartRule.Group copy=new SmartRule.Group();copy.match=g.match;copy.not=g.not;copy.libraryScoped=g.libraryScoped;expandNode(db,g.conditions,g.groups,copy.conditions,copy.groups,visiting,cache);groups.add(copy);}
    }
    private static SmartRule.Group sourceGroup(SmartRule rule){SmartRule.Group group=group(rule);group.libraryScoped=true;return group;}
}
