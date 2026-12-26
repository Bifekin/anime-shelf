package com.animeshelf.app;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/** One live request. The derived index never represents the user's current access or choices. */
final class FeatureSearch {
    static final int FEATURE_BATCH=FeatureLexicon.LIMIT;
    static final String FALLBACK_NOTICE="当前范围无精确命中，已显示包含该词的特征";
    static final String DEGRADED_NOTICE="部分模型数据异常，当前仅显示常规搜索结果";
    private static final int PROBE_THRESHOLD=16, LOOSE_SCAN_THRESHOLD=2048, ARG_LIMIT=900, IDS_MAX_ARGS=450, SEGMENT_BUDGET=16;
    private static final int[] EMPTY_INT=new int[0];
    private static final long[] EMPTY_LONG=new long[0];

    final SmartRule.Sql sql;
    final String notice;
    private final AssistStore store;
    private final FeatureLexicon lexicon;
    private final MappingReadAccess access;
    private final AssistRecommendationCache.ReviewRevision revision;
    private final String generation;
    private final boolean degraded;
    private final int[] activeFeatures;
    private final BitSet activeBits;
    private final boolean filtered;
    private final Map<String,Long> activeTargets;
    private final long[] modelIds, allIds;
    private final long[] ordinaryIds;
    final OcrMatches ocr;
    private final SmartRule.Sql ordinary;

    private record BatchQuery(String sql,List<String> keys){}
    private record EvalResult(int[] present,Ids accepted,Ids denied,BatchQuery singleBatch,Map<String,Long> targets){}

    static FeatureSearch prepare(AppDatabase library,SearchSpec spec,CancellationSignal stop,Consumer<String> notify){
        stop.throwIfCanceled();
        if(notify!=null)notify.accept(spec.ocrSearch()?"正在查找图片内文字…":"正在查找模型特征…");
        try{return new FeatureSearch(library,spec,stop,notify);}
        catch(android.database.sqlite.SQLiteFullException full){
            throw new IllegalStateException("空间不足，无法准备索引。可取消模型特征继续搜索",full);
        }
    }

    private FeatureSearch(AppDatabase library,SearchSpec spec,CancellationSignal stop,Consumer<String> notify){
        store=new AssistStore(library);
        SQLiteDatabase db=store.db();
        var bounds=SearchSpec.parse(spec.json());
        bounds.term="";
        bounds.fields.remove(GlobalSearch.Category.IMAGE_TEXT);
        var scope=bounds.active()?bounds.compile(library,stop):new SmartRule.Sql(LibraryQuery.visibleMedia("all"),List.of());
        var text=new SearchSpec();
        text.term=spec.term;
        text.fields.clear();
        text.fields.addAll(spec.fields);
        text.fields.remove(GlobalSearch.Category.MODEL_FEATURES);
        text.fields.remove(GlobalSearch.Category.IMAGE_TEXT);
        text.fields.removeIf(GlobalSearch.Category::entity);
        ordinary=text.fields.isEmpty()?null:text.compile(library,stop);
        ocr=spec.ocrSearch()?OcrLookup.search(library,spec.term,scope,bounds.active(),stop,notify):null;
        FeatureLexicon loadedLexicon=null;
        FeatureLexicon.Matches found=null;
        String readyGen=null;
        boolean modelDegraded=false;
        String message="";
        if(spec.modelSearch())try{
            loadedLexicon=FeatureLexicon.get(library.appContext(),stop);
            found=loadedLexicon.find(spec.term,stop);
            message=found.notice();
            readyGen=found.ids().length==0?null:FeatureIndex.ensure(store,loadedLexicon,stop,notify);
        }catch(IllegalStateException|android.database.sqlite.SQLiteFullException error){
            if(ocr==null&&(ordinary==null||error instanceof FeatureIndex.Updating))throw error;
            modelDegraded=true;
            message=ocr==null?DEGRADED_NOTICE:"模型特征暂不可用，仅显示已核实的结果";
        }
        lexicon=loadedLexicon;
        generation=readyGen;
        revision=spec.modelSearch()?AssistRecommendationCache.reviewRevision(store):null;
        access=new MappingReadAccess(library.appContext());
        String visible=MappingHits.visible()+" AND "+AssistStore.cached(store.engine);
        boolean hasExclusions=false;
        EvalResult eval=null;
        if(!modelDegraded&&generation!=null){
            guard(scope.args);
            String damaged="SELECT 1 FROM media m NOT INDEXED WHERE m.id IN"
                    +" (SELECT media_id FROM feature_state WHERE status=2) AND "+visible+" AND ("+scope.where+") LIMIT 1";
            if(any(db,damaged,scope.args,stop)){
                if(ordinary==null&&ocr==null)
                    throw new IllegalStateException("部分识别数据损坏，结果不完整。请重新识别或取消模型特征");
                modelDegraded=true;
                message=ocr==null?DEGRADED_NOTICE:"部分模型数据异常，仅显示已核实的结果";
            }
        }
        if(!modelDegraded&&generation!=null){
            hasExclusions=hasExclusions(db,stop);
            MappingStore.SearchResolver resolver=hasExclusions?new MappingStore.SearchResolver(db,stop):null;
            eval=evaluate(library,db,scope,visible,found.ids(),hasExclusions,resolver,found.exact(),access,notify,stop);
            if(eval.accepted.n==0&&eval.denied.n==0&&found.exact()){
                // Only fall back after confirming permissions, review state and index are still valid.
                check();
                int[] contains=lexicon.findContains(spec.term,stop);
                if(contains.length>0){
                    EvalResult fallback=evaluate(library,db,scope,visible,contains,hasExclusions,resolver,false,access,notify,stop);
                    if(fallback.accepted.n>0){
                        eval=fallback;
                        String base=lexicon.baseNotice();
                        message=base.isEmpty()?FALLBACK_NOTICE:base+" · "+FALLBACK_NOTICE;
                    }else if(fallback.denied.n>0){
                        eval=fallback;
                        message="匹配图片暂不可读";
                    }
                }
            }
            if(eval.accepted.n==0){
                if(eval.denied.n>0)message="匹配图片暂不可读";
                else if(!any(db,"SELECT 1 FROM "+store.engine.table+" w CROSS JOIN media m ON "
                        +AssistStore.revision(store.engine)+" WHERE "+MappingHits.visible()+" LIMIT 1",List.of(),stop))
                    message="暂无可搜索的识别结果";
                else message=lexicon.baseNotice();
            }
        }
        degraded=modelDegraded;
        filtered=hasExclusions;
        activeFeatures=eval==null||eval.accepted.n==0?EMPTY_INT:eval.present;
        activeBits=new BitSet(activeFeatures.length==0||lexicon==null?0:lexicon.words.length);
        for(int fid:activeFeatures)activeBits.set(fid);
        activeTargets=eval==null||eval.accepted.n==0||eval.targets==null?Collections.emptyMap():eval.targets;
        modelIds=eval==null||eval.accepted.n==0?EMPTY_LONG:eval.accepted.sorted();
        notice=message;
        ordinaryIds=ordinary==null?EMPTY_LONG:evaluateOrdinary(library,scope,ordinary,stop);
        long[] independent=unionSorted(modelIds,ordinaryIds);
        allIds=ocr==null?independent:unionSorted(independent,ocr.ids);
        sql=buildSql(scope,visible,bounds.active(),eval);
        check();
    }

    private static long[] evaluateOrdinary(AppDatabase library,SmartRule.Sql scope,SmartRule.Sql ordinary,CancellationSignal stop){
        guard(scope.args);
        guard(ordinary.args);
        if(scope.args.size()+ordinary.args.size()<=ARG_LIMIT){
            List<String> ordArgs=new ArrayList<>(scope.args.size()+ordinary.args.size());
            ordArgs.addAll(scope.args);
            ordArgs.addAll(ordinary.args);
            Ids ordIds=new Ids();
            try(IndexWindow scan=IndexWindow.open(library,"SELECT m.id FROM "+GlobalSearch.mediaSource(ordinary)
                    +" WHERE "+GlobalSearch.live()+" AND ("+scope.where+") AND ("+ordinary.where+")",
                    ordArgs.toArray(new String[0]),stop)){
                while(scan.rows.moveToNext()){stop.throwIfCanceled();ordIds.add(scan.rows.getLong(0));}
            }
            return ordIds.sorted();
        }
        // Scope + ordinary combined args exceed SQLite's bind budget: evaluate independently and intersect.
        Ids scoped=new Ids();
        try(IndexWindow scan=IndexWindow.open(library,"SELECT m.id FROM media m NOT INDEXED WHERE "
                +GlobalSearch.live()+" AND ("+scope.where+")",scope.args.toArray(new String[0]),stop)){
            while(scan.rows.moveToNext()){stop.throwIfCanceled();scoped.add(scan.rows.getLong(0));}
        }
        long[] scopeIds=scoped.sorted();
        if(scopeIds.length==0)return EMPTY_LONG;
        Ids ordIds=new Ids();
        try(IndexWindow scan=IndexWindow.open(library,"SELECT m.id FROM "+GlobalSearch.mediaSource(ordinary)
                +" WHERE "+GlobalSearch.live()+" AND ("+ordinary.where+")",
                ordinary.args.toArray(new String[0]),stop)){
            while(scan.rows.moveToNext()){
                stop.throwIfCanceled();
                long id=scan.rows.getLong(0);
                if(Arrays.binarySearch(scopeIds,id)>=0)ordIds.add(id);
            }
        }
        return ordIds.sorted();
    }

    private SmartRule.Sql buildSql(SmartRule.Sql scope,String visible,boolean bounded,EvalResult eval){
        if(allIds.length==0)return new GlobalSearch.IdFilter("0",List.of());
        int ordArgCount=ordinary==null?0:ordinary.args.size();
        if(ocr!=null){
            List<String> params=new ArrayList<>();
            return new GlobalSearch.IdFilter(GlobalSearch.live()+" AND m.id IN ("+
                    Ids.rows(allIds,allIds.length,params,IDS_MAX_ARGS)+")",params);
        }
        if(modelIds.length==0&&ordinary!=null){
            if(scope.args.size()+ordArgCount<=ARG_LIMIT){
                List<String> params=new ArrayList<>(scope.args.size()+ordArgCount);
                params.addAll(scope.args);
                params.addAll(ordinary.args);
                String where="("+scope.where+") AND m.id IN (SELECT m.id FROM "
                        +GlobalSearch.mediaSource(ordinary)+" WHERE "+ordinary.where+")";
                return new GlobalSearch.IdFilter(where,params);
            }
        }else if(eval!=null&&eval.singleBatch!=null&&eval.denied.n==0&&!(eval.accepted.n<=128&&bounded)){
            int directArgs=scope.args.size()+eval.singleBatch.keys.size()+ordArgCount;
            if(directArgs<=ARG_LIMIT){
                List<String> params=new ArrayList<>(directArgs);
                params.addAll(scope.args);
                params.addAll(eval.singleBatch.keys);
                String directModel="m.id IN ("+eval.singleBatch.sql.replace("%s","p.media_id")+") AND "+visible;
                String where="("+scope.where+") AND ";
                if(ordinary!=null){
                    where+="m.id IN (SELECT m.id FROM media m NOT INDEXED WHERE "+directModel
                            +" UNION ALL SELECT m.id FROM "+GlobalSearch.mediaSource(ordinary)+" WHERE "+ordinary.where+")";
                    params.addAll(ordinary.args);
                }else where+="("+directModel+")";
                return new GlobalSearch.IdFilter(where,params);
            }
        }
        List<String> params=new ArrayList<>();
        String where=GlobalSearch.live()+" AND m.id IN ("+Ids.rows(allIds,allIds.length,params,IDS_MAX_ARGS)+")";
        guard(params);
        return new GlobalSearch.IdFilter(where,params);
    }

    private EvalResult evaluate(AppDatabase library,SQLiteDatabase db,SmartRule.Sql scope,String visible,
                                int[] candidates,boolean hasExclusions,MappingStore.SearchResolver resolver,
                                boolean retainCatalog,MappingReadAccess access,
                                Consumer<String> notify,CancellationSignal stop){
        stop.throwIfCanceled();
        int[] present;
        if(candidates.length>PROBE_THRESHOLD||hasExclusions){
            if(notify!=null)notify.accept(candidates.length>PROBE_THRESHOLD?"正在匹配本地模型特征…":"正在核对匹配范围…");
            present=probePresent(db,candidates,stop);
        }else{
            if(notify!=null)notify.accept("正在核对匹配范围…");
            present=candidates;
        }
        Ids accepted=new Ids(), denied=new Ids();
        if(present.length==0)return new EvalResult(EMPTY_INT,accepted,denied,null,Collections.emptyMap());
        Map<String,Long> targets=Collections.emptyMap();
        if(hasExclusions&&resolver!=null&&resolver.active()){
            Set<String> presentKeys=new HashSet<>(present.length);
            for(int fid:present)presentKeys.add(lexicon.words[fid].key());
            targets=resolver.resolve(presentKeys,retainCatalog,stop);
        }
        guard(scope.args);
        if(hasExclusions&&ARG_LIMIT-scope.args.size()<SEGMENT_BUDGET){
            return evaluateSegmented(library,scope,visible,present,targets,access,notify,stop);
        }
        int batchSize=hasExclusions?Math.min(FEATURE_BATCH,ARG_LIMIT-scope.args.size()):FEATURE_BATCH;
        boolean multiBatch=present.length>batchSize;
        if(multiBatch&&notify!=null)notify.accept("正在匹配本地模型特征…");
        Set<Long> seen=multiBatch?new HashSet<>():null;
        BatchQuery single=null;
        for(int start=0;start<present.length;start+=batchSize){
            stop.throwIfCanceled();
            int end=Math.min(present.length,start+batchSize);
            BatchQuery batch=matchingPosts(present,start,end,hasExclusions,targets);
            List<String> params=new ArrayList<>(scope.args.size()+batch.keys.size());
            params.addAll(scope.args);
            params.addAll(batch.keys);
            guard(params);
            String model="m.id IN ("+batch.sql.replace("%s","p.media_id")+") AND "+visible;
            readAccess(library,"SELECT m.id,m.uri FROM media m NOT INDEXED WHERE ("+scope.where+") AND "+model,
                    params,access,accepted,denied,seen,stop);
            if(!multiBatch)single=batch;
        }
        return new EvalResult(present,accepted,denied,single,targets);
    }

    /** Two-phase fallback when scope bind args leave too little budget for inline feature parameters. */
    private EvalResult evaluateSegmented(AppDatabase library,SmartRule.Sql scope,String visible,
                                         int[] present,Map<String,Long> targets,MappingReadAccess access,
                                         Consumer<String> notify,CancellationSignal stop){
        Ids accepted=new Ids(), denied=new Ids();
        if(notify!=null)notify.accept("正在匹配本地模型特征…");
        Ids scoped=new Ids();
        try(IndexWindow scan=IndexWindow.open(library,
                "SELECT m.id FROM media m NOT INDEXED WHERE ("+scope.where+") AND "+visible,
                scope.args.toArray(new String[0]),stop)){
            while(scan.rows.moveToNext()){stop.throwIfCanceled();scoped.add(scan.rows.getLong(0));}
        }
        long[] scopeIds=scoped.sorted();
        if(scopeIds.length==0)return new EvalResult(present,accepted,denied,null,targets);
        Ids matched=new Ids();
        for(int start=0;start<present.length;start+=FEATURE_BATCH){
            stop.throwIfCanceled();
            int end=Math.min(present.length,start+FEATURE_BATCH);
            BatchQuery batch=matchingPosts(present,start,end,true,targets);
            try(IndexWindow scan=IndexWindow.open(library,batch.sql.replace("%s","p.media_id"),
                    batch.keys.toArray(new String[0]),stop)){
                while(scan.rows.moveToNext()){
                    stop.throwIfCanceled();
                    long id=scan.rows.getLong(0);
                    if(Arrays.binarySearch(scopeIds,id)>=0)matched.add(id);
                }
            }
        }
        long[] unique=matched.sorted();
        for(int start=0;start<unique.length;start+=FEATURE_BATCH){
            stop.throwIfCanceled();
            int end=Math.min(unique.length,start+FEATURE_BATCH);
            StringJoiner in=new StringJoiner(",");
            for(int i=start;i<end;i++)in.add(Long.toString(unique[i]));
            readAccess(library,"SELECT m.id,m.uri FROM media m NOT INDEXED WHERE m.id IN ("+in+")",
                    List.of(),access,accepted,denied,null,stop);
        }
        return new EvalResult(present,accepted,denied,null,targets);
    }

    /** Primary-key existence probe on feature_posting(feature_id, media_id) WITHOUT ROWID. */
    int[] probePresent(SQLiteDatabase db,int[] candidates,CancellationSignal stop){
        if(candidates.length==0)return EMPTY_INT;
        if(candidates.length>LOOSE_SCAN_THRESHOLD)return probeByLooseScan(db,candidates,stop);
        int[] present=new int[Math.min(candidates.length,64)];
        int n=0;
        for(int start=0;start<candidates.length;start+=FEATURE_BATCH){
            stop.throwIfCanceled();
            int end=Math.min(candidates.length,start+FEATURE_BATCH);
            StringJoiner values=new StringJoiner(",");
            for(int i=start;i<end;i++)values.add("("+candidates[i]+")");
            String query="WITH c(fid) AS (VALUES "+values+")"
                    +" SELECT c.fid FROM c WHERE EXISTS(SELECT 1 FROM feature_posting p WHERE p.feature_id=c.fid)";
            try(Cursor c=db.rawQuery(query,null,stop)){
                while(c.moveToNext()){
                    if((n&63)==0)stop.throwIfCanceled();
                    if(n==present.length)present=Arrays.copyOf(present,present.length*2);
                    present[n++]=c.getInt(0);
                }
            }
        }
        if(n>1)Arrays.sort(present,0,n);
        return Arrays.copyOf(present,n);
    }

    /** Bounded loose index scan when dictionary candidates exceed LOOSE_SCAN_THRESHOLD (e.g. "a"). */
    private int[] probeByLooseScan(SQLiteDatabase db,int[] candidates,CancellationSignal stop){
        BitSet wanted=new BitSet(lexicon.words.length);
        for(int id:candidates)if(id>=0&&id<lexicon.words.length)wanted.set(id);
        int[] present=new int[64];
        int n=0;
        int last=-1;
        while(true){
            stop.throwIfCanceled();
            int fetched=0;
            String stepSql="WITH RECURSIVE present(fid,step) AS ("
                    +"SELECT min(feature_id),1 FROM feature_posting WHERE feature_id>"+last+" "
                    +"UNION ALL "
                    +"SELECT (SELECT min(p.feature_id) FROM feature_posting p WHERE p.feature_id>present.fid),step+1 "
                    +"FROM present WHERE present.fid IS NOT NULL AND step<"+FEATURE_BATCH
                    +") SELECT fid FROM present WHERE fid IS NOT NULL";
            try(Cursor c=db.rawQuery(stepSql,null,stop)){
                while(c.moveToNext()){
                    int fid=c.getInt(0);
                    last=fid;
                    fetched++;
                    if(fid>=0&&fid<lexicon.words.length&&wanted.get(fid)){
                        if(n==present.length)present=Arrays.copyOf(present,present.length*2);
                        present[n++]=fid;
                    }
                }
            }
            if(fetched<FEATURE_BATCH)break;
        }
        return Arrays.copyOf(present,n);
    }

    private static boolean hasExclusions(SQLiteDatabase db,CancellationSignal stop){
        return any(db,"SELECT 1 WHERE EXISTS(SELECT 1 FROM assist_ignore_features)"
                +" OR EXISTS(SELECT 1 FROM assist_rejected) OR EXISTS(SELECT 1 FROM assist_ignore_tags)"
                +" OR EXISTS(SELECT 1 FROM autotag_excluded)",List.of(),stop);
    }

    private BatchQuery matchingPosts(int[] ids,int start,int end,boolean hasExclusions,Map<String,Long> targets){
        if(!hasExclusions){
            StringJoiner values=new StringJoiner(",");
            for(int i=start;i<end;i++)values.add(Integer.toString(ids[i]));
            return new BatchQuery("SELECT %s FROM feature_posting p WHERE p.feature_id IN ("+values+")",List.of());
        }
        int count=end-start;
        List<String> batchKeys=new ArrayList<>(count);
        for(int i=start;i<end;i++)batchKeys.add(lexicon.words[ids[i]].key());
        StringJoiner values=new StringJoiner(",");
        for(int i=0;i<count;i++)values.add("("+ids[start+i]+",?,"+targets.get(batchKeys.get(i))+")");
        String query="WITH wanted(fid,word,target) AS (VALUES "+values+") SELECT %s FROM wanted f"
                +" CROSS JOIN feature_posting p ON p.feature_id=f.fid"
                +" WHERE NOT EXISTS(SELECT 1 FROM assist_ignore_features i WHERE i.feature=f.word)"
                +" AND NOT EXISTS(SELECT 1 FROM assist_rejected r WHERE r.feature=f.word AND r.media_id=p.media_id)"
                +" AND (f.target IS NULL OR (NOT EXISTS(SELECT 1 FROM assist_ignore_tags t WHERE t.tag_id=f.target)"
                +" AND NOT EXISTS(SELECT 1 FROM autotag_excluded e WHERE e.tag_id=f.target AND e.media_id=p.media_id)))";
        return new BatchQuery(query,batchKeys);
    }

    private static long[] unionSorted(long[] a,long[] b){
        if(a.length==0)return b;
        if(b.length==0)return a;
        long[] out=new long[a.length+b.length];
        int i=0,j=0,k=0;
        while(i<a.length&&j<b.length){
            long v;
            if(a[i]<b[j])v=a[i++];
            else if(b[j]<a[i])v=b[j++];
            else{v=a[i++];j++;}
            if(k==0||out[k-1]!=v)out[k++]=v;
        }
        while(i<a.length){long v=a[i++];if(k==0||out[k-1]!=v)out[k++]=v;}
        while(j<b.length){long v=b[j++];if(k==0||out[k-1]!=v)out[k++]=v;}
        return k==out.length?out:Arrays.copyOf(out,k);
    }

    private static void guard(List<String> args){
        if(args.size()>ARG_LIMIT)throw new IllegalArgumentException("条件过多，请缩小匹配范围");
    }
    private static boolean any(SQLiteDatabase db,String query,List<String> args,CancellationSignal stop){
        try(Cursor c=db.rawQuery(query,args.toArray(new String[0]),stop)){return c.moveToFirst();}
    }

    void check(){
        if(!access.current())throw new IllegalStateException("图片访问权限已变化，请轻点重查");
        if(ocr!=null)OcrLookup.check(store.library,ocr);
        if(revision!=null&&(!revision.equals(AssistRecommendationCache.reviewRevision(store))
                ||!FeatureIndex.ready(store.db(),generation)))throw new FeatureIndex.Updating();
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
        if(ocr!=null){
            if(incomplete()||OcrLookup.revokedIds(store.library,ocr,stop).length!=0)throw SearchEvidence.changed();
            if(modelIds.length>0){
                var guarded=modelSelection();
                for(int i=0;i<modelIds.length;i+=256){
                    stop.throwIfCanceled();
                    List<String> part=new ArrayList<>();
                    for(int j=i;j<Math.min(i+256,modelIds.length);j++)part.add(Long.toString(modelIds[j]));
                    Ids accepted=new Ids();
                    readAccess(store.library,"SELECT m.id,m.uri FROM media m WHERE "+MappingHits.visible()
                            +" AND m.id IN ("+BulkMetadataEdit.marks(part.size())+")",part,access,accepted,new Ids(),null,stop);
                    for(int j=0;j<accepted.n;j++)guarded.remove(accepted.ids[j]);
                }
                if(!guarded.isEmpty())throw SearchEvidence.changed();
            }
            check();
            return this;
        }
        FeatureSearch latest=prepare(store.library,spec,stop,null);
        if(degraded!=latest.degraded||!Arrays.equals(allIds,latest.allIds)||!Arrays.equals(modelIds,latest.modelIds))
            throw SearchEvidence.changed();
        check();
        return latest;
    }

    // Only model-exclusive hits need extra read guards for a union or a distribution row.
    Set<Long> exclusive(CancellationSignal stop){
        var protectedIds=modelSelection();
        // The ordinary IDs were already checked against the same scope during preparation.
        if(ordinaryIds.length>0)protectedIds.removeIf(id->{
            stop.throwIfCanceled();
            return Arrays.binarySearch(ordinaryIds,id)>=0;
        });
        check();
        return protectedIds;
    }

    void requireSame(List<Long> ids){
        check();
        if(ids.size()!=allIds.length||!Arrays.equals(allIds,ids.stream().mapToLong(Long::longValue).sorted().toArray()))
            throw new IllegalStateException("匹配范围已变化，请重新核对");
    }

    /** Point lookup via feature_reverse(media_id) — never scans batches or unrelated images. */
    String explain(long id,CancellationSignal stop){
        check();
        if(Arrays.binarySearch(modelIds,id)<0||activeFeatures.length==0)return "";
        SQLiteDatabase db=store.db();
        String idText=Long.toString(id);
        try(Cursor media=db.rawQuery("SELECT m.uri FROM media m WHERE m.id=? AND "+MappingHits.visible(),
                new String[]{idText},stop)){
            if(!media.moveToFirst()||!access.readable(Collections.singletonMap(id,media.getString(0)),stop).contains(id))
                throw new IllegalStateException("图片已不可读，请刷新搜索");
        }
        int[] matched=new int[16];
        int n=0;
        try(Cursor c=db.rawQuery("SELECT p.feature_id FROM feature_posting p WHERE p.media_id=? ORDER BY p.feature_id",
                new String[]{idText},stop)){
            while(c.moveToNext()){
                int fid=c.getInt(0);
                if(fid>=0&&fid<lexicon.words.length&&activeBits.get(fid)){
                    if(n==matched.length)matched=Arrays.copyOf(matched,matched.length*2);
                    matched[n++]=fid;
                }
            }
        }
        if(n==0){check();return "";}
        StringJoiner result=new StringJoiner("\n");
        if(!filtered){
            for(int i=0;i<n;i++)result.add(lexicon.describe(matched[i]));
        }else{
            for(int start=0;start<n;start+=FEATURE_BATCH){
                stop.throwIfCanceled();
                int end=Math.min(n,start+FEATURE_BATCH);
                int count=end-start;
                List<String> itemKeys=new ArrayList<>(count);
                for(int i=start;i<end;i++)itemKeys.add(lexicon.words[matched[i]].key());
                StringJoiner values=new StringJoiner(",");
                for(int i=0;i<count;i++)values.add("("+matched[start+i]+",?,"+activeTargets.get(itemKeys.get(i))+")");
                List<String> args=new ArrayList<>(count+2);
                args.addAll(itemKeys);
                args.add(idText);
                args.add(idText);
                String query="WITH wanted(fid,word,target) AS (VALUES "+values+") SELECT f.fid FROM wanted f"
                        +" WHERE NOT EXISTS(SELECT 1 FROM assist_ignore_features i WHERE i.feature=f.word)"
                        +" AND NOT EXISTS(SELECT 1 FROM assist_rejected r WHERE r.feature=f.word AND r.media_id=?)"
                        +" AND (f.target IS NULL OR (NOT EXISTS(SELECT 1 FROM assist_ignore_tags t WHERE t.tag_id=f.target)"
                        +" AND NOT EXISTS(SELECT 1 FROM autotag_excluded e WHERE e.tag_id=f.target AND e.media_id=?)))"
                        +" ORDER BY f.fid";
                try(Cursor c=db.rawQuery(query,args.toArray(new String[0]),stop)){
                    while(c.moveToNext())result.add(lexicon.describe(c.getInt(0)));
                }
            }
        }
        check();
        return result.length()==0?"":"模型特征\n"+result;
    }

    int modelCount(){return modelIds.length;}
    int ocrCount(){return ocr==null?0:ocr.ids.length;}
    boolean ocrMissing(){return ocr!=null&&ocr.missing;}
    String ocrNotice(){return ocr==null?"":ocr.notice;}
    long[] ocrIds(){return ocr==null?EMPTY_LONG:ocr.ids.clone();}
    boolean incomplete(){return degraded||ocr!=null&&ocr.failed;}
    boolean hasIndependentHit(long id){return hasModel(id)||Arrays.binarySearch(ordinaryIds,id)>=0;}
    int activeFeatureCount(){return activeFeatures.length;}
    boolean isDegraded(){return degraded;}
    boolean hasModel(long id){return Arrays.binarySearch(modelIds,id)>=0;}
    boolean hasMember(long id){return Arrays.binarySearch(allIds,id)>=0;}
    long[] members(){return allIds.clone();}

    void eachPost(CancellationSignal stop,BiConsumer<Long,Integer> accept){
        if(modelIds.length==0||activeFeatures.length==0)return;
        check();
        SQLiteDatabase db=store.db();
        if(modelIds.length<=256&&activeFeatures.length>64
                ||modelIds.length<=1024&&activeFeatures.length>modelIds.length*4){
            eachPostByMedia(db,stop,accept);
        }else{
            eachPostByFeature(db,stop,accept);
        }
        check();
    }

    void eachPostForFeature(int featureId,CancellationSignal stop,LongConsumer accept){
        if(modelIds.length==0||featureId<0||lexicon==null||featureId>=lexicon.words.length||!activeBits.get(featureId))return;
        check();
        BatchQuery batch=matchingPosts(new int[]{featureId},0,1,filtered,activeTargets);
        try(IndexWindow window=IndexWindow.open(store.library,batch.sql.replace("%s","p.media_id"),
                batch.keys.toArray(new String[0]),stop)){
            while(window.rows.moveToNext()){
                stop.throwIfCanceled();
                long id=window.rows.getLong(0);
                if(hasModel(id))accept.accept(id);
            }
        }
        check();
    }

    private void eachPostByFeature(SQLiteDatabase db,CancellationSignal stop,BiConsumer<Long,Integer> accept){
        for(int start=0;start<activeFeatures.length;start+=FEATURE_BATCH){
            stop.throwIfCanceled();
            int end=Math.min(activeFeatures.length,start+FEATURE_BATCH);
            BatchQuery batch=matchingPosts(activeFeatures,start,end,filtered,activeTargets);
            try(IndexWindow window=IndexWindow.open(store.library,batch.sql.replace("%s","p.media_id,p.feature_id"),
                    batch.keys.toArray(new String[0]),stop)){
                while(window.rows.moveToNext()){
                    stop.throwIfCanceled();
                    long id=window.rows.getLong(0);
                    if(hasModel(id))accept.accept(id,window.rows.getInt(1));
                }
            }
        }
    }

    private void eachPostByMedia(SQLiteDatabase db,CancellationSignal stop,BiConsumer<Long,Integer> accept){
        long[] pairMedia=filtered?new long[64]:null;
        int[] pairFeature=filtered?new int[64]:null;
        int pairCount=0;
        BitSet seenFeatures=filtered?new BitSet(lexicon.words.length):null;
        for(int start=0;start<modelIds.length;start+=FEATURE_BATCH){
            stop.throwIfCanceled();
            int end=Math.min(modelIds.length,start+FEATURE_BATCH);
            StringJoiner ids=new StringJoiner(",");
            for(int i=start;i<end;i++)ids.add(Long.toString(modelIds[i]));
            try(Cursor c=db.rawQuery("SELECT p.media_id,p.feature_id FROM feature_posting p WHERE p.media_id IN ("+ids+")",null,stop)){
                while(c.moveToNext()){
                    stop.throwIfCanceled();
                    int fid=c.getInt(1);
                    if(fid<0||fid>=lexicon.words.length||!activeBits.get(fid))continue;
                    long mid=c.getLong(0);
                    if(!filtered){
                        accept.accept(mid,fid);
                    }else{
                        if(pairCount==pairMedia.length){
                            pairMedia=Arrays.copyOf(pairMedia,pairMedia.length*2);
                            pairFeature=Arrays.copyOf(pairFeature,pairFeature.length*2);
                        }
                        pairMedia[pairCount]=mid;
                        pairFeature[pairCount]=fid;
                        pairCount++;
                        seenFeatures.set(fid);
                    }
                }
            }
        }
        if(!filtered||pairCount==0)return;
        List<String> seenKeys=new ArrayList<>();
        for(int fid=seenFeatures.nextSetBit(0);fid>=0;fid=seenFeatures.nextSetBit(fid+1))
            seenKeys.add(lexicon.words[fid].key());
        Set<String> ignoredFeatures=new HashSet<>();
        for(int start=0;start<seenKeys.size();start+=FEATURE_BATCH){
            stop.throwIfCanceled();
            int end=Math.min(seenKeys.size(),start+FEATURE_BATCH);
            String[] slice=seenKeys.subList(start,end).toArray(new String[0]);
            try(Cursor c=db.rawQuery("SELECT feature FROM assist_ignore_features WHERE feature IN("
                    +BulkMetadataEdit.marks(slice.length)+")",slice,stop)){
                while(c.moveToNext())ignoredFeatures.add(c.getString(0));
            }
        }
        Set<Long> ignoredTags=new HashSet<>();
        Set<Long> seenTargets=new HashSet<>();
        for(String key:seenKeys){
            Long tid=activeTargets.get(key);
            if(tid!=null)seenTargets.add(tid);
        }
        List<Long> targetIds=new ArrayList<>(seenTargets);
        for(int start=0;start<targetIds.size();start+=FEATURE_BATCH){
            stop.throwIfCanceled();
            int end=Math.min(targetIds.size(),start+FEATURE_BATCH);
            StringJoiner in=new StringJoiner(",");
            for(int i=start;i<end;i++)in.add(Long.toString(targetIds.get(i)));
            try(Cursor c=db.rawQuery("SELECT tag_id FROM assist_ignore_tags WHERE tag_id IN("+in+")",null,stop)){
                while(c.moveToNext())ignoredTags.add(c.getLong(0));
            }
        }
        Map<Long,Set<String>> rejected=new HashMap<>();
        Map<Long,Set<Long>> excluded=new HashMap<>();
        for(int start=0;start<modelIds.length;start+=FEATURE_BATCH){
            stop.throwIfCanceled();
            int end=Math.min(modelIds.length,start+FEATURE_BATCH);
            StringJoiner in=new StringJoiner(",");
            for(int i=start;i<end;i++)in.add(Long.toString(modelIds[i]));
            String idList=in.toString();
            try(Cursor c=db.rawQuery("SELECT media_id,feature FROM assist_rejected WHERE media_id IN("+idList+")",null,stop)){
                while(c.moveToNext())rejected.computeIfAbsent(c.getLong(0),k->new HashSet<>()).add(c.getString(1));
            }
            if(!seenTargets.isEmpty()){
                try(Cursor c=db.rawQuery("SELECT media_id,tag_id FROM autotag_excluded WHERE media_id IN("+idList+")",null,stop)){
                    while(c.moveToNext())excluded.computeIfAbsent(c.getLong(0),k->new HashSet<>()).add(c.getLong(1));
                }
            }
        }
        for(int i=0;i<pairCount;i++){
            if((i&255)==0)stop.throwIfCanceled();
            long mid=pairMedia[i];
            int fid=pairFeature[i];
            String key=lexicon.words[fid].key();
            if(ignoredFeatures.contains(key))continue;
            Set<String> rej=rejected.get(mid);
            if(rej!=null&&rej.contains(key))continue;
            Long target=activeTargets.get(key);
            if(target!=null){
                if(ignoredTags.contains(target))continue;
                Set<Long> exc=excluded.get(mid);
                if(exc!=null&&exc.contains(target))continue;
            }
            accept.accept(mid,fid);
        }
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
        if(token.startsWith("mixed:ocr:"))OcrMatches.prune(library,token,stop);
        SQLiteDatabase db=library.getWritableDatabase();
        var access=new MappingReadAccess(library.appContext());
        var denied=new Ids();
        String source=token.startsWith("mixed:")?token+"#model":token;
        String query="SELECT m.id,CASE WHEN "+MappingHits.visible()+" THEN m.uri END FROM global_search_media g"
                +" CROSS JOIN media m ON m.id=g.media_id WHERE g.token=?";
        long epoch=library.fileEpoch();
        readAccess(library,query,List.of(source),access,null,denied,null,stop);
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
                           Ids accepted,Ids denied,Set<Long> seen,CancellationSignal stop){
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
                    if(seen!=null&&!seen.add(id))continue;
                    String uri=c.getString(1);
                    if(access.fullyGranted(uri)){
                        if(accepted!=null)accepted.add(id);
                    }else page.put(id,uri);
                }
                if(size==0)break;
                if(!page.isEmpty()){
                    var allowed=access.readable(page,stop);
                    for(long id:page.keySet()){
                        if(!allowed.contains(id))denied.add(id);
                        else if(accepted!=null)accepted.add(id);
                    }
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
            int used=0;
            for(int i=0;i<data.length;i++)if(used==0||data[i]!=data[used-1])data[used++]=data[i];
            return used==data.length?data:Arrays.copyOf(data,used);
        }
        String rows(List<String> args){
            return rows(ids,n,args,IDS_MAX_ARGS);
        }
        static String rows(long[] data,int n,List<String> args,int maxArgs){
            if(n<=0)return "SELECT -1 WHERE 0";
            if(n<=128){
                StringJoiner items=new StringJoiner(",");
                for(int i=0;i<n;i++)items.add(Long.toString(data[i]));
                return items.toString();
            }
            int budget=Math.min(IDS_MAX_ARGS,Math.max(1,maxArgs));
            int perBlock=256;
            if((n+perBlock-1)/perBlock>budget){
                perBlock=(n+budget-1)/budget;
            }
            StringJoiner chunks=new StringJoiner(",");
            for(int at=0;at<n;at+=perBlock){
                int limit=Math.min(n,at+perBlock);
                StringBuilder block=new StringBuilder((limit-at)*19);
                for(int i=at;i<limit;i++){
                    String value=Long.toString(data[i]);
                    block.append("0000000000000000000",0,19-value.length()).append(value);
                }
                args.add(block.toString());
                chunks.add("(?)");
            }
            int maxPos=perBlock*19;
            return "WITH RECURSIVE blocks(s) AS (VALUES "+chunks+"),"
                    +" pos(k) AS (VALUES(1) UNION ALL SELECT k+19 FROM pos WHERE k+19<="+maxPos+")"
                    +" SELECT CAST(substr(s,k,19) AS INTEGER) FROM blocks CROSS JOIN pos WHERE k<=length(s)";
        }
    }
}
