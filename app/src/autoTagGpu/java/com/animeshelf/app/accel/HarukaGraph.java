package com.animeshelf.app.accel;

import android.content.Context;
import com.animeshelf.app.AssistEngine;
import com.animeshelf.app.AssistModel;
import java.io.*;
import java.security.MessageDigest;

/** Static graph shares verified raw weights with the original download. */
public final class HarukaGraph {
    public static final String SHA="2acb6b781d1b1ec41cad43cce085e7b8c88067e2b7f9820c2760244efffe7ce3";
    public static File file(Context c,AssistEngine engine)throws Exception{
        if(!engine.haruka()||!AssistModel.installed(c,engine))throw new IOException("请先导入 "+engine.shortTitle()+" 模型");
        String sha=SHA;
        String asset="haruka-qnn.onnx";
        File target=new File(c.getFilesDir(),"haruka-qnn-"+sha.substring(0,12)+".onnx");
        if(target.isFile()&&sha.equals(digest(target)))return target;
        File temporary=new File(c.getFilesDir(),target.getName()+".tmp");
        try(InputStream in=c.getAssets().open(asset);FileOutputStream out=new FileOutputStream(temporary)){
            byte[] buffer=new byte[128*1024];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);out.getFD().sync();
        }
        if(!sha.equals(digest(temporary))||!temporary.renameTo(target))throw new IOException("Haruka 加速图校验失败");
        return target;
    }
    static File compiled(Context context,AssistEngine engine,String backend){
        return new File(context.getFilesDir(),"haruka-compiled-"+AccelerationPolicy.revision(engine)+"-"
                +Integer.toHexString(android.os.Build.FINGERPRINT.hashCode())+"-"+backend+".onnx");
    }
    static boolean ready(Context context,AssistEngine engine,String backend){
        if(!"NPU".equals(backend)&&!"GPU".equals(backend))return false;
        File cache=compiled(context,engine,backend);
        return cache.isFile()&&cache.length()>0&&new File(cache.getPath()+".ready").isFile();
    }
    static String digest(File file)throws Exception{
        MessageDigest hash=MessageDigest.getInstance("SHA-256");byte[] buffer=new byte[128*1024];
        try(InputStream in=new FileInputStream(file)){int n;while((n=in.read(buffer))!=-1)hash.update(buffer,0,n);}
        // HexFormat is unavailable on Android 10.
        StringBuilder value=new StringBuilder(64);for(byte b:hash.digest())value.append(String.format(java.util.Locale.ROOT,"%02x",b&255));return value.toString();
    }
}
