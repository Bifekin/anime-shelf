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
    int namePrefixChars=1;
    boolean ascending,fold=true,legacy;
    String advanced="";
    long parent;
    QueryDefinition.ViewSpec view(){return new QueryDefinition.ViewSpec(sort,grouping,ascending,fold,namePrefixChars);}
    void replaceTree(SmartRule tree){
        term="";filters.clear();legacy=false;fields.clear();fields.addAll(new SearchSpec().fields);
        advanced=tree.toJson();
        SearchSets.project(this,tree);
        if(tree.view!=null)tree.view.apply(this);
    }
    final TreeMap<String,String> filters=new TreeMap<>();
    // No discriminator in pre-rc.13 searches: both endpoints referred to modification time.
    String dateField(){return filters.getOrDefault("dateField","dateModified");}
    boolean hasDates(){return filters.containsKey("minDate")||filters.containsKey("maxDate");}
    final EnumSet<Category> fields=Category.regular();
    boolean entityOnly(){
        return !legacy&&!term.trim().isEmpty()&&!fields.isEmpty()&&fields.stream().allMatch(Category::entity);
    }
    boolean modelSearch(){return fields.contains(Category.MODEL_FEATURES)&&!term.trim().isEmpty();}
    static final String PICK_FIRST="请先点相册或标签组旁的 ＋ 添加条件";
    static final String LIVE_ONLY="模型特征仅用于实时搜索，请先取消该字段再保存或编辑组合条件";
    EnumSet<Category> choices(boolean album){
        var result=Category.regular();
        if(album)result.removeIf(Category::entity);
        else if(!legacy)result.add(Category.MODEL_FEATURES);
        if(fields.contains(Category.MODELS))result.add(Category.MODELS);
        return result;
    }
    String fieldLabel(){
        if(fields.contains(Category.MODEL_FEATURES))
            return fields.size()==1?"仅模型特征":"指定字段 · 含模型特征";
        if(fields.contains(Category.MODELS))
            return fields.size()==1?"模型名称（旧）":"含模型名称（旧）";
        return fields.equals(Category.regular())?"常规字段":"指定字段";
    }

    boolean active(){return !term.trim().isEmpty()||!filters.isEmpty()||!advanced.isEmpty();}
    String json(){
        try{
            JSONArray names=new JSONArray();
            for(var field:fields)names.put(field.name());
            return view().writeTo(new JSONObject().put("text",term)).put("fields",names)
                    .put("schema",legacy?1:2).put("advanced",advanced).put("parent",parent)
                    .put("filters",new JSONObject(filters)).toString();
        }catch(JSONException e){throw new IllegalArgumentException(e);}
    }
    static SearchSpec parse(String json){
        try{
            var o=new JSONObject(json);
            var s=new SearchSpec();
            int schema=o.has("schema")?o.getInt("schema"):1;
            if(schema<1||schema>2)throw new IllegalArgumentException("搜索版本不可用");
            s.legacy=schema==1;
            if(s.legacy&&!o.optString("advanced").isEmpty())throw new IllegalArgumentException("旧格式不支持组合条件");
            if(!s.legacy){s.advanced=o.getString("advanced");s.parent=o.getLong("parent");}
            s.term=o.getString("text");s.sort=o.getString("sort");s.grouping=o.getString("group");
            s.namePrefixChars=MediaSections.prefixChars(o.optInt("namePrefixChars",1));
            s.ascending=o.getBoolean("asc");s.fold=o.getBoolean("fold");
            s.fields.clear();
            JSONArray values=o.getJSONArray("fields");
            for(int i=0;i<values.length();i++)s.fields.add(Category.valueOf(values.getString(i)));
            if(s.legacy&&s.fields.contains(Category.MODEL_FEATURES))
                throw new IllegalArgumentException("旧范围不支持模型特征，请先切换新版");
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
        view().apply(q);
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
        return compile(db,signal,false);
    }
    SmartRule.Sql compile(AppDatabase db,CancellationSignal signal,boolean preview){
        if(!active())return new SmartRule.Sql("0",List.of());
        if(signal==null)signal=new CancellationSignal();
        signal.throwIfCanceled();
        // No media text predicate is required before the user picks an entity.
        // Publish an empty, revisioned result for the independent match list.
        if(entityOnly())return new SmartRule.Sql("0",List.of());
        if(modelSearch())return FeatureSearch.prepare(db,this,signal,null).sql;
        if(legacy)return compileLegacy(db,signal);
        SmartRule tree=rule(db,true);
        SmartRule resolved=AlbumRules.draft(db,tree,parent>0?Long.valueOf(parent):null,0,signal);
        var at=QueryDefinition.now();
        SmartRule.Sql part=QueryDefinition.compile(resolved,at);
        if(!term.trim().isEmpty())return new GlobalSearch.IdFilter(part.where,part.args);
        return preview?SearchPrefix.plan(resolved,part,at):part;
    }
    SmartRule.Sql compileLegacy(AppDatabase db,CancellationSignal signal){
        SQLiteDatabase sql=db.getReadableDatabase();
        var restrictions=new ArrayList<String>();
        var args=new ArrayList<String>();
        String word=term.trim();
        if(!word.isEmpty()){
            if(fields.isEmpty())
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
                String extra=statusExtra(word);
                if(extra!=null)branches.add("SELECT id FROM media WHERE "+extra);
                var keys=originKeys(db,word);
                if(!keys.isEmpty()){
                    branches.add("SELECT media_id FROM media_origin WHERE platform_key IN ("+BulkMetadataEdit.marks(keys.size())+")");
                    args.addAll(keys);
                }
            }
            if(branches.size()>400)throw new IllegalArgumentException("命中相册过多，请缩小范围");
            restrictions.add(branches.isEmpty()?"0":"m.id IN ("+String.join(" UNION ALL ",branches)+")");
        }
        if(!filters.isEmpty()){
            SmartRule rule=rule(db,false);
            if(!rule.conditions.isEmpty()||!rule.groups.isEmpty()){
                SmartRule.Sql filter=QueryDefinition.compile(AlbumRules.draft(db,rule,null,0,signal),QueryDefinition.now());
                restrictions.add("("+filter.where+")");
                args.addAll(filter.args);
            }
            for(var entry:filters.entrySet()){
                String key=entry.getKey();
                if(key.startsWith("tagGroup:")||key.equals("stack")||key.equals("pending")){
                    SmartRule.Condition c=key.startsWith("tagGroup:")?new SmartRule.Condition("tagGroup","eq",key.substring(9))
                            :new SmartRule.Condition(key,"eq",entry.getValue());
                    QueryDefinition.validate(c);
                    restrictions.add(QueryDefinition.predicate(c,args));
                }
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
        if(converting&&modelSearch())throw new IllegalArgumentException(LIVE_ONLY);
        if(converting&&entityOnly())throw new IllegalArgumentException(PICK_FIRST);
        var rule=new SmartRule();
        List<Long> includeIds=new ArrayList<>(),excludeIds=new ArrayList<>();
        var tags=new SmartRule.Group();
        tags.match=filters.containsKey("any")?"any":"all";
        var albums=new SmartRule.Group();
        var folders=new ArrayList<String>();
        var nested=new ArrayList<String>();
        var origins=new ArrayList<String>();
        var sql=db.getReadableDatabase();
        if(filters.containsKey("dateField")&&(!hasDates()||!SmartRule.DATE_FIELDS.contains(dateField())))
            throw new IllegalArgumentException("请选择有效的日期类型和范围");
        for(var pair:filters.entrySet()){
            String[] parts=pair.getKey().split(":",2);
            String key=parts[0],id=parts.length>1?parts[1]:"",value=pair.getValue();
            switch(key){
                case "tagGroup":
                    if(converting)rule.conditions.add(new SmartRule.Condition(key,"eq",id));
                    else require(sql,"SELECT 1 FROM tag_groups WHERE id=?",id);
                    break;
                case "tag":case "exclude":
                    if(filters.containsKey("tag:"+id)&&filters.containsKey("exclude:"+id))
                        throw new IllegalArgumentException("同一标签不能同时包含和排除");
                    if(!converting)require(sql,"SELECT 1 FROM tags WHERE id=?",id);
                    boolean exclude=key.equals("exclude");
                    if(converting)(exclude?excludeIds:includeIds).add(Long.parseLong(id));
                    else (exclude?rule.conditions:tags.conditions).add(new SmartRule.Condition("tagId",exclude?"neq":"eq",id));
                    break;
                case "album":
                    if(!converting)AlbumRules.resolve(db,Long.parseLong(id),new LinkedHashSet<>());
                    albums.conditions.add(new SmartRule.Condition("albumRef","eq",id));break;
                case "folder":case "nestedFolder":
                    int separator=id.indexOf('|');
                    if(separator<1)throw new IllegalArgumentException("目录引用已失效");
                    String path=id.substring(separator+1);
                    String dir="m.volume=? AND (m.folder_key=? OR (m.folder_key>=? AND m.folder_key<?))";
                    try(Cursor rows=sql.rawQuery("SELECT 1 FROM media m WHERE "+GlobalSearch.live()+" AND "+dir+" LIMIT 1",
                            new String[]{id.substring(0,separator),path,path+"/",path+"0"})){
                        if(!rows.moveToFirst())throw new IllegalArgumentException("目录已不可用，请修改条件");
                    }
                    (key.equals("nestedFolder")?nested:folders).add(id);break;
                case "origin":
                    var config=OriginStore.config(sql);
                    if(!config.enabled||!config.keys(false).contains(id)||config.disabled.contains(id))
                        throw new IllegalArgumentException("来源平台已不可用");
                    origins.add(id);break;
                case "favorite":rule.conditions.add(new SmartRule.Condition("favorite","eq","1"));break;
                case "untagged":rule.conditions.add(new SmartRule.Condition("tagCount","eq","0"));break;
                case "knownOrientation":
                    if(!"1".equals(value))throw new IllegalArgumentException("方向条件无效");
                    rule.conditions.add(new SmartRule.Condition("orientation","in",new JSONArray(SearchSets.options("orientation")).toString()));
                    break;
                case "ratingSet":case "typeSet":case "orientationSet":
                    if(!id.isEmpty()||filters.containsKey(key.substring(0,key.length()-3))
                            ||key.equals("ratingSet")&&(filters.containsKey("minRating")||filters.containsKey("maxRating"))
                            ||key.equals("orientationSet")&&filters.containsKey("knownOrientation"))
                        throw new IllegalArgumentException("重复或冲突的筛选条件");
                    SearchSets.append(rule,key,value);break;
                case "type":
                    if(!Set.of("gif","video","image").contains(value))throw new IllegalArgumentException("媒体类型无效");
                    rule.conditions.add("gif".equals(value)?new SmartRule.Condition("extension","eq","gif")
                            :new SmartRule.Condition("video","eq","video".equals(value)?"1":"0"));break;
                case "orientation":case "rating":case "extension":
                    if(key.equals("rating")&&!value.matches("[0-5]"))throw new IllegalArgumentException("评分应为 0–5");
                    rule.conditions.add(new SmartRule.Condition(key,"eq",value));break;
                case "minRating":case "maxRating":case "minDate":case "maxDate":case "minSize":case "maxSize":
                case "minWidth":case "minHeight":case "minTags":case "maxTags":
                    if(key.endsWith("Rating")&&!value.matches("[0-5]"))throw new IllegalArgumentException("评分应为 0–5");
                    String field=switch(key.substring(3)){
                        case "Date" -> dateField();case "Tags" -> "tagCount";
                        default -> key.substring(3).toLowerCase(Locale.ROOT);
                    };
                    rule.conditions.add(new SmartRule.Condition(field,key.startsWith("min")?"gte":"lte",value));break;
                case "stack":case "pending":
                    if(converting)rule.conditions.add(new SmartRule.Condition(key,"eq",value));
                    break;
                case "dateField":
                    if(parts.length!=1)throw new IllegalArgumentException("不支持的日期类型");
                    break;
                case "any":case "children":break;
                default:throw new IllegalArgumentException("不支持的搜索条件");
            }
        }
        if(!includeIds.isEmpty()){
            if(filters.containsKey("untagged"))throw new IllegalArgumentException("无标签与包含标签冲突");
            rule.conditions.add(new SmartRule.Condition("tag",filters.containsKey("any")?"anyTags":"allTags",SmartTagRules.value(includeIds)));
        }
        if(!excludeIds.isEmpty())rule.conditions.add(new SmartRule.Condition("tag","noTags",SmartTagRules.value(excludeIds)));
        if(!tags.conditions.isEmpty()){
            if(filters.containsKey("untagged"))throw new IllegalArgumentException("无标签与包含标签冲突");
            rule.groups.add(tags);
        }
        if(!albums.conditions.isEmpty())rule.groups.add(albums);
        if(folders.size()+nested.size()>200)throw new IllegalArgumentException("最多选择 200 个文件夹");
        if(filters.containsKey("children")){nested.addAll(folders);folders.clear();}
        if(!folders.isEmpty()||!nested.isEmpty()){
            var dirs=new SmartRule.Group();
            if(!folders.isEmpty())dirs.conditions.add(new SmartRule.Condition("folder","in",SmartValues.folders(folders,false)));
            if(!nested.isEmpty())dirs.conditions.add(new SmartRule.Condition("folder","in",SmartValues.folders(nested,true)));
            if(dirs.conditions.size()==1)rule.conditions.add(dirs.conditions.get(0));
            else rule.groups.add(dirs);
        }
        if(!origins.isEmpty())rule.conditions.add(new SmartRule.Condition("origin","in",new JSONArray(origins).toString()));
        if(converting){
            if(legacy)throw new IllegalArgumentException("旧搜索保留原范围，请先明确切换为新版规则");
            if(!term.trim().isEmpty())rule.conditions.add(new SmartRule.Condition("mediaText","eq",QueryDefinition.text(term.trim(),fields)));
            if(!advanced.isEmpty()){
                SmartRule base=SmartRule.fromJson(advanced);
                base.validate();
                if(rule.conditions.isEmpty()&&rule.groups.isEmpty())rule=base;
                else{
                    rule.parentOnly=base.parentOnly;
                    if("all".equals(base.match)&&!base.not){
                        rule.conditions.addAll(base.conditions);rule.groups.addAll(base.groups);
                    }else rule.groups.add(AlbumRules.group(base));
                }
            }
            rule.unified=true;rule.view=view();
        }
        if(!rule.conditions.isEmpty()||!rule.groups.isEmpty()||converting)rule.validate();
        return rule;
    }
    static String statusExtra(String word){
        return switch(word){
            case "未评分" -> "rating=0";
            case "五星" -> "rating=5";
            case "横图" -> "width>height AND height>0";
            case "竖图" -> "height>width AND width>0";
            case "方图" -> "height=width AND width>0";
            default -> null;
        };
    }
    static List<String> originKeys(AppDatabase db,String word){
        var config=OriginStore.config(db.getReadableDatabase());
        if(config.enabled){
            var keys=new ArrayList<String>();
            for(String key:config.keys(false))if(!config.disabled.contains(key)
                    &&config.label(db.context(),key).toLowerCase(Locale.ROOT).contains(word.toLowerCase(Locale.ROOT)))keys.add(key);
            return keys;
        }
        return List.of();
    }
    List<Long> raw(AppDatabase db,CancellationSignal cancel){
        // A fresh feature request checks permissions while collecting the complete distinct set.
        if(modelSearch())return FeatureSearch.prepare(db,this,cancel,null).raw(cancel);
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
        return QueryDefinition.save(db,rule(db,true),name,parent>0?Long.valueOf(parent):null,0,null,cancel);
    }
}
