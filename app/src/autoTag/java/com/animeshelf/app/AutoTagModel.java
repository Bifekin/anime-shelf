package com.animeshelf.app;

import ai.onnxruntime.*;
import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import java.io.*;
import java.nio.FloatBuffer;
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
        return ModelFiles.install(c,file(c),SIZE,SHA,DOWNLOAD,importUri,mirror,stopped,progress);
    }
    static String digest(Context c,Uri uri,BooleanSupplier stopped,byte[] buffer)throws Exception{
        return StorageAccess.hash(c,uri,stopped,buffer);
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
