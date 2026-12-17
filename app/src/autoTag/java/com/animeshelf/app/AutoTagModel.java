package com.animeshelf.app;

import ai.onnxruntime.*;
import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import java.io.*;
import java.net.*;
import java.nio.FloatBuffer;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

final class AutoTagModel implements AutoCloseable {
    static final String DOWNLOAD="https://huggingface.co/Xenova/clip-vit-base-patch32/resolve/6ef1ebc8b0766a7a8d11b146462c99cdf74dd22d/onnx/vision_model_quantized.onnx";
    static final String SHA="583fd1110a514667812fee7d684952aaf82a99b959760c8d7dca7e0ab9839299";
    static final int SIZE=89117001, EDGE=224;
    final OrtEnvironment env=OrtEnvironment.getEnvironment();
    final OrtSession session;
    final OrtSession.SessionOptions options;
    final float[] pixels=new float[3*EDGE*EDGE];
    final int[] rgb=new int[EDGE*EDGE];

    static File file(Context c){return new File(c.getFilesDir(),AutoTagStore.MODEL+".onnx");}
    static boolean installed(Context c){return file(c).length()==SIZE;}
    AutoTagModel(Context c)throws Exception{
        if(!installed(c))throw new IOException("请先下载或导入视觉模型");
        options=new OrtSession.SessionOptions();
        try{
            options.setIntraOpNumThreads(1);
            options.setInterOpNumThreads(1);
            options.addConfigEntry("session.intra_op.allow_spinning","0");
            session=env.createSession(file(c).getAbsolutePath(),options);
        }catch(Exception e){options.close();throw e;}
    }
    static boolean install(Context c,Uri importUri,boolean mirror,BooleanSupplier stopped,IntConsumer progress)throws Exception{
        return install(c,file(c),SIZE,SHA,DOWNLOAD,importUri,mirror,stopped,progress);
    }
    static boolean install(Context c,File target,int size,String sha,String download,Uri importUri,boolean mirror,BooleanSupplier stopped,IntConsumer progress)throws Exception{
        if(importUri==null&&target.isFile()&&target.length()==size)return true;
        if(stopped.getAsBoolean())return false;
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
                        if(total!=size||!sha.equals(hex(digest.digest())))throw new IOException("模型校验失败，请重新获取指定版本");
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
    static InputStream read(Context c,Uri uri)throws IOException{
        if("file".equals(uri.getScheme()))return new FileInputStream(new File(Objects.requireNonNull(uri.getPath())));
        InputStream stream=c.getContentResolver().openInputStream(uri);
        if(stream==null)throw new IOException("无法读取图片");
        return stream;
    }
    static String digest(Context c,Uri uri,BooleanSupplier stopped,byte[] buffer)throws Exception{
        return StorageAccess.hash(c,uri,stopped,buffer);
    }
    private static String hex(byte[] hash){
        StringBuilder text=new StringBuilder(hash.length*2);for(byte b:hash){text.append(Character.forDigit((b&255)>>>4,16));text.append(Character.forDigit(b&15,16));}return text.toString();
    }
    byte[] embedding(Context c,Uri uri)throws Exception{
        ImageDecoder.Source src="file".equals(uri.getScheme())?ImageDecoder.createSource(new File(uri.getPath())):
                ImageDecoder.createSource(c.getContentResolver(),uri);
        Bitmap decoded=ImageDecoder.decodeBitmap(src,(decoder,info,ignored)->{
            int w=info.getSize().getWidth(),h=info.getSize().getHeight();
            float scale=Math.min(1f,Math.min(1f*EDGE/Math.min(w,h),1f*EDGE*3/Math.max(w,h)));
            decoder.setTargetSize(Math.max(1,Math.round(w*scale)),Math.max(1,Math.round(h*scale)));
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
        Bitmap crop=Bitmap.createBitmap(EDGE,EDGE,Bitmap.Config.ARGB_8888);
        try{
            Canvas canvas=new Canvas(crop);canvas.drawColor(Color.WHITE);
            float scale=1f*EDGE/Math.min(decoded.getWidth(),decoded.getHeight());
            float w=decoded.getWidth()*scale,h=decoded.getHeight()*scale;
            canvas.drawBitmap(decoded,null,new RectF((EDGE-w)/2,(EDGE-h)/2,(EDGE+w)/2,(EDGE+h)/2),new Paint(Paint.FILTER_BITMAP_FLAG));
            crop.getPixels(rgb,0,EDGE,0,0,EDGE,EDGE);
        }finally{decoded.recycle();crop.recycle();}
        int n=rgb.length;
        for(int i=0;i<n;i++){
            int color=rgb[i];
            pixels[i]=(((color>>16)&255)/255f-.48145466f)/.26862954f;
            pixels[n+i]=(((color>>8)&255)/255f-.4578275f)/.26130258f;
            pixels[2*n+i]=((color&255)/255f-.40821073f)/.27577711f;
        }
        try(OnnxTensor input=OnnxTensor.createTensor(env,FloatBuffer.wrap(pixels),new long[]{1,3,EDGE,EDGE});
            OrtSession.Result result=session.run(Collections.singletonMap("pixel_values",input),Collections.singleton("image_embeds"))){
            float[][] array=(float[][])result.get("image_embeds").orElseThrow().getValue();
            return AutoTagRank.quantize(array[0]);
        }
    }
    @Override public void close()throws OrtException{try{session.close();}finally{options.close();}}
}
