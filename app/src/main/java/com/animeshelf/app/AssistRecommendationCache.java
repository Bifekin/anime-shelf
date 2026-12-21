package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Keeps the most recent large recommendation summary for each model. */
final class AssistRecommendationCache {
    private static final int FORMAT=6, MIN_MEDIA=512, MAX_BYTES=64*1024*1024, MAX_LINKS=250_000;
    // Keep the common score entry at two bytes. Extra data exists only for merged
    // features or a ranking score adjusted by the collection's examples.
    private static final int HAS_SOURCE=0x8000, HAS_RAW=0x4000, HAS_FIT=0x2000, RANK_MASK=0x1fff;
    // Up to 18 general, 3 character, 1 artist, 2 rating and 4 personal results per image.
    private static final int MAX_SCORES_PER_IMAGE=AssistRank.LIMIT_PER_IMAGE+6+AssistRank.PERSONAL_LIMIT;

    private static final String BULK_TAG_GUARD="NOT EXISTS(SELECT 1 FROM library_settings WHERE [key]='assist_rank_bulk_tags')";

    static void install(SQLiteDatabase db){
        db.beginTransactionNonExclusive();
        try{
            db.execSQL("CREATE TABLE IF NOT EXISTS assist_rank_revision(id INTEGER PRIMARY KEY, stamp TEXT NOT NULL, media_stamp_rev INTEGER NOT NULL DEFAULT 0)");
            ensureMediaStampRevColumn(db);
            db.execSQL("INSERT OR IGNORE INTO assist_rank_revision(id,stamp,media_stamp_rev) VALUES(1,lower(hex(randomblob(16))),0)");
            reinstallTagWatches(db);
            for(String table:List.of("autotag_excluded",
                    "assist_mapping","assist_personal","assist_rejected","assist_ignore_tags","assist_ignore_features")){
                watch(db,table,"INSERT","");
                watch(db,table,"UPDATE","");
                watch(db,table,"DELETE","");
            }
            installMediaTagWatch(db);
            db.execSQL("CREATE TABLE IF NOT EXISTS assist_rank_media_stamp(media_id INTEGER PRIMARY KEY"
                    +" REFERENCES media(id) ON DELETE CASCADE, stamp TEXT NOT NULL)");
            reinstallScopeWatches(db);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }

    static boolean isInstalled(SQLiteDatabase db){
        if(db==null)return false;
        try(Cursor c=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='assist_rank_revision'",null)){
            return c.moveToFirst();
        }
    }

    private static boolean hasMediaStampRevColumn(SQLiteDatabase db){
        try(Cursor c=db.rawQuery("PRAGMA table_info(assist_rank_revision)",null)){
            while(c.moveToNext()){
                if("media_stamp_rev".equals(c.getString(1)))return true;
            }
        }
        return false;
    }

    private static void ensureMediaStampRevColumn(SQLiteDatabase db){
        if(!hasMediaStampRevColumn(db)){
            db.execSQL("ALTER TABLE assist_rank_revision ADD COLUMN media_stamp_rev INTEGER NOT NULL DEFAULT 0");
        }
    }

    static void upgradeMediaStampRev(SQLiteDatabase db){
        if(!isInstalled(db))return;
        ensureMediaStampRevColumn(db);
        reinstallScopeWatches(db);
    }

    private static void reinstallScopeWatches(SQLiteDatabase db){
        for(AssistEngine engine:AssistEngine.values()){
            watchScore(db,engine.table,"INSERT","NEW");
            watchScore(db,engine.table,"UPDATE","NEW");
            watchScore(db,engine.table,"DELETE","OLD");
        }
        for(String op:List.of("INSERT","UPDATE","DELETE"))removeOldWatch(db,"media",op);
        db.execSQL("DROP TRIGGER IF EXISTS assist_rank_scope_media_update");
        List<String> columns=List.of("uri","hash","size","date_modified","width","height","deleted","excluded","offline","hidden","is_video");
        String changed=String.join(" OR ",columns.stream().map(c->"OLD."+c+" IS NOT NEW."+c).toArray(String[]::new));
        db.execSQL("CREATE TRIGGER IF NOT EXISTS assist_rank_scope_media_update AFTER UPDATE OF "
                +String.join(",",columns)+" ON media WHEN "+changed+" BEGIN "+touchMedia("NEW.id","")+" END");
    }

    static void reinstallTagWatches(SQLiteDatabase db){
        removeOldWatch(db,"tags","INSERT");
        removeOldWatch(db,"tags","UPDATE");
        removeOldWatch(db,"tags","DELETE");
        watch(db,"tags","INSERT",""," WHEN "+BULK_TAG_GUARD);
        watch(db,"tags","UPDATE"," OF name"," WHEN OLD.name<>NEW.name AND "+BULK_TAG_GUARD);
        watch(db,"tags","DELETE",""," WHEN "+BULK_TAG_GUARD);
        for(String table:List.of("tag_aliases","tag_groups","tag_group_items")){
            for(String op:List.of("INSERT","UPDATE","DELETE")){
                removeOldWatch(db,table,op);
                watch(db,table,op,""," WHEN "+BULK_TAG_GUARD);
            }
        }
    }

    private static void removeOldWatch(SQLiteDatabase db,String table,String op){
        db.execSQL("DROP TRIGGER IF EXISTS assist_rank_"+table+"_"+op);
    }

    private static void watchScore(SQLiteDatabase db,String table,String op,String row){
        removeOldWatch(db,table,op);
        db.execSQL("DROP TRIGGER IF EXISTS assist_rank_scope_"+table+"_"+op);
        String old=op.equals("UPDATE")?touchMedia("OLD.media_id"," AND OLD.media_id<>NEW.media_id"):"";
        db.execSQL("CREATE TRIGGER IF NOT EXISTS assist_rank_scope_"+table+"_"+op+" AFTER "+op+" ON "+table
                +" BEGIN "+old+touchMedia(row+".media_id","")+" END");
    }

    private static String touchMedia(String id,String condition){
        return "UPDATE assist_rank_media_stamp SET stamp=lower(hex(randomblob(16))) WHERE media_id="+id+condition+";"
                +" INSERT INTO assist_rank_media_stamp(media_id,stamp)"
                +" SELECT id,lower(hex(randomblob(16))) FROM media WHERE id="+id+condition
                +" AND NOT EXISTS(SELECT 1 FROM assist_rank_media_stamp WHERE media_id="+id+");"
                +" UPDATE assist_rank_revision SET media_stamp_rev=media_stamp_rev+1 WHERE id=1"+condition+";"
                +" UPDATE assist_rank_revision SET stamp=lower(hex(randomblob(16))) WHERE id=1"+condition
                +" AND (EXISTS(SELECT 1 FROM media_tags WHERE media_id="+id+" AND confirmed=1)"
                +" OR EXISTS(SELECT 1 FROM autotag_excluded WHERE media_id="+id+"));";
    }

    private static void watch(SQLiteDatabase db,String table,String operation,String columns){
        watch(db,table,operation,columns,"");
    }

    private static void installMediaTagWatch(SQLiteDatabase db){
        db.beginTransactionNonExclusive();
        try{
            for(String operation:List.of("INSERT","UPDATE","DELETE")){
                removeOldWatch(db,"media_tags",operation);
                watch(db,"media_tags",operation,""," WHEN "+BULK_TAG_GUARD);
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }

    static void beginBulkTags(SQLiteDatabase db){
        db.execSQL("INSERT OR IGNORE INTO library_settings([key],value) VALUES('assist_rank_bulk_tags','1')");
    }

    static void endBulkTags(SQLiteDatabase db){
        endBulkTags(db,true);
    }

    static void endBulkTags(SQLiteDatabase db,boolean bumpRevision){
        db.execSQL("DELETE FROM library_settings WHERE [key]='assist_rank_bulk_tags'");
        if(bumpRevision&&isInstalled(db)){
            db.execSQL("UPDATE assist_rank_revision SET stamp=lower(hex(randomblob(16))) WHERE id=1");
        }
    }

    private static void watch(SQLiteDatabase db,String table,String operation,String columns,String condition){
        db.execSQL("CREATE TRIGGER IF NOT EXISTS assist_rank_"+table+"_"+operation+" AFTER "
                +operation+columns+" ON "+table+condition
                +" BEGIN UPDATE assist_rank_revision SET stamp=lower(hex(randomblob(16))) WHERE id=1; END");
    }

    private record RevisionState(String stamp,long mediaStampRev) {}

    private static RevisionState revisionState(SQLiteDatabase db){
        try(Cursor row=db.rawQuery("SELECT stamp,media_stamp_rev FROM assist_rank_revision WHERE id=1",null)){
            if(!row.moveToFirst())throw new IllegalStateException("Recommendation revision is missing");
            return new RevisionState(row.getString(0),row.getLong(1));
        }
    }

    static String revision(SQLiteDatabase db){
        return revisionState(db).stamp();
    }

    static long mediaStampRevision(SQLiteDatabase db){
        return revisionState(db).mediaStampRev();
    }

    record ReviewRevision(SQLiteDatabase db,AssistEngine engine,long library,long epoch,long hidden,
                          RevisionState rank) {
        boolean sameVisibility(AssistStore store){
            return engine==store.engine&&epoch==store.library.fileEpoch()
                    &&hidden==com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision();
        }
    }

    static ReviewRevision reviewRevision(AssistStore store){
        SQLiteDatabase db=store.db();
        return new ReviewRevision(db,store.engine,LibrarySchema.readLibraryRevision(db),store.library.fileEpoch(),
                com.animeshelf.app.hidden.HiddenPrefs.visibilityRevision(),revisionState(db));
    }

    /** Lives only for the active screen. A missing or repeated ID always forces a full read. */
    record Foreground(List<Long> ids,ReviewRevision revision,Snapshot snapshot){
        static Foreground capture(AssistStore store,List<Long> ids,ReviewRevision before,Snapshot snapshot,String key){
            if(ids.isEmpty()||snapshot==null||ids.size()!=snapshot.ordered().size()
                    ||!snapshot.key().equals(key)||!before.equals(reviewRevision(store)))return null;
            var remaining=new java.util.HashSet<>(ids);
            if(remaining.size()!=ids.size())return null;
            for(var image:snapshot.ordered())if(!remaining.remove(image.id))return null;
            return new Foreground(List.copyOf(ids),before,snapshot);
        }
        boolean current(AssistStore store,List<Long> selected,BooleanSupplier active){
            return active.getAsBoolean()&&ids.equals(selected)&&revision.equals(reviewRevision(store))
                    &&store.index.allVisible(ids,active)&&snapshot.current(store)
                    &&revision.equals(reviewRevision(store))&&active.getAsBoolean();
        }
    }

    record Snapshot(List<Models.MediaItem> ordered,String stamp,String ids,long mediaStampRev) {
        String key(){return stamp+"|"+ids;}
        boolean current(AssistStore store){return unchanged(store,ordered,stamp,ids,mediaStampRev);}
    }
    record Loaded(AssistRank.Result result,String key) {}

    static Snapshot snapshot(AssistStore store,List<Models.MediaItem> media){
        if(media.size()<MIN_MEDIA)return null;
        return sessionSnapshot(store,media);
    }

    static Snapshot sessionSnapshot(AssistStore store,List<Models.MediaItem> media){
        List<Models.MediaItem> ordered=new java.util.ArrayList<>(media);
        ordered.sort(java.util.Comparator.comparingLong(image->image.id));
        SQLiteDatabase db=store.db();
        RevisionState rev=revisionState(db);
        String ids=selectionKey(db,ordered);
        RevisionState after=revisionState(db);
        long stableMediaRev=rev.mediaStampRev()==after.mediaStampRev()?rev.mediaStampRev():-1L;
        return new Snapshot(ordered,after.stamp(),ids,stableMediaRev);
    }

    static AssistRank.Result recommend(Context context,AssistStore store,List<AssistRank.Feature> features,
                                       List<Models.MediaItem> media,BooleanSupplier stopped){
        return load(context,store,features,media,snapshot(store,media),stopped).result();
    }

    static Loaded load(Context context,AssistStore store,List<AssistRank.Feature> features,
                       List<Models.MediaItem> media,Snapshot scope,BooleanSupplier stopped){
        return load(context,store,features,media,scope,stopped,null,null);
    }

    static Loaded load(Context context,AssistStore store,List<AssistRank.Feature> features,
                       List<Models.MediaItem> media,Snapshot scope,BooleanSupplier stopped,
                       AssistRank.ScoreMemo memo,java.util.function.IntConsumer progress){
        if(stopped.getAsBoolean())return new Loaded(new AssistRank.Result(),null);
        if(scope==null)return new Loaded(AssistRank.recommend(store,features,media,stopped,true,null,progress),null);
        File file=media.size()<MIN_MEDIA?null:
                new File(context.getCacheDir(),"assist-summary-"+store.engine.name()+".bin");
        AssistRank.Result cached=file==null?null:read(file,store.engine,scope.stamp(),scope.ids(),features,scope.ordered().size());
        if(cached!=null&&referencesVisible(store,cached,stopped)&&scope.current(store)){
            android.util.Log.i("AssistRecommendations","Summary hit for "+scope.ordered().size()+" images");
            return new Loaded(cached,scope.key());
        }
        long start=android.os.SystemClock.elapsedRealtime();
        if(memo!=null)memo.prepare(store.engine.id+"|"+scope.ids());
        AssistRank.Result result=AssistRank.recommend(store,features,scope.ordered(),stopped,true,memo,progress);
        boolean stable=!stopped.getAsBoolean()&&scope.current(store);
        if(memo!=null)memo.finish(stable);
        if(!stopped.getAsBoolean()){
            boolean stored=stable&&file!=null&&!result.accessMiss&&result.referenceIds.size()<=MAX_LINKS
                    &&write(file,store.engine,scope.stamp(),scope.ids(),result);
            if(file!=null)android.util.Log.i("AssistRecommendations","Summary rebuilt for "+scope.ordered().size()+" images in "
                    +(android.os.SystemClock.elapsedRealtime()-start)+" ms (stable="+stable+", stored="+stored+")");
        }
        return new Loaded(result,stable?scope.key():null);
    }

    // The library revision cannot detect an OS permission change while this screen was stopped.
    // Only recheck the bounded set of historical examples, never open the selected images.
    private static boolean referencesVisible(AssistStore store,AssistRank.Result result,BooleanSupplier stopped){
        if(result.referenceIds.isEmpty())return true;
        var access=new MappingReadAccess(store.library.appContext());
        var ids=List.copyOf(result.referenceIds);
        for(int offset=0;offset<ids.size();offset+=AssistStore.READ_PAGE){
            if(stopped.getAsBoolean())return false;
            var page=ids.subList(offset,Math.min(ids.size(),offset+AssistStore.READ_PAGE));
            if(PersonalSamples.readable(store,access,page).size()!=page.size())return false;
        }
        return access.current();
    }

    private static boolean unchanged(AssistStore store,List<Models.MediaItem> media,String stamp,String ids,long mediaStampRev){
        SQLiteDatabase db=store.db();
        RevisionState cur=revisionState(db);
        if(!stamp.equals(cur.stamp()))return false;
        if(mediaStampRev>=0L&&cur.mediaStampRev()==mediaStampRev)return true;
        return ids.equals(selectionKey(db,media))&&stamp.equals(revision(db));
    }

    private static String selectionKey(SQLiteDatabase db,List<Models.MediaItem> media){
        try{
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            digest.update((byte)(com.animeshelf.app.hidden.HiddenPrefs.showHiddenInApp()?1:0));
            byte[] word=new byte[Long.BYTES];
            for(int start=0;start<media.size();start+=AssistStore.READ_PAGE){
                List<Models.MediaItem> part=media.subList(start,Math.min(start+AssistStore.READ_PAGE,media.size()));
                String[] args=new String[part.size()];
                for(int n=0;n<part.size();n++){
                    long id=part.get(n).id;
                    args[n]=Long.toString(id);
                    for(int i=0;i<word.length;i++){word[i]=(byte)id;id>>>=8;}
                    digest.update(word);
                }
                try(Cursor rows=db.rawQuery("SELECT stamp FROM assist_rank_media_stamp WHERE media_id IN("
                        +BulkMetadataEdit.marks(args.length)+") ORDER BY media_id",args)){
                    while(rows.moveToNext())digest.update(rows.getString(0).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                }
            }
            return android.util.Base64.encodeToString(digest.digest(),android.util.Base64.NO_WRAP);
        }catch(NoSuchAlgorithmException error){throw new AssertionError(error);}
    }

    private static List<List<AssistRank.Row>> groups(AssistRank.Result result){
        return List.of(result.known,result.novel,result.characters,result.artists,result.ratings);
    }

    private static int count(DataInputStream input,int maximum)throws IOException{
        int count=input.readInt();
        if(count<0||count>maximum)throw new IOException("Invalid recommendation summary size");
        return count;
    }

    private static AssistRank.Feature feature(List<AssistRank.Feature> features,int code)throws IOException{
        if(code==0)return null;
        if(code==-3)return AssistRank.R15;
        if(code==-1)return AssistRank.R16;
        if(code==-2)return AssistRank.R18;
        if(code<0||code>features.size())throw new IOException("Invalid recommendation feature");
        return features.get(code-1);
    }

    private static int featureCode(AssistRank.Feature feature){
        if(feature==null)return 0;
        if(feature==AssistRank.R15)return -3;
        if(feature==AssistRank.R16)return -1;
        if(feature==AssistRank.R18)return -2;
        return feature.id+1;
    }

    private static void writeDelta(DataOutputStream out,long delta)throws IOException{
        while(delta>=128){
            out.writeByte((int)delta&127|128);
            delta>>>=7;
        }
        out.writeByte((int)delta);
    }

    private static long readId(DataInputStream in,long previous)throws IOException{
        long delta=0;
        for(int shift=0;shift<63;shift+=7){
            int value=in.readUnsignedByte();
            delta|=(long)(value&127)<<shift;
            if((value&128)==0){
                if(delta==0||delta>Long.MAX_VALUE-previous)break;
                return previous+delta;
            }
        }
        throw new IOException("Invalid recommendation media ID");
    }

    private static AssistRank.Result read(File file,AssistEngine engine,String stamp,String ids,
                                         List<AssistRank.Feature> features,int mediaCount){
        if(file.length()>MAX_BYTES)return null;
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(file)))){
            if(in.readInt()!=FORMAT||in.readInt()!=BuildConfig.VERSION_CODE||!engine.id.equals(in.readUTF())
                    ||!stamp.equals(in.readUTF())||!ids.equals(in.readUTF()))return null;
            AssistRank.Result result=new AssistRank.Result();
            result.indexed=count(in,mediaCount);
            int references=count(in,MAX_LINKS);
            long reference=0;
            for(int n=0;n<references;n++){
                reference=readId(in,reference);
                result.referenceIds.add(reference);
            }
            int links=count(in,MAX_LINKS);
            long remaining=(long)result.indexed*MAX_SCORES_PER_IMAGE;
            long remainingRows=features.size()+3L+(long)result.indexed*AssistRank.PERSONAL_LIMIT;
            java.util.Map<String,Long> mapped=new java.util.HashMap<>();
            for(int i=0;i<links;i++)mapped.put(in.readUTF(),in.readLong());
            result.links=mapped;
            for(List<AssistRank.Row> group:groups(result)){
                int rows=count(in,(int)Math.min(Integer.MAX_VALUE,remainingRows));
                remainingRows-=rows;
                for(int i=0;i<rows;i++){
                    long tag=in.readLong();
                    AssistRank.Row row=new AssistRank.Row(tag,feature(features,in.readInt()),in.readUTF());
                    int scores=count(in,(int)Math.min(remaining,result.indexed));
                    remaining-=scores;
                    long id=0;
                    for(int j=0;j<scores;j++){
                        id=readId(in,id);
                        int packed=in.readUnsignedShort(),score=packed&RANK_MASK;
                        var source=(packed&HAS_SOURCE)==0?row.feature:feature(features,in.readInt());
                        int raw=(packed&HAS_RAW)==0?score:in.readUnsignedByte();
                        float fit=(packed&HAS_FIT)==0?-1:in.readFloat();
                        if((packed&HAS_FIT)!=0&&(!(fit>=0&&fit<=1.00001f)||tag<=0||group!=result.known))
                            throw new IOException("Invalid example match");
                        if(source==null){
                            if(fit<0||(packed&HAS_RAW)!=0)throw new IOException("Missing recommendation source");
                        }else if(source!=row.feature&&(row.feature==null||source.category!=row.feature.category
                                ||mapped.getOrDefault(source.key(),0L)!=tag))
                            throw new IOException("Invalid recommendation source");
                        row.add(id,score,raw,source,fit);
                    }
                    group.add(row);
                }
            }
            return in.read()==-1?result:null;
        }catch(IOException error){return null;}
    }

    // Only writers share the staging name. A reader sees the old snapshot or the
    // finished replacement. A failed rename must never be reported as a cache hit.
    private static synchronized boolean write(File file,AssistEngine engine,String stamp,String ids,AssistRank.Result result){
        File pending=new File(file+".pending");
        try{
            writeContents(pending,engine,stamp,ids,result);
            Files.move(pending.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            return true;
        }catch(IOException error){
            try{Files.deleteIfExists(pending.toPath());}catch(IOException cleanup){error.addSuppressed(cleanup);}
            android.util.Log.w("AssistRecommendations","Could not write recommendation summary",error);
            return false;
        }
    }

    private static void writeContents(File pending,AssistEngine engine,String stamp,String ids,AssistRank.Result result)throws IOException{
        try(FileOutputStream raw=new FileOutputStream(pending);
            DataOutputStream out=new DataOutputStream(new BufferedOutputStream(raw))){
            out.writeInt(FORMAT);
            out.writeInt(BuildConfig.VERSION_CODE);
            out.writeUTF(engine.id);
            out.writeUTF(stamp);
            out.writeUTF(ids);
            out.writeInt(result.indexed);
            out.writeInt(result.referenceIds.size());
            long reference=0;
            for(long id:result.referenceIds){
                writeDelta(out,id-reference);
                reference=id;
            }
            out.writeInt(result.links.size());
            for(var link:result.links.entrySet()){
                out.writeUTF(link.getKey());
                out.writeLong(link.getValue());
            }
            for(List<AssistRank.Row> group:groups(result)){
                out.writeInt(group.size());
                for(AssistRank.Row row:group){
                    out.writeLong(row.tag);
                    out.writeInt(featureCode(row.feature));
                    out.writeUTF(row.title);
                    out.writeInt(row.scores.size());
                    long previous=0;
                    for(int i=0;i<row.scores.size();i++){
                        long id=row.scores.idAt(i);
                        writeDelta(out,id-previous);
                        var source=row.scores.featureAt(i);
                        int score=row.scores.scoreAt(i),rawScore=row.scores.rawAt(i);
                        if(score<0||score>RANK_MASK)throw new IOException("Invalid recommendation rank");
                        boolean adjusted=rawScore>=0&&rawScore!=score;
                        float fit=row.scores.fitAt(i);
                        out.writeShort(score|(source!=row.feature?HAS_SOURCE:0)|(adjusted?HAS_RAW:0)|(fit>=0?HAS_FIT:0));
                        if(source!=row.feature)out.writeInt(featureCode(source));
                        if(adjusted)out.writeByte(rawScore);
                        if(fit>=0)out.writeFloat(fit);
                        previous=id;
                    }
                }
            }
            out.flush();
            if(raw.getChannel().position()>MAX_BYTES)throw new IOException("Recommendation summary is too large");
            raw.getFD().sync();
        }
    }
}
