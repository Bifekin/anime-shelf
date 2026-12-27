package com.animeshelf.app;

import android.database.Cursor;
import android.os.CancellationSignal;
import android.database.sqlite.SQLiteDatabase;
import java.util.*;

/** Resolve live album references without freezing members or trusting stale Intent rules. */
final class AlbumRules {

    static final class CompiledRule {
        final SmartRule.Sql sql;
        final boolean timeSensitive;
        final boolean valid;
        final int dependencies;

        CompiledRule(SmartRule.Sql sql, boolean timeSensitive, boolean valid) {
            this(sql, timeSensitive, valid, CatalogRevision.ALL);
        }

        CompiledRule(SmartRule.Sql sql, boolean timeSensitive, boolean valid, int dependencies) {
            this.dependencies = dependencies;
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
        final int dependencies;

        CacheEntry(SmartRule resolved, SmartRule.Sql staticSql, boolean timeSensitive, boolean valid) {
            this.resolved = resolved;
            this.staticSql = staticSql;
            this.timeSensitive = timeSensitive;
            this.valid = valid;
            this.dependencies = AlbumRules.dependencies(resolved.conditions, resolved.groups);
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
        return compile(db,id,sharedDefs,QueryDefinition.now());
    }

    static CompiledRule compile(AppDatabase db,long id,Map<Long,Models.Album> sharedDefs,java.time.ZonedDateTime at){
        SQLiteDatabase sql=db.getReadableDatabase();
        String path=sql.getPath()+"#"+System.identityHashCode(sql);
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
            try{
                QueryDefinition.checkReferences(sql,hit.resolved,null);
                SmartRule.Sql compiled=hit.timeSensitive?QueryDefinition.compile(hit.resolved,at):hit.staticSql;
                return new CompiledRule(compiled,hit.timeSensitive,true,hit.dependencies);
            }catch(IllegalArgumentException invalid){return new CompiledRule(new SmartRule.Sql("0=1",List.of()),false,false);}
        }

        Map<Long,Models.Album> defs=sharedDefs!=null?sharedDefs:new HashMap<>();
        CacheEntry built;
        try{
            SmartRule resolved=resolve(db,id,new LinkedHashSet<>(),defs);
            boolean timeSensitive=isTimeSensitive(resolved);
            SmartRule.Sql librarySql=QueryDefinition.compile(resolved,at);
            built=new CacheEntry(resolved,timeSensitive?null:librarySql,timeSensitive,true);
            if(defRev>=0&&!hasText(resolved.conditions,resolved.groups)){
                synchronized(CACHE_LOCK){
                    if(defRev==cacheDefRev&&Objects.equals(path,cacheDbPath))CACHE.put(id,built);
                }
            }
            return new CompiledRule(librarySql,timeSensitive,true,built.dependencies);
        }catch(IllegalArgumentException e){
            // A deleted reference or unavailable platform may become valid again.
            return new CompiledRule(new SmartRule.Sql("0=1",new ArrayList<>()),false,false);
        }
    }

    // Walk the resolved rule, including expanded smart album references and parent scopes.
    static int dependencies(List<SmartRule.Condition> conditions, List<SmartRule.Group> groups) {
        int mask = 0;
        for (SmartRule.Condition c : conditions) {
            mask |= switch (c.field) {
                case "rating" -> CatalogRevision.RATING;
                case "favorite" -> CatalogRevision.FAVORITE;
                case "tag", "tagId", "tagCount", "tagGroup" -> CatalogRevision.TAGS;
                case "albumId" -> CatalogRevision.MEMBERS;
                case "video", "name", "path", "mime", "extension", "width", "height", "size",
                        "dateAdded", "dateCollected", "dateModified", "dateTaken", "duration", "aspectRatio", "megapixels",
                        "orientation", "cameraMake", "cameraModel", "lens", "iso", "aperture", "exposure",
                        "focalLength", "offline", "folder", "fullPath", "hasGps", "nestedFolder",
                        "origin", "stack" -> 0;
                default -> CatalogRevision.ALL;
            };
        }
        for (SmartRule.Group group : groups) mask |= dependencies(group.conditions, group.groups);
        return mask;
    }

    static boolean isTimeSensitive(SmartRule rule){
        return rule!=null&&hasRelativeTime(rule.conditions,rule.groups);
    }

    private static boolean hasRelativeTime(List<SmartRule.Condition> conditions,List<SmartRule.Group> groups){
        for(int i=0;i<conditions.size();i++){
            String op=conditions.get(i).op;
            SmartRule.Condition c=conditions.get(i);
            if(QueryDefinition.relative(op)||c.field.startsWith("date")&&c.value.contains("-"))return true;
        }
        for(int i=0;i<groups.size();i++){
            SmartRule.Group g=groups.get(i);
            if(hasRelativeTime(g.conditions,g.groups))return true;
        }
        return false;
    }

    static SmartRule.Sql sql(AppDatabase db,long id){return compile(db,id,null).sql;}
    static boolean hasText(List<SmartRule.Condition> cs,List<SmartRule.Group> gs){
        for(var c:cs)if("mediaText".equals(c.field))return true;
        for(var g:gs)if(hasText(g.conditions,g.groups))return true;
        return false;
    }
    static SmartRule.Sql sql(AppDatabase db,SmartRule rule){
        try{return QueryDefinition.compile(draft(db,rule,null,0),QueryDefinition.now());}
        catch(IllegalArgumentException e){return new SmartRule.Sql("0=1",List.of());}
    }
    static SmartRule resolve(AppDatabase db,long id,Set<Long> visiting){return resolve(db,id,visiting,new HashMap<>());}
    private static SmartRule resolve(AppDatabase db,long id,Set<Long> visiting,Map<Long,Models.Album> cache){
        Resolution resolution=new Resolution(db,visiting,cache,new CancellationSignal());
        return resolution.checked(resolution.album(id));
    }
    static SmartRule draft(AppDatabase db,SmartRule rule,Long parent,long ownId){
        return draft(db,rule,parent,ownId,new CancellationSignal());
    }
    static SmartRule draft(AppDatabase db,SmartRule rule,Long parent,long ownId,CancellationSignal cancel){
        Set<Long> visiting=new LinkedHashSet<>();
        if(ownId>0)visiting.add(ownId);
        Resolution resolution=new Resolution(db,visiting,new HashMap<>(),cancel);
        return resolution.checked(resolution.tree(rule,parent));
    }
    static SmartRule expand(AppDatabase db,SmartRule input,Set<Long> visiting){
        Resolution resolution=new Resolution(db,visiting,new HashMap<>(),new CancellationSignal());
        return resolution.checked(resolution.tree(input,null));
    }
    private static final class Resolution {
        final AppDatabase db;
        final Set<Long> visiting;
        final Map<Long,Models.Album> cache;
        final CancellationSignal signal;
        int remaining=400;
        Resolution(AppDatabase db,Set<Long> visiting,Map<Long,Models.Album> cache,CancellationSignal signal){
            this.db=db;this.visiting=visiting;this.cache=cache;this.signal=signal;
        }
        SmartRule checked(SmartRule result){
            signal.throwIfCanceled();
            result.validate();
            QueryDefinition.checkReferences(db.getReadableDatabase(),result,signal);
            TagQueryPlan.choose(db.getReadableDatabase(),result,signal);
            return result;
        }
        SmartRule album(long id){
            signal.throwIfCanceled();
            if(visiting.size()>=8||!visiting.add(id))throw new IllegalArgumentException("相册范围存在循环或超过 8 层引用");
            try{
                Models.Album album=cachedDefinition(db,id,cache);
                if(album==null)throw new IllegalArgumentException("引用的相册已删除");
                if(album.smart)return tree(SmartRule.fromJson(album.ruleJson),album.parentId);
                SmartRule rule=new SmartRule();
                rule.conditions.add(new SmartRule.Condition("albumId","eq",""+id));
                return rule;
            }finally{visiting.remove(id);}
        }
        SmartRule tree(SmartRule input,Long parent){
            input.validate();
            SmartRule out=new SmartRule();out.match=input.match;out.not=input.not;
            node(input.conditions,input.groups,out.conditions,out.groups);
            if(!input.parentOnly)return out;
            if(parent==null)throw new IllegalArgumentException("上级相册不存在，请重新选择范围");
            SmartRule scoped=new SmartRule();
            scoped.groups.add(group(out));scoped.groups.add(sourceGroup(album(parent)));
            return scoped;
        }
        void node(List<SmartRule.Condition> cs,List<SmartRule.Group> gs,List<SmartRule.Condition> out,List<SmartRule.Group> groups){
            for(var c:cs){
                signal.throwIfCanceled();
                if(--remaining<0)throw new IllegalArgumentException("相册引用展开过多");
                if("unavailable".equals(c.field))throw new IllegalArgumentException("条件暂不可用："+c.value);
                if("albumRef".equals(c.field)){
                    SmartRule.Group wrapper=new SmartRule.Group();
                    wrapper.match="all";wrapper.not="neq".equals(c.op);
                    wrapper.groups.add(sourceGroup(album(Long.parseLong(c.value))));
                    groups.add(wrapper);
                }else{
                    var copy=new SmartRule.Condition(c.field,c.op,c.value);
                    if("mediaText".equals(c.field))copy.resolvedText=QueryDefinition.textSpec(c.value).compileLegacy(db,signal);
                    out.add(copy);
                }
            }
            for(var g:gs){
                SmartRule.Group copy=new SmartRule.Group();
                copy.match=g.match;copy.not=g.not;copy.libraryScoped=g.libraryScoped;
                node(g.conditions,g.groups,copy.conditions,copy.groups);groups.add(copy);
            }
        }
    }
    private static SmartRule.Group sourceGroup(SmartRule rule){SmartRule.Group group=group(rule);group.libraryScoped=true;return group;}
}
