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
    static final String PIXAI_URL="https://huggingface.co/Mexes/pixai-tagger-v1.0-onnx-fp32-fp16-int8/resolve/0800778/model_int8.onnx";
    static final String PIXAI_SHA="71b78283846a3a5e6f9ad5a492f50bcf68013faee6e9e5ad8847c5cee4c79f8b";
    static final int SIZE=378536310, PIXAI_SIZE=548285507;
    static File file(Context c,AssistEngine engine){return new File(c.getFilesDir(),engine.id+".onnx");}
    static boolean installed(Context c,AssistEngine engine){return file(c,engine).length()==(engine==AssistEngine.WD?SIZE:PIXAI_SIZE);}
    static boolean install(Context c,AssistEngine engine,Uri uri,boolean mirror,BooleanSupplier stop,IntConsumer progress)throws Exception{
        return engine==AssistEngine.WD?AutoTagModel.install(c,file(c,engine),SIZE,SHA,URL,uri,mirror,stop,progress):
                AutoTagModel.install(c,file(c,engine),PIXAI_SIZE,PIXAI_SHA,PIXAI_URL,uri,mirror,stop,progress);
    }
    private final OrtEnvironment env=OrtEnvironment.getEnvironment();
    private final OrtSession session;
    private final OrtSession.SessionOptions options=new OrtSession.SessionOptions();
    private final AssistEngine engine;
    private final int edge;
    private final boolean pixai;
    private final float[] input;
    private final int[] colors;
    private OrtSession.RunOptions activeRun;
    WdModel(Context context,AssistEngine engine)throws Exception{
        this.engine=engine;pixai=engine==AssistEngine.PIXAI;edge=pixai?1008:448;
        input=new float[edge*edge*3];colors=new int[edge*edge];
        try{
            options.setIntraOpNumThreads(1);options.setInterOpNumThreads(1);
            options.addConfigEntry("session.intra_op.allow_spinning","0");
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT);
            options.setMemoryPatternOptimization(false);
            session=env.createSession(file(context,engine).getAbsolutePath(),options);
        }catch(Exception|OutOfMemoryError e){options.close();throw e;}
    }
    synchronized void cancel(){
        if(activeRun!=null)try{activeRun.setTerminate(true);}catch(OrtException ignored){}
    }
    byte[] infer(Context context,Uri uri,BooleanSupplier stopped)throws Exception{
        ImageDecoder.Source source="file".equals(uri.getScheme())?ImageDecoder.createSource(new File(Objects.requireNonNull(uri.getPath()))):
                ImageDecoder.createSource(context.getContentResolver(),uri);
        Bitmap original=ImageDecoder.decodeBitmap(source,(decoder,info,ignored)->{
            int width=info.getSize().getWidth(),height=info.getSize().getHeight();
            float scale=Math.min(1f,2f*edge/Math.max(width,height));
            decoder.setTargetSize(Math.max(1,Math.round(width*scale)),Math.max(1,Math.round(height*scale)));
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
        Bitmap square=Bitmap.createBitmap(edge,edge,Bitmap.Config.ARGB_8888);
        try{
            Canvas canvas=new Canvas(square);canvas.drawColor(pixai?Color.BLACK:Color.WHITE);
            float scale=1f*edge/Math.max(original.getWidth(),original.getHeight());
            float w=scale*original.getWidth(),h=scale*original.getHeight();
            canvas.drawBitmap(original,null,new RectF((edge-w)/2,(edge-h)/2,(edge+w)/2,(edge+h)/2),new Paint(Paint.FILTER_BITMAP_FLAG));
            square.getPixels(colors,0,edge,0,0,edge,edge);
        }finally{original.recycle();square.recycle();}
        int n=colors.length;
        for(int i=0;i<n;i++){
            int p=colors[i];
            if(pixai){input[i]=((p>>16)&255)/127.5f-1;input[n+i]=((p>>8)&255)/127.5f-1;input[2*n+i]=(p&255)/127.5f-1;}
            else{input[i*3]=p&255;input[i*3+1]=(p>>8)&255;input[i*3+2]=(p>>16)&255;}
        }
        String name=pixai?"prediction":"output";
        try(OnnxTensor tensor=OnnxTensor.createTensor(env,FloatBuffer.wrap(input),pixai?new long[]{1,3,edge,edge}:new long[]{1,edge,edge,3});
            OrtSession.RunOptions run=new OrtSession.RunOptions()){
            synchronized(this){if(stopped.getAsBoolean())return null;activeRun=run;}
            try(OrtSession.Result result=session.run(Collections.singletonMap("input",tensor),Collections.singleton(name),run)){
                float[] output=((float[][])result.get(name).orElseThrow().getValue())[0];
                if(output.length!=engine.outputs)throw new IOException("模型输出与词表不一致");
                byte[] scores=new byte[engine.outputs];
                for(int i=0;i<scores.length;i++)scores[i]=(byte)Math.round(255*Math.max(0,Math.min(1,output[i])));
                return AssistStore.pack(scores);
            }finally{synchronized(this){activeRun=null;}}
        }
    }
    @Override public void close()throws OrtException{try{session.close();}finally{options.close();}}
}
