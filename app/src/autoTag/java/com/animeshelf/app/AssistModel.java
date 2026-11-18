package com.animeshelf.app;

import ai.onnxruntime.*;
import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.*;
import java.util.function.*;

final class AssistModel implements TagInference {
    static final String PIXAI_URL="https://huggingface.co/Mexes/pixai-tagger-v1.0-onnx-fp32-fp16-int8/resolve/0800778/model_int8.onnx";
    static final String PIXAI_SHA="71b78283846a3a5e6f9ad5a492f50bcf68013faee6e9e5ad8847c5cee4c79f8b";
    static final String HARUKA_URL="https://huggingface.co/KaraKaraWitch/haruka-tagger/resolve/a65f3de8a32da3a40eec6b41bd45b47ad1a1e7be/haruka-tagger.onnx";
    static final String HARUKA_SHA="b28b2297e3b17609ee4f1bb211f4f84906cfa9b35fad7f51a99bd492c774d2f5";
    static final String LARGE_URL="https://huggingface.co/KaraKaraWitch/haruka-tagger-large/resolve/b52a430be90818f51cf961207da64bc35326d650/haruka-tagger.onnx";
    static final String LARGE_SHA="e97dc5be1d3fa8a38b4bd4dffe8702b2bdc0be5757e4be6531a459b5995a8fa2";
    static final int PIXAI_SIZE=548285507, HARUKA_SIZE=822251226, LARGE_SIZE=1710854826;
    static File file(Context c,AssistEngine engine){return new File(c.getFilesDir(),engine.id+".onnx");}
    static int size(AssistEngine engine){return switch(engine){case PIXAI->PIXAI_SIZE;case HARUKA->HARUKA_SIZE;case HARUKA_LARGE->LARGE_SIZE;};}
    static boolean installed(Context c,AssistEngine engine){return file(c,engine).length()==size(engine);}
    static boolean install(Context c,AssistEngine engine,Uri uri,boolean mirror,BooleanSupplier stop,IntConsumer progress)throws Exception{
        return AutoTagModel.install(c,file(c,engine),size(engine),
                switch(engine){case PIXAI->PIXAI_SHA;case HARUKA->HARUKA_SHA;case HARUKA_LARGE->LARGE_SHA;},
                switch(engine){case PIXAI->PIXAI_URL;case HARUKA->HARUKA_URL;case HARUKA_LARGE->LARGE_URL;},uri,mirror,stop,progress);
    }
    private final OrtEnvironment env=OrtEnvironment.getEnvironment();
    private final OrtSession session;
    private final OrtSession.SessionOptions options=new OrtSession.SessionOptions();
    private final AssistEngine engine;
    private final int edge;
    private final boolean pixai;
    private final float[] input;
    private final int[] colors;
    private final FloatBuffer tensorBuffer;
    private final long[] shape;
    private OrtSession.RunOptions activeRun;
    AssistModel(Context context,AssistEngine engine,int threads)throws Exception{
        this(context,engine,threads,file(context,engine),null);
    }
    interface Configure {void apply(OrtSession.SessionOptions options)throws Exception;}
    AssistModel(Context context,AssistEngine engine,int threads,File model,Configure configure)throws Exception{
        this.engine=engine;pixai=engine==AssistEngine.PIXAI;edge=pixai?1008:448;
        input=new float[edge*edge*3];colors=new int[edge*edge];
        tensorBuffer=ByteBuffer.allocateDirect(input.length*Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
        shape=new long[]{1,3,edge,edge};
        try{
            options.setIntraOpNumThreads(threads);options.setInterOpNumThreads(1);
            options.addConfigEntry("session.intra_op.allow_spinning","0");
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT);
            options.setMemoryPatternOptimization(false);
            if(configure!=null)configure.apply(options);
            session=env.createSession(model.getAbsolutePath(),options);
        }catch(Exception|OutOfMemoryError e){options.close();throw e;}
    }
    @Override public synchronized void cancel(){
        if(activeRun!=null)try{activeRun.setTerminate(true);}catch(OrtException ignored){}
    }
    @Override public byte[] infer(Context context,Uri uri,BooleanSupplier stopped)throws Exception{
        ImageDecoder.Source source="file".equals(uri.getScheme())?ImageDecoder.createSource(new File(Objects.requireNonNull(uri.getPath()))):
                ImageDecoder.createSource(context.getContentResolver(),uri);
        Bitmap original=ImageDecoder.decodeBitmap(source,(decoder,info,ignored)->{
            int width=info.getSize().getWidth(),height=info.getSize().getHeight();
            float scale=Math.min(1f,2f*edge/Math.max(width,height));
            decoder.setTargetSize(Math.max(1,Math.round(width*scale)),Math.max(1,Math.round(height*scale)));
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
        try{
            if(engine.haruka())HarukaInput.resize(original,colors,edge);
            else{
                Bitmap square=Bitmap.createBitmap(edge,edge,Bitmap.Config.ARGB_8888);
                try{
                    Canvas canvas=new Canvas(square);canvas.drawColor(Color.BLACK);
                    float scale=1f*edge/Math.max(original.getWidth(),original.getHeight());
                    float w=scale*original.getWidth(),h=scale*original.getHeight();
                    canvas.drawBitmap(original,null,new RectF((edge-w)/2,(edge-h)/2,(edge+w)/2,(edge+h)/2),new Paint(Paint.FILTER_BITMAP_FLAG));
                    square.getPixels(colors,0,edge,0,0,edge,edge);
                }finally{square.recycle();}
            }
        }finally{original.recycle();}
        if(stopped.getAsBoolean())return null;
        int n=colors.length;
        for(int i=0;i<n;i++){
            int p=colors[i];
            if(pixai){input[i]=((p>>16)&255)/127.5f-1;input[n+i]=((p>>8)&255)/127.5f-1;input[2*n+i]=(p&255)/127.5f-1;}
            else{
                input[i]=HarukaInput.RED[(p>>16)&255];input[n+i]=HarukaInput.GREEN[(p>>8)&255];input[2*n+i]=HarukaInput.BLUE[p&255];
            }
        }
        String name=pixai?"prediction":"logits";
        tensorBuffer.clear();tensorBuffer.put(input);tensorBuffer.flip();
        try(OnnxTensor tensor=OnnxTensor.createTensor(env,tensorBuffer,shape);
            OrtSession.RunOptions run=new OrtSession.RunOptions()){
            synchronized(this){if(stopped.getAsBoolean())return null;activeRun=run;}
            try(OrtSession.Result result=session.run(Collections.singletonMap("input",tensor),Collections.singleton(name),run)){
                float[] output=((float[][])result.get(name).orElseThrow().getValue())[0];
                return packScores(engine,output);
            }finally{synchronized(this){activeRun=null;}}
        }
    }
    static byte[] packScores(AssistEngine engine,float[] output)throws IOException{
        if(output.length!=engine.outputs)throw new IOException("模型输出与词表不一致");
        byte[] scores=new byte[engine.outputs];
        for(int i=0;i<scores.length;i++){
            if(!Float.isFinite(output[i]))throw new IOException("模型返回无效数值，未保存本张识别结果");
            scores[i]=engine.haruka()?HarukaInput.score(output[i]):(byte)Math.round(255*Math.max(0,Math.min(1,output[i])));
        }
        return AssistStore.pack(scores);
    }
    String endProfiling()throws OrtException{return session.endProfiling();}
    @Override public void close()throws OrtException{try{session.close();}finally{options.close();}}
}
