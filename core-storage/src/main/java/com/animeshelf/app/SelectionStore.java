package com.animeshelf.app;
import android.content.Context;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.*;
import java.util.regex.Pattern;

public final class SelectionStore {
    static final long MAX_AGE=7L*24*60*60*1000;static long lastCleanup;
    private static final int MAX_COUNT=1_000_000;
    private static final int CHUNK_LONGS=8192;
    private static final Pattern KEY=Pattern.compile("[0-9a-f-]{36}");

    private static boolean validKey(String key){
        return key!=null&&KEY.matcher(key).matches();
    }

    static synchronized void cleanup(Context c,long now){
        if(now-lastCleanup<60*60*1000&&now>=lastCleanup)return;lastCleanup=now;
        File[] files=new File(c.getCacheDir(),"selections").listFiles();if(files==null)return;
        for(File file:files)if(file.isFile()&&validKey(file.getName())&&now-file.lastModified()>MAX_AGE)file.delete();
    }

    public static String save(Context c,List<Long> ids){
        cleanup(c,System.currentTimeMillis());
        String key=UUID.randomUUID().toString();File dir=new File(c.getCacheDir(),"selections");dir.mkdirs();
        int n=ids.size();
        try(OutputStream out=new FileOutputStream(new File(dir,key))){
            byte[] buf=new byte[Math.min(CHUNK_LONGS,Math.max(1,n))*8+4];
            ByteBuffer bb=ByteBuffer.wrap(buf);
            bb.putInt(n);
            int offset=0;
            while(offset<n){
                int batch=Math.min(CHUNK_LONGS,n-offset);
                for(int i=0;i<batch;i++)bb.putLong(ids.get(offset+i));
                out.write(buf,0,bb.position());
                bb.clear();
                offset+=batch;
            }
            if(bb.position()>0)out.write(buf,0,bb.position());
        }catch(IOException e){throw new IllegalStateException(e);}return key;
    }

    public static String save(Context c,long[] ids){
        return save(c,ids,ids==null?0:ids.length);
    }

    static String save(Context c,long[] ids,int n){
        if(n<0||n>(ids==null?0:ids.length))throw new IllegalArgumentException("无效的选集长度");
        cleanup(c,System.currentTimeMillis());
        String key=UUID.randomUUID().toString();File dir=new File(c.getCacheDir(),"selections");dir.mkdirs();
        try(OutputStream out=new FileOutputStream(new File(dir,key))){
            // Reuse the same payload view. Only the first write includes the big-endian count.
            byte[] buf=new byte[Integer.BYTES+Math.min(CHUNK_LONGS,n)*Long.BYTES];
            LongBuffer payload=ByteBuffer.wrap(buf).putInt(n).asLongBuffer();
            if(n==0)out.write(buf);
            for(int offset=0;offset<n;){
                int batch=Math.min(CHUNK_LONGS,n-offset);
                payload.clear();
                payload.put(ids,offset,batch);
                int start=offset==0?0:Integer.BYTES;
                out.write(buf,start,Integer.BYTES+batch*Long.BYTES-start);
                offset+=batch;
            }
        }catch(IOException e){throw new IllegalStateException(e);}return key;
    }

    private static File resolveFile(Context c,String key)throws IOException{
        if(!validKey(key))throw new IOException("选择记录无效");
        File file=new File(new File(c.getFilesDir(),"model-selections"),key);
        if(!file.isFile())file=new File(new File(c.getCacheDir(),"selections"),key);
        return file;
    }

    /** Only used before the viewer has taken ownership of a new search selection. */
    public static void discardPreview(Context context,String key){
        if(!validKey(key))return;
        File file=new File(new File(context.getCacheDir(),"selections"),key);
        if(file.exists()&&!file.delete())android.util.Log.w("SelectionStore","Preview cleanup deferred");
    }

    public static long[] readArray(Context c,String key)throws IOException{
        File file=resolveFile(c,key);
        long[] ids;
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(file)))){
            int n=in.readInt();
            if(n<0||n>MAX_COUNT)throw new IOException("选择记录损坏");
            ids=new long[n];
            if(n>0){
                int chunkLongs=Math.min(CHUNK_LONGS,n);
                byte[] buf=new byte[chunkLongs*8];
                LongBuffer payload=ByteBuffer.wrap(buf).asLongBuffer();
                int offset=0;
                while(offset<n){
                    int batch=Math.min(chunkLongs,n-offset);
                    in.readFully(buf,0,batch*8);
                    payload.clear();
                    payload.get(ids,offset,batch);
                    offset+=batch;
                }
            }
        }
        file.setLastModified(System.currentTimeMillis());
        return ids;
    }

    public static List<Long> read(Context c,String key)throws IOException{
        long[] raw=readArray(c,key);
        List<Long> ids=new ArrayList<>(raw.length);
        for(long id:raw)ids.add(id);
        return ids;
    }
    static synchronized void keepForModelTask(Context c,String key)throws IOException{
        if(!validKey(key))throw new IOException("选择记录无效");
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
        if(validKey(key))new android.util.AtomicFile(new File(new File(c.getFilesDir(),"model-selections"),key)).delete();
    }
    static synchronized void releaseUnusedModelTask(Context context,java.util.function.Predicate<String> inUse,String key){
        if(key!=null&&!inUse.test(key))releaseModelTask(context,key);
    }
}
