package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import java.util.*;
import java.util.function.Consumer;

/** One live request. The derived index never represents the user's current access or choices. */
final class FeatureSearch {
    final SmartRule.Sql sql;
    final String notice;
    private final AssistStore store;
    private final FeatureLexicon lexicon;
    private final MappingReadAccess access;
    private final AssistRecommendationCache.ReviewRevision revision;
    private final String generation;
    private final String postings;
    private final List<String> keys;
    private final long[] modelIds, allIds;
    private final SmartRule.Sql ordinary;

    static FeatureSearch prepare(AppDatabase library,SearchSpec spec,CancellationSignal stop,Consumer<String> notify){
        stop.throwIfCanceled();
        if(notify!=null)notify.accept("正在查找模型特征…");
        try{return new FeatureSearch(library,spec,stop,notify);}
        catch(android.database.sqlite.SQLiteFullException full){
            throw new IllegalStateException("空间不足，无法准备索引。可取消模型特征继续搜索",full);
        }
    }

    private FeatureSearch(AppDatabase library,SearchSpec spec,CancellationSignal stop,Consumer<String> notify){
        store=new AssistStore(library);
        SQLiteDatabase db=store.db();
        lexicon=FeatureLexicon.get(library.appContext(),stop);
        var found=lexicon.find(spec.term,stop);
        var bounds=SearchSpec.parse(spec.json());
        bounds.term="";
        var scope=bounds.active()?bounds.compile(library,stop):new SmartRule.Sql(LibraryQuery.visibleMedia("all"),List.of());
        var text=new SearchSpec();
        text.term=spec.term;
        text.fields.clear();
        text.fields.addAll(spec.fields);
        text.fields.remove(GlobalSearch.Category.MODEL_FEATURES);
        text.fields.removeIf(GlobalSearch.Category::entity);
        ordinary=text.fields.isEmpty()?null:text.compile(library,stop);
        generation=found.ids().length==0?null:FeatureIndex.ensure(store,lexicon,stop,notify);
        revision=AssistRecommendationCache.reviewRevision(store);
        access=new MappingReadAccess(library.appContext());
        List<String> parameters=new ArrayList<>(scope.args);
        String model="0",message=found.notice();
        keys=new ArrayList<>();
        Ids accepted=new Ids(), denied=new Ids();
        if(generation!=null){
            if(notify!=null)notify.accept("正在核对匹配范围…");
            String visible=MappingHits.visible()+" AND "+AssistStore.cached(store.engine);
            postings=matchingPosts(db,found.ids(),stop);
            model="m.id IN ("+postings.replace("%s","p.media_id")+") AND "+visible;
            String damaged="SELECT 1 FROM media m NOT INDEXED WHERE m.id IN"
                    +" (SELECT media_id FROM feature_state WHERE status=2) AND "+visible+" AND ("+scope.where+") LIMIT 1";
            if(any(db,damaged,scope.args,stop))
                throw new IllegalStateException("部分识别数据损坏，结果不完整。请重新识别或取消模型特征");
            parameters.addAll(keys);
            guard(parameters);
            readAccess(library,"SELECT m.id,m.uri FROM media m NOT INDEXED WHERE ("+scope.where+") AND "+model,
                    parameters,access,accepted,denied,stop);
            if(accepted.n==0){
                model="0";
                parameters.clear();
                parameters.addAll(scope.args);
                if(denied.n>0)message="匹配图片暂不可读";
                else if(!any(db,"SELECT 1 FROM "+store.engine.table+" w CROSS JOIN media m ON "
                        +AssistStore.revision(store.engine)+" WHERE "+MappingHits.visible()+" LIMIT 1",List.of(),stop))
                    message="暂无可搜索的识别结果";
            }else if(accepted.n<=128&&bounds.active()){
                // Retain the verified narrow set instead of re-expanding a popular feature for every page.
                parameters.clear();
                parameters.addAll(scope.args);
                model=visible+" AND m.id IN ("+accepted.rows(parameters)+")";
            }else if(denied.n>0){
                // Usually zero denials. Only encode the smaller side of a partial grant.
                if(denied.n<accepted.n)model+=" AND m.id NOT IN ("+denied.rows(parameters)+")";
                else{
                    parameters.clear();
                    parameters.addAll(scope.args);
                    model=visible+" AND m.id IN ("+accepted.rows(parameters)+")";
                }
            }
        }else postings="";
        modelIds=accepted.sorted();
        notice=message;
        String where="("+scope.where+") AND ";
        if(ordinary!=null){
            // An image may still match a regular field after its model evidence was excluded.
            where+="m.id IN (SELECT m.id FROM media m NOT INDEXED WHERE "+model
                    +" UNION ALL SELECT m.id FROM "+GlobalSearch.mediaSource(ordinary)+" WHERE "+ordinary.where+")";
            parameters.addAll(ordinary.args);
        }else where+="("+model+")";
        guard(parameters);
        sql=new GlobalSearch.IdFilter(where,parameters);
        if(ordinary==null)allIds=modelIds;
        else{
            Ids result=new Ids();
            try(IndexWindow scan=IndexWindow.open(library,"SELECT m.id FROM media m NOT INDEXED WHERE "+GlobalSearch.live()+" AND "+where,
                    parameters.toArray(new String[0]),stop)){
                while(scan.rows.moveToNext()){stop.throwIfCanceled();result.add(scan.rows.getLong(0));}
            }
            allIds=result.sorted();
        }
        check();
    }

    private String matchingPosts(SQLiteDatabase db,int[] ids,CancellationSignal stop){
        if(!any(db,"SELECT 1 WHERE EXISTS(SELECT 1 FROM assist_ignore_features)"
                +" OR EXISTS(SELECT 1 FROM assist_rejected) OR EXISTS(SELECT 1 FROM assist_ignore_tags)"
                +" OR EXISTS(SELECT 1 FROM autotag_excluded)",List.of(),stop)){
            StringJoiner values=new StringJoiner(",");
            for(int id:ids)values.add(Integer.toString(id));
            return "SELECT %s FROM feature_posting p WHERE p.feature_id IN ("+values+")";
        }
        for(int i:ids)keys.add(lexicon.words[i].key());
        var targets=MappingStore.searchTargets(db,new HashSet<>(keys),stop);
        StringJoiner values=new StringJoiner(",");
        for(int i=0;i<keys.size();i++)values.add("("+ids[i]+",?,"+targets.get(keys.get(i))+")");
        return "WITH wanted(fid,word,target) AS (VALUES "+values+") SELECT %s FROM wanted f"
                +" CROSS JOIN feature_posting p ON p.feature_id=f.fid"
                +" WHERE NOT EXISTS(SELECT 1 FROM assist_ignore_features i WHERE i.feature=f.word)"
                +" AND NOT EXISTS(SELECT 1 FROM assist_rejected r WHERE r.feature=f.word AND r.media_id=p.media_id)"
                +" AND (f.target IS NULL OR (NOT EXISTS(SELECT 1 FROM assist_ignore_tags t WHERE t.tag_id=f.target)"
                +" AND NOT EXISTS(SELECT 1 FROM autotag_excluded e WHERE e.tag_id=f.target AND e.media_id=p.media_id)))";
    }

    private static void guard(List<String> args){
        if(args.size()>900)throw new IllegalArgumentException("条件过多，请缩小匹配范围");
    }
    private static boolean any(SQLiteDatabase db,String query,List<String> args,CancellationSignal stop){
        try(Cursor c=db.rawQuery(query,args.toArray(new String[0]),stop)){return c.moveToFirst();}
    }

    void check(){
        if(!access.current())throw new IllegalStateException("图片访问权限已变化，请轻点重查");
        if(!revision.equals(AssistRecommendationCache.reviewRevision(store))
                ||!FeatureIndex.ready(store.db(),generation))throw new FeatureIndex.Updating();
    }

    List<Long> raw(CancellationSignal stop){
        List<Long> ids=new ArrayList<>(allIds.length);
        for(long id:allIds){
            if((ids.size()&255)==0)stop.throwIfCanceled();
            ids.add(id);
        }
        check();
        return ids;
    }

    FeatureSearch recheck(SearchSpec spec,CancellationSignal stop){
        check();
        FeatureSearch latest=prepare(store.library,spec,stop,null);
        if(!Arrays.equals(allIds,latest.allIds)||!Arrays.equals(modelIds,latest.modelIds))
            throw SearchEvidence.changed();
        check();
        return latest;
    }
    // Only model-exclusive hits need extra read guards for a union or a distribution row.
    Set<Long> exclusive(CancellationSignal stop){
        var protectedIds=modelSelection();
        if(ordinary!=null&&!protectedIds.isEmpty()){
            try(var scan=IndexWindow.open(store.library,"SELECT m.id FROM "+GlobalSearch.mediaSource(ordinary)
                    +" WHERE "+ordinary.where,ordinary.args.toArray(new String[0]),stop)){
                while(scan.rows.moveToNext()){
                    stop.throwIfCanceled();
                    protectedIds.remove(scan.rows.getLong(0));
                }
            }
        }
        check();
        return protectedIds;
    }

    void requireSame(List<Long> ids){
        check();
        if(ids.size()!=allIds.length||!Arrays.equals(allIds,ids.stream().mapToLong(Long::longValue).sorted().toArray()))
            throw new IllegalStateException("匹配范围已变化，请重新核对");
    }

    String explain(long id,CancellationSignal stop){
        check();
        if(Arrays.binarySearch(modelIds,id)<0)return "";
        try(Cursor media=store.db().rawQuery("SELECT m.uri FROM media m WHERE m.id=? AND "+MappingHits.visible(),
                new String[]{Long.toString(id)},stop)){
            if(!media.moveToFirst()||!access.readable(Collections.singletonMap(id,media.getString(0)),stop).contains(id))
                throw new IllegalStateException("图片已不可读，请刷新搜索");
        }
        List<String> args=new ArrayList<>(keys);
        args.add(Long.toString(id));
        StringJoiner result=new StringJoiner("\n");
        try(Cursor c=store.db().rawQuery(postings.replace("%s","p.feature_id")+" AND p.media_id=?",args.toArray(new String[0]),stop)){
            while(c.moveToNext())result.add(lexicon.describe(c.getInt(0)));
        }
        check();
        return result.length()==0?"":"模型特征\n"+result;
    }

    int modelCount(){return modelIds.length;}
    boolean hasModel(long id){return Arrays.binarySearch(modelIds,id)>=0;}
    boolean hasMember(long id){return Arrays.binarySearch(allIds,id)>=0;}
    long[] members(){return allIds.clone();}
    void eachPost(CancellationSignal stop,java.util.function.BiConsumer<Long,Integer> accept){
        if(modelIds.length==0)return;
        check();
        try(IndexWindow window=IndexWindow.open(store.library,postings.replace("%s","p.media_id,p.feature_id"),
                keys.toArray(new String[0]),stop)){
            while(window.rows.moveToNext()){
                stop.throwIfCanceled();
                long id=window.rows.getLong(0);
                if(hasModel(id))accept.accept(id,window.rows.getInt(1));
            }
        }
        check();
    }
    String describe(int id){return lexicon.describe(id);}
    String snapshotPrefix(){
        return modelIds.length==0?"":modelIds.length==allIds.length?"features:":"mixed:";
    }
    Set<Long> modelSelection(){
        Set<Long> result=new LinkedHashSet<>();
        for(long id:modelIds)result.add(id);
        return result;
    }
    static boolean fixed(LibraryQuery q){
        return q!=null&&"globalSearch".equals(q.mode)&&(q.rule.startsWith("features:")||q.rule.startsWith("mixed:"));
    }

    /** The managed set is frozen, not a saved query. Never add new hits or re-test text, scores or tags. */
    static void prune(AppDatabase library,String token,CancellationSignal stop){
        SQLiteDatabase db=library.getWritableDatabase();
        var access=new MappingReadAccess(library.appContext());
        var denied=new Ids();
        String source=token.startsWith("mixed:")?token+"#model":token;
        String query="SELECT m.id,CASE WHEN "+MappingHits.visible()+" THEN m.uri END FROM global_search_media g"
                +" CROSS JOIN media m ON m.id=g.media_id WHERE g.token=?";
        long epoch=library.fileEpoch();
        readAccess(library,query,List.of(source),access,null,denied,stop);
        stop.throwIfCanceled();
        if(!access.current()||epoch!=library.fileEpoch())throw new IllegalStateException("图片访问范围已变化，请刷新");
        if(denied.n==0)return;
        db.beginTransactionNonExclusive();
        try{
            for(int start=0;start<denied.n;start+=400){
                stop.throwIfCanceled();
                int count=Math.min(400,denied.n-start);
                String[] args=new String[count+2];args[0]=token;args[1]=source;
                for(int j=0;j<count;j++)args[j+2]=Long.toString(denied.ids[start+j]);
                db.delete("global_search_media","token IN (?,?) AND media_id IN ("+BulkMetadataEdit.marks(count)+")",args);
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }

    private static void readAccess(AppDatabase library,String query,List<String> args,MappingReadAccess access,
                           Ids accepted,Ids denied,CancellationSignal stop){
        try(IndexWindow scan=IndexWindow.open(library,query,args.toArray(new String[0]),stop)){
            Cursor c=scan.rows;
            var page=new LinkedHashMap<Long,String>();
            while(true){
                stop.throwIfCanceled();
                page.clear();
                int size=0;
                while(size<256&&c.moveToNext()){
                    size++;
                    long id=c.getLong(0);
                    String uri=c.getString(1);
                    if(access.fullyGranted(uri)){
                        if(accepted!=null)accepted.add(id);
                    }else page.put(id,uri);
                }
                if(size==0)break;
                var allowed=access.readable(page,stop);
                for(long id:page.keySet()){
                    if(!allowed.contains(id))denied.add(id);
                    else if(accepted!=null)accepted.add(id);
                }
                if(size<256)break;
            }
        }
    }

    /** Local IDs are positive 64-bit integers. Avoid a SQL variable per item for partial grants. */
    static final class Ids {
        long[] ids=new long[32];
        int n;
        void add(long id){
            if(n==ids.length)ids=Arrays.copyOf(ids,2*n);
            ids[n++]=id;
        }
        long[] sorted(){
            long[] data=Arrays.copyOf(ids,n);
            Arrays.sort(data);
            return data;
        }
        String rows(List<String> args){
            if(n<=128){
                StringJoiner items=new StringJoiner(",");
                for(int i=0;i<n;i++)items.add(Long.toString(ids[i]));
                return items.toString();
            }
            StringJoiner chunks=new StringJoiner(",");
            for(int at=0;at<n;at+=256){
                StringBuilder block=new StringBuilder();
                for(int i=at;i<Math.min(n,at+256);i++){
                    String value=Long.toString(ids[i]);
                    block.append("0000000000000000000",0,19-value.length()).append(value);
                }
                args.add(block.toString());
                chunks.add("(?)");
            }
            return "WITH RECURSIVE blocks(s) AS (VALUES "+chunks+"),"
                    +" pos(k) AS (VALUES(1) UNION ALL SELECT k+19 FROM pos WHERE k+19<=4864)"
                    +" SELECT CAST(substr(s,k,19) AS INTEGER) FROM blocks CROSS JOIN pos WHERE k<=length(s)";
        }
    }
}
