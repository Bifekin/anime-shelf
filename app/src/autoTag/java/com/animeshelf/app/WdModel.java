package com.animeshelf.app;

import ai.onnxruntime.*;
import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import android.util.JsonReader;
import android.util.Log;
import java.io.*;
import java.nio.FloatBuffer;
import java.util.*;
import java.util.function.*;
import com.animeshelf.app.ModelAcceleration.Backend;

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
    private static final int AUTO_PROBE_MIN=6;
    private final OrtEnvironment env;
    private final Context context;
    private final ModelAcceleration acceleration;
    private final boolean calibrate;
    private final Consumer<String> status;
    private OrtSession session;
    private OrtSession.SessionOptions options;
    private Backend backend;
    private final AssistEngine engine;
    private final int edge;
    private final boolean pixai;
    private final float[] input;
    private final int[] colors;
    private OrtSession.RunOptions activeRun;
    static final class Unavailable extends IOException{
        Unavailable(Exception cause){super("无法载入本地识别模型："+SidecarManager.message(cause),cause);}
    }
    WdModel(Context context,AssistEngine engine,int remaining,Consumer<String> status)throws Exception{
        this.context=context;this.status=status;env=ModelAcceleration.environment();
        this.engine=engine;pixai=engine==AssistEngine.PIXAI;edge=pixai?1008:448;
        acceleration=new ModelAcceleration(context,engine);
        calibrate=remaining>=AUTO_PROBE_MIN||ModelAcceleration.mode(context)==1;
        input=new float[edge*edge*3];colors=new int[edge*edge];
    }
    private void open(Backend backend,OrtEpDevice device,File profile)throws OrtException{
        options=new OrtSession.SessionOptions();
        try{
            options.setIntraOpNumThreads(1);options.setInterOpNumThreads(1);
            options.addConfigEntry("session.intra_op.allow_spinning","0");
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT);
            options.setMemoryPatternOptimization(false);
            // QNN needs a fixed batch; the application always identifies one image per run.
            if(pixai)options.setSymbolicDimensionValue("batch",1);
            if(profile!=null)options.enableProfiling(profile.getAbsolutePath());
            if(backend!=Backend.CPU)ModelAcceleration.configure(context,options,device,backend);
            session=env.createSession(file(context,engine).getAbsolutePath(),options);
            this.backend=backend;
        }catch(OrtException|RuntimeException|LinkageError|OutOfMemoryError e){options.close();options=null;throw e;}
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
        if(stopped.getAsBoolean())return null;
        try(OnnxTensor tensor=OnnxTensor.createTensor(env,FloatBuffer.wrap(input),pixai?new long[]{1,3,edge,edge}:new long[]{1,edge,edge,3})){
            float[] output;
            if(session==null)output=first(tensor,stopped);
            else try{output=run(tensor,stopped);}
                catch(OrtException|RuntimeException|LinkageError|OutOfMemoryError e){
                    if(backend==Backend.CPU)throw e;
                    if(stopped.getAsBoolean())return null;
                    output=fallback(tensor,stopped,e);
                }
            if(output==null||stopped.getAsBoolean())return null;
            byte[] scores=new byte[engine.outputs];
            for(int i=0;i<scores.length;i++)scores[i]=(byte)Math.round(255*Math.max(0,Math.min(1,output[i])));
            return AssistStore.pack(scores);
        }
    }
    private float[] run(OnnxTensor tensor,BooleanSupplier stopped)throws OrtException{
        String name=pixai?"prediction":"output";
        try(OrtSession.RunOptions run=new OrtSession.RunOptions()){
            synchronized(this){if(stopped.getAsBoolean())return null;activeRun=run;}
            try(OrtSession.Result result=session.run(Collections.singletonMap("input",tensor),Collections.singleton(name),run)){
                float[] output=((float[][])result.get(name).orElseThrow().getValue())[0];
                if(output.length!=engine.outputs)throw new IllegalStateException("模型输出与词表不一致");
                if(backend!=Backend.CPU)for(float score:output)
                    if(!Float.isFinite(score)||score<-.001f||score>1.001f)throw new IllegalStateException("硬件加速返回异常分数");
                return output;
            }finally{synchronized(this){activeRun=null;}}
        }
    }

    private float[] first(OnnxTensor tensor,BooleanSupplier stop)throws Exception{
        if(acceleration.forcedCpu())return cpu(tensor,stop,"CPU · 手动选择");
        Backend interrupted=acceleration.interrupted();
        if(interrupted!=null)acceleration.skipAfterInterruption(interrupted);
        Backend saved=acceleration.saved();
        if(saved==Backend.CPU)return cpu(tensor,stop,acceleration.explanation());
        List<OrtEpDevice> devices=Collections.emptyList();
        if(saved!=null||calibrate)try{devices=ModelAcceleration.discover(context,env);}
            catch(Exception|LinkageError e){Log.w("ModelAcceleration","QNN unavailable",e);}
        if(saved!=null&&!acceleration.skip(saved)){
            OrtEpDevice d=ModelAcceleration.device(devices,saved);
            if(d!=null)try{
                update("正在准备 "+saved.label);acceleration.probing(saved);
                float[] result=openVerified(saved,d,tensor,stop);
                if(result!=null)update(acceleration.explanation());
                return result;
            }catch(OrtException|IOException|RuntimeException|LinkageError|OutOfMemoryError e){
                if(stop.getAsBoolean())return null;
                return fallback(tensor,stop,e);
            }
        }
        if(!calibrate&&saved==null)return cpu(tensor,stop,"CPU · 小批次，暂不测速");
        if(devices.isEmpty()){
            String reason="CPU · 未检测到可用的高通加速设备";
            acceleration.save(Backend.CPU,reason);return cpu(tensor,stop,reason);
        }
        return calibrate(tensor,stop,devices);
    }

    private float[] calibrate(OnnxTensor tensor,BooleanSupplier stop,List<OrtEpDevice> devices)throws Exception{
        update("正在测速 · CPU 基线");
        openCpu();
        if(run(tensor,stop)==null||stop.getAsBoolean())return null;
        long start=System.nanoTime();
        float[] baseline=run(tensor,stop);
        long cpuNs=System.nanoTime()-start;
        if(baseline==null||stop.getAsBoolean())return null;
        List<String> details=new ArrayList<>();
        details.add("CPU "+ModelAcceleration.duration(cpuNs)+"/张");
        for(Backend candidate:acceleration.order()){
            if(stop.getAsBoolean())return null;
            if(acceleration.skip(candidate)){details.add(candidate.label+" 上次异常中断");continue;}
            OrtEpDevice d=ModelAcceleration.device(devices,candidate);
            if(d==null){details.add(candidate.label+" 未检测到");continue;}
            closeSession(); // Never hold two PixAI sessions in memory.
            update("正在验证 "+candidate.label+" · "+String.join("；",details));
            acceleration.probing(candidate);
            boolean keep=false;
            try{
                if(openVerified(candidate,d,tensor,stop)==null||stop.getAsBoolean())return null;
                start=System.nanoTime();
                float[] sample=run(tensor,stop);
                long elapsed=System.nanoTime()-start;
                if(sample==null||stop.getAsBoolean())return null;
                String time=ModelAcceleration.duration(elapsed)+"/张";
                if(!ModelAcceleration.comparable(baseline,sample)){details.add(candidate.label+" "+time+"，输出偏差较大");continue;}
                if(!ModelAcceleration.faster(cpuNs,elapsed)){details.add(candidate.label+" "+time+"，未明显提速");continue;}
                keep=true;
                String result=candidate.label+" "+time+" · "+String.join("；",details);
                acceleration.save(candidate,result);
                update(result);return baseline; // The first image uses the original CPU scores.
            }catch(NoDelegation e){
                details.add(candidate.label+" 未运行模型算子");
            }catch(Exception|LinkageError|OutOfMemoryError e){
                if(stop.getAsBoolean())return null;
                details.add(candidate.label+" 不可用");
                Log.w("ModelAcceleration",candidate.label+" probe failed",e);
            }finally{
                if(!keep){try{closeSession();}finally{acceleration.clearProbe();}}
            }
        }
        if(stop.getAsBoolean())return null;
        String reason=String.join("；",details);
        acceleration.save(Backend.CPU,reason);
        if(session==null)openCpu();
        update(reason);return baseline;
    }

    private static final class NoDelegation extends IOException{
        NoDelegation(){super("没有模型算子交给硬件执行");}
    }
    private float[] openVerified(Backend candidate,OrtEpDevice device,OnnxTensor tensor,BooleanSupplier stop)throws IOException,OrtException{
        // Profile one inference only, then continue on the same session without profiling.
        File dir=new File(context.getCacheDir(),"assist-accel-profile");
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("无法创建测速目录");
        try{
            open(candidate,device,new File(dir,"run"));
            float[] result;
            String path;
            try{result=run(tensor,stop);}finally{path=session.endProfiling();}
            if(result==null||stop.getAsBoolean())return null;
            if(path.isEmpty())throw new NoDelegation();
            try(JsonReader reader=new JsonReader(new BufferedReader(new FileReader(path)))){
                if(!ModelAcceleration.usedQnn(reader))throw new NoDelegation();
            }
            return result;
        }finally{
            File[] files=dir.listFiles();
            if(files!=null)for(File f:files)if(f.getName().startsWith("run")&&f.isFile())f.delete();
        }
    }

    private float[] fallback(OnnxTensor tensor,BooleanSupplier stop,Throwable error)throws OrtException,Unavailable{
        Log.w("ModelAcceleration","Hardware inference failed, retry on CPU",error);
        String name=backend==null?"硬件加速":backend.label;
        closeSession();
        String reason="CPU · "+name+" 运行失败，已回退";
        acceleration.save(Backend.CPU,reason);
        return cpu(tensor,stop,reason);
    }
    private float[] cpu(OnnxTensor tensor,BooleanSupplier stop,String reason)throws OrtException,Unavailable{
        update(reason.isEmpty()?"CPU":reason);
        if(stop.getAsBoolean())return null;
        openCpu();
        return run(tensor,stop);
    }
    private void openCpu()throws Unavailable{
        try{open(Backend.CPU,null,null);}catch(OrtException|RuntimeException e){throw new Unavailable(e);}
    }
    private void update(String text){status.accept(text);}
    private void closeSession()throws OrtException{
        try{if(session!=null)session.close();}finally{
            session=null;backend=null;
            if(options!=null){options.close();options=null;}
        }
    }
    @Override public void close()throws OrtException{try{closeSession();}finally{acceleration.clearProbe();}}
}
