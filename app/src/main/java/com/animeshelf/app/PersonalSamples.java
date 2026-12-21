package com.animeshelf.app;

import android.database.Cursor;
import com.animeshelf.app.AssistRank.Feature;
import com.animeshelf.app.AssistRank.Profile;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Scoped to one recommendation pass. No images, permanent exemplars or unreviewed labels are added. */
final class PersonalSamples {
    private static final int TAG_PAGE=24,FIRST=24,EXPANDED=96,MAX=12;
    final List<Profile> positive=new ArrayList<>(),negative=new ArrayList<>();
    private final List<Long> positiveIds=new ArrayList<>(),negativeIds=new ArrayList<>();
    private boolean limited;
    boolean denied;

    AssistRank.References references(){
        return new AssistRank.References(List.copyOf(positiveIds),List.copyOf(negativeIds),limited);
    }

    float fit(Profile query){return match(query,Float.NEGATIVE_INFINITY,null,0);}

    // A negative can only decrease a score, so threshold-only callers can stop at the first miss.
    // Ranking corrections for legacy mapped tags always request the complete signed value.
    float match(Profile query,float threshold,float[] products,int start){
        float best=0,second=0,against=0;
        for(int i=0;i<positive.size();i++){
            Profile p=positive.get(i);
            float v=products==null?query.similarity(p):products[start+i]/(query.norm*p.norm);
            if(v>best){second=best;best=v;}else if(v>second)second=v;
        }
        float score=.8f*best+.2f*second;
        if(score<threshold)return -1;
        for(int i=0;i<negative.size();i++){
            against=Math.max(against,query.similarity(negative.get(i)));
            if(score-.45f*against<threshold)return -1;
        }
        return score-.45f*against;
    }

    /** Exact sparse dot products in the same feature order as Profile.similarity().
     * Each worker reuses a single accumulator for all tags, independent of the image count. */
    static final class Products {
        private final int[] offsets,postings;
        final int size;

        static Products create(PersonalSamples[] pools,int vocabularySize){
            if(pools.length<8)return null;
            int values=0;
            for(PersonalSamples samples:pools)for(Profile p:samples.positive){
                values+=p.top.length;
                if(values>1_000_000)return null; // At most 4 MB of packed postings per session.
            }
            return new Products(pools,vocabularySize,values);
        }
        private Products(PersonalSamples[] pools,int vocabularySize,int values){
            offsets=new int[vocabularySize+1];
            postings=new int[values];
            for(PersonalSamples samples:pools)for(Profile p:samples.positive)
                for(int v:p.top)offsets[(v>>>8)+1]++;
            for(int i=1;i<offsets.length;i++)offsets[i]+=offsets[i-1];
            int[] next=offsets.clone();
            int slot=0;
            for(PersonalSamples samples:pools)for(Profile p:samples.positive){
                for(int v:p.top)postings[next[v>>>8]++]=(slot<<8)|((v&255)-60);
                slot++;
            }
            size=slot;
        }
        void fill(Profile query,float[] products){
            Arrays.fill(products,0);
            for(int v:query.top){
                int id=v>>>8,weight=(v&255)-60;
                for(int i=offsets[id];i<offsets[id+1];i++){
                    int post=postings[i];
                    products[post>>>8]+=weight*(post&255);
                }
            }
        }
    }

    private record Ref(long id,long stack) {}

    static Set<Long> readable(AssistStore store,MappingReadAccess access,Collection<Long> ids){
        if(ids.isEmpty())return Set.of();
        Map<Long,String> uris=new HashMap<>();
        try(Cursor c=store.db().rawQuery("SELECT m.id,m.uri FROM media m"+store.join()
                +" WHERE m.id IN("+BulkMetadataEdit.marks(ids.size())+") AND m.hidden=0 AND "
                +AutoTagStore.visible()+" AND w.media_id IS NOT NULL",ids.stream().map(String::valueOf).toArray(String[]::new))){
            while(c.moveToNext())uris.put(c.getLong(0),c.getString(1));
        }
        return access.readable(uris);
    }
    private boolean add(Ref ref,Profile profile,boolean reject){
        if(profile==null||profile.norm==0)return false;
        List<Profile> pool=reject?negative:positive;
        if(pool.size()>=MAX)return false;
        for(Profile prior:pool)if(profile.similarity(prior)>.97f)return false;
        pool.add(profile);
        (reject?negativeIds:positiveIds).add(ref.id);
        return true;
    }

    record Ranked(Map<Long,PersonalSamples> examples,Map<Long,PersonalSamples> legacy) {}

    static Ranked rankPools(AssistStore store,List<Feature> vocabulary,Set<Long> enabled,Set<Long> legacy,
                            BooleanSupplier stopped,AssistRank.ScoreMemo memo){
        // Always build the permission-checked pool first. Only it can seed the legacy path,
        // never the reverse. Reuse profiles even when many labels refer to the same images.
        var cache=new Profiles(memo);
        var examples=load(store,vocabulary,enabled,enabled,stopped,cache);
        return new Ranked(examples,load(store,vocabulary,legacy,Set.of(),stopped,cache));
    }

    private static final class Profiles {
        final Map<Long,Profile> values=new HashMap<>();
        final AssistRank.ScoreMemo memo;
        int bytes;
        Profiles(AssistRank.ScoreMemo memo){this.memo=memo;}
        void add(long id,Profile profile){
            values.put(id,profile);
            bytes+=96+(profile==null?0:4*profile.top.length);
        }
        void trim(){
            if(bytes>24*1024*1024){
                values.clear();
                bytes=0;
            }
        }
    }

    static Map<Long,PersonalSamples> load(AssistStore store,List<Feature> vocabulary,Collection<Long> tags,
                                          Set<Long> diverse,BooleanSupplier stopped){
        return load(store,vocabulary,tags,diverse,stopped,new Profiles(null));
    }

    private static Map<Long,PersonalSamples> load(AssistStore store,List<Feature> vocabulary,Collection<Long> tags,
                                                 Set<Long> diverse,BooleanSupplier stopped,Profiles cache){
        Map<Long,PersonalSamples> pools=new LinkedHashMap<>();
        if(tags.isEmpty())return pools;
        Reader reader=new Reader(store,vocabulary,stopped,!diverse.isEmpty(),cache);
        List<Long> ordered=new ArrayList<>(tags);
        for(int offset=0;offset<ordered.size();offset+=TAG_PAGE){
            if(stopped.getAsBoolean())return Map.of();
            List<Long> page=ordered.subList(offset,Math.min(ordered.size(),offset+TAG_PAGE));
            Map<Long,List<Ref>> first=reader.fetch(page,false,FIRST,0);
            List<Long> extend=new ArrayList<>();
            Map<Long,List<Ref>> later=new HashMap<>();
            Map<Long,Set<Long>> seen=new HashMap<>();
            for(long tag:page){
                PersonalSamples samples=new PersonalSamples();
                pools.put(tag,samples);
                List<Ref> refs=first.getOrDefault(tag,List.of());
                if(!diverse.contains(tag)){
                    for(Ref ref:refs)samples.add(ref,reader.profiles.get(ref.id),false);
                    continue;
                }
                List<Ref> deferred=new ArrayList<>();
                Set<Long> stacks=new HashSet<>();
                samples.choose(refs,stacks,deferred,reader.profiles);
                // Never interpret all loose images (stack_id=0) as a single stack.
                if(refs.size()==FIRST&&samples.positive.size()<MAX&&(!deferred.isEmpty()||samples.positive.size()<2)){
                    extend.add(tag);
                    later.put(tag,deferred);
                    seen.put(tag,stacks);
                }else samples.complete(deferred,reader.profiles);
            }
            if(!extend.isEmpty()){
                Map<Long,List<Ref>> extra=reader.fetch(extend,false,EXPANDED-FIRST,FIRST);
                for(long tag:extend){
                    PersonalSamples samples=pools.get(tag);
                    List<Ref> refs=extra.getOrDefault(tag,List.of());
                    samples.choose(refs,seen.get(tag),later.get(tag),reader.profiles);
                    samples.complete(later.get(tag),reader.profiles);
                    samples.limited=refs.size()==EXPANDED-FIRST&&samples.positive.size()<2;
                }
            }
            reader.negatives(page,pools);
            if(reader.denied)pools.get(page.get(0)).denied=true;
            cache.trim();
        }
        return pools;
    }

    private void choose(List<Ref> refs,Set<Long> seen,List<Ref> deferred,Map<Long,Profile> profiles){
        for(Ref ref:refs){
            if(positive.size()>=MAX)break;
            if(ref.stack>0&&seen.contains(ref.stack)){deferred.add(ref);continue;}
            if(add(ref,profiles.get(ref.id),false)&&ref.stack>0)seen.add(ref.stack);
        }
    }

    private void complete(List<Ref> deferred,Map<Long,Profile> profiles){
        for(Ref ref:deferred){
            if(positive.size()>=MAX)break;
            add(ref,profiles.get(ref.id),false);
        }
    }

    static void loadNegatives(AssistStore store,List<Feature> vocabulary,long tag,PersonalSamples samples,BooleanSupplier stopped){
        new Reader(store,vocabulary,stopped,true,new Profiles(null)).negatives(List.of(tag),Map.of(tag,samples));
    }

    /** Select bounded ID lists before touching compressed blobs. LIMIT is per tag even on
     * SQLite versions without window functions. Only visible, current score rows are eligible. */
    private static final class Reader {
        final AssistStore store;
        final List<Feature> vocabulary;
        final Feature[] byId;
        final BooleanSupplier stopped;
        final Profiles cache;
        final Map<Long,Profile> profiles;
        final MappingReadAccess access;
        boolean denied;
        Reader(AssistStore store,List<Feature> vocabulary,BooleanSupplier stopped,boolean strict,Profiles cache){
            this.store=store;this.vocabulary=vocabulary;this.stopped=stopped;
            this.cache=cache;
            profiles=cache.values;
            access=strict?new MappingReadAccess(store.library.appContext()):null;
            byId=vocabulary.toArray(new Feature[0]);
        }
        void negatives(List<Long> page,Map<Long,PersonalSamples> pools){
            Map<Long,List<Ref>> negatives=fetch(page,true,FIRST,0);
            for(var entry:negatives.entrySet()){
                PersonalSamples samples=pools.get(entry.getKey());
                for(Ref ref:entry.getValue())samples.add(ref,profiles.get(ref.id),true);
            }
        }
        Map<Long,List<Ref>> fetch(List<Long> tags,boolean negative,int limit,int offset){
            if(stopped.getAsBoolean())return Map.of();
            String table=negative?"autotag_excluded":"media_tags";
            // Start from the indexed tag membership. Starting with visible media instead
            // can scan the entire gallery once for each mostly empty sample pool.
            String sub="SELECT * FROM (SELECT r.tag_id,m.id,m.stack_id FROM "+table
                    +" r CROSS JOIN media m ON m.id=r.media_id"+store.join()
                    +" WHERE r.tag_id=? AND "+AutoTagStore.visible()+(access==null?"":" AND m.hidden=0")+" AND w.media_id IS NOT NULL"
                    +(negative?"":" AND r.confirmed=1")
                    +" ORDER BY ((m.id*73856093)&2147483647),m.id LIMIT "+limit+" OFFSET "+offset+")";
            Map<Long,List<Ref>> refs=new HashMap<>();
            Set<Long> missing=new LinkedHashSet<>();
            String sql=String.join(" UNION ALL ",Collections.nCopies(tags.size(),sub));
            try(Cursor rows=store.db().rawQuery(sql,tags.stream().map(String::valueOf).toArray(String[]::new))){
                while(rows.moveToNext()){
                    long id=rows.getLong(1);
                    refs.computeIfAbsent(rows.getLong(0),k->new ArrayList<>()).add(new Ref(id,rows.getLong(2)));
                    if(!profiles.containsKey(id))missing.add(id);
                }
            }
            List<Long> ids=new ArrayList<>(missing);
            for(int from=0;from<ids.size();from+=AssistStore.READ_PAGE){
                if(stopped.getAsBoolean())return Map.of();
                List<Long> part=ids.subList(from,Math.min(ids.size(),from+AssistStore.READ_PAGE));
                if(access!=null){
                    Set<Long> readable=readable(store,access,part);
                    if(readable.size()!=part.size()){
                        denied=true;
                        part=new ArrayList<>(readable);
                        if(part.isEmpty())continue;
                    }
                }
                if(cache.memo!=null){
                    List<Long> needed=new ArrayList<>(part.size());
                    for(long id:part){
                        Profile saved=cache.memo.profile(id);
                        if(saved!=null)cache.add(id,saved);else needed.add(id);
                    }
                    if(needed.isEmpty())continue;
                    part=needed;
                }
                String select="SELECT m.id,c.payload,"+AssistStore.MISSING_CANDIDATE_SCORE
                        +" FROM media m"+store.join()+store.candidateJoin()
                        +" WHERE m.id IN("+BulkMetadataEdit.marks(part.size())+") AND "
                        +AutoTagStore.visible()+" AND w.media_id IS NOT NULL";
                try(Cursor rows=store.db().rawQuery(select,part.stream().map(String::valueOf).toArray(String[]::new))){
                    while(rows.moveToNext()){
                        if(stopped.getAsBoolean())return Map.of();
                        long id=rows.getLong(0);
                        Profile p=AssistRank.sampleProfile(store,vocabulary,byId,rows.getBlob(1),rows.getBlob(2),id);
                        cache.add(id,p);
                    }
                }
            }
            return refs;
        }
    }
}
