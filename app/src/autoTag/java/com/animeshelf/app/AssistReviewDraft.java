package com.animeshelf.app;

import android.content.Context;
import android.util.AtomicFile;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Private scratch data for restoring the same review after Android recreates its activity. */
final class AssistReviewDraft {
    private static final int FORMAT=2, MAX_GROUPS=100_000, MAX_IMAGES=3_000_000;
    private static final long MAX_AGE=7L*24*60*60*1000;
    private static long lastCleanup;

    static synchronized void save(Context context,String session,String selection,AssistEngine engine,
                                  Map<String,AssistStore.Confirmation> staged)throws IOException{
        AtomicFile file=file(context,session);
        if(staged.isEmpty()){
            file.delete();
            return;
        }
        long imageCount=0;
        for(AssistStore.Confirmation choice:staged.values())imageCount+=choice.images.size();
        if(staged.size()>MAX_GROUPS||imageCount>MAX_IMAGES)throw new IOException("核对草稿过大");
        File dir=file.getBaseFile().getParentFile();
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("无法创建核对草稿目录");
        cleanup(dir);
        FileOutputStream raw=file.startWrite();
        try{
            // AtomicFile owns the descriptor and syncs it before replacing the previous draft.
            FilterOutputStream stream=new FilterOutputStream(raw){
                @Override public void close()throws IOException{flush();}
            };
            try(DataOutputStream out=new DataOutputStream(new GZIPOutputStream(new BufferedOutputStream(stream)))){
                out.writeInt(FORMAT);
                out.writeUTF(selection);
                out.writeUTF(engine.id);
                out.writeInt(staged.size());
                for(var entry:staged.entrySet()){
                    AssistStore.Confirmation choice=entry.getValue();
                    out.writeUTF(entry.getKey());
                    out.writeLong(choice.tag);
                    out.writeBoolean(choice.feature!=null);
                    if(choice.feature!=null)out.writeUTF(choice.feature);
                    out.writeUTF(choice.name);
                    out.writeBoolean(choice.updateMapping);
                    out.writeInt(choice.images.size());
                    for(Models.MediaItem image:choice.images){
                        out.writeLong(image.id);
                        out.writeUTF(image.uri);
                        out.writeLong(image.size);
                        out.writeLong(image.dateModified);
                        out.writeInt(image.width);
                        out.writeInt(image.height);
                        out.writeBoolean(image.hash!=null);
                        if(image.hash!=null)out.writeUTF(image.hash);
                    }
                }
            }
            file.finishWrite(raw);
        }catch(IOException|RuntimeException error){
            file.failWrite(raw);
            throw error;
        }
    }

    static synchronized Map<String,AssistStore.Confirmation> read(Context context,String session,String selection,
            AssistStore store,List<Models.MediaItem> media)throws IOException{
        AtomicFile file=file(context,session);
        try(FileInputStream raw=file.openRead();
            DataInputStream in=new DataInputStream(new GZIPInputStream(new BufferedInputStream(raw)))){
            if(in.readInt()!=FORMAT||!selection.equals(in.readUTF())||!store.engine.id.equals(in.readUTF()))return Map.of();
            int groups=count(in,MAX_GROUPS);
            int remaining=MAX_IMAGES;
            Map<Long,Models.MediaItem> byId=new HashMap<>();
            for(Models.MediaItem image:media)byId.put(image.id,image);
            Map<String,AssistStore.Confirmation> result=new LinkedHashMap<>();
            for(int n=0;n<groups;n++){
                String key=in.readUTF();
                long tag=in.readLong();
                String feature=in.readBoolean()?in.readUTF():null;
                String name=in.readUTF();
                boolean updateMapping=in.readBoolean();
                int size=count(in,remaining);
                remaining-=size;
                List<Models.MediaItem> valid=new ArrayList<>();
                for(int i=0;i<size;i++){
                    Models.MediaItem image=byId.get(in.readLong());
                    String uri=in.readUTF();
                    long bytes=in.readLong(),modified=in.readLong();
                    int width=in.readInt(),height=in.readInt();
                    String hash=in.readBoolean()?in.readUTF():null;
                    if(image!=null&&Objects.equals(uri,image.uri)&&bytes==image.size&&modified==image.dateModified
                            &&width==image.width&&height==image.height&&Objects.equals(hash,image.hash))valid.add(image);
                }
                Models.Tag current=tag>0?store.library.getTag(tag):null;
                if(!valid.isEmpty()&&(tag==0||(current!=null&&name.equals(current.name))))
                    result.put(key,new AssistStore.Confirmation(tag,feature,name,valid,updateMapping));
            }
            if(in.read()!=-1)throw new IOException("核对草稿未完整保存");
            return result;
        }catch(FileNotFoundException missing){return Map.of();}
    }

    private static int count(DataInputStream in,int limit)throws IOException{
        int count=in.readInt();
        if(count<0||count>limit)throw new IOException("核对草稿格式无效");
        return count;
    }

    private static AtomicFile file(Context context,String session)throws IOException{
        if(session==null||!session.matches("[0-9a-f-]{36}"))throw new IOException("核对会话无效");
        return new AtomicFile(new File(new File(context.getFilesDir(),"assist-review-drafts"),session));
    }

    private static void cleanup(File dir){
        long now=System.currentTimeMillis();
        if(now>=lastCleanup&&now-lastCleanup<60*60*1000)return;
        lastCleanup=now;
        File[] files=dir.listFiles();
        if(files==null)return;
        for(File file:files){
            if(file.isFile()&&file.getName().matches("[0-9a-f-]{36}")&&now-file.lastModified()>MAX_AGE)
                new AtomicFile(file).delete();
        }
    }

    private AssistReviewDraft(){}
}
