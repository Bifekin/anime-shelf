package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import java.util.*;
import org.json.*;
import static com.animeshelf.app.GlobalSearch.Category;

/** Only typed values cross the activity boundary. SQL is always derived in-process. */
final class SearchSpec {
    String term="",sort="modified",grouping="none";
    boolean ascending,fold=true;
    final TreeMap<String,String> filters=new TreeMap<>();
    final EnumSet<Category> fields=EnumSet.allOf(Category.class);
    SearchSpec(){if(!BuildConfig.AUTO_TAG)fields.remove(Category.MODELS);}
    boolean active(){return !term.trim().isEmpty()||!filters.isEmpty();}
    String json(){
        try{
            JSONArray names=new JSONArray();
            for(var field:fields)names.put(field.name());
            return new JSONObject().put("text",term).put("sort",sort).put("group",grouping)
                    .put("asc",ascending).put("fold",fold).put("fields",names)
                    .put("filters",new JSONObject(filters)).toString();
        }catch(JSONException e){throw new IllegalArgumentException(e);}
    }
    static SearchSpec parse(String json){
        try{
            var o=new JSONObject(json);
            var s=new SearchSpec();
            s.term=o.getString("text");s.sort=o.getString("sort");s.grouping=o.getString("group");
            s.ascending=o.getBoolean("asc");s.fold=o.getBoolean("fold");
            s.fields.clear();
            JSONArray values=o.getJSONArray("fields");
            for(int i=0;i<values.length();i++)s.fields.add(Category.valueOf(values.getString(i)));
            JSONObject f=o.getJSONObject("filters");
            for(Iterator<String> it=f.keys();it.hasNext();){
                String key=it.next();s.filters.put(key,f.getString(key));
            }
            return s;
        }catch(JSONException ex){throw new IllegalArgumentException("搜索条件损坏，请重新选择",ex);}
    }
    LibraryQuery query(){
        var q=new LibraryQuery();
        q.mode="globalSearch";q.rule="live:"+json();q.categoryCover=false;
        q.sort=sort;q.grouping=grouping;q.ascending=ascending;q.foldStacks=fold;
        return q;
    }

    static final String ALBUM_TREE="WITH RECURSIVE tree(id,title,smart,depth) AS ("
            +"SELECT id,name,is_smart,0 FROM albums WHERE parent_id IS NULL UNION ALL "
            +"SELECT a.id,tree.title||' / '||a.name,a.is_smart,depth+1 FROM albums a "
            +"JOIN tree ON a.parent_id=tree.id WHERE depth<63) ";
    private static final String LIKE=" LIKE ? ESCAPE '\\'";
    private static void add(List<String> branches,List<String> args,SmartRule.Sql part){
        if(part==null)return;
        branches.add("SELECT m.id FROM "+GlobalSearch.mediaSource(part)+" WHERE ("+part.where+")");
        args.addAll(part.args);
    }
    SmartRule.Sql compile(AppDatabase db,CancellationSignal signal){
        if(!active())return new SmartRule.Sql("0",List.of());
        if(signal==null)signal=new CancellationSignal();
        signal.throwIfCanceled();
        SQLiteDatabase sql=db.getReadableDatabase();
        var restrictions=new ArrayList<String>();
        var args=new ArrayList<String>();
        String word=term.trim();
        if(!word.isEmpty()){
            if(fields.isEmpty()||fields.contains(Category.MODELS)&&!BuildConfig.AUTO_TAG)
                throw new IllegalArgumentException("请重新选择匹配字段");
            String pattern=GlobalSearch.pattern(word);
            String fts=GlobalSearch.ftsTrigramQuery(word);
            if(fts!=null){
                try(Cursor index=sql.rawQuery("SELECT count(*) FROM sqlite_master WHERE name IN ('media_fts','media_fts_ai','media_fts_ad','media_fts_au')",null,signal)){
                    if(!index.moveToFirst()||index.getInt(0)!=4)fts=null;
                }
            }
            String bigram=GlobalSearch.cjkBigramQuery(word);
            if(bigram!=null&&!GlobalSearch.isBigramIndexUpToDate(sql))bigram=null;
            List<String> branches=new ArrayList<>();
            for(Category field:fields){
                signal.throwIfCanceled();
                if(field==Category.SMART_ALBUMS||field==Category.ALBUMS)continue;
                add(branches,args,GlobalSearch.predicate(sql,field,word,pattern,fts,bigram,signal));
            }
            if(fields.contains(Category.ALBUMS)||fields.contains(Category.SMART_ALBUMS)){
                var ordinary=new ArrayList<Long>();
                try(Cursor rows=sql.rawQuery(ALBUM_TREE+"SELECT id,smart FROM tree WHERE title"+LIKE,
                        new String[]{pattern},signal)){
                    while(rows.moveToNext()){
                        signal.throwIfCanceled();
                        long id=rows.getLong(0);
                        if(rows.getInt(1)==0){if(fields.contains(Category.ALBUMS))ordinary.add(id);}
                        else if(fields.contains(Category.SMART_ALBUMS)){
                            // Unavailable smart definitions must not suppress other matching fields.
                            add(branches,args,AlbumRules.sql(db,id));
                        }
                    }
                }
                if(!ordinary.isEmpty()){
                    branches.add("SELECT media_id FROM album_items WHERE album_id IN ("+
                            String.join(",",ordinary.stream().map(String::valueOf).toArray(String[]::new))+")");
                }
            }
            if(fields.contains(Category.STATUS)){
                switch(word){
                    case "未评分" -> branches.add("SELECT id FROM media WHERE rating=0");
                    case "五星" -> branches.add("SELECT id FROM media WHERE rating=5");
                    case "横图" -> branches.add("SELECT id FROM media WHERE width>height AND height>0");
                    case "竖图" -> branches.add("SELECT id FROM media WHERE height>width AND width>0");
                    case "方图" -> branches.add("SELECT id FROM media WHERE height=width AND width>0");
                }
                var config=OriginStore.config(sql);
                if(config.enabled){
                    var keys=new ArrayList<String>();
                    for(String key:config.keys(false))if(!config.disabled.contains(key)
                            &&config.label(db.context(),key).toLowerCase(Locale.ROOT).contains(word.toLowerCase(Locale.ROOT)))keys.add(key);
                    if(!keys.isEmpty()){
                        branches.add("SELECT media_id FROM media_origin WHERE platform_key IN ("+BulkMetadataEdit.marks(keys.size())+")");
                        args.addAll(keys);
                    }
                }
            }
            if(branches.size()>400)throw new IllegalArgumentException("命中相册过多，请缩小范围");
            restrictions.add(branches.isEmpty()?"0":"m.id IN ("+String.join(" UNION ALL ",branches)+")");
        }
        if(!filters.isEmpty()){
            SmartRule rule=rule(db,false);
            if(!rule.conditions.isEmpty()||!rule.groups.isEmpty()){
                SmartRule.Sql filter=AlbumRules.sql(db,rule);
                restrictions.add("("+filter.where+")");
                args.addAll(filter.args);
            }
            if(filters.containsKey("pending"))restrictions.add("EXISTS(SELECT 1 FROM sidecar_jobs j WHERE j.media_id=m.id AND j.status<>'SAVED')");
            for(String key:filters.keySet())if(key.startsWith("tagGroup:")){
                restrictions.add("m.id IN(SELECT mt.media_id FROM media_tags mt JOIN tag_group_items gi ON gi.tag_id=mt.tag_id WHERE gi.group_id=?)");
                args.add(key.substring(9));
            }
            String stack=filters.get("stack");
            if(stack!=null){
                String valid="m.stack_id>0 AND m.offline=0 AND EXISTS(SELECT 1 FROM media_stacks s WHERE s.id=m.stack_id"
                        +("cover".equals(stack)?" AND s.cover_media_id=m.id":"")+") AND NOT EXISTS(SELECT 1 FROM stack_reconcile r WHERE r.stack_id=m.stack_id)";
                restrictions.add(("none".equals(stack)?"NOT ":"")+"("+valid+")");
            }
        }
        if(args.size()>900||restrictions.isEmpty())throw new IllegalArgumentException("请检查搜索条件");
        String where=String.join(" AND ",restrictions);
        return !word.isEmpty()?new GlobalSearch.IdFilter(where,args):new SmartRule.Sql(where,args);
    }

    private static void require(SQLiteDatabase sql,String query,String key){
        try(Cursor rows=sql.rawQuery(query,new String[]{key})){
            if(!rows.moveToFirst())throw new IllegalArgumentException("引用已失效，请修改条件");
        }
    }
    SmartRule rule(AppDatabase db,boolean converting){
        var rule=new SmartRule();
        var tags=new SmartRule.Group();
        tags.match=filters.containsKey("any")?"any":"all";
        var albums=new SmartRule.Group();
        var folders=new ArrayList<String>();
        var origins=new ArrayList<String>();
        var sql=db.getReadableDatabase();
        for(var pair:filters.entrySet()){
            String[] parts=pair.getKey().split(":",2);
            String key=parts[0],id=parts.length>1?parts[1]:"",value=pair.getValue();
            switch(key){
                case "tagGroup":
                    if(converting)throw new IllegalArgumentException("标签组暂不能转换，请保存搜索");
                    require(sql,"SELECT 1 FROM tag_groups WHERE id=?",id);break;
                case "tag":case "exclude":
                    if(filters.containsKey("tag:"+id)&&filters.containsKey("exclude:"+id))
                        throw new IllegalArgumentException("同一标签不能同时包含和排除");
                    require(sql,"SELECT 1 FROM tags WHERE id=?",id);
                    boolean exclude=key.equals("exclude");
                    (exclude?rule.conditions:tags.conditions).add(new SmartRule.Condition("tagId",exclude?"neq":"eq",id));break;
                case "album":
                    AlbumRules.resolve(db,Long.parseLong(id),new LinkedHashSet<>());
                    albums.conditions.add(new SmartRule.Condition("albumRef","eq",id));break;
                case "folder":
                    int separator=id.indexOf('|');
                    if(separator<1)throw new IllegalArgumentException("目录引用已失效");
                    String path=id.substring(separator+1);
                    String dir="m.volume=? AND (m.folder_key=? OR (m.folder_key>=? AND m.folder_key<?))";
                    try(Cursor rows=sql.rawQuery("SELECT 1 FROM media m WHERE "+GlobalSearch.live()+" AND "+dir+" LIMIT 1",
                            new String[]{id.substring(0,separator),path,path+"/",path+"0"})){
                        if(!rows.moveToFirst())throw new IllegalArgumentException("目录已不可用，请修改条件");
                    }
                    folders.add(id);break;
                case "origin":
                    var config=OriginStore.config(sql);
                    if(!config.enabled||!config.keys(false).contains(id)||config.disabled.contains(id))
                        throw new IllegalArgumentException("来源平台已不可用");
                    origins.add(id);break;
                case "favorite":rule.conditions.add(new SmartRule.Condition("favorite","eq","1"));break;
                case "untagged":rule.conditions.add(new SmartRule.Condition("tagCount","eq","0"));break;
                case "type":
                    rule.conditions.add("gif".equals(value)?new SmartRule.Condition("extension","eq","gif")
                            :new SmartRule.Condition("video","eq","video".equals(value)?"1":"0"));break;
                case "orientation":case "rating":case "extension":
                    rule.conditions.add(new SmartRule.Condition(key,"eq",value));break;
                case "minRating":case "maxRating":case "minDate":case "maxDate":case "minSize":case "maxSize":
                case "minWidth":case "minHeight":case "minTags":case "maxTags":
                    String field=switch(key.substring(3)){
                        case "Date" -> "dateModified";case "Tags" -> "tagCount";
                        default -> key.substring(3).toLowerCase(Locale.ROOT);
                    };
                    rule.conditions.add(new SmartRule.Condition(field,key.startsWith("min")?"gte":"lte",value));break;
                case "stack":case "pending":
                    if(converting)throw new IllegalArgumentException("堆叠或待保存条件暂不能转换，请使用保存搜索");
                    break;
                case "any":case "children":break;
                default:throw new IllegalArgumentException("不支持的搜索条件");
            }
        }
        if(!tags.conditions.isEmpty()){
            if(filters.containsKey("untagged"))throw new IllegalArgumentException("无标签与包含标签冲突");
            rule.groups.add(tags);
        }
        if(!albums.conditions.isEmpty())rule.groups.add(albums);
        if(!folders.isEmpty())rule.conditions.add(new SmartRule.Condition("folder","in",SmartValues.folders(folders,filters.containsKey("children"))));
        if(!origins.isEmpty())rule.conditions.add(new SmartRule.Condition("origin","in",new JSONArray(origins).toString()));
        if(converting&&!term.trim().isEmpty()){
            if(!fields.equals(EnumSet.of(Category.FILES)))throw new IllegalArgumentException("跨字段文字不能等价转换，请仅选文件名或保存搜索");
            rule.conditions.add(new SmartRule.Condition("name","contains",term.trim()));
        }
        if(!rule.conditions.isEmpty()||!rule.groups.isEmpty()||converting)rule.validate();
        return rule;
    }
    List<Long> raw(AppDatabase db,CancellationSignal cancel){
        var q=query();q.searchSignal=cancel;
        var part=q.where(db);
        var ids=new ArrayList<Long>();
        try(Cursor rows=db.getReadableDatabase().rawQuery("SELECT m.id FROM "+GlobalSearch.mediaSource(part)
                +" WHERE "+part.where,part.args.toArray(new String[0]),cancel)){
            while(rows.moveToNext()){
                if((ids.size()&255)==0)cancel.throwIfCanceled();
                ids.add(rows.getLong(0));
            }
        }
        return ids;
    }
    long saveAlbum(AppDatabase db,String name,CancellationSignal cancel){
        SmartRule dynamic=rule(db,true);
        var expected=new HashSet<>(raw(db,cancel));
        var q=new LibraryQuery();q.mode="smart";q.rule=dynamic.toJson();
        if(!expected.equals(new HashSet<>(q.ids(db))))throw new IllegalArgumentException("可见范围不同，请改用保存搜索");
        cancel.throwIfCanceled();
        return db.createAlbum(name,null,true,q.rule);
    }
}
