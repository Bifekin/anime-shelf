package com.animeshelf.app;

import android.os.CancellationSignal;
import java.util.*;

/** Additional constraints only. The immutable entry query is always the first predicate. */
record ShuffleScope(Set<String> folders,boolean children,Map<Long,Boolean> albums,Set<Long> tags,Set<Long> groups) {
    static final int LIMIT=200;
    static final ShuffleScope NONE=new ShuffleScope(Set.of(),true,Map.of(),Set.of(),Set.of());
    static final Names BLANK=new Names(Map.of(),Map.of(),Map.of());
    record Names(Map<Long,String> albums,Map<Long,String> tags,Map<Long,String> groups){
        Names {
            albums=ordered(albums);
            tags=ordered(tags);
            groups=ordered(groups);
        }
        private static String first(Map<Long,String> names){return names.isEmpty()?"":names.values().iterator().next();}
        String album(){return first(albums);}
        String tag(){return first(tags);}
        String group(){return first(groups);}
    }

    /** Recovery draft only. Never run a query using the relaxed scope without confirmation. */
    static final class Missing extends IllegalArgumentException {
        final ShuffleScope remaining;
        Missing(ShuffleScope remaining,String fields){
            super(fields+"已失效，其他条件已保留");
            this.remaining=remaining;
        }
    }

    static final class TooComplex extends IllegalArgumentException {
        TooComplex(){super("组合条件过多，请减少智能相册或简化原范围");}
    }

    ShuffleScope {
        folders=ordered(folders);
        albums=ordered(albums);
        tags=ordered(tags);
        groups=ordered(groups);
        for(String key:folders){
            int bar=key.indexOf('|');
            if(bar<=0||key.length()>4096||key.indexOf('\0')>=0||key.substring(0,bar).isBlank()
                    ||key.substring(0,bar).contains("/"))throw new IllegalArgumentException("文件夹范围无效");
            String path=key.substring(bar+1);
            if(!path.isEmpty()&&!path.equals(FolderUtils.normalize(path)))
                throw new IllegalArgumentException("文件夹范围无效");
            for(String part:path.split("/"))if(part.equals(".")||part.equals(".."))
                throw new IllegalArgumentException("文件夹范围无效");
        }
        for(var ids:List.of(albums.keySet(),tags,groups))
            for(long id:ids)if(id<=0)throw new IllegalArgumentException("随机浏览范围无效");
    }

    // Legacy single selections always included descendant folders.
    ShuffleScope(String folder,long album,boolean smart,long tag,long group){
        this("".equals(folder)?Set.of():Collections.singleton(folder),true,
                album==0&&!smart?Map.of():Map.of(album,smart),tag==0?Set.of():Set.of(tag),group==0?Set.of():Set.of(group));
    }

    private static <T> Set<T> ordered(Set<T> input){
        if(input==null||input.size()>LIMIT)throw new IllegalArgumentException("每类最多选择 200 项");
        var copy=new LinkedHashSet<>(input);
        if(copy.contains(null))throw new IllegalArgumentException("随机浏览范围无效");
        return Collections.unmodifiableSet(copy);
    }
    private static <T> Map<Long,T> ordered(Map<Long,T> input){
        if(input==null||input.size()>LIMIT)throw new IllegalArgumentException("每类最多选择 200 项");
        var copy=new LinkedHashMap<>(input);
        if(copy.containsKey(null)||copy.containsValue(null))throw new IllegalArgumentException("随机浏览范围无效");
        return Collections.unmodifiableMap(copy);
    }

    boolean empty(){return folders.isEmpty()&&albums.isEmpty()&&tags.isEmpty()&&groups.isEmpty();}

    Names describe(AppDatabase db,CancellationSignal signal){
        signal.throwIfCanceled();
        if(empty())return BLANK;
        var remaining=new LinkedHashSet<>(folders);
        var checked=new HashMap<String,Boolean>();
        for(String key:folders){
            signal.throwIfCanceled();
            String volume=key.substring(0,key.indexOf('|')).toLowerCase(Locale.ROOT);
            if(!checked.computeIfAbsent(volume,v->{
                var q=new LibraryQuery();q.mode="folder";q.folder=v+"|";
                try{ImageScope.checkVolumes(db,q);return true;}
                catch(IllegalArgumentException unavailable){return false;}
            }))remaining.remove(key);
        }
        var albumNames=albumNames(db,signal);
        var tagNames=names(db,"tags",tags,signal);
        var groupNames=names(db,"tag_groups",groups,signal);
        var missing=new StringJoiner("、");
        if(remaining.size()!=folders.size())missing.add("文件夹");
        if(albumNames.size()!=albums.size())missing.add("相册");
        if(tagNames.size()!=tags.size())missing.add("标签");
        if(groupNames.size()!=groups.size())missing.add("标签组");
        if(missing.length()>0){
            var valid=new LinkedHashMap<>(albums);
            valid.keySet().retainAll(albumNames.keySet());
            throw new Missing(new ShuffleScope(remaining,children,valid,tagNames.keySet(),groupNames.keySet()),missing.toString());
        }
        return new Names(albumNames,tagNames,groupNames);
    }

    // Only validated positive integer IDs are rendered. Paths and rule values remain bound parameters.
    private static String ids(Collection<Long> values){
        var list=new StringJoiner(",","(",")");
        for(long id:values)list.add(Long.toString(id));
        return list.toString();
    }

    private static Map<Long,String> names(AppDatabase db,String table,Set<Long> ids,CancellationSignal signal){
        if(ids.isEmpty())return Map.of();
        var found=new HashMap<Long,String>();
        try(var rows=db.getReadableDatabase().rawQuery("SELECT id,name FROM "+table+" WHERE id IN "+ids(ids),null,signal)){
            while(rows.moveToNext())found.put(rows.getLong(0),rows.getString(1));
        }
        var result=new LinkedHashMap<Long,String>();
        for(long id:ids)if(found.containsKey(id))result.put(id,found.get(id));
        return result;
    }

    // Resolve shared ancestors once, including names of identically named sibling branches.
    private record Album(String name,long parent,boolean smart){}
    private Map<Long,String> albumNames(AppDatabase db,CancellationSignal signal){
        if(albums.isEmpty())return Map.of();
        var tree=new HashMap<Long,Album>();
        String sql="WITH RECURSIVE paths(id) AS (SELECT id FROM albums WHERE id IN "+ids(albums.keySet())
                +" UNION SELECT a.parent_id FROM albums a JOIN paths p ON a.id=p.id WHERE a.parent_id IS NOT NULL)"
                +" SELECT id,name,parent_id,is_smart FROM albums WHERE id IN(SELECT id FROM paths)";
        try(var rows=db.getReadableDatabase().rawQuery(sql,null,signal)){
            while(rows.moveToNext())tree.put(rows.getLong(0),new Album(rows.getString(1),rows.getLong(2),rows.getInt(3)!=0));
        }
        var result=new LinkedHashMap<Long,String>();
        for(long id:albums.keySet()){
            signal.throwIfCanceled();
            var leaf=tree.get(id);
            if(leaf==null||leaf.smart!=albums.get(id))continue;
            var path=new ArrayDeque<String>();
            long owner=id;
            while(owner!=0&&tree.containsKey(owner)&&path.size()<64){
                var node=tree.get(owner);
                path.addFirst(node.name);
                owner=node.parent;
            }
            if(owner==0)result.put(id,String.join(" / ",path));
        }
        return result;
    }

    SmartRule.Sql and(AppDatabase db,SmartRule.Sql base,boolean point,CancellationSignal signal){
        signal.throwIfCanceled();
        if(empty())return base;
        var where=new StringBuilder("(").append(base.where).append(")");
        var args=new ArrayList<>(base.args);
        boolean indexed=base instanceof GlobalSearch.IdFilter;
        if(!folders.isEmpty()){
            var part=folderSql(point);
            where.append(" AND (").append(part.where).append(')');
            args.addAll(part.args);
            indexed|=part instanceof GlobalSearch.IdFilter;
        }
        if(!albums.isEmpty()){
            var ordinary=new ArrayList<Long>();
            var smart=new ArrayList<Long>();
            albums.forEach((id,dynamic)->(dynamic?smart:ordinary).add(id));
            var any=new StringJoiner(" OR "," AND (",")");
            if(!ordinary.isEmpty())any.add(membership(point,"album_items","album_id",ordinary));
            // Retain the ID-driven plan only if every alternative can drive a row-ID lookup.
            indexed|=smart.isEmpty()||smartAlbums(db,signal,smart,point,any,args);
            where.append(any);
        }
        if(!tags.isEmpty()){
            where.append(" AND ").append(membership(point,"media_tags","tag_id",tags));
            indexed=true;
        }
        if(!groups.isEmpty()){
            String groupIds=ids(groups);
            where.append(" AND ").append(point
                    ?"EXISTS(SELECT 1 FROM media_tags mt CROSS JOIN tag_group_items gi ON gi.tag_id=mt.tag_id"
                       +" WHERE mt.media_id=m.id AND gi.group_id IN "+groupIds+")"
                    :"m.id IN(SELECT mt.media_id FROM tag_group_items gi JOIN media_tags mt ON mt.tag_id=gi.tag_id"
                       +" WHERE gi.group_id IN "+groupIds+")");
            indexed=true;
        }
        checkSize(args,where.length());
        return indexed?new GlobalSearch.IdFilter(where.toString(),args):new SmartRule.Sql(where.toString(),args);
    }

    // Candidate scans read membership via the reverse index. Small windows probe the current ID.
    private static String membership(boolean point,String table,String key,Collection<Long> selected){
        String from=" FROM "+table+" rel WHERE rel."+key+" IN "+ids(selected);
        return point?"EXISTS(SELECT 1"+from+" AND rel.media_id=m.id)":"m.id IN(SELECT rel.media_id"+from+")";
    }

    private static void checkSize(List<String> args,int length){
        if(args.size()>900||length>250000)throw new TooComplex();
    }

    private boolean smartAlbums(AppDatabase db,CancellationSignal signal,List<Long> smart,boolean point,
                                StringJoiner any,List<String> args){
        var missing=new LinkedHashSet<>(smart);
        boolean indexed=true;
        var now=QueryDefinition.now();
        String sql="SELECT id,parent_id,rule_json FROM albums WHERE is_smart=1 AND id IN "+ids(smart);
        try(var rows=db.getReadableDatabase().rawQuery(sql,null,signal)){
            while(rows.moveToNext()){
                signal.throwIfCanceled();
                long id=rows.getLong(0);
                Long parent=rows.isNull(1)?null:rows.getLong(1);
                SmartRule.Sql part;
                try{
                    var rule=AlbumRules.draft(db,SmartRule.fromJson(rows.getString(2)),parent,id,signal);
                    if(point)markPoint(rule.conditions,rule.groups);
                    part=QueryDefinition.compile(rule,now);
                }catch(IllegalArgumentException invalid){continue;}
                missing.remove(id);
                indexed&=part instanceof GlobalSearch.IdFilter;
                any.add("("+part.where+")");
                args.addAll(part.args);
                checkSize(args,any.length());
            }
        }
        if(!missing.isEmpty()){
            var valid=new LinkedHashMap<>(albums);
            valid.keySet().removeAll(missing);
            throw new Missing(new ShuffleScope(folders,children,valid,tags,groups),"智能相册");
        }
        return indexed;
    }

    private static void markPoint(List<SmartRule.Condition> terms,List<SmartRule.Group> nested){
        for(var c:terms)if("tagId".equals(c.field)||SmartTagRules.matches(c)||"tagGroup".equals(c.field)
                ||"albumId".equals(c.field)||"origin".equals(c.field))c.anchorTag=TagQueryPlan.POINT_LOOKUP;
        for(var child:nested)markPoint(child.conditions,child.groups);
    }

    private SmartRule.Sql folderSql(boolean point){
        if(folders.size()<=12){
            var condition=new SmartRule.Condition("folder","in",SmartValues.folders(folders,children));
            return SmartValues.folderSql(condition,false);
        }
        // Avoid one five-binding OR branch per tree and avoid writing a persistent directory cache.
        // IN deduplicates a parent and its children. Point lookups never enumerate the full library.
        var args=new ArrayList<String>();
        var rows=new StringJoiner(",");
        for(String key:folders){
            int bar=key.indexOf('|');
            rows.add("(?,?)");
            args.add(key.substring(0,bar));
            args.add(key.substring(bar+1));
        }
        String roots="WITH roots(volume,path) AS (VALUES "+rows+") ";
        String alias=point?"m":"d";
        String from=point?"SELECT 1 FROM roots r":"SELECT d.id FROM roots r CROSS JOIN media d INDEXED BY idx_media_folder_lookup";
        from+=" WHERE "+alias+".volume=r.volume COLLATE NOCASE AND ";
        String relative="COALESCE("+alias+".relative_path,'')";
        String key=alias+".folder_key";
        String union=from+"r.path=''"+(children?"":" AND "+relative+"=''")
                +" UNION ALL "+from+"r.path<>'' AND "+key+"=r.path AND (r.path<>'未分类' OR "+relative+"<>'')";
        if(children)union+=" UNION ALL "+from+"r.path<>'' AND "+key+">=r.path||'/' AND "+key+"<r.path||'0'";
        String where=(point?"EXISTS(":"m.id IN(")+roots+union+")";
        return point?new SmartRule.Sql(where,args):new GlobalSearch.IdFilter(where,args);
    }
}
