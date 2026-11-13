package com.animeshelf.app;

import ai.onnxruntime.*;
import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import java.io.*;
import java.nio.FloatBuffer;
import java.util.*;
import java.util.function.*;

final class WdModel implements AutoCloseable {
    static final String URL="https://huggingface.co/SmilingWolf/wd-vit-tagger-v3/resolve/790b0e9/model.onnx";
    static final String SHA="35f23693620b668f4d53fd3c62bf65e40af739bc52c7eb0fbc49258b58d065b6";
    static final int SIZE=378536310, EDGE=448, OUTPUT=10861;
    static File file(Context c){return new File(c.getFilesDir(),AssistStore.MODEL+".onnx");}
    static boolean installed(Context c){return file(c).length()==SIZE;}
    static boolean install(Context c,Uri uri,boolean mirror,BooleanSupplier stop,IntConsumer progress)throws Exception{
        return AutoTagModel.install(c,file(c),SIZE,SHA,URL,uri,mirror,stop,progress);
    }
    private final OrtEnvironment env=OrtEnvironment.getEnvironment();
    private final OrtSession session;
    private final OrtSession.SessionOptions options=new OrtSession.SessionOptions();
    private final float[] input=new float[EDGE*EDGE*3];
    private final int[] colors=new int[EDGE*EDGE];
    WdModel(Context context)throws Exception{
        try{
            options.setIntraOpNumThreads(1);options.setInterOpNumThreads(1);
            options.addConfigEntry("session.intra_op.allow_spinning","0");
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT);
            options.setMemoryPatternOptimization(false);
            session=env.createSession(file(context).getAbsolutePath(),options);
        }catch(Exception|OutOfMemoryError e){options.close();throw e;}
    }
    byte[] infer(Context context,Uri uri)throws Exception{
        ImageDecoder.Source source="file".equals(uri.getScheme())?ImageDecoder.createSource(new File(Objects.requireNonNull(uri.getPath()))):
                ImageDecoder.createSource(context.getContentResolver(),uri);
        Bitmap original=ImageDecoder.decodeBitmap(source,(decoder,info,ignored)->{
            int width=info.getSize().getWidth(),height=info.getSize().getHeight();
            float scale=Math.min(1f,2f*EDGE/Math.max(width,height));
            decoder.setTargetSize(Math.max(1,Math.round(width*scale)),Math.max(1,Math.round(height*scale)));
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
        Bitmap square=Bitmap.createBitmap(EDGE,EDGE,Bitmap.Config.ARGB_8888);
        try{
            Canvas canvas=new Canvas(square);canvas.drawColor(Color.WHITE);
            float scale=1f*EDGE/Math.max(original.getWidth(),original.getHeight());
            float w=scale*original.getWidth(),h=scale*original.getHeight();
            canvas.drawBitmap(original,null,new RectF((EDGE-w)/2,(EDGE-h)/2,(EDGE+w)/2,(EDGE+h)/2),new Paint(Paint.FILTER_BITMAP_FLAG));
            square.getPixels(colors,0,EDGE,0,0,EDGE,EDGE);
        }finally{original.recycle();square.recycle();}
        for(int i=0;i<colors.length;i++){int p=colors[i];input[i*3]=p&255;input[i*3+1]=(p>>8)&255;input[i*3+2]=(p>>16)&255;}
        try(OnnxTensor tensor=OnnxTensor.createTensor(env,FloatBuffer.wrap(input),new long[]{1,EDGE,EDGE,3});
            OrtSession.Result result=session.run(Collections.singletonMap("input",tensor),Collections.singleton("output"))){
            float[] output=((float[][])result.get("output").orElseThrow().getValue())[0];
            if(output.length!=OUTPUT)throw new IOException("模型输出与词表不一致");
            byte[] scores=new byte[OUTPUT];
            for(int i=0;i<OUTPUT;i++)scores[i]=(byte)Math.round(255*Math.max(0,Math.min(1,output[i])));
            return AssistStore.pack(scores);
        }
    }
    @Override public void close()throws OrtException{try{session.close();}finally{options.close();}}
}
