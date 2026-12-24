package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

final class AssistRank {
    static final int LIMIT_PER_IMAGE=18,PERSONAL_LIMIT=4;
    private static final int ARTIST_MIN=64;
    private static final int PARALLEL_RECOMMEND_THRESHOLD=1024;
    private static final int RANK_THREADS=Math.max(2,Math.min(4,Runtime.getRuntime().availableProcessors()));
    private static final ExecutorService RANK_POOL=Executors.newFixedThreadPool(RANK_THREADS,r->{
        Thread t=new Thread(r,"AssistRank-Score");
        t.setDaemon(true);
        return t;
    });
    private static final Map<String,List<Feature>> VOCABULARIES=new HashMap<>();
    static final class Feature {
        final int id,category;
        final String key,label,qualified;
        Feature(int id,String key,int category){this.id=id;this.category=category;this.key=key;
            label=key.replace('_',' ');
            qualified=category==4?"character:"+key:category==1?"artist:"+key:category==9&&id<0?"rating:"+key:key;
        }
        String key(){return qualified;}
    }
    private static final String[] ARTIST_PREFIXES={"画师:","画师：","artist:","a-"};
    private static final String[] ROLE_PREFIXES={"c-"};
    static final Feature R15=new Feature(-1,"R15",9),R16=new Feature(-1,"R16",9),R18=new Feature(-1,"R18",9);
    private static final int R15_MIN=153,R16_MIN=166,R18_MIN=166;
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
    static long percentValue(double score){return Math.round(score*100/255);}
    static String percent(double score){return percentValue(score)+"%";}
    static boolean selectable(Feature f){return f.category==0&&!f.key.equals("artist_name")&&!f.key.equals("character_name");}
    static boolean role(Feature f){return f.category==4;}
    static boolean artist(Feature f){return f.category==1;}
    static boolean ratingCandidate(Feature f){return f==R15||f==R16||f==R18;}
    static Feature ratingFeature(String key){return "rating:R15".equals(key)?R15:"rating:R16".equals(key)?R16:"rating:R18".equals(key)?R18:null;}
    static boolean linkable(Feature f){return selectable(f)||role(f)||artist(f);}
    static boolean reservedRating(String name){return ratingLevel(name)!=null;}
    static String ratingLevel(String name){
        if(name==null)return null;
        String n=name.trim().toUpperCase(Locale.ROOT).replace("-","").replace(" ","");
        return n.equals("R15")||n.equals("R16")||n.equals("R18")?n:null;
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
        return n.startsWith("画师:")||n.startsWith("画师：")||n.startsWith("artist:")||n.startsWith("a-");
    }
    static final String ARTIST_MEMBERS="SELECT i.tag_id FROM tag_group_items i JOIN tag_groups g ON g.id=i.group_id"
            +" WHERE lower(trim(g.name)) IN ('画师','作者','插画师','artist','artists')";
    static final String CHARACTER_MEMBERS="SELECT i.tag_id FROM tag_group_items i JOIN tag_groups g ON g.id=i.group_id"
            +" WHERE lower(trim(g.name)) IN ('角色','character','characters')";

    static Set<Long> artistTags(AssistStore store,TagDraft tags){
        Set<Long> ids=new HashSet<>();for(Models.Tag t:tags.tags.values())if(artistPrefix(t.name))ids.add(t.id);
        try(Cursor c=store.db().rawQuery(ARTIST_MEMBERS+" UNION SELECT tag_id FROM assist_mapping WHERE feature LIKE 'artist:%'",null)){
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
        try(Cursor c=store.db().rawQuery(CHARACTER_MEMBERS+" UNION SELECT tag_id FROM assist_mapping WHERE feature LIKE 'character:%'",null)){
            while(c.moveToNext())ids.add(c.getLong(0));
        }
        return ids;
    }
    static final class Row {
        final long tag;final String title;
        Feature feature;
        final RowScores scores;
        Row(long tag,Feature feature,String title){
            this.tag=tag;this.feature=feature;this.title=title;
            scores=new RowScores(feature);
        }
        void add(long id,int score){scores.add(id,score);}
        void add(long id,int score,int raw,Feature source,float fit){
            // A personal-only page may arrive before the first model hit for this tag.
            if(feature==null&&source!=null)feature=source;
            scores.add(id,score,raw,source,fit);
        }
        Row filtered(int source){
            if(source==0)return this;
            if(source==2&&!scores.hasPersonal()||source==1&&feature==null)return null;
            if(source==1&&!scores.hasPersonal())return this;
            Row subset=null;
            for(int i=0;i<scores.size();i++){
                if(source==2?scores.fitAt(i)<0:scores.rawAt(i)<0)continue;
                if(subset==null)subset=new Row(tag,scores.featureAt(i),title);
                subset.add(scores.idAt(i),scores.scoreAt(i),scores.rawAt(i),scores.featureAt(i),scores.fitAt(i));
            }
            return subset;
        }
        String key(){return rowKey(tag,feature);}
    }
    /** Ranked IDs stay sorted so a row needs no boxed keys, values, or entry objects in memory. */
    static final class RowScores extends AbstractMap<Long,Integer> {
        private long[] ids=new long[0];
        private short[] scores=new short[0];
        // Most rows have just one feature and no personal adjustment. Keep their original
        // two-array layout. Only mixed-source or adjusted rows need parallel storage.
        private final Feature primary;
        private Feature[] features;
        private short[] raw;
        private float[] fits;
        private int fitCount;
        private double fitSum;
        private int size,rawCount;
        private long sum,rawSum;

        RowScores(){this(null);}
        RowScores(Feature primary){this.primary=primary;}
        void add(long id,int score){
            add(id,score,score,primary);
        }
        void add(long id,int score,int confidence,Feature source){
            add(id,score,confidence,source,-1);
        }
        void add(long id,int score,int confidence,Feature source,float fit){
            int at=size==0||id>ids[size-1] ? -size-1 : Arrays.binarySearch(ids,0,size,id);
            if(at>=0){
                if(fit>fitAt(at)){
                    if(fitAt(at)>=0){fitCount--;fitSum-=fitAt(at);}
                    setFit(at,fit);
                }
                int previous=rawAt(at);
                // Example matches add evidence, never overwrite the original feature/score.
                if(source==null&&featureAt(at)!=null)return;
                if((source==null||featureAt(at)!=null)&&(score<scores[at]||score==scores[at]&&confidence<=previous))return;
                if(previous>=0){rawSum-=previous;rawCount--;}
                sum+=score-scores[at];
                set(at,score,confidence,source);
                return;
            }
            at=-at-1;
            if(size==ids.length){
                int capacity=size+Math.max(1,size/2);
                ids=Arrays.copyOf(ids,capacity);
                scores=Arrays.copyOf(scores,capacity);
                if(raw!=null)raw=Arrays.copyOf(raw,capacity);
                if(fits!=null)fits=Arrays.copyOf(fits,capacity);
                if(features!=null)features=Arrays.copyOf(features,capacity);
            }
            if(at<size){
                System.arraycopy(ids,at,ids,at+1,size-at);
                System.arraycopy(scores,at,scores,at+1,size-at);
                if(raw!=null)System.arraycopy(raw,at,raw,at+1,size-at);
                if(fits!=null)System.arraycopy(fits,at,fits,at+1,size-at);
                if(features!=null)System.arraycopy(features,at,features,at+1,size-at);
            }
            ids[at]=id;
            size++;
            set(at,score,confidence,source);
            if(fit>=0||fits!=null)setFit(at,fit);
            sum+=score;
        }

        private void setFit(int at,float fit){
            if(fits==null){
                fits=new float[ids.length];
                Arrays.fill(fits,0,size,-1);
            }
            fits[at]=fit;
            if(fit>=0){fitCount++;fitSum+=fit;}
        }
        int rawCount(){return rawCount;}
        boolean hasPersonal(){return fitCount>0;}
        float fitAt(int at){return fits==null?-1:fits[at];}
        float fit(long id){
            int at=Arrays.binarySearch(ids,0,size,id);
            return at<0?-1:fitAt(at);
        }
        double fitMean(){return fitCount==0?-1:fitSum/fitCount;}
        double sortScore(){
            if(rawCount>0)return rawMean();
            return hasPersonal()?fitMean()-2:mean();
        }

        private void set(int at,int score,int confidence,Feature source){
            if(source!=null&&linkable(source)&&confidence>=0&&confidence<=255){
                rawSum+=confidence;
                rawCount++;
            }
            if(source!=primary&&features==null){
                features=new Feature[ids.length];
                Arrays.fill(features,0,size,primary);
            }
            if(features!=null)features[at]=source;
            if(raw==null&&source!=null&&linkable(source)&&confidence!=score)raw=scores.clone();
            if(raw!=null)raw[at]=(short)confidence;
            scores[at]=(short)score;
        }

        Feature featureAt(int at){return features==null?primary:features[at];}
        int rawAt(int at){
            Feature feature=featureAt(at);
            if(feature==null||!linkable(feature))return -1;
            // A ranking-only input can exceed 255. It is never a probability; in
            // particular, don't wrap it to a byte when another item is adjusted.
            int value=raw==null?scores[at]:raw[at];
            return value<0||value>255?-1:value;
        }
        String sourceAt(int at){
            Feature feature=featureAt(at);
            return feature==null?null:feature.key();
        }
        int rawScore(long id){
            int at=Arrays.binarySearch(ids,0,size,id);
            return at<0?-1:rawAt(at);
        }
        String source(long id){
            int at=Arrays.binarySearch(ids,0,size,id);
            return at<0?null:sourceAt(at);
        }

        @Override public int size(){return size;}
        long idAt(int offset){return ids[offset];}
        int scoreAt(int offset){return scores[offset];}
        double mean(){return size==0?0:(double)sum/size;}
        double rawMean(){return rawCount==0?-1:(double)rawSum/rawCount;}

        @Override public Integer get(Object key){
            if(!(key instanceof Long id))return null;
            int offset=Arrays.binarySearch(ids,0,size,id);
            return offset<0?null:(int)scores[offset];
        }

        @Override public boolean containsKey(Object key){
            return key instanceof Long id&&Arrays.binarySearch(ids,0,size,id)>=0;
        }

        @Override public Set<Map.Entry<Long,Integer>> entrySet(){
            return new AbstractSet<>(){
                @Override public int size(){return RowScores.this.size;}
                @Override public Iterator<Map.Entry<Long,Integer>> iterator(){
                    return new Iterator<>(){
                        private int offset;
                        @Override public boolean hasNext(){return offset<size;}
                        @Override public Map.Entry<Long,Integer> next(){
                            if(!hasNext())throw new NoSuchElementException();
                            int next=offset++;
                            return new SimpleImmutableEntry<>(ids[next],(int)scores[next]);
                        }
                    };
                }
            };
        }
    }

    static String rowKey(long tag,Feature feature){
        if(feature!=null&&(artist(feature)||ratingCandidate(feature)))return feature.key();
        return (feature!=null&&role(feature)?"c":"")+(tag>0?"t"+tag:"f"+feature.key);
    }
    private static void addRow(Map<String,Row> rows,long tag,Feature feature,String title,long imageId,int score){
        addRow(rows,tag,feature,title,imageId,score,score);
    }
    private static void addRow(Map<String,Row> rows,long tag,Feature feature,String title,long imageId,int score,int raw){
        String key=rowKey(tag,feature);
        Row row=rows.get(key);
        if(row==null){
            row=new Row(tag,feature,title);
            rows.put(key,row);
        }
        row.add(imageId,score,raw,feature,-1);
    }
    static final class Result {
        final List<Row> known=new ArrayList<>(),novel=new ArrayList<>(),characters=new ArrayList<>(),artists=new ArrayList<>(),ratings=new ArrayList<>();
        Map<String,Long> links=Collections.emptyMap();
        final Set<Long> referenceIds=new TreeSet<>();
        boolean accessMiss;
        int indexed;
    }
    static final int SORT_CONFIDENCE=0, SORT_NAME=1, SORT_COUNT=2;

    static void order(Result result,int mode){
        java.text.Collator names=java.text.Collator.getInstance(Locale.CHINA);names.setStrength(java.text.Collator.PRIMARY);
        Comparator<Row> name=Comparator.comparing((Row row)->row.title,names).thenComparing(row->row.title).thenComparing(Row::key);
        List<List<Row>> groups=List.of(result.known,result.novel,result.characters,result.artists,result.ratings);
        Map<Row,Double> confidence=new IdentityHashMap<>();
        if(mode!=SORT_NAME)for(List<Row> group:groups)for(Row row:group)confidence.put(row,row.scores.sortScore());
        Comparator<Row> byConfidence=Comparator.comparingDouble((Row row)->confidence.get(row)).reversed().thenComparing(name);
        Comparator<Row> order=switch(mode){
            case SORT_NAME->name;
            case SORT_COUNT->Comparator.comparingInt((Row row)->row.scores.size()).reversed().thenComparing(byConfidence);
            default->byConfidence;
        };
        for(List<Row> group:groups)group.sort(order);
    }
    static final class Profile {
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

    private record CandidateLayout(int[] general,int[] characters,int[] artists,List<Feature> ratings) {
        ScoreRow read(AssistEngine engine,byte[] raw){
            int author=artistIndex(engine,raw,artists);
            int r15=0,r16=0,r18=0;
            for(Prediction prediction:AssistRank.ratings(raw,ratings)){
                if(prediction.feature()==R16)r16=prediction.score();
                else if(prediction.feature()==R18)r18=prediction.score();
                else r15=prediction.score();
            }
            return new ScoreRow(new Profile(aboveThreshold(raw,general,61)),
                    aboveThreshold(raw,characters,engine.role),author<0?-1:pack(author,value(raw,author)),r15,r16,r18);
        }
    }

    private static final Map<AssistEngine,CandidateLayout> CANDIDATE_LAYOUTS=new EnumMap<>(AssistEngine.class);

    private static synchronized CandidateLayout candidateLayout(AssistEngine engine,List<Feature> features){
        CandidateLayout layout=CANDIDATE_LAYOUTS.get(engine);
        if(layout==null){
            layout=new CandidateLayout(
                    features.stream().filter(AssistRank::selectable).mapToInt(f->f.id).sorted().toArray(),
                    features.stream().filter(AssistRank::role).mapToInt(f->f.id).sorted().toArray(),
                    features.stream().filter(AssistRank::artist).mapToInt(f->f.id).toArray(),
                    features.stream().filter(f->f.category==9).collect(java.util.stream.Collectors.toList()));
            CANDIDATE_LAYOUTS.put(engine,layout);
        }
        return layout;
    }

    static byte[] encodeCandidates(Context context,AssistEngine engine,byte[] packed) throws IOException {
        byte[] raw=AssistStore.unpack(packed,engine.outputs);
        if(raw==null)return null;
        return encodeCandidatesFromRaw(context,engine,raw);
    }

    static byte[] encodeCandidatesFromRaw(Context context,AssistEngine engine,byte[] raw) throws IOException {
        if(raw==null||raw.length!=engine.outputs)return null;
        return candidateLayout(engine,load(context,engine)).read(engine,raw).encode();
    }

    /** Stores the scores needed before recommendation filters and the per-image candidate limit. */
    private record ScoreRow(Profile general,int[] characters,int artist,int r15,int r16,int r18) {
        private static final int HEADER=3*Integer.BYTES+3;

        byte[] encode(){
            ByteBuffer out=ByteBuffer.allocate(HEADER+Integer.BYTES*(general.top.length+characters.length));
            out.putInt(general.top.length).putInt(characters.length).putInt(artist).put((byte)r15).put((byte)r16).put((byte)r18);
            for(int packed:general.top)out.putInt(packed);
            for(int packed:characters)out.putInt(packed);
            return out.array();
        }

        static ScoreRow decode(byte[] encoded,Feature[] vocabulary,AssistEngine engine){
            if(encoded==null||encoded.length<HEADER)return null;
            ByteBuffer in=ByteBuffer.wrap(encoded);
            int generalCount=in.getInt(),roleCount=in.getInt(),artist=in.getInt();
            int r15=in.get()&255,r16=in.get()&255,r18=in.get()&255;
            if(generalCount<0||roleCount<0||(long)generalCount+roleCount>vocabulary.length
                    ||in.remaining()!=Integer.BYTES*(generalCount+roleCount)
                    ||artist!=-1&&(artist<0||featureId(artist)>=vocabulary.length
                    ||!AssistRank.artist(vocabulary[featureId(artist)])))return null;
            int[] general=decodeFeatures(in,generalCount,vocabulary,61,false);
            int[] roles=decodeFeatures(in,roleCount,vocabulary,engine.role,true);
            return general==null||roles==null?null:new ScoreRow(new Profile(general),roles,artist,r15,r16,r18);
        }

        private static int[] decodeFeatures(ByteBuffer in,int count,Feature[] vocabulary,int minimum,boolean roles){
            int[] result=new int[count];
            int previous=-1;
            for(int i=0;i<count;i++){
                int packed=in.getInt(),id=featureId(packed);
                if(id<=previous||id>=vocabulary.length||packedScore(packed)<minimum
                        ||!(roles?role(vocabulary[id]):selectable(vocabulary[id])))return null;
                result[i]=packed;
                previous=id;
            }
            return result;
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

        Profile profile(long id){
            ScoreRow row=complete?rows.get(id):null;
            return row==null?null:row.general;
        }
    }

    static Profile sampleProfile(AssistStore store,List<Feature> features,Feature[] vocabulary,
                                 byte[] candidate,byte[] fallback,long id){
        ScoreRow row=ScoreRow.decode(candidate,vocabulary,store.engine);
        if(row!=null)return row.general;
        byte[] raw=AssistStore.unpack(candidate==null?fallback:store.score(id),features.size());
        return raw==null?null:new Profile(raw,features);
    }

    static boolean nonEmpty(AssistStore store,List<Feature> features,Feature[] vocabulary,
                            byte[] candidate,byte[] fallback,long id){
        Profile profile=sampleProfile(store,features,vocabulary,candidate,fallback,id);
        return profile!=null&&profile.norm>0;
    }

    record References(List<Long> positive,List<Long> negative,boolean limited) {}
    static References references(AssistStore store,long tag,BooleanSupplier stopped)throws IOException{
        return references(store,List.of(tag),stopped).getOrDefault(tag,new References(List.of(),List.of(),false));
    }

    static Map<Long,References> references(AssistStore store,Collection<Long> tags,BooleanSupplier stopped)throws IOException{
        var vocabulary=load(store.library.appContext(),store.engine);
        Set<Long> targets=new TreeSet<>(tags);
        Map<Long,References> result=new HashMap<>();
        PersonalSamples.load(store,vocabulary,targets,targets,stopped)
                .forEach((id,pool)->result.put(id,pool.references()));
        return result;
    }
    static Map<String,Long> normalizedNames(TagDraft tags){
        Map<String,Long> currentNormalized=new HashMap<>();
        for(Models.Tag t:tags.tags.values()){
            if(t.name!=null)currentNormalized.merge(t.name.toLowerCase(Locale.ROOT),t.id,Math::min);
        }
        Map<String,Long> aliasNormalized=new HashMap<>();
        tags.names.forEach((name,id)->aliasNormalized.merge(name.toLowerCase(Locale.ROOT),id,Math::min));
        aliasNormalized.putAll(currentNormalized);
        return aliasNormalized;
    }

    // An explicit mapping takes precedence. Apply the same fallback to tag names and
    // aliases when rebuilding suggestions and when revalidating a previously staged source.
    static Long inferredTag(Map<String,Long> normalized,String source){
        boolean artist=source.startsWith("artist:"),character=source.startsWith("character:");
        String key=artist||character?source.substring(source.indexOf(':')+1):source;
        return inferredTag(normalized,key,artist,character);
    }

    /** Keep a lookup bounded by the requested model terms, even in a very large tag catalog. */
    static Set<String> lookupNames(Set<String> sources){
        Set<String> names=new HashSet<>();
        for(String source:sources){
            boolean artist=source.startsWith("artist:"),role=source.startsWith("character:");
            String raw=(artist||role?source.substring(source.indexOf(':')+1):source).toLowerCase(Locale.ROOT);
            String label=raw.replace('_',' ');
            names.add(raw);names.add(label);
            if(artist||role)for(String prefix:artist?ARTIST_PREFIXES:ROLE_PREFIXES){
                names.add(prefix+raw);names.add(prefix+label);
            }
        }
        return names;
    }

    static Long inferredTag(Map<String,Long> normalized,String key,boolean isArtist,boolean isRole){
        String rawKey=key.toLowerCase(Locale.ROOT);
        String spacedLabel=rawKey.replace('_',' ');
        Long id=normalized.get(rawKey);
        if(id==null)id=normalized.get(spacedLabel);
        if(id==null&&(isArtist||isRole)){
            for(String prefix:isArtist?ARTIST_PREFIXES:ROLE_PREFIXES){
                id=normalized.get(prefix+rawKey);
                if(id==null)id=normalized.get(prefix+spacedLabel);
                if(id!=null)break;
            }
        }
        return id;
    }

    static Map<String,Long> matched(AssistStore store,TagDraft tags,List<Feature> features){
        Map<String,Long> result=store.mappings();
        Map<String,Long> normalized=normalizedNames(tags);
        for(Feature f:features)if(linkable(f)&&!result.containsKey(f.key())){
            Long id=inferredTag(normalized,f.key,artist(f),role(f));
            if(id!=null)result.put(f.key(),id);
        }
        return result;
    }
    static Feature topArtist(AssistEngine engine,byte[] raw,List<Feature> artists){
        Feature first=null;
        int high=ARTIST_MIN-1;
        for(Feature f:artists){
            int score=value(raw,f.id);
            if(score>high){high=score;first=f;if(score==255)break;}
        }
        return first;
    }
    private static int artistIndex(AssistEngine engine,byte[] raw,int[] ids){
        int first=-1,high=ARTIST_MIN-1;
        for(int id:ids){
            int score=raw[id]&255;
            if(score>high){first=id;high=score;if(high==255)break;}
        }
        return first;
    }

    record Prediction(Feature feature,int score) {}
    private static final Comparator<Prediction> PREDICTION_ORDER=Comparator.comparingInt(Prediction::score).reversed()
            .thenComparingInt(prediction->prediction.feature().id);
    private static final int ROLE_LIMIT=3;
    static final int LINKABLE_LIMIT=LIMIT_PER_IMAGE+ROLE_LIMIT+1;
    // Bump for any change to mapping cutoffs, ranking or tie breaking.
    static final String MAPPING_VERSION="1/"+LIMIT_PER_IMAGE+"/"+ROLE_LIMIT+"/"+ARTIST_MIN;

    private static List<Prediction> ranked(List<Prediction> general,List<Prediction> roles){
        general.sort(PREDICTION_ORDER);roles.sort(PREDICTION_ORDER);
        List<Prediction> result=new ArrayList<>(LINKABLE_LIMIT);
        result.addAll(general.subList(0,Math.min(LIMIT_PER_IMAGE,general.size())));
        result.addAll(roles.subList(0,Math.min(ROLE_LIMIT,roles.size())));
        return result;
    }

    /** Apply the same cutoffs and tie order to the pre-limit cache, before any library decisions. */
    static int[] mappingCandidates(AssistEngine engine,Feature[] vocabulary,byte[] encoded){
        ScoreRow row=ScoreRow.decode(encoded,vocabulary,engine);
        if(row==null||row.artist!=-1&&packedScore(row.artist)<ARTIST_MIN)return null;
        List<Prediction> general=new ArrayList<>(),roles=new ArrayList<>();
        for(int value:row.general.top)if(packedScore(value)>=engine.general)
            general.add(new Prediction(vocabulary[featureId(value)],packedScore(value)));
        for(int value:row.characters)
            roles.add(new Prediction(vocabulary[featureId(value)],packedScore(value)));
        var selected=ranked(general,roles);
        boolean artist=engine.supportsArtists()&&row.artist!=-1;
        int[] result=new int[selected.size()+(artist?1:0)];
        for(int i=0;i<selected.size();i++){
            Prediction p=selected.get(i);
            result[i]=pack(p.feature.id,p.score);
        }
        if(artist)result[selected.size()]=row.artist;
        return result;
    }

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
        List<Prediction> result=ranked(general,roles);
        Feature author=topArtist(engine,raw,artists);
        if(author!=null)result.add(new Prediction(author,value(raw,author.id)));
        result.addAll(ratings(raw,vocabulary));
        return result;
    }
    static Result recommend(AssistStore store,List<Feature> features,List<Models.MediaItem> images,BooleanSupplier stopped){
        return recommend(store,features,images,stopped,true);
    }
    static Result recommend(AssistStore store,List<Feature> features,List<Models.MediaItem> images,BooleanSupplier stopped,boolean applyIgnores){
        List<Models.MediaItem> ordered=new ArrayList<>(images);
        ordered.sort(Comparator.comparingLong(image->image.id));
        return recommend(store,features,ordered,stopped,applyIgnores,null,null);
    }

    static Result recommend(AssistStore store,List<Feature> features,List<Models.MediaItem> images,BooleanSupplier stopped,
                            boolean applyIgnores,ScoreMemo memo,java.util.function.IntConsumer progress){
        TagDraft tags=TagDraft.load(store.library,Collections.emptyList());
        Map<String,Long> links=matched(store,tags,features);
        Set<Long> ignoredTags=new HashSet<>();Set<String> ignoredFeatures=new HashSet<>();
        if(applyIgnores)for(AssistStore.Ignore rule:store.ignores())if(rule.tag()>0)ignoredTags.add(rule.tag());else ignoredFeatures.add(rule.feature());
        Set<Long> manual=manualOnly(store,tags);
        long r15=ratingTag(tags,R15.key),r16=ratingTag(tags,R16.key),r18=ratingTag(tags,R18.key);
        List<Feature> artistFeatures=new ArrayList<>();
        Set<Long> authors=artistTags(store,tags);
        Set<Long> roles=characterTags(store);
        for(Feature f:features){
            if(role(f)){
                Long id=links.get(f.key());
                if(id!=null)roles.add(id);
            }else if(store.engine.supportsArtists()&&artist(f))artistFeatures.add(f);
        }
        for(Feature f:artistFeatures){
            Long id=links.get(f.key());
            if(id!=null&&!roles.contains(id)){manual.add(id);authors.add(id);}
        }
        Map<Long,PersonalSettings.Config> preferences=PersonalSettings.load(store);
        Set<Long> mapped=new HashSet<>(links.values());
        Set<Long> enabled=new TreeSet<>();
        for(var e:preferences.entrySet()){
            Long id=e.getKey();
            if(e.getValue().enabled()&&!ignoredTags.contains(id)&&!manual.contains(id)&&!roles.contains(id)&&tags.label(id)!=null)
                enabled.add(id);
        }
        // The historical popularity budget applies only to untouched model ranking adjustments.
        Set<Long> legacy=new LinkedHashSet<>();
        mapped.removeAll(preferences.keySet());
        mapped.removeAll(ignoredTags);
        mapped.removeAll(manual);
        mapped.removeAll(roles);
        if(!mapped.isEmpty())try(Cursor c=store.db().rawQuery("SELECT t.tag_id,COUNT(*) n FROM media_tags t JOIN media m ON m.id=t.media_id"
                +store.join()+" WHERE w.media_id IS NOT NULL AND t.confirmed=1 AND "+AutoTagStore.visible()+" GROUP BY t.tag_id ORDER BY n DESC,t.tag_id LIMIT 100",null)){
            while(c.moveToNext()){
                long id=c.getLong(0);
                if(mapped.contains(id))legacy.add(id);
            }
        }
        Feature[] byId=features.toArray(new Feature[0]);
        var pools=PersonalSamples.rankPools(store,features,enabled,legacy,stopped,memo!=null&&memo.complete?memo:null);
        var samples=pools.legacy();
        Map<String,Row> rows=new LinkedHashMap<>();Result result=new Result();result.links=links;
        PersonalRanker personal=new PersonalRanker(tags,preferences,pools.examples(),features.size(),result);
        CandidateLayout layout=candidateLayout(store.engine,features);
        boolean reused=memo!=null&&memo.complete;
        int generalThreshold=store.engine.general;

        boolean parallel=images.size()>=PARALLEL_RECOMMEND_THRESHOLD&&RANK_THREADS>1;
        byte[] raw=parallel?null:new byte[features.size()];
        PriorityQueue<Integer> top=parallel?null:new PriorityQueue<>(Comparator.comparingInt(AssistRank::packedScore));
        PriorityQueue<Integer> characters=parallel?null:new PriorityQueue<>(Comparator.comparingInt(AssistRank::packedScore)
                .thenComparingInt(AssistRank::featureId));
        java.util.zip.Inflater inflater=parallel?null:new java.util.zip.Inflater();
        PersonalRanker.Worker worker=parallel||!personal.active()?null:personal.new Worker();
        try{
            for(int offset=0;offset<images.size();offset+=AssistStore.READ_PAGE){
                if(stopped.getAsBoolean())return new Result();
                if(progress!=null)progress.accept(offset);
                List<Models.MediaItem> page=images.subList(offset,Math.min(offset+AssistStore.READ_PAGE,images.size()));
                AssistStore.RecommendationBatch batch=store.rankBatch(page,reused);
                List<AssistStore.CandidateUpdate> backfill=new ArrayList<>();
                if(!parallel||page.size()<64){
                    byte[] localRaw=raw!=null?raw:new byte[features.size()];
                    java.util.zip.Inflater localInf=inflater!=null?inflater:new java.util.zip.Inflater();
                    PriorityQueue<Integer> localTop=top!=null?top:new PriorityQueue<>(Comparator.comparingInt(AssistRank::packedScore));
                    PriorityQueue<Integer> localChars=characters!=null?characters:new PriorityQueue<>(Comparator.comparingInt(AssistRank::packedScore)
                            .thenComparingInt(AssistRank::featureId));
                    try{
                        int indexed=scorePageRange(store,page,0,page.size(),batch,reused,memo,null,
                                byId,layout,tags,links,ignoredTags,ignoredFeatures,manual,authors,roles,
                                samples,r15,r16,r18,generalThreshold,stopped,localRaw,localInf,localTop,localChars,
                                parallel&&personal.active()?personal.new Worker():worker,rows,backfill);
                        if(stopped.getAsBoolean())return new Result();
                        result.indexed+=indexed;
                    }finally{
                        if(inflater==null)localInf.end();
                    }
                }else{
                    int workers=Math.min(RANK_THREADS,Math.max(2,(page.size()+63)/64));
                    int chunk=(page.size()+workers-1)/workers;
                    List<Future<SliceResult>> futures=new ArrayList<>(workers);
                    try{
                        for(int w=0;w<workers;w++){
                            final int from=w*chunk,to=Math.min(page.size(),from+chunk);
                            if(from>=to)break;
                            futures.add(RANK_POOL.submit(()->{
                                Map<String,Row> localRows=new LinkedHashMap<>();
                                List<AssistStore.CandidateUpdate> localBackfill=new ArrayList<>();
                                List<Map.Entry<Long,ScoreRow>> localMemo=(!reused&&memo!=null)?new ArrayList<>():null;
                                byte[] wRaw=new byte[features.size()];
                                java.util.zip.Inflater wInf=new java.util.zip.Inflater();
                                PriorityQueue<Integer> wTop=new PriorityQueue<>(Comparator.comparingInt(AssistRank::packedScore));
                                PriorityQueue<Integer> wChars=new PriorityQueue<>(Comparator.comparingInt(AssistRank::packedScore)
                                        .thenComparingInt(AssistRank::featureId));
                                try{
                                    int indexed=scorePageRange(store,page,from,to,batch,reused,memo,localMemo,
                                            byId,layout,tags,links,ignoredTags,ignoredFeatures,manual,authors,roles,
                                            samples,r15,r16,r18,generalThreshold,stopped,wRaw,wInf,wTop,wChars,
                                            personal.active()?personal.new Worker():null,localRows,localBackfill);
                                    return new SliceResult(indexed,localRows,localBackfill,localMemo);
                                }finally{wInf.end();}
                            }));
                        }
                        for(Future<SliceResult> f:futures){
                            SliceResult slice;
                            try{slice=f.get();}
                            catch(InterruptedException e){Thread.currentThread().interrupt();return new Result();}
                            catch(ExecutionException e){
                                Throwable cause=e.getCause();
                                if(cause instanceof RuntimeException re)throw re;
                                throw new RuntimeException(cause);
                            }
                            if(stopped.getAsBoolean())return new Result();
                            result.indexed+=slice.indexed;
                            backfill.addAll(slice.backfill);
                            if(memo!=null&&slice.memoEntries!=null){
                                for(Map.Entry<Long,ScoreRow> me:slice.memoEntries)memo.add(me.getKey(),me.getValue());
                            }
                            for(Row local:slice.rows.values()){
                                String key=local.key();
                                Row target=rows.get(key);
                                if(target==null)rows.put(key,local);
                                else{
                                    for(int i=0;i<local.scores.size();i++){
                                        target.add(local.scores.idAt(i),local.scores.scoreAt(i),
                                                local.scores.rawAt(i),local.scores.featureAt(i),local.scores.fitAt(i));
                                    }
                                }
                            }
                        }
                    }finally{
                        for(Future<SliceResult> f:futures)f.cancel(true);
                    }
                }
                if(stopped.getAsBoolean())return new Result();
                store.fillCandidates(backfill);
            }
        }finally{if(inflater!=null)inflater.end();}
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

    private record SliceResult(int indexed,Map<String,Row> rows,List<AssistStore.CandidateUpdate> backfill,
                               List<Map.Entry<Long,ScoreRow>> memoEntries) {}

    private static int scorePageRange(
            AssistStore store,List<Models.MediaItem> page,int from,int to,
            AssistStore.RecommendationBatch batch,boolean reused,ScoreMemo memo,
            List<Map.Entry<Long,ScoreRow>> deferredMemo,
            Feature[] byId,CandidateLayout layout,TagDraft tags,Map<String,Long> links,
            Set<Long> ignoredTags,Set<String> ignoredFeatures,Set<Long> manual,
            Set<Long> authors,Set<Long> roles,Map<Long,PersonalSamples> samples,
            long r15,long r16,long r18,int generalThreshold,BooleanSupplier stopped,
            byte[] raw,java.util.zip.Inflater inflater,
            PriorityQueue<Integer> top,PriorityQueue<Integer> characters,
            PersonalRanker.Worker personal,
            Map<String,Row> rows,List<AssistStore.CandidateUpdate> backfill){
        int indexed=0;
        for(int idx=from;idx<to;idx++){
            if(stopped.getAsBoolean()||Thread.currentThread().isInterrupted())return indexed;
            Models.MediaItem image=page.get(idx);
            if(!batch.scores().containsKey(image.id))continue;
            ScoreRow scores;
            if(reused){
                scores=memo.rows.get(image.id);
                if(scores==null)continue;
            }else{
                byte[] candidate=batch.candidates().get(image.id);
                scores=ScoreRow.decode(candidate,byId,store.engine);
                if(scores==null){
                    byte[] packed=candidate==null?batch.scores().get(image.id):store.score(image.id);
                    if(!AssistStore.unpackInto(packed,raw,inflater))continue;
                    scores=layout.read(store.engine,raw);
                    backfill.add(new AssistStore.CandidateUpdate(image.id,packed,scores.encode()));
                }
                if(deferredMemo!=null)deferredMemo.add(new AbstractMap.SimpleImmutableEntry<>(image.id,scores));
                else if(memo!=null)memo.add(image.id,scores);
            }
            indexed++;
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
                PersonalSamples s=samples.get(id);
                if(s!=null&&s.positive.isEmpty()&&s.negative.isEmpty())s=null;
                float fit=s==null?0:s.fit(profile);
                int score=packedScore(packed)+(s==null?0:Math.round((fit-.35f)*48));
                if(score<generalThreshold)continue;
                addRow(rows,id,f,name,image.id,score,packedScore(packed));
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
            if(personal!=null&&!image.hidden)personal.add(rows,profile,image.id,have,excluded,stopped);
            if(scores.r18>0)addRating(rows,image.id,R18,r18,scores.r18,have,excluded,rejected,ignoredTags,ignoredFeatures);
            if(scores.r16>0)addRating(rows,image.id,R16,r16,scores.r16,have,excluded,rejected,ignoredTags,ignoredFeatures);
        if(scores.r15>0)addRating(rows,image.id,R15,r15,scores.r15,have,excluded,rejected,ignoredTags,ignoredFeatures);
        }
        return indexed;
    }

    private static int findPackedScore(int[] sortedPacked,int targetId){
        int lo=0,hi=sortedPacked.length-1;
        while(lo<=hi){
            int mid=(lo+hi)>>>1;
            int id=featureId(sortedPacked[mid]);
            if(id<targetId)lo=mid+1;
            else if(id>targetId)hi=mid-1;
            else return packedScore(sortedPacked[mid]);
        }
        return 0;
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
        if(explicit>=R18_MIN)result.add(new Prediction(R18,explicit));
        if(questionable>=R16_MIN)result.add(new Prediction(R16,questionable));
        if(result.isEmpty()&&sensitive>=R15_MIN)result.add(new Prediction(R15,sensitive));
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
        String name=tags.label(tag);if(reservedRating(name))return Collections.emptyList();
        boolean onlyArtist=artistTags(store,tags).contains(tag),onlyRole=characterTags(store).contains(tag);
        List<Feature> out=new ArrayList<>();
        for(Feature f:features)if(linkable(f)&&(!onlyArtist||artist(f))&&(!onlyRole||role(f))&&mapped.getOrDefault(f.key(),0L)==tag)out.add(f);
        return out;
    }
    record Backfill(LinkedHashMap<Long,Integer> scores,int examples) {}
    static Backfill backfill(AssistStore store,List<Feature> features,LibraryQuery scope,long tag,
            List<Long> exampleIds,Set<Long> hidden,BooleanSupplier stopped){
        return backfill(store,features,scope,tag,exampleIds,hidden,stopped,false);
    }
    static Backfill backfill(AssistStore store,List<Feature> features,LibraryQuery scope,long tag,
            List<Long> exampleIds,Set<Long> hidden,BooleanSupplier stopped,boolean useSamples){
        TagDraft draft=TagDraft.load(store.library,Collections.emptyList());
        if(reservedRating(draft.label(tag)))return new Backfill(new LinkedHashMap<>(),0);
        List<Feature> match=featuresFor(store,features,tag);
        Set<Long> knownArtists=artistTags(store,draft);
        boolean artistTag=knownArtists.contains(tag)||match.stream().anyMatch(AssistRank::artist);
        if(artistTag){match=new ArrayList<>(match);match.removeIf(f->!artist(f));}
        boolean ordinary=!artistTag&&!characterTags(store).contains(tag)&&match.stream().noneMatch(AssistRank::role);
        if(ordinary&&!exampleIds.isEmpty())match=Collections.emptyList();
        if(!ordinary&&match.isEmpty())return new Backfill(new LinkedHashMap<>(),0);
        var config=PersonalSettings.load(store).get(tag);
        float threshold=config==null?.60f:config.threshold();
        PersonalSamples samples=new PersonalSamples();
        Feature[] vocabulary=features.toArray(new Feature[0]);
        if(ordinary&&(match.isEmpty()||useSamples||config!=null&&config.enabled())){
            if(exampleIds.isEmpty()){
                var loaded=PersonalSamples.load(store,features,List.of(tag),Set.of(tag),stopped);
                if(stopped.getAsBoolean())return new Backfill(new LinkedHashMap<>(),0);
                samples=loaded.getOrDefault(tag,samples);
            }else{
                var allowed=PersonalSamples.readable(store,new MappingReadAccess(store.library.appContext()),exampleIds);
                for(long id:new LinkedHashSet<>(exampleIds)){
                    if(!allowed.contains(id))continue;
                    byte[] raw=AssistStore.unpack(store.score(id),features.size());
                    if(raw==null)continue;
                    Profile candidate=new Profile(raw,features);
                    if(candidate.norm>0&&samples.positive.stream().noneMatch(p->candidate.similarity(p)>.97f))
                        samples.positive.add(candidate);
                }
                if(!samples.positive.isEmpty())PersonalSamples.loadNegatives(store,features,tag,samples,stopped);
            }
        }
        if(match.isEmpty()&&samples.positive.isEmpty())return new Backfill(new LinkedHashMap<>(),0);
        Set<Long> skip=new HashSet<>(hidden);skip.addAll(exampleIds);
        if(artistTag&&!knownArtists.isEmpty()){
            List<Long> artistIds=new ArrayList<>(knownArtists);
            for(int offset=0;offset<artistIds.size();offset+=AssistStore.READ_PAGE){
                List<Long> part=artistIds.subList(offset,Math.min(offset+AssistStore.READ_PAGE,artistIds.size()));
                String[] args=part.stream().map(String::valueOf).toArray(String[]::new);
                try(Cursor rows=store.db().rawQuery("SELECT DISTINCT media_id FROM media_tags WHERE tag_id IN("
                        +BulkMetadataEdit.marks(args.length)+")",args)){
                    while(rows.moveToNext())skip.add(rows.getLong(0));
                }
            }
        }
        SmartRule.Sql where=store.index.scope(scope);
        String sql="SELECT m.id,c.payload,"+AssistStore.MISSING_CANDIDATE_SCORE+",m.hidden"
                +" FROM media m"+store.join()+store.candidateJoin()
                +" WHERE "+where.where+" AND w.media_id IS NOT NULL"
                +" AND NOT EXISTS(SELECT 1 FROM media_tags t WHERE t.media_id=m.id AND t.tag_id=?)"
                +" AND NOT EXISTS(SELECT 1 FROM autotag_excluded x WHERE x.media_id=m.id AND x.tag_id=?)";
        Comparator<Map.Entry<Long,Integer>> order=Map.Entry.<Long,Integer>comparingByValue().thenComparingLong(Map.Entry::getKey);
        PriorityQueue<Map.Entry<Long,Integer>> best=new PriorityQueue<>(order);
        Map<String,Set<Long>> rejected=new HashMap<>();
        for(Feature f:match)try(Cursor c=store.db().rawQuery("SELECT media_id FROM assist_rejected WHERE feature=?",new String[]{f.key()})){
            Set<Long> rows=new HashSet<>();while(c.moveToNext())rows.add(c.getLong(0));rejected.put(f.key(),rows);
        }
        CandidateLayout layout=candidateLayout(store.engine,features);
        byte[] raw=new byte[features.size()];
        java.util.zip.Inflater inflater=new java.util.zip.Inflater();
        try(Cursor c=store.db().rawQuery(sql,AutoTagStore.args(where,tag,tag))){
            while(c.moveToNext()&&!stopped.getAsBoolean()){
                long id=c.getLong(0);if(skip.contains(id))continue;
                byte[] candidate=c.getBlob(1);
                ScoreRow scores=ScoreRow.decode(candidate,vocabulary,store.engine);
                if(scores==null){
                    byte[] packed=candidate==null?c.getBlob(2):store.score(id);
                    if(!AssistStore.unpackInto(packed,raw,inflater))continue;
                    scores=layout.read(store.engine,raw);
                }
                int score=0;
                for(Feature f:match){
                    if(rejected.get(f.key()).contains(id))continue;
                    int v;
                    if(artist(f)){
                        v=(scores.artist>=0&&featureId(scores.artist)==f.id)?packedScore(scores.artist):0;
                    }else if(role(f)){
                        v=findPackedScore(scores.characters,f.id);
                    }else{
                        v=findPackedScore(scores.general.top,f.id);
                        if(v<store.engine.general)v=0;
                    }
                    if(v>score)score=v;
                }
                if(!samples.positive.isEmpty()&&c.getInt(3)==0){
                    float fit=samples.match(scores.general,samples.positive.size()==1?.56f:threshold,null,0);
                    if(fit>=0)score=Math.max(score,Math.round(fit*205));
                }
                if(score>0){best.add(new AbstractMap.SimpleImmutableEntry<>(id,score));if(best.size()>AutoTagStore.RESULT_LIMIT)best.poll();}
            }
        }finally{inflater.end();}
        LinkedHashMap<Long,Integer> out=new LinkedHashMap<>();
        best.stream().sorted(order.reversed()).forEach(e->out.put(e.getKey(),e.getValue()));return new Backfill(out,samples.positive.size());
    }
}
