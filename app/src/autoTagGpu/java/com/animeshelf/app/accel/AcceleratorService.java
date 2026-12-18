package com.animeshelf.app.accel;

import android.app.Service;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.system.Os;
import ai.onnxruntime.*;
import com.animeshelf.app.AssistEngine;
import com.animeshelf.app.AssistModel;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** All vendor code lives in a disposable process; it never opens the gallery database. */
public final class AcceleratorService extends Service {
    static final int HELLO=1,OPEN=2,INFER=3,SAMPLE=4;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Messenger incoming=new Messenger(new Handler(Looper.getMainLooper(),this::message));
    private AssistModel model;
    private AssistEngine engine;
    private boolean profiled,delegated;
    @Override public IBinder onBind(Intent intent){return incoming.getBinder();}
    private boolean message(Message request){
        Messenger destination=request.replyTo;int id=request.arg1,what=request.what;Bundle args=new Bundle(request.getData());
        if(what==HELLO){Bundle result=new Bundle();result.putInt("pid",android.os.Process.myPid());reply(destination,id,result);return true;}
        worker.execute(()->{
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            Bundle result=new Bundle();
            try{
                if(what==OPEN){
                    engine=AssistEngine.byId(args.getString("engine"));
                    if(engine==null||!engine.haruka())throw new IOException("不支持的加速模型");
                    open(args.getString("backend"),args.getInt("threads",2),args.getBoolean("allowCompile"));
                }
                else if(what==INFER||what==SAMPLE){
                    if(model==null)throw new IOException("加速进程尚未准备完成");
                    com.animeshelf.app.TagInference.Result inferred=what==SAMPLE
                            ?AccelerationBenchmark.inferSample(model,this,args.getInt("sample",-1),()->Thread.currentThread().isInterrupted())
                            :model.inferResult(this,Uri.parse(args.getString("uri")),()->Thread.currentThread().isInterrupted());
                    if(inferred!=null){
                        result.putByteArray("scores",inferred.scores());
                        if(inferred.candidate()!=null)result.putByteArray("candidate",inferred.candidate());
                    }
                    if(!profiled){
                        File trace=new File(model.endProfiling());
                        try(Reader reader=new FileReader(trace)){delegated=QnnProfile.used(reader);}finally{trace.delete();}
                        profiled=true;
                    }
                    if(!delegated)throw new IOException("未执行 QNN 内核，已使用 CPU 回退");
                }else throw new IOException("不支持的加速请求");
            }catch(Exception|LinkageError|OutOfMemoryError error){result.clear();result.putString("error",AccelerationPolicy.message(error));}
            reply(destination,id,result);
        });return true;
    }
    private void open(String backend,int threads,boolean allowCompile)throws Exception{
        if(!"NPU".equals(backend)&&!"GPU".equals(backend))throw new IOException("无效的加速后端");
        String dir=getApplicationInfo().nativeLibraryDir;
        Os.setenv("ADSP_LIBRARY_PATH",dir+";/vendor/lib/rfsa/adsp;/vendor/dsp;/system/lib/rfsa/adsp;/dsp",true);
        OrtEnvironment env=OrtEnvironment.getEnvironment();env.setTelemetry(false);
        env.registerExecutionProviderLibrary("QNNExecutionProvider",new File(dir,"libonnxruntime_providers_qnn.so").getAbsolutePath());
        List<OrtEpDevice> devices=new ArrayList<>();
        for(OrtEpDevice d:env.getEpDevices())if("QNNExecutionProvider".equals(d.getEpName()))devices.add(d);
        if(devices.isEmpty())throw new IOException("此设备没有可用的 Qualcomm 加速设备");
        OrtEpDevice chosen=null;
        for(OrtEpDevice d:devices)if(d.getDevice().getType().name().equals(backend)){chosen=d;break;}
        if(chosen==null)chosen=devices.get(0); // QNN inventory may omit GPU; explicit backend must execute a real QNN node.
        OrtEpDevice device=chosen;
        Map<String,String> config=new HashMap<>();
        config.put("backend_path",new File(dir,"NPU".equals(backend)?"libQnnHtp.so":"libQnnGpu.so").getAbsolutePath());
        if("NPU".equals(backend)){
            config.put("soc_model","69");config.put("htp_arch","79");
            config.put("enable_htp_fp16_precision","1");config.put("htp_performance_mode","balanced");
            config.put("htp_graph_finalization_optimization_mode","1");
        }
        File fixed=HarukaGraph.file(this,engine);
        File cache=HarukaGraph.compiled(this,engine,backend);
        File ready=new File(cache.getPath()+".ready");
        boolean compiled=HarukaGraph.ready(this,engine,backend);
        if(!compiled&&!allowCompile)throw new IOException("缺少可用的编译缓存");
        try{model=create(compiled?cache:fixed,cache,device,config,threads,!compiled);}
        catch(Exception failure){
            if(!compiled)throw failure;
            ready.delete();
            if(!allowCompile)throw failure;
            model=create(fixed,cache,device,config,threads,true);
        }
        if(cache.isFile()&&!ready.isFile())try(FileOutputStream out=new FileOutputStream(ready)){out.write(1);out.getFD().sync();}
    }
    private AssistModel create(File graph,File cache,OrtEpDevice device,Map<String,String> config,int threads,boolean cacheOutput)throws Exception{
        return new AssistModel(this,engine,threads,graph,options->{
            options.enableProfiling(new File(getCacheDir(),"haruka-qnn").getAbsolutePath());
            if(cacheOutput){
                options.addConfigEntry("ep.context_enable","1");options.addConfigEntry("ep.context_embed_mode","0");
                options.addConfigEntry("ep.context_file_path",cache.getAbsolutePath());
            }
            options.addExecutionProvider(Collections.singletonList(device),config);
        });
    }
    private static void reply(Messenger target,int id,Bundle data){
        if(target==null)return;Message answer=Message.obtain(null,0,id,0);answer.setData(data);try{target.send(answer);}catch(RemoteException ignored){}
    }
    @Override public void onDestroy(){
        worker.shutdownNow();super.onDestroy();
        // A dead owner must not leave an 800 MB native session resident indefinitely.
        android.os.Process.killProcess(android.os.Process.myPid());
    }
}
