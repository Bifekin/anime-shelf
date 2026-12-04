package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BooleanSupplier;

final class AssistRank {
    static final int LIMIT_PER_IMAGE=18;
    private static final int ARTIST_MIN=38, ARTIST_GAP=20;
    private static final Map<String,List<Feature>> VOCABULARIES=new HashMap<>();
    static final class Feature {
        final int id,category;
        final String key,label,qualified;
        Feature(int id,String key,int category){this.id=id;this.category=category;this.key=key;
            label=(category==4?ROLES:ALIASES).getOrDefault(key,key.replace('_',' '));
            qualified=category==4?"character:"+key:category==1?"artist:"+key:category==9&&id<0?"rating:"+key:key;
        }
        String key(){return qualified;}
    }
    private static final Map<String,String> ROLES=Map.ofEntries(
            Map.entry("hatsune_miku","初音未来"),Map.entry("hakurei_reimu","博丽灵梦"),Map.entry("kirisame_marisa","雾雨魔理沙"),
            Map.entry("hu_tao_(genshin_impact)","胡桃（原神）"),Map.entry("rem_(re:zero)","蕾姆（Re:Zero）"),
            Map.entry("sakura_kinomoto","木之本樱"),Map.entry("kinomoto_sakura","木之本樱"),
            Map.entry("lumine_(genshin_impact)","荧（原神）"),Map.entry("nahida_(genshin_impact)","纳西妲（原神）"),
            Map.entry("furina_(genshin_impact)","芙宁娜（原神）"),Map.entry("raiden_shogun_(genshin_impact)","雷电将军（原神）"),
            Map.entry("saber","阿尔托莉雅（Fate）"),Map.entry("tohsaka_rin","远坂凛"),Map.entry("kagamine_rin","镜音铃"));
    private static final Map<String,String> ALIASES=Map.ofEntries(
            Map.entry("blue_sky","蓝天"),Map.entry("night","夜景"),Map.entry("night_sky","夜空"),
            Map.entry("twintails","双马尾"),Map.entry("short_hair","短发"),Map.entry("long_hair","长发"),
            Map.entry("serafuku","水手服"),Map.entry("kimono","和服"),Map.entry("yukata","浴衣"),
            Map.entry("school_uniform","校服"),Map.entry("sunset","夕阳"),Map.entry("cloud","云"),
            Map.entry("sky","天空"),Map.entry("starry_sky","星空"),Map.entry("rain","雨"),
            Map.entry("snow","雪"),Map.entry("ponytail","马尾"),Map.entry("braid","麻花辫"),
            Map.entry("glasses","眼镜"),Map.entry("ribbon","缎带"),Map.entry("outdoors","户外"),
            Map.entry("indoors","室内"),Map.entry("scenery","风景"),Map.entry("cityscape","城市景观"),
            Map.entry("cherry_blossoms","樱花"),Map.entry("flower","花"),Map.entry("sailor_collar","水手领"),
            Map.entry("black_hair","黑发"),Map.entry("white_hair","白发"),Map.entry("blonde_hair","金发"));
    static final Feature R16=new Feature(-1,"R16",9),R18=new Feature(-1,"R18",9);
    static List<Feature> load(Context context)throws IOException{
        return load(context,AssistEngine.HARUKA);
    }
    static synchronized List<Feature> load(Context context,AssistEngine engine)throws IOException{
        List<Feature> cached=VOCABULARIES.get(engine.vocabulary);if(cached!=null)return cached;
        List<Feature> result=new ArrayList<>();
        try(BufferedReader in=new BufferedReader(new InputStreamReader(context.getAssets().open(engine.vocabulary),StandardCharsets.UTF_8))){
            for(String line;(line=in.readLine())!=null;){
                int split=line.lastIndexOf('\t');
                if(split<1)throw new IOException("模型标签表格式无效");
                result.add(new Feature(result.size(),line.substring(0,split),Integer.parseInt(line.substring(split+1))));
            }
        }
        if(result.size()!=engine.outputs)throw new IOException("模型词表不完整");
        cached=Collections.unmodifiableList(result);VOCABULARIES.put(engine.vocabulary,cached);return cached;
    }
    static int value(byte[] row,int i){return Byte.toUnsignedInt(row[i]);}
    static String percent(double score){return Math.round(score*100/255)+"%";}
    static boolean selectable(Feature f){return f.category==0&&!f.key.equals("artist_name")&&!f.key.equals("character_name");}
    static boolean role(Feature f){return f.category==4;}
    static boolean artist(Feature f){return f.category==1;}
    static boolean ratingCandidate(Feature f){return f==R16||f==R18;}
    static Feature ratingFeature(String key){return "rating:R16".equals(key)?R16:"rating:R18".equals(key)?R18:null;}
    static boolean linkable(Feature f){return selectable(f)||role(f)||artist(f);}
    static boolean reservedRating(String name){return ratingLevel(name)!=null;}
    static String ratingLevel(String name){
        if(name==null)return null;
        String n=name.trim().toUpperCase(Locale.ROOT).replace("-","").replace(" ","");
        return n.equals("R16")||n.equals("R18")?n:null;
    }
    static long ratingTag(TagDraft draft,String level){
        long best=0;
        for(Models.Tag tag:draft.tags.values())if(level.equals(ratingLevel(tag.name))){
            if(level.equals(tag.name))return tag.id;
            if(best==0||tag.id<best)best=tag.id;
        }
        return best;
    }
    static boolean artistPrefix(String name){
        if(name==null)return false;
        String n=name.trim().toLowerCase(Locale.ROOT);
        return n.startsWith("画师:")||n.startsWith("画师：")||n.startsWith("artist:");
    }
    static Set<Long> artistTags(AssistStore store,TagDraft tags){
        Set<Long> ids=new HashSet<>();for(Models.Tag t:tags.tags.values())if(artistPrefix(t.name))ids.add(t.id);
        try(Cursor c=store.db().rawQuery("SELECT i.tag_id FROM tag_group_items i JOIN tag_groups g ON g.id=i.group_id"
                +" WHERE lower(trim(g.name)) IN ('画师','作者','插画师','artist','artists') UNION SELECT tag_id FROM assist_mapping WHERE feature LIKE 'artist:%'",null)){
            while(c.moveToNext())ids.add(c.getLong(0));
        }
        return ids;
    }
    static Set<Long> manualOnly(AssistStore store,TagDraft tags){
        Set<Long> ids=artistTags(store,tags);for(Models.Tag t:tags.tags.values())if(reservedRating(t.name))ids.add(t.id);
        return ids;
    }
    static Set<Long> characterTags(AssistStore store){
        Set<Long> ids=new HashSet<>();
        try(Cursor c=store.db().rawQuery("SELECT i.tag_id FROM tag_group_items i JOIN tag_groups g ON g.id=i.group_id"
                +" WHERE lower(trim(g.name)) IN ('角色','character','characters') UNION SELECT tag_id FROM assist_mapping WHERE feature LIKE 'character:%'",null)){
            while(c.moveToNext())ids.add(c.getLong(0));
        }
        return ids;
    }
    static final class Row {
        final long tag;final Feature feature;final String title;
        final Map<Long,Integer> scores=new LinkedHashMap<>();
        Row(long tag,Feature feature,String title){this.tag=tag;this.feature=feature;this.title=title;}
        void add(long id,int score){scores.merge(id,score,Math::max);}
        String key(){return rowKey(tag,feature);}
    }
    static String rowKey(long tag,Feature feature){
        if(feature!=null&&(artist(feature)||ratingCandidate(feature)))return feature.key();
        return (feature!=null&&role(feature)?"c":"")+(tag>0?"t"+tag:"f"+feature.key);
    }
    private static void addRow(Map<String,Row> rows,long tag,Feature feature,String title,long imageId,int score){
        String key=rowKey(tag,feature);
        Row row=rows.get(key);
        if(row==null){
            row=new Row(tag,feature,title);
            rows.put(key,row);
        }
        row.add(imageId,score);
    }
    static final class Result {
        final List<Row> known=new ArrayList<>(),novel=new ArrayList<>(),characters=new ArrayList<>(),artists=new ArrayList<>(),ratings=new ArrayList<>();
        Map<String,Long> links=Collections.emptyMap();
        int indexed;
    }
    static final int SORT_CONFIDENCE=0, SORT_NAME=1, SORT_COUNT=2;

    static void order(Result result,int mode){
        java.text.Collator names=java.text.Collator.getInstance(Locale.CHINA);names.setStrength(java.text.Collator.PRIMARY);
        Comparator<Row> name=Comparator.comparing((Row row)->row.title,names).thenComparing(row->row.title).thenComparing(Row::key);
        List<List<Row>> groups=List.of(result.known,result.novel,result.characters,result.artists,result.ratings);
        Map<Row,Double> confidence=new IdentityHashMap<>();
        if(mode!=SORT_NAME)for(List<Row> group:groups)for(Row row:group)confidence.put(row,row.scores.values().stream().mapToInt(Integer::intValue).average().orElse(0));
        Comparator<Row> byConfidence=Comparator.comparingDouble((Row row)->confidence.get(row)).reversed().thenComparing(name);
        Comparator<Row> order=switch(mode){
            case SORT_NAME->name;
            case SORT_COUNT->Comparator.comparingInt((Row row)->row.scores.size()).reversed().thenComparing(byConfidence);
            default->byConfidence;
        };
        for(List<Row> group:groups)group.sort(order);
    }
    private static final class Profile {
        final int[] top;
        final float norm;

        Profile(byte[] scores,List<Feature> features){
            this(profileScores(scores,features));
        }

        Profile(int[] top){
            this.top=top;
            float squared=0;
            for(int packed:top){
                int value=packedScore(packed)-60;
                squared+=value*value;
            }
            norm=(float)Math.sqrt(squared);
        }

        float similarity(Profile other){
            if(norm==0||other.norm==0)return 0;
            float dot=0;
            int otherIndex=0;
            for(int packed:top){
                int id=featureId(packed);
                while(otherIndex<other.top.length&&featureId(other.top[otherIndex])<id)otherIndex++;
                if(otherIndex==other.top.length)break;
                int match=other.top[otherIndex];
                if(featureId(match)==id)dot+=(packedScore(packed)-60)*(packedScore(match)-60);
            }
            return dot/(norm*other.norm);
        }
    }

    private static int pack(int id,int score){return id<<8|score;}
    private static int featureId(int packed){return packed>>>8;}
    private static int packedScore(int packed){return packed&255;}

    private static int[] profileScores(byte[] raw,List<Feature> features){
        int[] packed=new int[32];
        int count=0;
        for(Feature f:features)if(selectable(f)&&value(raw,f.id)>60){
            if(count==packed.length)packed=Arrays.copyOf(packed,count*2);
            packed[count++]=pack(f.id,value(raw,f.id));
        }
        packed=Arrays.copyOf(packed,count);
        Arrays.sort(packed);
        return packed;
    }

    private static int[] aboveThreshold(byte[] raw,int[] ids,int threshold){
        int[] packed=new int[16];
        int count=0;
        for(int id:ids){
            int score=raw[id]&255;
            if(score<threshold)continue;
            if(count==packed.length)packed=Arrays.copyOf(packed,count*2);
            packed[count++]=pack(id,score);
        }
        return Arrays.copyOf(packed,count);
    }

    private record ScoreRow(Profile general,int[] characters,int artist,int r16,int r18) {
        static ScoreRow read(AssistEngine engine,byte[] raw,int[] general,int[] characters,int[] artists,List<Feature> rating){
            int author=artistIndex(engine,raw,artists);
            int r16=0,r18=0;
            for(Prediction prediction:ratings(raw,rating)){
                if(prediction.feature()==R16)r16=prediction.score();
                else r18=prediction.score();
            }
            return new ScoreRow(new Profile(aboveThreshold(raw,general,61)),
                    aboveThreshold(raw,characters,engine.role),author<0?-1:pack(author,value(raw,author)),r16,r18);
        }
    }

    /** A bounded per-session cache for score data whose eligibility can be recalculated after a library edit. */
    static final class ScoreMemo {
        private static final int MAX_BYTES=24*1024*1024;
        private final Map<Long,ScoreRow> rows=new HashMap<>();
        private String key;
        private int bytes;
        private boolean complete,overflow;

        void prepare(String scopeKey){
            if(complete&&scopeKey.equals(key))return;
            rows.clear();
            key=scopeKey;
            bytes=0;
            complete=false;
            overflow=false;
        }

        private void add(long id,ScoreRow row){
            if(overflow)return;
            bytes+=160+Integer.BYTES*(row.general.top.length+row.characters.length);
            if(bytes>MAX_BYTES){
                rows.clear();
                overflow=true;
            }else rows.put(id,row);
        }

        void finish(boolean stable){complete=stable&&!overflow;}
    }

    private static final class Samples {
        final List<Profile> positive=new ArrayList<>(),negative=new ArrayList<>();
        float fit(Profile profile){
            float best=0,second=0,against=0;
            for(Profile p:positive){float v=profile.similarity(p);if(v>best){second=best;best=v;}else if(v>second)second=v;}
            for(Profile p:negative)against=Math.max(against,profile.similarity(p));
            return .8f*best+.2f*second-.45f*against;
        }
    }
    private static void samples(AssistStore store,List<Feature> features,Samples out,long tag,boolean negative){
        List<Profile> target=negative?out.negative:out.positive;
        String relation=negative?"autotag_excluded":"media_tags";
        String query="SELECT m.id,w.scores FROM "+relation+" r JOIN media m ON m.id=r.media_id"+store.join()
                +" WHERE r.tag_id=? AND "+AutoTagStore.LIVE+" AND w.scores IS NOT NULL"+(negative?"":" AND r.confirmed=1")
                +" ORDER BY ((m.id*73856093)&2147483647) LIMIT 24";
        try(Cursor c=store.db().rawQuery(query,new String[]{""+tag})){
            while(c.moveToNext()&&target.size()<12){
                byte[] data=AssistStore.unpack(c.getBlob(1),features.size());if(data==null)continue;
                Profile p=new Profile(data,features);
                if(target.stream().noneMatch(old->p.similarity(old)>.97f))target.add(p);
            }
        }
    }
    private static Map<String,Long> matched(AssistStore store,TagDraft tags,List<Feature> features){
        Map<String,Long> result=store.mappings();
        Map<String,Long> normalized=new HashMap<>();
        tags.names.forEach((name,id)->normalized.merge(name.toLowerCase(Locale.ROOT),id,Math::min));
        for(Feature f:features)if(linkable(f)&&!result.containsKey(f.key())){
            Long id=normalized.get(f.key);
            if(id==null)id=normalized.get(f.label.toLowerCase(Locale.ROOT));
            if(id==null&&artist(f))for(String prefix:List.of("画师:","画师：","artist:")){
                id=normalized.get(prefix+f.key);if(id==null)id=normalized.get(prefix+f.label.toLowerCase(Locale.ROOT));if(id!=null)break;
            }
            if(id!=null)result.put(f.key(),id);
        }
        return result;
    }
    /** A credible guess needs both an absolute score and separation from the next artist. */
    static Feature topArtist(AssistEngine engine,byte[] raw,List<Feature> artists){
        Feature first=null;int high=0,runnerUp=0;
        for(Feature f:artists){
            int v=value(raw,f.id);
            if(v>high){runnerUp=high;high=v;first=f;}
            else if(v>runnerUp)runnerUp=v;
        }
        return (engine.haruka()?high>=64:high>=ARTIST_MIN&&high-runnerUp>=ARTIST_GAP)?first:null;
    }
    private static int artistIndex(AssistEngine engine,byte[] raw,int[] ids){
        int first=-1,high=0,runnerUp=0;
        if(engine.haruka()){
            high=63;
            for(int id:ids){
                int score=raw[id]&255;
                if(score>high){
                    first=id;high=score;
                    if(high==255)break;
                }
            }
            return first;
        }
        for(int id:ids){
            int score=raw[id]&255;
            if(score>high){runnerUp=high;high=score;first=id;}
            else if(score>runnerUp)runnerUp=score;
        }
        return high>=ARTIST_MIN&&high-runnerUp>=ARTIST_GAP?first:-1;
    }

    record Prediction(Feature feature,int score) {}

    /** The cached model's candidates, independent of edits to the library's formal tags. */
    static List<Prediction> predictions(AssistEngine engine,List<Feature> vocabulary,byte[] raw){
        List<Prediction> general=new ArrayList<>(),roles=new ArrayList<>();
        List<Feature> artists=new ArrayList<>();
        for(Feature feature:vocabulary){
            int score=value(raw,feature.id);
            if(selectable(feature)&&score>=engine.general)general.add(new Prediction(feature,score));
            else if(role(feature)&&score>=engine.role)roles.add(new Prediction(feature,score));
            else if(engine.supportsArtists()&&artist(feature))artists.add(feature);
        }
        Comparator<Prediction> order=Comparator.comparingInt(Prediction::score).reversed()
                .thenComparingInt(prediction->prediction.feature().id);
        general.sort(order);roles.sort(order);
        List<Prediction> result=new ArrayList<>(general.subList(0,Math.min(LIMIT_PER_IMAGE,general.size())));
        result.addAll(roles.subList(0,Math.min(3,roles.size())));
        Feature author=topArtist(engine,raw,artists);
        if(author!=null)result.add(new Prediction(author,value(raw,author.id)));
        result.addAll(ratings(raw,vocabulary));
        return result;
    }
    static Result recommend(AssistStore store,List<Feature> features,List<Models.MediaItem> images,BooleanSupplier stopped){
        return recommend(store,features,images,stopped,true);
    }
    static Result recommend(AssistStore store,List<Feature> features,List<Models.MediaItem> images,BooleanSupplier stopped,boolean applyIgnores){
        return recommend(store,features,images,stopped,applyIgnores,null,null);
    }

    static Result recommend(AssistStore store,List<Feature> features,List<Models.MediaItem> images,BooleanSupplier stopped,
                            boolean applyIgnores,ScoreMemo memo,java.util.function.IntConsumer progress){
        TagDraft tags=TagDraft.load(store.library,Collections.emptyList());
        Map<String,Long> links=matched(store,tags,features);
        Set<Long> ignoredTags=new HashSet<>();Set<String> ignoredFeatures=new HashSet<>();
        if(applyIgnores)for(AssistStore.Ignore rule:store.ignores())if(rule.tag()>0)ignoredTags.add(rule.tag());else ignoredFeatures.add(rule.feature());
        Set<Long> manual=manualOnly(store,tags);
        long r16=ratingTag(tags,R16.key),r18=ratingTag(tags,R18.key);
        List<Feature> generalFeatures=new ArrayList<>(),characterFeatures=new ArrayList<>();
        List<Feature> ratingFeatures=new ArrayList<>(),artistFeatures=new ArrayList<>();
        Set<Long> authors=artistTags(store,tags);
        Set<Long> roles=characterTags(store);
        for(Feature f:features){
            if(selectable(f))generalFeatures.add(f);
            else if(role(f)){
                characterFeatures.add(f);
                Long id=links.get(f.key());
                if(id!=null)roles.add(id);
            }else if(f.category==9)ratingFeatures.add(f);
            else if(store.engine.supportsArtists()&&artist(f))artistFeatures.add(f);
        }
        for(Feature f:artistFeatures){
            Long id=links.get(f.key());
            if(id!=null&&!roles.contains(id)){manual.add(id);authors.add(id);}
        }
        Map<Long,Boolean> preferences=store.personal();
        Set<Long> mapped=new HashSet<>(links.values());Map<Long,Samples> samples=new LinkedHashMap<>();
        Set<Long> indexedTags=new LinkedHashSet<>();
        try(Cursor c=store.db().rawQuery("SELECT t.tag_id,COUNT(*) n FROM media_tags t JOIN media m ON m.id=t.media_id"
                +store.join()+" WHERE w.scores IS NOT NULL AND t.confirmed=1 AND "+AutoTagStore.LIVE+" GROUP BY t.tag_id ORDER BY n DESC LIMIT 100",null)){
            while(c.moveToNext())indexedTags.add(c.getLong(0));
        }
        for(long id:indexedTags){
            if(stopped.getAsBoolean())return new Result();
            if(ignoredTags.contains(id)||manual.contains(id)||roles.contains(id)||!mapped.contains(id)&&!preferences.getOrDefault(id,"JK".equalsIgnoreCase(tags.label(id))))continue;
            Samples s=new Samples();samples(store,features,s,id,false);samples(store,features,s,id,true);
            if(!s.positive.isEmpty()||!s.negative.isEmpty())samples.put(id,s);
        }
        Map<String,Row> rows=new LinkedHashMap<>();Result result=new Result();result.links=links;
        Feature[] byId=new Feature[features.size()];
        for(Feature feature:features)byId[feature.id]=feature;
        int[] generalIds=generalFeatures.stream().mapToInt(feature->feature.id).toArray();
        int[] characterIds=characterFeatures.stream().mapToInt(feature->feature.id).toArray();
        int[] artistIds=artistFeatures.stream().mapToInt(feature->feature.id).toArray();
        byte[] raw=new byte[features.size()];
        PriorityQueue<Integer> top=new PriorityQueue<>(Comparator.comparingInt(AssistRank::packedScore));
        PriorityQueue<Integer> characters=new PriorityQueue<>(Comparator.comparingInt(AssistRank::packedScore)
                .thenComparingInt(AssistRank::featureId));
        boolean reused=memo!=null&&memo.complete;
        int generalThreshold=store.engine.general;
        java.util.zip.Inflater inflater=new java.util.zip.Inflater();
        try{
            for(int offset=0;offset<images.size();offset+=AssistStore.READ_PAGE){
                if(stopped.getAsBoolean())return new Result();
                if(progress!=null)progress.accept(offset);
                List<Models.MediaItem> page=images.subList(offset,Math.min(offset+AssistStore.READ_PAGE,images.size()));
                AssistStore.RecommendationBatch batch=store.recommendationBatch(page,!reused);
                for(Models.MediaItem image:page){
                    if(stopped.getAsBoolean())return new Result();
                    if(!batch.scores().containsKey(image.id))continue;
                    ScoreRow scores;
                    if(reused){
                        scores=memo.rows.get(image.id);
                        if(scores==null)continue;
                    }else{
                        if(!AssistStore.unpackInto(batch.scores().get(image.id),raw,inflater))continue;
                        scores=ScoreRow.read(store.engine,raw,generalIds,characterIds,artistIds,ratingFeatures);
                        if(memo!=null)memo.add(image.id,scores);
                    }
                    result.indexed++;
                    Set<Long> have=batch.tags().getOrDefault(image.id,Collections.emptySet());
                    Set<Long> excluded=batch.excluded().getOrDefault(image.id,Collections.emptySet());
                    Set<String> rejected=batch.rejected().getOrDefault(image.id,Collections.emptySet());
                    Profile profile=scores.general;
                    top.clear();
                    for(int packed:scores.general.top)if(packedScore(packed)>=generalThreshold){
                        Feature f=byId[featureId(packed)];
                        if(ignoredFeatures.contains(f.key)||rejected.contains(f.key))continue;
                        Long id=links.get(f.key);
                        if(id!=null&&(ignoredTags.contains(id)||have.contains(id)||excluded.contains(id)||manual.contains(id)||roles.contains(id)))continue;
                        top.add(packed);if(top.size()>LIMIT_PER_IMAGE)top.poll();
                    }
                    for(int packed:top){
                        Feature f=byId[featureId(packed)];
                        long id=links.getOrDefault(f.key,0L);
                        String name=id==0?f.label:tags.label(id);if(name==null)continue;
                        Samples s=samples.get(id);float fit=s==null?0:s.fit(profile);
                        if("JK".equalsIgnoreCase(name)&&(!preferences.getOrDefault(id,true)||s==null||s.positive.isEmpty()||fit<.59f))continue;
                        int score=packedScore(packed)+(s==null?0:Math.round((fit-.35f)*48));
                        if(score<generalThreshold)continue;
                        addRow(rows,id,f,name,image.id,score);
                    }
                    characters.clear();
                    for(int packed:scores.characters){
                        Feature f=byId[featureId(packed)];
                        if(ignoredFeatures.contains(f.key())||rejected.contains(f.key()))continue;
                        long tag=links.getOrDefault(f.key(),0L);
                        if(tag>0&&(ignoredTags.contains(tag)||have.contains(tag)||excluded.contains(tag)||manual.contains(tag)))continue;
                        characters.add(packed);if(characters.size()>3)characters.poll();
                    }
                    for(int packed:characters){
                        Feature f=byId[featureId(packed)];
                        long tag=links.getOrDefault(f.key(),0L);String name=tag==0?f.label:tags.label(tag);
                        if(name==null)continue;
                        addRow(rows,tag,f,name,image.id,packedScore(packed));
                    }
                    Feature author=scores.artist<0||!Collections.disjoint(have,authors)?null:byId[featureId(scores.artist)];
                    if(author!=null&&!ignoredFeatures.contains(author.key())&&!rejected.contains(author.key())){
                        long tag=links.getOrDefault(author.key(),0L);String name=tag==0?author.label:tags.label(tag);
                        if(name!=null&&!reservedRating(name)&&(tag==0||!ignoredTags.contains(tag)&&!have.contains(tag)&&!excluded.contains(tag)&&!roles.contains(tag))){
                            addRow(rows,tag,author,name,image.id,packedScore(scores.artist));
                        }
                    }
                    Map<Long,Integer> personal=new HashMap<>();
                    for(Map.Entry<Long,Samples> e:samples.entrySet()){
                        long id=e.getKey();if(mapped.contains(id)||have.contains(id)||excluded.contains(id))continue;
                        Samples s=e.getValue();if(s.positive.size()<2)continue;
                        float fit=s.fit(profile);if(fit>=.60f)personal.put(id,Math.round(fit*205));
                    }
                    personal.entrySet().stream().sorted(Map.Entry.<Long,Integer>comparingByValue().reversed()).limit(4).forEach(e->{
                        String name=tags.label(e.getKey());if(name==null)return;
                        addRow(rows,e.getKey(),null,name,image.id,e.getValue());
                    });
                    if(scores.r18>0)addRating(rows,image.id,R18,r18,scores.r18,have,excluded,rejected,ignoredTags,ignoredFeatures);
                    if(scores.r16>0)addRating(rows,image.id,R16,r16,scores.r16,have,excluded,rejected,ignoredTags,ignoredFeatures);
                }
            }
        }finally{inflater.end();}
        for(Row row:rows.values())(ratingCandidate(row.feature)?result.ratings:row.feature!=null&&artist(row.feature)?result.artists:row.feature!=null&&role(row.feature)?result.characters:
                row.tag>0?result.known:result.novel).add(row);
        java.text.Collator names=java.text.Collator.getInstance(Locale.CHINA);
        names.setStrength(java.text.Collator.PRIMARY);
        Comparator<Row> order=Comparator.comparing((Row row)->row.title,names)
                .thenComparing(row->row.title).thenComparing(Row::key);
        result.known.sort(order);result.novel.sort(order);result.characters.sort(order);result.artists.sort(order);
        result.ratings.sort(order);
        return result;
    }
    private static List<Prediction> ratings(byte[] raw,List<Feature> features){
        int explicit=0,questionable=0,sensitive=0;
        for(Feature f:features)if(f.category==9){
            switch(ratingIndex(f.key)){
                case 1->sensitive=value(raw,f.id);
                case 2->questionable=value(raw,f.id);
                case 3->explicit=value(raw,f.id);
                default->{}
            }
        }
        List<Prediction> result=new ArrayList<>(2);
        if(explicit>=166)result.add(new Prediction(R18,explicit));
        if(questionable>=166||sensitive>=204)result.add(new Prediction(R16,Math.max(questionable,sensitive)));
        return result;
    }
    static int ratingIndex(String key){
        return switch(key){
            case "general","safe","rating:g","rating_g"->0;
            case "sensitive","rating:s","rating_s"->1;
            case "questionable","rating:q","rating_q"->2;
            case "explicit","rating:e","rating_e"->3;
            default->-1;
        };
    }
    private static void addRating(Map<String,Row> rows,long image,Feature level,long tag,int score,Set<Long> have,Set<Long> excluded,
                                  Set<String> rejected,Set<Long> ignoredTags,Set<String> ignoredFeatures){
        String key=level.key();
        if(have.contains(tag)||excluded.contains(tag)||ignoredTags.contains(tag)||rejected.contains(key)||ignoredFeatures.contains(key))return;
        addRow(rows,tag,level,level.key,image,score);
    }
    static List<Feature> featuresFor(AssistStore store,List<Feature> features,long tag){
        TagDraft tags=TagDraft.load(store.library,Collections.emptyList());
        Map<String,Long> mapped=matched(store,tags,features);
        String name=tags.label(tag);if("JK".equalsIgnoreCase(name)||reservedRating(name))return Collections.emptyList();
        boolean onlyArtist=artistTags(store,tags).contains(tag),onlyRole=characterTags(store).contains(tag);
        List<Feature> out=new ArrayList<>();
        for(Feature f:features)if(linkable(f)&&(!onlyArtist||artist(f))&&(!onlyRole||role(f))&&mapped.getOrDefault(f.key(),0L)==tag)out.add(f);
        return out;
    }
    record Backfill(LinkedHashMap<Long,Integer> scores,int examples) {}
    static Backfill backfill(AssistStore store,List<Feature> features,LibraryQuery scope,long tag,
            List<Long> exampleIds,Set<Long> hidden,BooleanSupplier stopped){
        TagDraft draft=TagDraft.load(store.library,Collections.emptyList());
        if(reservedRating(draft.label(tag)))return new Backfill(new LinkedHashMap<>(),0);
        List<Feature> match=featuresFor(store,features,tag);
        Set<Long> knownArtists=artistTags(store,draft);
        boolean artistTag=knownArtists.contains(tag)||match.stream().anyMatch(AssistRank::artist);
        if(artistTag){match=new ArrayList<>(match);match.removeIf(f->!artist(f));}
        else if(!exampleIds.isEmpty())match=Collections.emptyList();
        List<Feature> artists=new ArrayList<>();
        if(artistTag)for(Feature f:features)if(artist(f))artists.add(f);
        if(artistTag&&match.isEmpty())return new Backfill(new LinkedHashMap<>(),0);
        Samples samples=new Samples();
        if(match.isEmpty()){
            if(exampleIds.isEmpty())samples(store,features,samples,tag,false);
            else for(long id:exampleIds){
                byte[] raw=AssistStore.unpack(store.score(id),features.size());
                if(raw!=null)samples.positive.add(new Profile(raw,features));
            }
            if(!samples.positive.isEmpty())samples(store,features,samples,tag,true);
        }
        if(match.isEmpty()&&samples.positive.isEmpty())return new Backfill(new LinkedHashMap<>(),0);
        Set<Long> skip=new HashSet<>(hidden);skip.addAll(exampleIds);
        SmartRule.Sql where=store.index.scope(scope);
        String sql="SELECT m.id,w.scores FROM media m"+store.join()+" WHERE "+where.where+" AND w.scores IS NOT NULL"
                +" AND NOT EXISTS(SELECT 1 FROM media_tags t WHERE t.media_id=m.id AND t.tag_id=?)"
                +" AND NOT EXISTS(SELECT 1 FROM autotag_excluded x WHERE x.media_id=m.id AND x.tag_id=?)";
        Comparator<Map.Entry<Long,Integer>> order=Map.Entry.<Long,Integer>comparingByValue().thenComparingLong(Map.Entry::getKey);
        PriorityQueue<Map.Entry<Long,Integer>> best=new PriorityQueue<>(order);
        Map<String,Set<Long>> rejected=new HashMap<>();
        for(Feature f:match)try(Cursor c=store.db().rawQuery("SELECT media_id FROM assist_rejected WHERE feature=?",new String[]{f.key()})){
            Set<Long> rows=new HashSet<>();while(c.moveToNext())rows.add(c.getLong(0));rejected.put(f.key(),rows);
        }
        try(Cursor c=store.db().rawQuery(sql,AutoTagStore.args(where,tag,tag))){
            while(c.moveToNext()&&!stopped.getAsBoolean()){
                long id=c.getLong(0);if(skip.contains(id))continue;
                byte[] raw=AssistStore.unpack(c.getBlob(1),features.size());if(raw==null)continue;
                Feature author=artistTag?topArtist(store.engine,raw,artists):null;
                int score=0;for(Feature f:match)if((artist(f)?f==author:value(raw,f.id)>=(role(f)?store.engine.role:store.engine.general))
                        &&!rejected.get(f.key()).contains(id))score=Math.max(score,value(raw,f.id));
                if(!samples.positive.isEmpty()){
                    float fit=samples.fit(new Profile(raw,features));
                    if(fit>=(samples.positive.size()==1?.56f:.60f))score=Math.max(score,Math.round(fit*205));
                }
                if(score>0&&(!artistTag||Collections.disjoint(store.tagsFor(id,false),knownArtists))){best.add(new AbstractMap.SimpleImmutableEntry<>(id,score));if(best.size()>AutoTagRank.LIMIT)best.poll();}
            }
        }
        LinkedHashMap<Long,Integer> out=new LinkedHashMap<>();
        best.stream().sorted(order.reversed()).forEach(e->out.put(e.getKey(),e.getValue()));return new Backfill(out,samples.positive.size());
    }
}
