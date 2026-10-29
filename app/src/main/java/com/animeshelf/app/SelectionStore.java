package com.animeshelf.app;
import android.content.Context;
import java.io.*;
import java.util.*;

final class SelectionStore {
    static final long MAX_AGE=7L*24*60*60*1000;static long lastCleanup;
    static synchronized void cleanup(Context c,long now){
        if(now-lastCleanup<60*60*1000&&now>=lastCleanup)return;lastCleanup=now;
        File[] files=new File(c.getCacheDir(),"selections").listFiles();if(files==null)return;
        for(File file:files)if(file.isFile()&&file.getName().matches("[0-9a-f-]{36}")&&now-file.lastModified()>MAX_AGE)file.delete();
    }
    static String save(Context c,List<Long> ids){
        cleanup(c,System.currentTimeMillis());
        String key=UUID.randomUUID().toString();File dir=new File(c.getCacheDir(),"selections");dir.mkdirs();
        try(DataOutputStream out=new DataOutputStream(new FileOutputStream(new File(dir,key)))){
            out.writeInt(ids.size());for(long id:ids)out.writeLong(id);
        }catch(IOException e){throw new IllegalStateException(e);}return key;
    }
    static List<Long> read(Context c,String key)throws IOException{
        if(key==null||!key.matches("[0-9a-f-]{36}"))throw new IOException("选择记录无效");
        List<Long> ids=new ArrayList<>();
        try(DataInputStream in=new DataInputStream(new FileInputStream(new File(new File(c.getCacheDir(),"selections"),key)))){
            int n=in.readInt();if(n<0||n>1000000)throw new IOException("选择记录损坏");for(int i=0;i<n;i++)ids.add(in.readLong());
        }new File(new File(c.getCacheDir(),"selections"),key).setLastModified(System.currentTimeMillis());return ids;
    }
}
