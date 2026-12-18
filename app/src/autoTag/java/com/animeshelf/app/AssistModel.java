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

public final class AssistModel implements TagInference {
    static final String HARUKA_URL="https://huggingface.co/KaraKaraWitch/haruka-tagger/resolve/a65f3de8a32da3a40eec6b41bd45b47ad1a1e7be/haruka-tagger.onnx";
    static final String HARUKA_SHA="b28b2297e3b17609ee4f1bb211f4f84906cfa9b35fad7f51a99bd492c774d2f5";
    static final int HARUKA_SIZE=822251226;
    static File file(Context c,AssistEngine engine){return new File(c.getFilesDir(),engine.id+".onnx");}
    static int size(AssistEngine engine){return switch(engine){case HARUKA->HARUKA_SIZE;};}
    public static boolean installed(Context c,AssistEngine engine){return file(c,engine).length()==size(engine);}
    static boolean install(Context c,AssistEngine engine,Uri uri,boolean mirror,BooleanSupplier stop,IntConsumer progress)throws Exception{
        return ModelFiles.install(c,file(c,engine),size(engine),HARUKA_SHA,HARUKA_URL,uri,mirror,stop,progress);
    }
    private final OrtEnvironment env=OrtEnvironment.getEnvironment();
    private final OrtSession session;
    private final OrtSession.SessionOptions options=new OrtSession.SessionOptions();
    private final AssistEngine engine;
    private static final int EDGE=448;
    private final float[] input;
    private final int[] colors;
    private final FloatBuffer tensorBuffer;
    private final long[] shape;
    private OrtSession.RunOptions activeRun;

    public AssistModel(Context context,AssistEngine engine,int threads)throws Exception{
        this(context,engine,threads,file(context,engine),null);
    }
    public interface Configure {void apply(OrtSession.SessionOptions options)throws Exception;}
    public AssistModel(Context context,AssistEngine engine,int threads,File model,Configure configure)throws Exception{
        this.engine=engine;
        input=new float[EDGE*EDGE*3];colors=new int[EDGE*EDGE];
        tensorBuffer=ByteBuffer.allocateDirect(input.length*Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
        shape=new long[]{1,3,EDGE,EDGE};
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
    @Override public boolean prefersPrefetchedPixels(){return true;}

    static int[] decodePixels(Context context,Uri uri,byte[] rawBytes)throws IOException{
        int[] pixels=new int[EDGE*EDGE];
        decode(context,uri,rawBytes,pixels);
        return pixels;
    }

    private static void decode(Context context,Uri uri,byte[] rawBytes,int[] out)throws IOException{
        ImageDecoder.Source source=rawBytes!=null
                ?ImageDecoder.createSource(ByteBuffer.wrap(rawBytes))
                :("file".equals(uri.getScheme())?ImageDecoder.createSource(new File(Objects.requireNonNull(uri.getPath())))
                :ImageDecoder.createSource(context.getContentResolver(),uri));
        Bitmap original=ImageDecoder.decodeBitmap(source,(decoder,info,ignored)->{
            int width=info.getSize().getWidth(),height=info.getSize().getHeight();
            float scale=Math.min(1f,2f*EDGE/Math.max(width,height));
            decoder.setTargetSize(Math.max(1,Math.round(width*scale)),Math.max(1,Math.round(height*scale)));
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
        try{HarukaInput.resize(original,out,EDGE);}
        finally{original.recycle();}
    }

    @Override public byte[] infer(Context context,Uri uri,BooleanSupplier stopped)throws Exception{
        Result r=inferResult(context,uri,stopped);
        return r==null?null:r.scores();
    }

    @Override public Result inferResult(Context context,Uri uri,BooleanSupplier stopped)throws Exception{
        decode(context,uri,null,colors);
        if(stopped.getAsBoolean())return null;
        return runColors(context,colors,stopped);
    }

    @Override public Result inferPrepared(Context context,int[] preparedColors,Uri uri,BooleanSupplier stopped)throws Exception{
        if(preparedColors==null||preparedColors.length!=colors.length){
            return inferResult(context,uri,stopped);
        }
        if(stopped.getAsBoolean())return null;
        return runColors(context,preparedColors,stopped);
    }

    private Result runColors(Context context,int[] srcColors,BooleanSupplier stopped)throws Exception{
        int n=srcColors.length;
        for(int i=0;i<n;i++){
            int p=srcColors[i];
            input[i]=HarukaInput.RED[(p>>16)&255];
            input[n+i]=HarukaInput.GREEN[(p>>8)&255];
            input[2*n+i]=HarukaInput.BLUE[p&255];
        }
        String name="logits";
        tensorBuffer.clear();tensorBuffer.put(input);tensorBuffer.flip();
        try(OnnxTensor tensor=OnnxTensor.createTensor(env,tensorBuffer,shape);
            OrtSession.RunOptions run=new OrtSession.RunOptions()){
            synchronized(this){if(stopped.getAsBoolean())return null;activeRun=run;}
            try(OrtSession.Result result=session.run(Collections.singletonMap("input",tensor),Collections.singleton(name),run)){
                float[] output=((float[][])result.get(name).orElseThrow().getValue())[0];
                return packWithCandidates(context,engine,output);
            }finally{synchronized(this){activeRun=null;}}
        }
    }

    static byte[] quantizeScores(AssistEngine engine,float[] output)throws IOException{
        if(output.length!=engine.outputs)throw new IOException("模型输出与词表不一致");
        byte[] scores=new byte[engine.outputs];
        for(int i=0;i<scores.length;i++){
            if(!Float.isFinite(output[i]))throw new IOException("模型返回无效数值，未保存本张识别结果");
            scores[i]=HarukaInput.score(output[i]);
        }
        return scores;
    }

    static byte[] packScores(AssistEngine engine,float[] output)throws IOException{
        return AssistStore.pack(quantizeScores(engine,output));
    }

    static Result packWithCandidates(Context context,AssistEngine engine,float[] output)throws IOException{
        byte[] raw=quantizeScores(engine,output);
        byte[] packed=AssistStore.pack(raw);
        byte[] candidate=null;
        if(context!=null){
            try{candidate=AssistRank.encodeCandidatesFromRaw(context,engine,raw);}
            catch(IOException error){android.util.Log.w("AssistRecommendations","Could not prepare candidate vocabulary",error);}
        }
        return new Result(packed,candidate);
    }

    public String endProfiling()throws OrtException{return session.endProfiling();}
    @Override public void close()throws OrtException{
        try{session.close();}finally{options.close();}
    }
}
