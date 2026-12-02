package com.animeshelf.app;
import android.content.Context;
import java.io.*;
import java.util.*;

public final class SelectionStore {
    static final long MAX_AGE=7L*24*60*60*1000;static long lastCleanup;
    static synchronized void cleanup(Context c,long now){
        if(now-lastCleanup<60*60*1000&&now>=lastCleanup)return;lastCleanup=now;
        File[] files=new File(c.getCacheDir(),"selections").listFiles();if(files==null)return;
        for(File file:files)if(file.isFile()&&file.getName().matches("[0-9a-f-]{36}")&&now-file.lastModified()>MAX_AGE)file.delete();
    }
    public static String save(Context c,List<Long> ids){
        cleanup(c,System.currentTimeMillis());
        String key=UUID.randomUUID().toString();File dir=new File(c.getCacheDir(),"selections");dir.mkdirs();
        try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(new File(dir,key))))){
            out.writeInt(ids.size());for(long id:ids)out.writeLong(id);
        }catch(IOException e){throw new IllegalStateException(e);}return key;
    }
    public static List<Long> read(Context c,String key)throws IOException{
        if(key==null||!key.matches("[0-9a-f-]{36}"))throw new IOException("选择记录无效");
        File file=new File(new File(c.getFilesDir(),"model-selections"),key);
        if(!file.isFile())file=new File(new File(c.getCacheDir(),"selections"),key);
        List<Long> ids=new ArrayList<>();
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(file)))){
            int n=in.readInt();if(n<0||n>1000000)throw new IOException("选择记录损坏");for(int i=0;i<n;i++)ids.add(in.readLong());
        }file.setLastModified(System.currentTimeMillis());return ids;
    }
    static synchronized void keepForModelTask(Context c,String key)throws IOException{
        if(key==null||!key.matches("[0-9a-f-]{36}"))throw new IOException("选择记录无效");
        File dir=new File(c.getFilesDir(),"model-selections"),target=new File(dir,key);
        if(target.isFile())return;
        dir.mkdirs();File source=new File(new File(c.getCacheDir(),"selections"),key);
        android.util.AtomicFile file=new android.util.AtomicFile(target);FileOutputStream out=null;
        try(FileInputStream in=new FileInputStream(source)){
            out=file.startWrite();byte[] buffer=new byte[32768];for(int n;(n=in.read(buffer))!=-1;)out.write(buffer,0,n);
            file.finishWrite(out);
        }catch(IOException e){if(out!=null)file.failWrite(out);throw e;}
    }
    static synchronized void releaseModelTask(Context c,String key){
        if(key!=null&&key.matches("[0-9a-f-]{36}"))new android.util.AtomicFile(new File(new File(c.getFilesDir(),"model-selections"),key)).delete();
    }
    static synchronized void releaseUnusedModelTask(Context context,ModelTasks tasks,String key){
        if(key!=null&&!tasks.usesSelection(key))releaseModelTask(context,key);
    }
}
