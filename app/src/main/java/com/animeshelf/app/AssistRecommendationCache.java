package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.AtomicFile;
import java.io.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Keeps the most recent large recommendation summary for each model. */
final class AssistRecommendationCache {
    private static final int FORMAT=1, MIN_MEDIA=512, MAX_ENTRIES=500_000, MAX_BYTES=12*1024*1024;

    static void install(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS assist_rank_revision(id INTEGER PRIMARY KEY, stamp TEXT NOT NULL)");
        db.execSQL("INSERT OR IGNORE INTO assist_rank_revision(id,stamp) VALUES(1,lower(hex(randomblob(16))))");
        for(String table:List.of("tags","tag_aliases","tag_groups","tag_group_items","media_tags","autotag_excluded",
                "assist_mapping","assist_personal","assist_rejected","assist_ignore_tags","assist_ignore_features")){
            watch(db,table,"INSERT","");
            watch(db,table,"UPDATE","");
            watch(db,table,"DELETE","");
        }
        for(AssistEngine engine:AssistEngine.values()){
            watch(db,engine.table,"INSERT","");
            watch(db,engine.table,"UPDATE","");
            watch(db,engine.table,"DELETE","");
        }
        watch(db,"media","INSERT","");
        watch(db,"media","DELETE","");
        List<String> columns=List.of("id","uri","size","date_modified","width","height","deleted","excluded","offline","is_video");
        String changed=String.join(" OR ",columns.stream().map(c->"OLD."+c+" IS NOT NEW."+c).toArray(String[]::new));
        watch(db,"media","UPDATE"," OF "+String.join(",",columns)," WHEN "+changed);
    }

    private static void watch(SQLiteDatabase db,String table,String operation,String columns){
        watch(db,table,operation,columns,"");
    }

    private static void watch(SQLiteDatabase db,String table,String operation,String columns,String condition){
        db.execSQL("CREATE TRIGGER IF NOT EXISTS assist_rank_"+table+"_"+operation+" AFTER "
                +operation+columns+" ON "+table+condition
                +" BEGIN UPDATE assist_rank_revision SET stamp=lower(hex(randomblob(16))) WHERE id=1; END");
    }

    static String revision(SQLiteDatabase db){
        try(Cursor row=db.rawQuery("SELECT stamp FROM assist_rank_revision WHERE id=1",null)){
            if(!row.moveToFirst())throw new IllegalStateException("Recommendation revision is missing");
            return row.getString(0);
        }
    }

    static AssistRank.Result recommend(Context context,AssistStore store,List<AssistRank.Feature> features,
                                       List<Models.MediaItem> media,BooleanSupplier stopped){
        if(media.size()<MIN_MEDIA)return AssistRank.recommend(store,features,media,stopped);
        String stamp=revision(store.db()), ids=selectionKey(media);
        AtomicFile file=new AtomicFile(new File(context.getCacheDir(),"assist-summary-"+store.engine.name()+".bin"));
        AssistRank.Result cached=read(file,store.engine,stamp,ids,features,media.size());
        if(cached!=null&&stamp.equals(revision(store.db())))return cached;
        AssistRank.Result result=AssistRank.recommend(store,features,media,stopped);
        if(!stopped.getAsBoolean()&&stamp.equals(revision(store.db())))write(file,store.engine,stamp,ids,result);
        return result;
    }

    private static String selectionKey(List<Models.MediaItem> media){
        try{
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            byte[] word=new byte[Long.BYTES];
            for(Models.MediaItem image:media){
                long id=image.id;
                for(int i=0;i<word.length;i++){word[i]=(byte)id;id>>>=8;}
                digest.update(word);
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
        if(code==-1)return AssistRank.R16;
        if(code==-2)return AssistRank.R18;
        if(code<0||code>features.size())throw new IOException("Invalid recommendation feature");
        return features.get(code-1);
    }

    private static int featureCode(AssistRank.Feature feature){
        if(feature==null)return 0;
        if(feature==AssistRank.R16)return -1;
        if(feature==AssistRank.R18)return -2;
        return feature.id+1;
    }

    private static AssistRank.Result read(AtomicFile file,AssistEngine engine,String stamp,String ids,
                                         List<AssistRank.Feature> features,int mediaCount){
        if(file.getBaseFile().length()>MAX_BYTES)return null;
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(file.openRead()))){
            if(in.readInt()!=FORMAT||in.readInt()!=BuildConfig.VERSION_CODE||!engine.id.equals(in.readUTF())
                    ||!stamp.equals(in.readUTF())||!ids.equals(in.readUTF()))return null;
            AssistRank.Result result=new AssistRank.Result();
            result.indexed=count(in,mediaCount);
            int links=count(in,MAX_ENTRIES), remaining=MAX_ENTRIES-links;
            java.util.Map<String,Long> mapped=new java.util.HashMap<>();
            for(int i=0;i<links;i++)mapped.put(in.readUTF(),in.readLong());
            result.links=mapped;
            for(List<AssistRank.Row> group:groups(result)){
                int rows=count(in,remaining);
                remaining-=rows;
                for(int i=0;i<rows;i++){
                    long tag=in.readLong();
                    AssistRank.Row row=new AssistRank.Row(tag,feature(features,in.readInt()),in.readUTF());
                    int scores=count(in,Math.min(remaining,mediaCount));
                    remaining-=scores;
                    for(int j=0;j<scores;j++)row.scores.put(in.readLong(),in.readInt());
                    group.add(row);
                }
            }
            return in.read()==-1?result:null;
        }catch(IOException error){return null;}
    }

    private static void write(AtomicFile file,AssistEngine engine,String stamp,String ids,AssistRank.Result result){
        long entries=result.links.size();
        for(List<AssistRank.Row> group:groups(result)){
            entries+=group.size();
            for(AssistRank.Row row:group)entries+=row.scores.size();
        }
        if(entries>MAX_ENTRIES)return;
        FileOutputStream raw=null;
        try{
            raw=file.startWrite();
            DataOutputStream out=new DataOutputStream(new BufferedOutputStream(raw));
            out.writeInt(FORMAT);
            out.writeInt(BuildConfig.VERSION_CODE);
            out.writeUTF(engine.id);
            out.writeUTF(stamp);
            out.writeUTF(ids);
            out.writeInt(result.indexed);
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
                    for(var score:row.scores.entrySet()){
                        out.writeLong(score.getKey());
                        out.writeInt(score.getValue());
                    }
                }
            }
            out.flush();
            if(raw.getChannel().position()>MAX_BYTES)throw new IOException("Recommendation summary is too large");
            file.finishWrite(raw);
        }catch(IOException error){if(raw!=null)file.failWrite(raw);}
    }
}
