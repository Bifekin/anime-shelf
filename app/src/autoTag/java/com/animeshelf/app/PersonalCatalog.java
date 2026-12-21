package com.animeshelf.app;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** One visit's searchable label index. Media and model scores are never stored in a list row. */
final class PersonalCatalog {
    private static final int PAGE=256;
    static final String[] LEVELS={"均衡","严格","宽松"};

    record Label(long id,String name,String terms,boolean restricted,boolean ignored,List<String> links) {}
    record Counts(int cached,int excluded,int references) {
        String reason(){
            if(cached==0)return "待补示例 · 暂无有效识别";
            if(cached==1)return "仅 1 张示例 · 还需 1 张";
            return references<0?"":references<2?"示例过于相似或特征不足":"";
        }
    }
    record Detail(int confirmed,List<Long> valid,List<Long> excluded,AssistRank.References refs) {}
    record Search(List<Label> labels,int enabled,int ready,int paused) {}

    final AssistStore store;
    final MappingReadAccess access;
    final List<AssistRank.Feature> features;
    final Map<Long,Label> labels;
    final Map<Long,PersonalSettings.Config> config;
    final AssistRecommendationCache.ReviewRevision snapshot;

    /** Settings change the recommendation revision but never the confirmed image counts. */
    PersonalCatalog(PersonalCatalog original){
        store=original.store;
        access=original.access;
        features=original.features;
        labels=original.labels;
        snapshot=AssistRecommendationCache.reviewRevision(store);
        config=PersonalSettings.load(store);
    }

    PersonalCatalog(AssistStore store)throws IOException{
        this.store=store;
        labels=new LinkedHashMap<>();
        access=new MappingReadAccess(store.library.appContext());
        snapshot=AssistRecommendationCache.reviewRevision(store);
        var tags=TagDraft.load(store.library,List.of());
        config=PersonalSettings.load(store);
        features=AssistRank.load(store.library.appContext(),store.engine);
        var links=AssistRank.matched(store,tags,features);
        Set<Long> restricted=PersonalSettings.restricted(store,tags,features,links),ignored=new HashSet<>();
        for(var rule:store.ignores())if(rule.tag()>0)ignored.add(rule.tag());
        String[] translations=null;
        try{translations=HarukaTranslations.load(store.library.appContext());}
        catch(IOException|NumberFormatException optional){}
        var mapped=new HashMap<Long,List<String>>();
        var terms=new HashMap<Long,StringBuilder>();
        for(var feature:features){
            Long id=links.get(feature.key());
            if(id==null||!AssistRank.linkable(feature))continue;
            mapped.computeIfAbsent(id,k->new ArrayList<>()).add(feature.label);
            var text=terms.computeIfAbsent(id,k->new StringBuilder());
            text.append('\n').append(feature.label);
            if(translations!=null&&translations[feature.id]!=null)text.append('\n').append(translations[feature.id]);
        }
        for(var tag:tags.tags.values()){
            String text=tags.searchable.get(tag.id);
            if(terms.containsKey(tag.id))text+=terms.get(tag.id).toString().toLowerCase(Locale.ROOT);
            labels.put(tag.id,new Label(tag.id,tag.name,text.replace('_',' '),restricted.contains(tag.id),
                    ignored.contains(tag.id),mapped.getOrDefault(tag.id,List.of())));
        }
    }

    boolean current(){return snapshot.sameVisibility(store)&&access.current();}
    void verify(){
        if(!current()||!snapshot.equals(AssistRecommendationCache.reviewRevision(store)))
            throw new IllegalStateException("图库已变化，请重新查看");
    }
    static void check(BooleanSupplier stopped){
        if(stopped.getAsBoolean()||Thread.currentThread().isInterrupted())throw new CancellationException();
    }
    private static String visible(){return AutoTagStore.visible()+" AND m.hidden=0";}

    boolean enabled(long id){return config.containsKey(id)&&config.get(id).enabled();}
    int level(long id){return config.containsKey(id)?config.get(id).level():0;}
    String state(Label label,Counts stats){
        if(label.restricted())return "角色、画师或分级 · 专用推荐";
        if(label.ignored())return "已全局忽略 · 暂停推荐";
        if(stats==null)return "正在统计…";
        String reason=stats.reason();
        String numbers="已识别 "+stats.cached()+" 张 · 排除 "+stats.excluded()+" 张";
        return !reason.isEmpty()?reason:numbers+(enabled(label.id())?" · "+LEVELS[level(label.id())]:"");
    }

    Search search(String query,int tab,String sort,boolean ascending,Map<Long,Counts> stats){
        String key=query.trim().toLowerCase(Locale.ROOT).replace('_',' ');
        int count=0,ready=0,paused=0;
        List<Label> result=new ArrayList<>();
        for(Label label:labels.values()){
            long id=label.id();
            boolean on=enabled(id),limited=label.restricted()||label.ignored();
            Counts n=stats.get(id);
            if(on){
                count++;
                if(limited)paused++;
                else if(n!=null&&n.references()>=2)ready++;
            }
            if(tab==0&&!on||tab==1&&(on||limited)||!label.terms().contains(key))continue;
            result.add(label);
        }
        // Label order is already name/id order. Stable sorting keeps ties predictable.
        if(!sort.equals("name")){
            Comparator<Label> byCount=Comparator.comparingInt(l->{
                Counts n=stats.get(l.id());
                return n==null?-1:sort.equals("excluded")?n.excluded():n.cached();
            });
            result.sort(ascending?byCount:byCount.reversed());
        }else if(!ascending)Collections.reverse(result);
        if(tab==1)result.sort(Comparator.comparingInt(l->{
            Counts n=stats.get(l.id());return n!=null&&n.cached()>=2&&n.references()!=0&&n.references()!=1?0:1;
        }));
        return new Search(result,count,ready,paused);
    }

    /** One metadata row per visible image. Check storage grants once per page, not once per tag. */
    Map<Long,Counts> counts(BooleanSupplier stopped)throws IOException{
        Map<Long,int[]> sums=new HashMap<>();
        long after=0;
        String sql="SELECT m.id,m.uri,w.media_id,"
                +"(SELECT group_concat(t.tag_id) FROM media_tags t WHERE t.media_id=m.id AND t.confirmed=1),"
                +"(SELECT group_concat(e.tag_id) FROM autotag_excluded e WHERE e.media_id=m.id)"
                +" FROM media m"+store.join()+" WHERE m.id>? AND "+visible()
                +" AND (EXISTS(SELECT 1 FROM media_tags t WHERE t.media_id=m.id AND t.confirmed=1)"
                +" OR EXISTS(SELECT 1 FROM autotag_excluded e WHERE e.media_id=m.id)) ORDER BY m.id LIMIT "+PAGE;
        for(;;){
            check(stopped);
            try(var c=store.db().rawQuery(sql,new String[]{""+after})){
                Map<Long,String> uris=new HashMap<>();
                while(c.moveToNext()){after=c.getLong(0);uris.put(after,c.getString(1));}
                Set<Long> allowed=access.readable(uris);
                c.moveToPosition(-1);
                while(c.moveToNext())if(allowed.contains(c.getLong(0))){
                    if(!c.isNull(2))tally(c.getString(3),sums,0);
                    tally(c.getString(4),sums,1);
                }
                if(uris.size()<PAGE)break;
            }
        }
        check(stopped);
        Map<Long,Counts> result=new HashMap<>();
        int[] zero={0,0};
        for(long id:labels.keySet()){
            var n=sums.getOrDefault(id,zero);
            result.put(id,new Counts(n[0],n[1],-1));
        }
        return references(result,labels.keySet(),stopped);
    }

    Map<Long,Counts> references(Map<Long,Counts> previous,Collection<Long> ids,BooleanSupplier stopped)throws IOException{
        var on=new ArrayList<Long>();
        for(long id:ids){
            Label l=labels.get(id);
            if(l!=null&&enabled(id)&&!l.restricted&&!l.ignored)on.add(id);
        }
        Map<Long,Counts> result=new HashMap<>(previous);
        for(var entry:AssistRank.references(store,on,stopped).entrySet()){
            var n=previous.get(entry.getKey());
            if(n!=null)result.put(entry.getKey(),new Counts(n.cached(),n.excluded(),
                    Math.min(n.cached(),entry.getValue().positive().size())));
        }
        verify();
        return result;
    }

    private static void tally(String text,Map<Long,int[]> sums,int field){
        if(text==null)return;
        long id=0;
        for(int i=0;i<=text.length();i++){
            char c=i==text.length()?',':text.charAt(i);
            if(c==','){sums.computeIfAbsent(id,k->new int[2])[field]++;id=0;}
            else id=id*10+c-'0';
        }
    }

    Detail detail(long tag,BooleanSupplier stopped)throws IOException{
        var refs=AssistRank.references(store,tag,stopped);
        List<Long> valid=new ArrayList<>(),excluded=new ArrayList<>();
        var words=features.toArray(new AssistRank.Feature[0]);
        int confirmed=0;
        for(boolean negative:new boolean[]{false,true}){
            String sql="SELECT m.id,m.uri"+(negative?"":",w.media_id,CASE WHEN length(c.payload)<="
                    +(15+words.length*4)+" THEN c.payload END,CASE WHEN c.media_id IS NULL AND length(w.scores)<="
                    +(words.length+1)+" THEN w.scores END")
                    +" FROM "+(negative?"autotag_excluded":"media_tags")+" r CROSS JOIN media m ON m.id=r.media_id"
                    +(negative?"":store.join()+store.candidateJoin())+" WHERE r.tag_id=? AND r.media_id>? AND "
                    +(negative?"":"r.confirmed=1 AND ")+visible()+" ORDER BY r.media_id LIMIT "+PAGE;
            long after=0;
            for(;;){
                check(stopped);
                try(var c=store.db().rawQuery(sql,new String[]{""+tag,""+after})){
                    Map<Long,String> uris=new HashMap<>();
                    while(c.moveToNext()){after=c.getLong(0);uris.put(after,c.getString(1));}
                    var allowed=access.readable(uris);
                    c.moveToPosition(-1);
                    while(c.moveToNext()){
                        check(stopped);
                        long id=c.getLong(0);
                        if(!allowed.contains(id))continue;
                        if(negative){excluded.add(id);continue;}
                        confirmed++;
                        if(!c.isNull(2)&&AssistRank.nonEmpty(store,features,words,c.getBlob(3),c.getBlob(4),id))valid.add(id);
                    }
                    if(uris.size()<PAGE)break;
                }
            }
        }
        verify();
        var positives=new ArrayList<>(refs.positive());
        var negatives=new ArrayList<>(refs.negative());
        positives.retainAll(valid);negatives.retainAll(excluded);
        return new Detail(confirmed,valid,excluded,new AssistRank.References(positives,negatives,refs.limited()));
    }

    List<Models.MediaItem> page(List<Long> ids,BooleanSupplier stopped){
        check(stopped);
        verify();
        List<Models.MediaItem> images=new ArrayList<>();
        for(int start=0;start<ids.size();start+=PAGE){
            check(stopped);
            var part=ids.subList(start,Math.min(ids.size(),start+PAGE));
            Map<Long,Models.MediaItem> byId=new HashMap<>();
            Map<Long,String> uris=new HashMap<>();
            for(var image:store.index.reviewMedia(part))if(!image.hidden){
                byId.put(image.id,image);uris.put(image.id,image.uri);
            }
            var allowed=access.readable(uris);
            for(long id:part)if(allowed.contains(id))images.add(byId.get(id));
        }
        verify();
        return images;
    }

    List<Long> hits(long tag,String token,BooleanSupplier stopped)throws IOException{
        if(token==null)throw new IOException("无有效推荐选区");
        var context=store.library.appContext();
        long[] ids=SelectionStore.readArray(context,token);
        if(ids.length==0)throw new IOException("选区已失效");
        // Ranking needs only validated IDs. Avoid keeping a second gallery's paths, titles
        // and metadata alive behind the already-open recommendation page.
        Arrays.sort(ids);
        var media=new ArrayList<Models.MediaItem>();
        for(int start=0;start<ids.length;start+=PAGE){
            check(stopped);
            String[] args=new String[Math.min(ids.length-start,PAGE)];
            for(int i=0;i<args.length;i++)args[i]=Long.toString(ids[start+i]);
            var uris=new HashMap<Long,String>();
            try(var c=store.db().rawQuery("SELECT m.id,m.uri FROM media m WHERE "+visible()
                    +" AND m.id IN("+BulkMetadataEdit.marks(args.length)+")",args)){
                while(c.moveToNext())uris.put(c.getLong(0),c.getString(1));
            }
            var allowed=access.readable(uris);
            for(int i=start;i<start+args.length;i++){
                if(i>0&&ids[i-1]==ids[i]||!allowed.contains(ids[i]))continue;
                Models.MediaItem image=new Models.MediaItem();image.id=ids[i];media.add(image);
            }
        }
        verify();
        var scope=AssistRecommendationCache.sessionSnapshot(store,media);
        var data=AssistRecommendationCache.load(context,store,features,media,scope,stopped);
        check(stopped);
        verify();
        long[] current=SelectionStore.readArray(context,token);
        Arrays.sort(current);
        if(data.key()==null||!Arrays.equals(ids,current))throw new IOException("选区已变化");
        var matches=new ArrayList<Long>();
        for(var row:data.result().known)if(row.tag==tag){
            var personal=row.filtered(2);
            if(personal!=null)for(int i=0;i<personal.scores.size();i++)matches.add(personal.scores.idAt(i));
        }
        return matches;
    }
}
