package com.animeshelf.app;

import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/** Explicit imports are always verified, even if the old file happens to have the right length. */
public final class ModelFiles {
    private ModelFiles() {}

    public static boolean install(Context c,File target,long size,String sha,String download,
                                  Uri importUri,boolean mirror,BooleanSupplier stopped,IntConsumer progress)throws Exception{
        if(importUri==null&&target.isFile()&&target.length()==size)return true;
        if(stopped.getAsBoolean())return false;
        if(importUri==null && download==null) throw new IOException("请导入 "+target.getName());
        HttpURLConnection connection=null;
        try{
            InputStream stream=null;
            URL next=importUri!=null?null:new URL(mirror?download.replace("https://huggingface.co/","https://hf-mirror.com/"):download);
            if(importUri!=null)stream=read(c,importUri);
            else for(int redirects=0;redirects<8;redirects++){
                if(stopped.getAsBoolean())return false;
                if(!"https".equals(next.getProtocol()))throw new IOException("模型下载地址必须使用 HTTPS");
                connection=(HttpURLConnection)next.openConnection();
                connection.setInstanceFollowRedirects(false);connection.setConnectTimeout(15000);connection.setReadTimeout(12000);
                int status=connection.getResponseCode();
                if(status==200){stream=connection.getInputStream();break;}
                String location=connection.getHeaderField("Location");connection.disconnect();connection=null;
                if(status<300||status>=400||location==null)throw new IOException("模型下载失败（"+status+"）");
                next=new URL(next,location);
            }
            if(stream==null)throw new IOException("无法读取模型文件");
            File partial=null;
            try{
                try(InputStream in=stream){
                    partial=File.createTempFile("model-", ".partial",target.getAbsoluteFile().getParentFile());
                    try(FileOutputStream out=new FileOutputStream(partial)){
                        MessageDigest digest=MessageDigest.getInstance("SHA-256");
                        byte[] buf=new byte[128*1024];int length,last=-1;long total=0;
                        while((length=in.read(buf))!=-1){
                            if(stopped.getAsBoolean())return false;
                            total+=length;
                            if(total>size)throw new IOException("模型文件大小不符");
                            digest.update(buf,0,length);out.write(buf,0,length);
                            int percent=(int)(100L*total/size);
                            if(percent!=last){last=percent;progress.accept(percent);}
                        }
                        if(total!=size||!sha.equals(StorageAccess.hex(digest.digest())))throw new IOException("模型校验失败，请重新获取指定版本");
                        out.getFD().sync();
                    }
                }
                if(stopped.getAsBoolean())return false;
                java.nio.file.Files.move(partial.toPath(),target.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                return true;
            }finally{if(partial!=null)partial.delete();}
        }finally{if(connection!=null)connection.disconnect();}
    }
    private static InputStream read(Context c,Uri uri)throws IOException{
        if("file".equals(uri.getScheme()))return new FileInputStream(new File(Objects.requireNonNull(uri.getPath())));
        InputStream stream=c.getContentResolver().openInputStream(uri);
        if(stream==null)throw new IOException("无法读取模型文件");
        return stream;
    }
}
