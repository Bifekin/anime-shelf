package com.animeshelf.app;

import android.content.Context;
import android.database.Cursor;
import android.os.Handler;
import android.os.Looper;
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
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Private scratch data for restoring the same review after Android recreates its activity. */
final class AssistReviewDraft {
    private static final int FORMAT=4, PREVIOUS=2, MAX_GROUPS=100_000, MAX_IMAGES=3_000_000;
    private static final long MAX_AGE=7L*24*60*60*1000;
    private static long lastCleanup;

    /** Retained by the review session. Workers own no Activity; the current screen detaches its listener. */
    static final class Queue {
        private record Snapshot(Context app,String session,String selection,AssistEngine engine,
                                Map<String,AssistStore.Confirmation> choices,long revision){}
        private final Executor executor;
        private final Handler main=new Handler(Looper.getMainLooper());
        private long revision;
        private boolean running;
        private Snapshot pending,failed;
        private String status="";
        private Runnable listener;

        Queue(){this(TaskUi.annotationWorker);}
        Queue(Executor executor){this.executor=executor;}
        void listen(Runnable callback){listener=callback;}
        void unlisten(Runnable callback){if(listener==callback)listener=null;}
        private void notifyChange(){if(listener!=null)listener.run();}
        synchronized String status(){return status;}
        synchronized boolean failed(){return failed!=null;}

        void submit(Context context,String session,String selection,AssistEngine engine,
                    Map<String,AssistStore.Confirmation> staged){
            // Confirmations freeze their lists and source maps. Never copy all image references per tap.
            var choices=new LinkedHashMap<>(staged);
            boolean start;
            synchronized(this){
                pending=new Snapshot(context.getApplicationContext(),session,selection,engine,choices,++revision);
                failed=null;
                status="待保存";
                start=!running;
                running=true;
            }
            if(start)executor.execute(this::write);
            notifyChange();
        }

        void retry(){
            synchronized(this){
                if(failed==null||running)return;
                pending=failed;
                failed=null;
                status="待保存";
                running=true;
            }
            executor.execute(this::write);
            notifyChange();
        }

        private void write(){
            Snapshot current;
            synchronized(this){
                current=pending;
                pending=null;
            }
            boolean success=false;
            try{
                save(current.app,current.session,current.selection,current.engine,current.choices);
                success=true;
            }catch(IOException|RuntimeException error){
                android.util.Log.w("AssistRecommendations","Could not save the review draft",error);
            }
            boolean again;
            synchronized(this){
                if(revision==current.revision){
                    failed=success?null:current;
                    status=success?(current.choices.isEmpty()?"":"已保存"):"保存失败 · 点击重试";
                }
                again=running=pending!=null;
            }
            // Yield the shared serial executor to any formal application already in the queue.
            if(again)executor.execute(this::write);
            else main.post(this::notifyChange);
        }
    }

    static synchronized void save(Context context,String session,String selection,AssistEngine engine,
                                  Map<String,AssistStore.Confirmation> staged)throws IOException{
        AtomicFile file=file(context,session);
        File target=file.getBaseFile();
        File pending=new File(target+".pending");
        if(staged.isEmpty()){
            file.delete();
            Files.deleteIfExists(pending.toPath());
            if(target.exists()||new File(target+".bak").exists())
                throw new IOException("无法清空核对草稿");
            return;
        }
        long imageCount=0;
        for(AssistStore.Confirmation choice:staged.values())imageCount+=choice.images.size();
        if(staged.size()>MAX_GROUPS||imageCount>MAX_IMAGES)throw new IOException("核对草稿过大");
        File dir=file.getBaseFile().getParentFile();
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("无法创建核对草稿目录");
        cleanup(dir);
        // Recover the legacy pre-API 30 backup first, so openRead cannot revive it after replacement.
        File backup=new File(target+".bak");
        if(backup.exists())replace(backup,target);
        // AtomicFile.finishWrite can return normally when renameTo fails on an existing file.
        // Use a same-directory atomic replace with a checked result for both upgrades and retries.
        try(FileOutputStream raw=new FileOutputStream(pending)){
            FilterOutputStream stream=new FilterOutputStream(raw){
                @Override public void close()throws IOException{flush();}
            };
            // Buffer uncompressed primitives too, avoiding a deflater call for each ID or flag.
            try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(stream,32768),32768))){
                out.writeInt(FORMAT);
                out.writeUTF(selection);
                out.writeUTF(engine.id);
                out.writeInt(staged.size());
                Map<Long,Integer> positions=new HashMap<>();
                List<Models.MediaItem> identities=new ArrayList<>();
                for(var entry:staged.entrySet()){
                    AssistStore.Confirmation choice=entry.getValue();
                    out.writeUTF(entry.getKey());
                    out.writeLong(choice.tag);
                    out.writeBoolean(choice.feature!=null);
                    if(choice.feature!=null)out.writeUTF(choice.feature);
                    out.writeUTF(choice.name);
                    out.writeBoolean(choice.updateMapping);
                    out.writeBoolean(choice.tracked);
                    out.writeInt(choice.images.size());
                    int decision=0;
                    for(Models.MediaItem image:choice.images){
                        Integer at=positions.get(image.id);
                        if(at==null){
                            positions.put(image.id,identities.size());
                            identities.add(image);
                            out.writeInt(-1);
                            writeIdentity(out,image);
                        }else{
                            var original=identities.get(at);
                            if(!AutoTagStore.same(original,image)||!Objects.equals(original.hash,image.hash))
                                throw new IOException("同一图片版本已变化，请重新核对");
                            out.writeInt(at);
                        }
                        if(choice.tracked){
                            String source=choice.sources.get(image.id);
                            out.writeBoolean(source!=null);
                            if(source!=null)out.writeUTF(source);
                            out.writeByte(choice.decision(decision++));
                        }
                    }
                }
            }
            raw.getFD().sync();
        }catch(IOException|RuntimeException error){
            Files.deleteIfExists(pending.toPath());
            throw error;
        }
        try{replace(pending,target);}
        finally{Files.deleteIfExists(pending.toPath());}
    }

    private static void replace(File from,File target)throws IOException{
        Files.move(from.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }

    static synchronized Map<String,AssistStore.Confirmation> read(Context context,String session,String selection,
            AssistStore store,List<Models.MediaItem> media)throws IOException{
        AtomicFile file=file(context,session);
        try(FileInputStream raw=file.openRead();
            DataInputStream in=new DataInputStream(new BufferedInputStream(new GZIPInputStream(raw,32768),32768))){
            int format=in.readInt();
            if(format<PREVIOUS||format>FORMAT)throw new IOException("无法识别核对草稿");
            if(!selection.equals(in.readUTF())||!store.engine.id.equals(in.readUTF()))return Map.of();
            if(System.currentTimeMillis()-file.getBaseFile().lastModified()>MAX_AGE)
                throw new IOException("核对草稿已过期");
            int groups=count(in,MAX_GROUPS);
            int remaining=MAX_IMAGES;
            Map<Long,Models.MediaItem> byId=new HashMap<>();
            for(Models.MediaItem image:media)byId.put(image.id,image);
            Map<String,AssistStore.Confirmation> result=new LinkedHashMap<>();
            List<Models.MediaItem> identities=new ArrayList<>();
            for(int n=0;n<groups;n++){
                String key=in.readUTF();
                long tag=in.readLong();
                String feature=in.readBoolean()?in.readUTF():null;
                String name=in.readUTF();
                boolean updateMapping=in.readBoolean();
                boolean tracked=format>=3&&in.readBoolean();
                Map<Long,String> sources=tracked?new HashMap<>():null;
                int size=count(in,remaining);
                remaining-=size;
                byte[] marks=tracked&&format>=4?new byte[size]:null;
                List<Models.MediaItem> valid=new ArrayList<>();
                for(int i=0;i<size;i++){
                    int at=format>=3?in.readInt():-1;
                    if(at< -1||at>=identities.size())throw new IOException("图片引用无效");
                    Models.MediaItem image=at<0?readIdentity(in,byId):identities.get(at);
                    if(at<0&&format>=3)identities.add(image);
                    String source=tracked&&in.readBoolean()?in.readUTF():null;
                    int mark=marks==null?0:in.readUnsignedByte();
                    if(mark>AssistStore.Confirmation.HIGH
                            ||mark==AssistStore.Confirmation.HIGH&&source==null
                            ||mark==AssistStore.Confirmation.PERSONAL&&(tag<=0||source!=null||feature!=null))
                        throw new IOException("核对依据无效");
                    if(image==null)continue;
                    if(marks!=null)marks[valid.size()]=(byte)mark;
                    valid.add(image);
                    if(source!=null)sources.put(image.id,source);
                }
                if(!valid.isEmpty())result.put(key,new AssistStore.Confirmation(tag,feature,name,valid,updateMapping,sources,
                        marks==null||valid.size()==size?marks:java.util.Arrays.copyOf(marks,valid.size())));
            }
            if(in.read()!=-1)throw new IOException("核对草稿未完整保存");
            dropApplied(store,result);
            return result;
        }catch(FileNotFoundException missing){return Map.of();}
    }

    private static void writeIdentity(DataOutputStream out,Models.MediaItem image)throws IOException{
        out.writeLong(image.id);
        out.writeUTF(image.uri);
        out.writeLong(image.size);
        out.writeLong(image.dateModified);
        out.writeInt(image.width);
        out.writeInt(image.height);
        out.writeBoolean(image.hash!=null);
        if(image.hash!=null)out.writeUTF(image.hash);
    }

    private static Models.MediaItem readIdentity(DataInputStream in,Map<Long,Models.MediaItem> byId)throws IOException{
        Models.MediaItem image=byId.get(in.readLong());
        String uri=in.readUTF();
        long bytes=in.readLong(),modified=in.readLong();
        int width=in.readInt(),height=in.readInt();
        String hash=in.readBoolean()?in.readUTF():null;
        return image!=null&&Objects.equals(uri,image.uri)&&bytes==image.size&&modified==image.dateModified
                &&width==image.width&&height==image.height&&Objects.equals(hash,image.hash)?image:null;
    }

    // A process can die after the transaction commits but before the draft is cleared.
    private static void dropApplied(AssistStore store,Map<String,AssistStore.Confirmation> decisions){
        Set<Long> tags=new HashSet<>(),ids=new HashSet<>();
        for(var choice:decisions.values())if(choice.tag>0){
            tags.add(choice.tag);
            for(var image:choice.images)ids.add(image.id);
        }
        if(tags.isEmpty())return;
        Map<Long,String> names=new HashMap<>();
        Map<Long,Set<Long>> present=new HashMap<>();
        List<Long> targets=new ArrayList<>(tags),images=new ArrayList<>(ids);
        for(int i=0;i<targets.size();i+=AssistStore.READ_PAGE){
            var part=targets.subList(i,Math.min(i+AssistStore.READ_PAGE,targets.size()));
            try(Cursor rows=store.db().rawQuery("SELECT id,name FROM tags WHERE id IN("
                    +BulkMetadataEdit.marks(part.size())+")",StackRepository.args(part))){
                while(rows.moveToNext())names.put(rows.getLong(0),rows.getString(1));
            }
        }
        for(int i=0;i<images.size();i+=AssistStore.READ_PAGE){
            var part=images.subList(i,Math.min(i+AssistStore.READ_PAGE,images.size()));
            try(Cursor rows=store.db().rawQuery("SELECT tag_id,media_id FROM media_tags WHERE media_id IN("
                    +BulkMetadataEdit.marks(part.size())+")",StackRepository.args(part))){
                while(rows.moveToNext()){
                    long id=rows.getLong(0);
                    if(tags.contains(id))present.computeIfAbsent(id,k->new HashSet<>()).add(rows.getLong(1));
                }
            }
        }
        decisions.values().removeIf(choice->choice.tag>0&&!choice.name.equals(names.get(choice.tag)));
        decisions.replaceAll((key,choice)->{
            var marked=present.get(choice.tag);
            if(marked==null)return choice;
            List<Models.MediaItem> pending=new ArrayList<>();
            Map<Long,String> sources=choice.tracked?new HashMap<>():null;
            for(var image:choice.images)if(!marked.contains(image.id)){
                pending.add(image);
                if(choice.tracked&&choice.sources.containsKey(image.id))sources.put(image.id,choice.sources.get(image.id));
            }
            return new AssistStore.Confirmation(choice.tag,choice.feature,choice.name,pending,choice.updateMapping,sources,choice.marksFor(pending));
        });
        decisions.values().removeIf(choice->choice.images.isEmpty());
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
            else if(file.isFile()&&file.getName().matches("[0-9a-f-]{36}\\.pending")&&now-file.lastModified()>MAX_AGE)
                file.delete();
        }
    }

    private AssistReviewDraft(){}
}
