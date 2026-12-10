package com.animeshelf.app;

import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.os.Build;
import android.os.SharedMemory;

import com.animeshelf.app.security.VaultCrypto;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.Semaphore;

/** The cache is disposable. Only authenticated WebP data is written to the vault folder. */
final class VaultThumbnails {
    private static final int THUMB_SIZE=256;
    private static final int MAX_THUMB_BYTES=512*1024;
    private static final int CAPTURE_LIMIT=8*1024*1024;
    private static final int PREVIEW_LIMIT=96*1024*1024;
    private static final byte[] ZERO=new byte[64*1024];
    private static final Semaphore LARGE_PREVIEWS=new Semaphore(1);
    private static final Object[] CACHE_LOCKS=new Object[32];
    static { Arrays.setAll(CACHE_LOCKS,i->new Object()); }

    private final VaultRepository vault;
    private VaultFiles folder;
    private boolean checkedFolder;

    VaultThumbnails(VaultRepository vault){this.vault=vault;}

    static final class Capture implements AutoCloseable {
        private byte[] bytes=new byte[32*1024];
        private int used;

        InputStream from(InputStream source){
            return new FilterInputStream(source){
                @Override public int read(byte[] buffer,int offset,int size)throws IOException{
                    int count=in.read(buffer,offset,size);
                    if(count>0)append(buffer,offset,count);
                    return count;
                }
                @Override public int read()throws IOException{
                    int value=in.read();
                    if(value>=0&&bytes!=null){
                        ensure(1);
                        if(bytes!=null)bytes[used++]=(byte)value;
                    }
                    return value;
                }
            };
        }

        private void append(byte[] source,int offset,int size){
            if(bytes==null)return;
            ensure(size);
            if(bytes!=null){System.arraycopy(source,offset,bytes,used,size);used+=size;}
        }

        private void ensure(int size){
            int needed=used+size;
            if(needed>CAPTURE_LIMIT){close();return;}
            if(needed>bytes.length){
                byte[] expanded=Arrays.copyOf(bytes,Math.max(needed,bytes.length*2));
                Arrays.fill(bytes,(byte)0);
                bytes=expanded;
            }
        }

        Bitmap decode()throws IOException{
            return bytes==null||used==0?null:decodeBounded(ByteBuffer.wrap(bytes,0,used),THUMB_SIZE);
        }

        @Override public void close(){if(bytes!=null){Arrays.fill(bytes,(byte)0);bytes=null;}}
    }

    private synchronized VaultFiles folder(boolean create)throws Exception{
        if(folder==null&&(!checkedFolder||create)){
            folder=vault.files.thumbnailFolder(create);
            checkedFolder=true;
        }
        return folder;
    }

    Bitmap thumbnail(JSONObject asset){
        if(!isImage(asset))return null;
        String id=asset.optString("id");
        if(!validAssetId(id))return null;
        synchronized(CACHE_LOCKS[(id.hashCode()&Integer.MAX_VALUE)%CACHE_LOCKS.length]){
            try{
                Bitmap cached=read(asset);
                if(cached!=null)return cached;
            }catch(Exception badCache){
                try{VaultFiles existing=folder(false);if(existing!=null)existing.discardThumbnail(id+".t");}
                catch(Exception ignored){}
            }
            Bitmap decoded=preview(asset,THUMB_SIZE);
            if(decoded!=null)remember(asset,decoded);
            return decoded;
        }
    }

    void rememberImport(JSONObject asset,Capture captured){
        Bitmap thumb=null;
        try{
            thumb=captured.decode();
            if(thumb!=null)remember(asset,thumb);
        }catch(Exception|OutOfMemoryError ignored){
            // Unsupported formats can still be stored without a preview.
        }finally{if(thumb!=null)thumb.recycle();}
    }

    private Bitmap read(JSONObject asset)throws Exception{
        VaultFiles files=folder(false);
        if(files==null)return null;
        try{
            byte[] sealed=StorageAccess.bytes(files.read(asset.getString("id")+".t"),MAX_THUMB_BYTES+28);
            byte[] key=thumbnailKey(asset);
            byte[] plain=null;
            try{
                plain=VaultCrypto.open(key,scope(asset),sealed);
                return decodeBounded(ByteBuffer.wrap(plain),THUMB_SIZE);
            }finally{
                Arrays.fill(key,(byte)0);
                if(plain!=null)Arrays.fill(plain,(byte)0);
            }
        }catch(java.io.FileNotFoundException missing){return null;}
    }

    private void remember(JSONObject asset,Bitmap bitmap){
        try{
            if(vault.isClosed())return;
            VaultFiles files=folder(true);
            if(files==null)return;
            ByteArrayOutputStream encoded=new ByteArrayOutputStream(24*1024){
                @Override public void close(){Arrays.fill(buf,(byte)0);}
            };
            try(encoded){
                Bitmap.CompressFormat format=Build.VERSION.SDK_INT>=30?Bitmap.CompressFormat.WEBP_LOSSY:Bitmap.CompressFormat.WEBP;
                if(!bitmap.compress(format,76,encoded)||encoded.size()>MAX_THUMB_BYTES)return;
                byte[] plain=encoded.toByteArray(),key=thumbnailKey(asset);
                try{
                    byte[] sealed=VaultCrypto.seal(key,scope(asset),plain);
                    try(OutputStream out=files.create(asset.getString("id")+".t")){out.write(sealed);}
                }finally{Arrays.fill(plain,(byte)0);Arrays.fill(key,(byte)0);}
            }
        }catch(Exception unavailable){
            // The vault can be read-only, out of space, or on an older storage provider.
        }
    }

    Bitmap preview(JSONObject asset,int bound){
        if(!isImage(asset)||vault.isClosed())return null;
        long length=asset.optJSONObject("primary").optLong("length");
        if(length<=0||length>PREVIEW_LIMIT)return null;
        boolean acquired=false;
        try{
            LARGE_PREVIEWS.acquire();
            acquired=true;
            try(SharedMemory shared=SharedMemory.create("vault-preview",(int)length)){
                ByteBuffer bytes=shared.mapReadWrite();
                try{
                    OutputStream sink=new OutputStream(){
                        @Override public void write(int b){bytes.put((byte)b);}
                        @Override public void write(byte[] value,int off,int size){bytes.put(value,off,size);}
                    };
                    vault.readObject(asset.getString("id"),"primary",asset.getJSONObject("primary"),sink);
                    bytes.flip();
                    return decodeBounded(bytes,bound);
                }finally{
                    bytes.clear();
                    while(bytes.hasRemaining())bytes.put(ZERO,0,Math.min(bytes.remaining(),ZERO.length));
                    SharedMemory.unmap(bytes);
                }
            }
        }catch(InterruptedException interrupted){
            Thread.currentThread().interrupt();return null;
        }catch(Exception|OutOfMemoryError unavailable){return null;}
        finally{if(acquired)LARGE_PREVIEWS.release();}
    }

    private static Bitmap decodeBounded(ByteBuffer bytes,int bound)throws IOException{
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes),(decoder,info,source)->{
            int width=info.getSize().getWidth(),height=info.getSize().getHeight();
            float scale=Math.min(1f,(float)bound/Math.max(width,height));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setTargetSize(Math.max(1,Math.round(width*scale)),Math.max(1,Math.round(height*scale)));
        });
    }

    private byte[] thumbnailKey(JSONObject asset)throws Exception{
        byte[] objectKey=VaultCrypto.decode(asset.getJSONObject("primary").getString("key"),32);
        try{return VaultCrypto.subkey(objectKey,scope(asset));}
        finally{Arrays.fill(objectKey,(byte)0);}
    }

    private String scope(JSONObject asset)throws Exception{
        return vault.id+"/v1/thumb/"+asset.getString("id")+"/"+asset.getJSONObject("primary").getString("object");
    }

    private static boolean isImage(JSONObject asset){
        return asset.optJSONObject("primary")!=null&&!"ORPHAN".equals(asset.optString("status"));
    }

    private static boolean validAssetId(String id){return id.matches("[0-9a-f-]{36}");}
}
