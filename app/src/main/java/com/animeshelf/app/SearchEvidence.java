package com.animeshelf.app;

import android.content.Intent;
import android.database.Cursor;
import android.os.CancellationSignal;
import java.util.*;
import static com.animeshelf.app.GlobalSearch.Category;
import static com.animeshelf.app.GlobalSearch.Category.*;

/** A search lifetime, independent of the visible tab. Only the opaque handle crosses windows. */
final class SearchEvidence {
    static final String EXTRA="searchEvidence";
    static final String STACK_SIBLING="同叠版本，未直接命中";
    private static final Map<String,java.lang.ref.WeakReference<SearchEvidence>> sessions=new HashMap<>();
    final String key=UUID.randomUUID().toString();
    final SearchSpec spec;
    final String revision;
    final FeatureSearch features;
    private final AppDatabase db;
    private volatile boolean expired;
    private volatile long[] ids;
    private volatile List<Row> modelDetails;
    private volatile SmartRule.Sql itemBounds;
    private final int count;
    private final java.time.LocalDate today=java.time.LocalDate.now();
    private final String zone=TimeZone.getDefault().getID();
    private final long epoch;

    SearchEvidence(AppDatabase db,SearchSpec spec,String revision,FeatureSearch features,int count){
        this.db=db;this.spec=SearchSpec.parse(spec.json());this.revision=revision;this.features=features;
        this.count=count;epoch=db.fileEpoch();
    }
    void attach(Intent intent){
        synchronized(sessions){sessions.put(key,new java.lang.ref.WeakReference<>(this));}
        intent.putExtra(EXTRA,key);
    }
    static SearchEvidence get(Intent intent){
        synchronized(sessions){
            var ref=sessions.get(intent.getStringExtra(EXTRA));
            return ref==null?null:ref.get();
        }
    }
    void release(){
        expired=true;
        synchronized(sessions){sessions.remove(key);}
    }
    static IllegalStateException changed(){return new IllegalStateException("搜索结果已更新，请返回重查");}
    void check(){
        if(expired||!Objects.equals(revision,BrowseIndexCache.revision(db))||epoch!=db.fileEpoch()
                ||!today.equals(java.time.LocalDate.now())||!zone.equals(TimeZone.getDefault().getID()))throw changed();
        if(features!=null)features.check();
    }
    boolean active(){return !expired;}
    private long[] members(CancellationSignal stop){
        long[] ready=ids;
        if(ready!=null)return ready;
        if(features!=null)ready=features.members();
        else{
            var q=spec.query();q.searchSignal=stop;
            var where=q.where(db);
            var data=new FeatureSearch.Ids();
            try(var scan=IndexWindow.open(db,"SELECT m.id FROM "+GlobalSearch.mediaSource(where)+" WHERE "+where.where,
                    where.args.toArray(new String[0]),stop)){
                while(scan.rows.moveToNext()){stop.throwIfCanceled();data.add(scan.rows.getLong(0));}
            }
            ready=data.sorted();
        }
        check();stop.throwIfCanceled();
        if(count!=ready.length)throw changed();
        return ids=ready;
    }

    record Row(Category field,String value,String title,int size) {}
    record Summary(List<Row> rows,boolean overlap,List<SearchCandidates.Hit> candidates){}
    private static final String TYPE="CASE WHEN m.is_video=1 THEN '视频' WHEN lower(m.extension)='gif' THEN 'GIF' ELSE '普通图片' END";
    private static final String EXT="coalesce(nullif(upper(m.extension),''),'未知扩展名')";
    private static final String PATH="CASE WHEN coalesce(m.relative_path,'')<>'' THEN coalesce(m.volume||'/','')||m.relative_path ELSE coalesce(nullif(m.path,''),m.volume,'未知目录') END";
    private static final String LIKE=" LIKE ? ESCAPE '\\'";
    private static final String TAG=" FROM media_tags mt JOIN tags t ON t.id=mt.tag_id";
    private static final String TAG_MATCH="(t.name"+LIKE+" OR EXISTS(SELECT 1 FROM tag_aliases a WHERE a.tag_id=t.id AND a.alias"+LIKE+"))";

    private SmartRule.Sql predicate(Category field,CancellationSignal stop){
        if(field==null)return new SmartRule.Sql("1",List.of());
        var one=new SearchSpec();one.term=spec.term;one.fields.clear();one.fields.add(field);
        return one.compileLegacy(db,stop);
    }
    private BitSet select(Category field,String value,CancellationSignal stop){
        long[] members=members(stop);
        var bits=new BitSet(members.length);
        if(field==IMAGE_TEXT){
            for(long id:features.ocrIds())set(bits,id);
            return bits;
        }
        if(field==MODEL_FEATURES){
            if(value==null){
                for(int i=0;i<members.length;i++)if(features.hasModel(members[i]))bits.set(i);
            }else{
                int word=Integer.parseInt(value);
                features.eachPostForFeature(word,stop,id->set(bits,id));
            }
            return bits;
        }
        var filter=predicate(field,stop);
        var args=new ArrayList<>(filter.args);
        String extra="";
        if(value!=null){
            if(field==TAGS)extra=" AND m.id IN (SELECT media_id FROM media_tags WHERE tag_id=?)";
            else if(field==PATHS)extra=" AND "+PATH+"=?";
            else extra=" AND "+(value.startsWith("type:")?TYPE:EXT)+"=?";
            args.add(field==null?value.substring(5):value);
        }
        try(var scan=IndexWindow.open(db,"SELECT m.id FROM media m NOT INDEXED WHERE ("+filter.where+")"+extra,
                args.toArray(new String[0]),stop)){
            while(scan.rows.moveToNext()){stop.throwIfCanceled();set(bits,scan.rows.getLong(0));}
        }
        return bits;
    }
    private void set(BitSet bits,long id){
        int at=Arrays.binarySearch(ids,id);
        if(at>=0)bits.set(at);
    }

    Summary summary(CancellationSignal stop,java.util.function.Consumer<Row> emit){
        check();
        List<Row> rows=new ArrayList<>();
        int sum=0;
        if(count>0&&!spec.term.trim().isEmpty()){
            var fields=fields();
            for(Category f:fields){
                stop.throwIfCanceled();
                int size=f==MODEL_FEATURES?features.modelCount():f==IMAGE_TEXT?features.ocrCount()
                        :fields.size()==1?count:select(f,null,stop).cardinality();
                if(size==0)continue;
                sum+=size;
                var row=new Row(f,null,f==FILES?"文件名包含 "+spec.term.trim():f.label,size);
                rows.add(row);check();emit.accept(row);
            }
        }
        List<SearchCandidates.Hit> hits=spec.term.trim().isEmpty()?List.of():new SearchCandidates(db,spec,stop,80).get(5,spec.fields);
        check();
        return new Summary(rows,sum>count,hits);
    }
    boolean hasCachedMembers(){return ids!=null;}
    private List<Category> fields(){return fields(spec);}
    private static List<Category> fields(SearchSpec spec){
        List<Category> fields=new ArrayList<>();
        for(Category f:List.of(IMAGE_TEXT,MODEL_FEATURES,TAGS,FILES,PATHS,METADATA,STATUS,MODELS,GROUPS,ALBUMS,SMART_ALBUMS))
            if(spec.fields.contains(f)&&(spec.legacy||!Category.entity(f)))fields.add(f);
        return fields;
    }
    List<Row> details(Category f,int offset,CancellationSignal stop){
        check();members(stop);
        if(f==MODEL_FEATURES){
            List<Row> cached=modelDetails;
            if(cached==null){
                Map<Integer,Integer> sizes=new HashMap<>();
                features.eachPost(stop,(id,word)->sizes.merge(word,1,Integer::sum));
                cached=sizes.entrySet().stream().map(e->new Row(f,""+e.getKey(),features.describe(e.getKey()),e.getValue()))
                        .sorted(Comparator.comparingInt(Row::size).reversed().thenComparing(Row::title).thenComparing(Row::value))
                        .collect(java.util.stream.Collectors.toList());
                check();
                modelDetails=cached;
            }
            if(offset>=cached.size())return List.of();
            return new ArrayList<>(cached.subList(offset,Math.min(cached.size(),offset+41)));
        }
        List<Row> rows=new ArrayList<>();
        if(f==null){
            var scope=scope(stop);
            List<Row> types=new ArrayList<>();
            grouped(types,null,"type:","SELECT "+TYPE+" AS label,count(*) FROM media m NOT INDEXED WHERE "
                    +scope.where+" GROUP BY label",scope.args,0,stop);
            int extOffset=Math.max(0,offset-types.size());
            if(offset<types.size())rows.addAll(types.subList(offset,types.size()));
            if(rows.size()<41){
                grouped(rows,null,"ext::","SELECT "+EXT+" AS label,count(*) FROM media m NOT INDEXED WHERE "
                        +scope.where+" GROUP BY label",scope.args,extOffset,stop);
            }
            if(rows.size()>41)rows.subList(41,rows.size()).clear();
        }else if(f==PATHS){
            var scope=scope(stop);var path=predicate(f,stop);
            var args=new ArrayList<>(scope.args);args.addAll(path.args);
            grouped(rows,f,"","SELECT "+PATH+" AS label,count(*) FROM media m NOT INDEXED WHERE ("+
                    scope.where+") AND ("+path.where+") GROUP BY label",args,offset,stop);
        }else if(f==TAGS){
            String pattern=GlobalSearch.pattern(spec.term);
            var scope=scope(stop);
            var args=new ArrayList<>(List.of(pattern,pattern,pattern,pattern));args.addAll(scope.args);
            String query="SELECT t.id,CASE WHEN t.name"+LIKE+" THEN t.name ELSE '别名 '||"
                    +"(SELECT min(alias) FROM tag_aliases WHERE tag_id=t.id AND alias"+LIKE+")||' → '||t.name END AS label,"
                    +"count(distinct mt.media_id) AS n"+TAG+" WHERE "+TAG_MATCH
                    +" AND mt.media_id IN (SELECT m.id FROM media m NOT INDEXED WHERE "+scope.where+")"
                    +" GROUP BY t.id ORDER BY n DESC,label,t.id LIMIT 41 OFFSET "+offset;
            try(Cursor c=db.getReadableDatabase().rawQuery(query,args.toArray(new String[0]),stop)){
                while(c.moveToNext())rows.add(new Row(f,c.getString(0),c.getString(1),c.getInt(2)));
            }
        }
        check();return rows;
    }
    private SmartRule.Sql scope(CancellationSignal stop){
        LibraryQuery query=spec.query();query.feature=features;query.searchSignal=stop;
        return query.where(db);
    }
    private void grouped(List<Row> rows,Category f,String prefix,String sql,List<String> args,int offset,CancellationSignal stop){
        try(Cursor c=db.getReadableDatabase().rawQuery(sql+" ORDER BY 2 DESC,1 LIMIT 41 OFFSET "+offset,
                args.toArray(new String[0]),stop)){
            while(c.moveToNext())rows.add(new Row(f,prefix+c.getString(0),c.getString(0),c.getInt(1)));
        }
    }
    LibraryQuery open(Row row,CancellationSignal stop){
        check();
        BitSet chosen=select(row.field,row.value,stop);
        if(chosen.cardinality()!=row.size)throw changed();
        Set<Long> only=features!=null&&row.field==null?features.exclusive(stop):Set.of();
        var selected=new ArrayList<Long>(row.size);
        Set<Long> guarded=new LinkedHashSet<>();
        for(int i=chosen.nextSetBit(0);i>=0;i=chosen.nextSetBit(i+1)){
            stop.throwIfCanceled();
            long id=ids[i];selected.add(id);
            if(row.field==MODEL_FEATURES||only.contains(id))guarded.add(id);
        }
        if(features!=null)features.recheck(spec,stop);
        else if(!spec.advanced.isEmpty()||spec.parent>0){
            long[] current=spec.raw(db,stop).stream().mapToLong(Long::longValue).sorted().toArray();
            if(!Arrays.equals(ids,current))throw changed();
        }
        check();
        var q=GlobalSearch.snapshotSubset(db,selected,stop,guarded,features,row.field==IMAGE_TEXT);
        try{
            stop.throwIfCanceled();check();
            q.sort=spec.sort;q.grouping=spec.grouping;q.ascending=spec.ascending;q.foldStacks=spec.fold;
            return q;
        }catch(RuntimeException e){GlobalSearch.discardSnapshot(db,q.rule);throw e;}
    }

    SmartRule.Sql boundsSql(CancellationSignal stop){
        SmartRule.Sql ready=itemBounds;
        if(ready!=null)return ready;
        if(spec.filters.isEmpty()&&spec.advanced.isEmpty()&&spec.parent<=0){
            String vis=spec.legacy?GlobalSearch.live()
                    :LibraryQuery.visibleMedia("all")
                    +com.animeshelf.app.hidden.HiddenSql.visibilityClause("m","all")
                    +com.animeshelf.app.hidden.HiddenSql.notPending("m");
            return itemBounds=new SmartRule.Sql(vis,List.of());
        }
        var bounds=SearchSpec.parse(spec.json());
        bounds.term="";
        bounds.fields.remove(IMAGE_TEXT);
        SmartRule.Sql compiled;
        if(bounds.legacy){
            compiled=legacyBoundsSql(bounds,stop);
        }else{
            Long parentId=bounds.parent>0?bounds.parent:null;
            SmartRule resolved=AlbumRules.draft(db,bounds.rule(db,true),parentId,0,stop);
            markPointLookups(resolved.conditions,resolved.groups,stop);
            SmartRule.Sql part=QueryDefinition.compile(resolved,QueryDefinition.now());
            String vis=com.animeshelf.app.hidden.HiddenSql.visibilityClause("m","all")
                    +com.animeshelf.app.hidden.HiddenSql.notPending("m");
            compiled=new SmartRule.Sql("1=1"+vis+" AND ("+part.where+")",part.args);
        }
        return itemBounds=compiled;
    }

    private SmartRule.Sql legacyBoundsSql(SearchSpec bounds,CancellationSignal stop){
        var restrictions=new ArrayList<String>();
        var args=new ArrayList<String>();
        restrictions.add(GlobalSearch.live());
        SmartRule rule=bounds.rule(db,false);
        if(!rule.conditions.isEmpty()||!rule.groups.isEmpty()){
            SmartRule resolved=AlbumRules.draft(db,rule,null,0,stop);
            markPointLookups(resolved.conditions,resolved.groups,stop);
            SmartRule.Sql filter=QueryDefinition.compile(resolved,QueryDefinition.now());
            restrictions.add("("+filter.where+")");
            args.addAll(filter.args);
        }
        for(var entry:bounds.filters.entrySet()){
            String key=entry.getKey();
            if(key.startsWith("tagGroup:")||key.equals("stack")||key.equals("pending")){
                SmartRule.Condition c=key.startsWith("tagGroup:")?new SmartRule.Condition("tagGroup","eq",key.substring(9))
                        :new SmartRule.Condition(key,"eq",entry.getValue());
                QueryDefinition.validate(c);
                c.anchorTag=TagQueryPlan.POINT_LOOKUP;
                restrictions.add(QueryDefinition.predicate(c,args));
            }
        }
        return new SmartRule.Sql(String.join(" AND ",restrictions),args);
    }

    private void markPointLookups(List<SmartRule.Condition> cs,List<SmartRule.Group> gs,CancellationSignal stop){
        for(var c:cs){
            if("tagId".equals(c.field)||SmartTagRules.matches(c)||"tagGroup".equals(c.field)
                    ||"albumId".equals(c.field)||"origin".equals(c.field)){
                c.anchorTag=TagQueryPlan.POINT_LOOKUP;
            }else if("mediaText".equals(c.field)){
                c.resolvedText=itemTextPredicate(db,QueryDefinition.textSpec(c.value),stop);
            }
        }
        for(var g:gs)markPointLookups(g.conditions,g.groups,stop);
    }

    private boolean matchesBounds(long id,CancellationSignal stop){
        var bounds=boundsSql(stop);
        var args=new ArrayList<String>(bounds.args.size()+1);
        args.add(Long.toString(id));args.addAll(bounds.args);
        try(Cursor c=db.getReadableDatabase().rawQuery(
                "SELECT 1 FROM media m WHERE m.id=? AND ("+bounds.where+") LIMIT 1",
                args.toArray(new String[0]),stop)){
            return c.moveToFirst();
        }
    }

    SmartRule.Sql itemTextPredicate(CancellationSignal stop){return itemTextPredicate(db,spec,stop);}

    private static SmartRule.Sql itemTextPredicate(AppDatabase db,SearchSpec spec,CancellationSignal stop){
        String word=spec.term.trim();
        if(word.isEmpty())return new SmartRule.Sql("1",List.of());
        String p=GlobalSearch.pattern(word);
        var branches=new ArrayList<String>();
        var args=new ArrayList<String>();
        for(Category field:fields(spec)){
            stop.throwIfCanceled();
            if(field==MODEL_FEATURES||field==IMAGE_TEXT)continue;
            if(field==TAGS){
                long[] matchedTags=TagSearchIndex.matchingTagIds(db.getReadableDatabase(),word);
                if(matchedTags.length>0){
                    if(matchedTags.length<=200){
                        var in=new StringBuilder("EXISTS(SELECT 1 FROM media_tags mt WHERE mt.media_id=m.id AND mt.tag_id IN(");
                        for(int i=0;i<matchedTags.length;i++){
                            if(i>0)in.append(',');
                            in.append(matchedTags[i]);
                        }
                        in.append("))");
                        branches.add(in.toString());
                    }else{
                        branches.add("EXISTS(SELECT 1"+TAG+" WHERE mt.media_id=m.id AND "+TAG_MATCH+")");
                        args.add(p);args.add(p);
                    }
                }
            }else if(!Category.entity(field)){
                SmartRule.Sql condition=GlobalSearch.predicateForItem(db,field,word,stop);
                if(condition!=null){branches.add("("+condition.where+")");args.addAll(condition.args);}
            }else if(spec.legacy){
                if(field==GROUPS){
                    branches.add("EXISTS(SELECT 1 FROM media_tags mt JOIN tag_group_items gi ON gi.tag_id=mt.tag_id"
                            +" JOIN tag_groups g ON g.id=gi.group_id WHERE mt.media_id=m.id AND g.name"+LIKE+")");
                    args.add(p);
                }else if(field==ALBUMS||field==SMART_ALBUMS){
                    try(Cursor rows=db.getReadableDatabase().rawQuery(
                            SearchSpec.ALBUM_TREE+"SELECT id,smart FROM tree WHERE title"+LIKE,
                            new String[]{p},stop)){
                        var ordinary=new ArrayList<String>();
                        while(rows.moveToNext()){
                            stop.throwIfCanceled();
                            if(rows.getInt(1)==0){if(field==ALBUMS)ordinary.add(Long.toString(rows.getLong(0)));}
                            else if(field==SMART_ALBUMS){
                                SmartRule.Sql smartSql=AlbumRules.sql(db,rows.getLong(0));
                                branches.add("("+smartSql.where+")");args.addAll(smartSql.args);
                            }
                        }
                        if(!ordinary.isEmpty()){
                            branches.add("EXISTS(SELECT 1 FROM album_items ai WHERE ai.media_id=m.id AND ai.album_id IN ("
                                    +String.join(",",ordinary)+"))");
                        }
                    }
                }
            }
        }
        if(branches.isEmpty())return new SmartRule.Sql("0",List.of());
        return new SmartRule.Sql("COALESCE("+String.join(" OR ",branches)+",0)",args);
    }

    private boolean isMatchedStackSibling(long id,CancellationSignal stop){
        long stackId=0;
        String liveItem="m.deleted=0 AND m.excluded=0 AND m.offline=0"
                +com.animeshelf.app.hidden.HiddenSql.visibilityClause("m","all")
                +com.animeshelf.app.hidden.HiddenSql.notPending("m");
        try(Cursor c=db.getReadableDatabase().rawQuery(
                "SELECT m.stack_id FROM media m WHERE m.id=? AND m.stack_id>0 AND "+liveItem
                        +" AND EXISTS(SELECT 1 FROM media_stacks s WHERE s.id=m.stack_id)"
                        +" AND NOT EXISTS(SELECT 1 FROM stack_reconcile r WHERE r.stack_id=m.stack_id)",
                new String[]{Long.toString(id)},stop)){
            if(c.moveToFirst())stackId=c.getLong(0);
        }
        if(stackId<=0)return false;
        long[] ready=ids;
        if(features!=null||ready!=null){
            try(Cursor c=db.getReadableDatabase().rawQuery(
                    "SELECT m.id FROM media m WHERE m.stack_id=? AND m.stack_id>0 AND m.id<>?",
                    new String[]{Long.toString(stackId),Long.toString(id)},stop)){
                while(c.moveToNext()){
                    stop.throwIfCanceled();
                    long other=c.getLong(0);
                    if(features!=null?features.hasMember(other):Arrays.binarySearch(ready,other)>=0)return true;
                }
            }
            return false;
        }
        var bounds=boundsSql(stop);
        var text=itemTextPredicate(stop);
        var args=new ArrayList<String>(bounds.args.size()+text.args.size()+2);
        args.add(Long.toString(stackId));args.add(Long.toString(id));
        args.addAll(bounds.args);args.addAll(text.args);
        try(Cursor c=db.getReadableDatabase().rawQuery(
                "SELECT 1 FROM media m WHERE m.stack_id=? AND m.stack_id>0 AND m.id<>? AND ("+bounds.where+") AND ("+text.where+") LIMIT 1",
                args.toArray(new String[0]),stop)){
            return c.moveToFirst();
        }
    }

    private String matchingAlias(long tagId,String lower,CancellationSignal stop){
        try(Cursor c=db.getReadableDatabase().rawQuery(
                "SELECT alias FROM tag_aliases WHERE tag_id=? ORDER BY alias",
                new String[]{Long.toString(tagId)},stop)){
            while(c.moveToNext()){
                String alias=c.getString(0);
                if(alias!=null&&alias.toLowerCase(Locale.ROOT).contains(lower))return alias;
            }
        }
        return null;
    }

    private List<String> collectReasons(long id,CancellationSignal stop){
        var reasons=new ArrayList<String>();
        String idArg=Long.toString(id);
        if(!spec.term.trim().isEmpty())for(Category field:fields()){
            stop.throwIfCanceled();
            if(field==IMAGE_TEXT){
                // Actual text is loaded by the secure preview pane only after a fresh grant check.
                if(features!=null&&features.ocr!=null&&features.ocr.version(id)>0)reasons.add("图片内文字");
            }else if(field==MODEL_FEATURES){
                String why=features.explain(id,stop);
                if(!why.isEmpty())reasons.add(why);
            }else if(field==TAGS){
                String word=spec.term.trim(),lower=word.toLowerCase(Locale.ROOT);
                long[] matchedTags=TagSearchIndex.matchingTagIds(db.getReadableDatabase(),word);
                if(matchedTags.length==0)continue;
                if(matchedTags.length<=200){
                    var in=new StringBuilder();
                    for(int i=0;i<matchedTags.length;i++){
                        if(i>0)in.append(',');
                        in.append(matchedTags[i]);
                    }
                    String sql="SELECT t.id,t.name FROM media_tags mt JOIN tags t ON t.id=mt.tag_id"
                            +" WHERE mt.media_id=? AND mt.tag_id IN("+in+") ORDER BY t.id";
                    try(Cursor c=db.getReadableDatabase().rawQuery(sql,new String[]{idArg},stop)){
                        while(c.moveToNext()){
                            String name=c.getString(1)==null?"":c.getString(1);
                            String alias=name.toLowerCase(Locale.ROOT).contains(lower)?null:matchingAlias(c.getLong(0),lower,stop);
                            reasons.add("标签和别名　"+(alias==null?"":"别名 "+alias+" → ")+name);
                        }
                    }
                }else{
                    String p=GlobalSearch.pattern(spec.term);
                    String sql="SELECT t.name,CASE WHEN t.name"+LIKE+" THEN NULL ELSE"
                            +" (SELECT min(alias) FROM tag_aliases WHERE tag_id=t.id AND alias"+LIKE+") END"
                            +TAG+" WHERE mt.media_id=? AND "+TAG_MATCH+" ORDER BY t.id";
                    try(Cursor c=db.getReadableDatabase().rawQuery(sql,new String[]{p,p,idArg,p,p},stop)){
                        while(c.moveToNext())reasons.add("标签和别名　"+(c.isNull(1)?"":"别名 "+c.getString(1)+" → ")+c.getString(0));
                    }
                }
            }else if(field==PATHS){
                String word=spec.term.trim();
                SmartRule.Sql condition=GlobalSearch.predicateForItem(db,field,word,stop);
                if(condition==null)continue;
                var params=new ArrayList<String>(condition.args.size()+1);
                params.add(idArg);params.addAll(condition.args);
                try(Cursor c=db.getReadableDatabase().rawQuery(
                        "SELECT "+PATH+",coalesce(m.path,'') FROM media m WHERE m.id=? AND ("+condition.where+")",
                        params.toArray(new String[0]),stop)){
                    if(c.moveToFirst()){
                        String display=c.getString(0)==null?"":c.getString(0);
                        String full=c.getString(1)==null?"":c.getString(1);
                        String chosen=display.toLowerCase(Locale.ROOT).contains(word.toLowerCase(Locale.ROOT))||full.isEmpty()?display:full;
                        reasons.add(field.label+(chosen.isEmpty()?"":"　"+chosen));
                    }
                }
            }else if(!Category.entity(field)){
                String word=spec.term.trim();
                SmartRule.Sql condition=GlobalSearch.predicateForItem(db,field,word,stop);
                if(condition==null)continue;
                String label=field==FILES?"m.name":field==STATUS||field==METADATA?"?":"''";
                var params=new ArrayList<String>(condition.args.size()+2);
                if(label.equals("?"))params.add(word);
                params.add(idArg);
                params.addAll(condition.args);
                try(Cursor c=db.getReadableDatabase().rawQuery("SELECT "+label+" FROM media m WHERE m.id=? AND ("
                        +condition.where+")",params.toArray(new String[0]),stop)){
                    if(c.moveToFirst())reasons.add(field.label+(c.getString(0)==null||c.getString(0).isEmpty()?"":"　"+c.getString(0)));
                }
            }else if(spec.legacy){
                String p=GlobalSearch.pattern(spec.term);
                if(field==GROUPS){
                    try(Cursor c=db.getReadableDatabase().rawQuery(
                            "SELECT 1 FROM media_tags mt JOIN tag_group_items gi ON gi.tag_id=mt.tag_id"
                                    +" JOIN tag_groups g ON g.id=gi.group_id WHERE mt.media_id=? AND g.name"+LIKE+" LIMIT 1",
                            new String[]{idArg,p},stop)){
                        if(c.moveToFirst())reasons.add(field.label);
                    }
                }else if(field==ALBUMS){
                    try(Cursor c=db.getReadableDatabase().rawQuery(
                            SearchSpec.ALBUM_TREE+"SELECT 1 FROM album_items ai JOIN tree ON tree.id=ai.album_id"
                                    +" WHERE ai.media_id=? AND tree.smart=0 AND tree.title"+LIKE+" LIMIT 1",
                            new String[]{idArg,p},stop)){
                        if(c.moveToFirst())reasons.add(field.label);
                    }
                }else if(field==SMART_ALBUMS){
                    try(Cursor rows=db.getReadableDatabase().rawQuery(
                            SearchSpec.ALBUM_TREE+"SELECT id FROM tree WHERE smart=1 AND title"+LIKE,
                            new String[]{p},stop)){
                        while(rows.moveToNext()){
                            stop.throwIfCanceled();
                            SmartRule.Sql smartSql=AlbumRules.sql(db,rows.getLong(0));
                            var params=new ArrayList<String>(smartSql.args.size()+1);
                            params.add(idArg);params.addAll(smartSql.args);
                            try(Cursor hit=db.getReadableDatabase().rawQuery(
                                    "SELECT 1 FROM media m WHERE m.id=? AND ("+smartSql.where+") LIMIT 1",
                                    params.toArray(new String[0]),stop)){
                                if(hit.moveToFirst()){reasons.add(field.label);break;}
                            }
                        }
                    }
                }
            }
        }
        return reasons;
    }

    String explain(long id,CancellationSignal stop){
        check();
        long[] ready=ids;
        if(features!=null||ready!=null){
            boolean direct=features!=null?features.hasMember(id):Arrays.binarySearch(ready,id)>=0;
            if(!direct){
                boolean sibling=isMatchedStackSibling(id,stop);
                check();
                return sibling?STACK_SIBLING:null;
            }
            var reasons=collectReasons(id,stop);
            check();
            return String.join("\n",reasons);
        }
        if(!matchesBounds(id,stop)){
            boolean sibling=isMatchedStackSibling(id,stop);
            check();
            return sibling?STACK_SIBLING:null;
        }
        if(spec.term.trim().isEmpty()){
            check();
            return "";
        }
        var reasons=collectReasons(id,stop);
        if(reasons.isEmpty()){
            boolean sibling=isMatchedStackSibling(id,stop);
            check();
            return sibling?STACK_SIBLING:null;
        }
        check();
        return String.join("\n",reasons);
    }
}
