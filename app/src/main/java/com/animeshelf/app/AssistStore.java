package com.animeshelf.app;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.zip.*;

/** Local model scores and review history. Only an explicit confirmation reaches media_tags. */
public final class AssistStore {
    static final int READ_PAGE=512;
    private static final int CANDIDATE_FORMAT=2;
    static final String MISSING_CANDIDATE_SCORE="CASE WHEN c.media_id IS NULL THEN w.scores END";
    final AppDatabase library;
    final AutoTagStore index;
    final AssistEngine engine;
    AssistStore(AppDatabase library){this(library,AssistEngine.HARUKA);}
    AssistStore(AppDatabase library,AssistEngine engine){this.library=library;this.engine=engine;index=new AutoTagStore(library);}
    static String revision(AssistEngine engine){
        return "w.media_id=m.id AND w.model='"+engine.id+"' AND m.uri=w.uri"
                +" AND COALESCE(m.size,0)=w.bytes AND COALESCE(m.date_modified,0)=w.modified"
                +" AND COALESCE(m.width,0)=w.width AND COALESCE(m.height,0)=w.height AND (m.hash IS NULL OR w.digest=m.hash)";
    }
    static String cached(AssistEngine engine){
        return "EXISTS(SELECT 1 FROM "+engine.table+" w WHERE "+revision(engine)+")";
    }
    static final String ANY_CACHED=Arrays.stream(AssistEngine.values()).map(AssistStore::cached)
            .collect(java.util.stream.Collectors.joining(" OR "));

    static boolean hasScoresAt(SQLiteDatabase db,long id,String uri){
        for(AssistEngine engine:AssistEngine.values()){
            try(Cursor rows=db.rawQuery("SELECT 1 FROM "+engine.table+" WHERE media_id=? AND model=? AND uri=?",
                    new String[]{""+id,engine.id,uri})){
                if(rows.moveToFirst())return true;
            }
        }
        return false;
    }

    /** Called inside the verified trash/restore commit. No model work or score blob reads. */
    public static void relocateTrashScores(SQLiteDatabase db,Models.MediaItem from,Models.MediaItem to,
                                    long sourceModified,String digest,String legacyUri){
        for(AssistEngine engine:AssistEngine.values()){
            if(legacyUri!=null&&!legacyUri.equals(from.uri)&&legacyUri.equals(to.uri)){
                // Check scores at the original address before moving verified scores there.
                db.execSQL("DELETE FROM "+engine.table+" WHERE media_id=? AND model=? AND uri=?"
                                +" AND (? IS NULL OR digest IS NULL OR digest<>? OR bytes<>? OR width<>? OR height<>?)",
                        new Object[]{from.id,engine.id,legacyUri,digest,digest,to.size,to.width,to.height});
            }
            db.execSQL("UPDATE "+engine.table+" SET uri=?,modified=? WHERE media_id=? AND model=?"
                            +" AND bytes=? AND width=? AND height=? AND ("
                            +"(uri=? AND ((? IS NULL AND modified=?) OR digest=?)) OR (uri=? AND digest=?))",
                    new Object[]{to.uri,to.dateModified,from.id,engine.id,to.size,to.width,to.height,
                            from.uri,digest,sourceModified,digest,legacyUri,digest});
        }
    }
    String join(){return " LEFT JOIN "+engine.table+" w ON "+revision(engine);}
    String candidateJoin(){
        return " LEFT JOIN "+candidateTable(engine)+" c ON c.media_id=w.media_id AND c.format="+CANDIDATE_FORMAT;
    }
    SQLiteDatabase db(){return library.getWritableDatabase();}
    static void installScores(SQLiteDatabase db){
        for(AssistEngine engine:AssistEngine.values()){
            db.execSQL("CREATE TABLE IF NOT EXISTS "+engine.table+"(media_id INTEGER PRIMARY KEY REFERENCES media(id) ON DELETE CASCADE,"
                    +"model TEXT NOT NULL,uri TEXT NOT NULL,bytes INTEGER NOT NULL,modified INTEGER NOT NULL,width INTEGER NOT NULL,height INTEGER NOT NULL,digest TEXT,scores BLOB NOT NULL)");
            db.execSQL("CREATE INDEX IF NOT EXISTS "+engine.table+"_digest ON "+engine.table+"(model,digest)");
            db.execSQL("CREATE INDEX IF NOT EXISTS "+engine.table+"_restore ON "+engine.table
                    +"(media_id) WHERE uri='"+ModelRecommendationArchive.PENDING+"'");
        }
    }
    private static String candidateTable(AssistEngine engine){return engine.table+"_candidates";}

    static void installCandidates(SQLiteDatabase db){
        for(AssistEngine engine:AssistEngine.values()){
            String table=candidateTable(engine);
            db.execSQL("CREATE TABLE IF NOT EXISTS "+table+"(media_id INTEGER PRIMARY KEY REFERENCES "
                    +engine.table+"(media_id) ON DELETE CASCADE,format INTEGER NOT NULL,payload BLOB NOT NULL)");
            db.execSQL("CREATE TRIGGER IF NOT EXISTS "+table+"_invalidate AFTER UPDATE OF scores,model ON "
                    +engine.table+" WHEN OLD.scores IS NOT NEW.scores OR OLD.model IS NOT NEW.model BEGIN "
                    +" DELETE FROM "+table+" WHERE media_id=NEW.media_id; END");
        }
    }

    static void install(SQLiteDatabase db){
        installScores(db);
        installCandidates(db);
        db.execSQL("CREATE TABLE IF NOT EXISTS assist_mapping(feature TEXT PRIMARY KEY,tag_id INTEGER NOT NULL REFERENCES tags(id) ON DELETE CASCADE)");
        db.execSQL("CREATE INDEX IF NOT EXISTS assist_mapping_tag ON assist_mapping(tag_id)");
        PersonalSettings.install(db);
        db.execSQL("CREATE TABLE IF NOT EXISTS assist_rejected(feature TEXT NOT NULL,media_id INTEGER NOT NULL REFERENCES media(id) ON DELETE CASCADE,PRIMARY KEY(feature,media_id))");
        db.execSQL("CREATE INDEX IF NOT EXISTS assist_rejected_media ON assist_rejected(media_id)");
        db.execSQL("CREATE TABLE IF NOT EXISTS assist_ignore_tags(tag_id INTEGER PRIMARY KEY REFERENCES tags(id) ON DELETE CASCADE)");
        db.execSQL("CREATE TABLE IF NOT EXISTS assist_ignore_features(feature TEXT PRIMARY KEY NOT NULL,label TEXT NOT NULL)");
        migrateRatings(db);
        db.execSQL("DROP TABLE IF EXISTS assist_scores");
        db.execSQL("CREATE TABLE IF NOT EXISTS assist_batch(id INTEGER PRIMARY KEY AUTOINCREMENT)");
        db.execSQL("CREATE TABLE IF NOT EXISTS assist_review_batches(batch_id INTEGER PRIMARY KEY REFERENCES assist_batch(id) ON DELETE CASCADE,session TEXT NOT NULL,ordinal INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS assist_review_session ON assist_review_batches(session,batch_id)");
        db.execSQL("CREATE TABLE IF NOT EXISTS assist_added(batch_id INTEGER NOT NULL REFERENCES assist_batch(id) ON DELETE CASCADE,media_id INTEGER NOT NULL,tag_id INTEGER NOT NULL,PRIMARY KEY(batch_id,media_id,tag_id),FOREIGN KEY(media_id,tag_id) REFERENCES media_tags(media_id,tag_id) ON DELETE CASCADE)");
        db.execSQL("CREATE INDEX IF NOT EXISTS assist_added_relation ON assist_added(media_id,tag_id)");
        ModelUndo.RECOMMENDATION.install(db);
    }
    private static boolean hasTable(SQLiteDatabase db,String name){
        try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",new String[]{name})){return c.moveToFirst();}
    }
    private static final String NORMAL_RATING="upper(replace(replace(trim(name),'-',''),' ',''))";
    private static long ensureRatingTag(SQLiteDatabase db,String level){
        try(Cursor c=db.rawQuery("SELECT id FROM tags WHERE "+NORMAL_RATING+"=? ORDER BY (name=?) DESC,id LIMIT 1",new String[]{level,level})){
            if(c.moveToFirst())return c.getLong(0);
        }
        ContentValues values=new ContentValues();values.put("name",level);values.put("created_at",System.currentTimeMillis());
        values.put("color",TagColors.hex(TagColors.randomColor()));return db.insertOrThrow("tags",null,values);
    }
    private static void groupRating(SQLiteDatabase db,long tag){
        db.execSQL("INSERT OR IGNORE INTO tag_groups(name) VALUES('分级')");
        db.execSQL("INSERT OR IGNORE INTO tag_group_items(group_id,tag_id) SELECT id,? FROM tag_groups WHERE name='分级'",new Object[]{tag});
        TagCatalogCache.invalidate();
    }
    private static void migrateRatings(SQLiteDatabase db){
        boolean current=hasTable(db,"assist_media_rating"),old=hasTable(db,"assist_rating")&&hasTable(db,"assist_scores");
        if(!current&&!old)return;
        db.beginTransactionNonExclusive();try{
            // Only explicit confirmations for the same file were kept in these tables.
            if(current)migrateRatings(db,"assist_media_rating w","w.");
            if(old)migrateRatings(db,"assist_scores w JOIN assist_rating a ON a.media_id=w.media_id","a.");
            db.execSQL("DROP TABLE IF EXISTS assist_media_rating");db.execSQL("DROP TABLE IF EXISTS assist_rating");
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    private static void migrateRatings(SQLiteDatabase db,String from,String prefix){
        String select="SELECT m.id FROM "+from+" JOIN media m ON m.id=w.media_id AND m.uri=w.uri"
                +" AND COALESCE(m.size,0)=w.bytes AND COALESCE(m.date_modified,0)=w.modified"
                +" AND COALESCE(m.width,0)=w.width AND COALESCE(m.height,0)=w.height WHERE "+prefix+"rating=?";
        for(String level:List.of("R18","R16","R15")){
            try(Cursor c=db.rawQuery(select+" LIMIT 1",new String[]{level})){if(!c.moveToFirst())continue;}
            long tag=ensureRatingTag(db,level);groupRating(db,tag);
            db.execSQL("INSERT OR IGNORE INTO media_tags(media_id,tag_id,source,confidence,confirmed) SELECT candidate.id,?,'MANUAL',1,1 FROM ("
                    +select+") candidate",new Object[]{tag,level});
        }
    }
    public static byte[] pack(byte[] data){
        Deflater deflater=new Deflater(Deflater.BEST_SPEED);
        try{
            deflater.setInput(data);deflater.finish();
            byte[] out=new byte[data.length+96];int n=deflater.deflate(out,1,out.length-1);
            if(!deflater.finished()||n>=data.length){out=new byte[data.length+1];System.arraycopy(data,0,out,1,data.length);return out;}
            out[0]=1;return Arrays.copyOf(out,n+1);
        }finally{deflater.end();}
    }
    public static byte[] unpack(byte[] data,int length){
        if(data==null||data.length<2)return null;
        if(data[0]==0)return data.length==length+1?Arrays.copyOfRange(data,1,data.length):null;
        if(data[0]!=1)return null;
        Inflater inflater=new Inflater();
        byte[] raw=new byte[length];
        try{return unpackInto(data,raw,inflater)?raw:null;}
        finally{inflater.end();}
    }

    static boolean unpackInto(byte[] data,byte[] raw,Inflater inflater){
        if(data==null||data.length<2)return false;
        if(data[0]==0){
            if(data.length!=raw.length+1)return false;
            System.arraycopy(data,1,raw,0,raw.length);
            return true;
        }
        if(data[0]!=1)return false;
        try{
            inflater.reset();
            inflater.setInput(data,1,data.length-1);
            return inflater.inflate(raw)==raw.length&&inflater.finished();
        }catch(DataFormatException error){return false;}
    }
    record CacheEntry(Models.MediaItem item,String digest,byte[] packed,byte[] candidate) {}
    record DigestCache(byte[] scores,byte[] candidate) {}

    boolean cache(Models.MediaItem item,String digest,byte[] packed,String token){
        return cache(item,digest,packed,null,token);
    }

    boolean cache(Models.MediaItem item,String digest,byte[] packed,byte[] candidate,String token){
        boolean[] saved=cacheBatch(Collections.singletonList(new CacheEntry(item,digest,packed,candidate)),token);
        return saved.length==1&&saved[0];
    }

    boolean[] cacheBatch(List<CacheEntry> entries,String token){
        if(entries==null||entries.isEmpty())return new boolean[0];
        boolean[] saved=new boolean[entries.size()];
        byte[][] candidates=new byte[entries.size()][];
        for(int i=0;i<entries.size();i++){
            CacheEntry entry=entries.get(i);
            byte[] cand=entry.candidate();
            if(cand==null&&entry.packed()!=null){
                try{cand=AssistRank.encodeCandidates(library.appContext(),engine,entry.packed());}
                catch(java.io.IOException error){android.util.Log.w("AssistRecommendations","Could not prepare candidate vocabulary",error);}
            }
            candidates[i]=cand;
        }
        SQLiteDatabase sql=db();sql.beginTransactionNonExclusive();
        try{
            AutoTagStore.Scan scan=attempt(token);
            if(scan==null||!"RUNNING".equals(scan.state))return saved;
            List<Long> ids=new ArrayList<>(entries.size());
            for(CacheEntry e:entries)if(e.item()!=null&&e.packed()!=null)ids.add(e.item().id);
            var versions=index.versions(ids);
            try(SQLiteStatement upsertScore=sql.compileStatement(
                    "INSERT OR REPLACE INTO "+engine.table
                            +"(media_id,model,uri,bytes,modified,width,height,digest,scores) VALUES(?,?,?,?,?,?,?,?,?)");
                SQLiteStatement upsertCandidate=sql.compileStatement(
                        "INSERT OR REPLACE INTO "+candidateTable(engine)+"(media_id,format,payload) VALUES(?,?,?)")){
                for(int i=0;i<entries.size();i++){
                    CacheEntry entry=entries.get(i);
                    Models.MediaItem item=entry.item();
                    AutoTagStore.Version revision=item==null?null:versions.get(item.id);
                    if(revision==null||entry.packed()==null||!revision.canCache(item,entry.digest()))continue;
                    upsertScore.clearBindings();
                    upsertScore.bindLong(1,item.id);
                    upsertScore.bindString(2,engine.id);
                    upsertScore.bindString(3,item.uri);
                    upsertScore.bindLong(4,item.size);
                    upsertScore.bindLong(5,item.dateModified);
                    upsertScore.bindLong(6,item.width);
                    upsertScore.bindLong(7,item.height);
                    if(entry.digest()==null)upsertScore.bindNull(8);else upsertScore.bindString(8,entry.digest());
                    upsertScore.bindBlob(9,entry.packed());
                    upsertScore.executeInsert();
                    if(candidates[i]!=null){
                        upsertCandidate.clearBindings();
                        upsertCandidate.bindLong(1,item.id);
                        upsertCandidate.bindLong(2,CANDIDATE_FORMAT);
                        upsertCandidate.bindBlob(3,candidates[i]);
                        upsertCandidate.executeInsert();
                    }
                    saved[i]=true;
                }
            }
            sql.setTransactionSuccessful();
            return saved;
        }finally{sql.endTransaction();}
    }

    byte[] digest(String digest){
        DigestCache hit=digestWithCandidate(digest);
        return hit==null?null:hit.scores();
    }

    DigestCache digestWithCandidate(String digest){
        try(Cursor c=db().rawQuery("SELECT w.scores,c.payload FROM "+engine.table+" w"
                +candidateJoin()+" WHERE w.model=? AND w.digest=? LIMIT 1",new String[]{engine.id,digest})){
            return c.moveToFirst()?new DigestCache(c.getBlob(0),c.isNull(1)?null:c.getBlob(1)):null;
        }
    }
    byte[] score(long id){
        try(Cursor c=db().rawQuery("SELECT w.scores FROM media m"+join()+" WHERE m.id=? AND "+AutoTagStore.visible(),new String[]{""+id})){
            return c.moveToFirst()?c.getBlob(0):null;
        }
    }
    Map<Long,byte[]> scores(Collection<Long> ids){
        Map<Long,byte[]> result=new HashMap<>();
        if(ids==null||ids.isEmpty())return result;
        List<Long> unique=new ArrayList<>(new LinkedHashSet<>(ids));
        for(int offset=0;offset<unique.size();offset+=READ_PAGE){
            List<Long> part=unique.subList(offset,Math.min(offset+READ_PAGE,unique.size()));
            String[] args=part.stream().map(String::valueOf).toArray(String[]::new);
            try(Cursor rows=db().rawQuery("SELECT m.id,w.scores FROM media m"+join()+" WHERE "+AutoTagStore.visible()
                    +" AND w.media_id IS NOT NULL AND m.id IN("+BulkMetadataEdit.marks(args.length)+")",args)){
                while(rows.moveToNext())result.put(rows.getLong(0),rows.getBlob(1));
            }
        }
        return result;
    }
    record RecommendationBatch(Map<Long,byte[]> scores,Map<Long,byte[]> candidates,Map<Long,Set<Long>> tags,
                               Map<Long,Set<Long>> excluded,Map<Long,Set<String>> rejected) {}

    RecommendationBatch recommendationBatch(List<Models.MediaItem> media){
        return recommendationBatch(media,true,false);
    }

    RecommendationBatch rankBatch(List<Models.MediaItem> media,boolean memoHit){
        return recommendationBatch(media,!memoHit,!memoHit);
    }

    private RecommendationBatch recommendationBatch(List<Models.MediaItem> media,boolean includeScores,boolean useIndex){
        if(media==null||media.isEmpty())return new RecommendationBatch(Map.of(),Map.of(),Map.of(),Map.of(),Map.of());
        Map<Long,byte[]> scores=new HashMap<>(),candidates=new HashMap<>();
        String columns="m.id";
        String from=join();
        if(useIndex){
            columns+=","+MISSING_CANDIDATE_SCORE+",c.payload";
            from+=candidateJoin();
        }else if(includeScores)columns+=",w.scores";
        Map<Long,Set<Long>> tags=new HashMap<>(),excluded=new HashMap<>();
        Map<Long,Set<String>> rejected=new HashMap<>();
        for(int offset=0;offset<media.size();offset+=READ_PAGE){
            List<Models.MediaItem> part=media.subList(offset,Math.min(offset+READ_PAGE,media.size()));
            String[] args=part.stream().map(item->String.valueOf(item.id)).toArray(String[]::new);
            List<Long> found=new ArrayList<>();
            try(Cursor rows=db().rawQuery("SELECT "+columns+" FROM media m"+from+" WHERE "+AutoTagStore.visible()
                    +" AND w.media_id IS NOT NULL AND m.id IN("+BulkMetadataEdit.marks(args.length)+")",args)){
                while(rows.moveToNext()){
                    long id=rows.getLong(0);
                    scores.put(id,includeScores?rows.getBlob(1):null);
                    if(useIndex&&!rows.isNull(2))candidates.put(id,rows.getBlob(2));
                    found.add(id);
                }
            }
            if(found.isEmpty())continue;
            String[] foundArgs=found.stream().map(String::valueOf).toArray(String[]::new);
            String in=" WHERE media_id IN("+BulkMetadataEdit.marks(foundArgs.length)+")";
            tags.putAll(relations("media_tags","tag_id",in,foundArgs,rows->rows.getLong(1)));
            excluded.putAll(relations("autotag_excluded","tag_id",in,foundArgs,rows->rows.getLong(1)));
            rejected.putAll(relations("assist_rejected","feature",in,foundArgs,rows->rows.getString(1)));
        }
        return new RecommendationBatch(scores,candidates,tags,excluded,rejected);
    }

    record CandidateUpdate(long id,byte[] source,byte[] payload) {}

    void fillCandidates(List<CandidateUpdate> updates){
        if(updates.isEmpty())return;
        SQLiteDatabase sql=db();
        try{
            sql.beginTransactionNonExclusive();
            try(SQLiteStatement insert=sql.compileStatement("INSERT OR REPLACE INTO "+candidateTable(engine)
                    +"(media_id,format,payload) SELECT media_id,?,? FROM "+engine.table
                    +" WHERE media_id=? AND model=? AND scores=?")){
                for(CandidateUpdate item:updates){
                    insert.bindLong(1,CANDIDATE_FORMAT);
                    insert.bindBlob(2,item.payload());
                    insert.bindLong(3,item.id());
                    insert.bindString(4,engine.id);
                    insert.bindBlob(5,item.source());
                    insert.executeInsert();
                }
                sql.setTransactionSuccessful();
            }finally{sql.endTransaction();}
        }catch(android.database.sqlite.SQLiteFullException|android.database.sqlite.SQLiteDiskIOException error){
            android.util.Log.w("AssistRecommendations","Could not store candidate index page",error);
        }
    }

    <T> Map<Long,Set<T>> relations(String table,String column,String where,String[] args,
                                         java.util.function.Function<Cursor,T> read){
        Map<Long,Set<T>> result=new HashMap<>();
        try(Cursor rows=db().rawQuery("SELECT media_id,"+column+" FROM "+table+where,args)){
            while(rows.moveToNext())result.computeIfAbsent(rows.getLong(0),id->new HashSet<>()).add(read.apply(rows));
        }
        return result;
    }

    // The explicit details panel also works in trash. Only recommendations and writes require live media.
    byte[] cachedScore(long id){
        try(Cursor c=library.getReadableDatabase().rawQuery("SELECT w.scores FROM "+engine.table+" w JOIN media m ON "+revision(engine)
                +" WHERE m.id=? AND m.is_video=0"+com.animeshelf.app.hidden.HiddenSql.visibilityClause("m","all")
                +com.animeshelf.app.hidden.HiddenSql.notPending("m"),new String[]{""+id})){
            return c.moveToFirst()?c.getBlob(0):null;
        }
    }
    int[] counts(LibraryQuery q){
        SmartRule.Sql s=index.scope(q);
        try(Cursor c=db().rawQuery("SELECT COUNT(*),COUNT(w.media_id) FROM media m"+join()+" WHERE "+s.where,AutoTagStore.args(s))){
            c.moveToFirst();return new int[]{c.getInt(0),c.getInt(1)};
        }
    }
    int[] counts(List<Long> ids){
        int[] result=new int[2];
        if(ids==null||ids.isEmpty())return result;
        for(int i=0;i<ids.size();i+=READ_PAGE){
            List<Long> part=ids.subList(i,Math.min(i+READ_PAGE,ids.size()));
            try(Cursor c=db().rawQuery("SELECT COUNT(*),COUNT(w.media_id) FROM media m"+join()+" WHERE "+AutoTagStore.visible()
                    +" AND m.id IN("+BulkMetadataEdit.marks(part.size())+")",part.stream().map(String::valueOf).toArray(String[]::new))){
                c.moveToFirst();result[0]+=c.getInt(0);result[1]+=c.getInt(1);
            }
        }return result;
    }
    List<Models.MediaItem> missing(List<Long> ids){
        List<Models.MediaItem> result=new ArrayList<>();
        if(ids==null||ids.isEmpty())return result;
        for(int i=0;i<ids.size();i+=READ_PAGE){
            List<Long> part=ids.subList(i,Math.min(i+READ_PAGE,ids.size()));
            result.addAll(library.rawMedia("SELECT m.* FROM media m"+join()+" WHERE "+AutoTagStore.visible()
                            +" AND w.media_id IS NULL AND m.id IN("+BulkMetadataEdit.marks(part.size())+")",
                    part.stream().map(String::valueOf).toArray(String[]::new)));
        }
        return result;
    }
    List<Models.MediaItem> missing(LibraryQuery q,long after,long ceiling){
        SmartRule.Sql s=index.scope(q);
        return library.rawMedia("SELECT m.* FROM media m"+join()+" WHERE "+s.where+" AND w.scores IS NULL AND m.id>? AND m.id<=? ORDER BY m.id LIMIT 48",AutoTagStore.args(s,after,ceiling));
    }
    Map<String,Long> mappings(){
        Map<String,Long> map=new HashMap<>();
        try(Cursor c=db().rawQuery("SELECT feature,tag_id FROM assist_mapping",null)){while(c.moveToNext())map.put(c.getString(0),c.getLong(1));}
        return map;
    }
    void map(String feature,long tag){
        db().execSQL("INSERT OR REPLACE INTO assist_mapping(feature,tag_id) VALUES(?,?)",new Object[]{feature,tag});
    }
    void unmapFeature(String feature){db().delete("assist_mapping","feature=?",new String[]{feature});}
    void link(String feature,long tag){
        Models.Tag destination=library.getTag(tag);if(destination==null)throw new IllegalArgumentException("标签已不存在");
        boolean artist=feature.startsWith("artist:");TagDraft draft=TagDraft.load(library,List.of());
        if(AssistRank.reservedRating(destination.name)||artist&&AssistRank.characterTags(this).contains(tag)
                ||!artist&&AssistRank.artistTags(this,draft).contains(tag))throw new IllegalArgumentException("请关联同类的图库标签");
        map(feature,tag);
    }
    record CreatedTag(Models.Tag tag,boolean created) {}
    CreatedTag createLinkedTag(String feature,String name){
        SQLiteDatabase sql=db();sql.beginTransactionNonExclusive();try{
            Long existing=TagDraft.load(library,List.of()).names.get(name.trim());
            long tag=existing==null?library.createTag(name):existing;link(feature,tag);
            if(feature.startsWith("artist:")||feature.startsWith("character:")){
                TagGroups groups=new TagGroups(library);groups.add(groups.create(feature.startsWith("artist:")?"画师":"角色"),tag);
            }
            sql.setTransactionSuccessful();return new CreatedTag(library.getTag(tag),existing==null);
        }finally{sql.endTransaction();}
    }
    record ReviewImages(List<Models.MediaItem> eligible,Set<Long> tagged) {}

    ReviewImages reviewImages(List<Models.MediaItem> candidates,long tag,String feature,java.util.function.IntConsumer progress){
        List<Models.MediaItem> eligible=new ArrayList<>();
        Set<Long> tagged=new HashSet<>();
        String reject=feature==null?"":" AND NOT EXISTS(SELECT 1 FROM assist_rejected r WHERE r.media_id=m.id AND r.feature=?)";
        for(int offset=0;offset<candidates.size();offset+=READ_PAGE){
            List<Models.MediaItem> page=candidates.subList(offset,Math.min(offset+READ_PAGE,candidates.size()));
            List<String> args=new ArrayList<>();
            args.add(Long.toString(tag));
            args.add(Long.toString(tag));
            if(feature!=null)args.add(feature);
            for(Models.MediaItem image:page)args.add(Long.toString(image.id));
            Map<Long,AutoTagStore.Version> accepted=new HashMap<>();
            try(Cursor rows=db().rawQuery("SELECT "+AutoTagStore.VERSION_COLUMNS+
                    ",EXISTS(SELECT 1 FROM media_tags t WHERE t.media_id=m.id AND t.tag_id=?)"
                    +" FROM media m WHERE "+AutoTagStore.visible()
                    +" AND NOT EXISTS(SELECT 1 FROM autotag_excluded e WHERE e.media_id=m.id AND e.tag_id=?)"
                    +reject+" AND m.id IN("+BulkMetadataEdit.marks(page.size())+")",args.toArray(new String[0]))){
                while(rows.moveToNext()){
                    long id=rows.getLong(0);
                    accepted.put(id,AutoTagStore.Version.read(rows));
                    if(rows.getInt(7)!=0)tagged.add(id);
                }
            }
            for(Models.MediaItem image:page){
                var version=accepted.get(image.id);
                if(version!=null&&version.matches(image))eligible.add(image);
                else tagged.remove(image.id);
            }
            progress.accept(offset+page.size());
        }
        return new ReviewImages(eligible,tagged);
    }

    record Rejection(long tag,String feature,String title,List<Models.MediaItem> images) {}
    List<Rejection> rejections(List<Models.MediaItem> media,List<AssistRank.Feature> vocabulary){
        Map<Long,Models.MediaItem> images=new LinkedHashMap<>();for(Models.MediaItem image:media)images.put(image.id,image);
        Map<String,String> labels=new HashMap<>();
        Map<String,Rejection> grouped=new LinkedHashMap<>();List<Long> ids=new ArrayList<>(images.keySet());
        for(int offset=0;offset<ids.size();offset+=READ_PAGE){
            List<Long> part=ids.subList(offset,Math.min(offset+READ_PAGE,ids.size()));String marks=BulkMetadataEdit.marks(part.size());
            String[] args=part.stream().map(String::valueOf).toArray(String[]::new);
            try(Cursor rows=db().rawQuery("SELECT feature,media_id FROM assist_rejected WHERE media_id IN("+marks+")",args)){
                while(rows.moveToNext()){
                    if(labels.isEmpty()){
                        for(AssistRank.Feature feature:vocabulary)labels.put(feature.key(),feature.label);
                        labels.put("rating:R15","R15");labels.put("rating:R16","R16");labels.put("rating:R18","R18");
                    }
                    String feature=rows.getString(0);
                    grouped.computeIfAbsent("f"+feature,k->new Rejection(0,feature,labels.getOrDefault(feature,feature),new ArrayList<>()))
                            .images().add(images.get(rows.getLong(1)));
                }
            }
            try(Cursor rows=db().rawQuery("SELECT e.tag_id,e.media_id,t.name FROM autotag_excluded e JOIN tags t ON t.id=e.tag_id WHERE e.media_id IN("+marks+")",args)){
                while(rows.moveToNext()){long tag=rows.getLong(0);grouped.computeIfAbsent("t"+tag,k->new Rejection(tag,null,rows.getString(2),new ArrayList<>())).images().add(images.get(rows.getLong(1)));}
            }
        }
        List<Rejection> result=new ArrayList<>(grouped.values());result.sort(Comparator.comparing(Rejection::title,String.CASE_INSENSITIVE_ORDER));return result;
    }
    void unmap(long tag){db().delete("assist_mapping","tag_id=?",new String[]{""+tag});}
    Map<Long,Boolean> personal(){
        Map<Long,Boolean> result=new HashMap<>();
        try(Cursor c=db().rawQuery("SELECT tag_id,enabled FROM assist_personal",null)){while(c.moveToNext())result.put(c.getLong(0),c.getInt(1)!=0);}
        return result;
    }
    record Ignore(long tag,String feature,String label) {
        boolean matches(AssistRank.Row row){
            return tag>0?tag==row.tag:row.feature!=null&&feature.equals(row.feature.key());
        }
        String title(){return (tag>0?"已有标签":feature.startsWith("character:")?"角色":feature.startsWith("artist:")?"画师":
                AssistRank.ratingFeature(feature)!=null?"分级":"模型特征")+" · "+label;}
    }
    List<Ignore> ignores(){
        List<Ignore> result=new ArrayList<>();
        try(Cursor c=db().rawQuery("SELECT t.id,NULL,t.name FROM assist_ignore_tags i JOIN tags t ON t.id=i.tag_id"
                +" UNION ALL SELECT 0,feature,label FROM assist_ignore_features",null)){
            while(c.moveToNext())result.add(new Ignore(c.getLong(0),c.getString(1),c.getString(2)));
        }
        result.sort(Comparator.comparing(Ignore::label,String.CASE_INSENSITIVE_ORDER));return result;
    }
    void ignore(Ignore rule,boolean enabled){
        SQLiteDatabase sql=db();
        if(rule.tag()>0){
            if(enabled)sql.execSQL("INSERT OR IGNORE INTO assist_ignore_tags(tag_id) VALUES(?)",new Object[]{rule.tag()});
            else sql.delete("assist_ignore_tags","tag_id=?",new String[]{""+rule.tag()});
        }else{
            if(enabled)sql.execSQL("INSERT OR REPLACE INTO assist_ignore_features(feature,label) VALUES(?,?)",new Object[]{rule.feature(),rule.label()});
            else sql.delete("assist_ignore_features","feature=?",new String[]{rule.feature()});
        }
    }
    void personal(long tag,boolean enabled){
        PersonalSettings.save(this,List.of(tag),enabled,null);
    }
    boolean rejected(String feature,long id){
        try(Cursor c=db().rawQuery("SELECT 1 FROM assist_rejected WHERE feature=? AND media_id=?",new String[]{feature,""+id})){return c.moveToFirst();}
    }
    Set<String> featureRejections(long id){
        Set<String> result=new HashSet<>();
        try(Cursor c=db().rawQuery("SELECT feature FROM assist_rejected WHERE media_id=?",new String[]{""+id})){while(c.moveToNext())result.add(c.getString(0));}
        return result;
    }
    Set<Long> tagsFor(long id,boolean excluded){
        Set<Long> result=new HashSet<>();
        try(Cursor c=db().rawQuery("SELECT tag_id FROM "+(excluded?"autotag_excluded":"media_tags")+" WHERE media_id=?",new String[]{""+id})){
            while(c.moveToNext())result.add(c.getLong(0));
        }
        return result;
    }
    Map<Long,Set<Long>> tagsFor(Collection<Long> ids,boolean excluded){
        Map<Long,Set<Long>> result=new HashMap<>();
        if(ids==null||ids.isEmpty())return result;
        List<Long> unique=new ArrayList<>(new LinkedHashSet<>(ids));
        String table=excluded?"autotag_excluded":"media_tags";
        for(int offset=0;offset<unique.size();offset+=READ_PAGE){
            List<Long> part=unique.subList(offset,Math.min(offset+READ_PAGE,unique.size()));
            String[] args=part.stream().map(String::valueOf).toArray(String[]::new);
            result.putAll(relations(table,"tag_id"," WHERE media_id IN("+BulkMetadataEdit.marks(args.length)+")",args,rows->rows.getLong(1)));
        }
        return result;
    }
    private Set<Long> currentIds(List<Models.MediaItem> items){
        List<Long> ids=new ArrayList<>(items.size());
        for(Models.MediaItem item:items)ids.add(item.id);
        var versions=index.versions(ids);
        Set<Long> valid=new LinkedHashSet<>();
        for(Models.MediaItem item:items){
            var version=versions.get(item.id);
            if(version!=null&&version.matches(item))valid.add(item.id);
        }
        return valid;
    }
    Set<Long> reject(String feature,long tag,List<Models.MediaItem> chosen,boolean undo){
        if(chosen==null||chosen.isEmpty()||tag<=0&&feature==null)return Set.of();
        SQLiteDatabase sql=db();sql.beginTransactionNonExclusive();try{
            Set<Long> targetIds=currentIds(chosen);
            if(!targetIds.isEmpty()){
                String statement;
                if(tag>0)statement=undo
                            ?"DELETE FROM autotag_excluded WHERE tag_id=? AND media_id=?"
                            :"INSERT OR IGNORE INTO autotag_excluded(tag_id,media_id) VALUES(?,?)";
                else statement=undo
                            ?"DELETE FROM assist_rejected WHERE feature=? AND media_id=?"
                            :"INSERT OR IGNORE INTO assist_rejected(feature,media_id) VALUES(?,?)";
                try(SQLiteStatement stmt=sql.compileStatement(statement)){
                    if(tag>0)stmt.bindLong(1,tag);
                    else stmt.bindString(1,feature);
                    for(var it=targetIds.iterator();it.hasNext();){
                        stmt.bindLong(2,it.next());
                        boolean changed=undo?stmt.executeUpdateDelete()>0:stmt.executeInsert()!=-1;
                        if(!changed)it.remove();
                    }
                }
            }
            sql.setTransactionSuccessful();
            return targetIds;
        }finally{sql.endTransaction();}
    }
    int apply(List<Confirmation> decisions)throws Exception{
        return apply(decisions,null);
    }
    int apply(List<Confirmation> decisions,String session)throws Exception{
        return apply(decisions,session,null);
    }
    int apply(List<Confirmation> decisions,String session,TaskUi.Progress progress)throws Exception{
        return apply(decisions,session,progress,null);
    }
    int apply(Preview approved,String session,TaskUi.Progress progress)throws Exception{
        return apply(approved.decisions,session,progress,approved);
    }
    private int apply(List<Confirmation> decisions,String session,TaskUi.Progress progress,Preview approved)throws Exception{
        synchronized(SidecarManager.LOCK){
            int result;
            long visibility=com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision();
            if(approved!=null&&(approved.epoch!=library.fileEpoch()||approved.visibility!=visibility))
                throw new IllegalStateException("图库或显示范围已变化，请重新核对");
            SQLiteDatabase sql=db();sql.beginTransactionNonExclusive();try{
                Map<Long,Set<Long>> additions=new LinkedHashMap<>();
                if(approved!=null)approved.seal.check(decisions);
                AnnotationInputs inputs=annotationInputs(decisions,()->false);
                Map<String,Long> mappings=mappings();
                TagDraft draft=TagDraft.load(library,Collections.emptyList());
                ReviewRules rules=new ReviewRules(draft,mappings);
                Set<Long> authors=AssistRank.artistTags(this,draft),characters=AssistRank.characterTags(this),artistPicked=new HashSet<>();
                for(Confirmation c:decisions){
                    if(c.images.isEmpty())continue;
                    boolean artist=c.feature!=null&&c.feature.startsWith("artist:");
                    AssistRank.Feature level=AssistRank.ratingFeature(c.feature);
                    boolean rating=level!=null;
                    long tag=c.tag!=0?c.tag:rating?AssistRank.ratingTag(draft,level.key):mappings.getOrDefault(c.feature,draft.names.getOrDefault(c.name,0L));
                    Models.Tag destination=tag==0?null:draft.tags.get(tag);
                    if(tag!=0&&destination==null)throw new IllegalArgumentException("标签已不存在，请刷新候选");
                    String name=destination==null?c.name:destination.name;
                    if(approved!=null&&(tag!=c.tag||!Objects.equals(name,c.name)))
                        throw new IllegalStateException("标签目标已变化，请重新核对");
                    if((rating?!level.key.equals(AssistRank.ratingLevel(name)):AssistRank.reservedRating(name))||(!artist&&!rating&&(authors.contains(tag)||AssistRank.artistPrefix(name)))
                            ||(artist&&(!engine.supportsArtists()||characters.contains(tag))))
                        throw new IllegalArgumentException("请使用对应的候选类型确认标签");
                    List<Models.MediaItem> eligible=new ArrayList<>();
                    int decisionAt=0;
                    for(Models.MediaItem m:c.images){
                        boolean changedType=c.decision(decisionAt++)==Confirmation.PERSONAL&&characters.contains(tag);
                        String source=c.source(m.id);
                        if(changedType||!rules.allows(c,source,tag,false)||!inputs.eligible(m,source,tag,artist,authors,artistPicked)){
                            if(approved!=null)throw new IllegalStateException("标注或映射范围已变化，请重新核对");
                            continue;
                        }
                        eligible.add(m);
                    }
                    if(eligible.isEmpty())continue;
                    if(tag==0){
                        tag=rating?ensureRatingTag(sql,level.key):library.createTag(c.name);
                        Models.Tag created=library.getTag(tag);
                        if(created!=null)draft.register(created);
                        draft.names.put(c.name,tag);
                        if(!rating&&c.feature!=null&&(c.feature.startsWith("character:")||artist)){TagGroups groups=new TagGroups(library);groups.add(groups.create(artist?"画师":"角色"),tag);}
                    }
                    if(rating)groupRating(sql,tag);
                    else if(c.feature!=null&&c.updateMapping){map(c.feature,tag);mappings.put(c.feature,tag);}
                    if(artist)authors.add(tag);
                    else if(c.feature!=null&&c.feature.startsWith("character:"))characters.add(tag);
                    Set<Long> picked=additions.computeIfAbsent(tag,k->new LinkedHashSet<>());
                    for(Models.MediaItem m:eligible){
                        picked.add(m.id);
                        if(artist)artistPicked.add(m.id);
                    }
                }
                int count=0;long batch=0;
                for(Map.Entry<Long,Set<Long>> e:additions.entrySet())if(!e.getValue().isEmpty()){
                    if(batch==0){ContentValues value=new ContentValues();value.putNull("id");batch=sql.insertOrThrow("assist_batch",null,value);}
                    List<Long> ids=new ArrayList<>(e.getValue());
                    BulkMetadataEdit.tags(library,ids,Collections.singletonList(e.getKey()),Collections.emptyList(),progress);
                    for(int start=0;start<ids.size();start+=READ_PAGE){
                        List<Long> part=ids.subList(start,Math.min(ids.size(),start+READ_PAGE));
                        List<Object> args=new ArrayList<>();
                        args.add(batch);args.add(e.getKey());args.addAll(part);
                        sql.execSQL("INSERT INTO assist_added(batch_id,media_id,tag_id)"
                                +" SELECT ?,media_id,tag_id FROM media_tags WHERE tag_id=? AND media_id IN("
                                +BulkMetadataEdit.marks(part.size())+")",args.toArray());
                        if(android.database.DatabaseUtils.longForQuery(sql,"SELECT changes()",null)!=part.size())
                            throw new IllegalStateException("实际新增的标注范围已变化，请重新核对");
                    }
                    count+=ids.size();
                }
                if(approved!=null)approved.seal.check(decisions);
                if(visibility!=com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision()
                        ||approved!=null&&(count!=approved.total()||approved.epoch!=library.fileEpoch()))
                    throw new IllegalStateException("可应用的标注范围已变化，请重新核对");
                if(batch>0)ModelUndo.RECOMMENDATION.capture(sql,batch);
                if(batch>0&&session!=null)sql.execSQL("INSERT INTO assist_review_batches(batch_id,session,ordinal) SELECT ?,?,COALESCE(MAX(ordinal),0)+1 FROM assist_review_batches WHERE session=?",new Object[]{batch,session,session});
                sql.setTransactionSuccessful();
                result=count;
            }finally{sql.endTransaction();}
            if(result>500)library.optimizePlanner();
            return result;
        }
    }
    private record AnnotationInputs(Map<Long,AutoTagStore.Version> revisions,Map<Long,Set<Long>> tags,
                                    Map<Long,Set<Long>> excluded,Map<Long,Set<String>> rejected) {
        boolean eligible(Models.MediaItem image,String feature,long tag,boolean artist,Set<Long> authors,Set<Long> artistPicked){
            AutoTagStore.Version revision=revisions.get(image.id);
            if(revision==null||!revision.matches(image))return false;
            if(feature!=null&&rejected.getOrDefault(image.id,Set.of()).contains(feature))return false;
            Set<Long> existing=tags.getOrDefault(image.id,Set.of());
            if(existing.contains(tag)||excluded.getOrDefault(image.id,Set.of()).contains(tag))return false;
            return !artist||!artistPicked.contains(image.id)&&Collections.disjoint(existing,authors);
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled){
        if(cancelled.getAsBoolean())throw new CancellationException();
    }

    private AnnotationInputs annotationInputs(List<Confirmation> decisions,BooleanSupplier cancelled){
        Set<Long> selected=new LinkedHashSet<>();
        for(Confirmation decision:decisions){
            checkCancelled(cancelled);
            for(Models.MediaItem image:decision.images)selected.add(image.id);
        }
        List<Long> ids=new ArrayList<>(selected);
        Map<Long,AutoTagStore.Version> revisions=new HashMap<>();
        boolean checkHidden=com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp();
        Map<Long,Set<Long>> tags=new HashMap<>(),excluded=new HashMap<>();
        Map<Long,Set<String>> rejected=new HashMap<>();
        for(int start=0;start<ids.size();start+=READ_PAGE){
            checkCancelled(cancelled);
            List<Long> part=ids.subList(start,Math.min(ids.size(),start+READ_PAGE));
            revisions.putAll(index.versions(part));
            String marks=BulkMetadataEdit.marks(part.size());
            String[] args=part.stream().map(String::valueOf).toArray(String[]::new);
            String in=" WHERE media_id IN("+marks+")";
            // Displaying hidden files is not permission to include them in automatic annotation.
            if(checkHidden)try(Cursor hidden=db().rawQuery("SELECT id FROM media WHERE hidden<>0 AND id IN("+marks+")",args)){
                while(hidden.moveToNext())revisions.remove(hidden.getLong(0));
            }
            tags.putAll(relations("media_tags","tag_id",in,args,rows->rows.getLong(1)));
            excluded.putAll(relations("autotag_excluded","tag_id",in,args,rows->rows.getLong(1)));
            rejected.putAll(relations("assist_rejected","feature",in,args,rows->rows.getString(1)));
        }
        return new AnnotationInputs(revisions,tags,excluded,rejected);
    }

    private final class ReviewRules {
        final Map<String,Long> explicit;
        final TagDraft draft;
        final Set<Long> ignoredTags=new HashSet<>();
        final Set<String> ignoredFeatures=new HashSet<>();
        final Map<String,Long> inferred=new HashMap<>();
        Map<String,Long> normalized;

        ReviewRules(TagDraft draft,Map<String,Long> explicit){
            this.draft=draft;
            this.explicit=explicit;
            for(Ignore rule:ignores()){
                if(rule.tag>0)ignoredTags.add(rule.tag);
                else ignoredFeatures.add(rule.feature);
            }
        }

        private long infer(String source){
            if(normalized==null)normalized=AssistRank.normalizedNames(draft);
            Long id=AssistRank.inferredTag(normalized,source);
            return id==null?0L:id;
        }

        boolean allows(Confirmation choice,String source,long tag,boolean automatic){
            if(ignoredTags.contains(tag)||source!=null&&ignoredFeatures.contains(source))return false;
            if(automatic&&(source==null||tag<=0||AssistRank.ratingFeature(source)!=null))return false;
            if(!choice.tracked&&!automatic||source==null||AssistRank.ratingFeature(source)!=null)return true;
            Long current=explicit.get(source);
            if(current==null)current=inferred.computeIfAbsent(source,this::infer);
            return tag>0&&current==tag;
        }
    }

    /** Protect the approved identity even if the caller reuses mutable MediaItem instances. */
    private static final class Approval {
        private final long[] ids;
        private final Map<Long,AutoTagStore.Version> versions;

        Approval(List<Confirmation> accepted,Map<Long,AutoTagStore.Version> versions){
            this.versions=versions;
            this.ids=new long[accepted.stream().mapToInt(c->c.images.size()).sum()];
            int offset=0;
            for(Confirmation choice:accepted)for(var item:choice.images)ids[offset++]=item.id;
        }

        void check(List<Confirmation> decisions){
            int offset=0;
            for(Confirmation choice:decisions)for(var item:choice.images){
                long id=ids[offset++];
                if(item.id!=id||!versions.get(id).matches(item))
                    throw new IllegalStateException("预览图片已变化，请重新核对");
            }
        }
    }

    record BatchTag(String name,int count,boolean added) {}
    record BatchSummary(long id,List<BatchTag> tags) {}
    List<BatchTag> summarize(List<Confirmation> decisions){
        return summarize(decisions,Collections.emptySet());
    }
    List<BatchTag> summarize(List<Confirmation> decisions,Set<Long> created){
        return preview(decisions,created).tags;
    }
    record Preview(List<BatchTag> tags,List<Confirmation> decisions,long epoch,long visibility,
                   int skipped,int conflicts,int existing,Approval seal) {
        int total(){return tags.stream().mapToInt(BatchTag::count).sum();}
    }
    Preview preview(List<Confirmation> decisions,Set<Long> created){
        return preview(decisions,created,false,()->false);
    }

    Preview previewBatch(List<Confirmation> decisions,Set<Long> created){
        return previewBatch(decisions,created,()->false);
    }

    Preview previewBatch(List<Confirmation> decisions,Set<Long> created,BooleanSupplier cancelled){
        return preview(decisions,created,true,cancelled);
    }

    // Explicitly tapping a single ordinary tag may include examples without a model score.
    Preview previewShortcut(Confirmation decision,BooleanSupplier cancelled){
        if(decision.tag<=0||!decision.tracked||decision.feature!=null||decision.updateMapping)
            throw new IllegalArgumentException("请重新核对目标标签");
        return preview(List.of(decision),Set.of(),false,cancelled);
    }

    private Preview preview(List<Confirmation> decisions,Set<Long> created,boolean automatic,BooleanSupplier cancelled){
        checkCancelled(cancelled);
        long visibility=com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision(),epoch=library.fileEpoch();
        List<Confirmation> accepted=new ArrayList<>();
        TagDraft draft=TagDraft.load(library,Collections.emptyList());Map<String,Long> links=mappings();
        ReviewRules rules=new ReviewRules(draft,links);
        Map<String,Set<Long>> grouped=new LinkedHashMap<>();Map<String,String> names=new LinkedHashMap<>();
        Map<String,Boolean> added=new HashMap<>();
        AnnotationInputs inputs=annotationInputs(decisions,cancelled);
        Set<Long> authors=AssistRank.artistTags(this,draft),artistPicked=new HashSet<>();
        Set<Long> characters=AssistRank.characterTags(this);
        // Never decide between different artists by iteration order in a bulk operation.
        // Multiple features identifying the same destination are one vote, not a conflict.
        Map<Long,Long> destinations=new HashMap<>();
        if(automatic)for(Confirmation choice:decisions){
            if(!choice.artist()||choice.tag<=0||characters.contains(choice.tag)||!engine.supportsArtists())continue;
            Models.Tag target=draft.tags.get(choice.tag);
            if(target==null||!target.name.equals(choice.name)||AssistRank.reservedRating(target.name))continue;
            int i=0;
            for(var image:choice.images){
                if(i++%READ_PAGE==0)checkCancelled(cancelled);
                String source=choice.source(image.id);
                if(!rules.allows(choice,source,choice.tag,true)
                        ||!inputs.eligible(image,source,choice.tag,true,authors,artistPicked))continue;
                destinations.merge(image.id,choice.tag,(a,b)->a.equals(b)?a:0L);
            }
        }
        int submitted=0,conflicts=0,existing=0,total=0;
        for(Confirmation choice:decisions){
            checkCancelled(cancelled);
            submitted+=choice.images.size();
            AssistRank.Feature level=AssistRank.ratingFeature(choice.feature);
            if(automatic&&(choice.tag<=0||level!=null))continue;
            long id=choice.tag>0?choice.tag:level!=null?AssistRank.ratingTag(draft,level.key):links.getOrDefault(choice.feature,draft.names.getOrDefault(choice.name,0L));
            Models.Tag tag=id>0?draft.tags.get(id):null;
            if((choice.tracked||automatic)&&id>0&&(tag==null||!tag.name.equals(choice.name)))continue;
            if(id>0&&tag==null)throw new IllegalArgumentException("标签已不存在，请刷新候选");
            String name=tag==null?choice.name:tag.name,key=id>0?"t"+id:"n"+name;
            boolean artist=choice.artist();
            if((level!=null?!level.key.equals(AssistRank.ratingLevel(name)):AssistRank.reservedRating(name))
                    ||(!artist&&level==null&&(authors.contains(id)||AssistRank.artistPrefix(name)))
                    ||(artist&&(!engine.supportsArtists()||characters.contains(id))))continue;
            Set<Long> selected=grouped.computeIfAbsent(key,k->new LinkedHashSet<>());names.put(key,name);added.put(key,id==0||created.contains(id));
            List<Models.MediaItem> matched=new ArrayList<>();
            Map<Long,String> sources=choice.tracked||automatic?new HashMap<>():null;
            int i=0;
            for(Models.MediaItem image:choice.images){
                if(i++%READ_PAGE==0)checkCancelled(cancelled);
                if(choice.decision(i-1)==Confirmation.PERSONAL&&characters.contains(id))continue;
                String source=choice.source(image.id);
                if(!rules.allows(choice,source,id,automatic))continue;
                if(!inputs.eligible(image,source,id,artist,authors,artistPicked)){
                    if(inputs.tags.getOrDefault(image.id,Set.of()).contains(id))existing++;
                    continue;
                }
                if(artist&&automatic&&destinations.getOrDefault(image.id,0L)==0L){conflicts++;continue;}
                if(!selected.add(image.id))continue;
                matched.add(image);
                if(sources!=null&&source!=null)sources.put(image.id,source);
                if(artist)artistPicked.add(image.id);
            }
            total+=matched.size();
            if(!matched.isEmpty())accepted.add(new Confirmation(id,choice.feature,name,matched,
                    !automatic&&choice.updateMapping,sources,choice.marksFor(matched)));
        }
        List<BatchTag> summary=new ArrayList<>();
        for(String key:grouped.keySet())if(!grouped.get(key).isEmpty())summary.add(new BatchTag(names.get(key),grouped.get(key).size(),added.get(key)));
        checkCancelled(cancelled);
        if(visibility!=com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision()||epoch!=library.fileEpoch())
            throw new IllegalStateException("图库或显示范围已变化，请重新核对");
        return new Preview(List.copyOf(summary),List.copyOf(accepted),epoch,visibility,submitted-total,
                conflicts,existing,new Approval(accepted,inputs.revisions));
    }
    private long lastBatchId(String session){
        String from=session==null?"assist_batch b WHERE NOT EXISTS(SELECT 1 FROM assist_review_batches r WHERE r.batch_id=b.id)"
                :"assist_review_batches r JOIN assist_batch b ON b.id=r.batch_id WHERE r.session=?";
        try(Cursor c=db().rawQuery("SELECT COALESCE(MAX(b.id),0) FROM "+from
                +" AND EXISTS(SELECT 1"+ModelUndo.RECOMMENDATION.eligible()+" AND a.batch_id=b.id)",
                session==null?null:new String[]{session})){
            c.moveToFirst();return c.getLong(0);
        }
    }
    record ReviewBatch(long id,int ordinal,List<BatchTag> tags,List<Models.MediaItem> images,
                       List<ModelUndo.Group> groups,long epoch,long visibility) {}
    private static List<BatchTag> labels(List<ModelUndo.Group> groups){
        List<BatchTag> result=new ArrayList<>();
        for(var group:groups)result.add(new BatchTag(group.name(),group.ids().size(),false));
        return List.copyOf(result);
    }
    ReviewBatch lastBatch(String session){
        long epoch=library.fileEpoch(),visibility=com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision();
        long id=lastBatchId(session);int ordinal=0;
        try(Cursor c=db().rawQuery("SELECT ordinal FROM assist_review_batches WHERE batch_id=?",new String[]{""+id})){
            if(c.moveToFirst())ordinal=c.getInt(0);
        }
        var groups=ModelUndo.RECOMMENDATION.groups(db(),id);
        Set<Long> media=new LinkedHashSet<>();
        for(var group:groups)media.addAll(group.ids());
        var images=index.media(new ArrayList<>(media));
        if(images.size()!=media.size()||epoch!=library.fileEpoch()
                ||visibility!=com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision())
            throw new IllegalStateException("可撤销范围已变化，请重新查看");
        return new ReviewBatch(id,ordinal,labels(groups),images,groups,epoch,visibility);
    }
    BatchSummary lastBatch(){
        long id=lastBatchId(null);
        return new BatchSummary(id,labels(ModelUndo.RECOMMENDATION.groups(db(),id)));
    }
    int undo()throws Exception{return undo(lastBatchId(null));}
    int undo(long expectedBatch)throws Exception{return undo(expectedBatch,null);}
    int undo(long expectedBatch,String session)throws Exception{return undo(expectedBatch,session,null);}
    int undo(ReviewBatch approved,String session)throws Exception{return undo(approved.id,session,approved);}
    private int undo(long expectedBatch,String session,ReviewBatch approved)throws Exception{
        synchronized(SidecarManager.LOCK){
            SQLiteDatabase sql=db();sql.beginTransactionNonExclusive();
            try{
                long visibility=com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision();
                long batch=lastBatchId(session);
                if(batch!=expectedBatch)throw new IllegalStateException("上一批标注已变化，请重新查看");
                if(batch==0)return 0;
                var groups=ModelUndo.RECOMMENDATION.groups(sql,batch);
                if(approved!=null&&(approved.epoch!=library.fileEpoch()||visibility!=approved.visibility
                        ||!approved.groups.equals(groups)))throw new IllegalStateException("可撤销范围已变化，请重新查看");
                int count=0;
                for(var group:groups){
                    BulkMetadataEdit.tags(library,group.ids(),List.of(),List.of(group.tag()),null);
                    count+=group.ids().size();
                }
                if(visibility!=com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision())
                    throw new IllegalStateException("显示范围已变化，请重新查看");
                sql.delete("assist_batch","id=? AND NOT EXISTS(SELECT 1 FROM assist_added WHERE batch_id=assist_batch.id)",new String[]{""+batch});
                sql.setTransactionSuccessful();return count;
            }finally{sql.endTransaction();}
        }
    }
    static final class Confirmation {
        static final byte REVIEW=0, PERSONAL=1, HIGH=2;
        // Parallel to images. Old drafts and hand-picked supplements default to REVIEW.
        private final byte[] decisions;
        final long tag; final String feature,name; final List<Models.MediaItem> images;
        final boolean updateMapping;
        final Map<Long,String> sources;
        final boolean tracked;
        Confirmation(long tag,String feature,String name,List<Models.MediaItem> images){this(tag,feature,name,images,true);}
        Confirmation(long tag,String feature,String name,List<Models.MediaItem> images,boolean updateMapping){
            this(tag,feature,name,images,updateMapping,null);
        }
        Confirmation(long tag,String feature,String name,List<Models.MediaItem> images,boolean updateMapping,
                     Map<Long,String> sources){
            this(tag,feature,name,images,updateMapping,sources,null);
        }
        Confirmation(long tag,String feature,String name,List<Models.MediaItem> images,boolean updateMapping,
                     Map<Long,String> sources,byte[] marks){
            if(marks!=null&&marks.length!=images.size())throw new IllegalArgumentException("选择记录不一致");
            decisions=marks==null?null:marks.clone();
            this.tag=tag;this.feature=feature;this.name=name;this.images=List.copyOf(images);
            this.updateMapping=updateMapping;
            tracked=sources!=null;
            this.sources=sources==null?Map.of():Map.copyOf(sources);
        }
        byte decision(int index){return decisions==null?REVIEW:decisions[index];}
        byte[] marksFor(List<Models.MediaItem> subset){
            if(decisions==null)return null;
            byte[] kept=new byte[subset.size()];
            int at=0;
            for(int i=0;i<images.size()&&at<kept.length;i++)
                if(images.get(i).id==subset.get(at).id)kept[at++]=decisions[i];
            if(at!=kept.length)throw new IllegalArgumentException("待应用清单已变更");
            return kept;
        }
        String source(long imageId){return sources.getOrDefault(imageId,feature);}
        boolean artist(){return feature!=null&&feature.startsWith("artist:");}
    }
    private ModelTasks tasks(){return new ModelTasks(library);}
    AutoTagStore.Scan scan(){return tasks().latest(ModelTasks.RECOGNITION);}
    AutoTagStore.Scan scan(String scope){return tasks().latest(ModelTasks.RECOGNITION,scope);}
    AutoTagStore.Scan attempt(String token){return tasks().attempt(ModelTasks.RECOGNITION,token);}
    void start(String token,String scope){tasks().start(ModelTasks.RECOGNITION,token,scope);}
    void pause(){AutoTagStore.Scan task=scan();if(task!=null)tasks().pause(task.token);}
    void progress(String token,int done,int failed,int total){tasks().progress(token,done,failed,total);}
    void finish(String token,String state,String message){tasks().finish(token,state,message);}
}
