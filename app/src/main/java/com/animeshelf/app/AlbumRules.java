package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;

/** Resolve live album references without freezing members or trusting stale Intent rules. */
final class AlbumRules {

    static final class CompiledRule {
        final SmartRule.Sql sql;
        final boolean timeSensitive;
        final boolean valid;

        CompiledRule(SmartRule.Sql sql, boolean timeSensitive, boolean valid) {
            this.sql = sql;
            this.timeSensitive = timeSensitive;
            this.valid = valid;
        }
    }

    private static final class CacheEntry {
        final SmartRule resolved;
        final SmartRule.Sql staticSql;
        final boolean timeSensitive;
        final boolean valid;

        CacheEntry(SmartRule resolved, SmartRule.Sql staticSql, boolean timeSensitive, boolean valid) {
            this.resolved = resolved;
            this.staticSql = staticSql;
            this.timeSensitive = timeSensitive;
            this.valid = valid;
        }
    }

    private static final int CACHE_LIMIT = 256;
    private static final Object CACHE_LOCK = new Object();
    private static String cacheDbPath;
    private static long cacheDefRev = Long.MIN_VALUE;
    private static final LinkedHashMap<Long, CacheEntry> CACHE = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, CacheEntry> eldest) {
            return size() > CACHE_LIMIT;
        }
    };

    static void invalidateCache() {
        synchronized (CACHE_LOCK) {
            CACHE.clear();
            cacheDefRev = Long.MIN_VALUE;
            cacheDbPath = null;
        }
    }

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

    static CompiledRule compile(AppDatabase db,long id,Map<Long,Models.Album> sharedDefs){
        SQLiteDatabase sql=db.getReadableDatabase();
        String path=sql.getPath();
        long defRev=LibrarySchema.readAlbumDefRevision(sql);
        CacheEntry hit=null;
        if(defRev>=0){
            synchronized(CACHE_LOCK){
                if(defRev==cacheDefRev&&Objects.equals(path,cacheDbPath)){
                    hit=CACHE.get(id);
                }else{
                    CACHE.clear();
                    cacheDefRev=defRev;
                    cacheDbPath=path;
                }
            }
        }
        if(hit!=null){
            if(!hit.valid)return new CompiledRule(new SmartRule.Sql("0=1",new ArrayList<>()),false,false);
            SmartRule.Sql compiled=hit.timeSensitive?hit.resolved.toLibrarySql():hit.staticSql;
            return new CompiledRule(compiled,hit.timeSensitive,true);
        }

        Map<Long,Models.Album> defs=sharedDefs!=null?sharedDefs:new HashMap<>();
        CacheEntry built;
        try{
            SmartRule resolved=resolve(db,id,new LinkedHashSet<>(),defs);
            boolean timeSensitive=isTimeSensitive(resolved);
            SmartRule.Sql librarySql=resolved.toLibrarySql();
            built=new CacheEntry(resolved,timeSensitive?null:librarySql,timeSensitive,true);
            if(defRev>=0){
                synchronized(CACHE_LOCK){
                    if(defRev==cacheDefRev&&Objects.equals(path,cacheDbPath))CACHE.put(id,built);
                }
            }
            return new CompiledRule(librarySql,timeSensitive,true);
        }catch(IllegalArgumentException e){
            built=new CacheEntry(null,null,false,false);
            if(defRev>=0){
                synchronized(CACHE_LOCK){
                    if(defRev==cacheDefRev&&Objects.equals(path,cacheDbPath))CACHE.put(id,built);
                }
            }
            return new CompiledRule(new SmartRule.Sql("0=1",new ArrayList<>()),false,false);
        }
    }

    static boolean isTimeSensitive(SmartRule rule){
        return rule!=null&&hasRelativeTime(rule.conditions,rule.groups);
    }

    private static boolean hasRelativeTime(List<SmartRule.Condition> conditions,List<SmartRule.Group> groups){
        for(int i=0;i<conditions.size();i++){
            String op=conditions.get(i).op;
            if(op!=null&&op.startsWith("last"))return true;
        }
        for(int i=0;i<groups.size();i++){
            SmartRule.Group g=groups.get(i);
            if(hasRelativeTime(g.conditions,g.groups))return true;
        }
        return false;
    }

    static SmartRule.Sql sql(AppDatabase db,long id){return compile(db,id,null).sql;}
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
