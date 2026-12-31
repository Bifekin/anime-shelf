package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import java.time.*;
import java.util.*;
import org.json.*;
import static com.animeshelf.app.GlobalSearch.Category;

/** v3 uses the existing boolean tree. Only typed operands and display settings cross storage boundaries. */
final class QueryDefinition {
    static final Set<String> fields=Set.of("stack","tagGroup","pending","mediaText");
    record ViewSpec(String sort,String grouping,boolean ascending,boolean fold,Integer storedPrefix){
        // Older smart albums inherited the gallery prefix. An explicit one-character choice must still win.
        ViewSpec{ if(storedPrefix!=null)storedPrefix=MediaSections.prefixChars(storedPrefix); }
        int namePrefixChars(){return storedPrefix==null?1:storedPrefix;}
        ViewSpec(String sort,String grouping,boolean ascending,boolean fold){
            this(sort,grouping,ascending,fold,1);
        }
        static ViewSpec read(JSONObject value)throws JSONException{
            String sort=value.getString("sort"),group=value.getString("group");
            if(!Set.of("collected","modified","taken","takenModified","name","rating","size","path","date","oldest").contains(sort)
                    ||!Set.of("day","week","month","year","none").contains(group))throw new IllegalArgumentException("不支持的查询显示设置");
            return new ViewSpec(sort,group,value.getBoolean("asc"),value.getBoolean("fold"),
                    "name".equals(sort)&&!value.has("namePrefixChars")?null:Integer.valueOf(value.optInt("namePrefixChars",1)));
        }
        JSONObject json()throws JSONException{
            JSONObject out=writeTo(new JSONObject());
            if("name".equals(sort)&&storedPrefix!=null)out.put("namePrefixChars",storedPrefix);
            return out;
        }
        JSONObject writeTo(JSONObject out)throws JSONException{
            out.put("sort",sort).put("group",grouping).put("asc",ascending).put("fold",fold);
            // Keep the default encoding stable: saved shuffle scopes use the normalized live JSON as a key.
            if(namePrefixChars()!=1)out.put("namePrefixChars",storedPrefix);
            return out;
        }
        void apply(LibraryQuery q){
            q.sort=sort;q.grouping=grouping;q.ascending=ascending;q.foldStacks=fold;
            if(storedPrefix!=null)q.namePrefixChars=storedPrefix;
        }
        void apply(SearchSpec s){
            s.sort=sort;s.grouping=grouping;s.ascending=ascending;s.fold=fold;
            if(storedPrefix!=null)s.namePrefixChars=storedPrefix;
        }
    }
    static boolean modern(List<SmartRule.Condition> cs,List<SmartRule.Group> gs){
        for(var c:cs)if(fields.contains(c.field)||"dateCollected".equals(c.field)||"calendarDays".equals(c.op)||"rollingDays".equals(c.op))return true;
        for(var g:gs)if(modern(g.conditions,g.groups))return true;
        return false;
    }
    static boolean relative(String op){
        return op!=null&&(op.startsWith("last")||op.equals("calendarDays")||op.equals("rollingDays"));
    }
    private static final ThreadLocal<ZonedDateTime> clock=new ThreadLocal<>();
    static ZonedDateTime now(){return clock.get()==null?ZonedDateTime.now():clock.get();}
    static SmartRule.Sql compile(SmartRule resolved,ZonedDateTime at){
        clock.set(at);
        try{
            SmartRule.Sql sql=resolved.toLibrarySql();
            if("0=1".equals(sql.where)||sql.args.size()>900||sql.where.length()>250000)
                throw new IllegalArgumentException("条件无法执行或引用展开过多，请精简条件");
            return TagQueryPlan.source(resolved,sql);
        }finally{clock.remove();}
    }
    static String interval(SmartRule.Condition c,String expr,List<String> args){
        ZonedDateTime end=now();
        int days=Integer.parseInt(c.value.trim());
        boolean calendar=c.op.equals("calendarDays");
        Instant from=calendar?end.toLocalDate().minusDays(days-1).atStartOfDay(end.getZone()).toInstant()
                :end.toInstant().minus(Duration.ofDays(days));
        Instant until=calendar?end.toLocalDate().plusDays(1).atStartOfDay(end.getZone()).toInstant():end.toInstant();
        args.add(""+from.toEpochMilli());args.add(""+until.toEpochMilli());
        return "("+expr+">0 AND "+expr+">=CAST(? AS INTEGER) AND "+expr+(calendar?"<":"<=")+"CAST(? AS INTEGER))";
    }

    static String text(String term,Set<Category> fields){
        if(fields.contains(Category.MODEL_FEATURES))throw new IllegalArgumentException(SearchSpec.LIVE_ONLY);
        JSONArray names=new JSONArray();
        for(Category field:fields)if(field!=Category.ALBUMS&&field!=Category.SMART_ALBUMS&&field!=Category.GROUPS)names.put(field.name());
        return new JSONObject(Map.of("word",term,"fields",names)).toString();
    }
    static SearchSpec textSpec(String value){
        try{
            JSONObject obj=new JSONObject(value);
            SearchSpec s=new SearchSpec();
            s.term=obj.getString("word");s.fields.clear();
            JSONArray names=obj.getJSONArray("fields");
            for(int i=0;i<names.length();i++){
                Category field=Category.valueOf(names.getString(i));
                if(field==Category.MODEL_FEATURES)throw new IllegalArgumentException(SearchSpec.LIVE_ONLY);
                if(Category.entity(field))
                    throw new IllegalArgumentException("请选择相册或标签组候选作为范围");
                s.fields.add(field);
            }
            if(s.term.trim().isEmpty()||s.term.length()>300||s.fields.isEmpty())
                throw new IllegalArgumentException("请选择媒体匹配字段，或点选实体候选");
            return s;
        }catch(JSONException e){throw new IllegalArgumentException("文字条件已损坏",e);}
    }
    static void validate(SmartRule.Condition c){
        boolean ok=switch(c.field){
            case "tagGroup" -> c.value.matches("[1-9][0-9]{0,18}")&&Long.parseLong(c.value)>0;
            case "stack" -> Set.of("stacked","none","cover").contains(c.value);
            case "pending" -> "1".equals(c.value);
            case "mediaText" -> textSpec(c.value)!=null;
            default -> false;
        };
        if(!ok)throw new IllegalArgumentException("无效条件 · "+SmartRule.fieldLabel(c.field));
    }
    static String stacked(boolean cover){
        return "(m.stack_id>0 AND m.offline=0 AND EXISTS(SELECT 1 FROM media_stacks s WHERE s.id=m.stack_id"
                +(cover?" AND s.cover_media_id=m.id":"")+") AND NOT EXISTS(SELECT 1 FROM stack_reconcile r WHERE r.stack_id=m.stack_id))";
    }

    static String predicate(SmartRule.Condition c,List<String> args){
        return switch(c.field){
            case "tagGroup" -> {
                args.add(c.value);
                yield c.anchorTag==TagQueryPlan.POINT_LOOKUP
                        ?"EXISTS(SELECT 1 FROM media_tags mt CROSS JOIN tag_group_items gi ON gi.group_id=? AND gi.tag_id=mt.tag_id WHERE mt.media_id=m.id)"
                        :"m.id IN(SELECT mt.media_id FROM media_tags mt JOIN tag_group_items gi ON gi.tag_id=mt.tag_id WHERE gi.group_id=?)";
            }
            case "stack" -> ("none".equals(c.value)?"NOT ":"")+stacked("cover".equals(c.value));
            case "pending" -> "EXISTS(SELECT 1 FROM sidecar_jobs j WHERE j.media_id=m.id AND j.status<>'SAVED')";
            case "mediaText" -> {
                if(c.resolvedText==null)throw new IllegalArgumentException("请在图库中解析文字");
                args.addAll(c.resolvedText.args);
                yield "("+c.resolvedText.where+")";
            }
            default -> throw new IllegalArgumentException("未知条件");
        };
    }

    /** Resolve references even under negation. Removing a tag must never turn an exclusion into TRUE. */
    static void checkReferences(SQLiteDatabase db,SmartRule rule,CancellationSignal signal){
        Map<String,Set<Long>> refs=new HashMap<>();
        collect(db,rule.conditions,rule.groups,refs);
        for(var entry:refs.entrySet()){
            String[] ids=entry.getValue().stream().map(String::valueOf).toArray(String[]::new);
            String table=entry.getKey();
            try(Cursor rows=db.rawQuery("SELECT COUNT(*) FROM "+table+" WHERE id IN ("+BulkMetadataEdit.marks(ids.length)+")"
                    +("albums".equals(table)?" AND is_smart=0":""),ids,signal)){
                if(!rows.moveToFirst()||rows.getInt(0)!=ids.length)
                    throw new IllegalArgumentException("引用已失效，请修改"+switch(table){case "tags"->"标签";case "tag_groups"->"标签组";default->"来源相册";});
            }
        }
    }
    private static void collect(SQLiteDatabase db,List<SmartRule.Condition> cs,List<SmartRule.Group> gs,Map<String,Set<Long>> refs){
        for(var c:cs){
            if(SmartTagRules.matches(c))refs.computeIfAbsent("tags",k->new HashSet<>()).addAll(SmartTagRules.ids(c.value));
            if("origin".equals(c.field)){
                var config=OriginStore.config(db);
                for(String key:OriginStore.keys(c.value))if(!config.enabled||config.disabled.contains(key)||!config.keys(false).contains(key))
                    throw new IllegalArgumentException("来源平台已不可用");
            }
            LibraryQuery q="queryScope".equals(c.field)?SmartSource.parse(c.value):null;
            String table=switch(q==null?c.field:q.mode){
                case "tagId" -> "tags";
                case "tag" -> q==null?null:"tags";
                case "tagGroup" -> "tag_groups";
                case "album","albumId" -> "albums";
                default -> null;
            };
            if(table!=null)refs.computeIfAbsent(table,k->new HashSet<>()).add(q==null?Long.parseLong(c.value):q.id);
        }
        for(var g:gs)collect(db,g.conditions,g.groups,refs);
    }
    static long save(AppDatabase db,SmartRule rule,String name,Long parent,long id,String baseline,CancellationSignal signal){
        return save(db,rule,name,parent,id,baseline,name,null,signal);
    }
    static long save(AppDatabase db,SmartRule rule,String name,Long parent,long id,String baseline,
                     String expectedName,String expectedPath,CancellationSignal signal){
        SQLiteDatabase sql=db.getWritableDatabase();
        sql.beginTransaction();
        try{
            if(id>0){
                Models.Album old=AlbumRules.definition(db,id);
                if(old==null||!old.smart||!Objects.equals(old.parentId,parent)||!Objects.equals(old.ruleJson,baseline)||!old.name.equals(expectedName))
                    throw new IllegalArgumentException("原相册已移动、改名或修改，请重新打开或另存");
            }
            if(expectedPath!=null&&!expectedPath.equals(ScopeCatalog.albumPath(db,parent)))
                throw new IllegalArgumentException("保存位置已移动或改名，请重新选择");
            String checkedName=AlbumOps.name(db,name,parent,id);
            rule.unified=true;
            // Reject unsupported display preferences before they reach permanent storage.
            SmartRule.fromJson(rule.toJson()).validate();
            SmartRule resolved=AlbumRules.draft(db,rule,parent,id,signal);
            compile(resolved,now());
            signal.throwIfCanceled();
            if(id>0)db.updateSmartAlbum(id,checkedName,rule.toJson());
            else id=db.createAlbum(checkedName,parent,true,rule.toJson());
            if(id<=0)throw new IllegalArgumentException("无法创建智能相册");
            sql.setTransactionSuccessful();
            return id;
        }finally{sql.endTransaction();}
    }
}
